//! Transfer queue: jobs, workers, pause / resume / cancel, retry with back-off,
//! journal recovery and throttled progress.
//!
//! Job life cycle:
//!
//! ```text
//! Queued ─► Scanning ─► Running ─► Completed | CompletedWithErrors | Failed | Cancelled
//!              │            │  ▲
//!              │            ▼  │ (storage back)
//!              │       WaitingDevice ──(retries exhausted)──► Paused(Disconnected)
//!              └──────── Paused(User) ◄──► Running            (parked, journal kept,
//!                                                              resume() re-queues it)
//! ```

use std::collections::{HashMap, VecDeque};
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::thread::JoinHandle;
use std::time::{Duration, Instant};

use crate::control::Control;
use crate::copy::{self, Outcome, TaskCtx, TaskHooks};
use crate::error::{Code, TaskError};
use crate::events::{EventSink, JobId, JobState, PauseReason, Phase, Progress, StateDetail};
use crate::host::{free_space, is_uri, same_device, Host};
use crate::journal::{self, Journal};
use crate::options::Options;
use crate::plan::{self, Conflict, JobKind, TaskRec, TaskSpec, TaskState};

pub enum Plan {
    /// Rust walks these paths and expands folders itself.
    Paths {
        sources: Vec<String>,
        dest_dir: String,
    },
    /// The host already enumerated the work (SAF involved).
    Tasks { tasks: Vec<TaskSpec> },
}

pub struct JobSpec {
    pub kind: JobKind,
    pub plan: Plan,
    pub conflict: Conflict,
    pub opts: Options,
}

pub struct EngineConfig {
    pub journal_dir: PathBuf,
    /// Number of jobs that may run at the same time. 1 is right for USB sticks.
    pub max_parallel_jobs: usize,
}

#[derive(Default)]
struct Stats {
    bytes_total: AtomicU64,
    bytes_done: AtomicU64,
    verified: AtomicU64,
    files_total: AtomicU32,
    files_done: AtomicU32,
    failed: AtomicU32,
    /// Incremented on every chunk written / verified: "did we make forward progress?"
    activity: AtomicU64,
}

// `fetch_update` is renamed `try_update` on very new compilers; keep the name that works on rust 1.75+.
#[allow(deprecated)]
fn add_signed(a: &AtomicU64, d: i64) {
    if d >= 0 {
        a.fetch_add(d as u64, Ordering::Relaxed);
    } else {
        let sub = d.unsigned_abs();
        let _ = a.fetch_update(Ordering::Relaxed, Ordering::Relaxed, |v| Some(v.saturating_sub(sub)));
    }
}

struct Status {
    state: JobState,
    reason: PauseReason,
}

struct EmitState {
    last: Instant,
    last_time: Instant,
    last_processed: u64,
    speed: f64,
}

struct JobData {
    spec: Option<(Plan, Conflict)>,
    tasks: Vec<TaskRec>,
    src_dirs: Vec<String>,
    prepared: bool,
}

struct Job {
    id: JobId,
    kind: JobKind,
    opts: Options,
    ctl: Control,
    status: Mutex<Status>,
    running: AtomicBool,
    stats: Stats,
    current: Mutex<String>,
    emit: Mutex<EmitState>,
    journal: Mutex<Option<Arc<Journal>>>,
    data: Mutex<JobData>,
}

impl Job {
    fn new(id: JobId, kind: JobKind, opts: Options, spec: Option<(Plan, Conflict)>) -> Job {
        let now = Instant::now();
        Job {
            id,
            kind,
            opts,
            ctl: Control::new(),
            status: Mutex::new(Status {
                state: JobState::Queued,
                reason: PauseReason::User,
            }),
            running: AtomicBool::new(false),
            stats: Stats::default(),
            current: Mutex::new(String::new()),
            emit: Mutex::new(EmitState {
                last: now - Duration::from_secs(10),
                last_time: now,
                last_processed: 0,
                speed: 0.0,
            }),
            journal: Mutex::new(None),
            data: Mutex::new(JobData {
                spec,
                tasks: Vec::new(),
                src_dirs: Vec::new(),
                prepared: false,
            }),
        }
    }

    fn snapshot(&self, phase: Phase, speed: f64) -> Progress {
        Progress {
            job: self.id,
            phase,
            bytes_done: self.stats.bytes_done.load(Ordering::Relaxed),
            bytes_total: self.stats.bytes_total.load(Ordering::Relaxed),
            verified_bytes: self.stats.verified.load(Ordering::Relaxed),
            files_done: self.stats.files_done.load(Ordering::Relaxed),
            files_total: self.stats.files_total.load(Ordering::Relaxed),
            failed_files: self.stats.failed.load(Ordering::Relaxed),
            speed_bps: speed.max(0.0) as u64,
            current: self.current.lock().unwrap().clone(),
        }
    }

    /// Emit a progress event, at most once per `progress_interval_ms` unless `force`.
    fn emit_progress(&self, sink: &dyn EventSink, phase: Phase, force: bool) {
        let now = Instant::now();
        let p = {
            let mut e = self.emit.lock().unwrap();
            if !force
                && now.duration_since(e.last) < Duration::from_millis(self.opts.progress_interval_ms)
            {
                return;
            }
            let processed = self
                .stats
                .bytes_done
                .load(Ordering::Relaxed)
                .saturating_add(self.stats.verified.load(Ordering::Relaxed));
            let dt = now.duration_since(e.last_time).as_secs_f64();
            if dt >= 0.25 {
                let inst = processed.saturating_sub(e.last_processed) as f64 / dt;
                e.speed = if e.speed <= 0.0 { inst } else { 0.7 * e.speed + 0.3 * inst };
                e.last_processed = processed;
                e.last_time = now;
            }
            e.last = now;
            self.snapshot(phase, e.speed)
        };
        sink.progress(&p);
    }
}

struct Queue {
    jobs: HashMap<JobId, Arc<Job>>,
    order: VecDeque<JobId>,
}

struct Inner {
    cfg: EngineConfig,
    host: Arc<dyn Host>,
    sink: Arc<dyn EventSink>,
    next_id: AtomicU64,
    q: Mutex<Queue>,
    cv: Condvar,
    shutdown: AtomicBool,
    workers: Mutex<Vec<JoinHandle<()>>>,
}

impl Inner {
    fn set_state(&self, job: &Job, state: JobState, detail: StateDetail) {
        {
            let mut st = job.status.lock().unwrap();
            if st.state.is_terminal() {
                return;
            }
            st.state = state;
            if state == JobState::Paused {
                st.reason = match detail.a {
                    1 => PauseReason::Disconnected,
                    2 => PauseReason::Recovered,
                    _ => PauseReason::User,
                };
            }
        }
        self.sink.state(job.id, state, &detail);
    }

    /// Back to `Running` unless the user paused in the meantime.
    fn mark_running(&self, job: &Job) {
        {
            let mut st = job.status.lock().unwrap();
            if st.state == JobState::Paused || st.state.is_terminal() || st.state == JobState::Running {
                return;
            }
            st.state = JobState::Running;
        }
        self.sink.state(job.id, JobState::Running, &StateDetail::none());
    }

    fn remove_job(&self, id: JobId) {
        let mut q = self.q.lock().unwrap();
        q.jobs.remove(&id);
        q.order.retain(|&x| x != id);
    }

    fn drop_journal(&self, job: &Job) {
        if let Some(j) = job.journal.lock().unwrap().take() {
            let path = j.path().to_path_buf();
            drop(j);
            let _ = std::fs::remove_file(path);
        }
    }

    fn cleanup_all_partials(&self, job: &Job) {
        let data = job.data.lock().unwrap();
        for t in data.tasks.iter().filter(|t| !t.is_finished()) {
            copy::cleanup_partial(&*self.host, t);
        }
    }
}

#[derive(Clone)]
pub struct Engine {
    inner: Arc<Inner>,
}

impl Engine {
    pub fn new(cfg: EngineConfig, host: Arc<dyn Host>, sink: Arc<dyn EventSink>) -> Engine {
        let workers_n = cfg.max_parallel_jobs.clamp(1, 4);
        let inner = Arc::new(Inner {
            cfg,
            host,
            sink,
            next_id: AtomicU64::new(1),
            q: Mutex::new(Queue {
                jobs: HashMap::new(),
                order: VecDeque::new(),
            }),
            cv: Condvar::new(),
            shutdown: AtomicBool::new(false),
            workers: Mutex::new(Vec::new()),
        });
        {
            let mut ws = inner.workers.lock().unwrap();
            for i in 0..workers_n {
                let inn = inner.clone();
                if let Ok(h) = std::thread::Builder::new()
                    .name(format!("fm-worker-{i}"))
                    .spawn(move || worker_loop(inn))
                {
                    ws.push(h);
                }
            }
        }
        Engine { inner }
    }

    pub fn submit(&self, spec: JobSpec) -> JobId {
        let id = self.inner.next_id.fetch_add(1, Ordering::SeqCst);
        let job = Arc::new(Job::new(
            id,
            spec.kind,
            spec.opts.sanitized(),
            Some((spec.plan, spec.conflict)),
        ));
        {
            let mut q = self.inner.q.lock().unwrap();
            q.jobs.insert(id, job);
            q.order.push_back(id);
        }
        self.inner
            .sink
            .state(id, JobState::Queued, &StateDetail::none());
        self.inner.cv.notify_one();
        id
    }

    fn job(&self, id: JobId) -> Option<Arc<Job>> {
        self.inner.q.lock().unwrap().jobs.get(&id).cloned()
    }

    pub fn pause(&self, id: JobId) {
        let Some(job) = self.job(id) else { return };
        let state = job.status.lock().unwrap().state;
        let mut detail = StateDetail::none();
        detail.a = PauseReason::User as i32;
        match state {
            JobState::Queued => {
                // Also flag the control: a worker may have just popped this job.
                job.ctl.pause();
                self.inner.q.lock().unwrap().order.retain(|&x| x != id);
                self.inner.set_state(&job, JobState::Paused, detail);
            }
            JobState::Scanning | JobState::Running | JobState::WaitingDevice => {
                job.ctl.pause();
                self.inner.set_state(&job, JobState::Paused, detail);
            }
            _ => {}
        }
    }

    pub fn resume(&self, id: JobId) {
        let Some(job) = self.job(id) else { return };
        let paused = job.status.lock().unwrap().state == JobState::Paused;
        if !paused {
            return;
        }
        job.ctl.resume();
        if job.running.load(Ordering::SeqCst) {
            // The worker is still holding the job (plain user pause): just carry on.
            {
                let mut st = job.status.lock().unwrap();
                if st.state.is_terminal() {
                    return;
                }
                st.state = JobState::Running;
            }
            self.inner
                .sink
                .state(id, JobState::Running, &StateDetail::none());
        } else {
            {
                let mut st = job.status.lock().unwrap();
                st.state = JobState::Queued;
            }
            self.inner
                .sink
                .state(id, JobState::Queued, &StateDetail::none());
            let mut q = self.inner.q.lock().unwrap();
            if !q.order.contains(&id) {
                q.order.push_front(id);
            }
            drop(q);
            self.inner.cv.notify_one();
        }
    }

    /// A storage volume appeared: resume everything that was parked because the device
    /// disappeared and cut short the back-off of jobs that are still waiting.
    pub fn resume_disconnected(&self) {
        let jobs: Vec<Arc<Job>> = self.inner.q.lock().unwrap().jobs.values().cloned().collect();
        for job in jobs {
            let (state, reason) = {
                let st = job.status.lock().unwrap();
                (st.state, st.reason)
            };
            match state {
                JobState::Paused if reason == PauseReason::Disconnected => self.resume(job.id),
                JobState::WaitingDevice => job.ctl.nudge(),
                _ => {}
            }
        }
    }

    pub fn cancel(&self, id: JobId) {
        let Some(job) = self.job(id) else { return };
        job.ctl.cancel();
        if job.running.load(Ordering::SeqCst) {
            return; // the worker notices at the next chunk boundary
        }
        // Not being executed (queued / parked): finish it right here.
        {
            let st = job.status.lock().unwrap();
            if st.state.is_terminal() {
                return;
            }
        }
        self.inner.q.lock().unwrap().order.retain(|&x| x != id);
        self.inner.cleanup_all_partials(&job);
        self.inner.drop_journal(&job);
        self.inner.set_state(&job, JobState::Cancelled, StateDetail::none());
        self.inner.remove_job(id);
    }

    /// Load journals left behind by a previous run (process killed, device unplugged
    /// while the app was dead, ...). Jobs come back as `Paused(Recovered)`.
    pub fn recover(&self) -> Vec<JobId> {
        let mut ids = Vec::new();
        let Ok(rd) = std::fs::read_dir(&self.inner.cfg.journal_dir) else {
            return ids;
        };
        for ent in rd.flatten() {
            let path = ent.path();
            let name = ent.file_name().to_string_lossy().into_owned();
            if !(name.starts_with("job-") && name.ends_with(".fmj")) {
                continue;
            }
            match Journal::load(&path) {
                Ok(Some(lj)) => {
                    if self.inner.q.lock().unwrap().jobs.contains_key(&lj.id) {
                        continue;
                    }
                    let job = Arc::new(Job::new(lj.id, lj.kind, lj.opts.clone(), None));
                    {
                        let mut d = job.data.lock().unwrap();
                        d.tasks = lj.tasks;
                        d.src_dirs = lj.src_dirs;
                        d.prepared = true;
                        let (mut total, mut done, mut files_done, mut failed) = (0u64, 0u64, 0u32, 0u32);
                        for t in &d.tasks {
                            match t.state {
                                TaskState::Done => {
                                    total += t.size;
                                    done += t.size;
                                    files_done += 1;
                                }
                                TaskState::Pending => total += t.size,
                                TaskState::Skipped => files_done += 1,
                                TaskState::Failed => {
                                    files_done += 1;
                                    failed += 1;
                                }
                            }
                        }
                        job.stats.bytes_total.store(total, Ordering::Relaxed);
                        job.stats.bytes_done.store(done, Ordering::Relaxed);
                        job.stats.files_total.store(d.tasks.len() as u32, Ordering::Relaxed);
                        job.stats.files_done.store(files_done, Ordering::Relaxed);
                        job.stats.failed.store(failed, Ordering::Relaxed);
                    }
                    if let Ok(j) = Journal::open_append(path.clone()) {
                        *job.journal.lock().unwrap() = Some(Arc::new(j));
                    }
                    {
                        let mut st = job.status.lock().unwrap();
                        st.state = JobState::Paused;
                        st.reason = PauseReason::Recovered;
                    }
                    self.inner.next_id.fetch_max(lj.id + 1, Ordering::SeqCst);
                    let id = lj.id;
                    self.inner.q.lock().unwrap().jobs.insert(id, job.clone());
                    let mut detail = StateDetail::none();
                    detail.a = PauseReason::Recovered as i32;
                    self.inner.sink.state(id, JobState::Paused, &detail);
                    job.emit_progress(&*self.inner.sink, Phase::Copying, true);
                    ids.push(id);
                }
                Ok(None) => {
                    let _ = std::fs::remove_file(&path);
                }
                Err(_) => {}
            }
        }
        ids.sort_unstable();
        ids
    }

    pub fn state(&self, id: JobId) -> Option<JobState> {
        self.job(id).map(|j| j.status.lock().unwrap().state)
    }

    /// Stop the workers. Running jobs are parked with their journals intact.
    pub fn shutdown(&self) {
        self.inner.shutdown.store(true, Ordering::SeqCst);
        let jobs: Vec<Arc<Job>> = self.inner.q.lock().unwrap().jobs.values().cloned().collect();
        for j in &jobs {
            j.ctl.cancel();
        }
        self.inner.cv.notify_all();
        let handles: Vec<JoinHandle<()>> = std::mem::take(&mut *self.inner.workers.lock().unwrap());
        for h in handles {
            let _ = h.join();
        }
    }
}

fn worker_loop(inner: Arc<Inner>) {
    loop {
        let job = {
            let mut q = inner.q.lock().unwrap();
            loop {
                if inner.shutdown.load(Ordering::SeqCst) {
                    return;
                }
                if let Some(id) = q.order.pop_front() {
                    if let Some(j) = q.jobs.get(&id) {
                        break j.clone();
                    }
                    continue;
                }
                q = inner.cv.wait(q).unwrap();
            }
        };
        run_job(&inner, &job);
    }
}

enum JobEnd {
    Completed,
    Failed(Code, String),
    Cancelled,
    /// Parked: not finished, journal kept, no worker held.
    Parked(PauseReason),
}

fn run_job(inner: &Arc<Inner>, job: &Arc<Job>) {
    {
        let st = job.status.lock().unwrap();
        if st.state != JobState::Queued {
            return; // paused / cancelled while waiting in the queue
        }
    }
    job.running.store(true, Ordering::SeqCst);
    let end = if job.ctl.is_cancelled() {
        JobEnd::Cancelled
    } else {
        catch_unwind(AssertUnwindSafe(|| execute(inner, job)))
            .unwrap_or_else(|_| JobEnd::Failed(Code::Internal, "Internal error in the transfer engine".into()))
    };

    match end {
        JobEnd::Completed => {
            job.emit_progress(&*inner.sink, Phase::Copying, true);
            inner.drop_journal(job);
            let failed = job.stats.failed.load(Ordering::Relaxed);
            let mut detail = StateDetail::none();
            detail.b = failed as i32;
            let state = if failed > 0 {
                JobState::CompletedWithErrors
            } else {
                JobState::Completed
            };
            job.running.store(false, Ordering::SeqCst);
            inner.set_state(job, state, detail);
            inner.remove_job(job.id);
        }
        JobEnd::Failed(code, msg) => {
            inner.cleanup_all_partials(job);
            inner.drop_journal(job);
            job.running.store(false, Ordering::SeqCst);
            inner.set_state(job, JobState::Failed, StateDetail::with(code, msg));
            inner.remove_job(job.id);
        }
        JobEnd::Cancelled => {
            if inner.shutdown.load(Ordering::SeqCst) {
                // App is going away: keep everything for the next start.
                job.running.store(false, Ordering::SeqCst);
                return;
            }
            inner.cleanup_all_partials(job);
            inner.drop_journal(job);
            job.running.store(false, Ordering::SeqCst);
            inner.set_state(job, JobState::Cancelled, StateDetail::none());
            inner.remove_job(job.id);
        }
        JobEnd::Parked(reason) => {
            job.running.store(false, Ordering::SeqCst);
            let mut detail = StateDetail::with(
                Code::DeviceDisconnected,
                "Storage not available - waiting for it to come back",
            );
            detail.a = reason as i32;
            // Force the transition even if a user pause raced with us.
            {
                let mut st = job.status.lock().unwrap();
                if st.state.is_terminal() {
                    return;
                }
                st.state = JobState::Paused;
                st.reason = reason;
            }
            inner.sink.state(job.id, JobState::Paused, &detail);
        }
    }
}

struct JobHooks<'a> {
    inner: &'a Inner,
    job: &'a Job,
}

impl TaskHooks for JobHooks<'_> {
    fn adjust_done(&self, delta: i64) {
        add_signed(&self.job.stats.bytes_done, delta);
    }

    fn adjust_verified(&self, delta: i64) {
        add_signed(&self.job.stats.verified, delta);
    }

    fn adjust_total(&self, delta: i64) {
        add_signed(&self.job.stats.bytes_total, delta);
    }

    fn activity(&self) {
        self.job.stats.activity.fetch_add(1, Ordering::Relaxed);
    }

    fn tick(&self, phase: Phase, _name: &str) {
        self.job.emit_progress(&*self.inner.sink, phase, false);
    }

    fn commit(&self, idx: usize, committed: u64, src_mtime: i64) {
        let j = self.job.journal.lock().unwrap().clone();
        if let Some(j) = j {
            j.progress(idx, committed, src_mtime);
        }
    }
}

fn backoff(attempt: u32) -> Duration {
    const STEPS: [u64; 6] = [1, 2, 3, 5, 8, 10];
    let i = (attempt.saturating_sub(1) as usize).min(STEPS.len() - 1);
    Duration::from_secs(STEPS[i])
}

fn execute(inner: &Arc<Inner>, job: &Arc<Job>) -> JobEnd {
    let mut data = job.data.lock().unwrap();

    if !data.prepared {
        inner.set_state(job, JobState::Scanning, StateDetail::none());
        match prepare(inner, job, &mut data) {
            Ok(()) => {}
            Err(TaskError::Cancelled) => return JobEnd::Cancelled,
            Err(e) => return JobEnd::Failed(e.code(), e.message()),
        }
    }
    inner.mark_running(job);
    job.emit_progress(&*inner.sink, Phase::Copying, true);

    let hooks = JobHooks { inner, job };
    let ctx = TaskCtx {
        host: &*inner.host,
        ctl: &job.ctl,
        opts: &job.opts,
        kind: job.kind,
        hooks: &hooks,
    };

    let n = data.tasks.len();
    for idx in 0..n {
        if data.tasks[idx].is_finished() {
            continue;
        }
        *job.current.lock().unwrap() = data.tasks[idx].name.clone();
        let mut attempts = 0u32;
        loop {
            let marker = job.stats.activity.load(Ordering::Relaxed);
            let result = copy::run_task(&ctx, idx, &mut data.tasks[idx]);
            match result {
                Ok(outcome) => {
                    data.tasks[idx].state = TaskState::Done;
                    if let Some(j) = job.journal.lock().unwrap().as_ref() {
                        j.done(idx);
                    }
                    job.stats.files_done.fetch_add(1, Ordering::Relaxed);
                    if let Outcome::CopiedSourceKept(msg) = outcome {
                        job.stats.failed.fetch_add(1, Ordering::Relaxed);
                        inner
                            .sink
                            .task_failed(job.id, &data.tasks[idx].name, Code::Permission, &msg);
                    }
                    job.emit_progress(&*inner.sink, Phase::Copying, false);
                    break;
                }
                Err(TaskError::Cancelled) => return JobEnd::Cancelled,
                Err(e) if e.is_retryable() => {
                    if job.stats.activity.load(Ordering::Relaxed) != marker {
                        attempts = 0; // we got somewhere before it broke again
                    }
                    attempts += 1;
                    if attempts > job.opts.max_retries {
                        return JobEnd::Parked(PauseReason::Disconnected);
                    }
                    let mut detail = StateDetail::with(e.code(), e.message());
                    detail.a = attempts as i32;
                    detail.b = job.opts.max_retries as i32;
                    inner.set_state(job, JobState::WaitingDevice, detail);
                    if job.ctl.sleep(backoff(attempts)).is_err() {
                        return JobEnd::Cancelled;
                    }
                    inner.mark_running(job);
                }
                Err(e) => {
                    let code = e.code();
                    let msg = e.message();
                    {
                        let t = &mut data.tasks[idx];
                        copy::cleanup_partial(&*inner.host, t);
                        t.state = TaskState::Failed;
                        // The failed file no longer counts towards the totals.
                        add_signed(&job.stats.bytes_total, -(t.size as i64));
                        add_signed(&job.stats.bytes_done, -(t.counted as i64));
                        add_signed(&job.stats.verified, -(t.vcounted as i64));
                        t.counted = 0;
                        t.vcounted = 0;
                    }
                    if let Some(j) = job.journal.lock().unwrap().as_ref() {
                        j.failed(idx, code as i32);
                    }
                    job.stats.files_done.fetch_add(1, Ordering::Relaxed);
                    job.stats.failed.fetch_add(1, Ordering::Relaxed);
                    inner.sink.task_failed(job.id, &data.tasks[idx].name, code, &msg);
                    if code == Code::NoSpace {
                        // Every following file would fail the same way.
                        return JobEnd::Failed(code, msg);
                    }
                    break;
                }
            }
        }
    }

    if job.kind == JobKind::Move {
        // Remove folders that the move emptied. `remove_dir` refuses non-empty folders, so
        // anything that was skipped or failed (and therefore still lives there) stays.
        for d in &data.src_dirs {
            let _ = std::fs::remove_dir(d);
        }
    }
    JobEnd::Completed
}

fn prepare(inner: &Arc<Inner>, job: &Arc<Job>, data: &mut JobData) -> Result<(), TaskError> {
    let (plan, conflict) = data
        .spec
        .take()
        .ok_or_else(|| TaskError::internal("job has no plan"))?;

    let mut scan_cb = |files: u64, bytes: u64| {
        job.stats.files_total.store(files.min(u32::MAX as u64) as u32, Ordering::Relaxed);
        job.stats.bytes_total.store(bytes, Ordering::Relaxed);
        job.emit_progress(&*inner.sink, Phase::Scanning, false);
    };

    let expanded = match plan {
        Plan::Paths { sources, dest_dir } => {
            plan::expand_paths(job.kind, &sources, &dest_dir, conflict, &job.ctl, &mut scan_cb)?
        }
        Plan::Tasks { tasks } => plan::resolve_task_dsts(job.kind, tasks, conflict)?,
    };
    // `scan_cb` borrows `job`; it is done being used here.

    check_space(job.kind, &expanded.tasks)?;

    let total: u64 = expanded.tasks.iter().map(|t| t.size).sum();
    let pre_done = expanded.instant_files + expanded.skipped;
    job.stats.bytes_total.store(total, Ordering::Relaxed);
    job.stats.bytes_done.store(0, Ordering::Relaxed);
    job.stats.files_total.store(
        (expanded.tasks.len() as u64 + pre_done).min(u32::MAX as u64) as u32,
        Ordering::Relaxed,
    );
    job.stats
        .files_done
        .store(pre_done.min(u32::MAX as u64) as u32, Ordering::Relaxed);

    if !expanded.tasks.is_empty() {
        if let Ok(j) = Journal::create(
            &inner.cfg.journal_dir,
            job.id,
            job.kind,
            &job.opts,
            &expanded.tasks,
            &expanded.src_dirs,
        ) {
            *job.journal.lock().unwrap() = Some(Arc::new(j));
        }
    }
    data.tasks = expanded.tasks;
    data.src_dirs = expanded.src_dirs;
    data.prepared = true;
    Ok(())
}

/// Fail fast (before copying a single byte) when the destination is too small.
fn check_space(kind: JobKind, tasks: &[TaskRec]) -> Result<(), TaskError> {
    let Some(first) = tasks.iter().find(|t| !is_uri(&t.dst)) else {
        return Ok(());
    };
    let mut probe: Option<&Path> = Path::new(&first.dst).parent();
    while let Some(p) = probe {
        if p.exists() {
            break;
        }
        probe = p.parent();
    }
    let Some(root) = probe else { return Ok(()) };
    let Some(free) = free_space(root) else {
        return Ok(());
    };
    let needed: u64 = tasks
        .iter()
        .filter(|t| !is_uri(&t.dst))
        .filter(|t| !(kind == JobKind::Move && !is_uri(&t.src) && same_device(Path::new(&t.src), root)))
        .map(|t| t.size)
        .sum();
    if needed > free {
        return Err(TaskError::fatal(
            Code::NoSpace,
            format!("Not enough space on the destination: {needed} bytes needed, {free} bytes free"),
        ));
    }
    Ok(())
}

/// Path of the journal file for a job (exposed for the host UI / tests).
pub fn journal_file(dir: &Path, id: JobId) -> PathBuf {
    journal::journal_path(dir, id)
}
