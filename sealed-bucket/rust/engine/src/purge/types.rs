//! What the writer of deletions and the purge share (Kotlin `Purge.run(...)`'s call and `PurgeResult`, `PurgePause`,
//! `SegmentAt`; spec/CLOUD_DELETE.md section 6): the writer runs the purge as its step 6, after its own guards, through
//! [`PurgeStep`], and keeps what the purge found in its records. Nothing here reaches a bucket.

use crate::bucket::client::S3Client;
use crate::error::CloudError;
use crate::index_view::{IndexView, Segment2, Tombstone};
use gcb_core::repo::Marker;
use std::collections::{BTreeMap, HashSet};

/// A segment of the index as a purge needs it: what it holds, and when the provider says it was written. One with no time
/// that can be read is given the earliest time there is (`i64::MIN`): everything of its ids then counts as written after
/// it, and nothing of them is erased.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SegmentAt {
    pub segment: Segment2,
    pub modified_ms: i64,
}

/// Why a purge did not look at any id (Kotlin `PurgePause`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PurgePause {
    /// No valid time from the bucket yet in this process.
    Clock,
    /// The marker is not an accepted 2 with a raise time at least a day old.
    Marker,
    /// Part of the list cannot be read, or holds a line of a later format.
    Index,
}

/// What one purge did (Kotlin `PurgeResult`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct PurgeResult {
    /// Ids whose objects are gone now: erased here, or found with nothing left to erase.
    pub erased: Vec<String>,
    /// Ids left alone because something of theirs was written as late as the tombstone's segment, each with the tombstone
    /// it was kept under (by id, in order).
    pub kept: BTreeMap<String, Tombstone>,
    pub paused: Option<PurgePause>,
    /// Ids whose names could only be hidden, or were found hidden: still stored.
    pub hidden: u32,
    /// This key cannot erase a version: known before this run, or found in it.
    pub cannot_erase: bool,
    /// Versions erased, in the order they went: `t/<id>` before `o/<id>` for each id.
    pub requests: u32,
}

/// What the writer hands the purge (the arguments of Kotlin `Purge.run`, and the writer's own choice to list everything
/// first).
pub struct PurgeAsk<'a> {
    /// The purge clock: the earlier of the phone's and the bucket's. `None`: the bucket has given no time yet.
    pub clock_ms: Option<i64>,
    /// `repo.json` as read in this run. `None`: none, or one of a newer format.
    pub marker: Option<Marker>,
    /// The index read whole from the bucket in this run, and each segment read with its time.
    pub view: &'a IndexView,
    pub segments: &'a [SegmentAt],
    /// Ids nothing is asked about and nothing is erased of: recorded as erased on this phone, or with a put back in the queue.
    pub already: &'a HashSet<String>,
    /// This key is known to be unable to erase a version.
    pub cannot_erase: bool,
    /// Asked before each id.
    pub stop: &'a dyn Fn() -> bool,
    /// Kotlin `BucketPurge.preload`: more than `PER_ID_AT_MOST` ids are to be looked at, so the versions under `o/` and
    /// `t/` are listed whole first, in place of two requests an id.
    pub preload: bool,
}

/// The purge as the writer runs it: Kotlin `Purge.run` over a `BucketPurge` of the writer's own client. **The only code
/// that takes anything out of a bucket.** An error is a request that failed (the writer ends its run on it as on any
/// other); nothing that was erased before it is told, which costs one more look at those ids in the next run.
pub trait PurgeStep: Send + Sync {
    fn run(&self, client: &S3Client, ask: &PurgeAsk<'_>) -> Result<PurgeResult, CloudError>;
}

/// The step of a build that has no purge: it erases nothing and fails, so a run that asked for a purge cannot end as done.
pub struct NoPurge;

impl PurgeStep for NoPurge {
    fn run(&self, _: &S3Client, _: &PurgeAsk<'_>) -> Result<PurgeResult, CloudError> {
        Err(CloudError::BadAnswer("no purge in this build"))
    }
}
