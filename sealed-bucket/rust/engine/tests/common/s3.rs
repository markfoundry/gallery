//! Stream S3's integration-test helpers (only S3 edits this file; its tests are `tests/s3_*.rs`): the Kotlin CloudRig's
//! backup half over `MemBucket`, a `MemStore` keep and one shared `SeqRng`, so two indexes of one test never draw the same
//! segment name.

use gcb_engine::backup::journal::{CloudIndex, RunKeys};
use gcb_engine::backup::state::CloudState;
use gcb_engine::bucket::client::S3Client;
use gcb_engine::cancel::Cancel;
use gcb_engine::entry::CloudEntry;
use gcb_engine::ports::{Rng, Store};
use gcb_engine::testkit::{ManualClock, MemBucket, MemStore, SeqRng, VecLog};
use std::sync::Arc;

pub const HOST: &str = "s3.example";
pub const BUCKET: &str = "photos";

/// A master key made at runtime (never a literal that looks like one).
pub fn master_of(seed: u8) -> [u8; 32] {
    std::array::from_fn(|i| (i as u8).wrapping_mul(7).wrapping_add(seed))
}

pub struct IndexRig {
    pub bucket: MemBucket,
    pub keep: Arc<MemStore>,
    pub keys: Arc<RunKeys>,
    pub master: [u8; 32],
    pub rng: Arc<SeqRng>,
    pub clock: Arc<ManualClock>,
    pub log: Arc<VecLog>,
    pub stamp: String,
}

impl IndexRig {
    pub fn new() -> IndexRig {
        let bucket = MemBucket::new(HOST, BUCKET);
        let master = master_of(1);
        let keys = Arc::new(RunKeys::new(&master));
        let stamp = keys.cloud.stamp(&format!("cloud:{HOST}/{BUCKET}/"));
        let clock = Arc::new(ManualClock::new(bucket.now_ms()));
        IndexRig { bucket, keep: Arc::new(MemStore::new()), keys, master, rng: Arc::new(SeqRng::default()), clock, log: Arc::new(VecLog::default()), stamp }
    }

    pub fn client(&self) -> Arc<S3Client> {
        Arc::new(S3Client::new(self.bucket.door(), "", self.clock.clone(), self.log.clone(), Cancel::new()))
    }

    /// A fresh index over the journal (a restart), with a state that keeps nothing.
    pub fn index(&self) -> CloudIndex {
        self.index_with(&self.stamp, Arc::new(CloudState::memory()))
    }

    pub fn index_with(&self, stamp: &str, state: Arc<CloudState>) -> CloudIndex {
        CloudIndex::new(self.client(), self.keys.clone(), Some(self.keep.clone() as Arc<dyn Store>), state, self.rng.clone() as Arc<dyn Rng>, stamp)
    }

    pub fn journal(&self) -> Vec<u8> {
        self.keep.get(gcb_engine::backup::journal::FILE).unwrap_or_default()
    }

    pub fn set_journal(&self, bytes: Vec<u8>) {
        self.keep.replace(gcb_engine::backup::journal::FILE.to_owned(), bytes).unwrap();
    }

    pub fn segments(&self) -> Vec<String> {
        self.bucket.keys().into_iter().filter(|k| k.starts_with("x/")).collect()
    }

    pub fn index_entries(&self) -> Vec<CloudEntry> {
        self.index().read().unwrap().entries
    }

    /// The entry of file `n` (Kotlin CloudIndexTest's `entry`).
    pub fn entry(&self, n: u32, at: i64) -> CloudEntry {
        CloudEntry {
            id: gcb_core::to_hex(&self.keys.cloud.id(&format!("k{n}"), 1, 1).unwrap()),
            name: format!("IMG_{n}.jpg"),
            folder: "DCIM/".to_owned(),
            mime: "image/jpeg".to_owned(),
            size: 100,
            modified_ms: 1,
            taken_ms: 1,
            width: 10,
            height: 10,
            private_folder: false,
            sha256: Some("ab".repeat(32)),
            thumbnail: true,
            at_ms: at,
            rebuilt: false,
        }
    }
}

// ------------------------------------------------------------------------------------------------------------ the target

use gcb_engine::backup::content_ids::{Builder, ContentIds, ContentSource};
use gcb_engine::backup::engine::{BackupEngine, BackupResult, Control, NoControl, NoNotes};
use gcb_engine::backup::target::{BucketBackupTarget, Fail, KeyedTarget, TargetParts};
use gcb_engine::backup::keyed_uploads::{Attempt, Halt};
use gcb_engine::ports::BackupRecord;
use gcb_engine::entry::repo;
use gcb_engine::ports::{BackupSource, Clock, Ledger, Log, SourceReader, ThumbnailMaker};
use gcb_engine::testkit::s3::{id_of, MemoryLedger, MemoryPhone, Thumbs};
use gcb_core::format::{ID, KIND_ORIGINAL, KIND_THUMB};
use zeroize::Zeroizing;

/// A code secret made at runtime.
pub fn code_of(seed: u8) -> [u8; 16] {
    std::array::from_fn(|i| (i as u8).wrapping_mul(13).wrapping_add(seed))
}

/// What a test may change of a target (Kotlin CloudRig.target's parameters).
pub struct Opts {
    pub uploads: u32,
    pub thumbnails: Arc<dyn ThumbnailMaker>,
    pub flush_every: usize,
    pub adopt_at_most: usize,
    pub contents: Option<Arc<dyn ContentSource>>,
    pub private: bool,
    pub code: [u8; 16],
}

/// The Kotlin CloudRig over `MemBucket`: keys, a client per target, the phone, the ledger and the run's `Cancel`.
pub struct Cloud {
    pub bucket: MemBucket,
    pub keep: Arc<MemStore>,
    pub master: [u8; 32],
    pub code: [u8; 16],
    pub keys: Arc<RunKeys>,
    pub clock: Arc<ManualClock>,
    pub rng: Arc<SeqRng>,
    pub log: Arc<VecLog>,
    pub phone: Arc<MemoryPhone>,
    pub ledger: Arc<MemoryLedger>,
    pub cancel: Mutex<Arc<Cancel>>,
    pub target_id: String,
    pub stamp: String,
}

use std::sync::Mutex;

impl Cloud {
    pub fn new() -> Cloud {
        let c = Cloud::with_keys(master_of(3), code_of(5));
        c.write_repo();
        c
    }

    /// A rig over an empty bucket with these keys, writing nothing to it (a bucket another port wrote is loaded next).
    pub fn with_keys(master: [u8; 32], code: [u8; 16]) -> Cloud {
        let bucket = MemBucket::new(HOST, BUCKET);
        let keys = Arc::new(RunKeys::new(&master));
        let target_id = gcb_engine::backup::target::target_id(HOST, BUCKET, "");
        let stamp = keys.cloud.stamp(&target_id);
        let clock = Arc::new(ManualClock::new(bucket.now_ms()));
        Cloud {
            bucket,
            keep: Arc::new(MemStore::new()),
            master,
            code,
            keys,
            clock,
            rng: Arc::new(SeqRng::default()),
            log: Arc::new(VecLog::default()),
            phone: Arc::new(MemoryPhone::new()),
            ledger: Arc::new(MemoryLedger::new()),
            cancel: Mutex::new(Cancel::new()),
            target_id,
            stamp,
        }
    }

    /// What setup writes: `repo.json` and the key object.
    pub fn write_repo(&self) {
        self.bucket.put("repo.json", &repo::repo_json(&self.code));
        self.bucket.put("k", &repo::wrap_master(&self.code, &self.master).unwrap());
    }

    pub fn cancel(&self) -> Arc<Cancel> {
        self.cancel.lock().unwrap().clone()
    }

    /// A new stop for the next run (a stopped one stays stopped).
    pub fn new_run(&self) {
        *self.cancel.lock().unwrap() = Cancel::new();
    }

    pub fn client(&self) -> Arc<S3Client> {
        let door = self.bucket.door();
        self.cancel().watch(door.clone());
        Arc::new(S3Client::new(door, "", self.clock.clone(), self.log.clone(), self.cancel()))
    }

    pub fn opts(&self) -> Opts {
        Opts { uploads: 3, thumbnails: Arc::new(Thumbs(Some(vec![1, 2, 3, 4, 5]))), flush_every: 200, adopt_at_most: 500, contents: None, private: false, code: self.code }
    }

    pub fn target(&self) -> BucketBackupTarget {
        self.target_with(self.opts())
    }

    pub fn target_with(&self, o: Opts) -> BucketBackupTarget {
        let private = o.private;
        BucketBackupTarget::new(TargetParts {
            client: self.client(),
            keys: self.keys.clone(),
            code: Zeroizing::new(o.code),
            keep: Some(self.keep.clone() as Arc<dyn Store>),
            stamp: self.stamp.clone(),
            target_id: self.target_id.clone(),
            thumbnails: o.thumbnails,
            is_private: Arc::new(move |_: &BackupSource| private),
            clock: self.clock.clone() as Arc<dyn Clock>,
            rng: self.rng.clone() as Arc<dyn Rng>,
            log: self.log.clone() as Arc<dyn Log>,
            uploads_at_once: o.uploads,
            contents: o.contents,
            flush_every: o.flush_every,
            adopt_at_most: o.adopt_at_most,
        })
    }

    pub fn engine(&self) -> BackupEngine {
        self.engine_with(self.ledger.clone())
    }

    pub fn engine_with(&self, ledger: Arc<MemoryLedger>) -> BackupEngine {
        BackupEngine { ledger: ledger as Arc<dyn Ledger>, reader: self.phone.clone() as Arc<dyn SourceReader>, clock: self.clock.clone() as Arc<dyn Clock> }
    }

    pub fn run(&self, target: &dyn KeyedTarget, sources: &[BackupSource]) -> BackupResult {
        self.run_with(target, sources, &NoControl)
    }

    pub fn run_with(&self, target: &dyn KeyedTarget, sources: &[BackupSource], control: &dyn Control) -> BackupResult {
        self.try_run(target, sources, control).expect("the ledger took every write")
    }

    /// A run that may fail: `Err` when the ledger refused a write while the phone had room.
    pub fn try_run(&self, target: &dyn KeyedTarget, sources: &[BackupSource], control: &dyn Control) -> Result<BackupResult, gcb_engine::ports::PortError> {
        self.engine().run(target, sources, control, &NoNotes, &self.cancel())
    }

    pub fn id_of(&self, s: &BackupSource) -> String {
        gcb_core::to_hex(&self.keys.cloud.id(&s.key, s.size_bytes, s.modified_ms).unwrap())
    }

    pub fn object(&self, name: &str) -> Vec<u8> {
        self.bucket.get(name).unwrap_or_else(|| panic!("no object"))
    }

    pub fn open_original(&self, hex: &str) -> Vec<u8> {
        let id: [u8; ID] = gcb_core::hex_array(hex).unwrap();
        gcb_core::container::open_original(&self.master, &id, &self.object(&format!("o/{hex}"))).unwrap().1
    }

    pub fn open_meta(&self, hex: &str) -> CloudEntry {
        let id: [u8; ID] = gcb_core::hex_array(hex).unwrap();
        let json = gcb_core::container::open_meta(&self.master, &id, &self.object(&format!("o/{hex}"))).unwrap();
        CloudEntry::from_json(std::str::from_utf8(&json).unwrap()).unwrap()
    }

    pub fn open_thumb(&self, hex: &str) -> Vec<u8> {
        let id: [u8; ID] = gcb_core::hex_array(hex).unwrap();
        gcb_core::container::open_small(&self.master, KIND_THUMB, &id, &self.object(&format!("t/{hex}"))).unwrap()
    }

    pub fn object_length(size: u64) -> u64 {
        gcb_core::format::object_length(KIND_ORIGINAL, size).unwrap()
    }

    pub fn index(&self) -> CloudIndex {
        CloudIndex::new(self.client(), self.keys.clone(), Some(self.keep.clone() as Arc<dyn Store>), Arc::new(CloudState::memory()), self.rng.clone() as Arc<dyn Rng>, &self.stamp)
    }

    pub fn index_entries(&self) -> Vec<CloudEntry> {
        self.index().read().unwrap().entries
    }

    pub fn segments(&self) -> Vec<String> {
        self.bucket.keys().into_iter().filter(|k| k.starts_with("x/")).collect()
    }

    pub fn object_keys(&self) -> Vec<String> {
        self.bucket.keys().into_iter().filter(|k| k.starts_with("o/")).collect()
    }

    pub fn state(&self) -> CloudState {
        CloudState::new(Some(self.keep.clone() as Arc<dyn Store>), Some(self.stamp.clone()))
    }

    pub fn journal_count(&self) -> usize {
        self.index().pending_count().unwrap()
    }

    pub fn phone_id(s: &BackupSource) -> i64 {
        id_of(s)
    }

    /// Kotlin `rig.nowMs += ms`: the phone's clock and the bucket's move on together.
    pub fn later(&self, ms: i64) {
        self.clock.advance(ms);
        self.bucket.set_now_ms(self.bucket.now_ms() + ms);
    }
}

/// What the bucket's index holds by content, read fresh each run (the role Kotlin's `LibraryContents` plays).
pub struct IndexContents {
    pub cloud_index: CloudIndex,
    pub reads: std::sync::atomic::AtomicUsize,
    pub fail: std::sync::atomic::AtomicBool,
}

impl ContentSource for IndexContents {
    fn read(&self) -> Option<ContentIds> {
        self.reads.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        if self.fail.load(std::sync::atomic::Ordering::SeqCst) {
            return None;
        }
        let mut b = Builder::default();
        for e in self.cloud_index.read().ok()?.entries {
            if let Some(h) = &e.sha256 {
                b.add(h, &e.id, e.size);
            }
        }
        Some(b.build())
    }
}

impl Cloud {
    pub fn contents(&self) -> Arc<IndexContents> {
        Arc::new(IndexContents { cloud_index: self.index(), reads: Default::default(), fail: Default::default() })
    }
}

/// Kotlin's CountDownLatch: `wait` gives up after `secs`.
pub struct Latch {
    n: Mutex<usize>,
    cv: std::sync::Condvar,
}

impl Latch {
    pub fn new(n: usize) -> Latch {
        Latch { n: Mutex::new(n), cv: std::sync::Condvar::new() }
    }

    pub fn count_down(&self) {
        let mut n = self.n.lock().unwrap();
        *n = n.saturating_sub(1);
        self.cv.notify_all();
    }

    pub fn wait(&self, secs: u64) -> bool {
        let n = self.n.lock().unwrap();
        let (n, _) = self.cv.wait_timeout_while(n, std::time::Duration::from_secs(secs), |n| *n > 0).unwrap();
        *n == 0
    }
}

/// What a test makes of each try at a file once the real one is done.
pub type AfterCopy = Box<dyn Fn(Result<Attempt, Fail>) -> Result<Attempt, Fail> + Send + Sync>;

/// A target that tells each halt (Kotlin's `object : KeyedTarget by inner`), and may change what a try came to.
pub struct Watched<'a> {
    pub inner: &'a BucketBackupTarget,
    pub halts: Mutex<Vec<bool>>,
    pub halted: Latch,
    pub after_copy: Option<AfterCopy>,
}

impl<'a> Watched<'a> {
    pub fn new(inner: &'a BucketBackupTarget) -> Watched<'a> {
        Watched { inner, halts: Mutex::new(Vec::new()), halted: Latch::new(1), after_copy: None }
    }
}

impl KeyedTarget for Watched<'_> {
    fn id(&self) -> String {
        self.inner.id()
    }
    fn preflight(&self) -> Result<(), Fail> {
        self.inner.preflight()
    }
    fn prepare(&self, rows: usize) -> Result<(), Fail> {
        self.inner.prepare(rows)
    }
    fn needs_replan(&self) -> bool {
        self.inner.needs_replan()
    }
    fn is_there(&self, r: &BackupRecord) -> bool {
        self.inner.is_there(r)
    }
    fn planned(&self, p: usize, rows: usize) -> Result<(), Fail> {
        self.inner.planned(p, rows)
    }
    fn deletions(&self, asked: &std::collections::HashSet<String>) -> Result<Option<gcb_engine::backup::target::Deletions>, Fail> {
        self.inner.deletions(asked)
    }
    fn back_up_again(&self, places: &std::collections::HashSet<String>) {
        self.inner.back_up_again(places)
    }
    fn deleted_meanwhile(&self) -> std::collections::HashMap<String, i64> {
        self.inner.deleted_meanwhile()
    }
    fn listed(&self) -> bool {
        self.inner.listed()
    }
    fn lost_count(&self) -> u32 {
        self.inner.lost_count()
    }
    fn damaged_count(&self) -> u32 {
        self.inner.damaged_count()
    }
    fn finish_run(&self) {
        self.inner.finish_run()
    }
    fn note_end(&self, r: &BackupResult) -> u32 {
        self.inner.note_end(r)
    }
    fn uploads_at_once(&self) -> u32 {
        self.inner.uploads_at_once()
    }
    fn upload_memory(&self, s: &BackupSource) -> u64 {
        self.inner.upload_memory(s)
    }
    fn upload_memory_budget(&self) -> u64 {
        self.inner.upload_memory_budget()
    }
    fn read_contents(&self) -> bool {
        self.inner.read_contents()
    }
    fn holder_of(&self, s: &BackupSource, sha: &str) -> Result<Option<String>, Fail> {
        self.inner.holder_of(s, sha)
    }
    fn halt(&self, on: bool) {
        self.inner.halt(on);
        self.halts.lock().unwrap().push(on);
        if on {
            self.halted.count_down();
        }
    }
    fn already_has(&self, s: &BackupSource) -> Result<bool, Fail> {
        self.inner.already_has(s)
    }
    fn path_for(&self, s: &BackupSource) -> String {
        self.inner.path_for(s)
    }
    fn copy(&self, s: &BackupSource, reader: &dyn SourceReader, halt: &dyn Halt, partial: &dyn Fn(u64)) -> Result<Attempt, Fail> {
        let r = self.inner.copy(s, reader, halt, partial);
        match &self.after_copy {
            Some(f) => f(r),
            None => r,
        }
    }
}
