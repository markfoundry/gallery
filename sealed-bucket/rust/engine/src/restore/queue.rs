//! Kotlin `RestoreQueueFile`, `QueueData`, `QueuedItem`, `Step` and `Shown`: the durable restore queue,
//! `cloud-restore.json` in `Host.keep` (design 2 and 4). Object ids, each item's step, its pending row's address and the
//! bytes written; no name, folder or key. Bound to the destination by its stamp. Every save is whole (`Store::replace` is
//! atomic), so a kill leaves the old queue or the new one. A file that cannot be read whole is no queue.
//!
//! The bytes are what Android's org.json writes (keys in insertion order, `/` escaped as `\/`), so a phone that moves to
//! this engine reads and keeps its queue. A stamp of `None` is the keyless view (the card's Stop, Continue and counts):
//! it reads the queue whatever its stamp and keeps the file's own stamp on a save; it never begins one.

use crate::error::{CloudWhy, RestoreStatus, RestoreWhy};
use crate::ports::{PortError, PublishedRow, Store};
use crate::restore::job::RestoreState;
use crate::share::org_json::string as put_str;
use gcb_core::json::{self, Value};
use std::collections::{HashMap, HashSet};
use std::fmt::Write as _;
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, PoisonError};

pub const VERSION: i64 = 1;
/// Kotlin `RepoFiles.RESTORE_QUEUE` (a phone that updates finds its queue by it).
pub const FILE_NAME: &str = crate::repository::files::RESTORE_QUEUE;
const MEDIA_URI: &str = "content://media/";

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

/// The queue in `Host.keep`. Every queue object over the same store shares one lock, so the worker's and the card's never
/// interleave a look and a save.
pub struct RestoreQueueFile {
    keep: Arc<dyn Store>,
    stamp: Option<String>,
    lock: Arc<Mutex<()>>,
}

impl RestoreQueueFile {
    pub fn new(keep: Arc<dyn Store>, stamp: Option<String>) -> RestoreQueueFile {
        let lock = lock_of(&keep);
        RestoreQueueFile { keep, stamp, lock }
    }

    fn guard(&self) -> MutexGuard<'_, ()> {
        self.lock.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// The queue as saved, or `None`: no file, another destination's, another version, not whole, or the kept folder
    /// could not be read (`read` tells that apart).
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
        Ok(json::parse_bytes(&raw).ok().and_then(|value| parse(&value, self.stamp.as_deref())))
    }

    fn load_locked(&self) -> Option<QueueData> {
        self.read_locked().ok().flatten()
    }

    /// Saves `data` whole. A queue that is gone is not made again (`QueueError::Gone`): only `begin` makes one.
    pub fn save(&self, data: &QueueData) -> Result<(), QueueError> {
        let _g = self.guard();
        self.save_locked(data)
    }

    fn save_locked(&self, data: &QueueData) -> Result<(), QueueError> {
        // Only "is it still there" is asked, one byte, unless the keyless view needs the stamp the file holds. A folder that
        // cannot be read now is that error, never "the queue was removed".
        let stamped = match &self.stamp {
            Some(s) => {
                self.keep.read_range(FILE_NAME.to_owned(), 0, 1).map_err(QueueError::Port)?.ok_or(QueueError::Gone)?;
                s.clone()
            }
            None => {
                let raw = self.keep.read(FILE_NAME.to_owned()).map_err(QueueError::Port)?.ok_or(QueueError::Gone)?;
                stamp_of(&raw).ok_or(QueueError::NoStamp)?
            }
        };
        self.write(data, &stamped)
    }

    fn write(&self, data: &QueueData, stamped: &str) -> Result<(), QueueError> {
        self.keep.replace(FILE_NAME.to_owned(), to_json(data, stamped).into_bytes()).map_err(QueueError::Port)
    }

    /// A new queue of `items` (object id and size, the user's order; an id named twice is queued once), going. `None` when
    /// a queue that has not ended is here already: its card is where to go on.
    pub fn begin(&self, items: &[(String, u64)], allow_metered: bool) -> Result<Option<QueueData>, QueueError> {
        let stamp = self.stamp.clone().ok_or(QueueError::NoStamp)?;
        let _g = self.guard();
        let now = self.load_locked();
        if now.as_ref().is_some_and(|q| q.status != RestoreStatus::Done) {
            return Ok(None);
        }
        let mut seen = HashSet::new();
        let items = items.iter().filter(|(id, _)| seen.insert(id.clone())).map(|(id, size)| QueuedItem::new(id, *size)).collect();
        let data = QueueData { allow_metered, orphans: now.map(|q| q.orphans).unwrap_or_default(), ..QueueData::new(RestoreStatus::Going, items) };
        self.write(&data, &stamp)?;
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

    /// Forgets the queue (through `RestoreJob::clear` or `Repository::forget_local`, which remove its hidden rows first).
    pub fn delete(&self) -> Result<(), PortError> {
        let _g = self.guard();
        // Asked whether it is there or not (deleting a name that is not there is no error): a folder that cannot be read
        // now still has the file deleted.
        self.keep.delete(FILE_NAME.to_owned())
    }

    /// Every hidden row's address the queue names (its items' and its orphans'), each once.
    pub fn uris(&self) -> Vec<String> {
        let Some(q) = self.load() else { return Vec::new() };
        let mut seen = HashSet::new();
        q.items.iter().filter_map(|i| i.uri.clone()).chain(q.orphans).filter(|u| seen.insert(u.clone())).collect()
    }

    /// One look and one save under the shared lock.
    fn change(&self, block: impl FnOnce(QueueData) -> QueueData) -> Result<Option<QueueData>, QueueError> {
        let _g = self.guard();
        let Some(now) = self.load_locked() else { return Ok(None) };
        let next = block(now.clone());
        if next != now {
            self.save_locked(&next)?;
        }
        Ok(Some(next))
    }
}

/// One lock per queue file, shared by every queue object over it (Kotlin's lock per file path): by the address the store
/// gives the file, so two `Store` objects of one folder (a host's worker and its screen) share it; by the store object when
/// it has no addresses.
fn lock_of(keep: &Arc<dyn Store>) -> Arc<Mutex<()>> {
    static LOCKS: OnceLock<Mutex<HashMap<String, Arc<Mutex<()>>>>> = OnceLock::new();
    let key = match keep.locate(FILE_NAME.to_owned()) {
        Some(path) => format!("file:{path}"),
        None => format!("store:{:x}", Arc::as_ptr(keep) as *const () as usize),
    };
    let mut locks = LOCKS.get_or_init(Default::default).lock().unwrap_or_else(PoisonError::into_inner);
    locks.entry(key).or_default().clone()
}

/// The stamp of a saved queue of this version, for the keyless view's save.
fn stamp_of(raw: &[u8]) -> Option<String> {
    let v = json::parse_bytes(raw).ok()?;
    if int(&v, "v") != Some(VERSION) {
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

fn to_json(d: &QueueData, stamped: &str) -> String {
    let mut o = String::with_capacity(256 + d.items.len() * 160);
    let _ = write!(o, "{{\"v\":{VERSION},\"stamp\":");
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
        o.push_str("{\"id\":");
        put_str(&mut o, &i.id);
        let _ = write!(o, ",\"s\":{},\"step\":\"{}\",\"done\":{}", i.size, i.step.name(), i.done);
        if let Some(u) = &i.uri {
            o.push_str(",\"uri\":");
            put_str(&mut o, u);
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
    o.push_str("]}");
    o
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

/// The queue in `o`, or `None` when it is not this destination's, of another version, or not whole (a row named by
/// anything but a MediaStore address, a step that needs a row and names none).
fn parse(o: &Value, stamp: Option<&str>) -> Option<QueueData> {
    if int(o, "v") != Some(VERSION) {
        return None;
    }
    if let Some(s) = stamp {
        if str_of(o, "stamp").unwrap_or("") != s {
            return None;
        }
    }
    let Some(Value::Arr(list)) = o.get("items") else { return None };
    let mut items = Vec::with_capacity(list.len());
    for i in list {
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
        items.push(QueuedItem { id: id.to_owned(), size, step, uri, done, why, date_lost: bool_of(i, "dl"), shown });
    }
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

const RESTORE_WHYS: [(RestoreWhy, &str); 3] = [(RestoreWhy::Damaged, "DAMAGED"), (RestoreWhy::Missing, "MISSING"), (RestoreWhy::NotWritten, "NOT_WRITTEN")];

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
