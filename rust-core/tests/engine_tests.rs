//! End-to-end tests of the transfer engine, including simulated USB unplug / corruption.
//! Run with: `cargo test --no-default-features` (the JNI bridge is not needed on the host).

use std::fs;
use std::io;
use std::os::unix::fs::MetadataExt;
use std::os::unix::io::IntoRawFd;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use fm_core::error::errno;
use fm_core::scan::{list_dir, ListOptions, SortKey};
use fm_core::*;

// ---------------------------------------------------------------- helpers

struct TempDir(PathBuf);

impl TempDir {
    fn new(tag: &str) -> TempDir {
        static N: AtomicU64 = AtomicU64::new(0);
        let p = std::env::temp_dir().join(format!(
            "fm_core_test_{}_{}_{}",
            std::process::id(),
            tag,
            N.fetch_add(1, Ordering::SeqCst)
        ));
        let _ = fs::remove_dir_all(&p);
        fs::create_dir_all(&p).unwrap();
        TempDir(p)
    }
    fn path(&self) -> &Path {
        &self.0
    }
    fn s(&self, rel: &str) -> String {
        self.0.join(rel).to_string_lossy().into_owned()
    }
}

impl Drop for TempDir {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

fn make_file(path: &Path, size: usize, seed: u64) {
    if let Some(p) = path.parent() {
        fs::create_dir_all(p).unwrap();
    }
    let mut x = seed.wrapping_mul(0x9E3779B97F4A7C15) | 1;
    let mut data = Vec::with_capacity(size);
    while data.len() < size {
        x ^= x << 13;
        x ^= x >> 7;
        x ^= x << 17;
        data.extend_from_slice(&x.to_le_bytes());
    }
    data.truncate(size);
    fs::write(path, data).unwrap();
}

fn same_content(a: &Path, b: &Path) -> bool {
    fs::read(a).unwrap() == fs::read(b).unwrap()
}

fn no_leftovers(dir: &Path) {
    for e in walk(dir) {
        assert!(
            !e.to_string_lossy().ends_with(".fmpart"),
            "leftover partial file: {e:?}"
        );
    }
}

fn walk(dir: &Path) -> Vec<PathBuf> {
    let mut out = Vec::new();
    for e in fs::read_dir(dir).unwrap().flatten() {
        let p = e.path();
        if p.is_dir() {
            out.extend(walk(&p));
        }
        out.push(p);
    }
    out
}

#[derive(Default)]
struct TestSink {
    states: Mutex<Vec<(JobId, JobState, StateDetail)>>,
    progress: Mutex<Vec<Progress>>,
    failures: Mutex<Vec<(String, Code, String)>>,
}

impl EventSink for TestSink {
    fn progress(&self, p: &Progress) {
        self.progress.lock().unwrap().push(p.clone());
    }
    fn state(&self, job: JobId, state: JobState, detail: &StateDetail) {
        self.states.lock().unwrap().push((job, state, detail.clone()));
    }
    fn task_failed(&self, _job: JobId, name: &str, code: Code, msg: &str) {
        self.failures
            .lock()
            .unwrap()
            .push((name.to_string(), code, msg.to_string()));
    }
}

impl TestSink {
    fn wait_for<F: Fn(JobState, &StateDetail) -> bool>(
        &self,
        id: JobId,
        pred: F,
        secs: u64,
    ) -> Option<(JobState, StateDetail)> {
        let end = Instant::now() + Duration::from_secs(secs);
        while Instant::now() < end {
            {
                let st = self.states.lock().unwrap();
                if let Some((_, s, d)) = st.iter().find(|(j, s, d)| *j == id && pred(*s, d)) {
                    return Some((*s, d.clone()));
                }
            }
            std::thread::sleep(Duration::from_millis(10));
        }
        None
    }

    fn wait_terminal(&self, id: JobId, secs: u64) -> JobState {
        self.wait_for(id, |s, _| s.is_terminal(), secs)
            .unwrap_or_else(|| panic!("job {id} did not finish; states: {:?}", self.history(id)))
            .0
    }

    fn history(&self, id: JobId) -> Vec<JobState> {
        self.states
            .lock()
            .unwrap()
            .iter()
            .filter(|(j, _, _)| *j == id)
            .map(|(_, s, _)| *s)
            .collect()
    }
}

fn opts() -> Options {
    Options {
        chunk_size: 512 * 1024,
        sync_every: 512 * 1024,
        ..Options::default()
    }
}

fn new_engine(journal: &Path, host: Arc<dyn Host>, sink: Arc<TestSink>) -> Engine {
    Engine::new(
        EngineConfig {
            journal_dir: journal.to_path_buf(),
            max_parallel_jobs: 1,
        },
        host,
        sink,
    )
}

fn plain_host() -> Arc<dyn Host> {
    Arc::new(FsHost::new(None))
}

fn paths_job(kind: JobKind, sources: Vec<String>, dest: String, conflict: Conflict, o: Options) -> JobSpec {
    JobSpec {
        kind,
        plan: Plan::Paths {
            sources,
            dest_dir: dest,
        },
        conflict,
        opts: o,
    }
}

// ---------------------------------------------------------------- fault injection

#[derive(Default)]
struct Fault {
    broken: AtomicBool,
    /// Break the "device" once this many bytes were written to destinations (-1 = never).
    fail_after: AtomicI64,
    written: AtomicI64,
    corrupt: AtomicBool,
    delay_us: AtomicU64,
    write_offsets: Mutex<Vec<u64>>,
}

impl Fault {
    fn new() -> Arc<Fault> {
        let f = Fault::default();
        f.fail_after.store(-1, Ordering::SeqCst);
        Arc::new(f)
    }
    fn heal(&self) {
        self.broken.store(false, Ordering::SeqCst);
        self.fail_after.store(-1, Ordering::SeqCst);
    }
}

struct FaultHost {
    inner: FsHost,
    f: Arc<Fault>,
}

struct FaultFile {
    inner: Box<dyn RandomAccess>,
    f: Arc<Fault>,
    is_dst: bool,
}

fn eio() -> io::Error {
    io::Error::from_raw_os_error(errno::EIO)
}

impl Host for FaultHost {
    fn open(&self, ep: &str, mode: OpenMode) -> io::Result<Box<dyn RandomAccess>> {
        if self.f.broken.load(Ordering::SeqCst) {
            return Err(io::Error::from_raw_os_error(errno::ENODEV));
        }
        Ok(Box::new(FaultFile {
            inner: self.inner.open(ep, mode)?,
            f: self.f.clone(),
            is_dst: mode != OpenMode::Read,
        }))
    }
    fn remove(&self, ep: &str) -> io::Result<()> {
        if self.f.broken.load(Ordering::SeqCst) {
            return Err(eio());
        }
        self.inner.remove(ep)
    }
}

impl RandomAccess for FaultFile {
    fn read_at(&self, buf: &mut [u8], offset: u64) -> io::Result<usize> {
        if self.f.broken.load(Ordering::SeqCst) {
            return Err(eio());
        }
        self.inner.read_at(buf, offset)
    }
    fn write_all_at(&self, buf: &[u8], offset: u64) -> io::Result<()> {
        if self.f.broken.load(Ordering::SeqCst) {
            return Err(eio());
        }
        let d = self.f.delay_us.load(Ordering::Relaxed);
        if d > 0 {
            std::thread::sleep(Duration::from_micros(d));
        }
        if self.is_dst {
            let w = self.f.written.fetch_add(buf.len() as i64, Ordering::SeqCst);
            let limit = self.f.fail_after.load(Ordering::SeqCst);
            if limit >= 0 && w >= limit {
                self.f.broken.store(true, Ordering::SeqCst);
                return Err(eio());
            }
            self.f.write_offsets.lock().unwrap().push(offset);
        }
        if self.f.corrupt.load(Ordering::SeqCst) && !buf.is_empty() {
            let mut bad = buf.to_vec();
            bad[0] ^= 0xFF;
            return self.inner.write_all_at(&bad, offset);
        }
        self.inner.write_all_at(buf, offset)
    }
    fn len(&self) -> io::Result<u64> {
        self.inner.len()
    }
    fn mtime_ms(&self) -> io::Result<i64> {
        self.inner.mtime_ms()
    }
    fn set_len(&self, len: u64) -> io::Result<()> {
        if self.f.broken.load(Ordering::SeqCst) {
            return Err(eio());
        }
        self.inner.set_len(len)
    }
    fn sync(&self) -> io::Result<()> {
        if self.f.broken.load(Ordering::SeqCst) {
            return Err(eio());
        }
        self.inner.sync()
    }
    fn drop_cache(&self) {
        self.inner.drop_cache()
    }
}

fn fault_host(f: &Arc<Fault>) -> Arc<dyn Host> {
    Arc::new(FaultHost {
        inner: FsHost::new(None),
        f: f.clone(),
    })
}

// ---------------------------------------------------------------- tests

#[test]
fn listing_sorts_folders_first_and_naturally() {
    let t = TempDir::new("list");
    for n in ["file10.txt", "file2.txt", "File1.txt", ".hidden", "b.bin"] {
        fs::write(t.path().join(n), n).unwrap();
    }
    fs::create_dir(t.path().join("zdir")).unwrap();
    fs::create_dir(t.path().join("adir")).unwrap();

    let o = ListOptions {
        sort: SortKey::Name,
        ascending: true,
        folders_first: true,
        show_hidden: false,
    };
    let names: Vec<String> = list_dir(t.path(), o).unwrap().into_iter().map(|e| e.name).collect();
    assert_eq!(
        names,
        vec!["adir", "zdir", "b.bin", "File1.txt", "file2.txt", "file10.txt"]
    );

    let o2 = ListOptions {
        show_hidden: true,
        ascending: false,
        ..o
    };
    let names: Vec<String> = list_dir(t.path(), o2).unwrap().into_iter().map(|e| e.name).collect();
    assert_eq!(names[0], "zdir");
    assert_eq!(names[1], "adir");
    assert!(names.contains(&".hidden".to_string()));
}

#[test]
fn listing_large_directory_in_parallel() {
    let t = TempDir::new("biglist");
    for i in 0..2500 {
        fs::write(t.path().join(format!("f{i}.dat")), b"x").unwrap();
    }
    let v = list_dir(t.path(), ListOptions::default()).unwrap();
    assert_eq!(v.len(), 2500);
    assert_eq!(v[0].name, "f0.dat");
    assert_eq!(v[2499].name, "f2499.dat");
}

#[test]
fn copy_large_file_is_verified_and_progress_is_throttled() {
    let t = TempDir::new("copy");
    let src = t.path().join("src/big.bin");
    make_file(&src, 20 * 1024 * 1024 + 37, 1);
    fs::create_dir_all(t.path().join("dst")).unwrap();

    let fault = Fault::new();
    fault.delay_us.store(2500, Ordering::SeqCst); // slow "USB stick": ~40 chunks x 2.5 ms
    let sink = Arc::new(TestSink::default());
    let eng = new_engine(&t.path().join("journal"), fault_host(&fault), sink.clone());

    let started = Instant::now();
    let id = eng.submit(paths_job(
        JobKind::Copy,
        vec![src.to_string_lossy().into_owned()],
        t.s("dst"),
        Conflict::KeepBoth,
        opts(),
    ));
    assert_eq!(sink.wait_terminal(id, 60), JobState::Completed);
    let elapsed = started.elapsed();

    let dst = t.path().join("dst/big.bin");
    assert!(same_content(&src, &dst));
    assert!(src.exists(), "copy must keep the source");
    no_leftovers(t.path());
    assert!(!t.path().join("journal/job-1.fmj").exists(), "journal removed after success");

    let n = sink.progress.lock().unwrap().len();
    let max_expected = (elapsed.as_millis() / 100) as usize + 6;
    assert!(n >= 2, "expected progress events, got {n}");
    assert!(n <= max_expected, "progress not throttled: {n} events in {elapsed:?}");

    let last = sink.progress.lock().unwrap().last().cloned().unwrap();
    assert_eq!(last.bytes_done, last.bytes_total);
    assert_eq!(last.files_done, 1);
    eng.shutdown();
}

#[test]
fn move_across_volumes_deletes_source_only_after_verification() {
    let t = TempDir::new("move");
    let src = t.path().join("a/movie.mkv");
    make_file(&src, 3 * 1024 * 1024 + 5, 7);
    let copy_of_src = t.path().join("orig.bin");
    fs::copy(&src, &copy_of_src).unwrap();

    let sink = Arc::new(TestSink::default());
    let eng = new_engine(&t.path().join("j"), plain_host(), sink.clone());
    let o = Options {
        fast_rename: false, // force the copy + verify + delete path (as between two volumes)
        ..opts()
    };
    let id = eng.submit(paths_job(
        JobKind::Move,
        vec![src.to_string_lossy().into_owned()],
        t.s("b"),
        Conflict::KeepBoth,
        o,
    ));
    assert_eq!(sink.wait_terminal(id, 30), JobState::Completed);
    assert!(!src.exists());
    assert!(same_content(&copy_of_src, &t.path().join("b/movie.mkv")));
    no_leftovers(t.path());
    eng.shutdown();
}

#[test]
fn move_on_same_volume_is_an_instant_rename() {
    let t = TempDir::new("rename");
    let src = t.path().join("a/f.bin");
    make_file(&src, 1024 * 1024, 3);
    let ino_before = fs::metadata(&src).unwrap().ino();

    let sink = Arc::new(TestSink::default());
    let eng = new_engine(&t.path().join("j"), plain_host(), sink.clone());
    let id = eng.submit(paths_job(
        JobKind::Move,
        vec![src.to_string_lossy().into_owned()],
        t.s("b"),
        Conflict::KeepBoth,
        opts(),
    ));
    assert_eq!(sink.wait_terminal(id, 30), JobState::Completed);
    assert_eq!(fs::metadata(t.path().join("b/f.bin")).unwrap().ino(), ino_before);
    assert!(!src.exists());
    eng.shutdown();
}

#[test]
fn folder_copy_with_conflict_policies() {
    let t = TempDir::new("conflict");
    make_file(&t.path().join("src/tree/a.txt"), 1000, 1);
    make_file(&t.path().join("src/tree/sub/b.txt"), 2000, 2);
    fs::create_dir_all(t.path().join("src/tree/empty")).unwrap();
    make_file(&t.path().join("dst/tree/a.txt"), 10, 99); // pre-existing, different content
    let tree = t.s("src/tree");

    let sink = Arc::new(TestSink::default());
    let eng = new_engine(&t.path().join("j"), plain_host(), sink.clone());

    // KeepBoth -> a (1).txt appears, original untouched
    let id = eng.submit(paths_job(JobKind::Copy, vec![tree.clone()], t.s("dst"), Conflict::KeepBoth, opts()));
    assert_eq!(sink.wait_terminal(id, 30), JobState::Completed);
    assert_eq!(fs::read(t.path().join("dst/tree/a.txt")).unwrap().len(), 10);
    assert!(same_content(&t.path().join("src/tree/a.txt"), &t.path().join("dst/tree/a (1).txt")));
    assert!(same_content(&t.path().join("src/tree/sub/b.txt"), &t.path().join("dst/tree/sub/b.txt")));
    assert!(t.path().join("dst/tree/empty").is_dir(), "empty folders are copied too");

    // Skip -> nothing changes, still completes
    let id = eng.submit(paths_job(JobKind::Copy, vec![tree.clone()], t.s("dst"), Conflict::Skip, opts()));
    assert_eq!(sink.wait_terminal(id, 30), JobState::Completed);
    assert_eq!(fs::read(t.path().join("dst/tree/a.txt")).unwrap().len(), 10);

    // Replace -> overwritten atomically
    let id = eng.submit(paths_job(JobKind::Copy, vec![tree], t.s("dst"), Conflict::Replace, opts()));
    assert_eq!(sink.wait_terminal(id, 30), JobState::Completed);
    assert!(same_content(&t.path().join("src/tree/a.txt"), &t.path().join("dst/tree/a.txt")));
    no_leftovers(t.path());
    eng.shutdown();
}

#[test]
fn copying_a_folder_into_itself_is_rejected() {
    let t = TempDir::new("self");
    make_file(&t.path().join("tree/a.txt"), 10, 1);
    fs::create_dir_all(t.path().join("tree/inner")).unwrap();
    let sink = Arc::new(TestSink::default());
    let eng = new_engine(&t.path().join("j"), plain_host(), sink.clone());
    let id = eng.submit(paths_job(
        JobKind::Copy,
        vec![t.s("tree")],
        t.s("tree/inner"),
        Conflict::KeepBoth,
        opts(),
    ));
    let (state, detail) = sink.wait_for(id, |s, _| s.is_terminal(), 10).unwrap();
    assert_eq!(state, JobState::Failed);
    assert_eq!(detail.code, Code::Invalid);
    eng.shutdown();
}

#[test]
fn checksum_mismatch_never_deletes_the_source() {
    let t = TempDir::new("corrupt");
    let src = t.path().join("src/data.bin");
    make_file(&src, 2 * 1024 * 1024, 11);
    fs::create_dir_all(t.path().join("dst")).unwrap();

    let fault = Fault::new();
    fault.corrupt.store(true, Ordering::SeqCst); // the "stick" silently flips a byte per write
    let sink = Arc::new(TestSink::default());
    let eng = new_engine(&t.path().join("j"), fault_host(&fault), sink.clone());
    let o = Options {
        fast_rename: false,
        ..opts()
    };
    let id = eng.submit(paths_job(
        JobKind::Move,
        vec![src.to_string_lossy().into_owned()],
        t.s("dst"),
        Conflict::KeepBoth,
        o,
    ));
    assert_eq!(sink.wait_terminal(id, 30), JobState::CompletedWithErrors);
    assert!(src.exists(), "source must survive a failed verification");
    assert!(!t.path().join("dst/data.bin").exists(), "corrupt copy must not be published");
    no_leftovers(t.path());
    let f = sink.failures.lock().unwrap();
    assert_eq!(f.len(), 1);
    assert_eq!(f[0].1, Code::VerifyMismatch);
}

#[test]
fn unplug_mid_transfer_resumes_from_committed_offset() {
    let t = TempDir::new("unplug");
    let src = t.path().join("src/video.bin");
    let size = 8 * 1024 * 1024 + 123;
    make_file(&src, size, 21);
    let orig = t.path().join("orig.bin");
    fs::copy(&src, &orig).unwrap();
    fs::create_dir_all(t.path().join("dst")).unwrap();

    let fault = Fault::new();
    fault.fail_after.store(3 * 1024 * 1024, Ordering::SeqCst); // unplugged after ~3 MiB
    let sink = Arc::new(TestSink::default());
    let eng = new_engine(&t.path().join("j"), fault_host(&fault), sink.clone());
    let o = Options {
        fast_rename: false,
        ..opts()
    };
    let id = eng.submit(paths_job(
        JobKind::Move,
        vec![src.to_string_lossy().into_owned()],
        t.s("dst"),
        Conflict::KeepBoth,
        o,
    ));

    sink.wait_for(id, |s, _| s == JobState::WaitingDevice, 20)
        .expect("engine should report that it is waiting for the device");
    assert!(src.exists(), "source untouched while the device is away");

    // "re-plug"
    let writes_before = fault.write_offsets.lock().unwrap().len();
    fault.heal();
    eng.resume_disconnected();

    assert_eq!(sink.wait_terminal(id, 60), JobState::Completed);
    assert!(same_content(&orig, &t.path().join("dst/video.bin")));
    assert!(!src.exists());
    no_leftovers(t.path());

    // Resumed, not restarted: the first write after re-plug must be well past offset 0.
    let offsets = fault.write_offsets.lock().unwrap().clone();
    let first_after = offsets[writes_before];
    assert!(
        first_after >= 2 * 1024 * 1024,
        "transfer restarted from {first_after} instead of resuming"
    );
    eng.shutdown();
}

#[test]
fn retries_exhausted_parks_job_then_resume_completes() {
    let t = TempDir::new("park");
    let src = t.path().join("src/a.bin");
    make_file(&src, 4 * 1024 * 1024, 5);
    let orig = t.path().join("orig.bin");
    fs::copy(&src, &orig).unwrap();
    fs::create_dir_all(t.path().join("dst")).unwrap();

    let fault = Fault::new();
    fault.fail_after.store(1024 * 1024, Ordering::SeqCst);
    let sink = Arc::new(TestSink::default());
    let eng = new_engine(&t.path().join("j"), fault_host(&fault), sink.clone());
    let o = Options {
        fast_rename: false,
        max_retries: 1,
        ..opts()
    };
    let id = eng.submit(paths_job(
        JobKind::Move,
        vec![src.to_string_lossy().into_owned()],
        t.s("dst"),
        Conflict::KeepBoth,
        o,
    ));
    let (_, d) = sink
        .wait_for(id, |s, d| s == JobState::Paused && d.a == PauseReason::Disconnected as i32, 30)
        .expect("job should be parked as Paused(Disconnected)");
    assert_eq!(d.code, Code::DeviceDisconnected);
    assert!(t.path().join("j/job-1.fmj").exists(), "journal kept while parked");
    assert!(src.exists());

    fault.heal();
    eng.resume_disconnected();
    assert_eq!(sink.wait_terminal(id, 60), JobState::Completed);
    assert!(same_content(&orig, &t.path().join("dst/a.bin")));
    assert!(!src.exists());
    assert!(!t.path().join("j/job-1.fmj").exists());
    eng.shutdown();
}

#[test]
fn journal_recovery_after_process_restart() {
    let t = TempDir::new("recover");
    let src = t.path().join("src/a.bin");
    make_file(&src, 5 * 1024 * 1024 + 11, 8);
    make_file(&t.path().join("src/b.bin"), 100_000, 9);
    let orig = t.path().join("orig.bin");
    fs::copy(&src, &orig).unwrap();
    fs::create_dir_all(t.path().join("dst")).unwrap();
    let journal = t.path().join("j");

    let fault = Fault::new();
    fault.fail_after.store(2 * 1024 * 1024, Ordering::SeqCst);
    let sink = Arc::new(TestSink::default());
    let eng = new_engine(&journal, fault_host(&fault), sink.clone());
    let o = Options {
        fast_rename: false,
        max_retries: 1,
        ..opts()
    };
    let id = eng.submit(paths_job(
        JobKind::Move,
        vec![src.to_string_lossy().into_owned(), t.s("src/b.bin")],
        t.s("dst"),
        Conflict::KeepBoth,
        o,
    ));
    sink.wait_for(id, |s, d| s == JobState::Paused && d.a == PauseReason::Disconnected as i32, 30)
        .expect("parked");
    eng.shutdown(); // "process dies"
    drop(eng);

    // ---- new process
    let sink2 = Arc::new(TestSink::default());
    let eng2 = new_engine(&journal, plain_host(), sink2.clone());
    let ids = eng2.recover();
    assert_eq!(ids, vec![id]);
    let (s, d) = sink2.wait_for(id, |_, _| true, 5).unwrap();
    assert_eq!(s, JobState::Paused);
    assert_eq!(d.a, PauseReason::Recovered as i32);
    assert!(src.exists());

    eng2.resume(id);
    assert_eq!(sink2.wait_terminal(id, 60), JobState::Completed);
    assert!(same_content(&orig, &t.path().join("dst/a.bin")));
    assert_eq!(fs::read(t.path().join("dst/b.bin")).unwrap().len(), 100_000);
    assert!(!src.exists());
    assert!(!t.path().join("src/b.bin").exists());
    no_leftovers(t.path());
    assert!(!journal.join(format!("job-{id}.fmj")).exists());
    eng2.shutdown();
}

#[test]
fn pause_resume_and_cancel() {
    let t = TempDir::new("pause");
    let src = t.path().join("src/p.bin");
    make_file(&src, 12 * 1024 * 1024, 4);
    fs::create_dir_all(t.path().join("dst")).unwrap();

    let fault = Fault::new();
    fault.delay_us.store(8000, Ordering::SeqCst); // ~24 chunks * 8 ms
    let sink = Arc::new(TestSink::default());
    let eng = new_engine(&t.path().join("j"), fault_host(&fault), sink.clone());
    let id = eng.submit(paths_job(
        JobKind::Copy,
        vec![src.to_string_lossy().into_owned()],
        t.s("dst"),
        Conflict::KeepBoth,
        opts(),
    ));
    sink.wait_for(id, |s, _| s == JobState::Running, 10).unwrap();

    eng.pause(id);
    std::thread::sleep(Duration::from_millis(150)); // let in-flight chunk finish
    let w1 = fault.written.load(Ordering::SeqCst);
    std::thread::sleep(Duration::from_millis(300));
    let w2 = fault.written.load(Ordering::SeqCst);
    assert_eq!(w1, w2, "no bytes may be written while paused");
    assert_eq!(eng.state(id), Some(JobState::Paused));

    eng.resume(id);
    assert_eq!(sink.wait_terminal(id, 60), JobState::Completed);
    assert!(same_content(&src, &t.path().join("dst/p.bin")));

    // cancel mid-way
    let id2 = eng.submit(paths_job(
        JobKind::Copy,
        vec![src.to_string_lossy().into_owned()],
        t.s("dst2"),
        Conflict::KeepBoth,
        opts(),
    ));
    sink.wait_for(id2, |s, _| s == JobState::Running, 10).unwrap();
    std::thread::sleep(Duration::from_millis(40));
    eng.cancel(id2);
    assert_eq!(sink.wait_terminal(id2, 20), JobState::Cancelled);
    assert!(src.exists());
    assert!(!t.path().join("dst2/p.bin").exists());
    no_leftovers(t.path());
    eng.shutdown();
}

/// `content://` endpoints go through the UriProvider (fd handed over like ParcelFileDescriptor.detachFd()).
struct FakeSaf {
    root: PathBuf,
    opened: AtomicU64,
    deleted: Mutex<Vec<String>>,
}

impl FakeSaf {
    fn real(&self, uri: &str) -> PathBuf {
        self.root.join(uri.trim_start_matches("content://fake/"))
    }
}

impl UriProvider for FakeSaf {
    fn open_fd(&self, uri: &str, mode: OpenMode) -> io::Result<std::os::unix::io::RawFd> {
        self.opened.fetch_add(1, Ordering::SeqCst);
        let p = self.real(uri);
        let mut oo = fs::OpenOptions::new();
        match mode {
            OpenMode::Read => oo.read(true),
            OpenMode::ReadWrite => oo.read(true).write(true),
            OpenMode::ReadWriteTruncate => oo.read(true).write(true).truncate(true),
        };
        Ok(oo.open(p)?.into_raw_fd())
    }
    fn delete(&self, uri: &str) -> io::Result<()> {
        self.deleted.lock().unwrap().push(uri.to_string());
        fs::remove_file(self.real(uri))
    }
}

#[test]
fn saf_style_content_uri_move_via_raw_fd() {
    let t = TempDir::new("saf");
    make_file(&t.path().join("tree/in/doc.bin"), 2 * 1024 * 1024 + 3, 33);
    let orig = t.path().join("orig.bin");
    fs::copy(t.path().join("tree/in/doc.bin"), &orig).unwrap();
    fs::write(t.path().join("tree/out/doc.bin").tap_create(), b"").unwrap(); // doc created by the host

    let saf = Arc::new(FakeSaf {
        root: t.path().join("tree"),
        opened: AtomicU64::new(0),
        deleted: Mutex::new(vec![]),
    });
    let sink = Arc::new(TestSink::default());
    let host: Arc<dyn Host> = Arc::new(FsHost::new(Some(saf.clone())));
    let eng = new_engine(&t.path().join("j"), host, sink.clone());
    let id = eng.submit(JobSpec {
        kind: JobKind::Move,
        plan: Plan::Tasks {
            tasks: vec![TaskSpec {
                src: "content://fake/in/doc.bin".into(),
                dst: "content://fake/out/doc.bin".into(),
                name: "doc.bin".into(),
                size: 2 * 1024 * 1024 + 3,
                cleanup_dst: true,
            }],
        },
        conflict: Conflict::KeepBoth,
        opts: opts(),
    });
    assert_eq!(sink.wait_terminal(id, 30), JobState::Completed);
    assert!(same_content(&orig, &t.path().join("tree/out/doc.bin")));
    assert!(!t.path().join("tree/in/doc.bin").exists());
    assert_eq!(saf.deleted.lock().unwrap().as_slice(), ["content://fake/in/doc.bin"]);
    assert!(saf.opened.load(Ordering::SeqCst) >= 2);
    eng.shutdown();
}

trait TapCreate {
    fn tap_create(self) -> PathBuf;
}

impl TapCreate for PathBuf {
    fn tap_create(self) -> PathBuf {
        fs::create_dir_all(self.parent().unwrap()).unwrap();
        self
    }
}
