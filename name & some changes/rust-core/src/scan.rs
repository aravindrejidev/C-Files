//! Fast directory listing + sorting.
//!
//! * `read_dir` gives us names and (on Linux) the file type for free.
//! * `lstat` per entry is the slow part, especially on FUSE-backed `/storage/*`
//!   mounts, so big directories are stat-ed by several threads in parallel.
//! * The result is serialised into one compact little-endian byte array so Kotlin
//!   receives it with a single JNI call and no per-entry object marshalling:
//!
//! ```text
//! u32 count
//! count x {
//!   u8  flags      bit0 dir, bit1 symlink, bit2 hidden
//!   i64 size       bytes (0 for directories)
//!   i64 mtime_ms
//!   u16 name_len
//!   [u8; name_len] UTF-8 name
//! }
//! ```

use std::cmp::Ordering;
use std::ffi::OsStr;
use std::fs;
use std::io;
use std::os::unix::fs::MetadataExt;
use std::path::Path;

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Entry {
    pub name: String,
    pub is_dir: bool,
    pub is_symlink: bool,
    pub is_hidden: bool,
    pub size: u64,
    pub mtime_ms: i64,
}

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum SortKey {
    Name = 0,
    Size = 1,
    Modified = 2,
    Type = 3,
}

impl SortKey {
    pub fn from_i32(v: i32) -> SortKey {
        match v {
            1 => SortKey::Size,
            2 => SortKey::Modified,
            3 => SortKey::Type,
            _ => SortKey::Name,
        }
    }
}

#[derive(Copy, Clone, Debug)]
pub struct ListOptions {
    pub sort: SortKey,
    pub ascending: bool,
    pub folders_first: bool,
    pub show_hidden: bool,
}

impl Default for ListOptions {
    fn default() -> Self {
        ListOptions {
            sort: SortKey::Name,
            ascending: true,
            folders_first: true,
            show_hidden: false,
        }
    }
}

const PARALLEL_THRESHOLD: usize = 1500;

pub fn list_dir(path: &Path, opts: ListOptions) -> io::Result<Vec<Entry>> {
    let rd = fs::read_dir(path)?;
    let mut dirents: Vec<fs::DirEntry> = Vec::new();
    for e in rd {
        // A single unreadable entry must not hide the rest of the folder.
        if let Ok(e) = e {
            if !opts.show_hidden && is_hidden_name(&e.file_name()) {
                continue;
            }
            dirents.push(e);
        }
    }

    let mut entries: Vec<Entry> = if dirents.len() < PARALLEL_THRESHOLD {
        dirents.iter().map(make_entry).collect()
    } else {
        let threads = std::thread::available_parallelism()
            .map(|n| n.get())
            .unwrap_or(2)
            .clamp(2, 8);
        let per = (dirents.len() + threads - 1) / threads;
        let mut out: Vec<Entry> = Vec::with_capacity(dirents.len());
        std::thread::scope(|s| {
            let handles: Vec<_> = dirents
                .chunks(per)
                .map(|chunk| s.spawn(move || chunk.iter().map(make_entry).collect::<Vec<Entry>>()))
                .collect();
            for h in handles {
                if let Ok(v) = h.join() {
                    out.extend(v);
                }
            }
        });
        out
    };

    sort_entries(&mut entries, opts);
    Ok(entries)
}

fn is_hidden_name(n: &OsStr) -> bool {
    use std::os::unix::ffi::OsStrExt;
    n.as_bytes().first() == Some(&b'.')
}

fn make_entry(de: &fs::DirEntry) -> Entry {
    let name = de.file_name().to_string_lossy().into_owned();
    let is_hidden = name.starts_with('.');
    match de.metadata() {
        // `DirEntry::metadata` does not follow symlinks (lstat).
        Ok(md) => {
            let is_symlink = md.file_type().is_symlink();
            let (is_dir, size, mtime_ms) = if is_symlink {
                // Follow once so links to folders stay navigable.
                match fs::metadata(de.path()) {
                    Ok(t) => (t.is_dir(), t.len(), mtime_of(&t)),
                    Err(_) => (false, 0, mtime_of(&md)),
                }
            } else {
                (md.is_dir(), md.len(), mtime_of(&md))
            };
            Entry {
                name,
                is_dir,
                is_symlink,
                is_hidden,
                size: if is_dir { 0 } else { size },
                mtime_ms,
            }
        }
        Err(_) => Entry {
            is_dir: de.file_type().map(|t| t.is_dir()).unwrap_or(false),
            name,
            is_symlink: false,
            is_hidden,
            size: 0,
            mtime_ms: 0,
        },
    }
}

fn mtime_of(md: &fs::Metadata) -> i64 {
    md.mtime() * 1000 + md.mtime_nsec() / 1_000_000
}

pub fn sort_entries(entries: &mut [Entry], opts: ListOptions) {
    entries.sort_by(|a, b| cmp_entries(a, b, opts));
}

fn cmp_entries(a: &Entry, b: &Entry, o: ListOptions) -> Ordering {
    if o.folders_first && a.is_dir != b.is_dir {
        // Folders stay on top regardless of ascending/descending.
        return if a.is_dir {
            Ordering::Less
        } else {
            Ordering::Greater
        };
    }
    let ord = match o.sort {
        SortKey::Name => natural_cmp(&a.name, &b.name),
        SortKey::Size => a
            .size
            .cmp(&b.size)
            .then_with(|| natural_cmp(&a.name, &b.name)),
        SortKey::Modified => a
            .mtime_ms
            .cmp(&b.mtime_ms)
            .then_with(|| natural_cmp(&a.name, &b.name)),
        SortKey::Type => ext_of(a)
            .cmp(&ext_of(b))
            .then_with(|| natural_cmp(&a.name, &b.name)),
    };
    if o.ascending {
        ord
    } else {
        ord.reverse()
    }
}

fn ext_of(e: &Entry) -> String {
    if e.is_dir {
        return String::new();
    }
    match e.name.rfind('.') {
        Some(i) if i > 0 && i + 1 < e.name.len() => e.name[i + 1..].to_lowercase(),
        _ => String::new(),
    }
}

/// Case-insensitive "natural" comparison: `file2` < `file10`, `A` == `a` (then byte order
/// as a deterministic tie-break). ASCII fast path, full Unicode fallback.
pub fn natural_cmp(a: &str, b: &str) -> Ordering {
    let (ab, bb) = (a.as_bytes(), b.as_bytes());
    let (mut i, mut j) = (0usize, 0usize);
    while i < ab.len() && j < bb.len() {
        let (x, y) = (ab[i], bb[j]);
        if x.is_ascii_digit() && y.is_ascii_digit() {
            let si = i;
            while i < ab.len() && ab[i].is_ascii_digit() {
                i += 1;
            }
            let sj = j;
            while j < bb.len() && bb[j].is_ascii_digit() {
                j += 1;
            }
            let na = trim_zeros(&ab[si..i]);
            let nb = trim_zeros(&bb[sj..j]);
            let o = na.len().cmp(&nb.len()).then_with(|| na.cmp(nb));
            if o != Ordering::Equal {
                return o;
            }
        } else if x < 0x80 && y < 0x80 {
            let (lx, ly) = (x.to_ascii_lowercase(), y.to_ascii_lowercase());
            if lx != ly {
                return lx.cmp(&ly);
            }
            i += 1;
            j += 1;
        } else {
            // `i` / `j` always sit on char boundaries: they only advance by whole chars.
            let cx = a[i..].chars().next().unwrap();
            let cy = b[j..].chars().next().unwrap();
            let (fx, fy) = (fold(cx), fold(cy));
            if fx != fy {
                return fx.cmp(&fy);
            }
            i += cx.len_utf8();
            j += cy.len_utf8();
        }
    }
    (ab.len() - i)
        .cmp(&(bb.len() - j))
        .then_with(|| a.cmp(b))
}

fn trim_zeros(s: &[u8]) -> &[u8] {
    let mut k = 0;
    while k + 1 < s.len() && s[k] == b'0' {
        k += 1;
    }
    &s[k..]
}

fn fold(c: char) -> char {
    c.to_lowercase().next().unwrap_or(c)
}

pub fn encode_entries(entries: &[Entry]) -> Vec<u8> {
    let mut out = Vec::with_capacity(4 + entries.len() * 40);
    out.extend_from_slice(&(entries.len() as u32).to_le_bytes());
    for e in entries {
        let mut flags = 0u8;
        if e.is_dir {
            flags |= 1;
        }
        if e.is_symlink {
            flags |= 2;
        }
        if e.is_hidden {
            flags |= 4;
        }
        out.push(flags);
        out.extend_from_slice(&(e.size.min(i64::MAX as u64) as i64).to_le_bytes());
        out.extend_from_slice(&e.mtime_ms.to_le_bytes());
        let nb = e.name.as_bytes();
        let n = nb.len().min(u16::MAX as usize);
        out.extend_from_slice(&(n as u16).to_le_bytes());
        out.extend_from_slice(&nb[..n]);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn natural_order() {
        let mut v = vec!["file10", "File2", "file1", "file02", "a", "B", "b10", "b9"];
        v.sort_by(|a, b| natural_cmp(a, b));
        assert_eq!(
            v,
            vec!["a", "B", "b9", "b10", "file1", "File2", "file02", "file10"]
        );
    }

    #[test]
    fn unicode_does_not_panic() {
        let mut v = vec!["é1", "e2", "Éa", "日本", "z"];
        v.sort_by(|a, b| natural_cmp(a, b));
        assert_eq!(v.len(), 5);
        assert_eq!(natural_cmp("é", "É"), natural_cmp("é", "É"));
    }

    #[test]
    fn encode_roundtrip_header() {
        let e = vec![Entry {
            name: "héllo.txt".into(),
            is_dir: false,
            is_symlink: false,
            is_hidden: false,
            size: 5,
            mtime_ms: 1234,
        }];
        let b = encode_entries(&e);
        assert_eq!(u32::from_le_bytes([b[0], b[1], b[2], b[3]]), 1);
        assert_eq!(b[4], 0);
        assert_eq!(i64::from_le_bytes(b[5..13].try_into().unwrap()), 5);
        assert_eq!(i64::from_le_bytes(b[13..21].try_into().unwrap()), 1234);
        let n = u16::from_le_bytes([b[21], b[22]]) as usize;
        assert_eq!(std::str::from_utf8(&b[23..23 + n]).unwrap(), "héllo.txt");
    }
}
