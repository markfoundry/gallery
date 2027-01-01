//! Kotlin `ThumbStore` and `ThumbSource`: the library's thumbnails (design section 3.2). `t/<id>` is fetched only for a tile on
//! screen, opened **in memory only** with this phone's key, and only then kept **sealed, byte for byte as fetched**, in
//! `Host.cache` under `cloud-thumbs/<stamp>/<id>`, so a later visit (an offline one too) opens it without a request. Trimmed to
//! the cap the least recently used first and those **taken in the last 7 days last** (`recent` beside them keeps their dates
//! for a later process). Nothing new is kept under `MIN_FREE_BYTES` free. One that does not open (or is too big to be ours) is
//! `Damaged` and never kept; a 404 is `None` for the rest of the visit. At most `LANES` requests at once (`METERED_LANES` on
//! mobile data). Not ported: `onPhone` (S5's phone copies). The eviction order duplicates Kotlin `CachePolicy.thumbsToEvict`,
//! which S2 ports in `setup::caches`; one of the two should call the other once both land.

use crate::cancel::Cancel;
use crate::error::{CloudError, CloudWhy, OpenWhy};
use crate::library::reader::{reason_of, CloudReader, OpenFail};
use crate::library::rows::parse_id;
use crate::ports::{Clock, Link, Log, Store};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Condvar, Mutex, MutexGuard, PoisonError};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ThumbResult {
    /// The JPEG bytes, opened in memory (never written to disk in this form).
    Jpeg(Vec<u8>),
    /// The bucket has none for it (404): the placeholder, for the rest of this visit.
    None,
    /// It does not pass its check, or is too big to be one: the placeholder with the "!" mark. Not saved.
    Damaged,
    Unavailable { why: OpenWhy, refused: Option<CloudWhy> },
}

impl ThumbResult {
    fn unavailable(why: OpenWhy) -> ThumbResult {
        ThumbResult::Unavailable { why, refused: None }
    }
}

/// The folder of `Host.cache` that holds the kept thumbnails.
pub const DIR: &str = "cloud-thumbs";
/// About 8,000 thumbnails of about 30 KB (decimal, as Android counts it).
pub const CAP_BYTES: u64 = 256_000_000;
/// A trim leaves this much of the cap.
pub const TRIM_TO_PERCENT: u64 = 90;
/// A sealed thumbnail larger than this is not one of ours: damage, and the rest is not read.
pub const MAX_SEALED: u64 = 256 * 1024;
pub const MIN_FREE_BYTES: u64 = 1 << 30;
pub const LANES: usize = 4;
pub const METERED_LANES: usize = 2;
/// Beside the copies: the dates taken of those of the last week.
pub const RECENT: &str = "recent";
const MAX_RECENT: usize = 1 << 20;
const DAY_MS: i64 = 86_400_000;
/// A photo taken this recently is "of the last week" (Kotlin `CachePolicy.RECENT_MS`).
const RECENT_MS: i64 = 7 * DAY_MS;
const TAG: &str = "ThumbStore";

/// The date taken of an id when the list is at hand; `None`: not known now (it counts as not of the last week).
pub type TakenOf = Arc<dyn Fn(&str) -> Option<i64> + Send + Sync>;

fn is_recent(taken_ms: i64, now_ms: i64) -> bool {
    taken_ms > 0 && now_ms - taken_ms < RECENT_MS
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// What a trim knows of one kept copy (Kotlin `CachePolicy.Kept`).
struct Kept {
    id: String,
    taken_ms: i64,
    last_access_ms: i64,
    bytes: u64,
}

/// The copies a trim removes so at most `goal` bytes stay: the least recently used first, those of the last week last.
fn thumbs_to_evict(mut kept: Vec<Kept>, goal: u64, now_ms: i64) -> Vec<String> {
    let mut total: u64 = kept.iter().map(|k| k.bytes).sum();
    kept.sort_by_key(|k| (is_recent(k.taken_ms, now_ms), k.last_access_ms));
    let mut out = Vec::new();
    for k in kept {
        if total <= goal {
            break;
        }
        total -= k.bytes;
        out.push(k.id);
    }
    out
}

/// A counting semaphore: the lanes requests go in by.
struct Lanes {
    free: Mutex<usize>,
    freed: Condvar,
}

struct Lane<'a>(&'a Lanes);

impl Lanes {
    fn new(n: usize) -> Lanes {
        Lanes { free: Mutex::new(n), freed: Condvar::new() }
    }

    fn take(&self) -> Lane<'_> {
        let mut free = lock(&self.free);
        while *free == 0 {
            free = self.freed.wait(free).unwrap_or_else(PoisonError::into_inner);
        }
        *free -= 1;
        Lane(self)
    }
}

impl Drop for Lane<'_> {
    fn drop(&mut self) {
        *lock(&self.0.free) += 1;
        self.0.freed.notify_one();
    }
}

pub struct ThumbStore {
    reader: Arc<CloudReader>,
    cache: Arc<dyn Store>,
    cap: u64,
    clock: Arc<dyn Clock>,
    taken_of: TakenOf,
    log: Arc<dyn Log>,
    /// `cloud-thumbs/<stamp>/`: another key or place is another folder, removed at first use.
    dir: String,
    none: Mutex<HashSet<String>>,
    lanes: Lanes,
    metered_lanes: Lanes,
    /// What the copies weigh; `None` until the first use counted them.
    kept: Mutex<Option<u64>>,
    /// Kept copies of the last week, with their date taken (what `recent` holds).
    recent: Mutex<HashMap<String, i64>>,
    trimming: Mutex<()>,
}

impl ThumbStore {
    pub fn new(reader: Arc<CloudReader>, cache: Arc<dyn Store>, clock: Arc<dyn Clock>, log: Arc<dyn Log>) -> ThumbStore {
        let dir = format!("{DIR}/{}/", reader.stamp);
        ThumbStore {
            reader,
            cache,
            cap: CAP_BYTES,
            clock,
            taken_of: Arc::new(|_| None),
            log,
            dir,
            none: Mutex::new(HashSet::new()),
            lanes: Lanes::new(LANES),
            metered_lanes: Lanes::new(METERED_LANES),
            kept: Mutex::new(None),
            recent: Mutex::new(HashMap::new()),
            trimming: Mutex::new(()),
        }
    }

    pub fn with_cap(mut self, cap: u64) -> ThumbStore {
        self.cap = cap;
        self
    }

    pub fn with_taken(mut self, taken_of: TakenOf) -> ThumbStore {
        self.taken_of = taken_of;
        self
    }

    /// Call only for a row whose `has_thumb` is true. A private row is the caller's to blur.
    pub fn jpeg(&self, id: &str, allow_metered: bool) -> ThumbResult {
        self.jpeg_until(id, allow_metered, &Cancel::new())
    }

    /// `jpeg` for a tile that can scroll away: once `cancel` fired, a call that waited for a lane asks the bucket for nothing
    /// (Kotlin's cancellable permit).
    pub fn jpeg_until(&self, id: &str, allow_metered: bool, cancel: &Cancel) -> ThumbResult {
        // An id is a file name here: only an id's own form is ever used as one (or sent).
        let Some(raw) = parse_id(id) else { return ThumbResult::None };
        if self.reader.closed() {
            return ThumbResult::unavailable(OpenWhy::Closed);
        }
        self.prepare();
        if let Some(r) = self.saved(id, &raw) {
            return r;
        }
        if lock(&self.none).contains(id) {
            return ThumbResult::None;
        }
        if let Some(why) = self.reader.gate(allow_metered) {
            return ThumbResult::unavailable(why);
        }
        let metered = self.reader.link() == Link::Metered;
        let _lane = self.lanes.take();
        let _metered = metered.then(|| self.metered_lanes.take());
        if cancel.is_cancelled() {
            return ThumbResult::unavailable(OpenWhy::Closed);
        }
        self.fetch(id, &raw)
    }

    fn name(&self, id: &str) -> String {
        format!("{}{id}", self.dir)
    }

    /// The kept copy of `id`, opened; `None` when there is none (or it did not open, and is removed so the bucket is asked again).
    fn saved(&self, id: &str, raw: &[u8; 32]) -> Option<ThumbResult> {
        let sealed = self.cache.read(self.name(id)).ok().flatten()?;
        if sealed.len() as u64 > MAX_SEALED {
            return None;
        }
        match self.reader.open_small(gcb_core::format::KIND_THUMB, raw, &sealed) {
            Ok(plain) => {
                let _ = self.cache.touch(self.name(id));
                self.note_date(id);
                Some(ThumbResult::Jpeg(plain))
            }
            Err(OpenFail::Damaged) => {
                // Changed on the phone, or not this key's: asked of the bucket again.
                self.forget(id);
                None
            }
            Err(OpenFail::Closed) => Some(ThumbResult::unavailable(OpenWhy::Closed)),
        }
    }

    fn fetch(&self, id: &str, raw: &[u8; 32]) -> ThumbResult {
        // The repository check once a session, inside the lane: a bucket that does not answer it holds a lane's worth of tiles.
        if let Some((why, refused)) = self.reader.check_refusal() {
            return ThumbResult::Unavailable { why, refused };
        }
        let sealed = match self.reader.reads().get_limited(&format!("t/{id}"), MAX_SEALED) {
            Ok(Some(s)) => s,
            Ok(None) => {
                lock(&self.none).insert(id.to_owned());
                return ThumbResult::None;
            }
            Err(CloudError::TooLarge) if !self.reader.closed() => return ThumbResult::Damaged,
            Err(e) => {
                let (why, refused) = reason_of(&e, self.reader.closed());
                return ThumbResult::Unavailable { why, refused };
            }
        };
        match self.reader.open_small(gcb_core::format::KIND_THUMB, raw, &sealed) {
            Ok(plain) => {
                self.keep(id, sealed);
                ThumbResult::Jpeg(plain)
            }
            Err(_) if self.reader.closed() => ThumbResult::unavailable(OpenWhy::Closed),
            Err(OpenFail::Damaged) => ThumbResult::Damaged,
            Err(OpenFail::Closed) => ThumbResult::unavailable(OpenWhy::Closed),
        }
    }

    fn size_of(&self, name: &str) -> u64 {
        self.cache.list(name.to_owned()).ok().and_then(|l| l.into_iter().find(|e| e.name == name)).map_or(0, |e| e.size)
    }

    /// Keeps `sealed` (as fetched) for `id` when there is room, then trims to the cap. A copy that cannot be kept is no failure.
    fn keep(&self, id: &str, sealed: Vec<u8>) {
        if self.cache.free_bytes() < MIN_FREE_BYTES {
            return;
        }
        let name = self.name(id);
        let before = self.size_of(&name);
        let size = sealed.len() as u64;
        if self.cache.replace(name, sealed).is_err() {
            return;
        }
        self.note_date(id);
        let over = {
            let mut kept = lock(&self.kept);
            let total = (kept.unwrap_or(0) + size).saturating_sub(before);
            *kept = Some(total);
            total > self.cap
        };
        if over {
            self.trim();
        }
    }

    /// The kept copies: an id's own name, not the dates file.
    fn copies(&self) -> Vec<crate::ports::StoreEntry> {
        let dir = self.dir.clone();
        self.cache.list(dir.clone()).unwrap_or_default().into_iter().filter(|e| e.name.strip_prefix(&dir).is_some_and(|n| parse_id(n).is_some())).collect()
    }

    /// Removes copies, the least recently used first and those of the last week last, until they weigh `TRIM_TO_PERCENT` of
    /// the cap, so the copies that come next do not trim again one by one.
    fn trim(&self) {
        let _one = lock(&self.trimming);
        let files = self.copies();
        let now = self.clock.now_ms();
        let recent = lock(&self.recent).clone();
        let seen: Vec<Kept> = files
            .iter()
            .map(|f| {
                let id = f.name[self.dir.len()..].to_owned();
                let taken_ms = recent.get(&id).copied().or_else(|| (self.taken_of)(&id)).unwrap_or(0);
                Kept { id, taken_ms, last_access_ms: f.modified_ms, bytes: f.size }
            })
            .collect();
        let mut total: u64 = seen.iter().map(|k| k.bytes).sum();
        let bytes: HashMap<String, u64> = seen.iter().map(|k| (k.id.clone(), k.bytes)).collect();
        let mut gone = HashSet::new();
        for id in thumbs_to_evict(seen, self.cap * TRIM_TO_PERCENT / 100, now) {
            if self.cache.delete(self.name(&id)).is_ok() {
                total -= bytes[&id];
                gone.insert(id);
            }
        }
        *lock(&self.kept) = Some(total);
        // Dates of copies that went, or that are of the last week no more.
        let changed = {
            let mut recent = lock(&self.recent);
            let before = recent.len();
            let names: HashSet<String> = files.iter().map(|f| f.name[self.dir.len()..].to_owned()).filter(|n| !gone.contains(n)).collect();
            recent.retain(|id, taken| names.contains(id) && is_recent(*taken, now));
            recent.len() != before
        };
        if changed {
            self.save_recent();
        }
    }

    /// A copy of `id` taken in the last week (when the list says so now) keeps its date beside it.
    fn note_date(&self, id: &str) {
        let Some(taken) = (self.taken_of)(id) else { return };
        if is_recent(taken, self.clock.now_ms()) && lock(&self.recent).insert(id.to_owned(), taken) != Some(taken) {
            self.save_recent();
        }
    }

    /// The kept copy of `id` goes (the item was deleted from the backup and its hold is over). A name that is no id is
    /// never joined to the folder.
    pub fn forget_id(&self, id: &str) {
        if gcb_core::index::is_id(id) && matches!(self.cache.read_range(self.name(id), 0, 1), Ok(Some(_))) {
            self.forget(id);
        }
    }

    fn forget(&self, id: &str) {
        let name = self.name(id);
        let n = self.size_of(&name);
        if self.cache.delete(name).is_ok()
            && let Some(k) = lock(&self.kept).as_mut()
        {
            *k = k.saturating_sub(n);
        }
        if lock(&self.recent).remove(id).is_some() {
            self.save_recent();
        }
    }

    /// `recent`: one line per copy of the last week, its id and date taken (ids and numbers only).
    fn save_recent(&self) {
        let mut lines: Vec<String> = lock(&self.recent).iter().map(|(id, t)| format!("{id} {t}\n")).collect();
        lines.sort();
        // Without it, a later process takes those copies for old ones: they may go sooner, never a wrong picture.
        let _ = self.cache.replace(format!("{}{RECENT}", self.dir), lines.concat().into_bytes());
    }

    fn load_recent(&self) {
        let Some(bytes) = self.cache.read(format!("{}{RECENT}", self.dir)).ok().flatten().filter(|b| b.len() <= MAX_RECENT) else { return };
        let text = String::from_utf8_lossy(&bytes);
        let mut recent = lock(&self.recent);
        for line in text.lines() {
            if let Some((id, t)) = line.split_once(' ')
                && parse_id(id).is_some()
                && let Ok(t) = t.parse::<i64>()
            {
                recent.insert(id.to_owned(), t);
            }
        }
    }

    /// At first use: the folders of other stamps go (another key or place), and what this one holds is counted.
    fn prepare(&self) {
        let over = {
            let mut kept = lock(&self.kept);
            if kept.is_some() {
                return;
            }
            for e in self.cache.list(format!("{DIR}/")).unwrap_or_default() {
                if !e.name.starts_with(&self.dir) {
                    let _ = self.cache.delete(e.name);
                }
            }
            self.load_recent();
            let files = self.copies();
            let total: u64 = files.iter().map(|f| f.size).sum();
            *kept = Some(total);
            self.log.d(TAG.to_owned(), format!("prepare: {} kept", files.len()));
            total > self.cap
        };
        if over {
            self.trim();
        }
    }

    /// "Clear saved copies": every kept thumbnail of every stamp.
    pub fn clear(&self) {
        for e in self.cache.list(format!("{DIR}/")).unwrap_or_default() {
            let _ = self.cache.delete(e.name);
        }
        lock(&self.none).clear();
        lock(&self.recent).clear();
        *lock(&self.kept) = None;
    }
}
