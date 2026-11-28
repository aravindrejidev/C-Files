//! Crash/unplug-safe transfer journal.
//!
//! One append-only, line-oriented text file per job (`job-<id>.fmj`) inside the
//! app-private journal directory:
//!
//! ```text
//! FMJ1
//! J <id> <copy|move>
//! O chunk=<n> sync=<n> verify=<0|1> retries=<n> interval=<n> rename=<0|1> vretries=<n>
//! D <src dir>                       (Move: dirs to remove at the end, children first)
//! T <idx> <size> <cleanup 0|1> <src> <dst> <name>
//! P <idx> <committed> <src_mtime>   (last one wins)
//! C <idx>   done        S <idx>  skipped       X <idx> <code>  failed
//! ```
//!
//! Strings are percent-escaped (`%`, TAB, CR, LF and control bytes) so every record is
//! one line. A torn last line (power loss) is simply ignored when loading.
//!
//! The journal is an *optimisation + UX* aid, never the only line of defence: when a
//! transfer resumes, the already written prefix of the destination is compared against
//! the source byte-for-byte, so even a stale or lost journal record cannot cause
//! corruption – it can only cost some re-copied data.

use std::fs::{self, File, OpenOptions};
use std::io::{self, Write};
use std::path::{Path, PathBuf};
use std::sync::Mutex;

use crate::events::JobId;
use crate::options::Options;
use crate::plan::{JobKind, TaskRec, TaskState};

pub struct Journal {
    path: PathBuf,
    file: Mutex<File>,
}

pub struct LoadedJob {
    pub id: JobId,
    pub kind: JobKind,
    pub opts: Options,
    pub tasks: Vec<TaskRec>,
    pub src_dirs: Vec<String>,
}

fn esc(s: &str) -> String {
    let mut o = String::with_capacity(s.len());
    for ch in s.chars() {
        match ch {
            '%' => o.push_str("%25"),
            '\t' => o.push_str("%09"),
            '\n' => o.push_str("%0A"),
            '\r' => o.push_str("%0D"),
            c if (c as u32) < 0x20 => o.push_str(&format!("%{:02X}", c as u32)),
            c => o.push(c),
        }
    }
    o
}

fn unesc(s: &str) -> String {
    let b = s.as_bytes();
    let mut out: Vec<u8> = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' && i + 2 < b.len() {
            let h = std::str::from_utf8(&b[i + 1..i + 3]).ok();
            if let Some(v) = h.and_then(|h| u8::from_str_radix(h, 16).ok()) {
                out.push(v);
                i += 3;
                continue;
            }
        }
        out.push(b[i]);
        i += 1;
    }
    String::from_utf8_lossy(&out).into_owned()
}

pub fn journal_path(dir: &Path, id: JobId) -> PathBuf {
    dir.join(format!("job-{id}.fmj"))
}

impl Journal {
    pub fn create(
        dir: &Path,
        id: JobId,
        kind: JobKind,
        opts: &Options,
        tasks: &[TaskRec],
        src_dirs: &[String],
    ) -> io::Result<Journal> {
        fs::create_dir_all(dir)?;
        let path = journal_path(dir, id);
        let tmp = path.with_extension("fmj.tmp");
        {
            let mut f = File::create(&tmp)?;
            let mut s = String::new();
            s.push_str("FMJ1\n");
            s.push_str(&format!(
                "J\t{}\t{}\n",
                id,
                if kind == JobKind::Move { "move" } else { "copy" }
            ));
            s.push_str(&format!(
                "O\tchunk={}\tsync={}\tverify={}\tretries={}\tinterval={}\trename={}\tvretries={}\n",
                opts.chunk_size,
                opts.sync_every,
                opts.verify as u8,
                opts.max_retries,
                opts.progress_interval_ms,
                opts.fast_rename as u8,
                opts.verify_retries
            ));
            for d in src_dirs {
                s.push_str(&format!("D\t{}\n", esc(d)));
            }
            for (i, t) in tasks.iter().enumerate() {
                s.push_str(&format!(
                    "T\t{}\t{}\t{}\t{}\t{}\t{}\n",
                    i,
                    t.size,
                    t.cleanup_dst as u8,
                    esc(&t.src),
                    esc(&t.dst),
                    esc(&t.name)
                ));
            }
            f.write_all(s.as_bytes())?;
            f.sync_all()?;
        }
        fs::rename(&tmp, &path)?;
        Self::open_append(path)
    }

    /// Re-open an existing journal (recovered job) for appending.
    pub fn open_append(path: PathBuf) -> io::Result<Journal> {
        let f = OpenOptions::new().append(true).open(&path)?;
        Ok(Journal {
            path,
            file: Mutex::new(f),
        })
    }

    fn append(&self, line: &str, sync: bool) {
        // Journal failures must never fail the transfer itself.
        if let Ok(mut f) = self.file.lock() {
            let _ = f.write_all(line.as_bytes());
            if sync {
                let _ = f.sync_data();
            }
        }
    }

    pub fn progress(&self, idx: usize, committed: u64, src_mtime: i64) {
        self.append(&format!("P\t{idx}\t{committed}\t{src_mtime}\n"), true);
    }

    pub fn done(&self, idx: usize) {
        self.append(&format!("C\t{idx}\n"), false);
    }

    pub fn skipped(&self, idx: usize) {
        self.append(&format!("S\t{idx}\n"), false);
    }

    pub fn failed(&self, idx: usize, code: i32) {
        self.append(&format!("X\t{idx}\t{code}\n"), false);
    }

    pub fn path(&self) -> &Path {
        &self.path
    }

    pub fn remove(self) {
        let _ = fs::remove_file(&self.path);
    }

    pub fn load(path: &Path) -> io::Result<Option<LoadedJob>> {
        let text = fs::read_to_string(path)?;
        let mut lines = text.lines();
        if lines.next() != Some("FMJ1") {
            return Ok(None);
        }
        let mut id: Option<JobId> = None;
        let mut kind = JobKind::Copy;
        let mut opts = Options::default();
        let mut tasks: Vec<TaskRec> = Vec::new();
        let mut dirs: Vec<String> = Vec::new();

        for line in lines {
            let f: Vec<&str> = line.split('\t').collect();
            match f.first().copied() {
                Some("J") if f.len() >= 3 => {
                    id = f[1].parse().ok();
                    kind = if f[2] == "move" { JobKind::Move } else { JobKind::Copy };
                }
                Some("O") => {
                    for kv in &f[1..] {
                        if let Some((k, v)) = kv.split_once('=') {
                            let n: u64 = v.parse().unwrap_or(0);
                            match k {
                                "chunk" if n > 0 => opts.chunk_size = n as usize,
                                "sync" if n > 0 => opts.sync_every = n,
                                "verify" => opts.verify = n != 0,
                                "retries" => opts.max_retries = n as u32,
                                "interval" if n > 0 => opts.progress_interval_ms = n,
                                "rename" => opts.fast_rename = n != 0,
                                "vretries" => opts.verify_retries = n as u32,
                                _ => {}
                            }
                        }
                    }
                }
                Some("D") if f.len() >= 2 => dirs.push(unesc(f[1])),
                Some("T") if f.len() >= 7 => {
                    // idx must be sequential; anything else means a corrupt file.
                    if f[1].parse::<usize>().ok() != Some(tasks.len()) {
                        return Ok(None);
                    }
                    tasks.push(TaskRec::new(
                        unesc(f[4]),
                        unesc(f[5]),
                        unesc(f[6]),
                        f[2].parse().unwrap_or(0),
                        f[3] == "1",
                    ));
                }
                Some("P") if f.len() >= 4 => {
                    if let (Ok(i), Ok(c), Ok(m)) =
                        (f[1].parse::<usize>(), f[2].parse::<u64>(), f[3].parse::<i64>())
                    {
                        if let Some(t) = tasks.get_mut(i) {
                            t.committed = c;
                            t.src_mtime = m;
                        }
                    }
                }
                Some("C") if f.len() >= 2 => {
                    if let Some(t) = f[1].parse::<usize>().ok().and_then(|i| tasks.get_mut(i)) {
                        t.state = TaskState::Done;
                    }
                }
                Some("S") if f.len() >= 2 => {
                    if let Some(t) = f[1].parse::<usize>().ok().and_then(|i| tasks.get_mut(i)) {
                        t.state = TaskState::Skipped;
                    }
                }
                Some("X") if f.len() >= 2 => {
                    if let Some(t) = f[1].parse::<usize>().ok().and_then(|i| tasks.get_mut(i)) {
                        t.state = TaskState::Failed;
                    }
                }
                _ => {} // torn / unknown line: ignore
            }
        }
        match id {
            Some(id) if !tasks.is_empty() => Ok(Some(LoadedJob {
                id,
                kind,
                opts: opts.sanitized(),
                tasks,
                src_dirs: dirs,
            })),
            _ => Ok(None),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn escape_roundtrip() {
        for s in ["plain", "a b", "tab\there", "nl\nx", "100%", "%41", "ünï/cödé", "x\ry"] {
            assert_eq!(unesc(&esc(s)), s, "{s:?}");
        }
        assert!(!esc("a\tb\nc").contains('\t'));
    }
}
