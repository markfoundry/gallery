//! Stream S1's integration-test helpers (only S1 edits this file; its tests are `tests/s1_*.rs`).

use gcb_engine::bucket::client::S3Client;
use gcb_engine::cancel::Cancel;
use gcb_engine::ports::{Clock, Door};
use gcb_engine::testkit::{ManualClock, MemBucket, VecLog};
use std::sync::Arc;
use std::sync::atomic::Ordering;

/// The Rust CloudRig of the S3Client tests: a bucket, a clock that waits without sleeping and a log, client by client.
pub struct ClientRig {
    pub bucket: MemBucket,
    pub clock: Arc<ManualClock>,
    pub log: Arc<VecLog>,
    pub cancel: Arc<Cancel>,
    pub prefix: String,
}

impl ClientRig {
    pub fn new(prefix: &str) -> ClientRig {
        let bucket = MemBucket::new("s3.example.test", "photos-test");
        ClientRig { clock: Arc::new(ManualClock::new(bucket.now_ms())), bucket, log: Arc::new(VecLog::default()), cancel: Cancel::new(), prefix: prefix.to_owned() }
    }

    /// A new client with a door of its own.
    pub fn s3(&self) -> S3Client {
        self.s3_on(self.bucket.door(), self.clock.clone())
    }

    pub fn s3_on(&self, door: Arc<dyn Door>, clock: Arc<dyn Clock>) -> S3Client {
        S3Client::new(door, &self.prefix, clock, self.log.clone(), self.cancel.clone())
    }

    /// All the client waited, in ms.
    pub fn slept(&self) -> u64 {
        self.clock.slept_ms.load(Ordering::SeqCst)
    }

    /// The log's messages without level and tag.
    pub fn lines(&self) -> Vec<String> {
        self.log.all().into_iter().map(|l| l.splitn(3, ' ').nth(2).unwrap_or("").to_owned()).collect()
    }
}
