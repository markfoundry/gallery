//! Kotlin `BackupEngine` (its bucket half), `BackupControl`, `BackupProgress`, `PauseKind`, `BackupRunNotes` and
//! `BackupRunning`: one run over the plan to a `KeyedTarget`. Every file is written into the ledger only once it is in the
//! bucket; a run that dies loses at most the files in flight. Uploads run on `std::thread::scope` workers (`keyed_uploads`);
//! the run's `Cancel` stops them all and cancels their doors. The drive half of the Kotlin engine (folders, names, read back,
//! `DrivePresence`) is not here: no port gives the engine a drive.

use crate::backup::endings::{self, BackupFinish};
use crate::backup::keyed_uploads::{Attempt, ContentHasher, Halt, KeyedUploads, RunSink, Tally, POLL_MS};
use crate::backup::plan::{self, by_key, TOO_BIG};
use crate::backup::slots::MAX;
use crate::backup::target::{Fail, KeyedTarget, StoredCopy};
use crate::cancel::Cancel;
use crate::error::BackupEnd;
use crate::ports::{BackupRecord, BackupRemoved, BackupRun, BackupSkip, BackupSource, Clock, Ledger, PortError, SourceReader};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Condvar, Mutex, PoisonError};

/// What a run did (Kotlin `BackupResult`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupResult {
    pub end: BackupEnd,
    pub copied: u32,
    /// Files that were at the destination already (a lost ledger, or a kill before the ledger was written).
    pub already_there: u32,
    pub failed: u32,
    pub bytes: u64,
    /// Files not looked at when the run ended early.
    pub remaining: u32,
    /// Files the destination refuses for their size: left alone until they change.
    pub skipped: u32,
    /// Files the index lists that the bucket no longer holds, not put right by this run.
    pub lost: u32,
    /// Index segments that cannot be read, or numbers no segment carries.
    pub damaged: u32,
    /// Files the bucket held the bytes of already, recorded as held by that object and not uploaded, and their size.
    pub duplicates: u32,
    pub duplicate_bytes: u64,
    /// Files left out because their copy was deleted from the backup on purpose (spec/CLOUD_DELETE.md section 5.4).
    pub removed: u32,
}

impl Default for BackupResult {
    fn default() -> BackupResult {
        BackupResult { end: BackupEnd::Complete, copied: 0, already_there: 0, failed: 0, bytes: 0, remaining: 0, skipped: 0, lost: 0, damaged: 0, duplicates: 0, duplicate_bytes: 0, removed: 0 }
    }
}

/// How far a run has got (Kotlin `BackupProgress`): files and bytes, and the name of the file it is on (for the page only).
/// `bytes_skipped`: the part of `bytes_done` that is files the destination already held (nothing was sent for them): the bar
/// counts them, a count of what went over the network leaves them out.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Progress {
    pub done: u32,
    pub total: u32,
    pub bytes_done: u64,
    pub bytes_total: u64,
    pub current: String,
    pub bytes_skipped: u64,
}

/// Why the host paused a run (Kotlin `PauseKind`): either way no file starts after it. `LetUploadsFinish`: the ones in flight
/// finish; `EndUploads`: they are ended as a stop ends them.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PauseKind {
    LetUploadsFinish,
    EndUploads,
}

/// What the host does to a run (Kotlin `BackupControl`), asked from the run's thread and the uploads': every method has a
/// default, so a host that only stops with the `Cancel` passes `NoControl`.
pub trait Control: Send + Sync {
    /// A stop besides the run's `Cancel`.
    fn stop(&self) -> bool {
        false
    }
    /// Something else needs the photos left alone (an unfinished Vault import): the run ends as `Held`.
    fn hold(&self) -> bool {
        false
    }
    /// Asked after every file but the last (the pacer): false ends the run at that file boundary.
    fn between(&self) -> bool {
        true
    }
    /// Why the last `between` said false when nobody stopped the run.
    fn paused_for(&self) -> Option<PauseKind> {
        None
    }
    fn progress(&self, _p: Progress) {}
    /// How many uploads may be in flight now. The host narrows it at once, at any time: files in flight above it finish, and
    /// none starts until fewer run. It is raised only where the pacer was asked: at the start of the run, and right after a
    /// file's end for which `between` said to go on. It never raises the target's own count, and under one is one.
    fn uploads_allowed(&self) -> i32 {
        MAX as i32
    }
    /// Asked before a file starts, while one waits: the host's answer to a pause that must not wait for a file to end (memory
    /// has run short), or `None`. Treated as a false `between`. Must be quick and must not sleep.
    fn urgent_pause(&self) -> Option<PauseKind> {
        None
    }
    /// Of `uploads_allowed`, how many may be files of `slots::SMALL_BELOW` or more; zero: big files alone, after every small
    /// one (`UploadSlots::take_within`).
    fn big_uploads_allowed(&self) -> i32 {
        MAX as i32
    }
    /// Told once, before the first file is sent, how many bytes the destination fetched to read its list of what was deleted,
    /// when that is more than none: `progress` counts only what is sent.
    fn list_read(&self, _bytes: u64) {}
}

pub struct NoControl;

impl Control for NoControl {}

/// What the run says in the log besides its progress (Kotlin `BackupRunNotes`), from the run's own thread. Ids, counts and
/// kinds only: a file is named by its media id (Kotlin passes `mediaId`), which the host can map back to its row.
pub trait RunNotes: Send + Sync {
    fn planned(&self, _files: u32, _bytes: u64, _uploads: u32) {}
    fn heartbeat(&self, _done: u32, _total: u32, _bytes_done: u64, _in_flight: u32) {}
    fn paused(&self, _kind: Option<PauseKind>, _held: bool) {}
    /// The uploads at once the host allows changed: `allowed` now, of `usual` (the target's own count). Told when it differs
    /// from the last one told, and for a limit already below `usual` at the start.
    fn uploads_limit(&self, _allowed: u32, _usual: u32) {}
    fn file_ended(&self, _media_id: u64, _size_bytes: u64, _seconds: u64, _outcome: &str) {}
}

pub struct NoNotes;

impl RunNotes for NoNotes {}

/// Kotlin `BackupRunning`: whether a run is still inside its work, so what must not happen under a run waits for it.
#[derive(Default)]
pub struct BackupRunning {
    inside: Mutex<u32>,
    left: Condvar,
}

impl BackupRunning {
    pub fn enter(&self) {
        *self.inside.lock().unwrap_or_else(PoisonError::into_inner) += 1;
    }

    /// Enters only when no run is inside: false means one is going.
    pub fn try_enter(&self) -> bool {
        let mut n = self.inside.lock().unwrap_or_else(PoisonError::into_inner);
        if *n > 0 {
            return false;
        }
        *n += 1;
        true
    }

    pub fn exit(&self) {
        let mut n = self.inside.lock().unwrap_or_else(PoisonError::into_inner);
        *n = n.saturating_sub(1);
        self.left.notify_all();
    }

    /// True once no run is inside; false when `timeout_ms` passes first.
    pub fn await_idle(&self, timeout_ms: u64) -> bool {
        let n = self.inside.lock().unwrap_or_else(PoisonError::into_inner);
        let (n, _) = self.left.wait_timeout_while(n, std::time::Duration::from_millis(timeout_ms), |n| *n > 0).unwrap_or_else(PoisonError::into_inner);
        *n == 0
    }
}

/// The read size of one upload (Kotlin `BackupEngine.CHUNK`).
pub const CHUNK: u64 = 256 * 1024;
/// A long file reports its bytes this often.
pub const REPORT_EVERY: u64 = 8 * 1024 * 1024;
/// A file is tried this often before it counts as failed.
pub const ATTEMPTS: u32 = 2;

pub struct BackupEngine {
    pub ledger: Arc<dyn Ledger>,
    pub reader: Arc<dyn SourceReader>,
    pub clock: Arc<dyn Clock>,
}

/// The run's own thread's side of the uploads: the ledger, the counts and the progress.
/// A ledger write that failed: only a ledger with no room is Kotlin's `LedgerFull` (`PortError::Full`).
fn ledger_fail(e: PortError) -> Fail {
    match e {
        PortError::Full => Fail::LedgerFull,
        _ => Fail::Ledger,
    }
}

/// The fixed word of a run that failed because the ledger refused a write while the phone had room.
pub const LEDGER_REFUSED: &str = "the ledger refused a write";

/// What a run fails with when the ledger refused a write and the phone is not full. Kotlin's `run` has no ending for it:
/// the ledger's throw leaves it, after the target was put down, and the worker saves no ending and tries the run again.
/// Here it is the run's typed error, which a host gets as its call's `HostError::Failed` (docs/RUST_WIRING.md section 3):
/// never a panic, which a host whose library aborts on one could not outlive.
fn ledger_refused() -> PortError {
    PortError::Failed { what: LEDGER_REFUSED.to_owned() }
}

struct Sink<'a> {
    engine: &'a BackupEngine,
    target: &'a dyn KeyedTarget,
    target_id: String,
    control: &'a dyn Control,
    total: u32,
    needed: u64,
}

impl Sink<'_> {
    fn write(&self, s: &BackupSource, path: String, stored: Option<StoredCopy>) -> Result<(), Fail> {
        let (sha256, copy_tag) = stored.map(|c| (c.sha256, c.tag)).unzip();
        let r = BackupRecord { key: s.key.clone(), size_bytes: s.size_bytes, modified_ms: s.modified_ms, dest_path: path, at_ms: self.engine.clock.now_ms(), sha256, copy_tag };
        self.engine.ledger.record(self.target_id.clone(), r).map_err(ledger_fail)
    }
}

impl RunSink for Sink<'_> {
    fn report(&mut self, t: &Tally, current: &str, in_flight: u64) {
        // A file skipped as a duplicate moves the bar as far as one copied.
        self.control.progress(Progress { done: t.done, total: self.total, bytes_done: t.bytes + t.duplicate_bytes + in_flight, bytes_total: self.needed, current: current.to_owned(), bytes_skipped: t.duplicate_bytes });
    }

    fn record(&mut self, s: &BackupSource) -> Result<(), Fail> {
        // The row keeps what this run's own upload stored (its hash and the bucket's tag), when the bucket vouched for it.
        let stored = self.target.stored_as(s);
        self.write(s, self.target.path_for(s), stored)
    }

    fn leave_alone(&mut self, s: &BackupSource) -> Result<(), Fail> {
        let skip = BackupSkip { key: s.key.clone(), size_bytes: s.size_bytes, modified_ms: s.modified_ms, reason: TOO_BIG.to_owned(), at_ms: self.engine.clock.now_ms() };
        self.engine.ledger.skip(self.target_id.clone(), skip);
        Ok(())
    }

    fn record_duplicate(&mut self, s: &BackupSource, path: &str) -> Result<(), Fail> {
        self.write(s, path.to_owned(), None)
    }
}

impl BackupEngine {
    /// One run of `sources` to `target`. Never panics on a bucket's or a file's bytes; ends however the run ends.
    ///
    /// `Err` only when the ledger refused a write and the phone has room (`LEDGER_REFUSED`), at the point Kotlin's throw
    /// leaves `run`: the target was put down and the late deletions were tried first. A refusal while the files went has
    /// no result and writes no "last run" (Kotlin never reaches `result()`); a refusal of the late deletions comes after
    /// the run's own ending was made, so its "last run" is written, as Kotlin's `finally` throws after `result()` ran.
    pub fn run(&self, target: &dyn KeyedTarget, sources: &[BackupSource], control: &dyn Control, notes: &dyn RunNotes, cancel: &Arc<Cancel>) -> Result<BackupResult, PortError> {
        let mut tally = Tally::default();
        let mut jobs = 0usize;
        let mut left_out = 0u32;
        let end = self.run_inner(target, sources, control, notes, cancel, &mut tally, &mut jobs, &mut left_out);
        // However the run ended, the target puts down what it holds (the index).
        target.finish_run();
        // A file this run sent whose id another device deleted meanwhile: its entry was left out, and its row says so now, not
        // at some later run. A ledger with no room leaves it to the next run's read of the list.
        let mut refused = false;
        for (place, at) in target.deleted_meanwhile() {
            match self.ledger.mark_removed(target.id(), place, at) {
                Ok(_) => {}
                Err(PortError::Full) => break,
                Err(_) => {
                    refused = true;
                    break;
                }
            }
        }
        let end = match end {
            Ok(e) => e,
            Err(Fail::Cloud(why)) => BackupEnd::Cloud(why),
            Err(Fail::Stopped) => {
                if control.hold() {
                    BackupEnd::Held
                } else {
                    BackupEnd::Stopped
                }
            }
            Err(Fail::LedgerFull) => BackupEnd::PhoneFull,
            Err(Fail::Ledger) => return Err(ledger_refused()),
            Err(Fail::Refused { needed, free }) => return Ok(BackupResult { end: BackupEnd::Refused { needed, free }, remaining: jobs as u32, ..BackupResult::default() }),
            Err(Fail::File | Fail::TooBig) => BackupEnd::Cloud(crate::error::CloudWhy::NoConnection),
        };
        let t = &tally;
        let remaining = (jobs as i64 - i64::from(t.copied) - i64::from(t.already) - i64::from(t.failed) - i64::from(t.skipped) - i64::from(t.duplicates)).max(0) as u32;
        if t.copied > 0 || end == BackupEnd::Complete {
            let run = BackupRun { finished_ms: self.clock.now_ms(), copied: t.copied, bytes: t.bytes, failed: t.failed, complete: end == BackupEnd::Complete };
            self.ledger.set_last_run(target.id(), run);
        }
        if refused {
            return Err(ledger_refused());
        }
        Ok(BackupResult {
            end,
            copied: t.copied,
            already_there: t.already,
            failed: t.failed,
            bytes: t.bytes,
            remaining,
            skipped: t.skipped,
            lost: target.lost_count(),
            damaged: target.damaged_count(),
            duplicates: t.duplicates,
            duplicate_bytes: t.duplicate_bytes,
            removed: left_out,
        })
    }

    #[allow(clippy::too_many_arguments)]
    fn run_inner(&self, target: &dyn KeyedTarget, sources: &[BackupSource], control: &dyn Control, notes: &dyn RunNotes, cancel: &Arc<Cancel>, tally: &mut Tally, jobs: &mut usize, left_out: &mut u32) -> Result<BackupEnd, Fail> {
        let stopped = || cancel.is_cancelled() || control.stop();
        if control.hold() {
            return Ok(BackupEnd::Held);
        }
        if stopped() {
            return Ok(BackupEnd::Stopped);
        }
        if !self.ledger.has_room() {
            return Ok(BackupEnd::PhoneFull);
        }
        let id = target.id();
        let mut records = by_key(&self.ledger.records(id.clone()), |r| &r.key);
        // Without a second look at the destination: what the ledger and the target already know decides. The refused and the
        // deleted files are read with each plan, as Kotlin's: a deleted file is left out and counted.
        let mut plan = |records: &HashMap<String, BackupRecord>| -> Vec<BackupSource> {
            let skipped = by_key(&self.ledger.skipped(id.clone()), |k| &k.key);
            let removed = by_key(&self.ledger.removed(id.clone()), |g| &g.key);
            let plan = plan::plan(sources, records, &skipped, |r| target.is_there(r), &removed);
            *left_out = plan.removed;
            plan.pending
        };
        // A bucket is believed, not listed, except for what it found missing when it checked its own index, a few days apart.
        target.prepare(records.len())?;
        let mut pending = plan(&records);
        *jobs = pending.len();
        if control.hold() {
            return Ok(BackupEnd::Held);
        }
        if stopped() {
            return Ok(BackupEnd::Stopped);
        }
        if !pending.is_empty() {
            target.preflight()?;
            // A destination that found itself wiped (no key object) was planned from rows that are not true: planned again.
            if target.needs_replan() {
                target.prepare(records.len())?;
                pending = plan(&records);
                *jobs = pending.len();
            }
            // A bucket's list is read before anything is sent: what was deleted from the backup, here or on another device, is
            // settled in the ledger and left out of this run (spec/CLOUD_DELETE.md sections 3.6, 5.3 and 5.4).
            if !pending.is_empty() && self.settle_deletions(target, &id, &records, &pending, control)? {
                records = by_key(&self.ledger.records(id.clone()), |r| &r.key);
                pending = plan(&records);
                *jobs = pending.len();
            }
            target.planned(pending.len(), records.len())?;
        }
        let needed: u64 = pending.iter().map(|s| s.size_bytes).sum();
        notes.planned(pending.len() as u32, needed, target.uploads_at_once().clamp(1, MAX));
        // A bucket says no free space (Kotlin freeBytes null): the check passes.
        if let Some((needed, free)) = plan::space_refused(needed, None) {
            return Err(Fail::Refused { needed, free });
        }
        let hasher_store = (!pending.is_empty() && target.read_contents()).then(|| ContentHasher::new(&*self.reader));
        let reader = &*self.reader;
        let copy = |s: &BackupSource, halt: &dyn Halt, partial: &dyn Fn(u64)| copy_file(target, reader, s, halt, partial);
        let uploads = KeyedUploads { target, control, notes, cancel, clock: &*self.clock, copy: &copy, hasher: hasher_store.as_ref(), poll_ms: POLL_MS };
        let mut sink = Sink { engine: self, target, target_id: id, control, total: pending.len() as u32, needed };
        uploads.run(&pending, tally, &mut sink)
    }
}

impl BackupEngine {
    /// Kotlin `settleDeletions`: sets the ledger beside what the target's list says was deleted from the backup; true when a
    /// row changed, so the plan is made again.
    /// - A copied row whose object is deleted moves to the removed rows, with every file recorded as held by that object.
    /// - A removed row whose object is live again with an entry later than the row's tombstone (put back on another device)
    ///   is a copied row again.
    /// - A file about to be sent whose own object is deleted (no row: a lost ledger, a new phone with the same file) gets a
    ///   removed row instead of an upload. An edited or moved file has another id, so it is not one of these and is sent.
    fn settle_deletions(&self, target: &dyn KeyedTarget, id: &str, records: &HashMap<String, BackupRecord>, pending: &[BackupSource], control: &dyn Control) -> Result<bool, Fail> {
        let rows = self.ledger.removed(id.to_owned());
        let removed = by_key(&rows, |g| &g.key);
        let Some(d) = target.deletions(&removed.values().map(|g| g.dest_path.clone()).collect())? else { return Ok(false) };
        if d.fetched_bytes > 0 {
            control.list_read(d.fetched_bytes);
        }
        let full = ledger_fail;
        let mut changed = false;
        let mut places: Vec<&str> = records.values().map(|r| r.dest_path.as_str()).collect::<HashSet<_>>().into_iter().collect();
        places.sort_unstable();
        for place in places {
            let Some(at) = d.removed_at.get(place) else { continue };
            if self.ledger.mark_removed(id.to_owned(), place.to_owned(), *at).map_err(full)? > 0 {
                changed = true;
            }
        }
        let mut looked: HashSet<&str> = HashSet::new();
        for row in rows.iter().filter(|g| removed.get(&g.key) == Some(g)) {
            if !looked.insert(&row.dest_path) {
                continue;
            }
            let Some(live) = d.live_at.get(&row.dest_path) else { continue };
            if !d.removed_at.contains_key(&row.dest_path) && *live > row.at_ms && self.ledger.unremove(id.to_owned(), row.dest_path.clone()).map_err(full)? > 0 {
                changed = true;
            }
        }
        let mut again = HashSet::new();
        for s in pending {
            let place = target.path_for(s);
            // "Back up again" of exactly this file is the one way past: it is sent as a new copy even when its old object is still there.
            if removed.get(&s.key).is_some_and(|g| g.again && g.size_bytes == s.size_bytes && g.modified_ms == s.modified_ms) {
                again.insert(place);
                continue;
            }
            let Some(at) = d.removed_at.get(&place) else { continue };
            let gone = BackupRemoved { key: s.key.clone(), size_bytes: s.size_bytes, modified_ms: s.modified_ms, dest_path: place, at_ms: *at, again: false };
            self.ledger.record_removed(id.to_owned(), gone).map_err(full)?;
            changed = true;
        }
        if !again.is_empty() {
            target.back_up_again(&again);
        }
        Ok(changed)
    }
}

/// Kotlin `copyFile`: up to `ATTEMPTS` tries; a try cut short by a stop or a hold is not made again.
pub fn copy_file(target: &dyn KeyedTarget, reader: &dyn SourceReader, s: &BackupSource, halt: &dyn Halt, partial: &dyn Fn(u64)) -> Result<Attempt, Fail> {
    let mut last = Attempt::Failed;
    for _ in 0..ATTEMPTS {
        last = match target.copy(s, reader, halt, partial) {
            Ok(a) => a,
            Err(Fail::TooBig) => Attempt::TooBig,
            Err(Fail::File | Fail::Stopped) => Attempt::Failed,
            Err(f) => return Err(f),
        };
        if last != Attempt::Failed {
            return Ok(last);
        }
        if halt.hold() {
            return Ok(Attempt::Held);
        }
        if halt.stop() {
            return Ok(Attempt::Stopped);
        }
    }
    Ok(last)
}

/// What `back_up` writes to the ledger at the end of a run (Kotlin's worker: the finish, and the target's count of runs that
/// could not reach the bucket).
pub fn finish_of(result: &BackupResult, at_ms: i64, target_id: &str) -> BackupFinish {
    BackupFinish { target: target_id.to_owned(), ..BackupFinish::new(result.clone(), at_ms) }
}

/// `Repository::backup_target`: the saved keys, the destination's doors and stores made into a target for one run.
pub fn open_target(
    repo: &crate::repository::Repository,
    parts: crate::repository::BackupParts,
    options: crate::repository::BackupOptions,
    cancel: Arc<Cancel>,
) -> Result<crate::backup::target::BucketBackupTarget, crate::error::CloudWhy> {
    crate::backup::target::open(repo, parts, options, cancel)
}

/// `Repository::back_up`: one whole run as Kotlin's worker makes it over a bucket (target, plan, uploads, then the ending
/// in the ledger). A target that cannot be made ends `Cloud(why)` with nothing copied, and that is the finish. A run
/// stopped while it ended without the bucket is not one more that could not reach it. `Err`: see `back_up_keeping`.
pub fn back_up(repo: &crate::repository::Repository, parts: crate::repository::BackupParts, options: crate::repository::BackupOptions, cancel: Arc<Cancel>) -> Result<BackupResult, PortError> {
    back_up_keeping(repo, parts, options, cancel).map(|kept| kept.0)
}

/// `back_up`, and the run's target with it (none when it could not be made): the host asks it `listed()` once the run ended
/// (Kotlin's worker keeps its target until `release`).
///
/// `Err` when the ledger refused a write and the phone has room (`BackupEngine::run`). As in Kotlin's worker, whose
/// `catch` saves no ending for a run that threw and whose `finally` releases the target: no finish is written, the count
/// of runs that could not reach the bucket is not touched, and no target is kept (its keys are wiped here). The host
/// tries the run again.
pub fn back_up_keeping(
    repo: &crate::repository::Repository,
    parts: crate::repository::BackupParts,
    options: crate::repository::BackupOptions,
    cancel: Arc<Cancel>,
) -> Result<(BackupResult, Option<crate::backup::target::BucketBackupTarget>), PortError> {
    let (ledger, reader, sources) = (parts.ledger.clone(), parts.reader.clone(), parts.sources.clone());
    let (control, notes) = (parts.control.clone(), parts.notes.clone());
    let clock = repo.host.clock.clone();
    let target = match open_target(repo, parts, options, cancel.clone()) {
        Ok(t) => t,
        Err(why) => {
            let result = BackupResult { end: BackupEnd::Cloud(why), ..BackupResult::default() };
            if let Some(to) = repo.destination() {
                let id = to.target_id();
                ledger.set_finish(id.clone(), endings::encode(&finish_of(&result, clock.now_ms(), &id)));
            }
            return Ok((result, None));
        }
    };
    let engine = BackupEngine { ledger: ledger.clone(), reader, clock: clock.clone() };
    let result = engine.run(&target, &sources, &*control, &*notes, &cancel)?;
    let counted = if cancel.is_cancelled() && result.end == BackupEnd::Cloud(crate::error::CloudWhy::NoConnection) {
        BackupResult { end: BackupEnd::Stopped, ..result.clone() }
    } else {
        result.clone()
    };
    target.note_end(&counted);
    ledger.set_finish(target.id(), endings::encode(&finish_of(&result, clock.now_ms(), &target.id())));
    Ok((result, Some(target)))
}

/// The count `note_end` keeps, then the finish: what a worker writes once its run ended.
pub fn record_end(ledger: &dyn Ledger, target: &dyn KeyedTarget, result: &BackupResult, at_ms: i64) -> u32 {
    let unreachable = target.note_end(result);
    ledger.set_finish(target.id(), endings::encode(&finish_of(result, at_ms, &target.id())));
    unreachable
}
