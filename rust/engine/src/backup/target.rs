//! Kotlin `BucketBackupTarget`: the bucket as a backup target. Reconciles what the bucket holds with the ledger and the
//! journal, skips duplicates by content, uploads through `keyed_uploads` and ends with the journal flushed.
#![allow(unused_variables, dead_code)]

use crate::backup::content_ids::ContentSource;
use crate::backup::journal::CloudIndex;
use crate::backup::slots::UploadSlots;
use crate::backup::state::CloudState;
use crate::bucket::client::S3Client;
use crate::error::CloudError;
use crate::ports::{BackupSource, SourceReader, ThumbnailMaker};
use std::sync::Arc;

pub struct BucketBackupTarget {
    pub client: S3Client,
    pub journal: CloudIndex,
    pub state: CloudState,
    pub slots: UploadSlots,
    pub content: Option<Arc<dyn ContentSource>>,
    pub thumbnails: Arc<dyn ThumbnailMaker>,
    pub skip_duplicates: bool,
}

impl BucketBackupTarget {
    /// Aborts the multipart uploads a crashed run left, and reads what the bucket holds.
    pub fn begin(&self) -> Result<(), CloudError> {
        todo!("S3: BucketBackupTarget.begin")
    }

    /// Copies one file: its object, its thumbnail, its entry in the journal. Returns the object id.
    pub fn copy(&self, source: &BackupSource, reader: &dyn SourceReader) -> Result<String, CloudError> {
        todo!("S3: BucketBackupTarget.copy")
    }

    /// Flushes the journal into a segment.
    pub fn finish(&self) -> Result<(), CloudError> {
        todo!("S3: BucketBackupTarget.finish")
    }
}
