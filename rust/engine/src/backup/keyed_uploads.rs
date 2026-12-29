//! Kotlin `KeyedUploads` and `KeyedTarget`: the uploads of one file (original, thumbnail, entry) with multipart for a large
//! original, its parts checked by ETag (MD5) and the `UnverifiableEtag` rule.
#![allow(unused_variables, dead_code)]

use crate::bucket::client::S3Client;
use crate::error::CloudError;
use crate::ports::{BackupSource, SourceReader};

/// Uploads `source` sealed under `object_key`; returns the bytes sent.
pub fn upload(client: &S3Client, reader: &dyn SourceReader, source: &BackupSource, object_key: &str, file_key: &[u8; 32]) -> Result<u64, CloudError> {
    todo!("S3: KeyedUploads.upload")
}
