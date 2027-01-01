//! Stream S5's own fakes (only S5 edits this file): the phone's library in memory as MediaStore would answer a restore
//! (Kotlin `FakeRestorePhone`), a bucket of plain chunks with faults (the restore's `BucketReader`), a ledger, a list, a
//! stop switch and a state log.

use crate::entry::{CloudEntry, Fingerprint};
use crate::error::OpenWhy;
use crate::ports::{BackupRecord, BackupRun, BackupSkip, BackupSource, Ledger, PhoneRow, PhoneSide, PortError, PublishedRow, RowState, View};
use crate::restore::engine::{BucketReader, ChunkedObject, ListError, ReadFailure, RepoCheck, RestoreList, RestoreStop, RestoreStops, RestoreWatch, WindowError, CHUNK};
use crate::restore::job::RestoreState;
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::{Mutex, MutexGuard, PoisonError};

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// A file of the fake library.
#[derive(Debug, Clone)]
pub struct Item {
    pub row: PhoneRow,
    pub bytes: Vec<u8>,
    /// The view an app without location access gets (a photo with a location).
    pub redacted: Option<Vec<u8>>,
    pub mime: String,
}

/// A hidden pending row: what was written and what of it was synced.
#[derive(Debug, Clone)]
pub struct Pending {
    pub folder: String,
    pub name: String,
    pub mime: String,
    pub taken_ms: i64,
    pub bytes: Vec<u8>,
    pub synced: usize,
    /// The file's time, when one was set (`keep_date`): the publish takes it as DATE_MODIFIED (whole seconds).
    pub time_ms: Option<i64>,
}

/// A row to add (the Kotlin `add` defaults).
pub struct Add {
    pub name: String,
    pub bytes: Vec<u8>,
    pub folder: String,
    pub modified_ms: i64,
    pub taken_ms: i64,
    pub trashed: bool,
    pub redacted: Option<Vec<u8>>,
    pub mime: String,
    pub id: Option<i64>,
}

impl Add {
    pub fn new(name: &str, bytes: &[u8]) -> Add {
        Add {
            name: name.to_owned(),
            bytes: bytes.to_vec(),
            folder: "DCIM/Camera/".to_owned(),
            modified_ms: 1_700_000_000_000,
            taken_ms: 1_690_000_000_000,
            trashed: false,
            redacted: None,
            mime: "image/jpeg".to_owned(),
            id: None,
        }
    }
}

/// Everything the fake phone holds and every switch; reach it with `FakePhone::with`.
pub struct PhoneState {
    pub items: BTreeMap<i64, Item>,
    pub everything: bool,
    pub originals: bool,
    pub next_id: i64,
    /// Every hash read, in order: (media id, view).
    pub reads: Vec<(i64, View)>,
    /// Runs inside a read of a media id, before the bytes are hashed (a test changes or removes the row there).
    pub during_read: Option<Box<dyn FnMut(&mut BTreeMap<i64, Item>, i64, View) + Send>>,
    pub unreadable: HashSet<i64>,
    pub library_fails: bool,
    pub size_query_fails: bool,
    /// `NoLocationAccess` on every original read.
    pub location_lost_on_read: bool,
    pub pending: BTreeMap<String, Pending>,
    /// Published rows by the address they had while hidden.
    pub published: HashMap<String, i64>,
    /// The bytes of every publish, as the row held them then: no unverified file may ever be among them.
    pub publishes: Vec<Vec<u8>>,
    /// Every change the restore made, in order.
    pub events: Vec<String>,
    /// Told each change before it is made; true is a kill there (the phone crashes, the call panics, as a dead process).
    pub on_event: Option<Box<dyn FnMut(&str) -> bool + Send>>,
    pub free: u64,
    pub refused_folders: HashSet<String>,
    pub create_fails: bool,
    pub publish_fails: bool,
    pub date_refused: bool,
    /// Every file time asked for: (address, time).
    pub dates: Vec<(String, i64)>,
    /// The size a publish reads back differs from the file's by this much.
    pub shown_size_off: u64,
    pub cut_ignored: bool,
    /// A write past this many bytes of a pending file fails as a full disk.
    pub full_at: Option<u64>,
    /// Writes fail (not a full disk) past this many bytes of a file.
    pub write_fails_at: Option<u64>,
    pub look_fails: bool,
    pub delete_fails: bool,
    /// A read of a pending file answers this many bytes more than it was asked for (a broken host).
    pub reads_past: usize,
    /// DATE_MODIFIED a publish gives when no file time was set.
    pub now_ms: i64,
    uris: u32,
}

impl Default for PhoneState {
    fn default() -> PhoneState {
        PhoneState {
            items: BTreeMap::new(),
            everything: true,
            originals: true,
            next_id: 100,
            reads: Vec::new(),
            during_read: None,
            unreadable: HashSet::new(),
            library_fails: false,
            size_query_fails: false,
            location_lost_on_read: false,
            pending: BTreeMap::new(),
            published: HashMap::new(),
            publishes: Vec::new(),
            events: Vec::new(),
            on_event: None,
            free: 64 << 30,
            refused_folders: HashSet::new(),
            create_fails: false,
            publish_fails: false,
            date_refused: false,
            dates: Vec::new(),
            shown_size_off: 0,
            cut_ignored: false,
            full_at: None,
            write_fails_at: None,
            look_fails: false,
            delete_fails: false,
            reads_past: 0,
            now_ms: 1_800_000_000_000,
            uris: 1,
        }
    }
}

impl PhoneState {
    pub fn add(&mut self, a: Add) -> PhoneRow {
        assert_eq!(a.modified_ms % 1000, 0, "MediaStore keeps seconds");
        let id = a.id.unwrap_or(self.next_id);
        let row = PhoneRow {
            media_id: id,
            relative_path: a.folder,
            name: a.name,
            size_bytes: a.bytes.len() as u64,
            modified_ms: a.modified_ms,
            generation: 1,
            taken_ms: a.taken_ms,
            trashed: a.trashed,
            video: a.mime.starts_with("video/"),
            untyped: false,
        };
        self.items.insert(id, Item { row: row.clone(), bytes: a.bytes, redacted: a.redacted, mime: a.mime });
        self.next_id = self.next_id.max(id + 1);
        row
    }

    /// The file changed in place (an edit): new bytes, a new modified time, a new generation.
    pub fn edit(&mut self, id: i64, bytes: &[u8], modified_ms: i64) {
        let it = self.items.get_mut(&id).expect("an item");
        it.bytes = bytes.to_vec();
        it.redacted = None;
        it.row.size_bytes = bytes.len() as u64;
        it.row.modified_ms = modified_ms;
        it.row.generation += 1;
    }

    /// What a backup of every folder takes now (the app's selection rule): nothing from Trash and no negative id, whole
    /// seconds, the date taken else the modified time, and a key two files share becomes `key#id` for both.
    pub fn sources(&self) -> Vec<BackupSource> {
        let out: Vec<BackupSource> = self
            .items
            .values()
            .filter(|i| !i.row.trashed && i.row.media_id >= 0)
            .map(|i| {
                let r = &i.row;
                let modified_ms = r.modified_ms / 1000 * 1000;
                BackupSource {
                    key: format!("{}{}", r.relative_path, r.name),
                    name: r.name.clone(),
                    relative_path: r.relative_path.clone(),
                    size_bytes: r.size_bytes,
                    modified_ms,
                    taken_ms: if r.taken_ms > 0 { r.taken_ms } else { modified_ms.max(0) },
                    mime: i.mime.clone(),
                    width: 0,
                    height: 0,
                    uri: format!("content://media/external_primary/images/media/{}", r.media_id),
                    media_id: r.media_id,
                    untyped: r.untyped,
                }
            })
            .collect();
        let mut counts: HashMap<String, usize> = HashMap::new();
        for s in &out {
            *counts.entry(s.key.clone()).or_default() += 1;
        }
        out.into_iter()
            .map(|mut s| {
                if counts[&s.key] > 1 {
                    s.key = format!("{}#{}", s.key, s.media_id);
                }
                s
            })
            .collect()
    }

    /// The row as a publish reads it back, with the key the backup rule gives it.
    pub fn published_row(&self, id: i64) -> PublishedRow {
        let r = &self.items[&id].row;
        let key = self.sources().into_iter().find(|s| s.media_id == id).map(|s| s.key).unwrap_or_default();
        PublishedRow { media_id: r.media_id, relative_path: r.relative_path.clone(), name: r.name.clone(), size_bytes: r.size_bytes, modified_ms: r.modified_ms, key }
    }

    /// The library files whose bytes are `bytes`, out of Trash.
    pub fn copies_of(&self, bytes: &[u8]) -> Vec<PhoneRow> {
        self.items.values().filter(|i| !i.row.trashed && i.bytes == bytes).map(|i| i.row.clone()).collect()
    }

    /// A kill: past what was synced, a pending file holds bytes nobody wrote.
    pub fn crash(&mut self) {
        for p in self.pending.values_mut() {
            p.bytes.truncate(p.synced);
            let mut x = p.synced as u32 | 1;
            for _ in 0..777 {
                x ^= x << 13;
                x ^= x >> 17;
                x ^= x << 5;
                p.bytes.push(x as u8);
            }
        }
    }

    fn event(&mut self, what: &str) {
        if let Some(mut hook) = self.on_event.take() {
            let kill = hook(what);
            self.on_event = Some(hook);
            if kill {
                self.crash();
                panic!("killed at {what}");
            }
        }
        self.events.push(what.to_owned());
    }
}

/// The phone's library in memory, every read counted (Kotlin `FakeRestorePhone`).
#[derive(Default)]
pub struct FakePhone(pub Mutex<PhoneState>);

impl FakePhone {
    pub fn new() -> FakePhone {
        FakePhone::default()
    }

    pub fn with<T>(&self, f: impl FnOnce(&mut PhoneState) -> T) -> T {
        f(&mut lock(&self.0))
    }

    pub fn add(&self, a: Add) -> PhoneRow {
        self.with(|s| s.add(a))
    }
}

impl PhoneSide for FakePhone {
    fn sees_everything(&self) -> bool {
        self.with(|s| s.everything)
    }

    fn reads_originals(&self) -> bool {
        self.with(|s| s.originals)
    }

    fn library(&self) -> Result<Vec<BackupSource>, PortError> {
        self.with(|s| if s.library_fails { Err(PortError::Failed { what: "no answer".into() }) } else { Ok(s.sources()) })
    }

    fn same_size(&self, size_bytes: u64) -> Result<Vec<PhoneRow>, PortError> {
        self.with(|s| {
            if s.size_query_fails {
                return Err(PortError::Failed { what: "no answer".into() });
            }
            Ok(s.items.values().map(|i| i.row.clone()).filter(|r| r.size_bytes == size_bytes).collect())
        })
    }

    fn row(&self, row: PhoneRow) -> Result<Option<PhoneRow>, PortError> {
        Ok(self.with(|s| s.items.get(&row.media_id).map(|i| i.row.clone())))
    }

    fn hash(&self, row: PhoneRow, view: View) -> Result<Fingerprint, PortError> {
        self.with(|s| {
            s.reads.push((row.media_id, view));
            if view == View::Original && s.location_lost_on_read {
                return Err(PortError::NoLocationAccess);
            }
            if s.unreadable.contains(&row.media_id) {
                return Err(PortError::Failed { what: "cannot be read".into() });
            }
            if let Some(mut hook) = s.during_read.take() {
                hook(&mut s.items, row.media_id, view);
                s.during_read = Some(hook);
            }
            let item = s.items.get(&row.media_id).ok_or(PortError::Gone)?;
            let bytes = if view == View::Redacted { item.redacted.clone().unwrap_or_else(|| item.bytes.clone()) } else { item.bytes.clone() };
            Ok(Fingerprint { size: bytes.len() as u64, sha256: gcb_core::hash::sha256_hex(&bytes) })
        })
    }

    fn free_bytes(&self) -> u64 {
        self.with(|s| s.free)
    }

    fn create(&self, entry: CloudEntry) -> Result<String, PortError> {
        self.with(|s| {
            s.event("create");
            if s.create_fails {
                return Err(PortError::Failed { what: "refused".into() });
            }
            let folder = [entry.folder.clone(), format!("Pictures/Restored/{}", entry.folder), "Pictures/Restored/".to_owned()]
                .into_iter()
                .find(|f| !f.is_empty() && !s.refused_folders.contains(f))
                .expect("a folder");
            let uri = format!("content://media/external_primary/images/media/{}", 9000 + s.uris);
            s.uris += 1;
            s.pending.insert(uri.clone(), Pending { folder, name: entry.name, mime: entry.mime, taken_ms: entry.taken_ms, bytes: Vec::new(), synced: 0, time_ms: None });
            Ok(uri)
        })
    }

    fn look(&self, uri: String) -> Result<RowState, PortError> {
        self.with(|s| {
            if s.look_fails {
                return Err(PortError::Failed { what: "no answer".into() });
            }
            if let Some(p) = s.pending.get(&uri) {
                return Ok(RowState::Pending { length: p.bytes.len() as u64 });
            }
            Ok(match s.published.get(&uri) {
                Some(id) if s.items.contains_key(id) => RowState::Published { row: s.published_row(*id) },
                _ => RowState::Gone,
            })
        })
    }

    fn open_pending(&self, uri: String) -> Result<bool, PortError> {
        Ok(self.with(|s| s.pending.contains_key(&uri)))
    }

    fn pending_length(&self, uri: String) -> Result<u64, PortError> {
        self.with(|s| s.pending.get(&uri).map(|p| p.bytes.len() as u64).ok_or(PortError::Gone))
    }

    fn cut(&self, uri: String, length: u64) -> Result<(), PortError> {
        self.with(|s| {
            s.event("cut");
            let ignored = s.cut_ignored;
            let p = s.pending.get_mut(&uri).ok_or(PortError::Gone)?;
            if !ignored {
                p.bytes.truncate(length as usize);
                p.synced = p.synced.min(p.bytes.len());
            }
            Ok(())
        })
    }

    fn read_at(&self, uri: String, offset: u64, len: u64) -> Result<Vec<u8>, PortError> {
        self.with(|s| {
            let p = s.pending.get(&uri).ok_or(PortError::Gone)?;
            let from = (offset as usize).min(p.bytes.len());
            let to = (from + len as usize).min(p.bytes.len());
            let mut part = p.bytes[from..to].to_vec();
            part.extend(std::iter::repeat_n(0xA5, s.reads_past));
            Ok(part)
        })
    }

    fn write_at(&self, uri: String, offset: u64, bytes: Vec<u8>) -> Result<(), PortError> {
        self.with(|s| {
            s.event("write");
            let end = offset + bytes.len() as u64;
            if s.full_at.is_some_and(|f| end > f) {
                return Err(PortError::Full);
            }
            if s.write_fails_at.is_some_and(|f| end > f) {
                return Err(PortError::Failed { what: "the write failed".into() });
            }
            let p = s.pending.get_mut(&uri).ok_or(PortError::Gone)?;
            if end as usize > p.bytes.len() {
                p.bytes.resize(end as usize, 0);
            }
            p.bytes[offset as usize..end as usize].copy_from_slice(&bytes);
            Ok(())
        })
    }

    fn sync(&self, uri: String) -> Result<(), PortError> {
        self.with(|s| {
            s.event("sync");
            let p = s.pending.get_mut(&uri).ok_or(PortError::Gone)?;
            p.synced = p.bytes.len();
            Ok(())
        })
    }

    fn keep_date(&self, uri: String, time_ms: i64) -> bool {
        self.with(|s| {
            s.event("date");
            s.dates.push((uri.clone(), time_ms));
            let refused = s.date_refused;
            match s.pending.get_mut(&uri) {
                Some(p) if !refused => {
                    p.time_ms = Some(time_ms);
                    true
                }
                _ => false,
            }
        })
    }

    fn publish(&self, uri: String) -> Result<PublishedRow, PortError> {
        self.with(|s| {
            s.event("publish");
            let Some(p) = s.pending.get(&uri).cloned() else { return Err(PortError::Failed { what: "no hidden row".into() }) };
            if s.publish_fails {
                return Err(PortError::Failed { what: "refused".into() });
            }
            s.publishes.push(p.bytes.clone());
            s.pending.remove(&uri);
            // MediaStore never overwrites: a name taken in the folder gets " (1)".
            let taken: HashSet<String> = s.items.values().filter(|i| i.row.relative_path.eq_ignore_ascii_case(&p.folder)).map(|i| i.row.name.to_lowercase()).collect();
            let (stem, ext) = match p.name.rfind('.') {
                Some(d) => (&p.name[..d], &p.name[d..]),
                None => (p.name.as_str(), ""),
            };
            let mut name = p.name.clone();
            let mut n = 1;
            while taken.contains(&name.to_lowercase()) {
                name = format!("{stem} ({n}){ext}");
                n += 1;
            }
            let modified_ms = p.time_ms.map_or(s.now_ms, |t| t / 1000 * 1000);
            let row = s.add(Add { folder: p.folder.clone(), modified_ms, taken_ms: p.taken_ms, mime: p.mime.clone(), ..Add::new(&name, &p.bytes) });
            s.published.insert(uri, row.media_id);
            let mut shown = s.published_row(row.media_id);
            shown.size_bytes += s.shown_size_off;
            Ok(shown)
        })
    }

    fn delete(&self, uri: String) -> Result<(), PortError> {
        self.with(|s| {
            s.event("delete");
            if s.delete_fails {
                return Err(PortError::Failed { what: "refused".into() });
            }
            // As Android: only a hidden row of this app goes; a shown one is refused and stays (the PhoneSide contract).
            if s.published.contains_key(&uri) {
                return Err(PortError::Failed { what: "shown".into() });
            }
            s.pending.remove(&uri);
            Ok(())
        })
    }
}

// ------------------------------------------------------------------------------------------------------ the bucket

/// The bucket as a restore reads it, in plain chunks: what each id holds, the faults to answer, and every request.
#[derive(Default)]
pub struct BucketState {
    pub objects: HashMap<String, Vec<u8>>,
    /// Chunks that do not pass their tag: (id, chunk index).
    pub damaged: HashSet<(String, u64)>,
    /// The length an object's own block says, when it is not its bytes' (a damaged object).
    pub block_size: HashMap<String, u64>,
    /// Bytes past the object's end the window hands over (an object longer than its block says).
    pub tail: HashMap<String, Vec<u8>>,
    pub check: Option<RepoCheck>,
    pub gate: Option<OpenWhy>,
    /// Gates allowed before `gate` applies (a network that goes part way).
    pub gates_before: Option<u32>,
    /// Every head and window fails with this (the bucket did not answer, refused, answers that cannot be used).
    pub fails: Option<ReadFailure>,
    /// Windows that work before `fails` applies to them.
    pub windows_before: Option<u32>,
    /// Requests in order: ("check" | "head" | "window", id, first chunk).
    pub requests: Vec<(String, String, u64)>,
}

#[derive(Default)]
pub struct FakeBucket(pub Mutex<BucketState>);

impl FakeBucket {
    pub fn with<T>(&self, f: impl FnOnce(&mut BucketState) -> T) -> T {
        f(&mut lock(&self.0))
    }

    pub fn put(&self, id: &str, plain: &[u8]) {
        self.with(|b| b.objects.insert(id.to_owned(), plain.to_vec()));
    }

    /// Where each window of `id` began (its first chunk), in order.
    pub fn window_starts(&self, id: &str) -> Vec<u64> {
        self.with(|b| b.requests.iter().filter(|(k, i, _)| k == "window" && i == id).map(|(_, _, f)| *f).collect())
    }
}

impl BucketReader for FakeBucket {
    fn check(&self) -> RepoCheck {
        self.with(|b| {
            b.requests.push(("check".into(), String::new(), 0));
            b.check.unwrap_or(RepoCheck::Ok)
        })
    }

    fn gate(&self, allow_metered: bool) -> Option<OpenWhy> {
        let _ = allow_metered;
        self.with(|b| match b.gates_before.as_mut() {
            Some(n) if *n > 0 => {
                *n -= 1;
                None
            }
            _ => b.gate,
        })
    }

    fn head(&self, id: &str, listed_size: u64) -> Result<ChunkedObject, ReadFailure> {
        self.with(|b| {
            b.requests.push(("head".into(), id.to_owned(), 0));
            if let Some(f) = b.fails.filter(|_| b.windows_before.is_none()) {
                return Err(f);
            }
            let plain = b.objects.get(id).ok_or(ReadFailure { why: OpenWhy::Missing, refused: None })?;
            let size = b.block_size.get(id).copied().unwrap_or(plain.len() as u64);
            if size != listed_size {
                return Err(ReadFailure { why: OpenWhy::Damaged, refused: None });
            }
            Ok(ChunkedObject { id: id.to_owned(), size })
        })
    }

    fn window(&self, obj: &ChunkedObject, first: u64, count: u32, sink: &mut dyn FnMut(u64, &[u8]) -> Result<(), PortError>) -> Result<(), WindowError> {
        let (plain, damaged, tail) = self.with(|b| {
            b.requests.push(("window".into(), obj.id.clone(), first));
            if let Some(f) = b.fails {
                match b.windows_before.as_mut() {
                    Some(n) if *n > 0 => *n -= 1,
                    _ => return Err(WindowError::Bucket(f)),
                }
            }
            let plain = b.objects.get(&obj.id).cloned().ok_or(WindowError::Bucket(ReadFailure { why: OpenWhy::Missing, refused: None }))?;
            let damaged: HashSet<u64> = b.damaged.iter().filter(|(i, _)| *i == obj.id).map(|(_, c)| *c).collect();
            Ok((plain, damaged, b.tail.get(&obj.id).cloned().unwrap_or_default()))
        })?;
        let last = obj.chunk_count();
        for i in first..(first + u64::from(count)).min(last) {
            if damaged.contains(&i) {
                return Err(WindowError::Bucket(ReadFailure { why: OpenWhy::Damaged, refused: None }));
            }
            let from = (i * CHUNK) as usize;
            let mut chunk = plain[from.min(plain.len())..((i + 1) * CHUNK).min(plain.len() as u64) as usize].to_vec();
            if i + 1 == last {
                chunk.extend_from_slice(&tail);
            }
            sink(i, &chunk).map_err(WindowError::Phone)?;
        }
        Ok(())
    }
}

// ------------------------------------------------------------------------------------------------------ the rest

/// A ledger in memory (Kotlin `MemoryLedger`), with a switch for a full phone.
#[derive(Default)]
pub struct MemLedger {
    pub rows: Mutex<HashMap<String, BTreeMap<String, BackupRecord>>>,
    pub full: Mutex<bool>,
}

impl MemLedger {
    pub fn rows_of(&self, target: &str) -> Vec<BackupRecord> {
        lock(&self.rows).get(target).map(|m| m.values().cloned().collect()).unwrap_or_default()
    }
}

impl Ledger for MemLedger {
    fn records(&self, target: String) -> Vec<BackupRecord> {
        self.rows_of(&target)
    }
    fn record(&self, target: String, record: BackupRecord) -> Result<(), PortError> {
        if *lock(&self.full) {
            return Err(PortError::Full);
        }
        lock(&self.rows).entry(target).or_default().insert(record.key.clone(), record);
        Ok(())
    }
    fn last_run(&self, _: String) -> Option<BackupRun> {
        None
    }
    fn set_last_run(&self, _: String, _: BackupRun) {}
    fn skipped(&self, _: String) -> Vec<BackupSkip> {
        Vec::new()
    }
    fn skip(&self, _: String, _: BackupSkip) {}
    fn last_finish(&self, _: String) -> Option<Vec<u8>> {
        None
    }
    fn set_finish(&self, _: String, _: Vec<u8>) {}
    fn mark_finish_shown(&self, _: String, _: i64) {}
    fn has_room(&self) -> bool {
        !*lock(&self.full)
    }
    fn clear(&self, target: String) {
        lock(&self.rows).remove(&target);
    }
    fn forget(&self, target: String, key: String) {
        if let Some(m) = lock(&self.rows).get_mut(&target) {
            m.remove(&key);
        }
    }
    // A restore writes copied rows only: this ledger keeps no removed ones.
    fn removed(&self, _: String) -> Vec<crate::ports::BackupRemoved> {
        Vec::new()
    }
    fn mark_removed(&self, _: String, _: String, _: i64) -> Result<u32, PortError> {
        Ok(0)
    }
    fn record_removed(&self, _: String, _: crate::ports::BackupRemoved) -> Result<(), PortError> {
        Ok(())
    }
    fn unremove(&self, _: String, _: String) -> Result<u32, PortError> {
        Ok(0)
    }
}

/// The bucket's list in memory; `fails` answers every look-up with that error.
#[derive(Default)]
pub struct MemList {
    pub entries: Mutex<HashMap<String, CloudEntry>>,
    pub fails: Mutex<Option<ListError>>,
    /// The ids a tombstone decides (deleted from the backup on purpose).
    pub deleted: Mutex<Vec<String>>,
    /// Every id `deleted` was asked of, in order.
    pub asked_deleted: Mutex<Vec<String>>,
}

impl RestoreList for MemList {
    fn entry(&self, id: &str) -> Result<Option<CloudEntry>, ListError> {
        if let Some(e) = *lock(&self.fails) {
            return Err(e);
        }
        Ok(lock(&self.entries).get(id).cloned())
    }

    fn deleted(&self, id: &str) -> bool {
        lock(&self.asked_deleted).push(id.to_owned());
        lock(&self.deleted).iter().any(|d| d == id)
    }
}

/// The run's stop, set by a test.
#[derive(Default)]
pub struct StopSwitch(pub Mutex<Option<RestoreStop>>);

impl StopSwitch {
    pub fn set(&self, stop: Option<RestoreStop>) {
        *lock(&self.0) = stop;
    }
}

impl RestoreStops for StopSwitch {
    fn stop(&self) -> Option<RestoreStop> {
        *lock(&self.0)
    }
}

/// Every state a run told.
#[derive(Default)]
pub struct StateLog(pub Mutex<Vec<RestoreState>>);

impl RestoreWatch for StateLog {
    fn state(&self, state: RestoreState) {
        lock(&self.0).push(state);
    }
}
