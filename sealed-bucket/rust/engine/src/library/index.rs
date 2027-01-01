//! Kotlin `LibraryIndex`: the list of the bucket for the library screen (design section 3.1, steps 2 to 7). The index segments
//! are listed (one request per 1,000 names), the ones this phone does not hold yet fetched `LANES` at a time and kept sealed in
//! the `SegmentCache`, then every segment opened and merged by the rules of version 1 (`merge`) into `LibraryRows` and a
//! `LibraryHealth`. **A second visit is the listing pages plus the segments that are new**; offline, the saved list is merged
//! from the saved copies alone. Names and folders are not in the rows: `entry` reads them from the saved segment when asked.
//! It never writes to the bucket and never writes a decrypted byte to the phone.

use crate::backup::content_ids::{Builder, ContentIds};
use crate::entry::CloudEntry;
use crate::error::{CloudError, CloudWhy, OpenWhy};
use crate::library::merge::{self, Built, IndexStats};
use crate::library::reader::{reason_of, CloudReader, OpenFail, RepoCheck};
use crate::library::rows::{LibraryHealth, LibraryRows, Marks, Where};
use crate::library::segments::{self, Manifest, SegmentCache, MAX_SEGMENT};
use crate::ports::{Clock, Log};
use gcb_core::format::{plain_length, KIND_INDEX};
use gcb_core::index::{parse_segment, Entry, Tombstone};
use std::collections::{BTreeMap, HashMap, HashSet, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, PoisonError, RwLock};

const TAG: &str = "LibraryIndex";
/// Segments fetched at the same time.
pub const LANES: usize = 4;
/// Parsed segments kept for name look-ups.
pub const PARSED_SEGMENTS: usize = 4;
const X: &str = "x/";
const LIST_PAGE: u32 = 1000;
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
    /// On mobile data and not allowed: nothing was asked. `estimate_bytes` is what is saved of the list.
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

type Parsed = Arc<HashMap<String, Vec<Entry>>>;

/// The rows last handed out and the segments that could not be kept on the phone (read from memory): what `entry` reads from.
struct Snapshot {
    rows: LibraryRows,
    memory: Arc<RwLock<HashMap<String, Vec<u8>>>>,
    /// The last few segments parsed for a name, most recent last.
    parsed: Mutex<VecDeque<(u32, Parsed)>>,
}

impl Snapshot {
    fn new(rows: LibraryRows, memory: Arc<RwLock<HashMap<String, Vec<u8>>>>) -> Arc<Snapshot> {
        Arc::new(Snapshot { rows, memory, parsed: Mutex::new(VecDeque::new()) })
    }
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
    log: Arc<dyn Log>,
    current: Mutex<Option<Arc<Snapshot>>>,
    /// What the last whole read of the list says was deleted from the backup; `None` before one.
    deleted: Mutex<Option<Arc<HashMap<String, Tombstone>>>>,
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
        LibraryIndex { reader, cache, marks, clock, in_memory_max, log, current: Mutex::new(None), deleted: Mutex::new(None), segments_parsed: AtomicU32::new(0), stops: AtomicU64::new(0) }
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
        let done = AtomicU32::new(total - todo.len() as u32);
        progress(done.load(Ordering::SeqCst), total);
        let report = |n: u32| progress(n, total);
        let climbing = Climbing { last: Mutex::new(done.load(Ordering::SeqCst)), report: &report };

        let queue = Mutex::new(todo);
        let memory: Arc<RwLock<HashMap<String, Vec<u8>>>> = Arc::default();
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
        self.cache.remember(&Manifest { names: names.clone(), strays, saved_at_ms: saved_at, cut, too_big: big });
        if !cut {
            self.cache.retain(&sizes);
        }
        *lock(&self.current) = Some(Snapshot::new(built.rows.clone(), memory));
        *lock(&self.deleted) = Some(Arc::new(built.deleted.clone()));
        self.log.i(
            TAG.to_owned(),
            format!("visit: {} segments, {fetched} fetched, {} unreadable, {} rows, cut {cut}", names.len(), built.stats.unreadable, built.rows.size()),
        );
        let health = health(&built, key_object_missing, cut);
        Visit::Done { rows: built.rows, health, saved_at_ms: saved_at, stats: built.stats }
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
        let plain = |n: &str| self.plain_of(n, memory, sizes.get(n).copied()).ok().flatten();
        merge::build(names, &plain, strays, &self.reader.lost_ids, self.marks.clone(), &|| !halted())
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
            OpenWhy::NeedsMetered => Visit::NeedsMetered { estimate_bytes: self.cache.bytes(), saved: self.saved_list() },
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
        if let Some(p) = lock(&snap.parsed).iter().find(|(s, _)| *s == si).map(|(_, p)| p.clone()) {
            return Ok(p);
        }
        self.segments_parsed.fetch_add(1, Ordering::SeqCst);
        let name = snap.rows.seg_names().get(si as usize).ok_or(EntryError::Unreadable)?;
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
                if let Some(e) = by_id.get(&id).and_then(|es| merge_one(es.clone()))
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
        lock(&self.deleted).clone()
    }

    /// "Clear saved copies": the saved list goes (the bucket is not touched); the next visit reads it again.
    pub fn clear(&self) {
        self.cache.clear();
        lock(&self.current).take();
        lock(&self.deleted).take();
    }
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
