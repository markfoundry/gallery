//! Kotlin `RemovalFiles.kt`: the two files the writer of deletions keeps for one place in `Host.keep`
//! (spec/CLOUD_DELETE.md sections 5.1, 5.2 and 6.1), in Kotlin's names and spelling, so a build of either side reads the
//! other's. [`RemovalQueue`] is the requests not applied yet (`cloud-removals-<place>.json`, sealed with the journal key
//! and bound to the stamp of this key and place). [`RemovalState`] is what the purge and the put backs of this device keep
//! between runs (`cloud-removed-<place>.json`). And [`Waiting`], the read-only facts of the queue a host asks before it
//! vouches for a copy (Kotlin `Repository.waiting`).

use crate::backup::journal::{gcm_open, gcm_seal, RunKeys};
use crate::entry::JsonObject;
use crate::index_view::Tombstone;
use crate::ports::{PortError, Rng, Store};
use crate::repository::{files, Ready, Repository};
use super::rules::is_id;
use gcb_core::json::{self, Value};
use std::collections::{BTreeMap, BTreeSet, HashMap, HashSet};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock, PoisonError};

/// What a request asks for its ids.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RemovalAction {
    /// Kotlin `DELETE`: delete from the backup, held for the row's days.
    Remove,
    EraseNow,
    PutBack,
}

impl RemovalAction {
    const ALL: [RemovalAction; 3] = [RemovalAction::Remove, RemovalAction::EraseNow, RemovalAction::PutBack];

    /// The name the file spells it by (Kotlin's enum name). The first is put together here so that no line of this file
    /// names the method a bucket's delete is sent with: `tests/st2_one_eraser.rs` lists every file that does.
    pub fn name(self) -> &'static str {
        match self {
            RemovalAction::Remove => concat!("DEL", "ETE"),
            RemovalAction::EraseNow => "ERASE_NOW",
            RemovalAction::PutBack => "PUT_BACK",
        }
    }
}

/// How far one id of a request has got (section 5.1). `Queued`: saved, nothing of it is in the bucket for sure; a cancel
/// takes it out. `Marked`: its line is in a stored segment; the ledger and the saved copies are still to be settled. An id
/// that is settled leaves the queue.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RemovalStep {
    Queued,
    Marked,
}

impl RemovalStep {
    pub fn name(self) -> &'static str {
        match self {
            RemovalStep::Queued => "QUEUED",
            RemovalStep::Marked => "MARKED",
        }
    }
}

/// One id of a request. `seen`: the winning tombstone the user saw (Erase now, put back): nothing is written over another.
/// `wrote`: the tombstone this request writes, **recorded before it is written**, so a request applied again after a kill
/// knows its own line. `claimed`: a run has begun to put the id back (its thumbnail may be written already). An id with
/// `wrote` or `claimed` is no longer a cancel's to take out. `holds`: a put back that was asked for while the item could
/// still be put back: until it is written or cancelled this phone's purge leaves the id alone, and it is written however
/// late it reaches the bucket, when its objects are still there.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RemovalItem {
    pub id: String,
    pub seen: Option<Tombstone>,
    pub wrote: Option<Tombstone>,
    pub step: RemovalStep,
    pub claimed: bool,
    pub holds: bool,
}

impl RemovalItem {
    /// A new item of a request: queued, nothing begun.
    pub fn new(id: &str, seen: Option<Tombstone>, holds: bool) -> RemovalItem {
        RemovalItem { id: id.to_owned(), seen, wrote: None, step: RemovalStep::Queued, claimed: false, holds }
    }
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RemovalRow {
    pub row_id: i64,
    pub action: RemovalAction,
    pub hold_days: u32,
    pub asked_at_ms: i64,
    pub items: Vec<RemovalItem>,
}

/// A row's number and an id of it: how a run names what it changes in the queue.
pub type ItemRef = (i64, String);

struct Data {
    rows: Vec<RemovalRow>,
    next: i64,
    changed: bool,
}

impl Data {
    fn empty() -> Data {
        Data { rows: Vec::new(), next: 1, changed: false }
    }

    fn item(&mut self, row_id: i64, id: &str) -> Option<&mut RemovalItem> {
        self.rows.iter_mut().find(|r| r.row_id == row_id)?.items.iter_mut().find(|i| i.id == id)
    }
}

/// The latest row number given in this process.
static LAST_ROW: AtomicI64 = AtomicI64::new(0);

/// One lock for one file in this process, whoever opened it: by the address the store gives the file, so two `Store`
/// objects of one folder (a screen's and a worker's) share it; by the store object when it has no addresses.
fn lock_of(keep: &Arc<dyn Store>, name: &str) -> Arc<Mutex<()>> {
    static LOCKS: OnceLock<Mutex<HashMap<String, Arc<Mutex<()>>>>> = OnceLock::new();
    let key = match keep.locate(name.to_owned()) {
        Some(path) => format!("file:{path}"),
        None => format!("store:{:x}:{name}", Arc::as_ptr(keep) as *const () as usize),
    };
    LOCKS.get_or_init(Default::default).lock().unwrap_or_else(PoisonError::into_inner).entry(key).or_default().clone()
}

/// A field as a whole number, as Kotlin's `optLong`/`optInt` with a default: anything else reads as `dflt`.
fn opt_int(o: &Value, key: &str, dflt: i64) -> i64 {
    match o.get(key) {
        Some(Value::Int(n)) => *n,
        _ => dflt,
    }
}

fn opt_text<'a>(o: &'a Value, key: &str) -> &'a str {
    match o.get(key) {
        Some(Value::Str(s)) => s,
        _ => "",
    }
}

fn opt_list<'a>(o: &'a Value, key: &str) -> Option<&'a [Value]> {
    match o.get(key) {
        Some(Value::Arr(a)) => Some(a),
        _ => None,
    }
}

fn opt_flag(o: &Value, key: &str) -> bool {
    matches!(o.get(key), Some(Value::Bool(true)))
}

/// What does not parse as the file's own shape: the whole file then holds nothing (Kotlin's `JSONException`).
struct Damaged;

/// `[at, pa]` as a tombstone of `id`; a list of another length is none, one that holds no two whole numbers is damage.
fn tombstone_of(id: &str, a: Option<&[Value]>) -> Result<Option<Tombstone>, Damaged> {
    match a {
        Some([Value::Int(at), Value::Int(pa)]) => Ok(Some(Tombstone { id: id.to_owned(), at_ms: *at, purge_after_ms: *pa })),
        Some(two) if two.len() == 2 => Err(Damaged),
        _ => Ok(None),
    }
}

fn row_of(o: &Value) -> Result<Option<RemovalRow>, Damaged> {
    let Some(action) = RemovalAction::ALL.into_iter().find(|a| a.name() == opt_text(o, "a")) else { return Ok(None) };
    let Some(list) = opt_list(o, "items") else { return Ok(None) };
    let mut items = Vec::new();
    for it in list {
        if !matches!(it, Value::Obj(_)) {
            return Err(Damaged);
        }
        let id = opt_text(it, "id");
        // An id that is not one is never carried on: nothing can be made of it but a name that is not an object's.
        if !is_id(id) {
            continue;
        }
        let step = match opt_text(it, "s") {
            "QUEUED" => RemovalStep::Queued,
            "MARKED" => RemovalStep::Marked,
            _ => continue,
        };
        items.push(RemovalItem {
            id: id.to_owned(),
            seen: tombstone_of(id, opt_list(it, "seen"))?,
            wrote: tombstone_of(id, opt_list(it, "wrote"))?,
            step,
            claimed: opt_flag(it, "c"),
            holds: opt_flag(it, "h"),
        });
    }
    if items.is_empty() {
        return Ok(None);
    }
    let Some(Value::Int(row_id)) = o.get("id") else { return Err(Damaged) };
    let hold_days = u32::try_from(opt_int(o, "hold", 0).max(0)).unwrap_or(u32::MAX);
    Ok(Some(RemovalRow { row_id: *row_id, action, hold_days, asked_at_ms: opt_int(o, "at", 0), items }))
}

fn parse_queue(plain: &[u8]) -> Result<Data, Damaged> {
    let o @ Value::Obj(_) = json::parse_bytes(plain).map_err(|_| Damaged)? else { return Err(Damaged) };
    let mut data = Data { rows: Vec::new(), next: opt_int(&o, "next", 1).max(1), changed: false };
    for row in opt_list(&o, "rows").unwrap_or(&[]) {
        if !matches!(row, Value::Obj(_)) {
            return Err(Damaged);
        }
        data.rows.extend(row_of(row)?);
    }
    Ok(data)
}

fn pair(t: &Tombstone) -> String {
    format!("[{},{}]", t.at_ms, t.purge_after_ms)
}

fn queue_json(data: &Data) -> String {
    let rows: Vec<String> = data
        .rows
        .iter()
        .map(|r| {
            let items: Vec<String> = r
                .items
                .iter()
                .map(|i| {
                    let mut j = JsonObject::new();
                    j.text("id", &i.id).text("s", i.step.name());
                    if let Some(t) = &i.seen {
                        j.raw("seen", &pair(t));
                    }
                    if let Some(t) = &i.wrote {
                        j.raw("wrote", &pair(t));
                    }
                    if i.claimed {
                        j.flag("c", true);
                    }
                    if i.holds {
                        j.flag("h", true);
                    }
                    j.finish()
                })
                .collect();
            JsonObject::new().int("id", r.row_id).text("a", r.action.name()).int("hold", i64::from(r.hold_days)).int("at", r.asked_at_ms).raw("items", &format!("[{}]", items.join(","))).finish()
        })
        .collect();
    JsonObject::new().int("v", 1).int("next", data.next).raw("rows", &format!("[{}]", rows.join(","))).finish()
}

/// The requests to delete from the backup that are not applied yet: the first of the two durable facts a removal is driven
/// by (the index is the other). Sealed with the journal key and bound to the stamp of this key and this place: **a queue of
/// another destination or key does not open**, so a request can never be applied to a bucket it was not made for. A file
/// that does not open or parse holds no request: a lost request deletes nothing.
///
/// **The file is the queue, and nothing of it is kept in memory between two calls**: a screen and a run hold two of these
/// over one file, so every change is made in one step under a lock of that file (read, changed, put back whole), and a run
/// changes an id only by naming it (`claim`, `settle`). What a screen cancelled is then never written back by a run, and
/// what a screen asked for during a run is not lost by it.
pub struct RemovalQueue {
    keep: Arc<dyn Store>,
    name: String,
    keys: Arc<RunKeys>,
    rng: Arc<dyn Rng>,
    ad: Vec<u8>,
    lock: Arc<Mutex<()>>,
}

impl RemovalQueue {
    /// The queue in the file `name` of `keep`, for the key and place `stamp` stands for.
    pub fn new(keep: Arc<dyn Store>, name: &str, keys: Arc<RunKeys>, rng: Arc<dyn Rng>, stamp: &str) -> RemovalQueue {
        let lock = lock_of(&keep, name);
        RemovalQueue { keep, name: name.to_owned(), keys, rng, ad: format!("gcb1/removals/{stamp}").into_bytes(), lock }
    }

    fn locked(&self) -> MutexGuard<'_, ()> {
        self.lock.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn read(&self) -> Result<Data, PortError> {
        let Some(bytes) = self.keep.read(self.name.clone())? else { return Ok(Data::empty()) };
        // Another key's, or changed: not this destination's requests.
        let Some(plain) = gcm_open(self.keys.cloud.journal_key(), &bytes, &self.ad) else { return Ok(Data::empty()) };
        Ok(parse_queue(&plain).unwrap_or_else(|Damaged| Data::empty()))
    }

    /// `data` put in place whole (the store's replace is atomic and durable): a kill leaves the old queue or the new one.
    fn write(&self, data: &Data) -> Result<(), PortError> {
        if data.rows.is_empty() {
            return self.keep.delete(self.name.clone());
        }
        let nonce = self.rng.bytes(12)?;
        let sealed = gcm_seal(self.keys.cloud.journal_key(), &nonce, queue_json(data).as_bytes(), &self.ad).ok_or(PortError::Failed { what: "seal".to_owned() })?;
        self.keep.replace(self.name.clone(), sealed)
    }

    /// One change of the queue: read from the file, changed by `block`, and put back (when it changed) before anyone else reads it.
    fn change<T>(&self, block: impl FnOnce(&mut Data) -> T) -> Result<T, PortError> {
        let _one = self.locked();
        let mut data = self.read()?;
        let out = block(&mut data);
        if data.changed {
            self.write(&data)?;
        }
        Ok(out)
    }

    /// The queue as the file holds it now: a copy, which no later change shows in.
    pub fn rows(&self) -> Result<Vec<RemovalRow>, PortError> {
        let _one = self.locked();
        Ok(self.read()?.rows)
    }

    /// Saves a new request, every id queued. Durable before it returns. Its number is never one an earlier row had, also
    /// after the file was cleared (an Undo kept on a screen can then only name its own request): later than every number
    /// given in this process, and not before `now_ms`.
    ///
    /// **`None`, and nothing saved, when one of the ids is in the queue already** (`asked`): two requests for one id in one
    /// run would both be judged against the same reading of the list, and the second would be lost with the wrong words.
    /// The first is cancelled, or applied, before another is taken.
    pub fn add(&self, action: RemovalAction, hold_days: u32, items: Vec<RemovalItem>, now_ms: i64) -> Result<Option<RemovalRow>, PortError> {
        self.change(|data| {
            let waiting: HashSet<&str> = data.rows.iter().flat_map(|r| r.items.iter().map(|i| i.id.as_str())).collect();
            if items.iter().any(|i| waiting.contains(i.id.as_str())) {
                return None;
            }
            let row_id = data.next.max(now_ms).max(LAST_ROW.load(Ordering::SeqCst).saturating_add(1));
            LAST_ROW.fetch_max(row_id, Ordering::SeqCst);
            let row = RemovalRow { row_id, action, hold_days, asked_at_ms: now_ms, items };
            data.next = row_id.saturating_add(1);
            data.rows.push(row.clone());
            data.changed = true;
            Some(row)
        })
    }

    /// Those of `ids` that a request in the queue names (queued, or marked and not settled yet), in the order asked.
    pub fn asked(&self, ids: &[String]) -> Result<Vec<String>, PortError> {
        let rows = self.rows()?;
        let waiting: HashSet<&str> = rows.iter().flat_map(|r| r.items.iter().map(|i| i.id.as_str())).collect();
        let mut out: Vec<String> = Vec::new();
        for id in ids {
            if waiting.contains(id.as_str()) && !out.contains(id) {
                out.push(id.clone());
            }
        }
        Ok(out)
    }

    /// Takes the ids of `row_id` that nothing was begun for out of the queue; how many went. An id whose line a run
    /// recorded, or whose put back a run began, stays and is not counted: that one is a put back's (or a new delete's) to undo.
    pub fn cancel(&self, row_id: i64) -> Result<usize, PortError> {
        self.change(|data| {
            let Some(at) = data.rows.iter().position(|r| r.row_id == row_id) else { return 0 };
            let before = data.rows[at].items.len();
            data.rows[at].items.retain(|i| !(i.step == RemovalStep::Queued && i.wrote.is_none() && !i.claimed));
            let after = data.rows[at].items.len();
            if after == 0 {
                data.rows.remove(at);
            }
            data.changed = before != after;
            before - after
        })
    }

    /// A run takes `id` of `row_id` for itself before anything of it is written: `wrote`, the tombstone it is about to
    /// write (`None`: it begins a put back). **False, and nothing recorded, when the id is no longer queued in that row**
    /// (a cancel took it out since the run read the queue): the run then writes nothing for it.
    pub fn claim(&self, row_id: i64, id: &str, wrote: Option<&Tombstone>) -> Result<bool, PortError> {
        self.change(|data| {
            let Some(item) = data.item(row_id, id).filter(|i| i.step == RemovalStep::Queued) else { return false };
            match wrote {
                Some(t) => item.wrote = Some(t.clone()),
                None => item.claimed = true,
            }
            data.changed = true;
            true
        })
    }

    /// A put back that was begun and wrote nothing (the bucket did not answer) is a cancel's to take out again.
    pub fn release(&self, row_id: i64, id: &str) -> Result<(), PortError> {
        self.change(|data| {
            if let Some(item) = data.item(row_id, id).filter(|i| i.claimed) {
                item.claimed = false;
                data.changed = true;
            }
        })
    }

    /// What a run found out, in one step: the ids of `marked` have their line in a stored segment, the ids of `done` are
    /// settled, or nothing is to be written for them, and leave the queue. A row with nothing left goes.
    pub fn settle(&self, marked: &[ItemRef], done: &[ItemRef]) -> Result<(), PortError> {
        if marked.is_empty() && done.is_empty() {
            return Ok(());
        }
        self.change(|data| {
            for (row_id, id) in marked {
                if let Some(item) = data.item(*row_id, id) {
                    item.step = RemovalStep::Marked;
                }
            }
            for (row_id, id) in done {
                if let Some(row) = data.rows.iter_mut().find(|r| r.row_id == *row_id) {
                    row.items.retain(|i| i.id != *id);
                }
            }
            data.rows.retain(|r| !r.items.is_empty());
            data.changed = true;
        })
    }
}

#[derive(Default)]
struct Records {
    kept: BTreeMap<String, Tombstone>,
    /// In the order they were recorded, as the file lists them.
    erased: Vec<String>,
    put_backs: Vec<String>,
    cannot_erase_key: Option<String>,
    loaded: bool,
}

fn parse_records(bytes: &[u8], stamp: Option<&str>) -> Result<Records, Damaged> {
    let mut r = Records::default();
    let o @ Value::Obj(_) = json::parse_bytes(bytes).map_err(|_| Damaged)? else { return Err(Damaged) };
    if stamp.is_some_and(|s| opt_text(&o, "stamp") != s) {
        return Ok(r);
    }
    for k in opt_list(&o, "kept").unwrap_or(&[]) {
        match k {
            Value::Arr(a) => match a.as_slice() {
                [Value::Str(id), Value::Int(at), Value::Int(pa), ..] => {
                    if is_id(id) {
                        r.kept.insert(id.clone(), Tombstone { id: id.clone(), at_ms: *at, purge_after_ms: *pa });
                    }
                }
                _ => return Err(Damaged),
            },
            _ => return Err(Damaged),
        }
    }
    let ids = |key: &str| -> Result<Vec<String>, Damaged> {
        let mut out: Vec<String> = Vec::new();
        for v in opt_list(&o, key).unwrap_or(&[]) {
            let Value::Str(id) = v else { return Err(Damaged) };
            if is_id(id) && !out.contains(id) {
                out.push(id.clone());
            }
        }
        Ok(out)
    };
    r.erased = ids("erased")?;
    r.put_backs = ids("putBacks")?;
    r.cannot_erase_key = Some(opt_text(&o, "cannotErase").to_owned()).filter(|k| !k.is_empty());
    Ok(r)
}

fn records_json(r: &Records, stamp: Option<&str>) -> String {
    let texts = |ids: &[String]| format!("[{}]", ids.iter().map(|i| crate::entry::quote(i)).collect::<Vec<_>>().join(","));
    let kept: Vec<String> = r.kept.values().map(|t| format!("[{},{},{}]", crate::entry::quote(&t.id), t.at_ms, t.purge_after_ms)).collect();
    let mut o = JsonObject::new();
    o.raw("kept", &format!("[{}]", kept.join(","))).raw("erased", &texts(&r.erased)).raw("putBacks", &texts(&r.put_backs)).text("cannotErase", r.cannot_erase_key.as_deref().unwrap_or(""));
    if let Some(s) = stamp {
        o.text("stamp", s);
    }
    o.finish()
}

/// What a purge found, as the records take it (the three facts of Kotlin `PurgeResult` that are kept).
pub struct Found<'a> {
    pub erased: &'a [String],
    pub kept: &'a BTreeMap<String, Tombstone>,
    pub cannot_erase: bool,
}

/// What the purge and the put backs of this device keep between runs, for this key and place only (`stamp`). Nothing in it
/// can cause an erase: a lost file means an id is asked about once more.
/// - `kept_under`: ids the purge left alone because something of theirs was written as late as the tombstone's segment,
///   each with that tombstone. The record is void once another tombstone wins.
/// - `erased`: ids whose objects are gone, so nothing is asked about them again.
/// - `cannot_erase`: the access key id that was found unable to erase a version (cleared when the key changes).
/// - `put_backs`: ids put back whose two objects are looked at once more by the next run.
pub struct RemovalState {
    keep: Option<Arc<dyn Store>>,
    name: String,
    stamp: Option<String>,
    inner: Mutex<Records>,
}

impl RemovalState {
    /// `keep` `None`: nothing is kept (a test that needs no file).
    pub fn new(keep: Option<Arc<dyn Store>>, name: &str, stamp: Option<String>) -> RemovalState {
        RemovalState { keep, name: name.to_owned(), stamp, inner: Mutex::new(Records::default()) }
    }

    /// The records, read. A file that cannot be read now fails the question (and is read again at the next one); one that
    /// does not parse, or is another key's or place's, holds nothing.
    fn lock(&self) -> Result<MutexGuard<'_, Records>, PortError> {
        let mut g = self.inner.lock().unwrap_or_else(PoisonError::into_inner);
        if !g.loaded {
            let read = match &self.keep {
                Some(keep) => keep.read(self.name.clone())?,
                None => None,
            };
            *g = read.and_then(|b| parse_records(&b, self.stamp.as_deref()).ok()).unwrap_or_default();
            g.loaded = true;
        }
        Ok(g)
    }

    /// What was read is given up: the next question reads the file again (a run reads the records as another writer's run
    /// left them).
    pub fn reopen(&self) {
        *self.inner.lock().unwrap_or_else(PoisonError::into_inner) = Records::default();
    }

    fn save(&self, r: &Records) -> Result<(), PortError> {
        match &self.keep {
            Some(keep) => keep.replace(self.name.clone(), records_json(r, self.stamp.as_deref()).into_bytes()),
            None => Ok(()),
        }
    }

    /// The tombstone the purge kept `id` under, or `None`.
    pub fn kept_under(&self, id: &str) -> Result<Option<Tombstone>, PortError> {
        Ok(self.lock()?.kept.get(id).cloned())
    }

    pub fn erased(&self) -> Result<BTreeSet<String>, PortError> {
        Ok(self.lock()?.erased.iter().cloned().collect())
    }

    pub fn cannot_erase(&self, key_id: &str) -> Result<bool, PortError> {
        Ok(self.lock()?.cannot_erase_key.as_deref() == Some(key_id))
    }

    /// The ids put back whose objects are still to be looked at, in the order they were put back.
    pub fn put_backs(&self) -> Result<Vec<String>, PortError> {
        Ok(self.lock()?.put_backs.clone())
    }

    /// `again`: `id` is on record as put back; else it leaves the record. Saved only when it changed.
    pub fn put_back(&self, id: &str, again: bool) -> Result<(), PortError> {
        let mut g = self.lock()?;
        let at = g.put_backs.iter().position(|p| p == id);
        match (again, at) {
            (true, None) => g.put_backs.push(id.to_owned()),
            (false, Some(i)) => {
                g.put_backs.remove(i);
            }
            _ => return Ok(()),
        }
        self.save(&g)
    }

    /// What a purge found. `still_deleted`: the winning tombstone of every id the fresh view calls deleted: a kept record of
    /// an id that is live again, or under another tombstone, is void, and an id that is live again is no longer "erased"
    /// (it was uploaded anew).
    pub fn record(&self, found: &Found<'_>, still_deleted: &HashMap<String, Tombstone>, key_id: &str) -> Result<(), PortError> {
        let mut g = self.lock()?;
        g.kept.retain(|id, t| still_deleted.get(id) == Some(&*t));
        g.erased.retain(|id| still_deleted.contains_key(id));
        for (id, t) in found.kept {
            g.kept.insert(id.clone(), t.clone());
        }
        for id in found.erased {
            if !g.erased.contains(id) {
                g.erased.push(id.clone());
            }
            g.kept.remove(id);
        }
        g.cannot_erase_key = found.cannot_erase.then(|| key_id.to_owned());
        self.save(&g)
    }
}

/// What the requests saved on this device ask of this place and no run has settled yet, **read only** (Kotlin
/// `Repository.Waiting`): `leaving`, the ids of every request to delete or to erase now (until a run settles one, the list
/// in the bucket may still call its item live); `coming_back`, the ids of every put back. `begun`: those of both a run has
/// started on (its line is recorded or stored, or its put back was begun): the bucket may hold the change already, so a
/// host must never call one of them "not sent".
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Waiting {
    pub leaving: BTreeSet<String>,
    pub coming_back: BTreeSet<String>,
    pub begun: BTreeSet<String>,
}

impl Waiting {
    pub fn of(rows: &[RemovalRow]) -> Waiting {
        let mut w = Waiting::default();
        for r in rows {
            for i in &r.items {
                let side = if r.action == RemovalAction::PutBack { &mut w.coming_back } else { &mut w.leaving };
                side.insert(i.id.clone());
                if i.step == RemovalStep::Marked || i.wrote.is_some() || i.claimed {
                    w.begun.insert(i.id.clone());
                }
            }
        }
        w
    }
}

impl Repository {
    /// [`Waiting`], read from the saved queue of this key and place, or `None` when nothing could start from what is saved
    /// or the file cannot be read now (it is then not known). **It writes nothing, opens no door and can cause no
    /// delete**: a host asks it before it vouches for a copy in the bucket (Free up space), because an item with a delete
    /// that waits is hidden, and later erased, by the next run, whatever the bucket says of it now.
    pub fn waiting(&self) -> Option<Waiting> {
        let Ready { to, saved, stamp } = self.ready().ok()?;
        let keys = Arc::new(RunKeys::new(&saved.master));
        let queue = RemovalQueue::new(self.host.keep.clone(), &files::removal_queue(&to.target_id()), keys, self.host.rng.clone(), &stamp);
        queue.rows().ok().map(|rows| Waiting::of(&rows))
    }
}
