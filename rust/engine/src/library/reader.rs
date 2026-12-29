//! Kotlin `CloudReader`: one session's reads of a backup (index, thumbnails, originals, chunks) over one door, closed with
//! its `Cancel`.
#![allow(unused_variables, dead_code)]

use crate::bucket::client::S3Client;
use crate::cancel::Cancel;
use crate::entry::CloudEntry;
use crate::library::chunks::ChunkSource;
use crate::library::originals::OpenResult;
use crate::library::thumbs::ThumbResult;
use std::sync::Arc;

pub struct CloudReader {
    pub client: S3Client,
    pub stamp: String,
    pub cancel: Arc<Cancel>,
}

impl CloudReader {
    pub fn thumbnail(&self, entry: &CloudEntry) -> ThumbResult {
        todo!("S4: CloudReader.thumbnail")
    }

    pub fn original(&self, entry: &CloudEntry) -> OpenResult {
        todo!("S4: CloudReader.original")
    }

    pub fn video(&self, entry: &CloudEntry) -> Result<Arc<dyn ChunkSource>, crate::library::chunks::ChunkError> {
        todo!("S4: CloudReader.video")
    }

    pub fn close(&self) {
        self.cancel.cancel();
    }
}
