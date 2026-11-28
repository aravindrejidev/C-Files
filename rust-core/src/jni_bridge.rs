//! JNI bridge between the Kotlin layer and the engine.
//!
//! Kotlin side (see `filemanager/src/main/kotlin/com/glassfm/files/core/NativeCore.kt`):
//!
//! ```text
//! package com.glassfm.files.core
//! object NativeCore { @JvmStatic external fun nativeXxx(...) }
//! interface HostCallbacks { onProgress / onState / onTaskFailed / openFd / deleteUri }
//! ```
//!
//! **If you rename that Kotlin package/class, rename the `Java_com_glassfm_files_core_NativeCore_*`
//! symbols below accordingly.**
//!
//! Design notes
//! * Directory listings travel as ONE byte array (see `scan::encode_entries`).
//! * `content://` documents: the engine calls back `openFd(uri, mode)`; Kotlin returns
//!   `ParcelFileDescriptor.detachFd()` so Rust owns the descriptor (zero copy – bytes are
//!   moved by the kernel between fds, they never touch the JVM heap).
//! * Worker threads attach to the JVM permanently; every callback runs inside a JNI local
//!   frame so the thread's local-reference table can never overflow.
//! * Every entry point is wrapped in `catch_unwind`: a bug can fail an operation but can
//!   never abort the app process.

#![allow(unused_mut)]

use std::io;
use std::os::unix::io::RawFd;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::{Path, PathBuf};
use std::sync::{Arc, Mutex};

use jni::objects::{GlobalRef, JClass, JIntArray, JLongArray, JObject, JObjectArray, JString, JValue};
use jni::sys::{jboolean, jbyteArray, jint, jlong, jlongArray, jstring, JNI_FALSE, JNI_TRUE};
use jni::{JNIEnv, JavaVM};

use crate::engine::{Engine, EngineConfig, JobSpec, Plan};
use crate::error::Code;
use crate::events::{EventSink, JobId, JobState, Progress, StateDetail};
use crate::host::{FsHost, Host, OpenMode, UriProvider};
use crate::options::Options;
use crate::plan::{Conflict, JobKind, TaskSpec};
use crate::scan::{encode_entries, list_dir, ListOptions, SortKey};

// ------------------------------------------------------------------ host (callbacks into Kotlin)

struct JniHost {
    vm: JavaVM,
    cb: GlobalRef,
}

impl JniHost {
    fn with_env<R>(&self, f: impl FnOnce(&mut JNIEnv) -> jni::errors::Result<R>) -> Option<R> {
        let mut env = self.vm.attach_current_thread_permanently().ok()?;
        let r = env.with_local_frame(32, |env| f(env));
        if env.exception_check().unwrap_or(false) {
            let _ = env.exception_clear();
            return None;
        }
        r.ok()
    }
}

impl EventSink for JniHost {
    fn progress(&self, p: &Progress) {
        let _ = self.with_env(|env| {
            let name = env.new_string(&p.current)?;
            env.call_method(
                &self.cb,
                "onProgress",
                "(JIJJJIIIJLjava/lang/String;)V",
                &[
                    JValue::Long(p.job as jlong),
                    JValue::Int(p.phase as jint),
                    JValue::Long(p.bytes_done as jlong),
                    JValue::Long(p.bytes_total as jlong),
                    JValue::Long(p.verified_bytes as jlong),
                    JValue::Int(p.files_done as jint),
                    JValue::Int(p.files_total as jint),
                    JValue::Int(p.failed_files as jint),
                    JValue::Long(p.speed_bps as jlong),
                    JValue::Object(&name),
                ],
            )?;
            Ok(())
        });
    }

    fn state(&self, job: JobId, state: JobState, d: &StateDetail) {
        let _ = self.with_env(|env| {
            let msg = env.new_string(&d.message)?;
            env.call_method(
                &self.cb,
                "onState",
                "(JIIIILjava/lang/String;)V",
                &[
                    JValue::Long(job as jlong),
                    JValue::Int(state as jint),
                    JValue::Int(d.code as jint),
                    JValue::Int(d.a),
                    JValue::Int(d.b),
                    JValue::Object(&msg),
                ],
            )?;
            Ok(())
        });
    }

    fn task_failed(&self, job: JobId, name: &str, code: Code, msg: &str) {
        let _ = self.with_env(|env| {
            let n = env.new_string(name)?;
            let m = env.new_string(msg)?;
            env.call_method(
                &self.cb,
                "onTaskFailed",
                "(JLjava/lang/String;ILjava/lang/String;)V",
                &[
                    JValue::Long(job as jlong),
                    JValue::Object(&n),
                    JValue::Int(code as jint),
                    JValue::Object(&m),
                ],
            )?;
            Ok(())
        });
    }
}

impl UriProvider for JniHost {
    fn open_fd(&self, uri: &str, mode: OpenMode) -> io::Result<RawFd> {
        let m: jint = match mode {
            OpenMode::Read => 0,
            OpenMode::ReadWrite => 1,
            OpenMode::ReadWriteTruncate => 2,
        };
        let fd = self.with_env(|env| {
            let u = env.new_string(uri)?;
            let v = env.call_method(
                &self.cb,
                "openFd",
                "(Ljava/lang/String;I)I",
                &[JValue::Object(&u), JValue::Int(m)],
            )?;
            v.i()
        });
        match fd {
            Some(fd) if fd >= 0 => Ok(fd as RawFd),
            _ => Err(io::Error::new(
                io::ErrorKind::NotFound,
                "the storage provider could not open the document",
            )),
        }
    }

    fn delete(&self, uri: &str) -> io::Result<()> {
        let ok = self.with_env(|env| {
            let u = env.new_string(uri)?;
            let v = env.call_method(
                &self.cb,
                "deleteUri",
                "(Ljava/lang/String;)Z",
                &[JValue::Object(&u)],
            )?;
            v.z()
        });
        match ok {
            Some(true) => Ok(()),
            _ => Err(io::Error::new(
                io::ErrorKind::PermissionDenied,
                "the storage provider refused to delete the document",
            )),
        }
    }
}

// ------------------------------------------------------------------ global state

struct Global {
    engine: Engine,
    defaults: Mutex<Options>,
}

static GLOBAL: Mutex<Option<Arc<Global>>> = Mutex::new(None);

fn global() -> Option<Arc<Global>> {
    GLOBAL.lock().unwrap_or_else(|e| e.into_inner()).clone()
}

fn guard<R>(default: R, f: impl FnOnce() -> R) -> R {
    catch_unwind(AssertUnwindSafe(f)).unwrap_or(default)
}

fn jstr(env: &mut JNIEnv, s: &JString) -> Option<String> {
    let js = env.get_string(s).ok()?;
    Some(String::from(js))
}

fn string_array(env: &mut JNIEnv, arr: &JObjectArray) -> Option<Vec<String>> {
    let n = env.get_array_length(arr).ok()?;
    let mut out = Vec::with_capacity(n as usize);
    for i in 0..n {
        let o = env.get_object_array_element(arr, i).ok()?;
        let s = JString::from(o);
        out.push(jstr(env, &s)?);
        let _ = env.delete_local_ref(s);
    }
    Some(out)
}

fn throw_io(env: &mut JNIEnv, msg: &str) {
    let _ = env.throw_new("java/io/IOException", msg);
}

// ------------------------------------------------------------------ exported functions

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeInit<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    journal_dir: JString<'l>,
    callbacks: JObject<'l>,
    max_parallel: jint,
) -> jboolean {
    guard(JNI_FALSE, || {
        let mut g = GLOBAL.lock().unwrap_or_else(|e| e.into_inner());
        if g.is_some() {
            return JNI_TRUE; // idempotent
        }
        let Some(dir) = jstr(&mut env, &journal_dir) else {
            return JNI_FALSE;
        };
        let Ok(vm) = env.get_java_vm() else {
            return JNI_FALSE;
        };
        let Ok(cb) = env.new_global_ref(&callbacks) else {
            return JNI_FALSE;
        };
        let jni_host = Arc::new(JniHost { vm, cb });
        let host: Arc<dyn Host> = Arc::new(FsHost::new(Some(jni_host.clone())));
        let sink: Arc<dyn EventSink> = jni_host;
        let engine = Engine::new(
            EngineConfig {
                journal_dir: PathBuf::from(dir),
                max_parallel_jobs: max_parallel.max(1) as usize,
            },
            host,
            sink,
        );
        *g = Some(Arc::new(Global {
            engine,
            defaults: Mutex::new(Options::default()),
        }));
        JNI_TRUE
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeConfigure<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    chunk_kib: jint,
    sync_every_mib: jint,
    verify: jboolean,
    max_retries: jint,
    progress_ms: jint,
    fast_rename: jboolean,
) {
    guard((), || {
        if let Some(g) = global() {
            let mut o = g.defaults.lock().unwrap_or_else(|e| e.into_inner());
            if chunk_kib > 0 {
                o.chunk_size = chunk_kib as usize * 1024;
            }
            if sync_every_mib > 0 {
                o.sync_every = sync_every_mib as u64 * 1024 * 1024;
            }
            o.verify = verify != JNI_FALSE;
            if max_retries >= 0 {
                o.max_retries = max_retries as u32;
            }
            if progress_ms > 0 {
                o.progress_interval_ms = progress_ms as u64;
            }
            o.fast_rename = fast_rename != JNI_FALSE;
            *o = o.clone().sanitized();
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeVersion<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jstring {
    guard(std::ptr::null_mut(), || {
        env.new_string(env!("CARGO_PKG_VERSION"))
            .map(|s| s.into_raw())
            .unwrap_or(std::ptr::null_mut())
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeListDir<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
    sort_key: jint,
    ascending: jboolean,
    folders_first: jboolean,
    show_hidden: jboolean,
) -> jbyteArray {
    guard(std::ptr::null_mut(), || {
        let Some(p) = jstr(&mut env, &path) else {
            return std::ptr::null_mut();
        };
        let opts = ListOptions {
            sort: SortKey::from_i32(sort_key),
            ascending: ascending != JNI_FALSE,
            folders_first: folders_first != JNI_FALSE,
            show_hidden: show_hidden != JNI_FALSE,
        };
        match list_dir(Path::new(&p), opts) {
            Ok(entries) => {
                let bytes = encode_entries(&entries);
                match env.byte_array_from_slice(&bytes) {
                    Ok(arr) => arr.into_raw(),
                    Err(_) => std::ptr::null_mut(),
                }
            }
            Err(e) => {
                throw_io(&mut env, &format!("{e}"));
                std::ptr::null_mut()
            }
        }
    })
}

fn submit(spec: JobSpec) -> jlong {
    match global() {
        Some(g) => g.engine.submit(spec) as jlong,
        None => 0,
    }
}

fn default_opts() -> Options {
    global()
        .map(|g| g.defaults.lock().unwrap_or_else(|e| e.into_inner()).clone())
        .unwrap_or_default()
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeSubmitPaths<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    kind: jint,
    sources: JObjectArray<'l>,
    dest_dir: JString<'l>,
    conflict: jint,
) -> jlong {
    guard(0, || {
        let Some(srcs) = string_array(&mut env, &sources) else {
            return 0;
        };
        let Some(dest) = jstr(&mut env, &dest_dir) else {
            return 0;
        };
        submit(JobSpec {
            kind: JobKind::from_i32(kind),
            plan: Plan::Paths {
                sources: srcs,
                dest_dir: dest,
            },
            conflict: Conflict::from_i32(conflict),
            opts: default_opts(),
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeSubmitTasks<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    kind: jint,
    srcs: JObjectArray<'l>,
    dsts: JObjectArray<'l>,
    names: JObjectArray<'l>,
    sizes: JLongArray<'l>,
    cleanup: JIntArray<'l>,
    conflict: jint,
) -> jlong {
    guard(0, || {
        let (Some(s), Some(d), Some(n)) = (
            string_array(&mut env, &srcs),
            string_array(&mut env, &dsts),
            string_array(&mut env, &names),
        ) else {
            return 0;
        };
        let count = s.len();
        if d.len() != count || n.len() != count {
            return 0;
        }
        let mut size_buf: Vec<jlong> = vec![0; count];
        let mut cleanup_buf: Vec<jint> = vec![0; count];
        if env.get_long_array_region(&sizes, 0, &mut size_buf).is_err()
            || env.get_int_array_region(&cleanup, 0, &mut cleanup_buf).is_err()
        {
            return 0;
        }
        let tasks: Vec<TaskSpec> = (0..count)
            .map(|i| TaskSpec {
                src: s[i].clone(),
                dst: d[i].clone(),
                name: n[i].clone(),
                size: size_buf[i].max(0) as u64,
                cleanup_dst: cleanup_buf[i] != 0,
            })
            .collect();
        submit(JobSpec {
            kind: JobKind::from_i32(kind),
            plan: Plan::Tasks { tasks },
            conflict: Conflict::from_i32(conflict),
            opts: default_opts(),
        })
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativePause<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    job: jlong,
) {
    guard((), || {
        if let Some(g) = global() {
            g.engine.pause(job as JobId);
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeResume<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    job: jlong,
) {
    guard((), || {
        if let Some(g) = global() {
            g.engine.resume(job as JobId);
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeCancel<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
    job: jlong,
) {
    guard((), || {
        if let Some(g) = global() {
            g.engine.cancel(job as JobId);
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeResumeDisconnected<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
) {
    guard((), || {
        if let Some(g) = global() {
            g.engine.resume_disconnected();
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeRecover<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
) -> jlongArray {
    guard(std::ptr::null_mut(), || {
        let ids: Vec<jlong> = match global() {
            Some(g) => g.engine.recover().into_iter().map(|i| i as jlong).collect(),
            None => Vec::new(),
        };
        let Ok(arr) = env.new_long_array(ids.len() as jint) else {
            return std::ptr::null_mut();
        };
        if env.set_long_array_region(&arr, 0, &ids).is_err() {
            return std::ptr::null_mut();
        }
        arr.into_raw()
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeHashFile<'l>(
    mut env: JNIEnv<'l>,
    _class: JClass<'l>,
    path: JString<'l>,
) -> jstring {
    guard(std::ptr::null_mut(), || {
        let Some(p) = jstr(&mut env, &path) else {
            return std::ptr::null_mut();
        };
        match crate::hash::hash_file(Path::new(&p)) {
            Ok(hex) => env
                .new_string(hex)
                .map(|s| s.into_raw())
                .unwrap_or(std::ptr::null_mut()),
            Err(e) => {
                throw_io(&mut env, &format!("{e}"));
                std::ptr::null_mut()
            }
        }
    })
}

#[no_mangle]
pub extern "system" fn Java_com_glassfm_files_core_NativeCore_nativeShutdown<'l>(
    _env: JNIEnv<'l>,
    _class: JClass<'l>,
) {
    guard((), || {
        let taken = GLOBAL.lock().unwrap_or_else(|e| e.into_inner()).take();
        if let Some(g) = taken {
            g.engine.shutdown();
        }
    })
}
