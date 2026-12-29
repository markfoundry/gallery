//! The XML answers S3 gives (ListObjectsV2, ListMultipartUploads, ListParts, InitiateMultipartUpload): a strict reader
//! of the few elements the engine uses, with entities decoded. Kotlin: the parsing half of `S3Client`.
#![allow(unused_variables, dead_code)]

use crate::bucket::client::{Listed, OpenUpload};
use crate::error::CloudError;

/// One page of a listing. `next` is opaque: sent back as it came.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ListPage {
    pub keys: Vec<Listed>,
    pub truncated: bool,
    pub next: Option<String>,
}

pub fn parse_list(xml: &[u8]) -> Result<ListPage, CloudError> {
    todo!("S1: ListObjectsV2 page")
}

pub fn parse_uploads(xml: &[u8]) -> Result<Vec<OpenUpload>, CloudError> {
    todo!("S1: ListMultipartUploads")
}

pub fn parse_parts(xml: &[u8]) -> Result<Vec<(u32, String, u64)>, CloudError> {
    todo!("S1: ListParts")
}

pub fn parse_upload_id(xml: &[u8]) -> Result<String, CloudError> {
    todo!("S1: InitiateMultipartUpload")
}
