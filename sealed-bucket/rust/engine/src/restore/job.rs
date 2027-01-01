//! Kotlin `RestoreJob`, `RestoreSession`, `RestoreFacts` and `Chosen`, and the restore half of `CloudLibraryApi`
//! (`RestoreState`, `RestoreCheck`): the restore screen's and the worker's object. Plain, `Send + Sync`.
//!
//! The queue's own operations need no key and no network (the card works without either): they read the queue whatever
//! its stamp and keep the file's own stamp on a save. A run goes over a `RestoreSession` (the bucket, its list and the id a
//! backup gives a library file, under the destination's stamp). One run at a time is the host's to keep; a run never goes
//! while a backup does (the engine's `Running` flag).

use crate::cancel::Cancel;
use crate::entry::CloudEntry;
use crate::error::{CloudWhy, RestoreRefusal, RestoreStatus};
use crate::library::rows::LibraryRows;
use crate::library::visit::LibraryHost;
use crate::ports::{BackupSource, Ledger, Log, PhoneSide, PortError, Store};
use crate::repository::Repository;
use crate::library::index::LibraryIndex;
use crate::library::reader::CloudReader;
use crate::library::rows::{LibraryRestoreList, Marks};
use crate::library::segments::SegmentCache;
use crate::restore::bucket::session_of;
use crate::restore::engine::{process_running, BucketReader, LedgerOf, RestoreEngine, RestoreList, RestoreStop, RestoreStops, RestoreWatch, Running, RESERVE_BYTES};
use crate::restore::queue::{QueueError, RestoreQueueFile, RestoreWhy};
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

/// Counts only, never a name (Kotlin `RestoreState`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct RestoreState {
    pub status: RestoreStatus,
    pub total: u32,
    pub restored: u32,
    /// Already on this phone, checked by content (left out).
    pub already_here: u32,
    /// Found in the phone's Trash (left out).
    pub in_trash: u32,
    pub failed: HashMap<RestoreWhy, u32>,
    /// The failed items ("Show them").
    pub failed_ids: Vec<String>,
    pub bytes_total: u64,
    pub bytes_done: u64,
    /// For `RestoreStatus::NoRoom`: free space the next file still needs.
    pub need_bytes: u64,
    /// For `RestoreStatus::Refused`.
    pub refused: Option<CloudWhy>,
    /// Mobile data was allowed for this restore.
    pub allow_metered: bool,
    /// Of `restored`: the phone did not let the file's own date be set.
    pub dates_not_kept: u32,
}

impl RestoreState {
    pub fn failed_count(&self) -> u32 {
        self.failed.values().sum()
    }

    /// Items not looked at yet.
    pub fn left(&self) -> u32 {
        self.total.saturating_sub(self.restored + self.already_here + self.in_trash + self.failed_count())
    }
}

/// The restore sheet's facts for the items chosen (Kotlin `RestoreCheck`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct RestoreCheck {
    pub photos: u32,
    pub videos: u32,
    /// What the items weigh (what the restore needs on the phone and fetches).
    pub bytes: u64,
    pub free_bytes: u64,
    /// Already known to be on this phone (the cheap checks).
    pub already_here: u32,
    /// Most urgent first.
    pub refusals: Vec<RestoreRefusal>,
}

impl RestoreCheck {
    pub fn count(&self) -> u32 {
        self.photos + self.videos
    }

    pub fn allowed(&self) -> bool {
        self.refusals.is_empty() && self.count() > 0
    }
}

/// One file chosen for a restore, as the sheet counts it (Kotlin `Chosen`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Chosen {
    pub id: String,
    pub size: u64,
    pub video: bool,
    pub on_phone: bool,
}

/// What the sheet's refusals are made of, read from the phone (Kotlin `RestoreFacts`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RestoreFacts {
    pub sees_everything: bool,
    pub reads_originals: bool,
    pub free_bytes: u64,
    /// Backup work is running or queued: no backup is dropped for a restore.
    pub backup_active: bool,
    /// A queue that has not ended is here, or its work is.
    pub restore_queued: bool,
}

impl RestoreFacts {
    /// The files of `ids` (each once, in order): from `rows` when they hold the id, else from `details`; an id neither
    /// knows is left out.
    pub fn chosen(ids: &[String], rows: Option<&LibraryRows>, details: &dyn Fn(&str) -> Option<CloudEntry>) -> Vec<Chosen> {
        let mut seen = std::collections::HashSet::new();
        ids.iter()
            .filter(|id| seen.insert(id.as_str()))
            .filter_map(|id| {
                let at = rows.map_or(-1, |r| r.index_of(id));
                match rows.filter(|_| at >= 0) {
                    Some(r) => {
                        let i = at as u32;
                        Some(Chosen { id: id.clone(), size: r.size_bytes(i), video: r.is_video(i), on_phone: r.on_phone(i) })
                    }
                    None => details(id).map(|e| Chosen { id: e.id.clone(), size: e.size, video: e.mime.starts_with("video/"), on_phone: false }),
                }
            })
            .collect()
    }

    /// The sheet's facts for `chosen`, refusals most urgent first. What is known to be on this phone is counted in
    /// `already_here` and left out of the bytes. Room: the other files plus the reserve the run leaves free.
    pub fn check(chosen: &[Chosen], f: &RestoreFacts) -> RestoreCheck {
        let bytes: u64 = chosen.iter().map(|c| if c.on_phone { 0 } else { c.size }).sum();
        let mut refusals = Vec::new();
        if !f.sees_everything {
            refusals.push(RestoreRefusal::PartialAccess);
        }
        if !f.reads_originals {
            refusals.push(RestoreRefusal::NoLocationAccess);
        }
        if bytes.saturating_add(RESERVE_BYTES) > f.free_bytes {
            refusals.push(RestoreRefusal::NoRoom);
        }
        if f.backup_active {
            refusals.push(RestoreRefusal::BackupRunning);
        }
        if f.restore_queued {
            refusals.push(RestoreRefusal::RestoreRunning);
        }
        let videos = chosen.iter().filter(|c| c.video).count() as u32;
        RestoreCheck {
            photos: chosen.len() as u32 - videos,
            videos,
            bytes,
            free_bytes: f.free_bytes,
            already_here: chosen.iter().filter(|c| c.on_phone).count() as u32,
            refusals,
        }
    }
}

/// What one run reads from: the bucket, its list and the id a backup gives a library file, under the destination's stamp.
pub struct RestoreSession {
    pub stamp: String,
    pub target_id: String,
    pub bucket: Arc<dyn BucketReader>,
    pub list: Arc<dyn RestoreList>,
    pub id_of: Arc<dyn Fn(&BackupSource) -> String + Send + Sync>,
}

/// Kotlin `RestoreJob.Run`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RestoreRun {
    Ended(RestoreState),
    /// `None`: the saved files could not be read now (a pause, not a refusal).
    Cannot(Option<CloudWhy>),
    NoQueue,
}

pub struct RestoreJob {
    pub repo: Arc<Repository>,
    pub parts: LibraryHost,
    pub cancel: Arc<Cancel>,
}

impl RestoreJob {
    fn keyless(&self) -> RestoreQueueFile {
        RestoreQueueFile::new(self.repo.host.keep.clone(), None).stepping(self.repo.host.rng.clone())
    }

    fn of(&self, session: &RestoreSession) -> RestoreQueueFile {
        RestoreQueueFile::new(self.repo.host.keep.clone(), Some(session.stamp.clone())).stepping(self.repo.host.rng.clone())
    }

    /// The queue as saved, whatever its stamp; `None`: none.
    pub fn state(&self) -> Option<RestoreState> {
        self.keyless().load().map(|q| q.state())
    }

    /// The user's Stop: what is done stays done.
    pub fn stop(&self) -> Result<Option<RestoreState>, QueueError> {
        Ok(self.keyless().stop()?.map(|q| q.state()))
    }

    /// Continue after a pause, a stop, no room or a refusal (the host starts the run).
    pub fn continue_now(&self) -> Result<Option<RestoreState>, QueueError> {
        Ok(self.keyless().continue_now()?.map(|q| q.state()))
    }

    /// Try again: the failed items only are going again.
    pub fn retry_failed(&self) -> Result<Option<RestoreState>, QueueError> {
        Ok(self.keyless().retry_failed()?.map(|q| q.state()))
    }

    /// A run that did not go on: a queue still going waits for Continue with `status`.
    pub fn pause(&self, status: RestoreStatus, refused: Option<CloudWhy>) -> Result<Option<RestoreState>, QueueError> {
        Ok(self.keyless().pause(status, refused)?.map(|q| q.state()))
    }

    /// A removal settled (`ids` were deleted from the backup): the items of them that are not on the phone yet end as
    /// deleted and are never fetched. A restore finds the same out by itself from a list read whole; this does not wait for
    /// one. Call with no run going.
    pub fn end_deleted(&self, ids: &HashSet<String>) -> Result<Option<RestoreState>, QueueError> {
        Ok(self.keyless().end_deleted(ids)?.map(|q| q.state()))
    }

    /// Forgets the queue: every hidden row it names first (the phone deletes only a hidden row of this app), then the file.
    /// Call with no run going.
    pub fn clear(&self) -> Result<(), PortError> {
        forget_queue(self.repo.host.keep.clone(), self.parts.phone.as_ref())
    }

    /// The queue of `session`'s stamp, or `None`: none, or one another destination left.
    pub fn queue_of(&self, session: &RestoreSession) -> Option<RestoreState> {
        self.of(session).load().map(|q| q.state())
    }

    /// A new queue of `items` (object id and size, the user's order) for `session`'s stamp, going. A queue another
    /// destination left is forgotten first. `None`: a queue of this destination that has not ended is here.
    pub fn begin_in(&self, session: &RestoreSession, items: &[(String, u64)], allow_metered: bool) -> Result<Option<RestoreState>, QueueError> {
        if self.keyless().load().is_some() && self.of(session).load().is_none() {
            self.clear().map_err(QueueError::Port)?;
        }
        Ok(self.of(session).begin(items, allow_metered)?.map(|q| q.state()))
    }

    /// The sheet's numbers and refusals for `chosen`: the phone's access and free space, then `backup_active` and whether a
    /// restore is queued (a queue that has not ended, or `restore_work_active`), read in that order.
    pub fn check(&self, chosen: &[Chosen], backup_active: bool, restore_work_active: bool) -> RestoreCheck {
        let p = &self.parts.phone;
        let facts = RestoreFacts {
            sees_everything: p.sees_everything(),
            reads_originals: p.reads_originals(),
            free_bytes: p.free_bytes(),
            backup_active,
            restore_queued: self.state().is_some_and(|s| s.status != RestoreStatus::Done) || restore_work_active,
        };
        RestoreFacts::check(chosen, &facts)
    }

    /// One engine run of `session`'s queue to the phone, recording in the ledger of its destination. With no queue of that
    /// stamp this answers an empty `RestoreState`.
    pub fn run_in(&self, session: &RestoreSession, running: Arc<dyn Running>, stop: Arc<dyn RestoreStops>, watch: Option<Arc<dyn RestoreWatch>>) -> RestoreState {
        let ledger: Arc<dyn Ledger> = self.parts.ledger.clone();
        let log: Arc<dyn Log> = self.repo.host.log.clone();
        let clock = self.repo.host.clock.clone();
        RestoreEngine {
            queue: self.of(session),
            bucket: session.bucket.clone(),
            phone: self.parts.phone.clone(),
            ledger: Arc::new(LedgerOf { ledger, target_id: session.target_id.clone() }),
            list: session.list.clone(),
            id_of: session.id_of.clone(),
            stop,
            running,
            now: Arc::new(move || clock.now_ms()),
            watch,
            window: crate::restore::engine::PHOTO_WINDOW,
            sync_every: crate::restore::engine::SYNC_EVERY,
            log,
        }
        .run()
    }

    /// A read-only session of the destination for one run (Kotlin `open`): the reader stopped by this job's `Cancel`, the
    /// bucket's list read once over it with the queue's own mobile data rule. `Err(None)`: the saved files could not be read
    /// now; `Err(Some(why))`: a reason the screens word.
    pub fn open(&self) -> Result<(RestoreSession, Arc<CloudReader>), Option<CloudWhy>> {
        let reader = self.repo.reader(self.parts.link.clone(), self.cancel.clone()).map_err(Some)?;
        let host = &self.repo.host;
        let cache = Arc::new(SegmentCache::new(host.keep.clone(), &reader.stamp, host.log.clone()));
        let index = LibraryIndex::new(reader.clone(), cache, Marks::None, host.clock.clone(), host.log.clone());
        let metered = self.state().is_some_and(|s| s.allow_metered);
        Ok((session_of(reader.clone(), Arc::new(LibraryRestoreList::new(index, metered))), reader))
    }

    /// The worker's one call (Kotlin `run`): a session of its own, closed (its keys wiped) before this returns, over the
    /// process's backup flag. `stop` is asked before each item and window; this job's `Cancel` is Android's stop.
    pub fn run(&self, stop: Arc<dyn RestoreStops>, watch: Option<Arc<dyn RestoreWatch>>) -> RestoreRun {
        let stops: Arc<dyn RestoreStops> = Arc::new(CancelStops { cancel: self.cancel.clone(), inner: stop });
        match self.open() {
            Ok((session, reader)) => {
                let run = self.run_over(Ok(session), process_running(), stops, watch);
                reader.close();
                run
            }
            Err(why) => self.run_over(Err(why), process_running(), stops, watch),
        }
    }

    /// One run over `session` (`None`: the destination cannot be read now, `why` says if it refused). When it cannot be
    /// read, a queue still going waits for Continue: refused with the reason, or paused by the system when there is none.
    pub fn run_over(&self, session: Result<RestoreSession, Option<CloudWhy>>, running: Arc<dyn Running>, stop: Arc<dyn RestoreStops>, watch: Option<Arc<dyn RestoreWatch>>) -> RestoreRun {
        match session {
            Err(why) => {
                let status = if why.is_none() { RestoreStatus::PausedSystem } else { RestoreStatus::Refused };
                // A save that fails leaves the queue as it was: the next look or run settles it.
                let _ = self.pause(status, why);
                RestoreRun::Cannot(why)
            }
            Ok(s) if self.queue_of(&s).is_none() => RestoreRun::NoQueue,
            Ok(s) => RestoreRun::Ended(self.run_in(&s, running, stop, watch)),
        }
    }
}

/// The host's stop, and Android's through the job's `Cancel` when the host names none.
struct CancelStops {
    cancel: Arc<Cancel>,
    inner: Arc<dyn RestoreStops>,
}

impl RestoreStops for CancelStops {
    fn stop(&self) -> Option<RestoreStop> {
        self.inner.stop().or_else(|| self.cancel.is_cancelled().then_some(RestoreStop::System))
    }
}

/// The queue in `keep` forgotten, whatever its stamp: first every hidden row it names (the phone deletes only a hidden row
/// of this app, so a published file stays), then the file. `Err` only when the file stays. Clear, a new queue of another
/// destination and Stop using (`Repository::forget_local`) share it.
pub fn forget_queue(keep: Arc<dyn Store>, phone: &dyn PhoneSide) -> Result<(), PortError> {
    let queue = RestoreQueueFile::new(keep, None);
    for uri in queue.uris() {
        // Not a hidden row of this app any more (published, gone, another app's): it is not touched.
        let _ = phone.delete(uri);
    }
    queue.delete()
}
