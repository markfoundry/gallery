//! Kotlin `RestoreEngine`, `BucketReader`, `LedgerSide`, `LedgerOf`, `RestoreStop` and `RestoreList` (design 3.5): the
//! restore, one item at a time over the ports. **Match** (`LocalMatch`); **room** (the file plus `RESERVE_BYTES`); a hidden
//! **pending row**, its address saved before a byte is written; **fetch** in windows of whole chunks, written at their
//! offsets and hashed, synced every `sync_every` bytes with the count saved; **verify** (the authenticated length and the
//! file's SHA-256 against the one recorded at backup); the file's own **date**; **publish** only then (a failure deletes
//! the hidden row, so no unverified file is ever shown; a shown file is never deleted); **record** the ledger row that
//! points the new file at the object in the bucket (design 3.6). Each step is saved before the next begins, so a kill
//! resumes where it was: a resumed file is cut to what was synced and its kept part hashed again from the phone. Never
//! while a backup runs (`Running`). Read-only on the bucket. Logs counts and enum names only.

use crate::backup::engine::BackupRunning;
use crate::entry::CloudEntry;
use crate::error::{CloudWhy, OpenWhy, RestoreStatus};
use crate::ports::{BackupRecord, BackupSource, Ledger, Log, PhoneSide, PortError, PublishedRow, RowState};
use crate::restore::job::RestoreState;
use crate::restore::local_match::{Found, IdOf, LocalMatch};
use crate::restore::queue::{status_name, QueueData, QueueError, QueuedItem, RestoreQueueFile, RestoreWhy, Shown, Step};
use gcb_core::hash::ContentHasher;
use std::collections::HashMap;
use std::sync::{Arc, Mutex, PoisonError};

/// Free space a restore leaves on the phone beyond the file.
pub const RESERVE_BYTES: u64 = 1 << 30;
/// A file being written is synced, and its count saved, at least this often.
pub const SYNC_EVERY: u64 = 64 << 20;
/// The plain bytes of one chunk of an original (Kotlin `CloudChunks.CHUNK`).
pub const CHUNK: u64 = 1 << 20;
/// Chunks fetched per request for a restore (Kotlin `CloudChunks.PHOTO_WINDOW`).
pub const PHOTO_WINDOW: u32 = 8;
const OBJECT_PREFIX: &str = "o/";
const BUFFER: u64 = 256 * 1024;
const TAG: &str = "RestoreEngine";

// ------------------------------------------------------------------------------------------------------------ the ports

/// The session's check of the repository (Kotlin `CloudReader.RepoCheck`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RepoCheck {
    Ok,
    Refused(CloudWhy),
    Unreachable,
    Closed,
}

/// An original as its own authenticated block describes it, as the engine needs it (the reader keeps the rest by id).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChunkedObject {
    pub id: String,
    /// The content length, from the block (authenticated, and equal to the list's).
    pub size: u64,
}

impl ChunkedObject {
    pub fn chunk_count(&self) -> u64 {
        if self.size == 0 { 1 } else { self.size.div_ceil(CHUNK) }
    }
}

/// A read of the bucket that failed, as the screens word it (Kotlin `CloudOriginals.reasonOf`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ReadFailure {
    pub why: OpenWhy,
    pub refused: Option<CloudWhy>,
}

/// How a window ended early: the bucket's failure, or the phone's (the sink's error, as it was).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum WindowError {
    Bucket(ReadFailure),
    Phone(PortError),
}

/// The bucket as a restore reads it (Kotlin `BucketReader`): the session's check and network rule, an original's head,
/// and windows of its chunks. The shipped one is `ChunkBucket` over S4's reader; it holds no way to write.
pub trait BucketReader: Send + Sync {
    fn check(&self) -> RepoCheck;
    /// `None` when a request may go now (`allow_metered`: mobile data was allowed for this restore).
    fn gate(&self, allow_metered: bool) -> Option<OpenWhy>;
    /// The head of `o/<id>` whose list entry says `listed_size`.
    fn head(&self, id: &str, listed_size: u64) -> Result<ChunkedObject, ReadFailure>;
    /// Chunks `first` to `first + count - 1` of `obj` (fewer at its end), each opened and handed to `sink` in order with
    /// its index. A sink error ends the window as `WindowError::Phone`.
    fn window(&self, obj: &ChunkedObject, first: u64, count: u32, sink: &mut dyn FnMut(u64, &[u8]) -> Result<(), PortError>) -> Result<(), WindowError>;
}

/// Why the bucket's list could not answer now (Kotlin's exceptions of `RestoreList.entry`): nothing is decided.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ListError {
    /// A refusal (Kotlin `CloudUnavailable`): the run stops with its words.
    Refused(CloudWhy),
    /// Not for the network (Kotlin `ListUnreachable`): the run pauses for it.
    Unreachable,
    /// The session was closed (Kotlin `InterruptedIOException`): a stop.
    Stopped,
    /// Not whole now: a pause.
    NotWhole,
}

/// The bucket's list as a run reads it: names and folders come only from here, never from the queue.
pub trait RestoreList: Send + Sync {
    /// The entry of `id`, or `None` only when the complete list does not name it.
    fn entry(&self, id: &str) -> Result<Option<CloudEntry>, ListError>;

    /// Asked only after `entry` answered `None`: the complete list does not name `id` because it was deleted from the
    /// backup on purpose (a tombstone decides it, spec/CLOUD_DELETE.md section 9), not because it is lost.
    fn deleted(&self, _id: &str) -> bool {
        false
    }
}

/// The ledger of the destination the restore reads from (design 3.6).
pub trait LedgerSide: Send + Sync {
    fn records(&self) -> HashMap<String, BackupRecord>;
    /// `PortError::Full` when the phone has no room for it.
    fn record(&self, record: BackupRecord) -> Result<(), PortError>;
}

/// The host's ledger rows of one destination.
pub struct LedgerOf {
    pub ledger: Arc<dyn Ledger>,
    pub target_id: String,
}

impl LedgerSide for LedgerOf {
    fn records(&self) -> HashMap<String, BackupRecord> {
        self.ledger.records(self.target_id.clone()).into_iter().map(|r| (r.key.clone(), r)).collect()
    }

    fn record(&self, record: BackupRecord) -> Result<(), PortError> {
        self.ledger.record(self.target_id.clone(), record)
    }
}

/// Whether a backup run is inside its work (Kotlin `BackupRunning`): the process has one, shared with the backup engine.
pub trait Running: Send + Sync {
    /// Enters only when no run is inside; false means one is going.
    fn try_enter(&self) -> bool;
    fn exit(&self);
}

/// A plain `Running` (the process's one until the backup engine's is wired, and the tests').
#[derive(Default)]
pub struct RunFlag(Mutex<u32>);

impl RunFlag {
    pub fn enter(&self) {
        *self.0.lock().unwrap_or_else(PoisonError::into_inner) += 1;
    }
}

impl Running for RunFlag {
    fn try_enter(&self) -> bool {
        let mut inside = self.0.lock().unwrap_or_else(PoisonError::into_inner);
        if *inside > 0 {
            return false;
        }
        *inside += 1;
        true
    }

    fn exit(&self) {
        let mut inside = self.0.lock().unwrap_or_else(PoisonError::into_inner);
        *inside = inside.saturating_sub(1);
    }
}

/// S3's flag is the one a restore asks.
impl Running for BackupRunning {
    fn try_enter(&self) -> bool {
        BackupRunning::try_enter(self)
    }

    fn exit(&self) {
        BackupRunning::exit(self)
    }
}

/// The process's one backup flag (Kotlin `BackupRunning.global`): a restore run enters it, and a backup run must enter the
/// same one for its length, so the two never go together (owner decision 8).
pub fn process_running() -> Arc<BackupRunning> {
    static ONE: std::sync::OnceLock<Arc<BackupRunning>> = std::sync::OnceLock::new();
    ONE.get_or_init(Default::default).clone()
}

/// Why a run is asked to end now (Kotlin `RestoreStop`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RestoreStop {
    User,
    System,
    Network,
}

impl RestoreStop {
    pub fn status(self) -> RestoreStatus {
        match self {
            RestoreStop::User => RestoreStatus::Stopped,
            RestoreStop::System => RestoreStatus::PausedSystem,
            RestoreStop::Network => RestoreStatus::PausedNetwork,
        }
    }
}

/// Asked before each item and each window: `Some` ends the run now, for that reason.
pub trait RestoreStops: Send + Sync {
    fn stop(&self) -> Option<RestoreStop>;
}

/// Told after every save (the card, the notification): counts only.
pub trait RestoreWatch: Send + Sync {
    fn state(&self, state: RestoreState);
}

/// The time a restored file is given before its publish: the date it was taken, else when it was last changed; 0 for none.
pub fn date_of(entry: &CloudEntry) -> i64 {
    if entry.taken_ms > 0 { entry.taken_ms } else { entry.modified_ms.max(0) }
}

// ------------------------------------------------------------------------------------------------------------ the engine

pub struct RestoreEngine {
    pub queue: RestoreQueueFile,
    pub bucket: Arc<dyn BucketReader>,
    pub phone: Arc<dyn PhoneSide>,
    pub ledger: Arc<dyn LedgerSide>,
    pub list: Arc<dyn RestoreList>,
    /// The id a backup gives a library file now.
    pub id_of: IdOf,
    pub stop: Arc<dyn RestoreStops>,
    pub running: Arc<dyn Running>,
    pub now: Arc<dyn Fn() -> i64 + Send + Sync>,
    pub watch: Option<Arc<dyn RestoreWatch>>,
    pub window: u32,
    pub sync_every: u64,
    pub log: Arc<dyn Log>,
}

/// How a step ends early (Kotlin's exceptions of the engine).
enum Flow {
    /// The run ends now with `status`; the item is not failed.
    Halt { status: RestoreStatus, refused: Option<CloudWhy>, need: u64 },
    /// A look-up of the list failed outside a step: nothing is decided.
    List(ListError),
    /// The queue file could not be saved: nothing more may happen, since a kill would not know it had.
    QueueNotSaved,
    /// The queue was removed under the run (Clear, Stop using): nothing more happens, and nothing is said.
    QueueForgotten,
}

fn halt(status: RestoreStatus) -> Flow {
    Flow::Halt { status, refused: None, need: 0 }
}

/// A failed read or write of one item, before it is worded.
enum Fail {
    PhoneFull,
    NotWritten,
    Bucket(ReadFailure),
}

/// The phone's own failures are the phone's: a full disk stays one, anything else is "not written".
fn on_phone(e: PortError) -> Fail {
    if e == PortError::Full { Fail::PhoneFull } else { Fail::NotWritten }
}

type Go = Result<(), Flow>;

impl RestoreEngine {
    /// Runs the queue as far as it goes and answers the state it ended in. A queue that is not going is left as it is.
    pub fn run(&self) -> RestoreState {
        let data = match self.queue.read() {
            Ok(Some(data)) => data,
            Ok(None) => return RestoreState::default(),
            // The kept folder could not be read now: the queue is still there, so the run pauses (unsaved), never ends.
            Err(_) => {
                self.log.w(TAG.into(), "run: the queue could not be read, paused".into());
                return RestoreState { status: RestoreStatus::PausedSystem, ..RestoreState::default() };
            }
        };
        if data.status != RestoreStatus::Going {
            return data.state();
        }
        let mut pass = Pass { e: self, data, matcher: None };
        if !self.running.try_enter() {
            // A backup is inside its work: nothing is read, and the card offers Continue once it ends.
            self.log.i(TAG.into(), "run: a backup is going, paused".into());
            let ended = pass.end(RestoreStatus::PausedBackup, None, 0);
            return pass.settle(ended);
        }
        // Left on every way out, a panic too (Kotlin's finally).
        let _inside = Inside(self.running.as_ref());
        let went = pass.go();
        let ended = match went {
            Ok(()) => pass.end(RestoreStatus::Done, None, 0),
            Err(Flow::Halt { status, refused, need }) => pass.end(status, refused, need),
            // A look-up of the list failed outside a step: a refusal stops with its words, the network pauses, a closed
            // session is a stop, anything else a pause.
            Err(Flow::List(ListError::Refused(why))) => pass.end(RestoreStatus::Refused, Some(why), 0),
            Err(Flow::List(ListError::Unreachable)) => pass.end(RestoreStatus::PausedNetwork, None, 0),
            Err(Flow::List(ListError::Stopped)) => {
                let s = pass.stopped();
                pass.end(s, None, 0)
            }
            Err(Flow::List(ListError::NotWhole)) => pass.end(RestoreStatus::PausedSystem, None, 0),
            Err(other) => Err(other),
        };
        pass.settle(ended)
    }
}

/// The backup flag, entered for the length of a run.
struct Inside<'a>(&'a dyn Running);

impl Drop for Inside<'_> {
    fn drop(&mut self) {
        self.0.exit();
    }
}

/// One run's mutable state: the queue as saved last and this run's matcher.
struct Pass<'a> {
    e: &'a RestoreEngine,
    data: QueueData,
    matcher: Option<LocalMatch>,
}

impl Pass<'_> {
    /// The state a run's end answers, whatever the queue file did.
    fn settle(&self, ended: Result<RestoreState, Flow>) -> RestoreState {
        match ended {
            Ok(s) => s,
            Err(Flow::QueueForgotten) => {
                self.e.log.i(TAG.into(), "run: the queue was removed, ended".into());
                RestoreState::default()
            }
            // What the file says stays as it was; the run ends as no room (the phone could not take a small file).
            Err(_) => {
                self.e.log.w(TAG.into(), "run: the queue could not be saved".into());
                RestoreState { status: RestoreStatus::NoRoom, need_bytes: self.need(0).max(1) as u64, ..self.data.state() }
            }
        }
    }

    fn go(&mut self) -> Go {
        self.sweep_orphans()?;
        self.sweep_untracked();
        // The network rule first: the check's own requests do not go over mobile data this restore was not allowed.
        self.gate()?;
        match self.e.bucket.check() {
            RepoCheck::Ok => {}
            RepoCheck::Refused(why) => return Err(Flow::Halt { status: RestoreStatus::Refused, refused: Some(why), need: 0 }),
            RepoCheck::Unreachable => return Err(halt(RestoreStatus::PausedNetwork)),
            RepoCheck::Closed => return Err(halt(self.stopped())),
        }
        self.matcher = Some(self.new_matcher());
        for index in 0..self.data.items.len() {
            if self.data.items[index].step.ended() {
                continue;
            }
            if let Some(s) = self.e.stop.stop() {
                return Err(halt(s.status()));
            }
            self.item(index)?;
        }
        self.e.log.i(TAG.into(), format!("run: done, {} items", self.data.items.len()));
        Ok(())
    }

    fn new_matcher(&self) -> LocalMatch {
        LocalMatch::new(self.e.phone.clone(), self.e.ledger.records(), self.e.id_of.clone())
    }

    fn matcher(&mut self) -> &mut LocalMatch {
        if self.matcher.is_none() {
            self.matcher = Some(self.new_matcher());
        }
        self.matcher.as_mut().expect("made above")
    }

    // -------------------------------------------------------------------------------------------------------- one item

    fn item(&mut self, index: usize) -> Go {
        let q = self.data.items[index].clone();
        if q.step == Step::Published {
            let uri = q.uri.clone().unwrap_or_default();
            return match self.look(&uri)? {
                // The ledger row only for the file exactly as its publish showed it.
                RowState::Published { row } => {
                    if q.shown.is_some_and(|s| s.same(&row)) && row.size_bytes == q.size {
                        self.record(index, &row)
                    } else {
                        self.shown_changed(index)
                    }
                }
                // Published, then removed by someone else before its ledger row was written: restored all the same.
                RowState::Gone => self.set(index, |i| i.step = Step::Restored),
                // Published is saved only after the publish: a row still hidden was never shown, and is checked again.
                RowState::Pending { .. } => {
                    self.set(index, |i| {
                        i.step = Step::Writing;
                        i.done = i.size;
                    })?;
                    self.item(index)
                }
            };
        }
        // The list no longer names it: a hidden row of it goes, nothing is shown.
        let entry = match self.e.list.entry(&q.id).map_err(Flow::List)? {
            Some(e) if e.size == q.size => e,
            // Deleted on purpose is said in its own words; nothing of it is fetched either way.
            _ => {
                let why = if self.e.list.deleted(&q.id) { RestoreWhy::DeletedFromBackup } else { RestoreWhy::Missing };
                return self.fail(index, q.uri, why);
            }
        };
        match q.step {
            Step::Waiting => self.fresh(index, &entry),
            Step::Writing => self.resume(index, &entry),
            _ => Ok(()),
        }
    }

    fn fresh(&mut self, index: usize, entry: &CloudEntry) -> Go {
        match self.matcher().find(entry) {
            Found::Here { new_row, .. } => return self.here(index, entry, new_row),
            Found::InTrash => return self.set(index, |i| i.step = Step::InTrash),
            Found::CannotTell => return Err(halt(RestoreStatus::CannotTell)),
            Found::NotHere | Found::NeedsDownload => {}
        }
        self.room(entry.size)?;
        self.gate()?;
        let obj = match self.e.bucket.head(&entry.id, entry.size) {
            Ok(o) => o,
            Err(f) => return self.failure(index, None, Fail::Bucket(f)),
        };
        let uri = match self.e.phone.create(entry.clone()) {
            Ok(u) => u,
            Err(PortError::Full) => return Err(Flow::Halt { status: RestoreStatus::NoRoom, refused: None, need: self.need(entry.size).max(1) as u64 }),
            Err(_) => return self.fail(index, None, RestoreWhy::NotWritten),
        };
        let saved = self.set(index, |i| {
            i.step = Step::Writing;
            i.uri = Some(uri.clone());
            i.done = 0;
        });
        if let Err(f) = saved {
            // A row made just now whose address could not be saved: nothing would know of it after this run.
            let _ = self.e.phone.delete(uri);
            return Err(f);
        }
        self.fetch(index, entry, &obj, &uri, 0)
    }

    /// A file a kill or a pause left part way: the row as it is now decides.
    fn resume(&mut self, index: usize, entry: &CloudEntry) -> Go {
        let q = self.data.items[index].clone();
        let Some(uri) = q.uri.clone() else { return self.restart(index, entry) };
        match self.look(&uri)? {
            RowState::Gone => return self.restart(index, entry),
            // Only this engine publishes, and only after the checks: what the row holds now may be an edit made since, so it
            // gets no ledger row (the next backup uploads it once more, never a loss).
            RowState::Published { .. } => return self.shown_changed(index),
            RowState::Pending { length } => {
                if length < q.done {
                    // Less is there than was synced: the row is not what was written. It goes, and the file starts again.
                    self.drop_row(&uri);
                    return self.restart(index, entry);
                }
            }
        }
        // An entry with no hash has nothing to check a kept part against: fetched again whole (as is a count that is not
        // a chunk's end).
        let from = if entry.sha256.is_none() || (q.done % CHUNK != 0 && q.done != entry.size) { 0 } else { q.done };
        self.room(entry.size - from)?;
        self.gate()?;
        let obj = match self.e.bucket.head(&entry.id, entry.size) {
            Ok(o) => o,
            Err(f) => return self.failure(index, Some(uri), Fail::Bucket(f)),
        };
        self.fetch(index, entry, &obj, &uri, from)
    }

    fn restart(&mut self, index: usize, entry: &CloudEntry) -> Go {
        self.set(index, |i| {
            i.step = Step::Waiting;
            i.uri = None;
            i.done = 0;
        })?;
        self.fresh(index, entry)
    }

    /// Fetches `obj` into the pending row `uri` from byte `from` (a whole number of chunks), then verifies and publishes.
    fn fetch(&mut self, index: usize, entry: &CloudEntry, obj: &ChunkedObject, uri: &str, from: u64) -> Go {
        let phone = self.e.phone.clone();
        match phone.open_pending(uri.to_owned()) {
            Ok(true) => {}
            Ok(false) => return self.restart(index, entry),
            Err(e) => return self.failure(index, Some(uri.to_owned()), on_phone(e)),
        }
        let mut hasher = ContentHasher::new(obj.size);
        let written = self.write_file(index, obj, uri, from, &mut hasher);
        phone.close_pending(uri.to_owned());
        let (written, length) = match written {
            Ok(w) => w,
            Err(Err(f)) => return Err(f),
            Err(Ok(fail)) => return self.failure(index, Some(uri.to_owned()), fail),
        };
        // The checks: the length the object's own block says, and the file's hash as recorded when it was backed up.
        if written != obj.size || length != obj.size {
            return self.fail(index, Some(uri.to_owned()), RestoreWhy::Damaged);
        }
        let Ok(sha) = hasher.finish() else { return self.fail(index, Some(uri.to_owned()), RestoreWhy::Damaged) };
        match &entry.sha256 {
            Some(recorded) => {
                if !sha.eq_ignore_ascii_case(recorded) {
                    return self.fail(index, Some(uri.to_owned()), RestoreWhy::Damaged);
                }
            }
            // Tier D: an entry with no hash is compared with the phone's files now, before anything is shown.
            None => match self.matcher().match_downloaded(entry, &sha) {
                Found::Here { new_row, .. } => {
                    self.drop_row(uri);
                    return self.here(index, entry, new_row);
                }
                Found::InTrash => {
                    self.drop_row(uri);
                    return self.set(index, |i| {
                        i.step = Step::InTrash;
                        i.uri = None;
                        i.done = 0;
                    });
                }
                Found::CannotTell => return Err(halt(RestoreStatus::CannotTell)),
                Found::NotHere | Found::NeedsDownload => {}
            },
        }
        self.publish(index, entry)
    }

    /// The pending file's bytes from `from`: answers what was written and the file's length. `Err(Ok)`: a failed read or
    /// write to word; `Err(Err)`: the run ends.
    fn write_file(&mut self, index: usize, obj: &ChunkedObject, uri: &str, from: u64, hasher: &mut ContentHasher) -> Result<(u64, u64), Result<Fail, Flow>> {
        let phone = self.e.phone.clone();
        // What a kill left past the synced bytes is not trusted; what is kept is hashed again as the phone holds it.
        phone.cut(uri.to_owned(), from).map_err(|e| Ok(on_phone(e)))?;
        let mut at = 0;
        while at < from {
            let asked = BUFFER.min(from - at);
            let mut part = phone.read_at(uri.to_owned(), at, asked).map_err(|e| Ok(on_phone(e)))?;
            if part.is_empty() {
                // The kept part is shorter than it was.
                return Err(Ok(Fail::NotWritten));
            }
            // A host that answers more than was asked: only the asked bytes are the file's.
            part.truncate(asked as usize);
            hasher.push(&part);
            at += part.len() as u64;
        }
        let mut written = from;
        let mut synced = from;
        let count = obj.chunk_count();
        // A file kept whole needs no chunk again; a new one (an empty file too) fetches every chunk, so each is checked.
        let mut first = if from > 0 && from >= obj.size { count } else { from / CHUNK };
        while first < count {
            // What is synced is saved already: the rest of the window in hand is fetched again after Continue.
            if let Some(s) = self.e.stop.stop() {
                return Err(Err(halt(s.status())));
            }
            self.gate().map_err(Err)?;
            let mut sink = |i: u64, plain: &[u8]| -> Result<(), PortError> {
                phone.write_at(uri.to_owned(), i * CHUNK, plain.to_vec())?;
                hasher.push(plain);
                written = i * CHUNK + plain.len() as u64;
                Ok(())
            };
            match self.e.bucket.window(obj, first, self.e.window, &mut sink) {
                Ok(()) => {}
                Err(WindowError::Phone(e)) => return Err(Ok(on_phone(e))),
                Err(WindowError::Bucket(f)) => return Err(Ok(Fail::Bucket(f))),
            }
            first += u64::from(self.e.window);
            if written - synced >= self.e.sync_every || first >= count {
                phone.sync(uri.to_owned()).map_err(|e| Ok(on_phone(e)))?;
                synced = written;
                self.set(index, |i| i.done = synced).map_err(Err)?;
            }
        }
        let length = phone.pending_length(uri.to_owned()).map_err(|e| Ok(on_phone(e)))?;
        Ok((written, length))
    }

    fn publish(&mut self, index: usize, entry: &CloudEntry) -> Go {
        let uri = self.data.items[index].uri.clone().unwrap_or_default();
        self.keep_date(index, entry, &uri)?;
        let row = match self.e.phone.publish(uri.clone()) {
            Ok(r) => r,
            // It may have been published all the same: the row says.
            Err(_) => match self.look(&uri)? {
                RowState::Published { row } => row,
                _ => return self.fail(index, Some(uri), RestoreWhy::NotWritten),
            },
        };
        if row.size_bytes != entry.size {
            return self.shown_unlike(index);
        }
        self.set(index, |i| {
            i.step = Step::Published;
            i.done = entry.size;
            i.shown = Some(Shown::of(&row));
        })?;
        self.record(index, &row)
    }

    /// The file's own date, set on the hidden file just before its publish. A phone that refuses fails nothing: the item
    /// says so (`dates_not_kept`). Saved before the publish, so a kill after it keeps the count right.
    fn keep_date(&mut self, index: usize, entry: &CloudEntry, uri: &str) -> Go {
        let time = date_of(entry);
        if time <= 0 {
            return Ok(());
        }
        let lost = !self.e.phone.keep_date(uri.to_owned(), time);
        if self.data.items[index].date_lost != lost {
            self.set(index, |i| i.date_lost = lost)?;
        }
        Ok(())
    }

    /// Published, and the phone shows it with another size than the object's: never deleted (the phone shows it) and no
    /// ledger row. Counted as not written.
    fn shown_unlike(&mut self, index: usize) -> Go {
        self.e.log.w(TAG.into(), "publish: the file is shown with another size, kept as it is".into());
        self.set(index, |i| {
            i.step = Step::Failed;
            i.why = Some(RestoreWhy::NotWritten);
            i.uri = None;
            i.done = 0;
        })
    }

    /// Restored and shown, but maybe not the object's bytes any more: no ledger row, so the next backup uploads it as a
    /// new file. A second copy in the bucket, never an edit left out.
    fn shown_changed(&mut self, index: usize) -> Go {
        self.e.log.i(TAG.into(), "item: shown before a kill and not as it was then, no ledger row".into());
        self.set(index, |i| {
            i.step = Step::Restored;
            i.done = i.size;
        })
    }

    /// Design 3.6: the new file maps to the object already in the bucket.
    fn record(&mut self, index: usize, row: &PublishedRow) -> Go {
        let id = self.data.items[index].id.clone();
        self.write(BackupRecord { key: row.key.clone(), size_bytes: row.size_bytes, modified_ms: row.modified_ms, dest_path: format!("{OBJECT_PREFIX}{id}"), at_ms: (self.e.now)(), sha256: None, copy_tag: None })?;
        self.set(index, |i| {
            i.step = Step::Restored;
            i.done = i.size;
        })
    }

    fn here(&mut self, index: usize, entry: &CloudEntry, new_row: Option<BackupSource>) -> Go {
        // A file that is the object's bytes and has no ledger row gets one, so its own backup does not add a new id.
        if let Some(s) = new_row {
            self.write(BackupRecord { key: s.key, size_bytes: s.size_bytes, modified_ms: s.modified_ms, dest_path: format!("{OBJECT_PREFIX}{}", entry.id), at_ms: (self.e.now)(), sha256: None, copy_tag: None })?;
        }
        self.set(index, |i| {
            i.step = Step::Here;
            i.uri = None;
            i.done = 0;
        })
    }

    fn write(&mut self, r: BackupRecord) -> Go {
        // A stop asked while a look took long: no row is written after it, since Stop using may have cleared the ledger.
        if let Some(s) = self.e.stop.stop() {
            return Err(halt(s.status()));
        }
        match self.e.ledger.record(r.clone()) {
            Ok(()) => {}
            Err(PortError::Full) => return Err(Flow::Halt { status: RestoreStatus::NoRoom, refused: None, need: self.need(0).max(1) as u64 }),
            // The ledger did not take it for another reason: nothing is decided, Continue goes on from here.
            Err(_) => return Err(halt(RestoreStatus::PausedSystem)),
        }
        self.matcher().recorded(&r);
        Ok(())
    }

    // ------------------------------------------------------------------------------------------------------- failures

    fn room(&self, bytes: u64) -> Go {
        let need = self.need(bytes);
        if need > 0 {
            return Err(Flow::Halt { status: RestoreStatus::NoRoom, refused: None, need: need as u64 });
        }
        Ok(())
    }

    fn need(&self, bytes: u64) -> i128 {
        i128::from(bytes) + i128::from(RESERVE_BYTES) - i128::from(self.e.phone.free_bytes())
    }

    fn gate(&self) -> Go {
        match self.e.bucket.gate(self.data.allow_metered) {
            None => Ok(()),
            Some(OpenWhy::Closed) => Err(halt(self.stopped())),
            Some(_) => Err(halt(RestoreStatus::PausedNetwork)),
        }
    }

    /// What a failed read or write means: no room stops the run, any other phone failure fails the item as not written; a
    /// damaged or missing object fails the item; a refusal, answers that cannot be used, a stop and a bucket that did not
    /// answer end the run, with the row and its synced bytes kept for Continue.
    fn failure(&mut self, index: usize, uri: Option<String>, f: Fail) -> Go {
        match f {
            Fail::PhoneFull => {
                let q = &self.data.items[index];
                Err(Flow::Halt { status: RestoreStatus::NoRoom, refused: None, need: self.need(q.size - q.done).max(1) as u64 })
            }
            Fail::NotWritten => self.fail(index, uri, RestoreWhy::NotWritten),
            Fail::Bucket(ReadFailure { why, refused }) => match why {
                OpenWhy::Damaged => self.fail(index, uri, RestoreWhy::Damaged),
                OpenWhy::Missing => self.fail(index, uri, RestoreWhy::Missing),
                OpenWhy::Refused => Err(Flow::Halt { status: RestoreStatus::Refused, refused, need: 0 }),
                OpenWhy::BadAnswers => Err(halt(RestoreStatus::BadAnswers)),
                OpenWhy::Closed => Err(halt(self.stopped())),
                // The bucket did not answer after its tries: a pause, never a failed item.
                _ => Err(halt(RestoreStatus::PausedNetwork)),
            },
        }
    }

    /// A run whose session was closed, or that was asked to end: as the stop says (Android's, when nothing says).
    fn stopped(&self) -> RestoreStatus {
        self.e.stop.stop().map_or(RestoreStatus::PausedSystem, RestoreStop::status)
    }

    fn look(&self, uri: &str) -> Result<RowState, Flow> {
        // MediaStore did not answer: nothing is decided about the row now.
        self.e.phone.look(uri.to_owned()).map_err(|_| halt(RestoreStatus::CannotTell))
    }

    /// The item failed: its hidden row is deleted first (one that will not go is kept to delete later), then saved.
    fn fail(&mut self, index: usize, uri: Option<String>, why: RestoreWhy) -> Go {
        if let Some(u) = uri {
            self.drop_row(&u);
        }
        self.set(index, |i| {
            i.step = Step::Failed;
            i.why = Some(why);
            i.uri = None;
            i.done = 0;
        })
    }

    fn drop_row(&mut self, uri: &str) {
        if self.e.phone.delete(uri.to_owned()).is_err() {
            self.data.orphans.push(uri.to_owned());
        }
    }

    fn sweep_orphans(&mut self) -> Go {
        if self.data.orphans.is_empty() {
            return Ok(());
        }
        let phone = self.e.phone.clone();
        let left = self
            .data
            .orphans
            .iter()
            .filter(|uri| match phone.look((*uri).clone()) {
                Ok(RowState::Pending { .. }) => phone.delete((*uri).clone()).is_err(),
                Ok(_) => false,
                Err(_) => true,
            })
            .cloned()
            .collect();
        self.save(QueueData { orphans: left, ..self.data.clone() })
    }

    /// The phone removes the hidden rows a kill left between a create and the save of its address (provable ones only).
    fn sweep_untracked(&self) {
        let waiting: Vec<&QueuedItem> = self.data.items.iter().filter(|i| i.step == Step::Waiting).collect();
        if waiting.is_empty() {
            return;
        }
        let mut tracked: Vec<String> = self.data.items.iter().filter_map(|i| i.uri.clone()).chain(self.data.orphans.iter().cloned()).collect();
        tracked.sort();
        tracked.dedup();
        let mut entries = Vec::new();
        for i in waiting {
            match self.e.list.entry(&i.id) {
                Ok(Some(e)) => entries.push(e),
                Ok(None) => {}
                // Nothing was decided about any row: they stay.
                Err(_) => return,
            }
        }
        self.e.phone.sweep_untracked(tracked, entries);
    }

    // ------------------------------------------------------------------------------------------------------- the queue

    fn set(&mut self, index: usize, change: impl FnOnce(&mut QueuedItem)) -> Go {
        let mut next = self.data.clone();
        change(&mut next.items[index]);
        self.save(next)
    }

    fn save(&mut self, next: QueueData) -> Go {
        match self.e.queue.save(&next) {
            Ok(()) => {}
            Err(QueueError::Gone) => return Err(Flow::QueueForgotten),
            Err(_) => return Err(Flow::QueueNotSaved),
        }
        self.data = next;
        if let Some(w) = &self.e.watch {
            w.state(self.data.state());
        }
        Ok(())
    }

    fn end(&mut self, status: RestoreStatus, refused: Option<CloudWhy>, need: u64) -> Result<RestoreState, Flow> {
        self.save(QueueData { status, refused, need_bytes: need, ..self.data.clone() })?;
        if status != RestoreStatus::Done {
            self.e.log.i(TAG.into(), format!("end: {}", status_name(status)));
        }
        Ok(self.data.state())
    }
}
