//! The single-file copy/move state machine.
//!
//! ```text
//! open src ─ open dst(.fmpart) ─ [resume: compare dst prefix with src byte-for-byte]
//!    └─ pipelined copy: reader thread (read + BLAKE3 hash) ──► writer (pwrite, fsync every N MiB,
//!       journal commit)
//!    └─ fsync, drop page cache, re-read dst, BLAKE3 must equal the source hash
//!    └─ source unchanged? ─ rename .fmpart → final ─ (Move only) delete source
//! ```
//!
//! The source is deleted **only** after the destination has been flushed, re-read from the
//! media and its BLAKE3 digest matched the digest computed while reading the source.

use std::fs;
use std::path::Path;
use std::sync::mpsc;

use crate::control::Control;
use crate::error::{Code, TaskError};
use crate::events::Phase;
use crate::hash::Hasher;
use crate::host::{
    is_uri, mkdirs, open_error, read_full_at, same_device, Host, OpenMode, RandomAccess,
};
use crate::options::Options;
use crate::plan::{JobKind, TaskRec};

/// Callbacks into the job runner (stats, journal, throttled progress).
pub trait TaskHooks: Send + Sync {
    fn adjust_done(&self, delta: i64);
    fn adjust_verified(&self, delta: i64);
    fn adjust_total(&self, delta: i64);
    /// Called after every chunk written/verified; lets the runner see forward progress.
    fn activity(&self);
    /// May emit a throttled progress event.
    fn tick(&self, phase: Phase, name: &str);
    fn commit(&self, idx: usize, committed: u64, src_mtime: i64);
}

pub struct TaskCtx<'a> {
    pub host: &'a dyn Host,
    pub ctl: &'a Control,
    pub opts: &'a Options,
    pub kind: JobKind,
    pub hooks: &'a dyn TaskHooks,
}

#[derive(Debug, PartialEq, Eq)]
pub enum Outcome {
    Done,
    /// Move: the copy is complete and verified, but the source could not be deleted.
    CopiedSourceKept(String),
}

/// Internal failure: either a plain error, or "start this file over from byte 0".
enum Fail {
    Task(TaskError),
    Restart(Code, String),
}

impl From<TaskError> for Fail {
    fn from(e: TaskError) -> Self {
        Fail::Task(e)
    }
}

enum Msg {
    Chunk { buf: Vec<u8>, len: usize },
    Err(Fail),
    Eof,
}

fn cp(ctx: &TaskCtx) -> Result<(), TaskError> {
    ctx.ctl.checkpoint().map_err(|_| TaskError::Cancelled)
}

fn set_counted(ctx: &TaskCtx, t: &mut TaskRec, new: u64) {
    let d = new as i64 - t.counted as i64;
    if d != 0 {
        ctx.hooks.adjust_done(d);
        t.counted = new;
    }
}

fn set_vcounted(ctx: &TaskCtx, t: &mut TaskRec, new: u64) {
    let d = new as i64 - t.vcounted as i64;
    if d != 0 {
        ctx.hooks.adjust_verified(d);
        t.vcounted = new;
    }
}

fn reset_progress(ctx: &TaskCtx, t: &mut TaskRec) {
    t.committed = 0;
    set_counted(ctx, t, 0);
    set_vcounted(ctx, t, 0);
}

pub fn part_path(dst: &str) -> String {
    format!("{dst}.fmpart")
}

/// Remove whatever partial output this task left behind (cancel / fatal failure only).
pub fn cleanup_partial(host: &dyn Host, t: &TaskRec) {
    if is_uri(&t.dst) {
        if t.cleanup_dst {
            let _ = host.remove(&t.dst);
        }
    } else {
        let _ = host.remove(&part_path(&t.dst));
    }
}

fn try_fast_rename(src: &str, dst: &str) -> bool {
    let (s, d) = (Path::new(src), Path::new(dst));
    let Some(parent) = d.parent() else {
        return false;
    };
    if fs::create_dir_all(parent).is_err() || !same_device(s, parent) {
        return false;
    }
    if let Ok(m) = fs::symlink_metadata(d) {
        if m.is_dir() {
            return false;
        }
    }
    fs::rename(s, d).is_ok()
}

/// Copy (or move) one file. Safe to call again after a retryable error: it resumes from
/// the last committed offset.
pub fn run_task(ctx: &TaskCtx, idx: usize, t: &mut TaskRec) -> Result<Outcome, TaskError> {
    cp(ctx)?;
    let src_is_path = !is_uri(&t.src);
    let dst_is_path = !is_uri(&t.dst);

    // Same-volume move: one atomic rename, nothing to copy, verify or delete.
    if ctx.kind == JobKind::Move
        && ctx.opts.fast_rename
        && src_is_path
        && dst_is_path
        && t.committed == 0
        && try_fast_rename(&t.src, &t.dst)
    {
        set_counted(ctx, t, t.size);
        ctx.hooks.activity();
        return Ok(Outcome::Done);
    }

    let mut restarts = 0u32;
    loop {
        match copy_once(ctx, idx, t) {
            Ok(()) => break,
            Err(Fail::Task(e)) => {
                // A previous run may have finished the move but crashed before journaling it.
                if let TaskError::Failed {
                    code: Code::NotFound,
                    ..
                } = &e
                {
                    if ctx.kind == JobKind::Move
                        && dst_is_path
                        && t.size > 0
                        && t.committed == t.size
                        && fs::metadata(&t.dst).map(|m| m.len() == t.size).unwrap_or(false)
                    {
                        set_counted(ctx, t, t.size);
                        return Ok(Outcome::Done);
                    }
                }
                return Err(e);
            }
            Err(Fail::Restart(code, msg)) => {
                if restarts >= ctx.opts.verify_retries {
                    return Err(TaskError::fatal(code, msg));
                }
                restarts += 1;
                reset_progress(ctx, t);
            }
        }
    }

    if ctx.kind == JobKind::Move {
        match ctx.host.remove(&t.src) {
            Ok(()) => {}
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => {}
            Err(e) => {
                return Ok(Outcome::CopiedSourceKept(format!(
                    "Copied and verified, but the original could not be deleted: {e}"
                )));
            }
        }
    }
    Ok(Outcome::Done)
}

fn copy_once(ctx: &TaskCtx, idx: usize, t: &mut TaskRec) -> Result<(), Fail> {
    let opts = ctx.opts;
    let dst_is_path = !is_uri(&t.dst);

    let src = ctx
        .host
        .open(&t.src, OpenMode::Read)
        .map_err(|e| open_error(&e, &t.src, "open source"))?;
    let size = src
        .len()
        .map_err(|e| TaskError::from_io_stream(&e, "stat source"))?;
    let mtime = src.mtime_ms().unwrap_or(0);

    // The journal is only trusted while the source is demonstrably the same file.
    if t.committed > 0 && (t.size != size || (t.src_mtime != 0 && t.src_mtime != mtime)) {
        reset_progress(ctx, t);
    }
    if size != t.size {
        ctx.hooks.adjust_total(size as i64 - t.size as i64);
        t.size = size;
    }
    t.src_mtime = mtime;

    let part = if dst_is_path {
        if let Some(parent) = Path::new(&t.dst).parent() {
            mkdirs(parent)?;
        }
        part_path(&t.dst)
    } else {
        t.dst.clone()
    };
    let mode = if t.committed > 0 {
        OpenMode::ReadWrite
    } else {
        OpenMode::ReadWriteTruncate
    };
    let dst = ctx
        .host
        .open(&part, mode)
        .map_err(|e| open_error(&e, &part, "open destination"))?;
    let chunk = opts.chunk_size;

    let mut hasher = Hasher::new();
    let mut offset = 0u64;
    let mut compared_full = false;
    if t.committed > 0 {
        let limit = t.committed.min(size);
        let good = revalidate_prefix(ctx, t, &*src, &*dst, limit, chunk, &mut hasher)?;
        offset = good;
        compared_full = good == size && size > 0;
        t.committed = good;
    }
    set_counted(ctx, t, offset);
    set_vcounted(ctx, t, 0);

    let hasher = pump(ctx, idx, t, &*src, &*dst, offset, size, hasher)?;

    // Flush, trim any stale tail left over from an older attempt, commit.
    dst.sync()
        .map_err(|e| TaskError::from_io_stream(&e, "flush destination"))?;
    dst.set_len(size)
        .map_err(|e| TaskError::from_io_stream(&e, "resize destination"))?;
    t.committed = size;
    ctx.hooks.commit(idx, size, t.src_mtime);
    let expected = hasher.finalize();

    if opts.verify && !compared_full {
        // Read back from the media, not from the page cache.
        dst.drop_cache();
        let len = dst
            .len()
            .map_err(|e| TaskError::from_io_stream(&e, "stat destination"))?;
        if len != size {
            return Err(Fail::Restart(
                Code::VerifyMismatch,
                format!("Destination size differs ({len} != {size} bytes)"),
            ));
        }
        let actual = hash_back(ctx, t, &*dst, size, chunk)?;
        if actual != expected {
            return Err(Fail::Restart(
                Code::VerifyMismatch,
                format!("Checksum mismatch after copying '{}'", t.name),
            ));
        }
    }

    // Was the source modified while we were reading it?
    let size2 = src.len().unwrap_or(size);
    let mtime2 = src.mtime_ms().unwrap_or(mtime);
    if size2 != size || (mtime != 0 && mtime2 != mtime) {
        return Err(Fail::Restart(
            Code::SourceChanged,
            format!("'{}' changed while it was being copied", t.name),
        ));
    }

    if dst_is_path {
        drop(dst);
        fs::rename(&part, &t.dst)
            .map_err(|e| TaskError::from_io_stream(&e, "finalize destination file"))?;
    }
    ctx.hooks.activity();
    Ok(())
}

/// Compare the already-written prefix of the destination with the source, chunk by chunk.
/// Returns the (chunk aligned) offset up to which both are identical; `hasher` has been fed
/// exactly that prefix of the source.
fn revalidate_prefix(
    ctx: &TaskCtx,
    t: &mut TaskRec,
    src: &dyn RandomAccess,
    dst: &dyn RandomAccess,
    committed: u64,
    chunk: usize,
    hasher: &mut Hasher,
) -> Result<u64, Fail> {
    let dst_len = dst
        .len()
        .map_err(|e| TaskError::from_io_stream(&e, "stat destination"))?;
    let limit = committed.min(dst_len);
    let mut sbuf = vec![0u8; chunk];
    let mut dbuf = vec![0u8; chunk];
    let mut off = 0u64;
    while off < limit {
        cp(ctx)?;
        let want = (limit - off).min(chunk as u64) as usize;
        let n1 = read_full_at(src, &mut sbuf[..want], off)
            .map_err(|e| TaskError::from_io_stream(&e, "read source"))?;
        let n2 = read_full_at(dst, &mut dbuf[..want], off)
            .map_err(|e| TaskError::from_io_stream(&e, "read destination"))?;
        if n1 != want || n2 != want || sbuf[..want] != dbuf[..want] {
            break;
        }
        hasher.update(&sbuf[..want]);
        off += want as u64;
        ctx.hooks.activity();
        ctx.hooks.tick(Phase::Verifying, &t.name);
    }
    Ok(off)
}

fn hash_back(
    ctx: &TaskCtx,
    t: &mut TaskRec,
    dst: &dyn RandomAccess,
    size: u64,
    chunk: usize,
) -> Result<blake3::Hash, Fail> {
    let mut h = Hasher::new();
    let mut buf = vec![0u8; chunk];
    let mut off = 0u64;
    while off < size {
        cp(ctx)?;
        let want = (size - off).min(chunk as u64) as usize;
        let n = read_full_at(dst, &mut buf[..want], off)
            .map_err(|e| TaskError::from_io_stream(&e, "read back destination"))?;
        if n != want {
            return Err(Fail::Restart(
                Code::VerifyMismatch,
                "Destination is shorter than expected".to_string(),
            ));
        }
        h.update(&buf[..n]);
        off += n as u64;
        let v = t.vcounted + n as u64;
        set_vcounted(ctx, t, v);
        ctx.hooks.activity();
        ctx.hooks.tick(Phase::Verifying, &t.name);
    }
    Ok(h.finalize())
}

const PIPELINE_DEPTH: usize = 2;

#[allow(clippy::too_many_arguments)]
fn pump(
    ctx: &TaskCtx,
    idx: usize,
    t: &mut TaskRec,
    src: &dyn RandomAccess,
    dst: &dyn RandomAccess,
    start: u64,
    size: u64,
    hasher: Hasher,
) -> Result<Hasher, Fail> {
    let chunk = ctx.opts.chunk_size;
    let remaining = size.saturating_sub(start);

    // Small remainder (or empty file): no threads, one buffer.
    if remaining <= chunk as u64 {
        let mut hasher = hasher;
        if remaining > 0 {
            cp(ctx)?;
            let mut buf = vec![0u8; remaining as usize];
            let n = read_full_at(src, &mut buf, start)
                .map_err(|e| TaskError::from_io_stream(&e, "read source"))?;
            if n != buf.len() {
                return Err(Fail::Restart(
                    Code::SourceChanged,
                    format!("'{}' became shorter while it was being copied", t.name),
                ));
            }
            hasher.update(&buf);
            dst.write_all_at(&buf, start)
                .map_err(|e| TaskError::from_io_stream(&e, "write destination"))?;
            set_counted(ctx, t, size);
            ctx.hooks.activity();
            ctx.hooks.tick(Phase::Copying, &t.name);
        }
        return Ok(hasher);
    }

    std::thread::scope(|s| -> Result<Hasher, Fail> {
        let (full_tx, full_rx) = mpsc::sync_channel::<Msg>(PIPELINE_DEPTH);
        let (free_tx, free_rx) = mpsc::channel::<Vec<u8>>();
        for _ in 0..(PIPELINE_DEPTH + 2) {
            let _ = free_tx.send(vec![0u8; chunk]);
        }
        let name = t.name.clone();
        let reader = s.spawn(move || reader_loop(src, start, size, chunk, hasher, full_tx, free_rx, name));
        let res = writer_loop(ctx, idx, t, dst, start, &full_rx, &free_tx);
        // Unblock the reader no matter how the writer ended.
        drop(full_rx);
        drop(free_tx);
        let hasher = match reader.join() {
            Ok(h) => h,
            Err(_) => {
                return Err(Fail::Task(TaskError::internal("copy reader thread panicked")));
            }
        };
        res.map(|_| hasher)
    })
}

#[allow(clippy::too_many_arguments)]
fn reader_loop(
    src: &dyn RandomAccess,
    start: u64,
    size: u64,
    chunk: usize,
    mut hasher: Hasher,
    full_tx: mpsc::SyncSender<Msg>,
    free_rx: mpsc::Receiver<Vec<u8>>,
    name: String,
) -> Hasher {
    let mut off = start;
    while off < size {
        let mut buf = match free_rx.recv() {
            Ok(b) => b,
            Err(_) => return hasher,
        };
        let want = (size - off).min(chunk as u64) as usize;
        match read_full_at(src, &mut buf[..want], off) {
            Ok(n) if n == want => {
                hasher.update(&buf[..n]);
                off += n as u64;
                if full_tx.send(Msg::Chunk { buf, len: n }).is_err() {
                    return hasher;
                }
            }
            Ok(_) => {
                let _ = full_tx.send(Msg::Err(Fail::Restart(
                    Code::SourceChanged,
                    format!("'{name}' became shorter while it was being copied"),
                )));
                return hasher;
            }
            Err(e) => {
                let _ = full_tx.send(Msg::Err(Fail::Task(TaskError::from_io_stream(
                    &e,
                    "read source",
                ))));
                return hasher;
            }
        }
    }
    let _ = full_tx.send(Msg::Eof);
    hasher
}

fn writer_loop(
    ctx: &TaskCtx,
    idx: usize,
    t: &mut TaskRec,
    dst: &dyn RandomAccess,
    start: u64,
    full_rx: &mpsc::Receiver<Msg>,
    free_tx: &mpsc::Sender<Vec<u8>>,
) -> Result<(), Fail> {
    let mut off = start;
    let mut since_sync = 0u64;
    let sync_every = ctx.opts.sync_every;
    loop {
        cp(ctx)?;
        let msg = match full_rx.recv() {
            Ok(m) => m,
            Err(_) => {
                return Err(Fail::Task(TaskError::internal("copy reader stopped unexpectedly")));
            }
        };
        match msg {
            Msg::Eof => return Ok(()),
            Msg::Err(f) => {
                // The *source* failed (e.g. its USB stick was pulled). The destination is
                // still healthy, so persist what we have to resume further ahead.
                if dst.sync().is_ok() && off > t.committed {
                    t.committed = off;
                    ctx.hooks.commit(idx, off, t.src_mtime);
                }
                return Err(f);
            }
            Msg::Chunk { buf, len } => {
                dst.write_all_at(&buf[..len], off)
                    .map_err(|e| TaskError::from_io_stream(&e, "write destination"))?;
                off += len as u64;
                since_sync += len as u64;
                set_counted(ctx, t, off);
                ctx.hooks.activity();
                let _ = free_tx.send(buf);
                if since_sync >= sync_every {
                    dst.sync()
                        .map_err(|e| TaskError::from_io_stream(&e, "flush destination"))?;
                    t.committed = off;
                    ctx.hooks.commit(idx, off, t.src_mtime);
                    since_sync = 0;
                }
                ctx.hooks.tick(Phase::Copying, &t.name);
            }
        }
    }
}
