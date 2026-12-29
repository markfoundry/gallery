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
