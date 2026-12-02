//! Tunables for the transfer engine.

#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Options {
    /// Read/write buffer size. 4-8 MiB is the sweet spot for USB mass storage.
    pub chunk_size: usize,
    /// `fsync` + journal commit every N bytes. Keeps progress honest (it follows the
    /// device, not the page cache) and bounds how much is re-copied after an unplug.
    pub sync_every: u64,
    /// Re-read the destination and compare BLAKE3 digests before a Move deletes the source.
    pub verify: bool,
    /// Consecutive attempts without forward progress before a job is parked as
    /// `Paused(Disconnected)`.
    pub max_retries: u32,
    /// Minimum interval between progress callbacks.
    pub progress_interval_ms: u64,
    /// Same-volume Move uses `rename(2)` (instant, nothing is copied or deleted).
    pub fast_rename: bool,
    /// How many times a single file may be re-copied from scratch after a
    /// checksum mismatch / changed source.
    pub verify_retries: u32,
}

impl Default for Options {
    fn default() -> Self {
        Options {
            chunk_size: 4 * 1024 * 1024,
            sync_every: 32 * 1024 * 1024,
            verify: true,
            max_retries: 12,
            progress_interval_ms: 100,
            fast_rename: true,
            verify_retries: 1,
        }
    }
}

impl Options {
    pub fn sanitized(mut self) -> Self {
        self.chunk_size = self.chunk_size.clamp(64 * 1024, 64 * 1024 * 1024);
        self.sync_every = self.sync_every.max(self.chunk_size as u64);
        self.max_retries = self.max_retries.min(1000);
        self.progress_interval_ms = self.progress_interval_ms.clamp(16, 5000);
        self
    }
}
