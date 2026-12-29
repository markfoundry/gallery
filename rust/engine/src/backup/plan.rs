//! Kotlin `domain/BackupPlan` and `domain/BackupLayout`: what a run still has to copy, from the ledger alone.
#![allow(unused_variables, dead_code)]

use crate::ports::{BackupRecord, BackupSkip, BackupSource};

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct BackupPlan {
    pub pending: Vec<BackupSource>,
    pub done: u32,
    pub skipped: u32,
    pub missing: u32,
}

impl BackupPlan {
    pub fn pending_bytes(&self) -> u64 {
        self.pending.iter().map(|s| s.size_bytes).sum()
    }
}

/// The plan for `library` given what the ledger holds.
pub fn plan(library: &[BackupSource], records: &[BackupRecord], skips: &[BackupSkip]) -> BackupPlan {
    todo!("S3: BackupPlan")
}
