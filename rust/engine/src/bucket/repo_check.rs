//! The `repo.json` marker and the `k` key object (docs/CLOUD_BACKUP.md sections 3 and 4): what a folder holds before a
//! setup or a run trusts it. Kotlin: the checks in `CloudSetup`, `Repository.whyNot` and `CloudFormat`.
#![allow(unused_variables, dead_code)]

use crate::bucket::client::S3Client;
use crate::error::CloudError;

/// What a folder holds.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Folder {
    /// Nothing of a backup: a setup may make one.
    Empty,
    /// A backup: its `repo.json` bytes and its sealed `k`.
    Backup { repo_json: Vec<u8>, key_object: Vec<u8> },
    /// Some of a backup's names and not the rest, or a `k` far larger than a key object (`CloudWhy::BadRepository`).
    Damaged,
}

pub fn read_folder(client: &S3Client) -> Result<Folder, CloudError> {
    todo!("S1: repo.json and k")
}

/// Whether `repo.json` is of a version this build reads (`CloudWhy::NewerFormat` otherwise).
pub fn check_repo_json(bytes: &[u8]) -> Result<(), CloudError> {
    todo!("S1: repo.json version")
}
