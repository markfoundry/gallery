//! Kotlin `KeyedUploads`, `Tally`, `Attempt` and `ContentHasher`: the files of a run to a `KeyedTarget`, up to
//! `uploads_at_once` at once, in the order `UploadSlots` gives (docs/CLOUD_BACKUP.md 13.11). The uploads run on
//! `std::thread::scope` workers that only read the phone and talk to the target; the run's own thread (the one that calls
//! `run`) alone writes the ledger, counts, reports and asks the pacer after each file. The first end decides the run's ending
//! and halts the uploads still in flight; `run` returns only once every upload has ended, and an upload that finished
//! meanwhile is still recorded. With a hasher (13.14) each upload first hashes its file and asks `holder_of`: a file the
//! destination holds is recorded as a duplicate, and a file whose twin is in flight gives its slot back until the twin ends.

use crate::backup::engine::{Control, PauseKind, RunNotes};
use crate::backup::slots::{UploadSlots, MAX};
use crate::backup::target::{Fail, KeyedTarget};
use crate::cancel::Cancel;
use crate::ports::{BackupSource, Clock, SourceReader};
use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::mpsc::{self, RecvTimeoutError};
use std::sync::{Mutex, PoisonError};
use std::time::Duration;

/// What a run has counted so far. Written by the run's own thread only.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Tally {
    pub copied: u32,
    pub already: u32,
    pub failed: u32,
    pub skipped: u32,
    pub bytes: u64,
    pub done: u32,
    pub duplicates: u32,
    pub duplicate_bytes: u64,
}

/// How one try to copy a file ended.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Attempt {
    Copied(u64),
    Failed,
    Stopped,
    Held,
    TooBig,
}

/// What an upload asks between its reads: the host's hold, and a stop (the user's, or the run's own halt).
pub trait Halt: Sync {
    fn hold(&self) -> bool;
    fn stop(&self) -> bool;
}

/// How often the run's thread looks at the uploads' bytes while it waits for one to end.
pub const POLL_MS: u64 = 1_000;

/// Outcomes of a file for the run notes (Kotlin `BackupRunNotes.FILE_*`).
pub const FILE_COPIED: &str = "copied";
pub const FILE_ALREADY: &str = "already_there";
pub const FILE_FAILED: &str = "failed";
pub const FILE_TOO_BIG: &str = "too_big";
pub const FILE_STOPPED: &str = "stopped";
pub const FILE_ERROR: &str = "error";

// ------------------------------------------------------------------------------------------------------------ hashing

/// The read buffer of one upload's hashing.
pub const HASH_BUFFER: u64 = 1024 * 1024;

/// What hashing a file gave.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Hashed {
    /// The SHA-256 of the file as the plan has it, now.
    Known(String),
    /// Not hashed: the library cannot say, the read failed, or the file is not the plan's any more.
    Unknown,
    /// Stopped while it was read.
    Stopped,
}

/// Kotlin `ContentHasher`: the SHA-256 of a phone's file, trusted only for the file as the plan has it (exactly its size, and
/// the size, time and generation the library gave before the read still given after it). Kept for this run only.
pub struct ContentHasher<'a> {
    reader: &'a dyn SourceReader,
    known: Mutex<HashMap<String, (String, i64)>>,
}

impl<'a> ContentHasher<'a> {
    pub fn new(reader: &'a dyn SourceReader) -> ContentHasher<'a> {
        ContentHasher { reader, known: Mutex::new(HashMap::new()) }
    }

    pub fn hash(&self, s: &BackupSource, stop: &dyn Fn() -> bool) -> Hashed {
        let Some(before) = self.reader.stat(s.clone()) else { return Hashed::Unknown };
        if let Some((sha, generation)) = self.known.lock().unwrap_or_else(PoisonError::into_inner).get(&s.key) {
            if *generation == before.generation {
                return Hashed::Known(sha.clone());
            }
        }
        let mut hasher = gcb_core::hash::ContentHasher::new(s.size_bytes);
        let mut total = 0u64;
        loop {
            if stop() {
                return Hashed::Stopped;
            }
            match self.reader.read(s.clone(), total, HASH_BUFFER) {
                Ok(Some(b)) if b.is_empty() => break,
                Ok(Some(b)) => {
                    total += b.len() as u64;
                    if total > s.size_bytes {
                        return Hashed::Unknown;
                    }
                    hasher.push(&b);
                }
                _ => return Hashed::Unknown,
            }
        }
        // Written over while it was read, even with the same size and time: the generation moved on.
        let after = self.reader.stat(s.clone()).filter(|a| a.size_bytes == s.size_bytes && a.modified_ms == s.modified_ms);
        if total != s.size_bytes || after.map(|a| a.generation) != Some(before.generation) {
            return Hashed::Unknown;
        }
        let Ok(sha) = hasher.finish() else { return Hashed::Unknown };
        self.known.lock().unwrap_or_else(PoisonError::into_inner).insert(s.key.clone(), (sha.clone(), before.generation));
        Hashed::Known(sha)
    }
}

// ------------------------------------------------------------------------------------------------------------ the run

/// How one file's turn in a slot ended.
enum Outcome {
    There,
    Attempt(Attempt),
    Error(Fail),
    Holder(String),
    WaitFor(String),
    /// The upload's thread panicked (a bug): the run ends and the panic is passed on once every upload has ended.
    Panicked,
}

struct Ended {
    index: usize,
    slot: usize,
    outcome: Outcome,
    claimed: Option<String>,
}

/// Sends a `Panicked` end if the worker unwinds before it sent its own, so the run's thread never waits for an answer.
struct EndGuard<'a> {
    tx: &'a mpsc::Sender<Ended>,
    index: usize,
    slot: usize,
    armed: bool,
}

impl Drop for EndGuard<'_> {
    fn drop(&mut self) {
        if self.armed {
            let _ = self.tx.send(Ended { index: self.index, slot: self.slot, outcome: Outcome::Panicked, claimed: None });
        }
    }
}

/// One file tried as the engine tries one: with the shared halt and a callback for its bytes so far.
pub type CopyFn<'a> = dyn Fn(&BackupSource, &dyn Halt, &dyn Fn(u64)) -> Result<Attempt, Fail> + Sync + 'a;

/// What the run's thread does with each file (Kotlin's `report`, `record`, `leaveAlone`, `recordDuplicate`).
pub trait RunSink {
    /// Progress: the file named and the bytes the uploads in flight have read so far.
    fn report(&mut self, tally: &Tally, current: &str, in_flight: u64);
    fn record(&mut self, s: &BackupSource) -> Result<(), Fail>;
    fn leave_alone(&mut self, s: &BackupSource) -> Result<(), Fail>;
    fn record_duplicate(&mut self, s: &BackupSource, path: &str) -> Result<(), Fail>;
}

pub struct KeyedUploads<'a> {
    pub target: &'a dyn KeyedTarget,
    pub control: &'a dyn Control,
    pub notes: &'a dyn RunNotes,
    pub cancel: &'a Cancel,
    pub clock: &'a dyn Clock,
    pub copy: &'a CopyFn<'a>,
    pub hasher: Option<&'a ContentHasher<'a>>,
    pub poll_ms: u64,
}

/// The shared halt of the uploads: the run's own end, the user's stop, the host's hold.
struct Shared<'a> {
    halted: &'a AtomicBool,
    control: &'a dyn Control,
    cancel: &'a Cancel,
}

impl Halt for Shared<'_> {
    fn hold(&self) -> bool {
        self.control.hold()
    }

    fn stop(&self) -> bool {
        self.halted.load(Ordering::SeqCst) || self.cancel.is_cancelled() || self.control.stop()
    }
}

/// The dispatcher's own state (the run's thread only).
struct Run<'r> {
    end: Option<crate::error::BackupEnd>,
    failure: Option<Fail>,
    panicked: bool,
    paused: bool,
    halted: &'r AtomicBool,
    /// The host's limit as the pacer last approved it: it may go down at any time but goes up only where the pacer was asked
    /// (the start, and right after a file's end for which it said to go on). A limit that rose between two file ends would
    /// start files that no pause check looked at.
    approved: i32,
    /// The limit last told to the run's notes.
    announced: u32,
}

impl Run<'_> {
    fn stop_all(&mut self, target: &dyn KeyedTarget) {
        if !self.halted.swap(true, Ordering::SeqCst) {
            target.halt(true);
        }
    }

    fn end_with(&mut self, e: crate::error::BackupEnd, target: &dyn KeyedTarget) {
        if self.end.is_none() && self.failure.is_none() {
            self.end = Some(e);
        }
        self.stop_all(target);
    }

    /// The first end decides: a later one is mostly what halting the others made of them. A fault that is not one of the
    /// run's endings (Kotlin `unexpected`: here a ledger that refused a write, the phone not full) is passed on whatever
    /// came first.
    fn fail(&mut self, f: Fail, target: &dyn KeyedTarget) {
        let unexpected = |f: &Fail| matches!(f, Fail::Ledger);
        if self.end.is_none() && self.failure.is_none() || unexpected(&f) && !self.failure.as_ref().is_some_and(unexpected) {
            self.failure = Some(f);
        }
        self.stop_all(target);
    }
}

impl KeyedUploads<'_> {
    fn stopped(&self) -> bool {
        self.cancel.is_cancelled() || self.control.stop()
    }

    /// How many uploads may be in flight now, of the target's own `n`; the notes are told when it changes.
    fn allowed_now(&self, run: &mut Run, n: u32) -> i32 {
        let now = self.control.uploads_allowed().min(run.approved).clamp(1, n as i32);
        if now as u32 != run.announced {
            run.announced = now as u32;
            self.notes.uploads_limit(now as u32, n);
        }
        now
    }

    /// The phone says to leave it alone (the pacer after a file, or the host's urgent pause): what `why` says of the uploads in
    /// flight, or the hold, decides the end.
    fn paused_by_phone(&self, run: &mut Run, why: Option<PauseKind>) {
        use crate::error::BackupEnd;
        let held = self.control.hold();
        self.notes.paused(why, held);
        match (why, held) {
            (Some(PauseKind::LetUploadsFinish), _) => run.paused = true,
            (_, true) => run.end_with(BackupEnd::Held, self.target),
            _ => run.end_with(BackupEnd::Stopped, self.target),
        }
    }

    /// Runs every file of `sources`; the run's end, or what ended it (for the engine to word). A panic of an upload is passed on.
    pub fn run(&self, sources: &[BackupSource], tally: &mut Tally, sink: &mut dyn RunSink) -> Result<crate::error::BackupEnd, Fail> {
        use crate::error::BackupEnd;
        let n = self.target.uploads_at_once().clamp(1, MAX) as usize;
        let mut slots = UploadSlots::new(n as u32, self.target.upload_memory_budget());
        for (i, s) in sources.iter().enumerate() {
            slots.add(i, s.size_bytes, self.target.upload_memory(s));
        }
        let halted = AtomicBool::new(false);
        let shared = Shared { halted: &halted, control: self.control, cancel: self.cancel };
        let partial: Vec<AtomicU64> = (0..n).map(|_| AtomicU64::new(0)).collect();
        let claims: Mutex<HashMap<String, usize>> = Mutex::new(HashMap::new());
        let too_big_from = AtomicU64::new(u64::MAX);
        let (job_tx, job_rx) = mpsc::channel::<(usize, usize)>();
        let job_rx = Mutex::new(job_rx);
        let (end_tx, end_rx) = mpsc::channel::<Ended>();
        let mut run = Run { end: None, failure: None, panicked: false, paused: false, halted: &halted, approved: self.control.uploads_allowed(), announced: n as u32 };

        let bug = std::thread::scope(|scope| {
            let mut workers = Vec::with_capacity(n);
            for _ in 0..n {
                let end_tx = end_tx.clone();
                let (job_rx, shared, partial, claims, too_big_from) = (&job_rx, &shared, &partial, &claims, &too_big_from);
                workers.push(scope.spawn(move || {
                    loop {
                        let job = job_rx.lock().unwrap_or_else(PoisonError::into_inner).recv();
                        let Ok((index, slot)) = job else { return };
                        let mut guard = EndGuard { tx: &end_tx, index, slot, armed: true };
                        let (outcome, claimed) = self.work(&sources[index], index, slot, shared, partial, claims, too_big_from);
                        guard.armed = false;
                        let _ = end_tx.send(Ended { index, slot, outcome, claimed });
                    }
                }));
            }
            drop(end_tx);

            let mut free: VecDeque<usize> = (0..n).collect();
            let mut waiting: HashMap<String, Vec<usize>> = HashMap::new();
            let mut started_at: HashMap<usize, i64> = HashMap::new();
            let mut in_flight = 0usize;
            let mut current = String::new();
            let mut reported = 0u64;
            let in_flight_bytes = || partial.iter().map(|p| p.load(Ordering::SeqCst)).sum::<u64>();

            let handle = |e: Ended, run: &mut Run, slots: &mut UploadSlots, free: &mut VecDeque<usize>, waiting: &mut HashMap<String, Vec<usize>>, started_at: &mut HashMap<usize, i64>, tally: &mut Tally, sink: &mut dyn RunSink, current: &mut String| {
                free.push_back(e.slot);
                slots.ended(e.index);
                partial[e.slot].store(0, Ordering::SeqCst);
                let s = &sources[e.index];
                let put_back = |i: usize, slots: &mut UploadSlots| slots.put_back(i, sources[i].size_bytes, self.target.upload_memory(&sources[i]));
                // Its twins go again whatever became of it: they find its object, or are uploaded themselves.
                if let Some(c) = &e.claimed {
                    let mut cl = claims.lock().unwrap_or_else(PoisonError::into_inner);
                    if cl.get(c) == Some(&e.index) {
                        cl.remove(c);
                        drop(cl);
                        for i in waiting.remove(c).unwrap_or_default() {
                            put_back(i, slots);
                        }
                    }
                }
                // How long the file took, on the clock that only goes up (Kotlin `KeyedUploads.clock`): never the wall clock.
                let now = self.clock.elapsed_ms();
                let seconds = ((now - started_at.remove(&e.index).unwrap_or(now)) / 1000).max(0) as u64;
                let noted = |outcome: &str| self.notes.file_ended(u64::try_from(s.media_id).unwrap_or(0), s.size_bytes, seconds, outcome);
                let counted = |run: &mut Run, tally: &mut Tally, sink: &mut dyn RunSink, current: &mut String, block: &mut dyn FnMut(&mut Tally, &mut dyn RunSink) -> Result<(), Fail>| {
                    if let Err(f) = block(tally, sink) {
                        run.fail(f, self.target);
                    }
                    tally.done += 1;
                    *current = s.name.clone();
                    sink.report(tally, &s.name, in_flight_bytes());
                    if run.end.is_none() && run.failure.is_none() && !run.paused && (tally.done as usize) < sources.len() {
                        if self.control.between() {
                            run.approved = self.control.uploads_allowed();
                        } else {
                            self.paused_by_phone(run, self.control.paused_for());
                        }
                    }
                };
                match e.outcome {
                    Outcome::Panicked => {
                        noted(FILE_ERROR);
                        run.panicked = true;
                        run.stop_all(self.target);
                    }
                    Outcome::Error(f) => {
                        noted(FILE_ERROR);
                        run.fail(f, self.target);
                    }
                    Outcome::There => {
                        noted(FILE_ALREADY);
                        counted(run, tally, sink, current, &mut |t, k| {
                            k.record(s)?;
                            t.already += 1;
                            Ok(())
                        });
                    }
                    Outcome::Holder(path) => counted(run, tally, sink, current, &mut |t, k| {
                        k.record_duplicate(s, &path)?;
                        t.duplicates += 1;
                        t.duplicate_bytes += s.size_bytes;
                        Ok(())
                    }),
                    Outcome::WaitFor(sha) => {
                        // The twin may have ended before this was handled: then it goes again at once.
                        if claims.lock().unwrap_or_else(PoisonError::into_inner).contains_key(&sha) {
                            waiting.entry(sha).or_default().push(e.index);
                        } else {
                            put_back(e.index, slots);
                        }
                    }
                    Outcome::Attempt(Attempt::Copied(bytes)) => {
                        noted(FILE_COPIED);
                        counted(run, tally, sink, current, &mut |t, k| {
                            k.record(s)?;
                            t.copied += 1;
                            t.bytes += bytes;
                            Ok(())
                        });
                    }
                    Outcome::Attempt(Attempt::Failed) => {
                        noted(FILE_FAILED);
                        counted(run, tally, sink, current, &mut |t, _| {
                            t.failed += 1;
                            Ok(())
                        });
                    }
                    Outcome::Attempt(Attempt::TooBig) => {
                        noted(FILE_TOO_BIG);
                        too_big_from.fetch_min(s.size_bytes, Ordering::SeqCst);
                        counted(run, tally, sink, current, &mut |t, k| {
                            k.leave_alone(s)?;
                            t.skipped += 1;
                            Ok(())
                        });
                    }
                    Outcome::Attempt(Attempt::Stopped) => {
                        noted(FILE_STOPPED);
                        run.end_with(BackupEnd::Stopped, self.target);
                    }
                    Outcome::Attempt(Attempt::Held) => {
                        noted(FILE_STOPPED);
                        run.end_with(BackupEnd::Held, self.target);
                    }
                }
            };

            loop {
                // Start what may start.
                while run.end.is_none() && run.failure.is_none() && !run.panicked {
                    if self.control.hold() {
                        run.end_with(BackupEnd::Held, self.target);
                        break;
                    }
                    if self.stopped() {
                        run.end_with(BackupEnd::Stopped, self.target);
                        break;
                    }
                    // A file waits: the host may say now, not at the next file's end, that the phone is to be left alone. Asked
                    // while a pause that lets the uploads finish is on, too: memory that runs short then still ends them.
                    // Already paused, only an end counts (another "let them finish" is no new pause).
                    if slots.has_waiting() {
                        if let Some(why) = self.control.urgent_pause() {
                            if !run.paused || why == PauseKind::EndUploads {
                                self.paused_by_phone(&mut run, Some(why));
                                break;
                            }
                        }
                    }
                    if run.paused {
                        break;
                    }
                    let allowed = self.allowed_now(&mut run, n as u32);
                    let Some(index) = slots.take_within(allowed, self.control.big_uploads_allowed()) else { break };
                    let Some(slot) = free.pop_front() else {
                        slots.ended(index);
                        break;
                    };
                    started_at.insert(index, self.clock.elapsed_ms());
                    if job_tx.send((index, slot)).is_err() {
                        slots.ended(index);
                        free.push_front(slot);
                        break;
                    }
                    in_flight += 1;
                }
                if in_flight == 0 {
                    break;
                }
                match end_rx.recv_timeout(Duration::from_millis(self.poll_ms)) {
                    Ok(e) => {
                        in_flight -= 1;
                        handle(e, &mut run, &mut slots, &mut free, &mut waiting, &mut started_at, tally, sink, &mut current);
                    }
                    Err(RecvTimeoutError::Timeout) => {
                        // A long file still moves the bar: what the uploads read so far, at the pace of the poll.
                        let bytes = in_flight_bytes();
                        if bytes != reported {
                            reported = bytes;
                            sink.report(tally, &current, bytes);
                        }
                    }
                    Err(RecvTimeoutError::Disconnected) => break,
                }
                self.notes.heartbeat(tally.done, sources.len() as u32, tally.bytes + in_flight_bytes(), in_flight as u32);
            }
            // Nothing of the run outlives it: what is still in flight is halted, waited for, and counted.
            while in_flight > 0 {
                let Ok(e) = end_rx.recv() else { break };
                in_flight -= 1;
                handle(e, &mut run, &mut slots, &mut free, &mut waiting, &mut started_at, tally, sink, &mut current);
            }
            drop(job_tx);
            // Every worker is joined here, so a bug of one comes out as itself, after the halt is lifted.
            let mut bug = None;
            for w in workers {
                if let Err(payload) = w.join() {
                    bug.get_or_insert(payload);
                }
            }
            bug
        });
        // The end of the run (the last segment of the index) still reaches the destination.
        if halted.load(Ordering::SeqCst) {
            self.target.halt(false);
        }
        if let Some(payload) = bug {
            std::panic::resume_unwind(payload);
        }
        if run.panicked {
            panic!("an upload thread panicked");
        }
        if let Some(f) = run.failure {
            return Err(f);
        }
        Ok(run.end.unwrap_or(if run.paused && (tally.done as usize) < sources.len() { BackupEnd::Stopped } else { BackupEnd::Complete }))
    }

    #[allow(clippy::too_many_arguments)]
    fn work(&self, s: &BackupSource, index: usize, slot: usize, shared: &Shared, partial: &[AtomicU64], claims: &Mutex<HashMap<String, usize>>, too_big_from: &AtomicU64) -> (Outcome, Option<String>) {
        match self.target.already_has(s) {
            Ok(true) => return (Outcome::There, None),
            Ok(false) => {}
            Err(f) => return (Outcome::Error(f), None),
        }
        if s.size_bytes >= too_big_from.load(Ordering::SeqCst) {
            return (Outcome::Attempt(Attempt::TooBig), None);
        }
        let mut claimed = None;
        if let Some(h) = self.hasher {
            match h.hash(s, &|| shared.stop() || shared.hold()) {
                Hashed::Stopped => return (Outcome::Attempt(if self.control.hold() { Attempt::Held } else { Attempt::Stopped }), None),
                Hashed::Known(sha) => {
                    match self.target.holder_of(s, &sha) {
                        Ok(Some(path)) => return (Outcome::Holder(path), None),
                        Ok(None) => {}
                        Err(f) => return (Outcome::Error(f), None),
                    }
                    let mut cl = claims.lock().unwrap_or_else(PoisonError::into_inner);
                    if cl.contains_key(&sha) {
                        return (Outcome::WaitFor(sha), None);
                    }
                    cl.insert(sha.clone(), index);
                    claimed = Some(sha);
                }
                Hashed::Unknown => {}
            }
        }
        let progress = |bytes: u64| partial[slot].store(bytes, Ordering::SeqCst);
        match (self.copy)(s, shared, &progress) {
            Ok(a) => (Outcome::Attempt(a), claimed),
            Err(f) => (Outcome::Error(f), claimed),
        }
    }
}
