//! `fm_core` – the Rust core of the Glass file manager.
//!
//! * [`scan`]    fast directory listing and sorting
//! * [`plan`]    folder expansion + conflict policy (Copy / Move)
//! * [`copy`]    pipelined chunked copy, BLAKE3 verification, resume
//! * [`journal`] persistent transfer journal (survives unplug and process death)
//! * [`engine`]  job queue, pause / resume / cancel, retry with back-off, throttled progress
//! * `jni_bridge` JNI entry points used by the Kotlin layer (Android only)

pub mod control;
pub mod copy;
pub mod engine;
pub mod error;
pub mod events;
pub mod hash;
pub mod host;
pub mod journal;
pub mod options;
pub mod plan;
pub mod scan;

#[cfg(feature = "jni-bridge")]
mod jni_bridge;

pub use engine::{Engine, EngineConfig, JobSpec, Plan};
pub use error::{Code, TaskError};
pub use events::{EventSink, JobId, JobState, PauseReason, Phase, Progress, StateDetail};
pub use host::{FsHost, Host, OpenMode, RandomAccess, UriProvider};
pub use options::Options;
pub use plan::{Conflict, JobKind, TaskSpec};
