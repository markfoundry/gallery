//! The Rust CloudRig and CoreKit: a `Host` wired to a `MemBucket` and in-memory ports, so a test builds a `Repository` in a line.

use crate::bucket::gateway::AccessKeys;
use crate::destination::Destination;
use crate::ports::{Door, Places, PortError, SecretWrap};
use crate::repository::{BucketDoors, Host};
use crate::testkit::{Allow, ManualClock, MemBucket, MemStore, SeqRng, VecLog};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, PoisonError};

/// `BucketDoors` over one `MemBucket`: a new door per client, or none when `refuse` is set.
pub struct MemDoors {
    pub bucket: MemBucket,
    pub refuse: AtomicBool,
}

impl BucketDoors for MemDoors {
    fn open(&self, _to: Destination, _access: AccessKeys) -> Option<Arc<dyn Door>> {
        if self.refuse.load(Ordering::SeqCst) {
            return None;
        }
        Some(self.bucket.door())
    }
}

/// A `SecretWrap` that binds the authenticated data and can lose its key (a reset phone): then `open` is `Gone`.
#[derive(Default)]
pub struct MemWrap {
    pub lost: AtomicBool,
}

impl SecretWrap for MemWrap {
    fn seal(&self, plain: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, PortError> {
        let mut out = gcb_core::hash::sha256(&ad).to_vec();
        out.extend(plain.iter().map(|b| b ^ 0x5a));
        Ok(out)
    }

    fn open(&self, sealed: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, PortError> {
        if self.lost.load(Ordering::SeqCst) {
            return Err(PortError::Gone);
        }
        if sealed.len() < 32 || sealed[..32] != gcb_core::hash::sha256(&ad) {
            return Err(PortError::Failed { what: "changed".to_owned() });
        }
        Ok(sealed[32..].iter().map(|b| b ^ 0x5a).collect())
    }
}

/// The destination a test points the repository at (`None` until set).
#[derive(Default)]
pub struct Spot(pub Mutex<Option<Destination>>);

impl Places for Spot {
    fn destination(&self) -> Option<Destination> {
        self.0.lock().unwrap_or_else(PoisonError::into_inner).clone()
    }
}

/// Every fake of one test, kept so the test can reach in, and the `Host` made of them.
pub struct Rig {
    pub bucket: MemBucket,
    pub keep: Arc<MemStore>,
    pub cache: Arc<MemStore>,
    pub wrap: Arc<MemWrap>,
    pub doors: Arc<MemDoors>,
    pub consent: Arc<Allow>,
    pub clock: Arc<ManualClock>,
    pub log: Arc<VecLog>,
    pub spot: Arc<Spot>,
    pub host: Arc<Host>,
}

impl Rig {
    /// A rig on `bucket`, pointed at `bucket`'s host and name with no folder.
    pub fn new(bucket: &MemBucket) -> Rig {
        let keep = Arc::new(MemStore::new());
        let cache = Arc::new(MemStore::new());
        let wrap = Arc::new(MemWrap::default());
        let doors = Arc::new(MemDoors { bucket: bucket.clone(), refuse: AtomicBool::new(false) });
        let consent = Arc::new(Allow::default());
        let clock = Arc::new(ManualClock::new(bucket.now_ms()));
        let log = Arc::new(VecLog::default());
        let door = bucket.door();
        let to = Destination { host: door.host(), bucket: door.bucket(), prefix: String::new(), region: "us-west-004".to_owned() };
        let spot = Arc::new(Spot(Mutex::new(Some(to))));
        let host = Arc::new(Host {
            keep: keep.clone(),
            cache: cache.clone(),
            wrap: wrap.clone(),
            doors: doors.clone(),
            consent: consent.clone(),
            clock: clock.clone(),
            rng: Arc::new(SeqRng::default()),
            log: log.clone(),
        });
        Rig { bucket: bucket.clone(), keep, cache, wrap, doors, consent, clock, log, spot, host }
    }
}
