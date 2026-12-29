//! Kotlin `CloudIndex`: the index journal in `Host.keep` (one sealed line per entry, appended), flushed to the bucket as
//! index segments; read back after a crash so no entry is lost.
#![allow(unused_variables, dead_code)]

use crate::entry::CloudEntry;
use crate::ports::Store;
use std::sync::Arc;

pub const FILE: &str = "cloud-index.journal";

pub struct CloudIndex {
    pub keep: Arc<dyn Store>,
    pub stamp: String,
}

impl CloudIndex {
    pub fn append(&self, entry: &CloudEntry) -> Result<(), crate::ports::PortError> {
        todo!("S3: CloudIndex.append")
    }

    /// The entries not yet in a segment of the bucket.
    pub fn pending(&self) -> Vec<CloudEntry> {
        todo!("S3: CloudIndex.pending")
    }

    /// Seals the pending entries into the next segment and clears them once it is written.
    pub fn flush(&self, client: &crate::bucket::client::S3Client) -> Result<u32, crate::error::CloudError> {
        todo!("S3: CloudIndex.flush")
    }
}
