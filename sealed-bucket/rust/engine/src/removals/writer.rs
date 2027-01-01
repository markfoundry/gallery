//! Kotlin `Removals.kt`: **the one writer of deletions** (spec/CLOUD_DELETE.md sections 5 and 6), the only code that writes
//! a tombstone, raises the marker for one, puts an item back, or starts the purge. A request is first a row in a sealed
//! queue of this destination and key (`RemovalQueue`); `run` applies the queue and is safe to repeat after a kill at any
//! point, because each row records the line it writes before it writes it and every step is decided again from a list read
//! fresh.
//!
//! What is refused, and where:
//! - another destination or key: the queue and the records are stamped, and do not open;
//! - a backup or a restore running: the run flag, before anything is read;
//! - a newer format, a different backup: `repo.json` and the key object, read in this run, before the list;
//! - a list that cannot be read whole: the read fails and nothing is written (damage does not stop a tombstone, it stops
//!   the purge);
//! - a marker that does not read back as 2: no tombstone (`RemovalEnd::WaitingForMarker`);
//! - no time from the bucket: nothing that needs a time (`RemovalEnd::WaitingForTime`).
//!
//! The purge itself (step 6) is `crate::purge`'s, run here through `PurgeStep` after every guard above.

use super::files::{Found, ItemRef, RemovalAction, RemovalItem, RemovalQueue, RemovalRow, RemovalState, RemovalStep};
use super::rules::{self, Check, SkipWhy, PUT_BACK_MARGIN_MS};
use crate::backup::engine::BackupRunning;
use crate::backup::journal::{CloudIndex, RunKeys, WholeRead};
use crate::backup::state::CloudState;
use crate::bucket::client::{S3Client, MAX_TRIES};
use crate::cancel::Cancel;
use crate::entry::{repo, CloudEntry};
use crate::error::{CloudError, CloudWhy};
use crate::index_view::{IndexView, Tombstone};
use crate::ports::{BackupRemoved, Clock, Ledger, Log, PortError};
use crate::purge::types::{PurgeAsk, PurgeResult, PurgeStep};
use crate::repository::{files, Ready, Repository};
use gcb_core::format::{ID, KIND_THUMB};
use gcb_core::repo::Marker;
use std::collections::{HashMap, HashSet};
use std::sync::Arc;
use zeroize::Zeroizing;

const TAG: &str = "Removals";
const OBJECTS: &str = "o/";
const THUMBS: &str = "t/";

/// The holds a delete may ask for, in days (D1), and 0 for "Erase those within a day".
pub const HOLDS: [u32; 4] = [0, 7, 30, 90];

/// Up to this many ids are asked about one by one; past it the versions are listed whole (section 6.2).
pub const PER_ID_AT_MOST: usize = 50;

/// What a request asks for (sections 3.4 and 3.7).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RemovalMode {
    /// Kotlin `Delete`: delete from the backup, kept for `hold_days` before the objects are erased: 7, 30 or 90, or 0 for "Erase those
    /// within a day" (due as soon as it is written; the objects go a day later).
    Remove { hold_days: u32 },
    /// Erase a deleted item now: its objects go within a day. Only over the tombstone the user saw.
    EraseNow,
    /// Undo a delete while the item can still be put back. Only over the tombstone the user saw.
    PutBack,
}

/// What a request was answered with.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Asked {
    /// Saved: `row_id` names it for a cancel. Nothing has reached the bucket.
    Queued { row_id: i64 },
    /// Nothing was saved: the destination cannot be used now, or the request is not one this writer takes.
    /// `already_asked`: the ids a request that is still waiting names already ("N of these are still waiting for an earlier
    /// request"); the earlier one is cancelled, or applied by a run, first.
    Refused { why: Option<CloudWhy>, already_asked: Vec<String> },
}

impl Asked {
    fn refused() -> Asked {
        Asked::Refused { why: None, already_asked: Vec::new() }
    }
}

/// How a run of the writer ended.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RemovalEnd {
    /// Everything that could be done was.
    Done,
    /// A backup or a restore is running: nothing was read or written. The run after it applies the queue.
    Busy,
    /// The bucket refused, is of a newer format or holds a different backup (`RemovalRun::why`): nothing was written, the
    /// requests stay queued.
    Cannot,
    /// The bucket could not be reached, or a request failed: what was not done stays queued.
    Unreachable,
    /// The bucket gave no time that can be read: nothing that needs its clock was written.
    WaitingForTime,
    /// The marker did not read back as 2, or changed under this run: no tombstone was written.
    WaitingForMarker,
}

/// What one run did, in counts (the words of section 13.1 are made of them; never an id).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RemovalRun {
    pub end: RemovalEnd,
    pub why: Option<CloudWhy>,
    /// Ids deleted (or sent to be erased) whose line is stored and whose ledger rows are settled.
    pub marked: u32,
    pub put_back: u32,
    /// "N items were put back on another device and were not erased".
    pub put_back_elsewhere: u32,
    /// "N items were erased on another device and were not put back".
    pub erased_elsewhere: u32,
    /// "N items were erased before they could be put back".
    pub erased_before: u32,
    /// "N items could no longer be put back".
    pub too_late: u32,
    /// Ids for which there was nothing to write (deleted already, live already, no entry to write again).
    pub nothing: u32,
    /// Ids left queued for the next run (a request about them was not answered).
    pub waiting: u32,
    pub purge: Option<PurgeResult>,
}

/// What a settled removal tells the rest of the device. Each is a convenience: a restore and a library visit find the same
/// out by themselves at their next read of the list.
pub trait RemovalSettled: Send + Sync {
    /// These ids were deleted from the backup: a restore that waits for them ends them as deleted.
    fn deleted(&self, ids: &[String]) {
        let _ = ids;
    }

    /// The purge time of these ids has come, or their objects are gone: saved thumbnails and copies of them go.
    fn gone(&self, ids: &[String]) {
        let _ = ids;
    }
}

/// Tells nobody.
pub struct NoSettled;

impl RemovalSettled for NoSettled {}

/// Everything the writer is made of (Kotlin's constructor). The queue and the records are stamped for this key and place;
/// `index` and `state` are this destination's journal and state file, over `client`.
pub struct RemovalsParts {
    pub client: Arc<S3Client>,
    pub keys: Arc<RunKeys>,
    /// The recovery code's secret (repo.json's check, `k`'s key).
    pub code: Zeroizing<[u8; 16]>,
    pub index: CloudIndex,
    pub state: Arc<CloudState>,
    pub queue: RemovalQueue,
    pub records: RemovalState,
    pub ledger: Arc<dyn Ledger>,
    pub target_id: String,
    /// The access key id: "this key cannot erase" is kept for it.
    pub key_id: String,
    /// The phone's clock (a row's number, the purge clock's other half). Never a tombstone's time.
    pub clock: Arc<dyn Clock>,
    /// The run flag a backup and a restore take.
    pub running: Arc<BackupRunning>,
    pub settled: Arc<dyn RemovalSettled>,
    pub log: Arc<dyn Log>,
    /// Step 6.
    pub purge: Box<dyn PurgeStep>,
}

pub struct Removals {
    p: RemovalsParts,
}

/// Why a run stopped where it was.
enum Stop {
    /// A request failed, the bucket refused, or the caller stopped.
    Cloud(CloudError),
    /// One of the phone's own files could not be read or written, or the ledger has no room (Kotlin `LedgerFull`).
    Local,
    /// The ledger refused a write while the phone has room (Kotlin: whatever the ledger threw leaves `run`).
    Ledger(PortError),
}

impl From<CloudError> for Stop {
    fn from(e: CloudError) -> Stop {
        Stop::Cloud(e)
    }
}

impl From<PortError> for Stop {
    fn from(_: PortError) -> Stop {
        Stop::Local
    }
}

fn ledger(e: PortError) -> Stop {
    if e == PortError::Full { Stop::Local } else { Stop::Ledger(e) }
}

/// What step 4 found out about ids it wrote nothing for: put in the queue in one step after it.
#[derive(Default)]
struct Noted {
    marked: Vec<ItemRef>,
    done: Vec<ItemRef>,
}

#[derive(Default)]
struct Tally {
    why: Option<CloudWhy>,
    marked: u32,
    put_back: u32,
    put_back_elsewhere: u32,
    erased_elsewhere: u32,
    erased_before: u32,
    too_late: u32,
    nothing: u32,
    waiting: u32,
    purge: Option<PurgeResult>,
}

impl Tally {
    fn run(self, end: RemovalEnd) -> RemovalRun {
        RemovalRun {
            end,
            why: self.why,
            marked: self.marked,
            put_back: self.put_back,
            put_back_elsewhere: self.put_back_elsewhere,
            erased_elsewhere: self.erased_elsewhere,
            erased_before: self.erased_before,
            too_late: self.too_late,
            nothing: self.nothing,
            waiting: self.waiting,
            purge: self.purge,
        }
    }
}

/// The bucket's side of a put back, before its entry.
enum PutBack {
    Go(CloudEntry),
    /// The bucket did not answer: the id stays queued.
    Retry,
    /// The original is gone for good.
    Erased,
}

/// Leaves the run flag however the run ends (Kotlin's `finally`).
struct Inside<'a>(&'a BackupRunning);

impl Drop for Inside<'_> {
    fn drop(&mut self) {
        self.0.exit();
    }
}

/// The marker when it is one this reader accepts: its version and its raise time.
fn accepted(marker: Option<&[u8]>) -> Option<(i32, Option<i64>)> {
    match gcb_core::repo::read_marker(marker?) {
        Ok(Marker::Accepted { version, raised_ms }) => Some((version, raised_ms)),
        _ => None,
    }
}

fn put_backs_in(rows: &[RemovalRow]) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for id in rows.iter().filter(|r| r.action == RemovalAction::PutBack).flat_map(|r| r.items.iter().map(|i| &i.id)) {
        if !out.contains(id) {
            out.push(id.clone());
        }
    }
    out
}

fn add(list: &mut Vec<String>, id: &str) {
    if !list.iter().any(|x| x == id) {
        list.push(id.to_owned());
    }
}

impl Removals {
    pub fn new(parts: RemovalsParts) -> Removals {
        Removals { p: parts }
    }

    fn bucket_now(&self) -> Option<i64> {
        self.p.client.bucket_clock.now_ms()
    }

    fn phone_now(&self) -> i64 {
        self.p.clock.now_ms()
    }

    /// The requests not applied yet.
    pub fn pending(&self) -> Result<Vec<RemovalRow>, PortError> {
        self.p.queue.rows()
    }

    /// The ids with a put back that has not reached the bucket yet. A screen shows them as **waiting to be put back**,
    /// never as back in the backup: until a run has written the put back, any other device may still erase them when their
    /// time comes. This phone's own purge leaves them alone meanwhile.
    pub fn pending_put_backs(&self) -> Result<Vec<String>, PortError> {
        Ok(put_backs_in(&self.p.queue.rows()?))
    }

    /// Saves a request for `ids` and returns: **nothing reaches the bucket here**. `seen`: for Erase now and a put back,
    /// the winning tombstone of each id as the user saw it; an id without one is refused. The one entry point of the
    /// screens (section 12.2, rule 1).
    pub fn request(&self, ids: &[String], mode: RemovalMode, seen: &HashMap<String, Tombstone>) -> Asked {
        let mut distinct: Vec<String> = Vec::new();
        for id in ids {
            add(&mut distinct, id);
        }
        if distinct.is_empty() || distinct.iter().any(|id| !rules::is_id(id)) {
            return Asked::refused();
        }
        let (action, hold) = match mode {
            RemovalMode::Remove { hold_days } if HOLDS.contains(&hold_days) => (RemovalAction::Remove, hold_days),
            RemovalMode::Remove { .. } => return Asked::refused(),
            RemovalMode::EraseNow => (RemovalAction::EraseNow, 0),
            RemovalMode::PutBack => (RemovalAction::PutBack, 0),
        };
        if action != RemovalAction::Remove && distinct.iter().any(|id| seen.get(id).map(|t| &t.id) != Some(id)) {
            return Asked::refused();
        }
        // A put back asked for while the item could still be put back, by the clock a screen goes by (the bucket's when
        // this process has seen it, the phone's otherwise), holds the id from then on.
        let screen_clock = self.bucket_now().unwrap_or_else(|| self.phone_now());
        let items = distinct
            .iter()
            .map(|id| {
                let saw = if action == RemovalAction::Remove { None } else { seen.get(id).cloned() };
                let holds = action == RemovalAction::PutBack && saw.as_ref().is_some_and(|t| rules::in_time(t, screen_clock, PUT_BACK_MARGIN_MS));
                RemovalItem::new(id, saw, holds)
            })
            .collect();
        match self.p.queue.add(action, hold, items, self.phone_now()) {
            Ok(Some(row)) => Asked::Queued { row_id: row.row_id },
            Ok(None) => match self.p.queue.asked(&distinct) {
                Ok(already_asked) => Asked::Refused { why: None, already_asked },
                Err(_) => Asked::refused(),
            },
            Err(_) => Asked::refused(),
        }
    }

    /// Undo before the bucket was reached: the ids of `row_id` that nothing was begun for leave the queue; how many. An id
    /// a run has taken (its line is recorded, or its put back begun) is not counted and is not taken out, **also while
    /// that run is still going**: for those the undo is a put back (of a delete) or a new delete (of a put back). Safe
    /// beside a run, from any writer of this destination.
    pub fn cancel(&self, row_id: i64) -> Result<usize, PortError> {
        self.p.queue.cancel(row_id)
    }

    /// "Back up again" for a file whose copy was deleted and can no longer be put back (section 5.4): its removed row is
    /// marked, and the next backup run uploads it as a new copy, later than the tombstone. False: the ledger has no
    /// removed row of `key`. (While the item can still be put back, the screen asks for a put back of its id instead.)
    pub fn back_up_again(&self, key: &str) -> Result<bool, PortError> {
        let Some(row) = self.p.ledger.removed(self.p.target_id.clone()).into_iter().find(|r| r.key == key) else { return Ok(false) };
        if !row.again {
            self.p.ledger.record_removed(self.p.target_id.clone(), BackupRemoved { again: true, ..row })?;
        }
        Ok(true)
    }

    /// Applies the queue, settles what was marked, and (with `purge`) erases what has been due for a day. One function, in
    /// the order of section 5.2. A host runs it on an unmetered network, after each backup run and at app start. `stop` is
    /// asked between ids. `Err`: the ledger refused a write while the phone has room; the run flag is free, what was not
    /// done stays queued, and the next run goes on from the list.
    pub fn run(&self, purge: bool, stop: &dyn Fn() -> bool) -> Result<RemovalRun, PortError> {
        // Never beside a backup or a restore: they read and write the same journal, state and ledger.
        if !self.p.running.try_enter() {
            return Ok(Tally::default().run(RemovalEnd::Busy));
        }
        let _inside = Inside(&*self.p.running);
        let mut tally = Tally::default();
        let out = self.begun(purge, stop, &mut tally);
        let (erased, kept, cannot) = tally.purge.as_ref().map_or((0, 0, false), |p| (p.erased.len(), p.kept.len(), p.cannot_erase));
        self.p.log.i(TAG.to_owned(), format!("run: marked={} putBack={} erased={erased} kept={kept} cannotErase={cannot}", tally.marked, tally.put_back));
        match out {
            Ok(end) => Ok(tally.run(end)),
            Err(Stop::Ledger(e)) => Err(e),
            Err(Stop::Cloud(CloudError::Unavailable(why))) => {
                tally.why = Some(why);
                Ok(tally.run(RemovalEnd::Cannot))
            }
            Err(Stop::Cloud(_) | Stop::Local) => Ok(tally.run(RemovalEnd::Unreachable)),
        }
    }

    fn begun(&self, purge: bool, stop: &dyn Fn() -> bool, tally: &mut Tally) -> Result<RemovalEnd, Stop> {
        // Read again at each run, with every other writer of them shut out: this writer may have been kept across a backup
        // or another writer's run, and must never save what it read before over what they saved since.
        self.p.index.reopen();
        self.p.state.reopen();
        self.p.records.reopen();
        if !purge && self.p.queue.rows()?.is_empty() && self.p.records.put_backs()?.is_empty() && self.p.index.graves()?.is_empty() {
            return Ok(RemovalEnd::Done);
        }
        self.inside(purge, stop, tally)
    }

    fn inside(&self, purge: bool, stop: &dyn Fn() -> bool, tally: &mut Tally) -> Result<RemovalEnd, Stop> {
        let p = &self.p;
        let two = repo::MARKER_MAX;
        let ours = |m: Option<&[u8]>| m.and_then(repo::parse_repo).is_some_and(|r| r.is_for(&p.code));
        // Step 2: the repository, as a run looks at it. This also gives the bucket's clock its first answer.
        p.client.list_page("", 1, None)?;
        let mut marker = p.client.marker()?;
        if marker.as_deref().is_some_and(repo::is_newer) {
            tally.why = Some(CloudWhy::NewerFormat);
            return Ok(RemovalEnd::Cannot);
        }
        if !self.opens_to_this_key()? {
            tally.why = Some(CloudWhy::WrongCode);
            return Ok(RemovalEnd::Cannot);
        }
        // Step 3: the list, whole and fresh from the bucket. A list that cannot be fetched fails: nothing is written.
        let mut whole: WholeRead = p.index.read_whole()?;
        let rows = p.queue.rows()?;
        // The ids put back by an earlier run: a look at them in this run is their second.
        let looked_at_before = p.records.put_backs()?;
        // A tombstone is to be written: a queued delete or Erase now, or one an earlier run left in the journal.
        let writes_tombstones = rows.iter().any(|r| r.action != RemovalAction::PutBack && r.items.iter().any(|i| i.step == RemovalStep::Queued)) || !p.index.graves()?.is_empty();
        // The marker: repaired when it is missing or not this repository's, raised when a tombstone is to be written or the
        // list already holds one, given its raise time when it says 2 without one. Then it must be an accepted 2 of this
        // code before any tombstone.
        let wanted = if writes_tombstones { two } else { repo::repair_version(marker.as_deref(), whole.view.raises_marker, Some(p.state.format())) };
        let now = accepted(marker.as_deref());
        let lacks_time = now.is_some_and(|(version, raised)| version == two && raised.is_none()) && (writes_tombstones || purge);
        if !ours(marker.as_deref()) || now.is_none_or(|(version, _)| version < wanted) || lacks_time {
            let clock = self.bucket_now();
            if wanted == two && clock.is_none() {
                return Ok(RemovalEnd::WaitingForTime);
            }
            // Looked at again right before the write: a marker another device wrote while the list was read is never written over.
            if marker != p.client.marker()? {
                return Ok(RemovalEnd::WaitingForMarker);
            }
            let text = repo::repo_json_of(&p.code, wanted, clock).ok_or(CloudError::BadAnswer("the marker's version"))?;
            p.client.put("repo.json", text, &[])?;
            marker = p.client.marker()?;
        }
        // The gate (section 4): read back, accepted, 2, and this code's. Anything else and no tombstone is written; the
        // requests stay queued.
        let is_two = accepted(marker.as_deref()).is_some_and(|(version, _)| version == two) && ours(marker.as_deref());
        if is_two {
            p.state.saw_format(two)?;
        }
        if writes_tombstones && !is_two {
            return Ok(RemovalEnd::WaitingForMarker);
        }

        // Step 4: each queued id, by the rules, against that view. The rows are a copy of the queue as it was read here: an
        // id is changed in the queue only by its name, so what a screen cancelled or asked for since is neither written
        // back nor lost.
        let mut put_backs: Vec<(ItemRef, CloudEntry)> = Vec::new();
        let mut buried: Vec<ItemRef> = Vec::new();
        let mut noted = Noted::default();
        let waiting_in_journal = p.index.graves()?;
        let mut wrote_by = 0i64;
        for row in &rows {
            for item in &row.items {
                if item.step != RemovalStep::Queued {
                    continue;
                }
                if stop() {
                    return Err(Stop::Cloud(CloudError::Stopped));
                }
                // The writer clock is the bucket's own, asked for each line; without one nothing that needs a time is written.
                let Some(clock) = self.bucket_now() else {
                    p.queue.settle(&noted.marked, &noted.done)?;
                    return Ok(RemovalEnd::WaitingForTime);
                };
                wrote_by = wrote_by.max(clock);
                let x = whole.view.of_id(&item.id);
                let at: ItemRef = (row.row_id, item.id.clone());
                if row.action == RemovalAction::PutBack {
                    // A put back that has held the id since it was asked for is written however late, as one of an id the
                    // purge kept is: the look at its two objects below, and the one after its entry, say whether another
                    // device erased it meanwhile.
                    let kept = self.kept(item)? || item.holds;
                    match rules::put_back(&x, clock, item.seen.as_ref(), kept, PUT_BACK_MARGIN_MS) {
                        // Taken before its thumbnail is written, as a delete is before its line.
                        Ok(entry) => {
                            if p.queue.claim(row.row_id, &item.id, None)? {
                                match self.put_back(&item.id, entry)? {
                                    PutBack::Go(made) => put_backs.push((at, made)),
                                    // The bucket did not answer: the id stays queued for the next run, and can be cancelled again.
                                    PutBack::Retry => p.queue.release(row.row_id, &item.id)?,
                                    PutBack::Erased => {
                                        tally.erased_before += 1;
                                        noted.done.push(at);
                                    }
                                }
                            }
                        }
                        Err(why) => Self::skipped(row, at, why, tally, &mut noted),
                    }
                    continue;
                }
                // Its tombstone is in the journal already (a kill before the segment was stored): stored below, never written twice.
                if item.wrote.as_ref().is_some_and(|w| waiting_in_journal.contains(w)) {
                    buried.push(at);
                    continue;
                }
                let w = if row.action == RemovalAction::Remove {
                    rules::delete(&x, &item.id, clock, row.hold_days, item.wrote.as_ref())
                } else {
                    rules::erase_now(&x, &item.id, clock, item.seen.as_ref(), self.kept(item)?)
                };
                match w {
                    // The row says what it writes before it writes it, in one step with "the id is still queued": an id a
                    // cancel took out since the queue was read is not written, and an id taken here is no longer a cancel's.
                    Ok(tombstone) => {
                        if p.queue.claim(row.row_id, &item.id, Some(&tombstone))? {
                            p.index.bury(&tombstone)?;
                            buried.push(at);
                        }
                    }
                    Err(why) => Self::skipped(row, at, why, tally, &mut noted),
                }
            }
        }
        p.queue.settle(&noted.marked, &noted.done)?;
        // The segment, at once. A tombstone is in the journal only when the marker read back as 2 above (a put back's entry
        // is a version 1 line). Were one there under another marker, nothing is stored.
        if !is_two && !p.index.graves()?.is_empty() {
            return Ok(RemovalEnd::WaitingForMarker);
        }
        // A put back is on record before its entry is stored: a kill right after the segment still leaves the look at its
        // two objects to the next run.
        for ((_, id), _) in &put_backs {
            p.records.put_back(id, true)?;
        }
        let entries: Vec<CloudEntry> = put_backs.iter().map(|(_, e)| e.clone()).collect();
        p.index.flush_removal(&entries)?;
        let stored: Vec<ItemRef> = buried.iter().cloned().chain(put_backs.iter().map(|(at, _)| at.clone())).collect();
        p.queue.settle(&stored, &[])?;

        // Step 5: the list read again, and every marked id settled by what it says now. Always after this run stored a line
        // (the list read in step 3 does not hold it: a delete would read as put back elsewhere, an Erase now as still
        // held), whether or not this run goes on to the purge.
        let stored_now = !buried.is_empty() || !put_backs.is_empty() || !noted.marked.is_empty();
        if stored_now || rows.iter().any(|r| r.items.iter().any(|i| i.step == RemovalStep::Marked)) || !p.records.put_backs()?.is_empty() || purge {
            whole = p.index.read_whole()?;
        }
        // Never earlier than the clock this run wrote by: `Date` has whole seconds, so the answer to the read above can set
        // the bucket clock back by up to a second, and a line written due at once would read as still held.
        let Some(bucket) = self.bucket_now() else { return Ok(RemovalEnd::WaitingForTime) };
        let clock = bucket.max(wrote_by);
        let mut deleted: Vec<String> = Vec::new();
        let mut due: Vec<String> = Vec::new();
        let mut settled_now: Vec<ItemRef> = Vec::new();
        for row in p.queue.rows()? {
            for item in &row.items {
                if item.step != RemovalStep::Marked {
                    continue;
                }
                let x = whole.view.of_id(&item.id);
                let place = format!("{OBJECTS}{}", item.id);
                match (&x.tombstone, x.deleted(), row.action == RemovalAction::PutBack) {
                    (_, false, true) => {
                        p.ledger.unremove(p.target_id.clone(), place).map_err(ledger)?;
                        tally.put_back += 1;
                    }
                    (_, true, true) => tally.erased_elsewhere += 1,
                    (Some(t), true, false) => {
                        p.ledger.mark_removed(p.target_id.clone(), place, t.at_ms).map_err(ledger)?;
                        add(&mut deleted, &item.id);
                        if t.purge_after_ms <= clock {
                            add(&mut due, &item.id);
                        }
                        tally.marked += 1;
                    }
                    _ => tally.put_back_elsewhere += 1,
                }
                settled_now.push((row.row_id, item.id.clone()));
            }
        }
        p.queue.settle(&[], &settled_now)?;
        if !deleted.is_empty() {
            p.settled.deleted(&deleted);
        }

        // A put back is looked at once more, in the run that made it and in the next one: its original must still be there.
        let before: HashSet<&str> = looked_at_before.iter().map(String::as_str).filter(|id| !put_backs.iter().any(|((_, made), _)| made.as_str() == *id)).collect();
        if self.check_put_backs(&whole.view, is_two, tally, &before)? {
            whole = p.index.read_whole()?;
        }

        // Step 6: the purge, by the earlier of the two clocks, over the list as it is now.
        if purge {
            let purge_clock = self.bucket_now().map(|b| b.min(self.phone_now()));
            // Nothing is asked about what is gone, and nothing is erased of an id with a put back in the queue: one that
            // waits (the bucket did not answer for it), and one this run just found too late or erased elsewhere, which
            // the user is told of before a later run erases it.
            let mut already: HashSet<String> = p.records.erased()?.into_iter().collect();
            already.extend(put_backs_in(&rows));
            already.extend(put_backs_in(&p.queue.rows()?));
            let preload = purge_clock.is_some_and(|c| whole.view.purgeable(c).into_iter().filter(|id| !already.contains(*id)).count() > PER_ID_AT_MOST);
            let ask = PurgeAsk {
                clock_ms: purge_clock,
                marker: marker.as_deref().and_then(|m| gcb_core::repo::read_marker(m).ok()),
                view: &whole.view,
                segments: &whole.segments_at,
                already: &already,
                cannot_erase: p.records.cannot_erase(&p.key_id)?,
                stop,
                preload,
            };
            let result = p.purge.run(&p.client, &ask)?;
            if result.paused.is_none() {
                let still_deleted: HashMap<String, Tombstone> = whole.view.deleted.iter().map(|d| (d.tombstone.id.clone(), d.tombstone.clone())).collect();
                let found = Found { erased: &result.erased, kept: &result.kept, cannot_erase: result.cannot_erase };
                tally.purge = Some(result.clone());
                p.records.record(&found, &still_deleted, &p.key_id)?;
                for id in &result.erased {
                    add(&mut due, id);
                }
            } else {
                tally.purge = Some(result);
            }
        }
        if !due.is_empty() {
            p.settled.gone(&due);
        }
        tally.waiting = u32::try_from(p.queue.rows()?.iter().map(|r| r.items.len()).sum::<usize>()).unwrap_or(u32::MAX);
        Ok(RemovalEnd::Done)
    }

    /// The key object opens to this phone's own key. One that is missing or opens to another is a different backup:
    /// nothing is written, and it is not made again here.
    fn opens_to_this_key(&self) -> Result<bool, CloudError> {
        let Some(obj) = self.p.client.key_object()? else { return Ok(false) };
        // In constant time, as Kotlin's `MessageDigest.isEqual`.
        Ok(repo::unwrap_master(&self.p.code, &obj).is_ok_and(|opened| crate::setup::cloud_setup::same(&opened[..], &self.p.keys.master[..])))
    }

    /// This phone's purge kept the id under the very tombstone the user saw.
    fn kept(&self, item: &RemovalItem) -> Result<bool, PortError> {
        let Some(seen) = &item.seen else { return Ok(false) };
        Ok(self.p.records.kept_under(&item.id)?.as_ref() == Some(seen))
    }

    /// Nothing was written for the id of `at`, for `why`: it is counted for the words and leaves the queue, or (its own
    /// line is there) goes on to be settled.
    fn skipped(row: &RemovalRow, at: ItemRef, why: SkipWhy, tally: &mut Tally, noted: &mut Noted) {
        match why {
            // Its own line is there; a put back of an id that is live (put back already, by this request before a kill, or
            // elsewhere); deleted already. The ledger still has to say so, either way.
            SkipWhy::Written | SkipWhy::AlreadyLive | SkipWhy::AlreadyDeleted => {
                noted.marked.push(at);
                return;
            }
            SkipWhy::PutBackElsewhere => tally.put_back_elsewhere += 1,
            SkipWhy::Changed if row.action == RemovalAction::PutBack => tally.erased_elsewhere += 1,
            SkipWhy::Changed => tally.nothing += 1,
            SkipWhy::NotHeld => tally.too_late += 1,
            SkipWhy::AlreadyDue | SkipWhy::NoEntry | SkipWhy::AtMax => tally.nothing += 1,
        }
        noted.done.push(at);
    }

    /// What the bucket says of `name`: 200, 404, or 0 for an answer that decides nothing. **One "not found" decides nothing
    /// by itself**: an erase and an empty thumbnail both follow from it, so it is believed only when a listing of the name
    /// does not show the object either.
    fn status(&self, name: &str) -> Result<u16, CloudError> {
        let looked = || -> Result<u16, CloudError> {
            if self.p.client.head(name)?.is_some() {
                return Ok(200);
            }
            // A page that is not the whole answer does not show that the name is gone (stricter than Kotlin, which asks only
            // whether the page names it).
            let page = self.p.client.list_page(name, 1000, None)?;
            Ok(if page.truncated || page.unfinished || page.keys.iter().any(|k| k.key == name) { 0 } else { 404 })
        };
        match looked() {
            Ok(status) => Ok(status),
            Err(e @ (CloudError::Stopped | CloudError::Unavailable(_))) => Err(e),
            Err(_) => Ok(0),
        }
    }

    /// The newest data version of the original that the bucket still keeps (its name was only hidden), or `None`.
    fn version_left(&self, id: &str) -> Result<Option<String>, CloudError> {
        let name = format!("{OBJECTS}{id}");
        let Some(all) = self.p.client.versions(&name)? else { return Ok(None) };
        let mut newest: Option<(i64, &str)> = None;
        for v in all.get(&name).unwrap_or(&[]) {
            if let (false, Some(version)) = (v.marker, v.id.as_deref()) {
                // The first of the newest, as Kotlin's `maxByOrNull`.
                if newest.is_none_or(|(at, _)| v.modified_ms > at) {
                    newest = Some((v.modified_ms, version));
                }
            }
        }
        Ok(newest.map(|(_, version)| version.to_owned()))
    }

    fn empty_thumb(&self, id: &str) -> Result<Vec<u8>, CloudError> {
        let id: [u8; ID] = gcb_core::hex_array(id).map_err(|_| CloudError::BadAnswer("not an object id"))?;
        Ok(gcb_core::container::seal(&self.p.keys.master[..], KIND_THUMB, &id, &[], None)?)
    }

    fn put_empty_thumb(&self, id: &str) -> Result<(), CloudError> {
        self.p.client.put(&format!("{THUMBS}{id}"), self.empty_thumb(id)?, &[]).map(drop)
    }

    /// The bucket's side of a put back (section 5.2, step 4), before its entry: the two objects are looked at, whatever the
    /// screen said; the thumbnail is written again (so the purge sees something of the id newer than the tombstone's
    /// segment even if the index line is lost); and the entry to write is returned. Nothing is written when the original is
    /// gone for good (`Erased`) or the bucket did not answer (`Retry`).
    fn put_back(&self, id: &str, entry: CloudEntry) -> Result<PutBack, CloudError> {
        let (original, thumb) = (format!("{OBJECTS}{id}"), format!("{THUMBS}{id}"));
        let o = self.status(&original)?;
        let left = if o == 404 { self.version_left(id)? } else { None };
        let t = if o == 200 || left.is_some() { self.status(&thumb)? } else { 404 };
        let mut check = rules::check(true, o, t, left.is_some());
        if let (Check::CopyBack, Some(version)) = (check, &left) {
            self.p.client.copy_back(id, version)?;
            check = rules::check(true, 200, self.status(&thumb)?, false);
        }
        let mut e = entry;
        match check {
            Check::Erased => return Ok(PutBack::Erased),
            Check::EmptyThumb => {
                self.put_empty_thumb(id)?;
                e.thumbnail = false;
            }
            Check::Go => {
                // The same bytes, written again; an entry that says it has no thumbnail gets an empty one, which no reader opens.
                let bytes = if e.thumbnail {
                    match self.p.client.get(&thumb) {
                        Ok(b) => Some(b),
                        Err(CloudError::Missing) => None,
                        Err(other) => return Err(other),
                    }
                } else {
                    None
                };
                match bytes {
                    Some(b) => self.p.client.put(&thumb, b, &[]).map(drop)?,
                    None => {
                        self.put_empty_thumb(id)?;
                        e.thumbnail = false;
                    }
                }
            }
            // The bucket did not answer, or an answer that is none before a put back: nothing is written.
            _ => return Ok(PutBack::Retry),
        }
        Ok(PutBack::Go(e))
    }

    /// The look after a put back (section 5.2, step 4), for every id on record: only a missing original hides the item
    /// again (a version left is copied back first); a missing thumbnail is written again as an empty one. An id of
    /// `looked_at_before` (on record before this run, and not put back by it) leaves the record after this look. True when
    /// a line was written (the list is read again).
    fn check_put_backs(&self, view: &IndexView, is_two: bool, tally: &mut Tally, looked_at_before: &HashSet<&str>) -> Result<bool, Stop> {
        let p = &self.p;
        let mut wrote = false;
        for id in p.records.put_backs()? {
            let x = view.of_id(&id);
            if x.deleted() {
                // Deleted again since (here or elsewhere): there is nothing of a put back left to look after.
                p.records.put_back(&id, false)?;
                continue;
            }
            let o = self.status(&format!("{OBJECTS}{id}"))?;
            let left = if o == 404 { self.version_left(&id)? } else { None };
            let t = if o == 200 { self.status(&format!("{THUMBS}{id}"))? } else { 404 };
            match (rules::check(false, o, t, left.is_some()), &left) {
                (Check::Retry, _) => continue,
                (Check::CopyBack, Some(version)) => p.client.copy_back(&id, version)?,
                (Check::EmptyThumb, _) => self.put_empty_thumb(&id)?,
                (Check::Hide, _) => {
                    // Its original is gone and no version is left: it is hidden again, due at once, and said in the words.
                    let (true, Some(clock)) = (is_two, self.bucket_now()) else { continue };
                    if let Ok(tombstone) = rules::delete(&x, &id, clock, 0, None) {
                        p.index.bury(&tombstone)?;
                        p.index.flush_removal(&[])?;
                        p.ledger.mark_removed(p.target_id.clone(), format!("{OBJECTS}{id}"), tombstone.at_ms).map_err(ledger)?;
                        wrote = true;
                    }
                    tally.erased_before += 1;
                    p.records.put_back(&id, false)?;
                    continue;
                }
                _ => {}
            }
            // Looked at in the run that put it back: once more in the next one, then the record goes.
            if looked_at_before.contains(id.as_str()) {
                p.records.put_back(&id, false)?;
            }
        }
        Ok(wrote)
    }
}

impl Repository {
    /// **Not host API, and nothing calls it yet**: the one way to [`Removals`], the only writer of deletions
    /// (spec/CLOUD_DELETE.md section 5), or why there is none. Its files are stamped for this key and this place, as a
    /// run's are, so a request can never follow a change of destination, **and they are files of this place alone**
    /// (`files::removal_queue`): what waits for one place is never written over while another is in use. `cancel` ends its
    /// requests; its keys are wiped when it is dropped. It takes the process's one run flag, the one `back_up` and a
    /// restore take.
    pub fn removals(&self, ledger: Arc<dyn Ledger>, settled: Arc<dyn RemovalSettled>, cancel: Arc<Cancel>) -> Result<Removals, CloudWhy> {
        let Ready { to, saved, stamp } = self.ready()?;
        let client = Arc::new(self.client(&to, &saved.access, cancel, MAX_TRIES).ok_or(CloudWhy::WrongEndpoint)?);
        let host = &self.host;
        let keys = Arc::new(RunKeys::new(&saved.master));
        let state = Arc::new(CloudState::new(Some(host.keep.clone()), Some(stamp.clone())));
        let target_id = to.target_id();
        Ok(Removals::new(RemovalsParts {
            index: CloudIndex::new(client.clone(), keys.clone(), Some(host.keep.clone()), state.clone(), host.rng.clone(), &stamp),
            queue: RemovalQueue::new(host.keep.clone(), &files::removal_queue(&target_id), keys.clone(), host.rng.clone(), &stamp),
            records: RemovalState::new(Some(host.keep.clone()), &files::removal_records(&target_id), Some(stamp)),
            client,
            keys,
            code: Zeroizing::new(*saved.code.secret()),
            state,
            ledger,
            target_id,
            key_id: saved.access.key_id.clone(),
            clock: host.clock.clone(),
            running: crate::restore::engine::process_running(),
            settled,
            log: host.log.clone(),
            purge: crate::purge::step(),
        }))
    }
}
