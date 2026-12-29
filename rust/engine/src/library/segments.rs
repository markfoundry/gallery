//! Kotlin `SegmentCache`: the index segments kept in `Host.keep` so a visit reads only new ones.
#![allow(unused_variables, dead_code)]

use crate::ports::Store;
use std::sync::Arc;

pub const ROOT: &str = "cloud-library";

pub struct SegmentCache {
    pub keep: Arc<dyn Store>,
    pub stamp: String,
}

impl SegmentCache {
    pub fn get(&self, name: &str) -> Option<Vec<u8>> {
        todo!("S4: SegmentCache.get")
    }

    pub fn put(&self, name: &str, sealed: &[u8]) {
        todo!("S4: SegmentCache.put")
    }

    pub fn names(&self) -> Vec<String> {
        todo!("S4: SegmentCache.names")
    }
}
