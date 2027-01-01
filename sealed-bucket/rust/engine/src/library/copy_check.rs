//! Kotlin `CopyCheck`, `BucketCopy`, `BucketLook`, `CopyReadBack`, `ReadBackSeen` and `CopyCheckWhy` (library/CopyCheck.kt;
//! docs/CLOUD_DELETE.md sections 11 and 12.1): Free up space for the bucket. One read-only session that proves, object by
//! object, that a whole copy of a file is in the bucket. **It never writes, hides or removes anything**: it holds only a
//! `CloudReader`, whose `ObjectReads` are listings, GETs and HEADs.
//!
//! Made by `CopyCheck::of`: the marker accepted (version 1 or 2, strict), the key object there and opening to this phone's
//! key, then **the index read whole from the bucket** (every segment fetched now, never the saved list) with no unreadable
//! segment, gap, bad line or newer line. `verify` answers `BucketCopy::Whole` only for a live entry with a hash and the file's
//! size whose object was read back now (its first 2,088 bytes, then its content: whole up to `CopyReadBack::whole_up_to`, else
//! its first and last chunk). `look` is the last look before a move and `look_after` the look after it: the segments new since
//! the last read, and a `HEAD` of every object with its exact length and, when the provider gives one, the `ETag` the
//! read-back was answered with. A tombstone is read (format 2): an id it decides has no entry here, so no copy of it is whole.

use crate::bucket::client::kotlin_trim;
use crate::cancel::Cancel;
use crate::entry::{self, repo, CloudEntry};
use crate::error::{CloudError, CloudWhy, OpenWhy};
use crate::index_view::{self, Segment2};
use crate::library::chunks::{self, ChunkError, ChunkedObject, RangeFetch, CHUNK, HEAD, PHOTO_WINDOW};
use crate::library::index::{MAX_LISTED, MAX_LIST_PAGES, MAX_SEGMENTS, MAX_TOKEN};
use crate::library::reader::{reason_of, CloudReader, OpenFail, RangedAnswer, RepoCheck, S3Head, REPO_FILE_LIMIT};
use crate::library::segments::{self, MAX_SEGMENT};
use crate::ports::{LinkSource, Log};
use crate::repository::Repository;
use gcb_core::format::{self, KIND_INDEX, KIND_ORIGINAL};
use gcb_core::hash::{sha256_hex, ContentHasher};
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

const TAG: &str = "CopyCheck";
const X: &str = "x/";
/// The folder of the originals: an object path is `o/<id>`.
pub const OBJECT: &str = "o/";
const LIST_PAGE: u32 = 1000;

/// A copy `verify` vouches for: the entry's size, and the hash of the bytes read back (lower-case) when it was read whole,
/// else the entry's (Kotlin `BucketCopy.Whole`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct WholeCopy {
    pub size: u64,
    pub sha256: String,
}

/// What `CopyCheck::verify` found for one object. Only `Whole` can let a photo leave the phone, and only when its size and
/// hash are the original's.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum BucketCopy {
    /// A live entry of the object with this size and hash, not rebuilt; the object's head read now and its content read back
    /// now (whole, or its first and last chunk).
    Whole(WholeCopy),
    /// No live entry names the object, the object is not there (404), or the last backup check found it missing.
    Missing,
    /// The entry says another size than the phone's file.
    OtherSize { size: u64 },
    /// The object is not this file's: another length than the size makes, a block that does not open under this key, one of
    /// another id or size, or content read back that does not open or whose bytes are not the entry's.
    NotSame,
    /// The entry has no checksum: made again from the object's own block after a lost ledger, or written without one.
    NoHash,
    /// Not known: the network, a bucket that answers a range with something else, a closed check.
    NotChecked,
}

/// What a look found for one object right before or after a move. Only `There` lets it go on.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BucketLook {
    There,
    Missing,
    OtherSize,
    NotChecked,
}

/// How much of an object `verify` reads back (docs/CLOUD_DELETE.md 12.1, guard 5): an object of up to `whole_up_to` content
/// bytes is read whole, every chunk opened, and its bytes' SHA-256 must be the entry's; a bigger one is spot-checked, its
/// first and last chunk opened, unless `in_full`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CopyReadBack {
    pub whole_up_to: u64,
    pub in_full: bool,
}

impl Default for CopyReadBack {
    fn default() -> CopyReadBack {
        CopyReadBack { whole_up_to: CopyReadBack::WHOLE_UP_TO, in_full: false }
    }
}

impl CopyReadBack {
    /// 32 MiB: every photo is read whole.
    pub const WHOLE_UP_TO: u64 = 32 << 20;

    /// An object of `size` content bytes is spot-checked (its first and last chunk), not read whole.
    pub fn spot_checks(&self, size: u64) -> bool {
        !self.in_full && size > self.whole_up_to
    }

    /// The bytes `verify` downloads for an object of `size` content bytes: all of it, or its head, first chunk and last chunk.
    pub fn bytes_for(&self, size: u64) -> u64 {
        let length = object_length(size);
        if !self.spot_checks(size) {
            return length;
        }
        let start = |i: u64| format::chunk_start(KIND_ORIGINAL, i).unwrap_or(u64::MAX);
        let n = format::chunk_count(size, CHUNK);
        HEAD + (start(1) - start(0)) + (length - start(n - 1))
    }
}

/// `length` content bytes from `offset` (a chunk), read back and opened, and the SHA-256 of their plain bytes (lower-case hex).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReadPart {
    pub offset: u64,
    pub length: u32,
    pub sha256: String,
}

/// What `verify` read back of an object it answered `Whole` for. `whole`: every chunk read and the SHA-256 of all its plain
/// bytes is the entry's; false: spot-checked, only `parts` were read (the caller compares them with its own file at the same
/// offsets). `tag`: the provider's `ETag` every answer gave, unquoted, or `None`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReadBackSeen {
    pub whole: bool,
    pub tag: Option<String>,
    pub parts: Vec<ReadPart>,
}

/// Why a `CopyCheck` could not be made.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CopyCheckWhy {
    /// No network now.
    Offline,
    /// On mobile data: Free up space for the bucket uses an unmetered network only.
    Metered,
    /// The bucket or the consent refuses (the `CloudWhy` beside it).
    Refused,
    /// The bucket did not answer after the client's tries.
    Unreachable,
    /// `repo.json` or the key object `k` is missing or damaged: the backup is not proved to be this phone's.
    RepositoryDamaged,
    /// The index has an unreadable segment, a gap, a bad line or a line of a newer format, or its listing could not be read
    /// to the end.
    ListDamaged,
    /// The check was closed.
    Closed,
}

/// Why not (Kotlin `Open.Cannot`): `refused` is the bucket's own reason when `why` is `Refused`.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Cannot {
    pub why: CopyCheckWhy,
    pub refused: Option<CloudWhy>,
}

/// The counts of one read of the index (for the log): never a name.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct CopyCheckStats {
    pub segments: usize,
    pub unreadable: usize,
    pub gaps: usize,
    pub bad_lines: usize,
    pub newer_lines: usize,
    pub cut: bool,
    pub strays: usize,
    pub duplicate_seqs: usize,
}

impl CopyCheckStats {
    /// Damage, or a line this reader cannot read: the check must not free anything against it.
    pub fn damaged(&self) -> bool {
        self.unreadable > 0 || self.gaps > 0 || self.bad_lines > 0 || self.newer_lines > 0 || self.cut
    }
}

/// Kotlin's private `Fault`. `sent`: a request went out and failed (what the bucket held then is not known); false when the
/// gate refused before any.
struct Fault {
    why: CopyCheckWhy,
    refused: Option<CloudWhy>,
    sent: bool,
}

impl Fault {
    fn sent(why: CopyCheckWhy) -> Fault {
        Fault { why, refused: None, sent: true }
    }

    fn cannot(&self) -> Cannot {
        Cannot { why: self.why, refused: self.refused }
    }
}

/// What every read of the index so far holds.
#[derive(Default)]
struct Lists {
    /// The segments read so far, name to listed size: a look reads only names not among them.
    seen: HashMap<String, u64>,
    /// The numbers of the segments read, and the numbers they replace.
    seqs: Vec<u32>,
    replaced: HashSet<u32>,
    /// The entries of the wanted ids, by id, in listing order.
    lines: HashMap<String, Vec<CloudEntry>>,
    /// The latest tombstone time of each wanted id (spec/CLOUD_DELETE.md section 3.3).
    tombstones: HashMap<String, i64>,
}

impl Lists {
    /// The entry of `id` as version 1 merges it, or `None`: when no entry names it, and when a tombstone later than every one
    /// of its entries decides it (a tie goes to the entry).
    fn entry_of(&self, id: &str) -> Option<CloudEntry> {
        let same = self.lines.get(id)?;
        let latest = same.iter().map(|e| e.at_ms).max()?;
        if self.tombstones.get(id).is_some_and(|gone_at| *gone_at > latest) {
            return None;
        }
        entry::merge(same.clone()).into_iter().next()
    }
}

pub struct CopyCheck {
    reader: Arc<CloudReader>,
    /// The object paths (`o/<id>`) the caller will ask about; only their entries are kept (every segment is still read and
    /// counted). `None` keeps all.
    wanted: Option<HashSet<String>>,
    log: Arc<dyn Log>,
    read_back: CopyReadBack,
    stats: Mutex<Option<CopyCheckStats>>,
    lists: Mutex<Lists>,
    /// Object path to what `verify` read back of it, for each it answered `Whole` for.
    read_backs: Mutex<HashMap<String, ReadBackSeen>>,
    /// A damage seen by a later read, or a read of the list that failed: every answer after it is "not checked".
    spoiled: AtomicBool,
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

fn object_length(size: u64) -> u64 {
    format::object_length(KIND_ORIGINAL, size).unwrap_or(u64::MAX)
}

/// The id of an object path `o/<64 lower-case hex>`, or `None`.
fn id_of(object_path: &str) -> Option<&str> {
    let id = object_path.strip_prefix(OBJECT)?;
    (id.len() == 2 * format::ID && id.bytes().all(|c| matches!(c, b'0'..=b'9' | b'a'..=b'f'))).then_some(id)
}

/// `tag` has the form of a write's checksum (`[0-9a-fA-F]{32}(-[1-9][0-9]{0,4})?`): the MD5 of one write, or of its parts'
/// MD5s with a dash and their count.
pub fn is_checksum_tag(tag: &str) -> bool {
    let b = tag.as_bytes();
    if b.len() < 32 || !b[..32].iter().all(u8::is_ascii_hexdigit) {
        return false;
    }
    match &b[32..] {
        [] => true,
        [b'-', first, rest @ ..] => matches!(first, b'1'..=b'9') && rest.len() <= 4 && rest.iter().all(u8::is_ascii_digit),
        _ => false,
    }
}

/// An `ETag` as compared here: without its quotes and a weak `W/`; `None` when there is none.
fn etag_of(raw: Option<&str>) -> Option<String> {
    let t = kotlin_trim(raw?);
    let t = t.strip_prefix("W/").unwrap_or(t).trim_matches('"');
    (!t.is_empty()).then(|| t.to_owned())
}

/// Whether the entry is still the one the check verified: its size, not rebuilt, its hash as it was written.
fn same_entry(entry: &CloudEntry, want: &WholeCopy) -> bool {
    entry.size == want.size && !entry.rebuilt && entry.sha256.as_deref() == Some(want.sha256.as_str())
}

impl CopyCheck {
    /// A check over `reader`, not opened yet (Kotlin's constructor): `open` or `probe` comes next.
    pub fn over(reader: Arc<CloudReader>, wanted: Option<HashSet<String>>, log: Arc<dyn Log>, read_back: CopyReadBack) -> CopyCheck {
        CopyCheck { reader, wanted, log, read_back, stats: Mutex::new(None), lists: Mutex::default(), read_backs: Mutex::default(), spoiled: AtomicBool::new(false) }
    }

    /// The ledger id of the destination this check reads.
    pub fn target_id(&self) -> &str {
        &self.reader.target_id
    }

    /// The stamp of this phone's records of the destination (another key or place: another stamp).
    pub fn stamp(&self) -> &str {
        &self.reader.stamp
    }

    /// What the first read of the index counted.
    pub fn stats(&self) -> Option<CopyCheckStats> {
        *lock(&self.stats)
    }

    /// The marker, the key object, then the whole index. `None` when it is fit for checking, else why not. Blocking.
    pub fn open(&self) -> Option<Cannot> {
        let read = self.gate().and_then(|()| self.repository()).and_then(|()| self.read_index(&mut lock(&self.lists), true));
        match read {
            Ok(read) => {
                *lock(&self.stats) = Some(read);
                self.log.i(
                    TAG.to_owned(),
                    format!(
                        "open: {} segments, unreadable {}, gaps {}, bad lines {}, newer {}, cut {}, strays {}",
                        read.segments, read.unreadable, read.gaps, read.bad_lines, read.newer_lines, read.cut, read.strays
                    ),
                );
                read.damaged().then_some(Cannot { why: CopyCheckWhy::ListDamaged, refused: None })
            }
            Err(f) => {
                self.log.i(TAG.to_owned(), format!("open: {:?}", f.why));
                Some(f.cannot())
            }
        }
    }

    /// The marker and the key object only, the refusals asked before a check starts: `None` when they are this phone's
    /// backup. Blocking.
    pub fn probe(&self) -> Option<Cannot> {
        match self.gate().and_then(|()| self.repository()) {
            Ok(()) => None,
            Err(f) => {
                self.log.i(TAG.to_owned(), format!("probe: {:?}", f.why));
                Some(f.cannot())
            }
        }
    }

    fn gate(&self) -> Result<(), Fault> {
        let why = match self.reader.gate(false) {
            None => return Ok(()),
            Some(OpenWhy::Offline) => CopyCheckWhy::Offline,
            Some(OpenWhy::NeedsMetered) => CopyCheckWhy::Metered,
            Some(_) => CopyCheckWhy::Closed,
        };
        Err(Fault { why, refused: None, sent: false })
    }

    /// What a failed request means here.
    fn fault(&self, e: &CloudError) -> Fault {
        match reason_of(e, self.reader.closed()) {
            (OpenWhy::Closed, _) => Fault::sent(CopyCheckWhy::Closed),
            (OpenWhy::Refused, refused) => Fault { why: CopyCheckWhy::Refused, refused, sent: true },
            _ => Fault::sent(CopyCheckWhy::Unreachable),
        }
    }

    /// Guard 4's repository half: `repo.json` strict and of a version this reader accepts, then `k` there and opening to
    /// this phone's key (`CloudReader::check`).
    fn repository(&self) -> Result<(), Fault> {
        // A marker over the limit is a damaged one (an empty answer), never a failure of the bucket.
        let marker = match self.reader.reads().get_limited("repo.json", REPO_FILE_LIMIT) {
            Err(CloudError::TooLarge) => Some(Vec::new()),
            other => other.map_err(|e| self.fault(&e))?,
        };
        if marker.as_deref().is_some_and(repo::is_newer) {
            return Err(Fault { why: CopyCheckWhy::Refused, refused: Some(CloudWhy::NewerFormat), sent: true });
        }
        // A missing or damaged marker is repaired by the next backup run; until then the bucket is not proved to be a backup
        // of this version.
        if !marker.as_deref().and_then(repo::parse_repo).is_some_and(|r| r.accepted()) {
            return Err(Fault::sent(CopyCheckWhy::RepositoryDamaged));
        }
        match self.reader.check() {
            RepoCheck::Ok { key_object_missing: false } => Ok(()),
            RepoCheck::Ok { key_object_missing: true } => Err(Fault::sent(CopyCheckWhy::RepositoryDamaged)),
            RepoCheck::Refused(why) => Err(Fault { why: CopyCheckWhy::Refused, refused: Some(why), sent: true }),
            RepoCheck::Unreachable => Err(Fault::sent(CopyCheckWhy::Unreachable)),
            RepoCheck::Closed => Err(Fault::sent(CopyCheckWhy::Closed)),
        }
    }

    /// The listing of `x/`, then every segment not read yet, fetched from the bucket now: opened, parsed, counted. With `first`
    /// every segment is new. A segment read before and listed no more, or listed with another size, is damage. A request that
    /// failed is a `Fault`, and then nothing of this read is kept: a segment is taken as read only once every new one was
    /// fetched and their entries merged, so the next read asks again.
    fn read_index(&self, lists: &mut Lists, first: bool) -> Result<CopyCheckStats, Fault> {
        let mut names: Vec<(String, u64)> = Vec::new();
        let (mut strays, mut cut) = (0usize, false);
        let mut token: Option<String> = None;
        let mut tokens = HashSet::new();
        let (mut pages, mut listed) = (0u32, 0usize);
        'listing: loop {
            self.gate()?;
            let page = self.reader.reads().list_page(X, LIST_PAGE, token.as_deref()).map_err(|e| self.fault(&e))?;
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
            // More segments follow and there is no token to ask for them with: nothing is answered from a part of the list.
            if page.unfinished {
                cut = true;
            }
            if let Some(t) = &token {
                let ends = t.encode_utf16().count() > MAX_TOKEN || {
                    pages += 1;
                    pages >= MAX_LIST_PAGES
                } || listed >= MAX_LISTED
                    || !tokens.insert(t.clone());
                if ends {
                    cut = true;
                    token = None;
                }
            }
            if token.is_none() {
                break;
            }
        }
        let listed_now: HashMap<&str, u64> = names.iter().map(|(n, s)| (n.as_str(), *s)).collect();
        // A segment read before that is gone or of another size now: what it held cannot be told any more.
        let mut unreadable = lists.seen.iter().filter(|(name, size)| listed_now.get(name.as_str()) != Some(*size)).count();
        let (mut bad_lines, mut newer) = (0usize, 0usize);
        let mut distinct = HashSet::new();
        let fresh: Vec<&(String, u64)> = names.iter().filter(|(n, _)| distinct.insert(n.as_str())).filter(|(n, s)| first || lists.seen.get(n) != Some(s)).collect();
        let mut read_now: Vec<Segment2> = Vec::new();
        for (name, size) in &fresh {
            self.gate()?;
            let Some(seg) = self.segment(name, *size)? else {
                unreadable += 1;
                continue;
            };
            bad_lines += seg.malformed;
            newer += seg.newer;
            read_now.push(seg);
        }
        for seg in &read_now {
            lists.seqs.push(seg.seq);
            lists.replaced.extend(seg.replaces.iter().filter(|n| **n != seg.seq));
        }
        let wanted = |id: &str| self.wanted.as_ref().is_none_or(|w| w.contains(&format!("{OBJECT}{id}")));
        for seg in read_now {
            // A segment another one replaces is not read for its entries or its tombstones (no compaction writes one yet).
            if lists.replaced.contains(&seg.seq) {
                continue;
            }
            for e in seg.entries {
                if wanted(&e.id) {
                    lists.lines.entry(e.id.clone()).or_default().push(e);
                }
            }
            for t in seg.tombstones {
                if wanted(&t.id) {
                    let at = lists.tombstones.entry(t.id).or_insert(t.at_ms);
                    *at = (*at).max(t.at_ms);
                }
            }
        }
        // Only now, with all of them in: a read cut short by a failure (above) marked none, so none is skipped next time.
        for (name, size) in fresh {
            lists.seen.insert(name.clone(), *size);
        }
        let max = lists.seqs.iter().copied().max().unwrap_or(0);
        let numbers: HashSet<u32> = lists.seqs.iter().chain(lists.replaced.iter()).copied().collect();
        let gaps = max as usize - numbers.iter().filter(|n| (1..=max).contains(*n)).count();
        let duplicate_seqs = lists.seqs.len() - lists.seqs.iter().collect::<HashSet<_>>().len();
        Ok(CopyCheckStats { segments: names.len() + strays, unreadable, gaps, bad_lines, newer_lines: newer, cut, strays, duplicate_seqs })
    }

    /// One segment fetched now and opened: `None` when it is not there, not ours or does not open (unreadable).
    fn segment(&self, name: &str, size: u64) -> Result<Option<Segment2>, Fault> {
        if size > MAX_SEGMENT || format::plain_length(KIND_INDEX, size).is_err() {
            return Ok(None);
        }
        let sealed = match self.reader.reads().get_limited(&format!("{X}{name}"), MAX_SEGMENT) {
            Err(CloudError::TooLarge) if !self.reader.closed() => return Ok(None),
            other => other.map_err(|e| self.fault(&e))?,
        };
        let Some(sealed) = sealed else { return Ok(None) };
        let Ok(id) = format::name_id(name) else { return Ok(None) };
        match self.reader.open_small(KIND_INDEX, &id, &sealed) {
            // By the format 2 rules: a tombstone is read (it is neither damage nor a line this reader skips), and a line it
            // cannot read is counted.
            Ok(plain) => Ok(index_view::parse_segment(&plain)),
            Err(OpenFail::Damaged) => Ok(None),
            Err(OpenFail::Closed) => Err(Fault::sent(CopyCheckWhy::Closed)),
        }
    }

    /// The copy at `object_path` (`o/<id>`) of a file of `size` bytes: `Whole` with the entry's hash only when guards 3, 5 and
    /// 6 hold. Any doubt is another answer and keeps the photo. `stop` is asked before each window of the read-back: true ends
    /// it there, `NotChecked`. Every answer of the read-back must carry the same `ETag` (or none): another one partway is an
    /// object written again while it was read, not checked. That `ETag` is `tag_of` after a `Whole`. Blocking.
    pub fn verify(&self, object_path: &str, size: u64, stop: &(dyn Fn() -> bool + Sync)) -> BucketCopy {
        lock(&self.read_backs).remove(object_path);
        let Some(id) = id_of(object_path) else { return BucketCopy::Missing };
        if self.spoiled.load(Ordering::SeqCst) || self.reader.closed() {
            return BucketCopy::NotChecked;
        }
        if self.wanted.as_ref().is_some_and(|w| !w.contains(object_path)) {
            return BucketCopy::NotChecked;
        }
        if self.reader.lost_ids.contains(id) {
            return BucketCopy::Missing;
        }
        let Some(entry) = lock(&self.lists).entry_of(id) else { return BucketCopy::Missing };
        if entry.size != size {
            return BucketCopy::OtherSize { size: entry.size };
        }
        let Some(hash) = entry.sha256.clone().filter(|_| !entry.rebuilt) else { return BucketCopy::NoHash };
        if self.reader.gate(false).is_some() {
            return BucketCopy::NotChecked;
        }
        let answered: Mutex<HashSet<Option<String>>> = Mutex::default();
        let fetch = |from: u64, to: u64| -> Result<RangedAnswer, ChunkError> {
            let answer = self.reader.reads().get_ranged(object_path, from, to).map_err(|e| self.refusal(&e))?;
            lock(&answered).insert(etag_of(answer.etag.as_deref()));
            Ok(answer)
        };
        let mut parts = Vec::new();
        // Read now, never the phone's kept head: no store is given. The bytes read must be the entry's: the caller compares
        // that hash with the file's own, read fresh on the phone.
        let read = chunks::head(&self.reader, id, size, &fetch).and_then(|obj| self.content_hash(&obj, &fetch, stop, &mut parts));
        let read = match read {
            Ok(read) => read,
            Err(ChunkError::Damaged) => return BucketCopy::NotSame,
            Err(ChunkError::Missing) => return BucketCopy::Missing,
            Err(_) => return BucketCopy::NotChecked,
        };
        let mut answered = answered.into_inner().unwrap_or_else(PoisonError::into_inner);
        // Another ETag partway: what was read is not known to be one object.
        if answered.len() > 1 {
            return BucketCopy::NotChecked;
        }
        if read.as_ref().is_some_and(|r| !r.eq_ignore_ascii_case(&hash)) {
            return BucketCopy::NotSame;
        }
        let seen = ReadBackSeen { whole: read.is_some(), tag: answered.drain().next().flatten(), parts: if read.is_some() { Vec::new() } else { parts } };
        lock(&self.read_backs).insert(object_path.to_owned(), seen);
        BucketCopy::Whole(WholeCopy { size: entry.size, sha256: read.unwrap_or(hash) })
    }

    /// A failed ranged read as `verify` weighs it (Kotlin `CloudChunks.ask`, then `verify`'s own catches): a 416 is an object
    /// shorter than the list says (damage), a 404 of the object is `Missing`, a body longer than asked, a refusal, the
    /// network or a closed check is not checked.
    fn refusal(&self, e: &CloudError) -> ChunkError {
        match e {
            _ if self.reader.closed() => ChunkError::Closed,
            CloudError::Refused { status: 404, .. } => ChunkError::Missing,
            _ => ChunkError::of_cloud(e, false),
        }
    }

    /// Guard 5's read-back of `obj`, every byte from the bucket now (no store): read whole up to `whole_up_to` (or `in_full`),
    /// every chunk opened with its own counter and tag, and the SHA-256 of the plain bytes is returned (lower-case hex); a
    /// bigger object is spot-checked, its first and last chunk opened and their plain bytes' hashes added to `parts`, and
    /// `None` is returned (nothing of the whole was hashed).
    fn content_hash(&self, obj: &ChunkedObject, fetch: &RangeFetch<'_>, stop: &(dyn Fn() -> bool + Sync), parts: &mut Vec<ReadPart>) -> Result<Option<String>, ChunkError> {
        let n = obj.chunk_count();
        if !self.read_back.spot_checks(obj.size) {
            let mut digest = ContentHasher::new(obj.size);
            let mut first = 0;
            while first < n {
                self.go_on(stop)?;
                chunks::window(&self.reader, obj, first, PHOTO_WINDOW, fetch, &mut |_, plain| digest.push(plain))?;
                first += u64::from(PHOTO_WINDOW);
            }
            return digest.finish().map(Some).map_err(|_| ChunkError::Damaged);
        }
        for i in [0, n - 1] {
            self.go_on(stop)?;
            chunks::window(&self.reader, obj, i, 1, fetch, &mut |index, plain| parts.push(ReadPart { offset: index * CHUNK, length: plain.len() as u32, sha256: sha256_hex(plain) }))?;
        }
        Ok(None)
    }

    /// Before each window of a read-back: not stopped, and still on an unmetered network.
    fn go_on(&self, stop: &(dyn Fn() -> bool + Sync)) -> Result<(), ChunkError> {
        if stop() {
            return Err(ChunkError::Closed);
        }
        if self.reader.gate(false).is_some() {
            return Err(ChunkError::Offline);
        }
        Ok(())
    }

    /// The provider's `ETag` of the bytes the last `verify` of `object_path` read back, when it said `Whole` and every answer
    /// gave the same one; `None` when the provider gave none. A caller that keeps it passes it to a later check's looks.
    pub fn tag_of(&self, object_path: &str) -> Option<String> {
        lock(&self.read_backs).get(object_path).and_then(|r| r.tag.clone())
    }

    /// What the last `verify` of `object_path` read back, when it answered `Whole`: read whole or spot-checked, and the parts.
    pub fn read_back_of(&self, object_path: &str) -> Option<ReadBackSeen> {
        lock(&self.read_backs).get(object_path).cloned()
    }

    /// The last look before a move (guard 6): the segments new since the last read (any damage or newer line in them, a
    /// segment gone, or a request for the list that failed makes every answer `NotChecked`, and so does every later answer of
    /// this check), each object's entry still live with `expected`'s size and hash, and a `HEAD` of it with exactly the length
    /// that size makes and the `ETag` the read-back was answered with. `tags`: object path to the `ETag` its read-back gave
    /// (`tag_of`), kept by the caller across checks (this check's own when not given). Blocking.
    ///
    /// `strict`: the look that stands in for a read-back (Free up space's Quick check). An object then counts only with a tag
    /// given for it in `tags`, of the form a write's checksum has, the very same one on the `HEAD`, not a weak one (`W/`), and
    /// in the provider's standard storage class. Anything else is `NotChecked`, never there.
    pub fn look(&self, expected: &HashMap<String, WholeCopy>, tags: &HashMap<String, String>, strict: bool) -> HashMap<String, BucketLook> {
        let none = || expected.keys().map(|p| (p.clone(), BucketLook::NotChecked)).collect();
        if self.spoiled.load(Ordering::SeqCst) || self.reader.closed() {
            return none();
        }
        let mut lists = lock(&self.lists);
        let again = match self.gate().and_then(|()| self.read_index(&mut lists, false)) {
            Ok(again) => again,
            Err(f) => {
                // A request of the list that failed: what the bucket held then is not known, so nothing later vouches for a
                // copy. A gate that refused sent nothing, and the next read asks for every new segment again.
                if f.sent {
                    self.spoiled.store(true, Ordering::SeqCst);
                }
                self.log.i(TAG.to_owned(), format!("look: {:?}, spoiled {}", f.why, self.spoiled.load(Ordering::SeqCst)));
                return none();
            }
        };
        if again.damaged() {
            self.spoiled.store(true, Ordering::SeqCst);
            self.log.i(TAG.to_owned(), format!("look: the list changed, {}", counts(&again)));
            return none();
        }
        expected.iter().map(|(path, want)| (path.clone(), self.look_at(&lists, path, want, tags, strict))).collect()
    }

    fn look_at(&self, lists: &Lists, path: &str, want: &WholeCopy, tags: &HashMap<String, String>, strict: bool) -> BucketLook {
        let Some(id) = id_of(path) else { return BucketLook::Missing };
        if self.wanted.as_ref().is_some_and(|w| !w.contains(path)) {
            return BucketLook::NotChecked;
        }
        if self.reader.lost_ids.contains(id) {
            return BucketLook::Missing;
        }
        let Some(entry) = lists.entry_of(id) else { return BucketLook::Missing };
        if !same_entry(&entry, want) {
            return BucketLook::OtherSize;
        }
        match self.head_of(path, want) {
            Ok(head) if strict => same_write_strict(path, &head, tags),
            Ok(head) => self.same_write(path, &head, tags),
            Err(look) => look,
        }
    }

    /// The `HEAD` both looks make: the object there, with exactly the length `want`'s size makes. `Err`: what the look says
    /// when it is not.
    fn head_of(&self, path: &str, want: &WholeCopy) -> Result<S3Head, BucketLook> {
        if self.reader.gate(false).is_some() {
            return Err(BucketLook::NotChecked);
        }
        // A `HEAD` that failed, or one without a length, proves nothing.
        let head = self.reader.reads().head(path).map_err(|_| BucketLook::NotChecked)?.ok_or(BucketLook::Missing)?;
        if head.size != object_length(want.size) {
            return Err(BucketLook::OtherSize);
        }
        Ok(head)
    }

    /// The object a `HEAD` found, of the right length, against the `ETag` its read-back was answered with (`tags`, else this
    /// check's own): `There` when it is the same, or when none was kept (a provider that gives none: the length alone
    /// decides); `OtherSize` when it is another one (the object was written again since); `NotChecked` when one was kept and
    /// the `HEAD` gave none.
    fn same_write(&self, path: &str, head: &S3Head, tags: &HashMap<String, String>) -> BucketLook {
        let Some(kept) = etag_of(tags.get(path).map(String::as_str)).or_else(|| self.tag_of(path)) else { return BucketLook::There };
        let Some(now) = etag_of(head.etag.as_deref()) else { return BucketLook::NotChecked };
        if now == kept { BucketLook::There } else { BucketLook::OtherSize }
    }

    /// The look after a move (guard 6), which is never silent: a `HEAD` of every object **whatever the state of the list**,
    /// because a definite answer needs no list. No object is `Missing`, another length `OtherSize`. `There` only when the new
    /// segments read whole too and the entry is still live with `expected`'s size and hash. `NotChecked` only when no `HEAD`
    /// could be made (the network, a closed check) or when the list cannot vouch for an object of the right length. The
    /// `ETag` is compared as `look` does: another one is `OtherSize` whatever the list. Blocking.
    pub fn look_after(&self, expected: &HashMap<String, WholeCopy>, tags: &HashMap<String, String>) -> HashMap<String, BucketLook> {
        if self.reader.closed() {
            return expected.keys().map(|p| (p.clone(), BucketLook::NotChecked)).collect();
        }
        let mut lists = lock(&self.lists);
        let listed = !self.spoiled.load(Ordering::SeqCst)
            && match self.gate().and_then(|()| self.read_index(&mut lists, false)) {
                Ok(again) => {
                    if again.damaged() {
                        self.spoiled.store(true, Ordering::SeqCst);
                        self.log.i(TAG.to_owned(), format!("lookAfter: the list changed, {}", counts(&again)));
                    }
                    !again.damaged()
                }
                Err(f) => {
                    if f.sent {
                        self.spoiled.store(true, Ordering::SeqCst);
                    }
                    self.log.i(TAG.to_owned(), format!("lookAfter: {:?}, spoiled {}", f.why, self.spoiled.load(Ordering::SeqCst)));
                    false
                }
            };
        expected.iter().map(|(path, want)| (path.clone(), self.after_at(&lists, path, want, listed, tags))).collect()
    }

    fn after_at(&self, lists: &Lists, path: &str, want: &WholeCopy, listed: bool, tags: &HashMap<String, String>) -> BucketLook {
        let Some(id) = id_of(path) else { return BucketLook::Missing };
        let head = match self.head_of(path, want) {
            Ok(head) => head,
            Err(look) => return look,
        };
        let write = self.same_write(path, &head, tags);
        if write != BucketLook::There {
            return write;
        }
        // The object is there with the right length: only a list read whole now says it is still this file's.
        if !listed || self.wanted.as_ref().is_some_and(|w| !w.contains(path)) {
            return BucketLook::NotChecked;
        }
        if self.reader.lost_ids.contains(id) {
            return BucketLook::Missing;
        }
        let Some(entry) = lists.entry_of(id) else { return BucketLook::Missing };
        if same_entry(&entry, want) { BucketLook::There } else { BucketLook::OtherSize }
    }

    /// Ends every request of this check at once and for good, and wipes its keys.
    pub fn close(&self) {
        self.reader.close();
    }

    /// A `CopyCheck` of `repository` now (docs/CLOUD_DELETE.md section 11), over a read-only session of it
    /// (`Repository::check_reader`, which has no way to write). `cancel` (the caller's scope) ends every request of it; `close`
    /// ends it for good. Unmetered only. Reads `repo.json`, `k` and every index segment: blocking. `wanted`: the object paths
    /// the caller will ask about (`None`: all). `read_back`: how much of each object `verify` reads back.
    pub fn of(repository: &Repository, link: Arc<dyn LinkSource>, cancel: Arc<Cancel>, wanted: Option<HashSet<String>>, log: Arc<dyn Log>, read_back: CopyReadBack) -> Result<CopyCheck, Cannot> {
        let reader = repository.check_reader(link, cancel).map_err(|why| Cannot { why: CopyCheckWhy::Refused, refused: Some(why) })?;
        let check = CopyCheck::over(reader, wanted, log, read_back);
        match check.open() {
            None => Ok(check),
            Some(cannot) => {
                check.close();
                Err(cannot)
            }
        }
    }

    /// Why a `CopyCheck` of `repository` could not be made now, from `repo.json` and the key object alone (no index is read):
    /// what Free up space asks before it starts. `None` when they are this phone's backup and the network is unmetered.
    pub fn refusal_of(repository: &Repository, link: Arc<dyn LinkSource>, cancel: Arc<Cancel>, log: Arc<dyn Log>) -> Option<Cannot> {
        let reader = match repository.check_reader(link, cancel) {
            Ok(reader) => reader,
            Err(why) => return Some(Cannot { why: CopyCheckWhy::Refused, refused: Some(why) }),
        };
        let check = CopyCheck::over(reader, Some(HashSet::new()), log, CopyReadBack::default());
        let cannot = check.probe();
        check.close();
        cannot
    }
}

fn counts(read: &CopyCheckStats) -> String {
    format!("unreadable {}, gaps {}, bad lines {}, newer {}", read.unreadable, read.gaps, read.bad_lines, read.newer_lines)
}

/// `same_write` for a look that stands in for a read-back: no tag kept, a tag of another form, a weak tag or none on the
/// `HEAD`, or an object outside the standard storage class is `NotChecked`; another strict tag is `OtherSize`.
fn same_write_strict(path: &str, head: &S3Head, tags: &HashMap<String, String>) -> BucketLook {
    let Some(kept) = tags.get(path).filter(|t| is_checksum_tag(t)) else { return BucketLook::NotChecked };
    if !head.standard() {
        return BucketLook::NotChecked;
    }
    let Some(raw) = head.etag.as_deref().map(kotlin_trim) else { return BucketLook::NotChecked };
    if raw.starts_with("W/") {
        return BucketLook::NotChecked;
    }
    let now = raw.trim_matches('"');
    if !is_checksum_tag(now) {
        return BucketLook::NotChecked;
    }
    if now == kept { BucketLook::There } else { BucketLook::OtherSize }
}
