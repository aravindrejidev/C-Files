//! Pause / resume / cancel primitive shared by the job runner and the copy loop.

use std::sync::{Condvar, Mutex};
use std::time::{Duration, Instant};

/// Returned by blocking helpers when the job was cancelled.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Stop;

#[derive(Default)]
struct Flags {
    paused: bool,
    cancelled: bool,
    /// "Storage is back, stop waiting": ends the current retry back-off early.
    nudged: bool,
}

#[derive(Default)]
pub struct Control {
    flags: Mutex<Flags>,
    cv: Condvar,
}

impl Control {
    pub fn new() -> Self {
        Self::default()
    }

    pub fn pause(&self) {
        self.flags.lock().unwrap().paused = true;
    }

    pub fn resume(&self) {
        self.flags.lock().unwrap().paused = false;
        self.cv.notify_all();
    }

    pub fn cancel(&self) {
        self.flags.lock().unwrap().cancelled = true;
        self.cv.notify_all();
    }

    /// Wake a job that is sleeping between retries (e.g. a USB volume was just mounted).
    pub fn nudge(&self) {
        self.flags.lock().unwrap().nudged = true;
        self.cv.notify_all();
    }

    pub fn is_cancelled(&self) -> bool {
        self.flags.lock().unwrap().cancelled
    }

    pub fn is_paused(&self) -> bool {
        self.flags.lock().unwrap().paused
    }

    /// Cheap call placed between chunks. Blocks while paused; fails when cancelled.
    pub fn checkpoint(&self) -> Result<(), Stop> {
        let mut g = self.flags.lock().unwrap();
        while g.paused && !g.cancelled {
            g = self.cv.wait(g).unwrap();
        }
        if g.cancelled {
            Err(Stop)
        } else {
            Ok(())
        }
    }

    /// Interruptible sleep used for retry back-off. Returns early with `Err` on
    /// cancel; time spent paused does not count towards the sleep.
    pub fn sleep(&self, d: Duration) -> Result<(), Stop> {
        let mut deadline = Instant::now() + d;
        let mut g = self.flags.lock().unwrap();
        loop {
            if g.cancelled {
                return Err(Stop);
            }
            if g.nudged {
                g.nudged = false;
                return Ok(());
            }
            if g.paused {
                let paused_at = Instant::now();
                g = self.cv.wait(g).unwrap();
                deadline += paused_at.elapsed();
                continue;
            }
            let now = Instant::now();
            if now >= deadline {
                return Ok(());
            }
            let (ng, _) = self.cv.wait_timeout(g, deadline - now).unwrap();
            g = ng;
        }
    }
}
