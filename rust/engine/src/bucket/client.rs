//! Kotlin `S3Client`: every call the engine makes to a bucket, with the folder prefix put before each key, the tries of
//! `retry`, the error map of `errors` and the checks S3 promises (a 206 of the range asked for, a length that matches).
#![allow(unused_variables, dead_code)]

use crate::cancel::Cancel;
use crate::error::CloudError;
use crate::ports::{Clock, Door, Log};
use std::sync::Arc;

/// What a HEAD tells (Kotlin `S3Head`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct S3Head {
    pub size: u64,
    pub etag: Option<String>,
    /// The `x-amz-meta-*` headers, names in lower case.
    pub meta: Vec<(String, String)>,
}

/// A key a listing gave, without the folder prefix.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Listed {
    pub key: String,
    pub size: u64,
}

/// What a write answered.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Written {
    pub etag: Option<String>,
    /// The bucket encrypts with a key of its own: its ETag is not an MD5.
    pub encrypted: bool,
}

/// A multipart upload not completed (Kotlin `S3Client.Upload`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OpenUpload {
    pub key: String,
    pub upload_id: String,
    pub initiated_ms: i64,
}

pub struct S3Client {
    pub door: Arc<dyn Door>,
    pub prefix: String,
    pub clock: Arc<dyn Clock>,
    pub log: Arc<dyn Log>,
    pub cancel: Arc<Cancel>,
}

impl S3Client {
    pub fn new(door: Arc<dyn Door>, prefix: &str, clock: Arc<dyn Clock>, log: Arc<dyn Log>, cancel: Arc<Cancel>) -> S3Client {
        S3Client { door, prefix: prefix.to_owned(), clock, log, cancel }
    }

    pub fn put(&self, key: &str, bytes: Vec<u8>, meta: &[(String, String)]) -> Result<Written, CloudError> {
        todo!("S1: S3Client.put")
    }

    /// The whole object; `CloudError::Missing` on 404.
    pub fn get(&self, key: &str) -> Result<Vec<u8>, CloudError> {
        todo!("S1: S3Client.get")
    }

    /// `len` bytes from `from`, checked against the 206 and its `Content-Range` (a 200 of the whole object is cut to the range).
    pub fn get_range(&self, key: &str, from: u64, len: u64) -> Result<Vec<u8>, CloudError> {
        todo!("S1: S3Client.getRange")
    }

    /// `None` when the key is not there.
    pub fn head(&self, key: &str) -> Result<Option<S3Head>, CloudError> {
        todo!("S1: S3Client.head")
    }

    /// Every key under `prefix` (after the folder prefix), following continuation to the end, ascending.
    pub fn list(&self, prefix: &str) -> Result<Vec<Listed>, CloudError> {
        todo!("S1: S3Client.list")
    }

    pub fn delete(&self, key: &str) -> Result<(), CloudError> {
        todo!("S1: S3Client.delete")
    }

    /// Whether the bucket exists and the key may use it (a bucket-level HEAD).
    pub fn check_bucket(&self) -> Result<(), CloudError> {
        todo!("S1: S3Client.checkBucket")
    }

    pub fn create_upload(&self, key: &str, meta: &[(String, String)]) -> Result<String, CloudError> {
        todo!("S1: S3Client.createUpload")
    }

    pub fn put_part(&self, key: &str, upload_id: &str, number: u32, bytes: Vec<u8>) -> Result<Written, CloudError> {
        todo!("S1: S3Client.putPart")
    }

    /// The parts as (number, ETag as answered), in order.
    pub fn complete_upload(&self, key: &str, upload_id: &str, parts: &[(u32, String)]) -> Result<(), CloudError> {
        todo!("S1: S3Client.complete")
    }

    pub fn abort_upload(&self, key: &str, upload_id: &str) -> Result<(), CloudError> {
        todo!("S1: S3Client.abort")
    }

    pub fn list_uploads(&self, prefix: &str) -> Result<Vec<OpenUpload>, CloudError> {
        todo!("S1: S3Client.listUploads")
    }

    pub fn list_parts(&self, key: &str, upload_id: &str) -> Result<Vec<(u32, String, u64)>, CloudError> {
        todo!("S1: S3Client.listParts")
    }
}
