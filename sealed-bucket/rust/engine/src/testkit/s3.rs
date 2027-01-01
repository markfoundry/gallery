//! Stream S3's own fakes (only S3 edits this file): Kotlin BackupFixtures' `MemoryLedger` and `MemoryPhone`, and the
//! thumbnail maker CloudRig uses.

use crate::ports::{BackupRecord, BackupRemoved, BackupRun, BackupSkip, BackupSource, FileStat, Ledger, PortError, SourceReader, ThumbnailMaker};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::atomic::{AtomicI64, AtomicUsize, Ordering};
use std::sync::{Mutex, MutexGuard, PoisonError};

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

#[derive(Default)]
struct Books {
    records: HashMap<String, BTreeMap<String, BackupRecord>>,
    runs: HashMap<String, BackupRun>,
    skips: HashMap<String, BTreeMap<String, BackupSkip>>,
    finishes: HashMap<String, Vec<u8>>,
    gone: HashMap<String, BTreeMap<String, BackupRemoved>>,
    written: usize,
}

/// The ledger in memory. `full_after_records`: writes after that many records fail like a full phone; `room`: `has_room`;
/// `refusing`: every write with a declared error fails for a reason that is not room (a locked database).
pub struct MemoryLedger {
    books: Mutex<Books>,
    pub full_after_records: Mutex<Option<usize>>,
    pub room: std::sync::atomic::AtomicBool,
    pub refusing: std::sync::atomic::AtomicBool,
}

impl Default for MemoryLedger {
    fn default() -> MemoryLedger {
        MemoryLedger { books: Mutex::new(Books::default()), full_after_records: Mutex::new(None), room: std::sync::atomic::AtomicBool::new(true), refusing: std::sync::atomic::AtomicBool::new(false) }
    }
}

impl MemoryLedger {
    pub fn new() -> MemoryLedger {
        MemoryLedger::default()
    }

    pub fn row(&self, target: &str, key: &str) -> Option<BackupRecord> {
        lock(&self.books).records.get(target).and_then(|r| r.get(key)).cloned()
    }

    fn refused(&self) -> Result<(), PortError> {
        if self.refusing.load(std::sync::atomic::Ordering::SeqCst) {
            return Err(PortError::Failed { what: "locked".to_owned() });
        }
        Ok(())
    }
}

impl Ledger for MemoryLedger {
    fn records(&self, target: String) -> Vec<BackupRecord> {
        lock(&self.books).records.get(&target).map(|r| r.values().cloned().collect()).unwrap_or_default()
    }

    fn record(&self, target: String, record: BackupRecord) -> Result<(), PortError> {
        self.refused()?;
        let mut b = lock(&self.books);
        if lock(&self.full_after_records).is_some_and(|n| b.written >= n) {
            return Err(PortError::Full);
        }
        b.written += 1;
        // A new copy of the file: what was said of its deleted one no longer holds.
        if let Some(g) = b.gone.get_mut(&target) {
            g.remove(&record.key);
        }
        b.records.entry(target).or_default().insert(record.key.clone(), record);
        Ok(())
    }

    fn last_run(&self, target: String) -> Option<BackupRun> {
        lock(&self.books).runs.get(&target).copied()
    }

    fn set_last_run(&self, target: String, run: BackupRun) {
        lock(&self.books).runs.insert(target, run);
    }

    fn skipped(&self, target: String) -> Vec<BackupSkip> {
        lock(&self.books).skips.get(&target).map(|r| r.values().cloned().collect()).unwrap_or_default()
    }

    fn skip(&self, target: String, skip: BackupSkip) {
        lock(&self.books).skips.entry(target).or_default().insert(skip.key.clone(), skip);
    }

    fn last_finish(&self, target: String) -> Option<Vec<u8>> {
        lock(&self.books).finishes.get(&target).cloned()
    }

    fn set_finish(&self, target: String, finish: Vec<u8>) {
        lock(&self.books).finishes.insert(target, finish);
    }

    fn mark_finish_shown(&self, target: String, at_ms: i64) {
        let mut b = lock(&self.books);
        let Some(bytes) = b.finishes.get(&target) else { return };
        if let Some(shown) = crate::backup::endings::decode(bytes, &target).and_then(|f| f.shown_if_written_at(at_ms)) {
            b.finishes.insert(target, crate::backup::endings::encode(&shown));
        }
    }

    fn has_room(&self) -> bool {
        self.room.load(Ordering::SeqCst)
    }

    fn clear(&self, target: String) {
        let mut b = lock(&self.books);
        b.records.remove(&target);
        b.runs.remove(&target);
        b.skips.remove(&target);
        b.finishes.remove(&target);
        b.gone.remove(&target);
    }

    fn forget(&self, target: String, key: String) {
        if let Some(r) = lock(&self.books).records.get_mut(&target) {
            r.remove(&key);
        }
    }

    fn removed(&self, target: String) -> Vec<BackupRemoved> {
        lock(&self.books).gone.get(&target).map(|r| r.values().cloned().collect()).unwrap_or_default()
    }

    fn mark_removed(&self, target: String, dest: String, at_ms: i64) -> Result<u32, PortError> {
        self.refused()?;
        let mut b = lock(&self.books);
        let rows: Vec<BackupRecord> = b.records.get(&target).map(|r| r.values().filter(|r| r.dest_path == dest).cloned().collect()).unwrap_or_default();
        for r in &rows {
            b.records.entry(target.clone()).or_default().remove(&r.key);
            let gone = BackupRemoved { key: r.key.clone(), size_bytes: r.size_bytes, modified_ms: r.modified_ms, dest_path: dest.clone(), at_ms, again: false };
            b.gone.entry(target.clone()).or_default().insert(r.key.clone(), gone);
        }
        Ok(rows.len() as u32)
    }

    fn record_removed(&self, target: String, removed: BackupRemoved) -> Result<(), PortError> {
        self.refused()?;
        lock(&self.books).gone.entry(target).or_default().insert(removed.key.clone(), removed);
        Ok(())
    }

    fn unremove(&self, target: String, dest: String) -> Result<u32, PortError> {
        self.refused()?;
        let mut b = lock(&self.books);
        let rows: Vec<BackupRemoved> = b.gone.get(&target).map(|r| r.values().filter(|r| r.dest_path == dest).cloned().collect()).unwrap_or_default();
        for r in &rows {
            b.gone.entry(target.clone()).or_default().remove(&r.key);
            let back = BackupRecord { key: r.key.clone(), size_bytes: r.size_bytes, modified_ms: r.modified_ms, dest_path: dest.clone(), at_ms: r.at_ms, sha256: None, copy_tag: None };
            b.records.entry(target.clone()).or_default().entry(r.key.clone()).or_insert(back);
        }
        Ok(rows.len() as u32)
    }
}

struct File {
    bytes: Vec<u8>,
    modified: i64,
    generation: i64,
}

/// The phone's library in memory (Kotlin `MemoryPhone`): files by id, read by range, each read counted.
#[derive(Default)]
pub struct MemoryPhone {
    files: Mutex<HashMap<i64, File>>,
    generation: AtomicI64,
    /// Files that cannot be opened now.
    pub unreadable: Mutex<HashSet<i64>>,
    /// Files whose size and time the library cannot say now.
    pub unknown: Mutex<HashSet<i64>>,
    /// Reads of the first byte of a file, by id, in order.
    pub opens: Mutex<Vec<i64>>,
    pub reads: AtomicUsize,
}

/// The id a source's address carries (`phone://<id>`).
pub fn id_of(s: &BackupSource) -> i64 {
    s.uri.strip_prefix("phone://").and_then(|n| n.parse().ok()).unwrap_or(-1)
}

impl MemoryPhone {
    pub fn new() -> MemoryPhone {
        MemoryPhone::default()
    }

    /// Kotlin `MemoryPhone.add` with its defaults: `IMG_<id>.jpg` in `DCIM/Camera/`, the bytes made from the id.
    pub fn add(&self, id: i64, size: usize) -> BackupSource {
        self.add_as(id, &format!("IMG_{id}.jpg"), "DCIM/Camera/", size, 1_700_000_000_000 + id * 1000)
    }

    pub fn add_as(&self, id: i64, name: &str, path: &str, size: usize, modified_ms: i64) -> BackupSource {
        let bytes = (0..size).map(|i| (i as i64 * 31 + id) as u8).collect();
        let generation = self.generation.fetch_add(1, Ordering::SeqCst) + 1;
        lock(&self.files).insert(id, File { bytes, modified: modified_ms, generation });
        BackupSource {
            key: format!("{path}{name}"),
            name: name.to_owned(),
            relative_path: path.to_owned(),
            size_bytes: size as u64,
            modified_ms,
            taken_ms: 1_798_106_400_000 - id * 1000,
            mime: "image/jpeg".to_owned(),
            width: 0,
            height: 0,
            uri: format!("phone://{id}"),
            media_id: id,
            untyped: false,
        }
    }

    /// The file of `id` written over with `bytes` (an edit after the library was read), keeping its time.
    pub fn put(&self, id: i64, bytes: Vec<u8>) {
        let generation = self.generation.fetch_add(1, Ordering::SeqCst) + 1;
        if let Some(f) = lock(&self.files).get_mut(&id) {
            f.bytes = bytes;
            f.generation = generation;
        }
    }

    /// Kotlin `MemoryPhone.edit` with a time: the file written over and its time moved to `modified_ms`.
    pub fn edit(&self, id: i64, bytes: Vec<u8>, modified_ms: i64) {
        self.put(id, bytes);
        if let Some(f) = lock(&self.files).get_mut(&id) {
            f.modified = modified_ms;
        }
    }

    /// The bytes of `id` with the first one changed (a write in place: same size and time).
    pub fn flip_first(&self, id: i64) {
        let mut b = self.content(id);
        b[0] = b[0].wrapping_add(1);
        self.put(id, b);
    }

    pub fn content(&self, id: i64) -> Vec<u8> {
        lock(&self.files).get(&id).map(|f| f.bytes.clone()).unwrap_or_default()
    }

    pub fn opened(&self, id: i64) -> usize {
        lock(&self.opens).iter().filter(|o| **o == id).count()
    }
}

impl SourceReader for MemoryPhone {
    fn read(&self, source: BackupSource, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        let id = id_of(&source);
        if lock(&self.unreadable).contains(&id) {
            return Ok(None);
        }
        if offset == 0 {
            lock(&self.opens).push(id);
        }
        self.reads.fetch_add(1, Ordering::SeqCst);
        let files = lock(&self.files);
        let Some(f) = files.get(&id) else { return Ok(None) };
        let from = (offset as usize).min(f.bytes.len());
        let to = from.saturating_add(len as usize).min(f.bytes.len());
        Ok(Some(f.bytes[from..to].to_vec()))
    }

    fn stat(&self, source: BackupSource) -> Option<FileStat> {
        let id = id_of(&source);
        if lock(&self.unknown).contains(&id) {
            return None;
        }
        lock(&self.files).get(&id).map(|f| FileStat { size_bytes: f.bytes.len() as u64, modified_ms: f.modified, generation: f.generation })
    }
}

/// A thumbnail maker that gives the same five bytes for every file (CloudRig's default), or none.
pub struct Thumbs(pub Option<Vec<u8>>);

impl ThumbnailMaker for Thumbs {
    fn thumbnail(&self, _source: BackupSource) -> Option<Vec<u8>> {
        self.0.clone()
    }
}
