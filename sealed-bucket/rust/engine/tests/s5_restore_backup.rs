//! The restore beside S3's real backup over one bucket (Kotlin RestoreThenBackupTest and DuplicateOnThisPhoneTest, design
//! 3.6 and docs/DEDUP.md 3.6): the ledger row a restore writes is what makes the next backup see the restored file as backed
//! up, though its id is not its object's; an edit after the restore is uploaded once; and a file a backup recorded as held by
//! another phone's object is "already on this phone" for that object through the ledger, with no read.

mod common;

use common::s5::{plain, C};
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::backup::engine::{NoControl, NoNotes};
use gcb_engine::cancel::Cancel;
use gcb_engine::entry::{repo, CloudEntry};
use gcb_engine::error::{BackupEnd, RestoreStatus};
use gcb_engine::library::visit::LibraryHost;
use gcb_engine::ports::{BackupRecord, BackupSource, Clock, FileStat, Ledger, Link, LinkSource, Method, NoLog, PortError, SourceReader, Store, StoreEntry};
use gcb_engine::repository::{BackupOptions, BackupParts, Repository};
use gcb_engine::restore::engine::{LedgerOf, LedgerSide, RestoreEngine, RunFlag, PHOTO_WINDOW, SYNC_EVERY};
use gcb_engine::restore::queue::RestoreQueueFile;
use gcb_engine::restore::job::{RestoreRun, RestoreState};
use gcb_engine::restore::local_match::{Found, How, LocalMatch};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::testkit::s3::Thumbs;
use gcb_engine::testkit::s5::{Add, FakePhone, MemLedger, MemList, StopSwitch};
use gcb_engine::testkit::{MemBucket, MemStore, Rig};
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::Arc;

struct Wifi;

impl LinkSource for Wifi {
    fn link(&self) -> Link {
        Link::Unmetered
    }
}

/// The phone's files as a backup reads them, by range.
struct PhoneFiles(Arc<FakePhone>);

impl SourceReader for PhoneFiles {
    fn read(&self, source: BackupSource, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        Ok(self.0.with(|p| {
            p.items.get(&source.media_id).map(|i| {
                let from = (offset as usize).min(i.bytes.len());
                let to = (offset.saturating_add(len) as usize).min(i.bytes.len());
                i.bytes[from..to].to_vec()
            })
        }))
    }

    fn stat(&self, source: BackupSource) -> Option<FileStat> {
        self.0.with(|p| p.items.get(&source.media_id).map(|i| FileStat { size_bytes: i.bytes.len() as u64, modified_ms: i.row.modified_ms, generation: i.row.generation }))
    }
}

/// One bucket with `repo.json` and `k` for a key and code made at run time.
/// `Repository::back_up` and a restore run take the process's one run flag: the tests of this file go one at a time.
static ONE_AT_A_TIME: std::sync::Mutex<()> = std::sync::Mutex::new(());

struct Bucket {
    _one: std::sync::MutexGuard<'static, ()>,
    bucket: MemBucket,
    master: [u8; 32],
    raw: [u8; 16],
}

impl Bucket {
    fn new() -> Bucket {
        let bucket = MemBucket::new("s3.example.test", "photos-test");
        let master: [u8; 32] = std::array::from_fn(|i| (i as u8).wrapping_mul(29).wrapping_add(7));
        let raw: [u8; 16] = std::array::from_fn(|i| (i as u8).wrapping_mul(17).wrapping_add(9));
        bucket.put("repo.json", &repo::repo_json(&raw));
        bucket.put("k", &repo::wrap_master(&raw, &master).unwrap());
        Bucket { _one: ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner), bucket, master, raw }
    }

    /// A phone of this destination: its own kept files (state, journal, queue), its key and code saved.
    fn phone(&self) -> Device {
        let rig = Rig::new(&self.bucket);
        let to = rig.spot.0.lock().unwrap().clone().unwrap();
        let access = AccessKeys { key_id: "KEYID-0001".to_owned(), sk: "k".repeat(12).into() };
        CloudSecrets::new(rig.keep.clone(), rig.wrap.clone()).save(&access, &CloudCode::of_secret(&self.raw), &self.master, &to.target_id()).unwrap();
        let repo = Repository::new(rig.host.clone(), rig.spot.clone());
        Device { target: to.target_id(), rig, repo, phone: Arc::new(FakePhone::new()), ledger: Arc::new(MemLedger::default()) }
    }

    fn writes(&self) -> usize {
        self.bucket.requests().iter().filter(|s| matches!(s.method, Method::Put | Method::Post | Method::Delete)).count()
    }

    fn object_ids(&self) -> Vec<String> {
        self.bucket.keys().into_iter().filter_map(|k| k.strip_prefix("o/").map(str::to_owned)).collect()
    }

    fn object_listings(&self) -> usize {
        self.bucket.requests().iter().filter(|s| s.method == Method::Get && s.has("list-type") && s.param("prefix").is_some_and(|p| p.starts_with('o'))).count()
    }
}

struct Device {
    target: String,
    rig: Rig,
    repo: Arc<Repository>,
    phone: Arc<FakePhone>,
    ledger: Arc<MemLedger>,
}

impl Device {
    /// One backup run of every file the phone's selection rule takes, through the repository's own run.
    fn backup(&self) -> gcb_engine::backup::engine::BackupResult {
        let parts = BackupParts {
            thumbnails: Arc::new(Thumbs(None)),
            ledger: self.ledger.clone(),
            reader: Arc::new(PhoneFiles(self.phone.clone())),
            sources: self.phone.with(|p| p.sources()),
            private_folders: Vec::new(),
            link: Arc::new(Wifi),
            control: Arc::new(NoControl),
            notes: Arc::new(NoNotes),
        };
        self.repo.back_up(parts, BackupOptions::default(), Cancel::new()).expect("the ledger took every write").expect("no other run is going")
    }

    /// The bucket's entries of `ids`, as a restore's session reads them.
    fn entries(&self, ids: &[String]) -> HashMap<String, CloudEntry> {
        let job = self.repo.restore(self.host());
        let (session, reader) = job.open().expect("a session");
        let found = ids.iter().map(|id| (id.clone(), session.list.entry(id).unwrap().expect("listed"))).collect();
        reader.close();
        found
    }

    fn host(&self) -> LibraryHost {
        LibraryHost { link: Arc::new(Wifi), phone: self.phone.clone(), ledger: self.ledger.clone(), saved_cap: 0, private_folder: gcb_engine::library::rows::Marks::None }
    }

    /// A restore of `ids` over a session of this phone, beside no backup.
    fn restore(&self, ids: &[(String, u64)]) -> RestoreState {
        let job = self.repo.restore(self.host());
        let (session, reader) = job.open().expect("a session");
        job.begin_in(&session, ids, false).unwrap().expect("begun");
        let run = job.run_over(Ok(session), Arc::new(RunFlag::default()), Arc::new(StopSwitch::default()), None);
        reader.close();
        let RestoreRun::Ended(end) = run else { panic!("a run: {run:?}") };
        end
    }

    fn id_of(&self, s: &BackupSource, master: &[u8; 32]) -> String {
        gcb_core::to_hex(&gcb_core::keys::CloudKeys::new(master).id(&s.key, s.size_bytes, s.modified_ms).unwrap())
    }
}

fn add(phone: &FakePhone, name: &str, bytes: &[u8], folder: &str, modified_ms: i64, mime: &str) {
    phone.add(Add { folder: folder.to_owned(), modified_ms, mime: mime.to_owned(), ..Add::new(name, bytes) });
}

#[test]
fn after_a_restore_the_next_backup_uploads_nothing_and_an_edit_is_uploaded_once() {
    let b = Bucket::new();
    // The first phone backs up three files, then is gone.
    let first = b.phone();
    let (pa, pb, pc) = (plain(2 * C + 300, 1), plain(70_000, 2), plain(4_000, 3));
    add(&first.phone, "IMG_1.jpg", &pa, "DCIM/Camera/", 1_700_000_000_000, "image/jpeg");
    add(&first.phone, "VID_2.mp4", &pb, "DCIM/Camera/", 1_700_000_100_000, "video/mp4");
    add(&first.phone, "IMG_3.jpg", &pc, "DCIM/Camera/", 1_700_000_200_000, "image/jpeg");
    assert_eq!(first.backup().copied, 3);
    let ids = b.object_ids();
    assert_eq!(ids.len(), 3);

    // A new phone, with its own state and ledger. It took a photo of the same name and backed it up; then it got a copy of
    // IMG_3 from a chat.
    let phone = b.phone();
    phone.phone.with(|p| p.now_ms = 1_850_000_000_000);
    add(&phone.phone, "IMG_1.jpg", &plain(500, 9), "DCIM/Camera/", 1_840_000_000_000, "image/jpeg");
    assert_eq!(phone.backup().copied, 1);
    add(&phone.phone, "IMG_3.jpg", &pc, "Download/", 1_845_000_000_000, "image/jpeg");
    let entries = phone.entries(&ids);
    assert!(entries.values().all(|e| e.sha256.is_some()));

    // The restore of all three.
    let before = b.writes();
    let items: Vec<(String, u64)> = ids.iter().map(|id| (id.clone(), entries[id].size)).collect();
    let end = phone.restore(&items);
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(end.restored, 2);
    assert_eq!(end.already_here, 1, "IMG_3 is on the phone already, by its bytes");
    assert_eq!(b.writes(), before, "a restore writes nothing to the bucket");
    // The restored files carry the date they were taken as their time, and IMG_1 a new name: the ids a backup gives them
    // are not their objects', so only the restore's ledger rows keep the next backup from uploading them.
    let a = phone.phone.with(|p| p.copies_of(&pa)).pop().unwrap();
    let v = phone.phone.with(|p| p.copies_of(&pb)).pop().unwrap();
    assert_eq!(a.name, "IMG_1 (1).jpg");
    for row in [&a, &v] {
        let s = phone.phone.with(|p| p.sources()).into_iter().find(|s| s.media_id == row.media_id).unwrap();
        let e = entries.values().find(|e| e.size == row.size_bytes).unwrap();
        assert_eq!(s.modified_ms, e.taken_ms);
        assert!(!entries.contains_key(&phone.id_of(&s, &b.master)));
    }
    let rows = phone.ledger.records(phone.target.clone()).len();
    let objects = b.object_ids().len();

    // The next backup: nothing to upload, no row added.
    let r = phone.backup();
    assert_eq!(r.end, BackupEnd::Complete);
    assert_eq!((r.copied, r.already_there), (0, 0));
    assert_eq!(b.writes(), before, "no PUT, no POST (a multipart start), no DELETE");
    assert_eq!(phone.ledger.records(phone.target.clone()).len(), rows);
    assert_eq!(b.object_ids().len(), objects);
    // A week on, the target checks its index against the bucket's objects: the rows the restore wrote still hold.
    let listings = b.object_listings();
    let now = phone.rig.clock.now_ms();
    phone.rig.clock.set(now + 8 * 24 * 3_600_000);
    let weekly = phone.backup();
    assert!(b.object_listings() > listings, "the weekly check ran");
    assert_eq!((weekly.copied, weekly.lost), (0, 0));
    assert_eq!(b.writes(), before);

    // Edited after the restore: uploaded once, beside the copy it came from.
    phone.phone.with(|p| p.edit(a.media_id, &plain(2 * C + 301, 5), 1_860_000_000_000));
    assert_eq!(phone.backup().copied, 1);
    assert_eq!(b.object_ids().len(), objects + 1);
    assert_ne!(b.writes(), before);
    assert_eq!(phone.backup().copied, 0);
}

#[test]
fn a_duplicate_row_shows_the_other_phones_object_as_on_this_phone_with_no_read() {
    let b = Bucket::new();
    let bytes = plain(6_000, 5);
    let first = b.phone();
    add(&first.phone, "IMG_1.jpg", &bytes, "DCIM/Camera/", 1_700_000_000_000, "image/jpeg");
    assert_eq!(first.backup().copied, 1);
    let id = b.object_ids().pop().unwrap();
    let entry = first.entries(std::slice::from_ref(&id)).remove(&id).unwrap();

    // This phone got the photo by a cable: another folder and time, so another id.
    let phone = b.phone();
    add(&phone.phone, "IMG_1.jpg", &bytes, "DCIM/FromIphone/", 1_760_000_000_000, "image/jpeg");
    assert_eq!(phone.backup().duplicates, 1);
    let records = phone.ledger.records(phone.target.clone()).into_iter().map(|r| (r.key.clone(), r)).collect();
    let master = b.master;
    let id_of: gcb_engine::restore::local_match::IdOf = Arc::new(move |s: &BackupSource| gcb_core::to_hex(&gcb_core::keys::CloudKeys::new(&master).id(&s.key, s.size_bytes, s.modified_ms).unwrap()));
    phone.phone.with(|p| p.reads.clear());
    let mut m = LocalMatch::new(phone.phone.clone(), records, id_of);
    assert!(m.is_here_cheaply(&entry.id), "the library's mark");
    assert!(matches!(m.find(&entry), Found::Here { ref folder, how: How::Ledger, .. } if folder == "DCIM/FromIphone/"));
    assert!(phone.phone.with(|p| p.reads.is_empty()), "the ledger tier reads no file");
}

/// The kept files of a phone whose process dies at the next save once `die` is on (Kotlin's `SimulatedKill` in the queue's
/// writer): a panic the test catches.
struct DyingKeep {
    inner: Arc<MemStore>,
    die: Arc<AtomicBool>,
}

impl Store for DyingKeep {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read_range(name, offset, len)
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        assert!(!self.die.load(Ordering::SeqCst), "killed at a save");
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        assert!(!self.die.load(Ordering::SeqCst), "killed at a save");
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), PortError> {
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, PortError> {
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        u64::MAX
    }
    fn locate(&self, _: String) -> Option<String> {
        None
    }
}

/// The ledger of a phone whose process dies at the row (`die_at_row`) or at the save after it (`after` turned on).
struct DyingLedger {
    inner: LedgerOf,
    die_at_row: bool,
    after: Arc<AtomicBool>,
}

impl LedgerSide for DyingLedger {
    fn records(&self) -> HashMap<String, BackupRecord> {
        self.inner.records()
    }
    fn record(&self, record: BackupRecord) -> Result<(), PortError> {
        assert!(!self.die_at_row, "killed at the ledger row");
        self.inner.record(record)?;
        self.after.store(true, Ordering::SeqCst);
        Ok(())
    }
}

#[test]
fn a_file_edited_after_its_publish_and_before_its_ledger_row_is_uploaded_by_the_next_backup() {
    let b = Bucket::new();
    let first = b.phone();
    let pa = plain(C + 300, 1);
    add(&first.phone, "IMG_1.jpg", &pa, "DCIM/Camera/", 1_700_000_000_000, "image/jpeg");
    assert_eq!(first.backup().copied, 1);
    let ids = b.object_ids();
    // The entries are read once, as Kotlin's test hands the engine `{ entries[it] }`.
    let entries = b.phone().entries(&ids);
    let items: Vec<(String, u64)> = ids.iter().map(|id| (id.clone(), entries[id].size)).collect();
    let list = Arc::new(MemList::default());
    list.entries.lock().unwrap().extend(entries.clone());
    let clock = Arc::new(AtomicI64::new(1_850_000_000_000));
    // The process dies after the publish: before the step is saved, at the ledger row, or after it. The user then edits the
    // photo in this app (new bytes and time, the same size), and the restore goes on.
    for (k, kill_at) in ["the save after the publish", "the ledger row", "the save after the ledger row"].into_iter().enumerate() {
        let phone = b.phone();
        phone.phone.with(|p| p.now_ms = 1_850_000_000_000);
        let job = phone.repo.restore(phone.host());
        let (session, reader) = job.open().expect("a session");
        job.begin_in(&session, &items, false).unwrap().expect("begun");
        let engine = |keep: Arc<dyn Store>, ledger: Arc<dyn LedgerSide>| {
            let c = clock.clone();
            RestoreEngine {
                queue: RestoreQueueFile::new(keep, Some(session.stamp.clone())).stepping(phone.rig.host.rng.clone()),
                bucket: session.bucket.clone(),
                phone: phone.phone.clone(),
                ledger,
                list: list.clone(),
                id_of: session.id_of.clone(),
                stop: Arc::new(StopSwitch::default()),
                running: Arc::new(RunFlag::default()),
                now: Arc::new(move || c.fetch_add(1, Ordering::SeqCst)),
                watch: None,
                window: PHOTO_WINDOW,
                sync_every: SYNC_EVERY,
                log: Arc::new(NoLog),
            }
        };
        let die = Arc::new(AtomicBool::new(false));
        let after = Arc::new(AtomicBool::new(false));
        let d = die.clone();
        if kill_at == "the save after the publish" {
            phone.phone.with(|p| {
                p.on_event = Some(Box::new(move |what| {
                    if what == "publish" {
                        d.store(true, Ordering::SeqCst);
                    }
                    false
                }))
            });
        }
        let ledger = DyingLedger { inner: LedgerOf { ledger: phone.ledger.clone(), target_id: phone.target.clone() }, die_at_row: kill_at == "the ledger row", after: after.clone() };
        let keep: Arc<dyn Store> = if kill_at == "the save after the ledger row" {
            // The save after the row dies: the row is written, then the next save.
            Arc::new(AfterRow { inner: phone.rig.keep.clone(), after })
        } else {
            Arc::new(DyingKeep { inner: phone.rig.keep.clone(), die })
        };
        let dying = engine(keep, Arc::new(ledger));
        assert!(catch_unwind(AssertUnwindSafe(|| dying.run())).is_err(), "{kill_at}: the process was to die");
        let shown = phone.phone.with(|p| p.copies_of(&pa)).pop().expect("shown");
        // The same size (a turn of a JPEG can keep it): the bucket's own check of lengths cannot tell, only the ledger row can.
        phone.phone.with(|p| {
            p.edit(shown.media_id, &plain(pa.len() as u64, 7 + k as u32), 1_860_000_000_000 + k as i64 * 1000);
            p.on_event = None;
        });
        let end = engine(phone.rig.keep.clone(), Arc::new(LedgerOf { ledger: phone.ledger.clone(), target_id: phone.target.clone() })).run();
        reader.close();
        assert_eq!(end.status, RestoreStatus::Done, "{kill_at}");
        assert_eq!(end.restored, 1, "{kill_at}");
        assert_eq!(phone.phone.with(|p| p.sources()).len(), 1, "{kill_at}: no second row");
        let objects = b.object_ids().len();
        assert_eq!(phone.backup().copied, 1, "{kill_at}: the edit is uploaded");
        assert_eq!(b.object_ids().len(), objects + 1);
        assert_eq!(phone.backup().copied, 0, "{kill_at}");
    }
}

/// The kept files of a phone whose process dies at the first save after the ledger row (`after` turned on by the row).
struct AfterRow {
    inner: Arc<MemStore>,
    after: Arc<AtomicBool>,
}

impl Store for AfterRow {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read_range(name, offset, len)
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        assert!(!self.after.load(Ordering::SeqCst), "killed at the save after the row");
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        assert!(!self.after.load(Ordering::SeqCst), "killed at the save after the row");
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), PortError> {
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, PortError> {
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        u64::MAX
    }
    fn locate(&self, _: String) -> Option<String> {
        None
    }
}

/// Kotlin's tests keep one state file across phones (`rig.stateFile.delete()` only); here every phone is fresh. A segment's
/// name is 16 random bytes (Kotlin `CloudIndex.flush`), so each phone draws from a random source of its own: every `Rig`
/// starts the same `SeqRng`, and two phones drawing alike would name their first segments alike.
#[test]
fn a_phone_that_never_backed_up_here_keeps_the_other_phones_segments() {
    let b = Bucket::new();
    let first = b.phone();
    add(&first.phone, "IMG_1.jpg", &plain(C + 300, 1), "DCIM/Camera/", 1_700_000_000_000, "image/jpeg");
    assert_eq!(first.backup().copied, 1);
    let ids = b.object_ids();
    let segments = b.bucket.keys().into_iter().filter(|k| k.starts_with("x/")).collect::<Vec<_>>();
    let second = b.phone();
    second.rig.host.rng.bytes(32 * 1000).unwrap();
    add(&second.phone, "IMG_9.jpg", &plain(700, 4), "DCIM/Camera/", 1_800_000_000_000, "image/jpeg");
    assert_eq!(second.backup().copied, 1);
    let now: Vec<String> = b.bucket.keys().into_iter().filter(|k| k.starts_with("x/")).collect();
    assert!(segments.iter().all(|s| now.contains(s)) && now.len() > segments.len(), "the first phone's segment stays beside the second's");
    let third = b.phone();
    third.rig.host.rng.bytes(32 * 2000).unwrap();
    let job = third.repo.restore(third.host());
    let (session, reader) = job.open().expect("a session");
    assert!(matches!(session.list.entry(&ids[0]), Ok(Some(_))), "the first phone's file is in the list");
    reader.close();
}
