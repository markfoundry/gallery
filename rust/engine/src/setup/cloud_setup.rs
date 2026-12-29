//! Kotlin `CloudSetup`: the bucket half of a setup (write `repo.json` and `k`, read them back, open `k` with a code).
#![allow(unused_variables, dead_code)]

use crate::bucket::client::S3Client;
use crate::error::CloudError;

/// Writes a new backup's `repo.json` and `k` (the master key sealed to `code_key`); refuses a folder that is not empty.
pub fn make_repo(client: &S3Client, master: &[u8; 32], code_key: &[u8; 32]) -> Result<(), CloudError> {
    todo!("S2: CloudSetup.make")
}

/// The master key in the folder's `k`, opened with `code_key`; `Ok(None)` for a wrong code.
pub fn open_repo(client: &S3Client, code_key: &[u8; 32]) -> Result<Option<zeroize::Zeroizing<[u8; 32]>>, CloudError> {
    todo!("S2: CloudSetup.open")
}
