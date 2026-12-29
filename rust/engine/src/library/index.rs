//! Kotlin `LibraryIndex`: the bucket's index segments listed, fetched, opened and parsed into entries (over
//! `gcb_core::index`), new segments only after the first visit.
#![allow(unused_variables, dead_code)]

use crate::bucket::client::S3Client;
use crate::entry::CloudEntry;
use crate::error::CloudError;

pub struct LibraryIndex {
    pub stamp: String,
}

impl LibraryIndex {
    /// Every entry of the bucket's index, with `done, total` segments reported as it goes.
    pub fn read(&self, client: &S3Client, progress: &dyn Fn(u32, u32)) -> Result<Vec<CloudEntry>, CloudError> {
        todo!("S4: LibraryIndex.read")
    }
}
