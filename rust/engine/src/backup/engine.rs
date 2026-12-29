//! Kotlin `BackupEngine`: one run over the plan. Uploads run on `std::thread::scope` workers (as many as
//! `BackupOptions::uploads`) that take files from one queue; the `Cancel` stops them all and cancels their doors.
#![allow(unused_variables, dead_code)]

use crate::backup::plan::BackupPlan;
use crate::backup::target::BucketBackupTarget;
use crate::cancel::Cancel;
use crate::error::BackupEnd;
use crate::ports::{Ledger, SourceReader};
use std::sync::Arc;

/// What a run did (Kotlin `BackupResult`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupResult {
    pub end: BackupEnd,
    pub copied: u32,
    /// Files that were at the destination already (a lost ledger, or a kill before the ledger was written).
    pub already_there: u32,
    pub failed: u32,
    pub bytes: u64,
    /// Files not looked at when the run ended early.
    pub remaining: u32,
    /// Files the destination refuses for their size: left alone until they change.
    pub skipped: u32,
    /// Files the index lists that the bucket no longer holds, not put right by this run.
    pub lost: u32,
    /// Index segments that cannot be read, or numbers no segment carries.
    pub damaged: u32,
    /// Files the bucket held the bytes of already, recorded as held by that object and not uploaded, and their size.
    pub duplicates: u32,
    pub duplicate_bytes: u64,
}

impl Default for BackupResult {
    fn default() -> BackupResult {
        BackupResult { end: BackupEnd::Complete, copied: 0, already_there: 0, failed: 0, bytes: 0, remaining: 0, skipped: 0, lost: 0, damaged: 0, duplicates: 0, duplicate_bytes: 0 }
    }
}

/// What a run reports as it goes (Kotlin `BackupProgress`), read by the host from any thread.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Progress {
    pub done: u32,
    pub total: u32,
    pub bytes_done: u64,
    pub bytes_total: u64,
}

pub trait ProgressSink: Send + Sync {
    fn progress(&self, p: Progress);
}

pub struct BackupEngine {
    pub ledger: Arc<dyn Ledger>,
    pub reader: Arc<dyn SourceReader>,
}

/// `Repository::backup_target`: the saved keys, the destination's door and stores made into a target for one run.
pub fn open_target(
    repo: &crate::repository::Repository,
    parts: crate::repository::BackupParts,
    options: crate::repository::BackupOptions,
    cancel: Arc<Cancel>,
) -> Result<BucketBackupTarget, crate::error::CloudWhy> {
    todo!("S3: Repository.backupTarget")
}

/// `Repository::back_up`: one whole run (plan, uploads, endings in the ledger).
pub fn back_up(repo: &crate::repository::Repository, parts: crate::repository::BackupParts, options: crate::repository::BackupOptions, cancel: Arc<Cancel>) -> BackupResult {
    todo!("S3: the worker's run")
}

impl BackupEngine {
    pub fn run(&self, plan: BackupPlan, target: &BucketBackupTarget, progress: &dyn ProgressSink, cancel: &Arc<Cancel>) -> BackupResult {
        todo!("S3: BackupEngine.run")
    }
}
