//! Kotlin `RestoreQueueFile`, `QueueData`, `QueuedItem`, `Step` and `Shown`: the durable restore queue,
//! `cloud-restore.json` in `Host.keep` (design 2 and 4). Object ids, each item's step, its pending row's address and the
//! bytes written; no name, folder or key. Bound to the destination by its stamp. A whole save is atomic (`Store::replace`),
//! so a kill leaves the old queue or the new one. A file that cannot be read whole is no queue.
//!
//! A save that changes one item of a going queue is one synced line added to `cloud-restore.json.log` instead
//! (`queue_log`), so a restore of thousands of items does not write the whole list at every step. The queue is the file plus
//! the lines of its own generation; the log is folded back into the file on any other change, on the first save of each
//! queue object (so of each run) and once it is as large as the file. A queue object made without a source of generations
//! (`new` alone) takes no steps: every save of it is whole, in the file version an older build reads.
//!
//! The bytes are what Android's org.json writes (keys in insertion order, `/` escaped as `\/`), so a phone that moves to
//! this engine reads and keeps its queue, and a Kotlin build reads what this one wrote. A stamp of `None` is the keyless
//! view (the card's Stop, Continue and counts): it reads the queue whatever its stamp and keeps the file's own stamp on a
//! save; it never begins one.

use crate::error::{CloudWhy, RestoreStatus};
use crate::ports::{PortError, PublishedRow, Rng, Store};
use crate::restore::job::RestoreState;
use crate::restore::queue_log;
use crate::share::org_json::string as put_str;
use gcb_core::json::{self, Value};
use std::collections::{HashMap, HashSet};
use std::fmt::Write as _;
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, PoisonError};

pub const VERSION: i64 = 1;
/// The version of a going queue's file, which steps in the log may follow: an older build reads it as no queue, never as
/// an old one.
const STEPPED: i64 = 2;
/// A log smaller than this is not folded into a small file: a short queue does not write itself whole at every step.
const MIN_LOG: u64 = 64 * 1024;
/// How a stepped file of generation `g` begins (`{"v":2,"gen":"<16 hex>",`): read back before a step is added.
const HEAD_BYTES: u64 = 32;
/// Kotlin `RepoFiles.RESTORE_QUEUE` (a phone that updates finds its queue by it).
pub const FILE_NAME: &str = crate::repository::files::RESTORE_QUEUE;
const MEDIA_URI: &str = "content://media/";

/// Why one restore item did not land (Kotlin `RestoreWhy`, its four values in its order, spelled in the file as Kotlin
/// names them). `crate::error::RestoreWhy` holds the three the ffi mirrors today; it takes the fourth, and this one goes,
/// with the port ask of docs/RUST_WIRING.md section 11 row 13.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum RestoreWhy {
    /// A chunk or the file's hash did not pass its check: the row was deleted.
    Damaged,
    /// Not in the bucket any more.
    Missing,
    /// Deleted from the backup on purpose, on this or another device: not restored and never tried again.
    DeletedFromBackup,
    /// The phone did not let the file be written (or published), or showed it with another size than its own.
    NotWritten,
}

/// Where one item of a restore is (design 3.5). Each is saved before the step after it begins.
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash)]
pub enum Step {
    /// Not looked at yet (or queued again by Try again).
    Waiting,
    /// A hidden pending row exists (its address saved before a byte is written); `done` bytes of it are written and synced.
    Writing,
    /// Published (every chunk and the hash passed first); the ledger row is next.
    Published,
    Restored,
    Here,
    InTrash,
    Failed,
}

impl Step {
    pub fn ended(self) -> bool {
        self >= Step::Restored
    }

    fn name(self) -> &'static str {
        match self {
            Step::Waiting => "WAITING",
            Step::Writing => "WRITING",
            Step::Published => "PUBLISHED",
            Step::Restored => "RESTORED",
            Step::Here => "HERE",
            Step::InTrash => "IN_TRASH",
            Step::Failed => "FAILED",
        }
    }

    fn of(name: &str) -> Option<Step> {
        [Step::Waiting, Step::Writing, Step::Published, Step::Restored, Step::Here, Step::InTrash, Step::Failed].into_iter().find(|s| s.name() == name)
    }
}

/// A published row as its publish read it back: media id, size and DATE_MODIFIED. No name.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Shown {
    pub media_id: i64,
    pub size_bytes: u64,
    pub modified_ms: i64,
}

impl Shown {
    pub fn of(row: &PublishedRow) -> Shown {
        Shown { media_id: row.media_id, size_bytes: row.size_bytes, modified_ms: row.modified_ms }
    }

    /// `row` is still the file that was shown: the same row, size and modified time (any write moves the time).
    pub fn same(&self, row: &PublishedRow) -> bool {
        row.media_id == self.media_id && row.size_bytes == self.size_bytes && row.modified_ms == self.modified_ms
    }
}

/// One item of the queue: an object id and its size, never a name. `why` for `Step::Failed`; `date_lost`: the phone did
/// not let the file's own date be set before its publish; `shown`: for `Step::Published`, the row as its publish read it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QueuedItem {
    pub id: String,
    pub size: u64,
    pub step: Step,
    pub uri: Option<String>,
    pub done: u64,
    pub why: Option<RestoreWhy>,
    pub date_lost: bool,
    pub shown: Option<Shown>,
}

impl QueuedItem {
    pub fn new(id: &str, size: u64) -> QueuedItem {
        QueuedItem { id: id.to_owned(), size, step: Step::Waiting, uri: None, done: 0, why: None, date_lost: false, shown: None }
    }
}

/// The whole queue as saved. `orphans`: addresses of hidden pending rows a failure could not delete (deleted at the next
/// run or clear).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct QueueData {
    pub status: RestoreStatus,
    pub items: Vec<QueuedItem>,
    pub allow_metered: bool,
    pub refused: Option<CloudWhy>,
    pub need_bytes: u64,
    pub orphans: Vec<String>,
}

impl QueueData {
    pub fn new(status: RestoreStatus, items: Vec<QueuedItem>) -> QueueData {
        QueueData { status, items, allow_metered: false, refused: None, need_bytes: 0, orphans: Vec::new() }
    }

    /// What the screens show: counts and bytes only. An item being written counts as far as it is written.
    pub fn state(&self) -> RestoreState {
        let count = |step: Step| self.items.iter().filter(|i| i.step == step).count() as u32;
        let mut failed = HashMap::new();
        let mut failed_ids = Vec::new();
        for i in self.items.iter().filter(|i| i.step == Step::Failed) {
            *failed.entry(i.why.unwrap_or(RestoreWhy::NotWritten)).or_insert(0u32) += 1;
            failed_ids.push(i.id.clone());
        }
        RestoreState {
            status: self.status,
            total: self.items.len() as u32,
            restored: count(Step::Restored),
            dates_not_kept: self.items.iter().filter(|i| i.step == Step::Restored && i.date_lost).count() as u32,
            already_here: count(Step::Here),
            in_trash: count(Step::InTrash),
            failed,
            failed_ids,
            bytes_total: self.items.iter().map(|i| i.size).sum(),
            bytes_done: self
                .items
                .iter()
                .map(|i| if i.step.ended() || i.step == Step::Published { i.size } else if i.step == Step::Writing { i.done } else { 0 })
                .sum(),
            need_bytes: if self.status == RestoreStatus::NoRoom { self.need_bytes } else { 0 },
            refused: if self.status == RestoreStatus::Refused { self.refused } else { None },
            allow_metered: self.allow_metered,
        }
    }
}

/// Why a queue could not be saved or begun.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum QueueError {
    /// The queue file is gone (Clear, Stop using removed it): a save does not make it again.
    Gone,
    /// The keyless view was asked to begin a queue, or to save one with no stamp to keep.
    NoStamp,
    /// The store did not take the bytes: the step it was to record has not happened.
    Port(PortError),
}

/// One per queue file in the process: the lock of every look and save, and a count of the saves and removals by any queue
/// object.
#[derive(Default)]
struct Shared {
    saves: u64,
}

/// What one queue object saved last: the queue, the generation of its file, where its log stood, and the count of saves
/// then.
struct Saved {
    data: QueueData,
    generation: String,
    seq: u32,
    log_bytes: u64,
    file_bytes: u64,
    saves: u64,
}

/// The queue in `Host.keep`. Every queue object over the same store shares one lock, so the worker's and the card's never
/// interleave a look and a save.
pub struct RestoreQueueFile {
    keep: Arc<dyn Store>,
    stamp: Option<String>,
    /// Names each whole save of a going queue. `None`: this object takes no steps.
    rng: Option<Arc<dyn Rng>>,
    lock: Arc<Mutex<Shared>>,
    /// What this object saved last, for as long as no other save or removal came between. Touched under `lock` only.
    saved: Mutex<Option<Saved>>,
}

fn log_name() -> String {
    format!("{FILE_NAME}{}", queue_log::SUFFIX)
}

impl RestoreQueueFile {
    pub fn new(keep: Arc<dyn Store>, stamp: Option<String>) -> RestoreQueueFile {
        let lock = lock_of(&keep);
        RestoreQueueFile { keep, stamp, rng: None, lock, saved: Mutex::new(None) }
    }

    /// With `rng` (the host's), a save that changes one item of a going queue is one line in the log.
    pub fn stepping(mut self, rng: Arc<dyn Rng>) -> RestoreQueueFile {
        self.rng = Some(rng);
        self
    }

    fn guard(&self) -> MutexGuard<'_, Shared> {
        self.lock.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn saved(&self) -> MutexGuard<'_, Option<Saved>> {
        self.saved.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// The queue as saved, or `None`: no file, another destination's, another version, not whole, a log that is not
    /// exactly its steps, or the kept folder could not be read (`read` tells that apart).
    pub fn load(&self) -> Option<QueueData> {
        self.read().ok().flatten()
    }

    /// The queue as saved, `Ok(None)` when there is none for this view, `Err` when the kept folder could not be read now
    /// (the queue may well be there: a run then pauses, it never ends as if there were none).
    pub fn read(&self) -> Result<Option<QueueData>, PortError> {
        let _g = self.guard();
        self.read_locked()
    }

    fn read_locked(&self) -> Result<Option<QueueData>, PortError> {
        let Some(raw) = self.keep.read(FILE_NAME.to_owned())? else { return Ok(None) };
        let Ok(value) = json::parse_bytes(&raw) else { return Ok(None) };
        let Some(whole) = parse(&value, self.stamp.as_deref()) else { return Ok(None) };
        let generation = match value.get("gen") {
            None => "",
            Some(Value::Str(g)) => g.as_str(),
            Some(_) => return Ok(None),
        };
        if generation.is_empty() {
            return Ok(Some(whole));
        }
        Ok(match self.keep.read(log_name())? {
            Some(log) => queue_log::replay(whole, generation, &log),
            None => Some(whole),
        })
    }

    fn load_locked(&self) -> Option<QueueData> {
        self.read_locked().ok().flatten()
    }

    /// Saves `data`: one line in the log when it differs by one item from what this object saved last, else whole. A queue
    /// that is gone is not made again (`QueueError::Gone`): only `begin` makes one.
    pub fn save(&self, data: &QueueData) -> Result<(), QueueError> {
        let mut g = self.guard();
        self.save_locked(&mut g, data)
    }

    fn save_locked(&self, shared: &mut Shared, data: &QueueData) -> Result<(), QueueError> {
        // "Is it still there", and of which generation: the file's first bytes. A folder that cannot be read now is that
        // error, never "the queue was removed".
        let head = self.keep.read_range(FILE_NAME.to_owned(), 0, HEAD_BYTES).map_err(QueueError::Port)?.ok_or(QueueError::Gone)?;
        // What the files hold is not known until this save is through: a save after a failed one is whole.
        let was = self.saved().take();
        if let Some(was) = was
            && let Some(index) = self.step_in(&was, shared, data, &head)
            && self.step(was, index, shared, data)?
        {
            return Ok(());
        }
        let stamped = match &self.stamp {
            Some(s) => s.clone(),
            // The keyless view keeps the stamp the file holds.
            None => {
                let raw = self.keep.read(FILE_NAME.to_owned()).map_err(QueueError::Port)?.ok_or(QueueError::Gone)?;
                stamp_of(&raw).ok_or(QueueError::NoStamp)?
            }
        };
        self.write(shared, data, &stamped)
    }

    fn write(&self, shared: &mut Shared, data: &QueueData, stamped: &str) -> Result<(), QueueError> {
        // Only a going queue takes steps: its file names a generation, and only a log of that generation is ever read with it.
        let generation = match (&self.rng, data.status) {
            (Some(rng), RestoreStatus::Going) => queue_log::new_generation(&**rng),
            _ => None,
        };
        *self.saved() = None;
        shared.saves += 1;
        let bytes = to_json(data, stamped, generation.as_deref()).into_bytes();
        let file_bytes = bytes.len() as u64;
        self.keep.replace(FILE_NAME.to_owned(), bytes).map_err(QueueError::Port)?;
        // The file holds every step now. A log that will not go is of an older generation: never read, and no step is added to it.
        let gone = self.keep.delete(log_name()).is_ok();
        if let Some(generation) = generation.filter(|_| gone) {
            *self.saved() = Some(Saved { data: data.clone(), generation, seq: 0, log_bytes: 0, file_bytes, saves: shared.saves });
        }
        Ok(())
    }

    /// The one item that `next` changes in what `was` saved, when nothing else differs and the files are as this object
    /// left them; else `None`. Kotlin compares the file's length and time; the `Store` port has neither, so the file's
    /// generation is read back instead (a whole save by anyone names a new one, or none).
    fn step_in(&self, was: &Saved, shared: &Shared, next: &QueueData, head: &[u8]) -> Option<usize> {
        if shared.saves != was.saves {
            return None;
        }
        let d = &was.data;
        if next.status != RestoreStatus::Going
            || next.items.len() != d.items.len()
            || next.allow_metered != d.allow_metered
            || next.refused != d.refused
            || next.need_bytes != d.need_bytes
            || next.orphans != d.orphans
        {
            return None;
        }
        if head != head_of(&was.generation).as_bytes() || !self.log_holds(was.log_bytes) {
            return None;
        }
        let mut index = None;
        for (i, (a, b)) in d.items.iter().zip(&next.items).enumerate() {
            if a == b {
                continue;
            }
            if index.is_some() || a.id != b.id || a.size != b.size {
                return None;
            }
            index = Some(i);
        }
        index
    }

    /// The log is exactly `bytes` long (none at all counts as empty): one byte at its end and none after it.
    fn log_holds(&self, bytes: u64) -> bool {
        match self.keep.read_range(log_name(), bytes.saturating_sub(1), 2) {
            Ok(None) => bytes == 0,
            Ok(Some(tail)) => tail.len() as u64 == bytes.min(1),
            Err(_) => false,
        }
    }

    /// Adds the step to the log. False when the log has grown as large as the file (or `MIN_LOG`): the caller saves
    /// whole, which empties it.
    fn step(&self, mut was: Saved, index: usize, shared: &mut Shared, next: &QueueData) -> Result<bool, QueueError> {
        let line = queue_log::line(&was.generation, was.seq + 1, index, &next.items[index], was.log_bytes == 0);
        let bytes = line.len() as u64;
        if was.log_bytes + bytes > was.file_bytes.max(MIN_LOG) {
            return Ok(false);
        }
        shared.saves += 1;
        self.keep.append(log_name(), line).map_err(QueueError::Port)?;
        was.data.items[index] = next.items[index].clone();
        was.seq += 1;
        was.log_bytes += bytes;
        was.saves = shared.saves;
        *self.saved() = Some(was);
        Ok(true)
    }

    /// A new queue of `items` (object id and size, the user's order; an id named twice is queued once), going. `None` when
    /// a queue that has not ended is here already: its card is where to go on.
    pub fn begin(&self, items: &[(String, u64)], allow_metered: bool) -> Result<Option<QueueData>, QueueError> {
        let stamp = self.stamp.clone().ok_or(QueueError::NoStamp)?;
        let mut g = self.guard();
        let now = self.load_locked();
        if now.as_ref().is_some_and(|q| q.status != RestoreStatus::Done) {
            return Ok(None);
        }
        let mut seen = HashSet::new();
        let items = items.iter().filter(|(id, _)| seen.insert(id.clone())).map(|(id, size)| QueuedItem::new(id, *size)).collect();
        let data = QueueData { allow_metered, orphans: now.map(|q| q.orphans).unwrap_or_default(), ..QueueData::new(RestoreStatus::Going, items) };
        self.write(&mut g, &data, &stamp)?;
        Ok(Some(data))
    }

    /// The user's Stop: what is done stays done. A queue that ended stays as it is.
    pub fn stop(&self) -> Result<Option<QueueData>, QueueError> {
        self.change(|q| if q.status == RestoreStatus::Done { q } else { QueueData { status: RestoreStatus::Stopped, ..q } })
    }

    /// Continue after a pause, a stop, no room or a refusal: going again (the caller starts the run).
    pub fn continue_now(&self) -> Result<Option<QueueData>, QueueError> {
        self.change(|q| if q.status == RestoreStatus::Done { q } else { QueueData { status: RestoreStatus::Going, refused: None, need_bytes: 0, ..q } })
    }

    /// Try again: the failed items only are queued again; a pending row a failure left goes with the next run.
    pub fn retry_failed(&self) -> Result<Option<QueueData>, QueueError> {
        self.change(|q| {
            if !q.items.iter().any(|i| i.step == Step::Failed) {
                return q;
            }
            let mut orphans = q.orphans.clone();
            orphans.extend(q.items.iter().filter(|i| i.step == Step::Failed).filter_map(|i| i.uri.clone()));
            let items = q.items.into_iter().map(|i| if i.step == Step::Failed { QueuedItem::new(&i.id, i.size) } else { i }).collect();
            QueueData { status: RestoreStatus::Going, items, refused: None, need_bytes: 0, orphans, ..q }
        })
    }

    /// A run that did not go on: a queue still going waits for Continue with `status` (`refused` only for a refusal).
    pub fn pause(&self, status: RestoreStatus, refused: Option<CloudWhy>) -> Result<Option<QueueData>, QueueError> {
        self.change(|q| {
            if q.status != RestoreStatus::Going {
                return q;
            }
            QueueData { status, refused: refused.filter(|_| status == RestoreStatus::Refused), ..q }
        })
    }

    /// These ids were deleted from the backup on purpose: an item of one that is not on the phone yet (waiting, part
    /// written, or failed for another reason) ends as `RestoreWhy::DeletedFromBackup`, and a hidden row of it goes with the
    /// next run or clear. One that was published or found here stays as it is: its file is the user's. Call with no run
    /// going.
    pub fn end_deleted(&self, ids: &HashSet<String>) -> Result<Option<QueueData>, QueueError> {
        self.change(|q| {
            let hit = |i: &QueuedItem| ids.contains(&i.id) && (i.step < Step::Published || i.step == Step::Failed) && i.why != Some(RestoreWhy::DeletedFromBackup);
            if !q.items.iter().any(hit) {
                return q;
            }
            let mut orphans = q.orphans.clone();
            orphans.extend(q.items.iter().filter(|i| hit(i)).filter_map(|i| i.uri.clone()));
            let ended = |i: QueuedItem| QueuedItem { step: Step::Failed, why: Some(RestoreWhy::DeletedFromBackup), ..QueuedItem::new(&i.id, i.size) };
            let items = q.items.into_iter().map(|i| if hit(&i) { ended(i) } else { i }).collect();
            QueueData { items, orphans, ..q }
        })
    }

    /// Forgets the queue (through `RestoreJob::clear` or `Repository::forget_local`, which remove its hidden rows first).
    pub fn delete(&self) -> Result<(), PortError> {
        let mut g = self.guard();
        *self.saved() = None;
        g.saves += 1;
        // What a Kotlin build's save left beside it.
        let _ = self.keep.delete(format!("{FILE_NAME}.tmp"));
        // Asked whether it is there or not (deleting a name that is not there is no error): a folder that cannot be read
        // now still has the file deleted.
        self.keep.delete(FILE_NAME.to_owned())?;
        // After the file: a log with no file is nothing, a file without its log would be an older queue.
        let _ = self.keep.delete(log_name());
        Ok(())
    }

    /// Every hidden row's address the queue names (its items' and its orphans'), each once.
    pub fn uris(&self) -> Vec<String> {
        let Some(q) = self.load() else { return Vec::new() };
        let mut seen = HashSet::new();
        q.items.iter().filter_map(|i| i.uri.clone()).chain(q.orphans).filter(|u| seen.insert(u.clone())).collect()
    }

    /// One look and one save under the shared lock.
    fn change(&self, block: impl FnOnce(QueueData) -> QueueData) -> Result<Option<QueueData>, QueueError> {
        let mut g = self.guard();
        let Some(now) = self.load_locked() else { return Ok(None) };
        let next = block(now.clone());
        if next != now {
            self.save_locked(&mut g, &next)?;
        }
        Ok(Some(next))
    }
}

/// One lock per queue file, shared by every queue object over it (Kotlin's lock per file path): by the address the store
/// gives the file, so two `Store` objects of one folder (a host's worker and its screen) share it; by the store object when
/// it has no addresses.
fn lock_of(keep: &Arc<dyn Store>) -> Arc<Mutex<Shared>> {
    static LOCKS: OnceLock<Mutex<HashMap<String, Arc<Mutex<Shared>>>>> = OnceLock::new();
    let key = match keep.locate(FILE_NAME.to_owned()) {
        Some(path) => format!("file:{path}"),
        None => format!("store:{:x}", Arc::as_ptr(keep) as *const () as usize),
    };
    let mut locks = LOCKS.get_or_init(Default::default).lock().unwrap_or_else(PoisonError::into_inner);
    locks.entry(key).or_default().clone()
}

/// The stamp of a saved queue of a version this build reads, for the keyless view's save.
fn stamp_of(raw: &[u8]) -> Option<String> {
    let v = json::parse_bytes(raw).ok()?;
    if !matches!(int(&v, "v"), Some(VERSION | STEPPED)) {
        return None;
    }
    str_of(&v, "stamp").filter(|s| !s.is_empty()).map(str::to_owned)
}

fn is_id(text: &str) -> bool {
    text.len() == 64 && text.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
}

/// A MediaStore row's address, as the phone port makes them: a queue that names anything else is not one of ours.
pub fn is_media_uri(text: &str) -> bool {
    text.starts_with(MEDIA_URI) && text.len() > MEDIA_URI.len() && !text.chars().any(char::is_whitespace)
}

// ------------------------------------------------------------------------------------------------------------ the bytes

/// How the file of a going queue of generation `generation` begins.
fn head_of(generation: &str) -> String {
    format!("{{\"v\":{STEPPED},\"gen\":\"{generation}\",")
}

fn to_json(d: &QueueData, stamped: &str, generation: Option<&str>) -> String {
    let mut o = String::with_capacity(256 + d.items.len() * 160);
    // A file that steps may follow is one an older build must not read without them: it has its own version.
    match generation {
        Some(g) => o.push_str(&head_of(g)),
        None => {
            let _ = write!(o, "{{\"v\":{VERSION},");
        }
    }
    o.push_str("\"stamp\":");
    put_str(&mut o, stamped);
    let _ = write!(o, ",\"status\":\"{}\",\"metered\":{},\"need\":{}", status_name(d.status), d.allow_metered, d.need_bytes);
    if let Some(r) = d.refused {
        let _ = write!(o, ",\"refused\":\"{}\"", why_name(r));
    }
    o.push_str(",\"orphans\":[");
    for (n, u) in d.orphans.iter().enumerate() {
        if n > 0 {
            o.push(',');
        }
        put_str(&mut o, u);
    }
    o.push_str("],\"items\":[");
    for (n, i) in d.items.iter().enumerate() {
        if n > 0 {
            o.push(',');
        }
        item_json(&mut o, i);
    }
    o.push_str("]}");
    o
}

/// One item as the file and the log spell it.
pub(crate) fn item_json(o: &mut String, i: &QueuedItem) {
    o.push_str("{\"id\":");
    put_str(o, &i.id);
    let _ = write!(o, ",\"s\":{},\"step\":\"{}\",\"done\":{}", i.size, i.step.name(), i.done);
    if let Some(u) = &i.uri {
        o.push_str(",\"uri\":");
        put_str(o, u);
    }
    if let Some(w) = i.why {
        let _ = write!(o, ",\"why\":\"{}\"", restore_why_name(w));
    }
    if i.date_lost {
        o.push_str(",\"dl\":true");
    }
    if let Some(s) = i.shown {
        let _ = write!(o, ",\"shown\":[{},{},{}]", s.media_id, s.size_bytes, s.modified_ms);
    }
    o.push('}');
}

fn int(v: &Value, key: &str) -> Option<i64> {
    match v.get(key)? {
        Value::Int(n) => Some(*n),
        _ => None,
    }
}

fn str_of<'a>(v: &'a Value, key: &str) -> Option<&'a str> {
    match v.get(key)? {
        Value::Str(s) => Some(s.as_str()),
        _ => None,
    }
}

fn bool_of(v: &Value, key: &str) -> bool {
    matches!(v.get(key), Some(Value::Bool(true)))
}

fn size_of(n: i64) -> Option<u64> {
    u64::try_from(n).ok()
}

/// The item in `i`, or `None` when it is not whole (the file and the log read their items alike): a row named by anything
/// but a MediaStore address, a step that needs a row and names none.
pub(crate) fn item_of(i: &Value) -> Option<QueuedItem> {
    let id = str_of(i, "id")?;
    if !is_id(id) {
        return None;
    }
    let size = size_of(int(i, "s")?)?;
    let done = size_of(int(i, "done")?)?;
    if done > size {
        return None;
    }
    let shown = match i.get("shown") {
        Some(Value::Arr(a)) => {
            let n = |k: usize| match a.get(k) {
                Some(Value::Int(x)) => Some(*x),
                _ => None,
            };
            Some(Shown { media_id: n(0)?, size_bytes: size_of(n(1)?)?, modified_ms: n(2)? })
        }
        _ => None,
    };
    let step = Step::of(str_of(i, "step")?)?;
    let uri = str_of(i, "uri").filter(|u| !u.is_empty()).map(str::to_owned);
    // A row being written or shown is named by its address; only MediaStore's own are ever saved.
    let ok = match &uri {
        Some(u) => is_media_uri(u),
        None => step != Step::Writing && step != Step::Published,
    };
    if !ok {
        return None;
    }
    let why = match i.get("why") {
        Some(Value::Str(w)) => Some(restore_why_of(w)?),
        Some(_) => return None,
        None => None,
    };
    Some(QueuedItem { id: id.to_owned(), size, step, uri, done, why, date_lost: bool_of(i, "dl"), shown })
}

/// The queue in `o`, or `None` when it is not this destination's, of another version, or not whole (an item that is not
/// whole, a file that takes steps and names no generation).
fn parse(o: &Value, stamp: Option<&str>) -> Option<QueueData> {
    let v = int(o, "v")?;
    if v != VERSION && v != STEPPED {
        return None;
    }
    if let Some(s) = stamp
        && str_of(o, "stamp").unwrap_or("") != s
    {
        return None;
    }
    if v == STEPPED && str_of(o, "gen").is_none_or(str::is_empty) {
        return None;
    }
    let Some(Value::Arr(list)) = o.get("items") else { return None };
    let items = list.iter().map(item_of).collect::<Option<Vec<_>>>()?;
    let orphans = match o.get("orphans") {
        Some(Value::Arr(a)) => {
            let mut out = Vec::with_capacity(a.len());
            for u in a {
                match u {
                    Value::Str(s) if is_media_uri(s) => out.push(s.clone()),
                    _ => return None,
                }
            }
            out
        }
        _ => Vec::new(),
    };
    let refused = match o.get("refused") {
        Some(Value::Str(w)) => Some(why_of(w)?),
        Some(_) => return None,
        None => None,
    };
    Some(QueueData {
        status: status_of(str_of(o, "status")?)?,
        items,
        allow_metered: bool_of(o, "metered"),
        refused,
        need_bytes: int(o, "need").and_then(size_of).unwrap_or(0),
        orphans,
    })
}

// ------------------------------------------------------------------------------------------------------------ the names

const STATUSES: [(RestoreStatus, &str); 11] = [
    (RestoreStatus::Idle, "IDLE"),
    (RestoreStatus::Going, "GOING"),
    (RestoreStatus::PausedNetwork, "PAUSED_NETWORK"),
    (RestoreStatus::PausedSystem, "PAUSED_SYSTEM"),
    (RestoreStatus::PausedBackup, "PAUSED_BACKUP"),
    (RestoreStatus::CannotTell, "CANNOT_TELL"),
    (RestoreStatus::NoRoom, "NO_ROOM"),
    (RestoreStatus::Stopped, "STOPPED"),
    (RestoreStatus::Refused, "REFUSED"),
    (RestoreStatus::BadAnswers, "BAD_ANSWERS"),
    (RestoreStatus::Done, "DONE"),
];

const WHYS: [(CloudWhy, &str); 13] = [
    (CloudWhy::WrongKey, "WRONG_KEY"),
    (CloudWhy::NoBucket, "NO_BUCKET"),
    (CloudWhy::NoConnection, "NO_CONNECTION"),
    (CloudWhy::NotAllowed, "NOT_ALLOWED"),
    (CloudWhy::Full, "FULL"),
    (CloudWhy::WrongEndpoint, "WRONG_ENDPOINT"),
    (CloudWhy::WrongCode, "WRONG_CODE"),
    (CloudWhy::NewerFormat, "NEWER_FORMAT"),
    (CloudWhy::NoSecrets, "NO_SECRETS"),
    (CloudWhy::BadFolder, "BAD_FOLDER"),
    (CloudWhy::Clock, "CLOCK"),
    (CloudWhy::BadRepository, "BAD_REPOSITORY"),
    (CloudWhy::UnverifiableEtag, "UNVERIFIABLE_ETAG"),
];

const RESTORE_WHYS: [(RestoreWhy, &str); 4] = [
    (RestoreWhy::Damaged, "DAMAGED"),
    (RestoreWhy::Missing, "MISSING"),
    (RestoreWhy::DeletedFromBackup, "DELETED_FROM_BACKUP"),
    (RestoreWhy::NotWritten, "NOT_WRITTEN"),
];

fn name_in<T: Copy + PartialEq>(table: &[(T, &'static str)], v: T) -> &'static str {
    table.iter().find(|(t, _)| *t == v).map_or("", |(_, n)| n)
}

fn value_in<T: Copy>(table: &[(T, &'static str)], name: &str) -> Option<T> {
    table.iter().find(|(_, n)| *n == name).map(|(t, _)| *t)
}

pub fn status_name(s: RestoreStatus) -> &'static str {
    name_in(&STATUSES, s)
}

fn status_of(name: &str) -> Option<RestoreStatus> {
    value_in(&STATUSES, name)
}

pub fn why_name(w: CloudWhy) -> &'static str {
    name_in(&WHYS, w)
}

fn why_of(name: &str) -> Option<CloudWhy> {
    value_in(&WHYS, name)
}

fn restore_why_name(w: RestoreWhy) -> &'static str {
    name_in(&RESTORE_WHYS, w)
}

fn restore_why_of(name: &str) -> Option<RestoreWhy> {
    value_in(&RESTORE_WHYS, name)
}
