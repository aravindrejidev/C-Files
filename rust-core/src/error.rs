//! Error model shared by every module.
//!
//! The important distinction is *retryable* vs *fatal*:
//!
//! * retryable  – the storage device went away or hiccuped (USB OTG unplug,
//!   `EIO`, `ENODEV`, `ESHUTDOWN` ...). The engine waits, re-opens the files and
//!   resumes from the last committed offset.
//! * fatal      – retrying cannot help (no space, permission denied, file too
//!   large for FAT32 ...). Only the affected file fails.

use std::fmt;
use std::io;

/// Linux/Android errno values (identical on arm, arm64, x86 and x86_64).
/// Kept local so the crate does not need `libc` just for constants and so the
/// host-side tests behave exactly like the device.
pub mod errno {
    pub const EPERM: i32 = 1;
    pub const ENOENT: i32 = 2;
    pub const EINTR: i32 = 4;
    pub const EIO: i32 = 5;
    pub const ENXIO: i32 = 6;
    pub const EBADF: i32 = 9;
    pub const EAGAIN: i32 = 11;
    pub const EACCES: i32 = 13;
    pub const EBUSY: i32 = 16;
    pub const EEXIST: i32 = 17;
    pub const EXDEV: i32 = 18;
    pub const ENODEV: i32 = 19;
    pub const ENOTDIR: i32 = 20;
    pub const EISDIR: i32 = 21;
    pub const EINVAL: i32 = 22;
    pub const EFBIG: i32 = 27;
    pub const ENOSPC: i32 = 28;
    pub const EROFS: i32 = 30;
    pub const ENAMETOOLONG: i32 = 36;
    pub const ENOSYS: i32 = 38;
    pub const ENOTEMPTY: i32 = 39;
    pub const EPROTO: i32 = 71;
    pub const EOPNOTSUPP: i32 = 95;
    pub const ECONNRESET: i32 = 104;
    pub const ENOTCONN: i32 = 107;
    pub const ESHUTDOWN: i32 = 108;
    pub const ETIMEDOUT: i32 = 110;
    pub const ESTALE: i32 = 116;
    pub const EREMOTEIO: i32 = 121;
    pub const EDQUOT: i32 = 122;
    pub const ENOMEDIUM: i32 = 123;
}

/// Result codes that cross the JNI boundary as plain integers.
#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Code {
    Ok = 0,
    Io = 1,
    NoSpace = 2,
    Permission = 3,
    NotFound = 4,
    VerifyMismatch = 5,
    SourceChanged = 6,
    FileTooLarge = 7,
    DeviceDisconnected = 8,
    Invalid = 9,
    Cancelled = 10,
    Internal = 11,
    ReadOnly = 12,
}

/// Why a single file task stopped.
#[derive(Debug)]
pub enum TaskError {
    /// The job was cancelled by the user.
    Cancelled,
    Failed {
        code: Code,
        msg: String,
        retryable: bool,
    },
}

impl TaskError {
    pub fn fatal(code: Code, msg: impl Into<String>) -> Self {
        TaskError::Failed {
            code,
            msg: msg.into(),
            retryable: false,
        }
    }

    pub fn retryable(code: Code, msg: impl Into<String>) -> Self {
        TaskError::Failed {
            code,
            msg: msg.into(),
            retryable: true,
        }
    }

    pub fn invalid(msg: impl Into<String>) -> Self {
        Self::fatal(Code::Invalid, msg)
    }

    pub fn internal(msg: impl Into<String>) -> Self {
        Self::fatal(Code::Internal, msg)
    }

    /// Classify an `io::Error` raised while opening / stat-ing something.
    pub fn from_io(e: &io::Error, ctx: &str) -> Self {
        let (code, retryable) = classify_io(e);
        TaskError::Failed {
            code,
            msg: format!("{ctx}: {e}"),
            retryable,
        }
    }

    /// Classify an `io::Error` raised in the middle of a read/write stream.
    /// `ENOENT` in the middle of a transfer almost always means the volume was
    /// yanked, so it is retried (the re-open decides whether the file is really gone).
    pub fn from_io_stream(e: &io::Error, ctx: &str) -> Self {
        let (mut code, mut retryable) = classify_io(e);
        if code == Code::NotFound {
            code = Code::DeviceDisconnected;
            retryable = true;
        }
        TaskError::Failed {
            code,
            msg: format!("{ctx}: {e}"),
            retryable,
        }
    }

    pub fn is_retryable(&self) -> bool {
        matches!(
            self,
            TaskError::Failed {
                retryable: true,
                ..
            }
        )
    }

    pub fn code(&self) -> Code {
        match self {
            TaskError::Cancelled => Code::Cancelled,
            TaskError::Failed { code, .. } => *code,
        }
    }

    pub fn message(&self) -> String {
        match self {
            TaskError::Cancelled => "Cancelled".to_string(),
            TaskError::Failed { msg, .. } => msg.clone(),
        }
    }
}

impl fmt::Display for TaskError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "{}", self.message())
    }
}

impl std::error::Error for TaskError {}

/// Map an OS error to (public code, retryable).
pub fn classify_io(e: &io::Error) -> (Code, bool) {
    use errno::*;
    if let Some(n) = e.raw_os_error() {
        return match n {
            ENOSPC | EDQUOT => (Code::NoSpace, false),
            EFBIG => (Code::FileTooLarge, false),
            EACCES | EPERM => (Code::Permission, false),
            EROFS => (Code::ReadOnly, false),
            ENOENT => (Code::NotFound, false),
            ENAMETOOLONG | EISDIR | ENOTDIR | EEXIST | ENOTEMPTY => (Code::Invalid, false),
            // Device went away / flaky link: worth waiting for.
            EIO | ENXIO | ENODEV | ESHUTDOWN | ENOTCONN | ETIMEDOUT | ECONNRESET | EREMOTEIO
            | ENOMEDIUM | ESTALE | EBUSY | EAGAIN | EBADF | EPROTO | EINTR => {
                (Code::DeviceDisconnected, true)
            }
            _ => (Code::Io, false),
        };
    }
    match e.kind() {
        io::ErrorKind::NotFound => (Code::NotFound, false),
        io::ErrorKind::PermissionDenied => (Code::Permission, false),
        io::ErrorKind::TimedOut | io::ErrorKind::Interrupted | io::ErrorKind::BrokenPipe => {
            (Code::DeviceDisconnected, true)
        }
        _ => (Code::Io, false),
    }
}

/// Errno values for which `fsync` failing is harmless (FUSE / FAT drivers that
/// simply do not implement it).
pub fn is_sync_unsupported(e: &io::Error) -> bool {
    matches!(
        e.raw_os_error(),
        Some(errno::ENOSYS) | Some(errno::EINVAL) | Some(errno::EOPNOTSUPP)
    )
}
