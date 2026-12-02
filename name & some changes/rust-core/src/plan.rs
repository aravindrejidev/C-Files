//! Turning a user request into a flat list of file tasks.
//!
//! Two flavours:
//!
//! * [`expand_paths`] – the Rust side walks real directories (fast path, no JNI chatter).
//! * [`resolve_task_dsts`] – Kotlin already enumerated the work (needed when a SAF tree is
//!   involved); Rust only applies the conflict policy to path destinations.

use std::collections::HashSet;
use std::fs;
use std::path::{Path, PathBuf};

use crate::control::Control;
use crate::error::{Code, TaskError};
use crate::host::{is_uri, same_device, same_file, short_name};

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum JobKind {
    Copy = 0,
    Move = 1,
}

impl JobKind {
    pub fn from_i32(v: i32) -> JobKind {
        if v == 1 {
            JobKind::Move
        } else {
            JobKind::Copy
        }
    }
}

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Conflict {
    Skip = 0,
    Replace = 1,
    KeepBoth = 2,
}

impl Conflict {
    pub fn from_i32(v: i32) -> Conflict {
        match v {
            0 => Conflict::Skip,
            1 => Conflict::Replace,
            _ => Conflict::KeepBoth,
        }
    }
}

/// A file task supplied explicitly by the host.
#[derive(Clone, Debug)]
pub struct TaskSpec {
    pub src: String,
    pub dst: String,
    pub name: String,
    pub size: u64,
    /// The host created `dst` (a SAF document) just for this transfer, so the
    /// engine may delete it again when the transfer is cancelled / fails.
    pub cleanup_dst: bool,
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum TaskState {
    Pending,
    Done,
    Skipped,
    Failed,
}

#[derive(Clone, Debug)]
pub struct TaskRec {
    pub src: String,
    pub dst: String,
    pub name: String,
    pub size: u64,
    pub cleanup_dst: bool,
    pub state: TaskState,
    /// Bytes of `dst` that are known to be flushed to the device.
    pub committed: u64,
    pub src_mtime: i64,
    /// Bytes of this task currently included in the job's `bytes_done`.
    pub counted: u64,
    /// Bytes of this task currently included in the job's `verified_bytes`.
    pub vcounted: u64,
}

impl TaskRec {
    pub fn new(src: String, dst: String, name: String, size: u64, cleanup_dst: bool) -> Self {
        TaskRec {
            src,
            dst,
            name,
            size,
            cleanup_dst,
            state: TaskState::Pending,
            committed: 0,
            src_mtime: 0,
            counted: 0,
            vcounted: 0,
        }
    }

    pub fn is_finished(&self) -> bool {
        self.state != TaskState::Pending
    }
}

#[derive(Default)]
pub struct Expanded {
    pub tasks: Vec<TaskRec>,
    /// Move only: source directories, children before parents.
    pub src_dirs: Vec<String>,
    /// Items handled instantly during planning (whole-folder rename on the same volume).
    pub instant_files: u64,
    /// Items skipped (conflict policy, symlinks, special files, same location).
    pub skipped: u64,
}

enum Resolved {
    Use(PathBuf),
    Skip,
}

fn exists(p: &Path) -> bool {
    fs::symlink_metadata(p).is_ok()
}

fn split_name(name: &str, is_dir: bool) -> (String, String) {
    if !is_dir {
        if let Some(i) = name.rfind('.') {
            if i > 0 && i + 1 < name.len() {
                return (name[..i].to_string(), name[i..].to_string());
            }
        }
    }
    (name.to_string(), String::new())
}

/// "name (1).ext", "name (2).ext", ... first free one.
fn unique_path(dst: &Path, is_dir: bool, reserved: &mut HashSet<PathBuf>) -> PathBuf {
    let parent = dst.parent().map(Path::to_path_buf).unwrap_or_default();
    let name = dst
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_default();
    let (stem, ext) = split_name(&name, is_dir);
    let mut n = 1u32;
    loop {
        let cand = parent.join(format!("{stem} ({n}){ext}"));
        if !exists(&cand) && !reserved.contains(&cand) {
            reserved.insert(cand.clone());
            return cand;
        }
        n += 1;
    }
}

fn resolve_file_dst(
    dst: PathBuf,
    src: Option<&Path>,
    kind: JobKind,
    conflict: Conflict,
    reserved: &mut HashSet<PathBuf>,
) -> Resolved {
    if let Some(s) = src {
        if same_file(s, &dst) {
            return match kind {
                JobKind::Move => Resolved::Skip,
                JobKind::Copy => Resolved::Use(unique_path(&dst, false, reserved)),
            };
        }
    }
    if reserved.contains(&dst) {
        // Two sources of this job map to the same name: never overwrite one with the other.
        return Resolved::Use(unique_path(&dst, false, reserved));
    }
    if !exists(&dst) {
        reserved.insert(dst.clone());
        return Resolved::Use(dst);
    }
    match conflict {
        Conflict::Skip => Resolved::Skip,
        Conflict::Replace => {
            let is_dir = fs::symlink_metadata(&dst).map(|m| m.is_dir()).unwrap_or(false);
            if is_dir {
                Resolved::Use(unique_path(&dst, false, reserved))
            } else {
                reserved.insert(dst.clone());
                Resolved::Use(dst)
            }
        }
        Conflict::KeepBoth => Resolved::Use(unique_path(&dst, false, reserved)),
    }
}

fn file_name_string(p: &Path) -> String {
    p.file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_default()
}

fn io_err(e: std::io::Error, ctx: &str) -> TaskError {
    TaskError::from_io_stream(&e, ctx)
}

/// Walk `sources`, create destination folders, and return the file tasks.
pub fn expand_paths(
    kind: JobKind,
    sources: &[String],
    dest_dir: &str,
    conflict: Conflict,
    ctl: &Control,
    scan_cb: &mut dyn FnMut(u64, u64),
) -> Result<Expanded, TaskError> {
    let dest = Path::new(dest_dir);
    fs::create_dir_all(dest).map_err(|e| io_err(e, "create destination"))?;
    let dest_canon = fs::canonicalize(dest).map_err(|e| io_err(e, "resolve destination"))?;

    let mut out = Expanded::default();
    let mut reserved: HashSet<PathBuf> = HashSet::new();
    let mut files_found = 0u64;
    let mut bytes_found = 0u64;

    for s in sources {
        ctl.checkpoint().map_err(|_| TaskError::Cancelled)?;
        let sp = Path::new(s);
        let md = match fs::symlink_metadata(sp) {
            Ok(m) => m,
            Err(e) => {
                return Err(TaskError::from_io(&e, &format!("source '{}'", short_name(s))));
            }
        };
        let name = file_name_string(sp);
        if name.is_empty() {
            return Err(TaskError::invalid(format!("Invalid source path: {s}")));
        }
        if md.file_type().is_symlink() || !(md.is_dir() || md.is_file()) {
            out.skipped += 1;
            continue;
        }

        if md.is_dir() {
            let sp_canon = fs::canonicalize(sp).map_err(|e| io_err(e, "resolve source"))?;
            if dest_canon.starts_with(&sp_canon) {
                return Err(TaskError::invalid(format!(
                    "Cannot {} the folder '{}' into itself",
                    if kind == JobKind::Move { "move" } else { "copy" },
                    name
                )));
            }
            let mut dst_root = dest.join(&name);
            if same_file(sp, &dst_root) {
                if kind == JobKind::Move {
                    out.skipped += 1;
                    continue;
                }
                dst_root = unique_path(&dst_root, true, &mut reserved);
            } else if let Ok(m) = fs::symlink_metadata(&dst_root) {
                if !m.is_dir() {
                    dst_root = unique_path(&dst_root, true, &mut reserved);
                }
            }
            // Whole-folder rename: instant, atomic, nothing to copy or verify.
            if kind == JobKind::Move && !exists(&dst_root) && same_device(sp, dest) {
                if fs::rename(sp, &dst_root).is_ok() {
                    out.instant_files += 1;
                    continue;
                }
            }
            walk_dir(
                kind,
                conflict,
                sp,
                &dst_root,
                &mut reserved,
                &mut out,
                ctl,
                &mut files_found,
                &mut bytes_found,
                scan_cb,
            )?;
        } else {
            match resolve_file_dst(dest.join(&name), Some(sp), kind, conflict, &mut reserved) {
                Resolved::Skip => out.skipped += 1,
                Resolved::Use(d) => {
                    files_found += 1;
                    bytes_found += md.len();
                    out.tasks.push(TaskRec::new(
                        s.clone(),
                        d.to_string_lossy().into_owned(),
                        name,
                        md.len(),
                        false,
                    ));
                    scan_cb(files_found, bytes_found);
                }
            }
        }
    }

    out.src_dirs.reverse(); // children before parents
    Ok(out)
}

#[allow(clippy::too_many_arguments)]
fn walk_dir(
    kind: JobKind,
    conflict: Conflict,
    src_root: &Path,
    dst_root: &Path,
    reserved: &mut HashSet<PathBuf>,
    out: &mut Expanded,
    ctl: &Control,
    files_found: &mut u64,
    bytes_found: &mut u64,
    scan_cb: &mut dyn FnMut(u64, u64),
) -> Result<(), TaskError> {
    let mut stack: Vec<(PathBuf, PathBuf)> = vec![(src_root.to_path_buf(), dst_root.to_path_buf())];
    let mut since_cb = 0u32;
    while let Some((sd, dd)) = stack.pop() {
        ctl.checkpoint().map_err(|_| TaskError::Cancelled)?;
        fs::create_dir_all(&dd).map_err(|e| io_err(e, "create folder"))?;
        if kind == JobKind::Move {
            out.src_dirs.push(sd.to_string_lossy().into_owned());
        }
        let rd = fs::read_dir(&sd).map_err(|e| io_err(e, &format!("read folder '{}'", file_name_string(&sd))))?;
        for ent in rd {
            let ent = ent.map_err(|e| io_err(e, "read folder entry"))?;
            let ft = match ent.file_type() {
                Ok(t) => t,
                Err(_) => {
                    out.skipped += 1;
                    continue;
                }
            };
            let name = ent.file_name();
            if ft.is_symlink() {
                out.skipped += 1;
            } else if ft.is_dir() {
                stack.push((ent.path(), dd.join(&name)));
            } else if ft.is_file() {
                let size = ent.metadata().map(|m| m.len()).unwrap_or(0);
                let sp = ent.path();
                match resolve_file_dst(dd.join(&name), Some(&sp), kind, conflict, reserved) {
                    Resolved::Skip => out.skipped += 1,
                    Resolved::Use(d) => {
                        *files_found += 1;
                        *bytes_found += size;
                        out.tasks.push(TaskRec::new(
                            sp.to_string_lossy().into_owned(),
                            d.to_string_lossy().into_owned(),
                            name.to_string_lossy().into_owned(),
                            size,
                            false,
                        ));
                        since_cb += 1;
                        if since_cb >= 256 {
                            since_cb = 0;
                            scan_cb(*files_found, *bytes_found);
                        }
                    }
                }
            } else {
                out.skipped += 1;
            }
        }
    }
    scan_cb(*files_found, *bytes_found);
    Ok(())
}

/// Host-provided task list: apply the conflict policy to *path* destinations.
/// `content://` destinations were created by the host and are used as-is.
pub fn resolve_task_dsts(
    kind: JobKind,
    specs: Vec<TaskSpec>,
    conflict: Conflict,
) -> Result<Expanded, TaskError> {
    let mut out = Expanded::default();
    let mut reserved: HashSet<PathBuf> = HashSet::new();
    for s in specs {
        if s.src.is_empty() || s.dst.is_empty() {
            return Err(TaskError::fatal(Code::Invalid, "Empty source or destination"));
        }
        if is_uri(&s.dst) {
            out.tasks
                .push(TaskRec::new(s.src, s.dst, s.name, s.size, s.cleanup_dst));
            continue;
        }
        let src_path = if is_uri(&s.src) { None } else { Some(PathBuf::from(&s.src)) };
        match resolve_file_dst(PathBuf::from(&s.dst), src_path.as_deref(), kind, conflict, &mut reserved) {
            Resolved::Skip => out.skipped += 1,
            Resolved::Use(d) => {
                let dst = d.to_string_lossy().into_owned();
                let name = if s.name.is_empty() { file_name_string(&d) } else { s.name };
                out.tasks.push(TaskRec::new(s.src, dst, name, s.size, false));
            }
        }
    }
    Ok(out)
}
