//! Events flowing from the engine to the host (Kotlin via JNI, or a test sink).

use crate::error::Code;

pub type JobId = u64;

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum JobState {
    Queued = 0,
    Scanning = 1,
    Running = 2,
    Paused = 3,
    /// Device vanished; engine is waiting / retrying with back-off.
    WaitingDevice = 4,
    Completed = 5,
    CompletedWithErrors = 6,
    Failed = 7,
    Cancelled = 8,
}

impl JobState {
    pub fn is_terminal(self) -> bool {
        matches!(
            self,
            JobState::Completed
                | JobState::CompletedWithErrors
                | JobState::Failed
                | JobState::Cancelled
        )
    }
}

/// `StateDetail::a` for `JobState::Paused`.
#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum PauseReason {
    User = 0,
    Disconnected = 1,
    Recovered = 2,
}

#[derive(Copy, Clone, Debug, PartialEq, Eq)]
#[repr(i32)]
pub enum Phase {
    Scanning = 0,
    Copying = 1,
    Verifying = 2,
}

#[derive(Clone, Debug)]
pub struct Progress {
    pub job: JobId,
    pub phase: Phase,
    pub bytes_done: u64,
    pub bytes_total: u64,
    pub verified_bytes: u64,
    pub files_done: u32,
    pub files_total: u32,
    pub failed_files: u32,
    pub speed_bps: u64,
    pub current: String,
}

#[derive(Clone, Debug)]
pub struct StateDetail {
    pub code: Code,
    /// `Paused`: [`PauseReason`]; `WaitingDevice`: current attempt.
    pub a: i32,
    /// `WaitingDevice`: max attempts; `CompletedWithErrors`: failed file count.
    pub b: i32,
    pub message: String,
}

impl StateDetail {
    pub fn none() -> Self {
        StateDetail {
            code: Code::Ok,
            a: 0,
            b: 0,
            message: String::new(),
        }
    }

    pub fn with(code: Code, message: impl Into<String>) -> Self {
        StateDetail {
            code,
            a: 0,
            b: 0,
            message: message.into(),
        }
    }
}

/// Implemented by the host. All methods may be called from engine worker threads.
pub trait EventSink: Send + Sync {
    /// Throttled (default every 100 ms) progress snapshot.
    fn progress(&self, p: &Progress);
    /// State transition; never throttled.
    fn state(&self, job: JobId, state: JobState, detail: &StateDetail);
    /// One file failed (the job keeps going with the other files).
    fn task_failed(&self, job: JobId, name: &str, code: Code, msg: &str);
}

/// Sink that drops everything.
pub struct NullSink;

impl EventSink for NullSink {
    fn progress(&self, _p: &Progress) {}
    fn state(&self, _job: JobId, _state: JobState, _detail: &StateDetail) {}
    fn task_failed(&self, _job: JobId, _name: &str, _code: Code, _msg: &str) {}
}
