//! Storage abstraction.
//!
//! An *endpoint* is a plain `String`:
//!
//! * `/storage/XXXX-XXXX/Movies/a.mkv`          – a normal path
//! * `content://com.android.externalstorage...` – a SAF document; the engine asks the
//!   host ([`UriProvider`], implemented in Kotlin) for a freshly opened raw file
//!   descriptor every time it needs one. Because fds are re-requested on retry, a
//!   USB unplug/replug never leaves the engine holding a dead descriptor.
//!
//! Everything the copy engine touches goes through [`RandomAccess`], which is also
//! what makes fault-injection tests possible.

use std::fs::{File, OpenOptions};
use std::io;
use std::os::unix::fs::{FileExt, MetadataExt};
use std::os::unix::io::{AsRawFd, FromRawFd, RawFd};
use std::path::Path;
use std::sync::Arc;

use crate::error::{is_sync_unsupported, Code, TaskError};

pub fn is_uri(ep: &str) -> bool {
    ep.starts_with("content://")
}

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
pub enum OpenMode {
    Read,
    /// Read + write, create if missing, keep existing bytes (resume).
    ReadWrite,
    /// Read + write, create if missing, truncate.
    ReadWriteTruncate,
}

/// Positional file I/O (pread/pwrite semantics, usable from several threads).
pub trait RandomAccess: Send + Sync {
    fn read_at(&self, buf: &mut [u8], offset: u64) -> io::Result<usize>;
    fn write_all_at(&self, buf: &[u8], offset: u64) -> io::Result<()>;
    fn len(&self) -> io::Result<u64>;
    fn mtime_ms(&self) -> io::Result<i64>;
    fn set_len(&self, len: u64) -> io::Result<()>;
    /// Flush data to the device (best effort on file systems without fsync).
    fn sync(&self) -> io::Result<()>;
    /// Ask the kernel to drop cached pages so the next read hits the media.
    fn drop_cache(&self);
}

pub trait Host: Send + Sync {
    fn open(&self, ep: &str, mode: OpenMode) -> io::Result<Box<dyn RandomAccess>>;
    fn remove(&self, ep: &str) -> io::Result<()>;
}

/// Implemented by the Android layer for `content://` endpoints.
pub trait UriProvider: Send + Sync {
    /// Returns a *detached* fd (ownership moves to the engine).
    fn open_fd(&self, uri: &str, mode: OpenMode) -> io::Result<RawFd>;
    fn delete(&self, uri: &str) -> io::Result<()>;
}

pub struct FsFile {
    file: File,
}

impl FsFile {
    pub fn new(file: File) -> Self {
        FsFile { file }
    }
}

impl RandomAccess for FsFile {
    fn read_at(&self, buf: &mut [u8], offset: u64) -> io::Result<usize> {
        self.file.read_at(buf, offset)
    }

    fn write_all_at(&self, buf: &[u8], offset: u64) -> io::Result<()> {
        self.file.write_all_at(buf, offset)
    }

    fn len(&self) -> io::Result<u64> {
        Ok(self.file.metadata()?.len())
    }

    fn mtime_ms(&self) -> io::Result<i64> {
        let m = self.file.metadata()?;
        Ok(m.mtime() * 1000 + m.mtime_nsec() / 1_000_000)
    }

    fn set_len(&self, len: u64) -> io::Result<()> {
        self.file.set_len(len)
    }

    fn sync(&self) -> io::Result<()> {
        match self.file.sync_data() {
            Err(e) if is_sync_unsupported(&e) => Ok(()),
            other => other,
        }
    }

    fn drop_cache(&self) {
        // offset 0 / len 0 == "whole file"; avoids off_t width differences on 32-bit ABIs.
        unsafe {
            libc::posix_fadvise(self.file.as_raw_fd(), 0, 0, libc::POSIX_FADV_DONTNEED);
        }
    }
}

/// Default host: real file system + optional `content://` provider.
pub struct FsHost {
    uri: Option<Arc<dyn UriProvider>>,
}

impl FsHost {
    pub fn new(uri: Option<Arc<dyn UriProvider>>) -> Self {
        FsHost { uri }
    }
}

impl Host for FsHost {
    fn open(&self, ep: &str, mode: OpenMode) -> io::Result<Box<dyn RandomAccess>> {
        if is_uri(ep) {
            let provider = self.uri.as_ref().ok_or_else(|| {
                io::Error::new(io::ErrorKind::Unsupported, "no content:// provider installed")
            })?;
            let fd = provider.open_fd(ep, mode)?;
            // SAFETY: the provider hands over a detached, uniquely owned descriptor.
            let file = unsafe { File::from_raw_fd(fd) };
            return Ok(Box::new(FsFile::new(file)));
        }
        let mut oo = OpenOptions::new();
        match mode {
            OpenMode::Read => {
                oo.read(true);
            }
            OpenMode::ReadWrite => {
                oo.read(true).write(true).create(true);
            }
            OpenMode::ReadWriteTruncate => {
                oo.read(true).write(true).create(true).truncate(true);
            }
        }
        Ok(Box::new(FsFile::new(oo.open(ep)?)))
    }

    fn remove(&self, ep: &str) -> io::Result<()> {
        if is_uri(ep) {
            let provider = self.uri.as_ref().ok_or_else(|| {
                io::Error::new(io::ErrorKind::Unsupported, "no content:// provider installed")
            })?;
            return provider.delete(ep);
        }
        let p = Path::new(ep);
        match std::fs::symlink_metadata(p) {
            Ok(m) if m.is_dir() => std::fs::remove_dir(p),
            Ok(_) => std::fs::remove_file(p),
            Err(e) => Err(e),
        }
    }
}

/// Read until `buf` is full or EOF. Returns the number of bytes read (< len only at EOF).
pub fn read_full_at(ra: &dyn RandomAccess, buf: &mut [u8], offset: u64) -> io::Result<usize> {
    let mut done = 0usize;
    while done < buf.len() {
        match ra.read_at(&mut buf[done..], offset + done as u64) {
            Ok(0) => break,
            Ok(n) => done += n,
            Err(e) if e.kind() == io::ErrorKind::Interrupted => continue,
            Err(e) => return Err(e),
        }
    }
    Ok(done)
}

/// Same physical file? (device + inode)
pub fn same_file(a: &Path, b: &Path) -> bool {
    match (std::fs::metadata(a), std::fs::metadata(b)) {
        (Ok(x), Ok(y)) => x.dev() == y.dev() && x.ino() == y.ino(),
        _ => false,
    }
}

/// Are two existing paths on the same file system?
pub fn same_device(a: &Path, b: &Path) -> bool {
    match (std::fs::metadata(a), std::fs::metadata(b)) {
        (Ok(x), Ok(y)) => x.dev() == y.dev(),
        _ => false,
    }
}

/// Free bytes available to unprivileged users on the file system holding `path`.
pub fn free_space(path: &Path) -> Option<u64> {
    use std::ffi::CString;
    use std::os::unix::ffi::OsStrExt;
    let c = CString::new(path.as_os_str().as_bytes()).ok()?;
    let mut st: libc::statvfs = unsafe { std::mem::zeroed() };
    let rc = unsafe { libc::statvfs(c.as_ptr(), &mut st) };
    if rc != 0 {
        return None;
    }
    let frsize = if st.f_frsize as u64 != 0 {
        st.f_frsize as u64
    } else {
        st.f_bsize as u64
    };
    Some((st.f_bavail as u64).saturating_mul(frsize))
}

/// Has the volume that holds `path` disappeared? Heuristic: the top-level mount directory
/// (`/storage/XXXX-XXXX`, `/mnt/media_rw/XXXX` ...) no longer exists although its parent does.
pub fn volume_gone(path: &str) -> bool {
    use std::path::Component;
    let mut comps = Path::new(path).components();
    let (Some(Component::RootDir), Some(Component::Normal(a)), Some(Component::Normal(b))) =
        (comps.next(), comps.next(), comps.next())
    else {
        return false;
    };
    let top = Path::new("/").join(a);
    let mount = top.join(b);
    top.exists() && !mount.exists()
}

/// Error for a failed `open`. `ENOENT` is ambiguous (file deleted vs. volume gone): if
/// the parent directory (or the whole volume) has vanished we treat it as a disconnect.
pub fn open_error(e: &io::Error, ep: &str, ctx: &str) -> TaskError {
    let mut err = TaskError::from_io(e, &format!("{ctx} '{}'", short_name(ep)));
    if let TaskError::Failed {
        code, retryable, ..
    } = &mut err
    {
        if *code == Code::NotFound {
            let gone = if is_uri(ep) {
                true
            } else {
                volume_gone(ep)
                    || match Path::new(ep).parent() {
                        Some(p) => !p.as_os_str().is_empty() && !p.exists(),
                        None => false,
                    }
            };
            if gone {
                *code = Code::DeviceDisconnected;
                *retryable = true;
            }
        }
    }
    err
}

/// `create_dir_all` with disconnect detection.
pub fn mkdirs(dir: &Path) -> Result<(), TaskError> {
    match std::fs::create_dir_all(dir) {
        Ok(()) => Ok(()),
        Err(e) => {
            let s = dir.to_string_lossy();
            if volume_gone(&s) {
                Err(TaskError::retryable(
                    Code::DeviceDisconnected,
                    format!("Storage disconnected while creating '{}': {e}", short_name(&s)),
                ))
            } else {
                Err(TaskError::from_io(&e, &format!("create folder '{}'", short_name(&s))))
            }
        }
    }
}

pub fn short_name(ep: &str) -> String {
    if is_uri(ep) {
        return ep.rsplit('/').next().unwrap_or(ep).to_string();
    }
    Path::new(ep)
        .file_name()
        .map(|n| n.to_string_lossy().into_owned())
        .unwrap_or_else(|| ep.to_string())
}
