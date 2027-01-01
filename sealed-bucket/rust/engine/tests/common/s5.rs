//! Stream S5's integration-test helpers (only S5 edits this file; its tests are `tests/s5_*.rs`): a restore's world
//! (Kotlin RestoreEngineTest's fields) over the S5 fakes, and the ids and bytes the tests use.

use gcb_engine::entry::CloudEntry;
use gcb_engine::ports::{BackupRecord, BackupSource, Log, NoLog};
use gcb_engine::restore::engine::{LedgerOf, RestoreEngine, RunFlag, CHUNK};
use gcb_engine::restore::job::RestoreState;
use gcb_engine::restore::local_match::IdOf;
use gcb_engine::restore::queue::{QueueData, RestoreQueueFile};
use gcb_engine::testkit::s5::{FakeBucket, FakePhone, MemLedger, MemList, StateLog, StopSwitch};
use gcb_engine::testkit::{MemStore, SeqRng};
use std::collections::HashMap;
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::Arc;

pub const C: u64 = CHUNK;
pub const TARGET: &str = "target-of-the-test";

/// An object id as a backup makes one (64 lower-case hex).
pub fn id(n: u32) -> String {
    gcb_core::hash::sha256_hex(format!("object {n}").as_bytes())
}

pub fn sha(b: &[u8]) -> String {
    gcb_core::hash::sha256_hex(b)
}

/// `size` bytes that differ by `seed`.
pub fn plain(size: u64, seed: u32) -> Vec<u8> {
    let mut x = seed.wrapping_mul(2_654_435_761) | 1;
    (0..size)
        .map(|_| {
            x ^= x << 13;
            x ^= x >> 17;
            x ^= x << 5;
            x as u8
        })
        .collect()
}

/// The id a backup gives a library file, under a test master key made at run time.
pub fn id_of() -> IdOf {
    let master = [7u8; 32];
    let keys = Arc::new(gcb_core::keys::CloudKeys::new(&master));
    Arc::new(move |s: &BackupSource| gcb_core::to_hex(&keys.id(&s.key, s.size_bytes, s.modified_ms).expect("an id")))
}

pub fn entry(id: &str, name: &str, folder: &str, plain: &[u8], taken_ms: i64, hashed: bool) -> CloudEntry {
    CloudEntry {
        id: id.to_owned(),
        name: name.to_owned(),
        folder: folder.to_owned(),
        mime: "image/jpeg".to_owned(),
        size: plain.len() as u64,
        modified_ms: 1_700_000_000_000,
        taken_ms,
        width: 0,
        height: 0,
        private_folder: false,
        sha256: hashed.then(|| sha(plain)),
        thumbnail: true,
        at_ms: 1_700_000_000_000,
        rebuilt: false,
    }
}

/// A restore's world: the kept store, the phone, the bucket, the ledger, the list, the stop and the backup flag.
pub struct Env {
    pub keep: Arc<MemStore>,
    pub phone: Arc<FakePhone>,
    pub bucket: Arc<FakeBucket>,
    pub ledger: Arc<MemLedger>,
    pub list: Arc<MemList>,
    pub stop: Arc<StopSwitch>,
    pub running: Arc<RunFlag>,
    pub states: Arc<StateLog>,
    pub clock: Arc<AtomicI64>,
    pub stamp: String,
    /// The host's random bytes: every queue object of this world names its generations from them.
    pub rng: Arc<SeqRng>,
    pub plains: HashMap<String, Vec<u8>>,
    pub window: u32,
}

impl Env {
    pub fn new() -> Env {
        Env {
            keep: Arc::new(MemStore::new()),
            phone: Arc::new(FakePhone::new()),
            bucket: Arc::new(FakeBucket::default()),
            ledger: Arc::new(MemLedger::default()),
            list: Arc::new(MemList::default()),
            stop: Arc::new(StopSwitch::default()),
            running: Arc::new(RunFlag::default()),
            states: Arc::new(StateLog::default()),
            clock: Arc::new(AtomicI64::new(1_850_000_000_000)),
            stamp: "a".repeat(32),
            rng: Arc::default(),
            plains: HashMap::new(),
            window: 1,
        }
    }

    pub fn queue(&self) -> RestoreQueueFile {
        self.queue_over(self.keep.clone())
    }

    /// The queue over `keep` (a test's own store), taking steps as a host's does.
    pub fn queue_over(&self, keep: Arc<dyn gcb_engine::ports::Store>) -> RestoreQueueFile {
        RestoreQueueFile::new(keep, Some(self.stamp.clone())).stepping(self.rng.clone())
    }

    pub fn engine(&self) -> RestoreEngine {
        let clock = self.clock.clone();
        let log: Arc<dyn Log> = Arc::new(NoLog);
        RestoreEngine {
            queue: self.queue(),
            bucket: self.bucket.clone(),
            phone: self.phone.clone(),
            ledger: Arc::new(LedgerOf { ledger: self.ledger.clone(), target_id: TARGET.to_owned() }),
            list: self.list.clone(),
            id_of: id_of(),
            stop: self.stop.clone(),
            running: self.running.clone(),
            now: Arc::new(move || clock.fetch_add(1, Ordering::SeqCst)),
            watch: Some(self.states.clone()),
            window: self.window,
            sync_every: C,
            log,
        }
    }

    pub fn run(&self) -> RestoreState {
        self.engine().run()
    }

    /// Continue, then a run.
    pub fn again(&self) -> RestoreState {
        self.queue().continue_now().expect("saved");
        self.run()
    }

    /// An original in the bucket and its entry in the list.
    pub fn put_as(&mut self, n: u32, plain: Vec<u8>, name: &str, folder: &str, hashed: bool) -> CloudEntry {
        let id = id(n);
        self.bucket.put(&id, &plain);
        let e = entry(&id, name, folder, &plain, 1_690_000_000_000 + i64::from(n), hashed);
        self.list.entries.lock().unwrap().insert(id.clone(), e.clone());
        self.plains.insert(id, plain);
        e
    }

    pub fn put(&mut self, n: u32, plain: Vec<u8>) -> CloudEntry {
        self.put_as(n, plain, &format!("IMG_{n}.jpg"), "DCIM/Camera/", true)
    }

    pub fn begin(&self, entries: &[&CloudEntry], metered: bool) -> QueueData {
        let items: Vec<(String, u64)> = entries.iter().map(|e| (e.id.clone(), e.size)).collect();
        self.queue().begin(&items, metered).expect("saved").expect("begun")
    }

    pub fn rows_for(&self, e: &CloudEntry) -> Vec<BackupRecord> {
        self.ledger.rows_of(TARGET).into_iter().filter(|r| r.dest_path == format!("o/{}", e.id)).collect()
    }

    /// Every publish held the bytes of one of `entries`: no unverified file was ever shown.
    pub fn shown_only(&self, entries: &[&CloudEntry]) -> bool {
        self.phone.with(|p| p.publishes.iter().all(|b| entries.iter().any(|e| &self.plains[&e.id] == b)))
    }
}

/// A kept folder over `inner` that counts its whole reads and its ranged reads, and whose reads fail while `fail` is on.
pub struct Flaky {
    pub inner: Arc<MemStore>,
    pub fail: std::sync::atomic::AtomicBool,
    pub reads: std::sync::atomic::AtomicUsize,
    pub ranges: std::sync::atomic::AtomicUsize,
}

impl Flaky {
    pub fn new(inner: Arc<MemStore>) -> Arc<Flaky> {
        Arc::new(Flaky { inner, fail: Default::default(), reads: Default::default(), ranges: Default::default() })
    }

    fn failing(&self) -> Result<(), gcb_engine::ports::PortError> {
        if self.fail.load(Ordering::SeqCst) { Err(gcb_engine::ports::PortError::Failed { what: "read".to_owned() }) } else { Ok(()) }
    }
}

impl gcb_engine::ports::Store for Flaky {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, gcb_engine::ports::PortError> {
        self.reads.fetch_add(1, Ordering::SeqCst);
        self.failing()?;
        self.inner.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, gcb_engine::ports::PortError> {
        self.ranges.fetch_add(1, Ordering::SeqCst);
        self.failing()?;
        self.inner.read_range(name, offset, len)
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), gcb_engine::ports::PortError> {
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), gcb_engine::ports::PortError> {
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), gcb_engine::ports::PortError> {
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<gcb_engine::ports::StoreEntry>, gcb_engine::ports::PortError> {
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), gcb_engine::ports::PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        u64::MAX
    }
    fn locate(&self, _: String) -> Option<String> {
        None
    }
}
