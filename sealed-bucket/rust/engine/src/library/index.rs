//! Kotlin `LibraryIndex`: the list of the bucket for the library screen (design section 3.1, steps 2 to 7). The index segments
//! are listed (one request per 1,000 names), the ones this phone does not hold yet fetched `LANES` at a time and kept sealed in
//! the `SegmentCache`, then every segment opened and merged by the rules of version 1 (`merge`) into `LibraryRows` and a
//! `LibraryHealth`. **A second visit is the listing pages plus the segments that are new**; offline, the saved list is merged
//! from the saved copies alone. Names and folders are not in the rows: `entry` reads them from the saved segment when asked.
//!
//! **The list is then set beside the bucket's own objects** (`check_objects`, after a visit, never before its rows are out):
//! a file whose object is in the bucket and whose entry is in no segment (a run that was killed before it stored one, a
//! segment that is gone) is shown from the object's own record, and the list is called complete only once every object has
//! been compared.
//!
//! It never writes to the bucket and never writes a decrypted byte to the phone.

use crate::backup::content_ids::{Builder, ContentIds};
use crate::entry::CloudEntry;
use crate::error::{CloudError, CloudWhy, OpenWhy};
use crate::library::chunks::{self, ChunkError, HEAD};
use crate::library::merge::{self, Built, IndexStats, UNLISTED};
use crate::library::reader::{reason_of, CloudReader, OpenFail, RepoCheck};
use crate::library::rows::{parse_id, LibraryHealth, LibraryRows, Marks, ObjectsCheck, Where};
use crate::library::segments::{self, Manifest, SegmentCache, MAX_SEGMENT};
use crate::ports::{Clock, Log};
use gcb_core::format::{object_length, plain_length, KIND_INDEX, KIND_ORIGINAL};
use gcb_core::index::{parse_line, parse_segment, Entry, Line, Tombstone};
use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, PoisonError, RwLock};

const TAG: &str = "LibraryIndex";
/// Segments fetched at the same time.
pub const LANES: usize = 4;
/// Parsed segments kept for name look-ups.
pub const PARSED_SEGMENTS: usize = 4;
const X: &str = "x/";
const O: &str = "o/";
const LIST_PAGE: u32 = 1000;
/// About what one listing page of `LIST_PAGE` objects weighs on the wire.
const LIST_PAGE_BYTES: u64 = 300_000;
/// Unnamed objects whose names one look keeps (their records are read, `MAX_HEADS` a look); more are only counted.
pub const MAX_UNLISTED: usize = 20_000;
/// Records of unnamed objects read from the bucket in one look: 2,000 small ranged reads (about 4 MB).
pub const MAX_HEADS: usize = 2_000;
/// Pages of `o/` read at most (a million objects): a listing that goes on past it is not read to its end, and the look is
/// not whole.
pub const MAX_OBJECT_PAGES: u32 = 1_000;
/// The most segments a list is read with (a run a day for ten years is about 3,700).
pub const MAX_SEGMENTS: usize = 10_000;
/// Objects listed at most (segments and strays).
pub const MAX_LISTED: usize = 2 * MAX_SEGMENTS;
/// Listing pages read at most: only a listing that never ends gets here.
pub const MAX_LIST_PAGES: u32 = 1_000;
/// A continuation token longer than this is not one.
pub const MAX_TOKEN: usize = 1024;
/// Segments a full phone could not save, kept in memory for one visit at most.
pub const IN_MEMORY_MAX: u64 = 64 * 1024 * 1024;
const PARTIAL_FROM: u32 = 4;

/// The list as saved on this phone, with the time it was last checked against the bucket.
#[derive(Debug, Clone)]
pub struct Saved {
    pub rows: LibraryRows,
    pub health: LibraryHealth,
    pub saved_at_ms: i64,
}

/// How a visit ended (Kotlin `LibraryIndex.Visit`).
#[derive(Debug, Clone)]
pub enum Visit {
    /// The list of the bucket, checked now.
    Done { rows: LibraryRows, health: LibraryHealth, saved_at_ms: i64, stats: IndexStats },
    /// No network: the saved list, when there is one. Nothing was asked of the bucket.
    Offline(Option<Saved>),
    /// On mobile data and not allowed: nothing was asked. `estimate_bytes` is about what the visit weighs: what is saved of
    /// the list, and the listing of the bucket's objects for a list of that many files (0 when nothing is saved).
    NeedsMetered { estimate_bytes: u64, saved: Option<Saved> },
    /// The bucket cannot be used for `why`: no list.
    Refused(CloudWhy),
    /// The bucket did not answer after the client's tries: what is saved, when there is any.
    Unreachable(Option<Saved>),
    /// The screen was left, or Stop was pressed.
    Closed,
}

/// Why an entry cannot be told now (Kotlin's `IOException`s of `entryOrThrow`): nothing is decided on it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum EntryError {
    /// No list of the bucket was read.
    NoList,
    /// A part of the list that holds it cannot be read now.
    Unreadable,
    Closed,
}

/// How `check_objects` ended (Kotlin `LibraryIndex.Checked`): the rows (with the files it found, when it found any) and
/// what the list can say now.
#[derive(Debug, Clone)]
pub struct Checked {
    pub rows: LibraryRows,
    pub health: LibraryHealth,
    pub saved_at_ms: i64,
}

type Parsed = Arc<HashMap<String, Vec<Entry>>>;
type Memory = Arc<RwLock<HashMap<String, Vec<u8>>>>;

/// The rows last handed out and the segments that could not be kept on the phone (read from memory): what `entry` reads from.
struct Snapshot {
    rows: LibraryRows,
    memory: Memory,
    /// The entries no segment holds (`merge::UNLISTED`), by id.
    extra: Parsed,
    /// The last few segments parsed for a name, most recent last.
    parsed: Mutex<VecDeque<(u32, Parsed)>>,
}

impl Snapshot {
    fn new(rows: LibraryRows, memory: Memory) -> Arc<Snapshot> {
        Snapshot::with_extra(rows, memory, Arc::default())
    }

    fn with_extra(rows: LibraryRows, memory: Memory, extra: Parsed) -> Arc<Snapshot> {
        Arc::new(Snapshot { rows, memory, extra, parsed: Mutex::new(VecDeque::new()) })
    }
}

/// What the last whole read of the list was made of (Kotlin `Listed`): what `check_objects` sets beside the bucket's
/// objects, and merges again with what it finds.
struct Listed {
    names: Vec<String>,
    sizes: HashMap<String, u64>,
    memory: Memory,
    strays: u32,
    cut: bool,
    key_object_missing: bool,
    built: Built,
    deleted: Arc<HashMap<String, Tombstone>>,
    saved_at_ms: i64,
}

enum Halt {
    Gate(OpenWhy),
    Failed(CloudError),
    Closed,
}

/// Reports a count only when it is higher than the last one reported (lanes finish in any order).
struct Climbing<'a> {
    last: Mutex<u32>,
    report: &'a (dyn Fn(u32) + Sync),
}

impl Climbing<'_> {
    fn to(&self, n: u32) {
        let mut last = self.last.lock().unwrap_or_else(PoisonError::into_inner);
        if n > *last {
            *last = n;
            (self.report)(n);
        }
    }
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

pub struct LibraryIndex {
    reader: Arc<CloudReader>,
    cache: Arc<SegmentCache>,
    marks: Marks,
    clock: Arc<dyn Clock>,
    in_memory_max: u64,
    /// Records of unnamed objects read from the bucket in one `check_objects` at most; the rest are counted as not shown,
    /// and the next one goes on.
    heads_at_most: usize,
    log: Arc<dyn Log>,
    current: Mutex<Option<Arc<Snapshot>>>,
    /// The last whole read of the list; `None` before one.
    listed: Mutex<Option<Arc<Listed>>>,
    /// The bytes the last visit asked the bucket for.
    fetched: AtomicU64,
    /// Segments opened and parsed for a name since this index was made (tests).
    segments_parsed: AtomicU32,
    /// Bumped by `stop_read`: a visit that started before it ends at its next look (Kotlin's `cancelAndJoin`).
    stops: AtomicU64,
}

impl LibraryIndex {
    pub fn new(reader: Arc<CloudReader>, cache: Arc<SegmentCache>, marks: Marks, clock: Arc<dyn Clock>, log: Arc<dyn Log>) -> LibraryIndex {
        LibraryIndex::with_memory(reader, cache, marks, clock, log, IN_MEMORY_MAX)
    }

    pub fn with_memory(reader: Arc<CloudReader>, cache: Arc<SegmentCache>, marks: Marks, clock: Arc<dyn Clock>, log: Arc<dyn Log>, in_memory_max: u64) -> LibraryIndex {
        LibraryIndex {
            reader,
            cache,
            marks,
            clock,
            in_memory_max,
            heads_at_most: MAX_HEADS,
            log,
            current: Mutex::new(None),
            listed: Mutex::new(None),
            fetched: AtomicU64::new(0),
            segments_parsed: AtomicU32::new(0),
            stops: AtomicU64::new(0),
        }
    }

    /// This index reading at most `n` records of unnamed objects a look (tests; the package's own reads `MAX_HEADS`).
    pub fn with_heads_at_most(mut self, n: usize) -> LibraryIndex {
        self.heads_at_most = n;
        self
    }

    pub fn reader(&self) -> &Arc<CloudReader> {
        &self.reader
    }

    pub fn segments_parsed(&self) -> u32 {
        self.segments_parsed.load(Ordering::SeqCst)
    }

    /// The saved list, merged from the saved copies without any request; `None` when no visit ever completed here.
    pub fn saved(&self) -> Option<Saved> {
        self.saved_list()
    }

    /// Reads the list of the bucket now. `progress` gets (parts saved, parts listed) as segments arrive, never going down;
    /// `partial` gets the rows of what has arrived so far at growing intervals. Both are called on a lane's thread. A close
    /// of the reader stops it before the next request; the segments already fetched stay saved.
    pub fn visit(&self, allow_metered: bool, progress: &(dyn Fn(u32, u32) + Sync), partial: Option<&(dyn Fn(LibraryRows) + Sync)>) -> Visit {
        let started = self.stops.load(Ordering::SeqCst);
        let halted = || self.reader.closed() || self.stops.load(Ordering::SeqCst) != started;
        if let Some(why) = self.reader.gate(allow_metered) {
            return self.stopped(why);
        }
        let key_object_missing = match self.reader.check() {
            RepoCheck::Ok { key_object_missing } => key_object_missing,
            RepoCheck::Refused(why) => return Visit::Refused(why),
            RepoCheck::Unreachable => return Visit::Unreachable(self.saved_list()),
            RepoCheck::Closed => return Visit::Closed,
        };
        let (names, strays, cut) = match self.list() {
            Ok(l) => l,
            Err(e) => return self.failed(&e),
        };
        let sizes: HashMap<String, u64> = names.iter().cloned().collect();
        // A body that came bigger than a segment can be is not asked for again while the bucket lists it with that size.
        let too_big_before: BTreeMap<String, u64> =
            self.cache.manifest().map(|m| m.too_big).unwrap_or_default().into_iter().filter(|(n, s)| sizes.get(n) == Some(s)).collect();
        let mut seen = HashSet::new();
        let distinct: Vec<(String, u64)> = names.iter().filter(|(n, _)| seen.insert(n.clone())).cloned().collect();
        // A segment over the cap, or of a size no sealed segment has, is not ours and is not fetched: it is unreadable.
        // The saved copies come from one listing of the folder, not one a name.
        let saved_now = self.cache.saved_sizes();
        let todo: VecDeque<(String, u64)> = distinct
            .iter()
            .filter(|(n, s)| *s <= MAX_SEGMENT && plain_length(KIND_INDEX, *s).is_ok() && too_big_before.get(n) != Some(s) && saved_now.get(n) != Some(s))
            .cloned()
            .collect();
        let total = distinct.len() as u32;
        let fetched = todo.len();
        self.fetched.store(todo.iter().map(|(_, s)| *s).sum(), Ordering::SeqCst);
        let done = AtomicU32::new(total - todo.len() as u32);
        progress(done.load(Ordering::SeqCst), total);
        let report = |n: u32| progress(n, total);
        let climbing = Climbing { last: Mutex::new(done.load(Ordering::SeqCst)), report: &report };

        let queue = Mutex::new(todo);
        let memory: Memory = Arc::default();
        let in_memory = AtomicU64::new(0);
        let too_big: Mutex<BTreeMap<String, u64>> = Mutex::default();
        let halt: Mutex<Option<Halt>> = Mutex::new(None);
        let building = AtomicBool::new(false);
        let next_partial = AtomicU32::new(PARTIAL_FROM.max(done.load(Ordering::SeqCst) * 3 / 2 + 1));
        let stop = |h: Halt| {
            let mut slot = lock(&halt);
            if slot.is_none() {
                *slot = Some(h);
            }
        };
        std::thread::scope(|scope| {
            for _ in 0..LANES {
                scope.spawn(|| {
                    while lock(&halt).is_none() {
                        let Some((name, size)) = lock(&queue).pop_front() else { break };
                        if halted() {
                            return stop(Halt::Closed);
                        }
                        if let Some(why) = self.reader.gate(allow_metered) {
                            return stop(Halt::Gate(why));
                        }
                        if let Err(e) = self.fetch(&name, size, &memory, &in_memory, &too_big) {
                            return stop(Halt::Failed(e));
                        }
                        let d = done.fetch_add(1, Ordering::SeqCst) + 1;
                        climbing.to(d);
                        // The rows of what has arrived, when it has grown by half since the last time.
                        let Some(partial) = partial else { continue };
                        if d < total && d >= next_partial.load(Ordering::SeqCst) && building.compare_exchange(false, true, Ordering::SeqCst, Ordering::SeqCst).is_ok() {
                            let saved = self.cache.saved_sizes();
                            let have: Vec<String> = names
                                .iter()
                                .filter(|(n, s)| memory.read().unwrap_or_else(PoisonError::into_inner).contains_key(n) || saved.get(n) == Some(s))
                                .map(|(n, _)| n.clone())
                                .collect();
                            let built = self.build(&have, &memory, &sizes, 0, &halted);
                            building.store(false, Ordering::SeqCst);
                            let Ok(built) = built else { return stop(Halt::Closed) };
                            *lock(&self.current) = Some(Snapshot::new(built.rows.clone(), memory.clone()));
                            partial(built.rows);
                            next_partial.store((d + 1).max(d * 3 / 2), Ordering::SeqCst);
                        }
                    }
                });
            }
        });
        match lock(&halt).take() {
            Some(Halt::Gate(why)) => return self.stopped(why),
            Some(Halt::Failed(e)) => return self.failed(&e),
            Some(Halt::Closed) => return Visit::Closed,
            None => {}
        }
        let all: Vec<String> = names.iter().map(|(n, _)| n.clone()).collect();
        let Ok(built) = self.build(&all, &memory, &sizes, strays, &halted) else { return Visit::Closed };
        if halted() {
            return Visit::Closed;
        }
        let saved_at = self.clock.now_ms();
        // Only now, with every new segment saved: the listing is remembered, then the copies of names a whole listing no longer has go.
        let mut big = too_big_before;
        big.extend(lock(&too_big).clone());
        let unlisted_at_ms = self.cache.manifest().map_or(0, |m| m.unlisted_at_ms);
        self.cache.remember(&Manifest { names: names.clone(), strays, saved_at_ms: saved_at, cut, too_big: big, unlisted_at_ms });
        if !cut {
            self.cache.retain(&sizes);
        }
        *lock(&self.current) = Some(Snapshot::new(built.rows.clone(), memory.clone()));
        self.log.i(
            TAG.to_owned(),
            format!("visit: {} segments, {fetched} fetched, {} unreadable, {} rows, cut {cut}", names.len(), built.stats.unreadable, built.rows.size()),
        );
        let health = health(&built, key_object_missing, cut);
        let (rows, stats) = (built.rows.clone(), built.stats);
        let deleted = Arc::new(built.deleted.clone());
        *lock(&self.listed) = Some(Arc::new(Listed { names: all, sizes, memory, strays, cut, key_object_missing, built, deleted, saved_at_ms: saved_at }));
        Visit::Done { rows, health, saved_at_ms: saved_at, stats }
    }

    /// The listing of `x/`, bounded whatever the bucket sends: names up to `MAX_SEGMENTS`, strays only counted, a page's entries
    /// past the 1,000 asked for not read, and cut at a token seen before, a token too long, `MAX_LISTED` objects or
    /// `MAX_LIST_PAGES` pages: the list is then not whole.
    fn list(&self) -> Result<(Vec<(String, u64)>, u32, bool), CloudError> {
        let mut names = Vec::new();
        let (mut strays, mut cut) = (0u32, false);
        let mut token: Option<String> = None;
        let mut tokens = HashSet::new();
        let (mut pages, mut listed) = (0u32, 0usize);
        'listing: loop {
            if self.reader.closed() {
                return Err(CloudError::Stopped);
            }
            let page = self.reader.reads().list_page(X, LIST_PAGE, token.as_deref())?;
            if page.objects.len() > LIST_PAGE as usize {
                cut = true;
            }
            let count = page.objects.len().min(LIST_PAGE as usize);
            for o in &page.objects[..count] {
                let name = o.key.strip_prefix(X).unwrap_or(&o.key);
                if !segments::valid(name) {
                    strays += 1;
                } else if names.len() < MAX_SEGMENTS {
                    names.push((name.to_owned(), o.size));
                } else {
                    cut = true;
                    break 'listing;
                }
            }
            listed += count;
            token = page.next;
            // More names follow and there is no token to ask for them with: not the whole list, whatever came so far.
            if page.unfinished {
                cut = true;
            }
            if let Some(t) = &token {
                pages += 1;
                if t.len() > MAX_TOKEN || pages >= MAX_LIST_PAGES || listed >= MAX_LISTED || !tokens.insert(t.clone()) {
                    cut = true;
                    token = None;
                }
            }
            if token.is_none() {
                break;
            }
        }
        Ok((names, strays, cut))
    }

    /// One segment fetched and saved sealed, exactly as it came (damaged or not: it is opened at the merge).
    fn fetch(&self, name: &str, size: u64, memory: &RwLock<HashMap<String, Vec<u8>>>, in_memory: &AtomicU64, too_big: &Mutex<BTreeMap<String, u64>>) -> Result<(), CloudError> {
        let bytes = match self.reader.reads().get_limited(&format!("{X}{name}"), MAX_SEGMENT) {
            // Listed small and sent more than a segment can be: not ours, unreadable, remembered so it is not fetched every visit.
            Err(CloudError::TooLarge) if !self.reader.closed() => {
                lock(too_big).insert(name.to_owned(), size);
                None
            }
            other => other?,
        };
        let Some(bytes) = bytes else { return Ok(()) };
        if self.cache.save(name, &bytes) {
            return Ok(());
        }
        // A copy that cannot be kept (a full phone) is read from memory this visit, up to the cap: past it the segment
        // counts as one that cannot be read (the list is not whole), never as a list of fewer files.
        let len = bytes.len() as u64;
        if in_memory.fetch_add(len, Ordering::SeqCst) + len <= self.in_memory_max {
            memory.write().unwrap_or_else(PoisonError::into_inner).insert(name.to_owned(), bytes);
        } else {
            in_memory.fetch_sub(len, Ordering::SeqCst);
            self.log.w(TAG.to_owned(), "fetch: no room on the phone and the memory for this visit is full, a segment is not kept".to_owned());
        }
        Ok(())
    }

    fn build(&self, names: &[String], memory: &RwLock<HashMap<String, Vec<u8>>>, sizes: &HashMap<String, u64>, strays: u32, halted: &dyn Fn() -> bool) -> Result<Built, merge::Stopped> {
        self.build_with(names, memory, sizes, strays, &[], halted)
    }

    fn build_with(&self, names: &[String], memory: &RwLock<HashMap<String, Vec<u8>>>, sizes: &HashMap<String, u64>, strays: u32, extra: &[Entry], halted: &dyn Fn() -> bool) -> Result<Built, merge::Stopped> {
        let plain = |n: &str| self.plain_of(n, memory, sizes.get(n).copied()).ok().flatten();
        merge::build_with(names, &plain, strays, &self.reader.lost_ids, self.marks.clone(), extra, &|| !halted())
    }

    /// Ends the visit in flight at its next look (a new read or Clear replaces it); what it saved stays. Later visits run.
    pub fn stop_read(&self) {
        self.stops.fetch_add(1, Ordering::SeqCst);
    }

    /// The plaintext of a segment from memory or from the saved copy (one of `size` bytes when the size is known), opened
    /// with this phone's key; `Ok(None)` when it is not there or does not open.
    fn plain_of(&self, name: &str, memory: &RwLock<HashMap<String, Vec<u8>>>, size: Option<u64>) -> Result<Option<Vec<u8>>, OpenFail> {
        let held = memory.read().unwrap_or_else(PoisonError::into_inner).get(name).cloned();
        let Some(sealed) = held.or_else(|| self.cache.read(name).filter(|b| size.is_none_or(|s| b.len() as u64 == s))) else { return Ok(None) };
        let Ok(id) = gcb_core::format::name_id(name) else { return Ok(None) };
        match self.reader.open_small(KIND_INDEX, &id, &sealed) {
            Ok(p) => Ok(Some(p)),
            Err(OpenFail::Damaged) => Ok(None),
            Err(OpenFail::Closed) => Err(OpenFail::Closed),
        }
    }

    fn saved_list(&self) -> Option<Saved> {
        let m = self.cache.manifest()?;
        if m.saved_at_ms == 0 {
            return None;
        }
        let sizes: HashMap<String, u64> = m.names.iter().cloned().collect();
        let names: Vec<String> = m.names.iter().map(|(n, _)| n.clone()).collect();
        let memory = Arc::default();
        let built = self.build(&names, &memory, &sizes, m.strays, &|| self.reader.closed()).ok()?;
        // A close during a segment's open made it "unreadable": that list is short, not the saved one.
        if self.reader.closed() {
            return None;
        }
        *lock(&self.current) = Some(Snapshot::new(built.rows.clone(), memory));
        Some(Saved { health: health(&built, false, m.cut), rows: built.rows, saved_at_ms: m.saved_at_ms })
    }

    /// A visit that could not go on because of the network rule or the reader.
    fn stopped(&self, why: OpenWhy) -> Visit {
        match why {
            OpenWhy::Offline => Visit::Offline(self.saved_list()),
            OpenWhy::NeedsMetered => {
                let saved = self.saved_list();
                let entries = saved.as_ref().map_or(0, |s| s.rows.entry_count());
                Visit::NeedsMetered { estimate_bytes: self.cache.bytes() + look_bytes(entries), saved }
            }
            _ => Visit::Closed,
        }
    }

    /// What a failed request means to the screen: its end, a refusal, or a bucket that did not answer.
    fn failed(&self, e: &CloudError) -> Visit {
        match reason_of(e, self.reader.closed()) {
            (OpenWhy::Closed, _) => Visit::Closed,
            (OpenWhy::Refused, Some(why)) => Visit::Refused(why),
            _ => Visit::Unreachable(self.saved_list()),
        }
    }

    // ------------------------------------------------------------------------------------------ the bucket's own objects

    /// A mark of the reads stopped so far: `check_objects_since` ends at once when `stop_read` was called after it was taken.
    pub fn stop_mark(&self) -> u64 {
        self.stops.load(Ordering::SeqCst)
    }

    /// Sets the list read by the last `visit` beside the bucket's own objects (Kotlin `checkObjects`): `o/` is listed (a page
    /// of 1,000 names a request), and each object that no entry names gets its entry from **its own record**, the first
    /// 2,088 bytes of the object (the saved copy when this phone has one, else one ranged read, `LANES` at a time), opened
    /// with this phone's key and marked rebuilt, so a full entry of the same id always beats it. The rows are merged again
    /// with them, by the same rules. **The bucket is not written to**: the next backup run writes those entries into the
    /// list (`Manifest::unlisted_at_ms` makes its check due).
    ///
    /// The answer's `objects` is `Checked` only when the listing was read to its end; a listing or a read that failed part
    /// way, a page that says more follow and gives no token for them, or a network rule, gives `Partial` with what was
    /// found so far, **never a complete list**. While the list itself was not read whole, a held object of an id it says
    /// was deleted is counted in `hidden`: the part not read may put that file back. An object that does
    /// not open under this phone's key, or that is not the length its record says, is left alone (not ours, or damaged). At
    /// most `heads_at_most` records are read from the bucket in one call; more are counted in `hidden`, and the next call
    /// goes on from the saved ones. `progress` gets (records read, records to read), on a lane's thread. `None`: no visit
    /// completed yet, the reader was closed, or the read was stopped.
    pub fn check_objects(&self, allow_metered: bool, progress: &(dyn Fn(u32, u32) + Sync)) -> Option<Checked> {
        self.check_objects_since(self.stop_mark(), allow_metered, progress)
    }

    /// `check_objects` as a part of the read that took `mark` before it began: a `stop_read` since ends it.
    pub fn check_objects_since(&self, mark: u64, allow_metered: bool, progress: &(dyn Fn(u32, u32) + Sync)) -> Option<Checked> {
        let halted = || self.reader.closed() || self.stops.load(Ordering::SeqCst) != mark;
        let last = lock(&self.listed).clone()?;
        if halted() {
            return None;
        }
        if self.reader.gate(allow_metered).is_some() {
            return self.checked(&last, Vec::new(), ObjectsCheck::Partial, 0, false, &halted);
        }

        // The listing of o/, bounded as the listing of x/ is. Only the names no entry has are kept, up to MAX_UNLISTED; more
        // are counted.
        let mut unnamed: Vec<(String, u64)> = Vec::new();
        let (mut uncounted, mut whole) = (0usize, true);
        // A list that was not read whole may hold, in the part not read, a later line that puts a deleted id back. Its
        // object, still held, is then a file that may be missing from the rows: counted, never shown from its own record.
        let list_whole = !last.cut && last.built.stats.unreadable == 0;
        let mut held_deleted = 0usize;
        let mut token: Option<String> = None;
        let mut tokens = HashSet::new();
        let mut pages = 0u32;
        loop {
            if halted() {
                return None;
            }
            let page = match self.reader.reads().list_page(O, LIST_PAGE, token.as_deref()) {
                Ok(p) => p,
                Err(e) => {
                    if halted() || reason_of(&e, self.reader.closed()).0 == OpenWhy::Closed {
                        return None;
                    }
                    let seen = unnamed.len() + uncounted;
                    self.log.w(TAG.to_owned(), format!("checkObjects: the listing of the objects stopped part way, {seen} unnamed so far"));
                    // What was seen unnamed before it stopped is enough for the backup's own check to be due.
                    if seen > 0 {
                        self.cache.note_unlisted(self.clock.now_ms());
                    }
                    return self.checked(&last, Vec::new(), ObjectsCheck::Partial, seen + held_deleted, true, &halted);
                }
            };
            if page.objects.len() > LIST_PAGE as usize {
                whole = false;
            }
            for o in page.objects.iter().take(LIST_PAGE as usize) {
                let name = o.key.strip_prefix(O).unwrap_or(&o.key);
                // A stray (no id for a name) and an object too short to be an original are not files of ours: left alone,
                // as the backup's check leaves them. Nor is an object of an id deleted from the backup "unnamed": a
                // tombstone names it, and it is never shown again from its own record.
                let Some(raw) = parse_id(name) else { continue };
                if o.size < HEAD || last.built.rows.holds(&raw) {
                    continue;
                }
                if last.deleted.contains_key(name) {
                    if !list_whole {
                        held_deleted += 1;
                    }
                    continue;
                }
                if unnamed.len() < MAX_UNLISTED {
                    unnamed.push((name.to_owned(), o.size));
                } else {
                    uncounted += 1;
                }
            }
            token = page.next;
            // More objects follow and there is no token to ask for them with: the look did not see them all.
            if page.unfinished {
                whole = false;
            }
            if let Some(t) = &token {
                let cut = t.len() > MAX_TOKEN || {
                    pages += 1;
                    pages >= MAX_OBJECT_PAGES
                } || !tokens.insert(t.clone());
                if cut {
                    whole = false;
                    token = None;
                }
            }
            if token.is_none() {
                break;
            }
        }

        // Their records: the saved ones first (no request), then the bucket's, a bounded number a visit.
        let mut kept_found: Vec<Entry> = Vec::new();
        let mut to_fetch: VecDeque<(String, u64)> = VecDeque::new();
        for (name, length) in &unnamed {
            let entry = match self.cache.head(name) {
                Some(head) => self.record_of(name, *length, &head).ok()?,
                None => None,
            };
            match entry {
                Some(e) => kept_found.push(e),
                None => to_fetch.push_back((name.clone(), *length)),
            }
        }
        let to_read = to_fetch.len();
        to_fetch.truncate(self.heads_at_most);
        let total = to_fetch.len() as u32;
        let done = AtomicU32::new(0);
        let (failed, closed) = (AtomicBool::new(false), AtomicBool::new(false));
        let (kept, not_ours) = (AtomicU32::new(0), AtomicU32::new(0));
        if total > 0 {
            progress(0, total);
        }
        let report = |n: u32| progress(n, total);
        let climbing = Climbing { last: Mutex::new(0), report: &report };
        let queue = Mutex::new(to_fetch);
        let found = Mutex::new(kept_found);
        std::thread::scope(|scope| {
            for _ in 0..LANES {
                scope.spawn(|| {
                    while !failed.load(Ordering::SeqCst) && !closed.load(Ordering::SeqCst) {
                        let Some((name, length)) = lock(&queue).pop_front() else { break };
                        if halted() {
                            return closed.store(true, Ordering::SeqCst);
                        }
                        if self.reader.gate(allow_metered).is_some() {
                            return failed.store(true, Ordering::SeqCst);
                        }
                        let head = match self.fetch_head(&name, length) {
                            Ok(h) => h,
                            Err(e) => {
                                let which = if halted() || reason_of(&e, self.reader.closed()).0 == OpenWhy::Closed { &closed } else { &failed };
                                return which.store(true, Ordering::SeqCst);
                            }
                        };
                        let entry = match head.as_ref().map(|h| self.record_of(&name, length, h)) {
                            Some(Err(_)) => return closed.store(true, Ordering::SeqCst),
                            Some(Ok(e)) => e,
                            None => None,
                        };
                        match (entry, head) {
                            (Some(e), Some(h)) => {
                                lock(&found).push(e);
                                if self.cache.save_head(&name, &h) {
                                    kept.fetch_add(1, Ordering::SeqCst);
                                }
                            }
                            _ => {
                                not_ours.fetch_add(1, Ordering::SeqCst);
                            }
                        }
                        climbing.to(done.fetch_add(1, Ordering::SeqCst) + 1);
                    }
                });
            }
        });
        if closed.load(Ordering::SeqCst) || halted() {
            return None;
        }
        let failed = failed.load(Ordering::SeqCst);
        let found = found.into_inner().unwrap_or_else(PoisonError::into_inner);
        let left = to_read - done.load(Ordering::SeqCst) as usize;
        let unshown = left + uncounted;
        let hidden = unshown + held_deleted;
        // Another look shows more only when a read failed, or when this one kept records the next need not read again. Past
        // the names one look keeps, or on a phone that keeps no record, it would read the same ones: the backup's check is
        // what adds those.
        let more = left > 0 && (failed || kept.load(Ordering::SeqCst) > 0);
        if whole && !failed {
            self.cache.retain_heads(&unnamed.iter().map(|(n, _)| n.clone()).collect());
        }
        // The backup's own check writes these entries into the list: due at its next run while any is left.
        // (Not for a held object of a deleted id: that check never makes it an entry.)
        self.cache.note_unlisted(if !found.is_empty() || unshown > 0 { self.clock.now_ms() } else { 0 });
        self.log.i(
            TAG.to_owned(),
            format!("checkObjects: {} shown from their own records, {hidden} not shown, {} left alone, whole {}", found.len(), not_ours.load(Ordering::SeqCst), whole && !failed),
        );
        let objects = if whole && !failed { ObjectsCheck::Checked } else { ObjectsCheck::Partial };
        self.checked(&last, found, objects, hidden, more, &halted)
    }

    /// The first `HEAD` bytes of `o/<name>`, whose listed length is `length`; `Ok(None)` when the object is gone since the
    /// listing or is another length than it says. An answer that is not the range asked (a 200, another range, another byte
    /// count) is a read that failed, as it is for a chunk.
    fn fetch_head(&self, name: &str, length: u64) -> Result<Option<Vec<u8>>, CloudError> {
        // Only the bucket's own word that the key is not there is an object that went since the listing. Any other 404 (a
        // proxy's, a gateway's) is a read that failed.
        let Some(answer) = self.reader.reads().get_ranged_if_there(&format!("{O}{name}"), 0, HEAD - 1)? else { return Ok(None) };
        match chunks::check(&answer, 0, HEAD - 1, length) {
            Ok(()) => Ok(Some(answer.bytes)),
            // Another length than the listing says is this object's damage (left alone).
            Err(ChunkError::Damaged) => Ok(None),
            // Any other answer says nothing of the object: the read failed.
            Err(_) => Err(CloudError::BadAnswer("not the range that was asked")),
        }
    }

    /// The entry `head` holds for the object `o/<name>` of `length` bytes, marked rebuilt: its block must open under this
    /// phone's key, name this id and say the size that makes this length. `Ok(None)` for anything else (not ours, damaged,
    /// a record of another object); `Err` when the reader is closed.
    fn record_of(&self, name: &str, length: u64, head: &[u8]) -> Result<Option<Entry>, OpenFail> {
        let Some(id) = parse_id(name) else { return Ok(None) };
        if head.len() as u64 != HEAD {
            return Ok(None);
        }
        let Ok(json) = self.reader.with_master(|m| gcb_core::container::open_meta(m, &id, head))? else { return Ok(None) };
        let Some(Line::Entry(entry)) = std::str::from_utf8(&json).ok().map(parse_line) else { return Ok(None) };
        if entry.id != name || object_length(KIND_ORIGINAL, entry.size).ok() != Some(length) {
            return Ok(None);
        }
        Ok(Some(Entry { rebuilt: true, sha256: None, ..*entry }))
    }

    /// The rows merged again with `extra` (when there is any) and the health of the list after a look at the objects that
    /// ended as `objects`. `None`: stopped during the merge.
    fn checked(&self, last: &Listed, mut extra: Vec<Entry>, objects: ObjectsCheck, hidden: usize, more: bool, halted: &dyn Fn() -> bool) -> Option<Checked> {
        let again = if extra.is_empty() {
            None
        } else {
            // In the order of their ids, so the rows do not depend on the order the lanes finished in.
            extra.sort_by(|a, b| a.id.cmp(&b.id));
            let built = self.build_with(&last.names, &last.memory, &last.sizes, last.strays, &extra, halted).ok()?;
            if halted() {
                return None;
            }
            let mut by_id: HashMap<String, Vec<Entry>> = HashMap::new();
            for e in &extra {
                by_id.entry(e.id.clone()).or_default().push(e.clone());
            }
            *lock(&self.current) = Some(Snapshot::with_extra(built.rows.clone(), last.memory.clone(), Arc::new(by_id)));
            Some(built)
        };
        let built = again.as_ref().unwrap_or(&last.built);
        let shown = extra.iter().filter(|e| built.rows.index_of(&e.id) >= 0).count();
        // The objects were set against the visit's rows. A part of the list that was read then and cannot be read again now
        // (its saved copy is gone: another reader's listing dropped it, or the store failed) takes its files out of these
        // rows, and the look counted them as named. Told by the files themselves, never by counts: one part lost while
        // another became readable leaves the counts as they were.
        let lost = again.is_some() && !built.rows.holds_all(&last.built.rows);
        if lost {
            self.log.w(TAG.to_owned(), "checked: a part of the list read in the visit could not be read again".to_owned());
        }
        let h = health(built, last.key_object_missing, last.cut);
        let health = LibraryHealth { objects: if lost { ObjectsCheck::Partial } else { objects }, unlisted: shown as u32, hidden: hidden as u32, more_to_read: more, ..h };
        Some(Checked { rows: built.rows.clone(), health, saved_at_ms: last.saved_at_ms })
    }

    // ------------------------------------------------------------------------------------------------ names, on demand

    /// The entry of `id` with its name and folder, as the merge has it; `None` when the list does not name it or a part that
    /// holds it cannot be read now.
    pub fn entry(&self, id: &str) -> Option<CloudEntry> {
        self.entry_or_err(id).ok().flatten()
    }

    /// The entry of `id` for the restore, which deletes a hidden row on "missing": `Ok(None)` **only** when the list read
    /// last does not name it. A part that holds it that cannot be read now, a closed reader or no list is an `Err`.
    pub fn entry_or_err(&self, id: &str) -> Result<Option<CloudEntry>, EntryError> {
        let snap = lock(&self.current).clone().ok_or(EntryError::NoList)?;
        match snap.rows.where_of(id) {
            None => Ok(None),
            Some(at) => self.read_entry(&snap, &at).map(Some),
        }
    }

    /// The older copies of the file `id` is the newest of, newest first. A copy that cannot be read now is left out.
    pub fn older_copies(&self, id: &str) -> Vec<CloudEntry> {
        let Some(snap) = lock(&self.current).clone() else { return Vec::new() };
        let row = snap.rows.index_of(id);
        if row < 0 {
            return Vec::new();
        }
        snap.rows.older_where(row as u32).iter().filter_map(|w| self.read_entry(&snap, w).ok()).collect()
    }

    /// The same merge as the whole list, over the segments that hold the winner and the hash: every one must open now and
    /// name the id, else the merge of the rest could hand back an older write.
    fn read_entry(&self, snap: &Snapshot, at: &Where) -> Result<CloudEntry, EntryError> {
        let mut segs = vec![at.seg];
        if at.hash_seg >= 0 && at.hash_seg as u32 != at.seg {
            segs.push(at.hash_seg as u32);
        }
        segs.sort_unstable();
        let mut entries = Vec::new();
        for si in segs {
            let parsed = self.entries_of(snap, si)?;
            entries.extend(parsed.get(&at.id).ok_or(EntryError::Unreadable)?.iter().cloned());
        }
        merge_one(entries).ok_or(EntryError::Unreadable)
    }

    /// The entries of segment `si` by id, in the segment's order: from the last few parsed, else opened now.
    fn entries_of(&self, snap: &Snapshot, si: u32) -> Result<Parsed, EntryError> {
        let name = snap.rows.seg_names().get(si as usize).ok_or(EntryError::Unreadable)?;
        if name == UNLISTED {
            return Ok(snap.extra.clone());
        }
        if let Some(p) = lock(&snap.parsed).iter().find(|(s, _)| *s == si).map(|(_, p)| p.clone()) {
            return Ok(p);
        }
        self.segments_parsed.fetch_add(1, Ordering::SeqCst);
        let plain = match self.plain_of(name, &snap.memory, None) {
            Ok(Some(p)) => p,
            Ok(None) => return Err(EntryError::Unreadable),
            Err(_) => return Err(EntryError::Closed),
        };
        let seg = parse_segment(&plain).map_err(|_| EntryError::Unreadable)?;
        let mut by_id: HashMap<String, Vec<Entry>> = HashMap::new();
        for e in seg.entries {
            by_id.entry(e.id.clone()).or_default().push(e);
        }
        let parsed: Parsed = Arc::new(by_id);
        let mut cache = lock(&snap.parsed);
        cache.push_back((si, parsed.clone()));
        while cache.len() > PARSED_SEGMENTS {
            cache.pop_front();
        }
        Ok(parsed)
    }

    /// What the list read last says each object holds (docs/DEDUP.md section 3): every id with a plaintext hash, the hash of its
    /// latest write that has one. A segment that cannot be read now leaves its files out. `None` before a list was read.
    pub fn contents(&self) -> Option<ContentIds> {
        let snap = lock(&self.current).clone()?;
        let mut by_seg: BTreeMap<u32, Vec<String>> = BTreeMap::new();
        for w in snap.rows.every_where() {
            if w.hash_seg >= 0 {
                by_seg.entry(w.hash_seg as u32).or_default().push(w.id);
            }
        }
        let mut out = Builder::default();
        for (si, ids) in by_seg {
            if self.reader.closed() {
                return None;
            }
            let Some(plain) = snap.rows.seg_names().get(si as usize).and_then(|n| self.plain_of(n, &snap.memory, None).ok().flatten()) else { continue };
            let Ok(seg) = parse_segment(&plain) else { continue };
            let mut by_id: HashMap<String, Vec<Entry>> = HashMap::new();
            for e in seg.entries {
                by_id.entry(e.id.clone()).or_default().push(e);
            }
            for id in ids {
                // An entry made again from a block is never a holder a file is skipped against, with a hash or without.
                if let Some(e) = by_id.get(&id).and_then(|es| merge_one(es.clone()))
                    && !e.rebuilt
                    && let Some(sha) = &e.sha256
                {
                    out.add(sha, &id, e.size);
                }
            }
        }
        Some(out.build())
    }

    /// The ids the list read last says were deleted from the backup, each with the tombstone that decides it; `None`
    /// before a whole read. None of them is a row, a copy or a holder.
    pub fn deleted(&self) -> Option<Arc<HashMap<String, Tombstone>>> {
        lock(&self.listed).as_ref().map(|l| l.deleted.clone())
    }

    /// Whether the list read last is **all of the bucket's list**: the listing was read to its end and every segment it
    /// names was opened. A listing cut short, or a segment that was not kept, not there or does not open, may hide a
    /// deletion; `None` before a visit finished.
    pub fn read_whole(&self) -> Option<bool> {
        lock(&self.listed).as_ref().map(|l| !l.cut && l.built.stats.unreadable == 0)
    }

    /// The list read last counted a line of a later format or a deletion that could not be read.
    pub fn format2_lines(&self) -> bool {
        lock(&self.listed).as_ref().is_some_and(|l| l.built.stats.newer > 0 || l.built.stats.damaged_tombstones > 0)
    }

    /// The bytes the last visit asked the bucket for (the sizes of the segments it had no saved copy of): what a visit on
    /// mobile data cost at most.
    pub fn fetched_bytes(&self) -> u64 {
        self.fetched.load(Ordering::SeqCst)
    }

    /// The names of the segments the list read last was merged from; `None` before a whole read.
    pub fn segment_names(&self) -> Option<HashSet<String>> {
        lock(&self.listed).as_ref().map(|l| l.names.iter().cloned().collect())
    }

    /// "Clear saved copies": the saved list goes (the bucket is not touched); the next visit reads it again.
    pub fn clear(&self) {
        self.cache.clear();
        lock(&self.current).take();
    }
}

/// About what the look at the bucket's objects weighs for a list of `entries`: one listing page for every `LIST_PAGE`
/// objects. The records of unnamed objects (about 2 KB each) are not known before it and not counted.
fn look_bytes(entries: u32) -> u64 {
    u64::from(entries).div_ceil(u64::from(LIST_PAGE)) * LIST_PAGE_BYTES
}

/// [`IndexMerge`]'s health of a list (Kotlin `health`): a cut listing counts as one part that cannot be read.
fn health(built: &Built, key_object_missing: bool, cut: bool) -> LibraryHealth {
    LibraryHealth {
        unreadable: built.stats.unreadable + u32::from(cut),
        gaps: built.stats.gaps,
        bad_lines: built.stats.bad_lines,
        lost: built.lost,
        key_object_missing,
        damaged_deletes: built.stats.damaged_tombstones,
        ..LibraryHealth::default()
    }
}

/// The writes of one id as a reader sees them (Kotlin `CloudEntry.merge` for one id): the latest full write (a rebuilt one only
/// when there is no other), the first listed of equal ones, and the hash of the latest write that has one.
pub(crate) fn merge_one(all: Vec<Entry>) -> Option<CloudEntry> {
    let full: Vec<&Entry> = all.iter().filter(|e| !e.rebuilt).collect();
    let pool: Vec<&Entry> = if full.is_empty() { all.iter().collect() } else { full };
    let mut latest = *pool.first()?;
    for e in &pool {
        if e.at_ms > latest.at_ms {
            latest = e;
        }
    }
    let mut chosen = latest.clone();
    if chosen.sha256.is_none() {
        let mut by_at: Vec<&Entry> = all.iter().collect();
        by_at.sort_by(|a, b| b.at_ms.cmp(&a.at_ms));
        chosen.sha256 = by_at.iter().find_map(|e| e.sha256.clone());
    }
    Some(cloud_entry(chosen))
}

/// The engine's entry of a parsed line (S2's conversion).
pub(crate) fn cloud_entry(e: Entry) -> CloudEntry {
    CloudEntry::from(e)
}
