//! Stream S2's integration-test helpers (only S2 edits this file; its tests are `tests/s2_*.rs`): the Kotlin CloudRig of
//! the setup tests, a bucket with a code and a master key, client by client.

use gcb_engine::bucket::client::S3Client;
use gcb_engine::cancel::Cancel;
use gcb_engine::entry::repo;
use gcb_engine::ports::{Method, Rng};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::testkit::{ManualClock, MemBucket, Seen, SeqRng, VecLog};
use std::sync::Arc;

pub struct SetupRig {
    pub bucket: MemBucket,
    pub prefix: String,
    pub code: CloudCode,
    /// The code's 16 bytes (the engine never hands them out).
    pub raw: [u8; 16],
    pub master: [u8; 32],
    pub clock: Arc<ManualClock>,
    pub log: Arc<VecLog>,
    pub rng: SeqRng,
}

impl SetupRig {
    pub fn new(prefix: &str) -> SetupRig {
        let bucket = MemBucket::new("s3.example.test", "photos-test");
        let rng = SeqRng::default();
        let raw: [u8; 16] = rng.bytes(16).unwrap().try_into().unwrap();
        let master = *repo::new_master(&rng).unwrap();
        let code = CloudCode::of_secret(&raw);
        SetupRig { clock: Arc::new(ManualClock::new(bucket.now_ms())), bucket, prefix: prefix.to_owned(), code, raw, master, log: Arc::new(VecLog::default()), rng }
    }

    /// A client with a door of its own.
    pub fn s3(&self) -> S3Client {
        S3Client::new(self.bucket.door(), &self.prefix, self.clock.clone(), self.log.clone(), Cancel::new())
    }

    /// Another code's bytes, as a second phone or a mistyped setup would have.
    pub fn other_raw(&self) -> [u8; 16] {
        self.rng.bytes(16).unwrap().try_into().unwrap()
    }

    pub fn other_master(&self) -> [u8; 32] {
        *repo::new_master(&self.rng).unwrap()
    }

    fn key(&self, name: &str) -> String {
        format!("{}{name}", self.prefix)
    }

    pub fn put(&self, name: &str, bytes: &[u8]) {
        self.bucket.put(&self.key(name), bytes);
    }

    pub fn get(&self, name: &str) -> Option<Vec<u8>> {
        self.bucket.get(&self.key(name))
    }

    pub fn remove(&self, name: &str) {
        self.bucket.remove(&self.key(name));
    }

    pub fn has(&self, name: &str) -> bool {
        self.get(name).is_some()
    }

    /// A whole repository of `code` and `master`, as a setup leaves it.
    pub fn write_repo(&self) {
        self.put("k", &repo::wrap_master(&self.raw, &self.master).unwrap());
        self.put("repo.json", &repo::repo_json(&self.raw));
    }

    /// The writes the bucket saw (PUT, POST, DELETE), as keys without the folder.
    pub fn writes(&self) -> Vec<String> {
        self.bucket.requests().iter().filter(|s| matches!(s.method, Method::Put | Method::Post | Method::Delete)).map(|s| self.short(s)).collect()
    }

    pub fn seen(&self, method: Method, name: &str) -> usize {
        self.bucket.requests().iter().filter(|s| s.method == method && s.key == self.key(name)).count()
    }

    fn short(&self, s: &Seen) -> String {
        s.key.strip_prefix(&self.prefix).unwrap_or(&s.key).to_owned()
    }
}
