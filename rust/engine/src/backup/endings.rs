//! Kotlin `BackupEndings`, `BackupFinish` and its codec: how a run's end is shown, retried and kept in the ledger.
#![allow(unused_variables, dead_code)]

use crate::backup::engine::BackupResult;

/// The minutes between the tries of a run that could not reach the bucket.
pub const CLOUD_RETRY_MINUTES: [u64; 6] = [2, 4, 8, 15, 15, 15];

/// What the ledger keeps of a run's end, to show once.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupFinish {
    pub at_ms: i64,
    pub result: BackupResult,
    pub shown: bool,
}

pub fn encode(finish: &BackupFinish) -> Vec<u8> {
    todo!("S3: BackupFinishCodec.encode")
}

pub fn decode(bytes: &[u8]) -> Option<BackupFinish> {
    todo!("S3: BackupFinishCodec.decode")
}

/// Kotlin `BackupEndings.toShow`: a stop the user did not press is not shown.
pub fn to_show(result: &BackupResult, cancelled_by_user: bool) -> Option<BackupResult> {
    todo!("S3: BackupEndings.toShow")
}

/// Kotlin `BackupEndings.unreachableAfter`.
pub fn unreachable_after(before: u32, result: &BackupResult) -> u32 {
    todo!("S3: BackupEndings.unreachableAfter")
}
