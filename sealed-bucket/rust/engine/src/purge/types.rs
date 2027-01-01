//! What the writer of deletions and the purge hand each other (Kotlin `PurgePause`, `PurgeResult` and the call of step 6
//! in `Removals.run`). No bucket call is named here: the one file that may take an object out is `run.rs`.

use crate::bucket::client::S3Client;
use crate::error::CloudError;
use crate::index_view::{IndexView, SegmentAt, Tombstone};
use std::collections::{BTreeMap, HashSet};

/// Why nothing was looked at (Kotlin `PurgePause`).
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
    /// Ids whose objects are gone now: taken out here, or found with nothing left.
    pub erased: Vec<String>,
    /// Ids left alone because something of theirs was written as late as the tombstone's segment, each with the tombstone
    /// it was kept under.
    pub kept: BTreeMap<String, Tombstone>,
    pub paused: Option<PurgePause>,
    /// Ids whose names could only be hidden, or were found hidden: still stored.
    pub hidden: usize,
    /// This key cannot take out a version: known before this run, or found in it.
    pub cannot_erase: bool,
    /// Requests that took out or hid a version and were answered, `t/<id>` before `o/<id>` for each id.
    pub requests: usize,
}

/// A purge that a failed request ended. `so_far` is what it had done by then: the ids wholly gone, the ids kept, the
/// requests answered. The id it was at is in none of its lists (part of it may be gone): the next purge lists it again and
/// takes out what is left. Kotlin throws here and the result is lost; nothing in `so_far` can cause an erase.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PurgeFailed {
    pub error: CloudError,
    pub so_far: PurgeResult,
}

/// What step 6 of the writer's run hands the purge (Kotlin `Removals.run`, the arguments of `Purge.run`).
pub struct PurgeAsk<'a> {
    /// The phone's own clock now. The purge goes by the earlier of it and the bucket's clock, which it asks the client for.
    pub phone_now_ms: i64,
    /// `repo.json` as this run read it back (after any raise); `None` when there is none.
    pub marker: Option<&'a [u8]>,
    /// The index read whole from the bucket in this run, after every line this run stored.
    pub view: &'a IndexView,
    pub segments: &'a [SegmentAt],
    /// Ids nothing is asked about: recorded as gone on this phone, or with a put back waiting in the queue.
    pub already: &'a HashSet<String>,
    /// This access key is on record as unable to take out a version.
    pub cannot_erase: bool,
}

/// Step 6 as the writer calls it: the real one is in `run.rs`; a test of the writer hands in its own.
pub trait PurgeStep: Send + Sync {
    /// `stop` is asked before each id. A pause is an answer (`paused`), never an error.
    fn purge(&self, s3: &S3Client, ask: &PurgeAsk<'_>, stop: &dyn Fn() -> bool) -> Result<PurgeResult, PurgeFailed>;
}
