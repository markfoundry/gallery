//! Kotlin `KeyedTarget` (BackupTarget.kt) and `BucketBackupTarget`: the bucket as a backup target (docs/CLOUD_BACKUP.md).
//! Each file is sealed on the phone as it is read, uploaded in parts (one buffer per upload), filed under an id worked out
//! from its key, size and modified time, and listed in the sealed index only after its object is complete and its length
//! checked. It never deletes from the bucket. A bucket that cannot be used ends the run; a file that fails alone fails alone.
//! One client, as in Kotlin: the run's end halts it (`S3Client::halt`) while uploads are in flight and lifts the halt once they
//! have ended, so the last segment of the index still reaches the bucket.

use crate::backup::content_ids::{ContentIds, ContentSource};
use crate::backup::engine::BackupResult;
use crate::backup::endings;
use crate::backup::journal::{CloudIndex, IndexRead, RunKeys, FLUSH_EVERY};
use crate::backup::keyed_uploads::{Attempt, Halt};
use crate::backup::slots::MAX;
use crate::backup::state::CloudState;
use crate::bucket::client::S3Client;
use crate::cancel::Cancel;
use crate::entry::{repo, CloudEntry};
use crate::error::{CloudError, CloudWhy};
use crate::library::segments::SegmentCache;
use crate::ports::{BackupRecord, BackupSource, Clock, Log, Rng, SourceReader, Store, ThumbnailMaker};
use gcb_core::format::{data_start, object_length, ID, KIND_ORIGINAL, KIND_THUMB};
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use zeroize::Zeroizing;

/// Why a call of the target did not go through (Kotlin's exception classes).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Fail {
    /// The destination cannot be used now: the run ends with it (Kotlin `CloudUnavailable`, `CloudFull`).
    Cloud(CloudWhy),
    /// The run's own stop reached a request (Kotlin `InterruptedIOException`).
    Stopped,
    /// This file alone failed (Kotlin `IOException`).
    File,
    /// The file is too big for its parts (Kotlin `TargetFileTooBig`).
    TooBig,
    /// The ledger could not be written: the phone has no room (Kotlin `LedgerFull`). The run ends `PhoneFull`.
    LedgerFull,
    /// The ledger refused a write for any other reason (in Kotlin a throw of the ledger's that is not `LedgerFull`, which
    /// leaves `run` as it was thrown): never a full phone. The run puts its target down and then fails as Kotlin's does.
    Ledger,
    /// Too little room at the destination (Kotlin `BackupSpace.Refused`; a bucket never says its room).
    Refused { needed: u64, free: u64 },
}

/// What one upload stored, for the ledger row (Kotlin `StoredCopy`, `KeyedTarget::stored_as`): `sha256`, the SHA-256 (lower-case
/// hex) of the plain bytes as they went into the seal (hashed from the stream that was sealed, never from a second read of the
/// file), and `tag`, the destination's tag of the stored object, made only when that tag is the checksum of the very bytes sent
/// (a bucket: its `ETag` after the write, equal to the MD5 form of the sealed bytes). A destination whose tag is of another form
/// makes none.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StoredCopy {
    pub sha256: String,
    pub tag: String,
}

/// Kotlin `Deletions`: what a destination's list says of deleted items, by the place a ledger row names (`o/<id>`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Deletions {
    /// Every place deleted from the backup, with the time of the tombstone that decides it.
    pub removed_at: HashMap<String, i64>,
    /// The places asked about that are live, with the time of the entry shown.
    pub live_at: HashMap<String, i64>,
    /// The bytes the destination fetched to say this (0 when it read nothing new).
    pub fetched_bytes: u64,
}

/// The places a read of the index says were deleted, each with the time of the tombstone that decides it.
fn removed_at(read: &IndexRead) -> HashMap<String, i64> {
    read.deleted.iter().map(|d| (format!("o/{}", d.tombstone.id), d.tombstone.at_ms)).collect()
}

/// Kotlin `KeyedTarget`: a target that names each file by what it is. Called from the run's thread and, for `already_has`,
/// `holder_of` and `copy`, from the uploads' threads (one file each).
pub trait KeyedTarget: Send + Sync {
    /// What the ledger files its records under (Kotlin `BackupTargetIds.cloud`).
    fn id(&self) -> String;
    /// Asked before a run that has files to write.
    fn preflight(&self) -> Result<(), Fail> {
        Ok(())
    }
    /// Asked at the start of a run with the ledger's row count: the target may check its records against the bucket.
    fn prepare(&self, _ledger_rows: usize) -> Result<(), Fail> {
        Ok(())
    }
    fn needs_replan(&self) -> bool {
        false
    }
    fn is_there(&self, _record: &BackupRecord) -> bool {
        true
    }
    fn planned(&self, _pending: usize, _ledger_rows: usize) -> Result<(), Fail> {
        Ok(())
    }
    /// What the destination's list says was deleted from the backup, read once a run before the first upload; `asked` are
    /// the places (`o/<id>`) of the ledger's removed rows, for which it also says whether the item is live again. `None`: a
    /// destination nothing is ever deleted from. A list that cannot be fetched is an `Err` that ends the run, so nothing is
    /// uploaded on a guess. No default on purpose: a target that passed it by would turn the whole filter off.
    fn deletions(&self, asked: &HashSet<String>) -> Result<Option<Deletions>, Fail>;
    /// These places are to be backed up again though their ids were deleted ("Back up again": the ledger's removed row is
    /// marked): the destination sends each as a new copy whatever it holds of the id, with an entry later than the deletion.
    fn back_up_again(&self, _places: &HashSet<String>) {}
    /// Places whose id was deleted from the backup while this run went on (found when the list was looked at again before a
    /// segment was stored), with the tombstone's time: asked after `finish_run`, so the ledger's row of a file this run sent
    /// and another device deleted is settled at once.
    fn deleted_meanwhile(&self) -> HashMap<String, i64> {
        HashMap::new()
    }
    /// Asked after `finish_run`: whether every file this destination was sent is in the list a restore reads. A bucket whose
    /// entries are still only in this device's journal looks at the bucket and tries once more to store them, and answers
    /// false while any is left. A target with no list of its own answers true. Never fails.
    fn listed(&self) -> bool {
        true
    }
    fn lost_count(&self) -> u32 {
        0
    }
    fn damaged_count(&self) -> u32 {
        0
    }
    /// The end of a run however it ended: the target puts down what it holds. Never fails.
    fn finish_run(&self) {}
    /// Counts the runs in a row that could not reach the destination and answers the count kept.
    fn note_end(&self, _result: &BackupResult) -> u32 {
        0
    }
    fn uploads_at_once(&self) -> u32 {
        1
    }
    fn upload_memory(&self, _source: &BackupSource) -> u64 {
        0
    }
    fn upload_memory_budget(&self) -> u64 {
        u64::MAX
    }
    /// Reads what the destination holds by content, once a run; false: nothing is hashed.
    fn read_contents(&self) -> bool {
        false
    }
    /// The ledger path of an object that holds exactly `source`'s bytes (SHA-256 `sha256`) and is whole now.
    fn holder_of(&self, _source: &BackupSource, _sha256: &str) -> Result<Option<String>, Fail> {
        Ok(None)
    }
    /// The run ended while uploads were in flight (`on`), or every upload has ended (`!on`).
    fn halt(&self, _on: bool) {}
    /// `source` is at the destination already (found by its id, not by listing).
    fn already_has(&self, source: &BackupSource) -> Result<bool, Fail>;
    /// What the ledger keeps as the place of `source`.
    fn path_for(&self, source: &BackupSource) -> String;
    /// What this run's own upload of `source` stored, asked once after its copy for the ledger row: `None` when this run did not
    /// upload it (found there, a duplicate) or when the destination did not vouch for the bytes. Given once, then forgotten.
    fn stored_as(&self, _source: &BackupSource) -> Option<StoredCopy> {
        None
    }
    /// One try at copying `source` (Kotlin `startFile` and the engine's `attempt`): read by ranges, asking `halt` between reads.
    fn copy(&self, source: &BackupSource, reader: &dyn SourceReader, halt: &dyn Halt, partial: &dyn Fn(u64)) -> Result<Attempt, Fail>;
}

pub const MIN_PART: u64 = 8 * 1024 * 1024;
pub const MAX_PARTS: u64 = 9000;
pub const MAX_PART: u64 = 64 * 1024 * 1024;
/// Transient failures in a row that end a run as `NoConnection`.
const BREAKER: u32 = 3;
const FOREIGN_UPLOAD_AGE_MS: i64 = 24 * 60 * 60 * 1000;
/// Failed attempts to abort one of this phone's own stale uploads, over as many runs, before the id is let go.
const ABORT_TRIES: u32 = 5;
pub const RECONCILE_EVERY_MS: i64 = 7 * 24 * 60 * 60 * 1000;
pub const MAX_ADOPTED: usize = 500;
/// The metadata header that tags an original (Kotlin `S3Client.TAG_HEADER`).
pub const TAG_HEADER: &str = "x-amz-meta-gcb-m";
/// Bytes read per range from the phone.
const READ: u64 = crate::backup::engine::CHUNK;

/// `max(8 MiB, ceil(length / 9000))`: under every provider's 10,000-part limit; above `MAX_PART` when too big.
pub fn part_size(object_length: u64) -> u64 {
    let need = object_length.div_ceil(MAX_PARTS);
    if need > MAX_PART { MAX_PART + 1 } else { need.max(MIN_PART) }
}

/// Kotlin `BackupTargetIds.cloud`.
pub fn target_id(host: &str, bucket: &str, prefix: &str) -> String {
    format!("cloud:{host}/{bucket}/{prefix}")
}

fn is_object_name(name: &str) -> bool {
    gcb_core::hex_array::<ID>(name).is_ok()
}

fn lock<T>(m: &Mutex<T>) -> MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Whether a source's file is in a private folder (the host's rule).
pub type IsPrivate = dyn Fn(&BackupSource) -> bool + Send + Sync;

/// What a `BucketBackupTarget` is made of.
pub struct TargetParts {
    pub client: Arc<S3Client>,
    pub keys: Arc<RunKeys>,
    /// The recovery code's secret (repo.json's check, `k`'s key).
    pub code: Zeroizing<[u8; 16]>,
    /// `Host.keep`; `None`: no journal or state file.
    pub keep: Option<Arc<dyn Store>>,
    pub stamp: String,
    pub target_id: String,
    pub thumbnails: Arc<dyn ThumbnailMaker>,
    pub is_private: Arc<IsPrivate>,
    pub clock: Arc<dyn Clock>,
    pub rng: Arc<dyn Rng>,
    pub log: Arc<dyn Log>,
    pub uploads_at_once: u32,
    pub contents: Option<Arc<dyn ContentSource>>,
    pub flush_every: usize,
    pub adopt_at_most: usize,
}

/// The counts of the last reconcile's strays: objects whose names are not the format's. A warning, never read.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct Strays {
    pub segments: usize,
    pub objects: usize,
    pub thumbnails: usize,
}

pub struct BucketBackupTarget {
    client: Arc<S3Client>,
    keys: Arc<RunKeys>,
    code: Zeroizing<[u8; 16]>,
    index: CloudIndex,
    state: Arc<CloudState>,
    id: String,
    thumbnails: Arc<dyn ThumbnailMaker>,
    is_private: Arc<IsPrivate>,
    clock: Arc<dyn Clock>,
    log: Arc<dyn Log>,
    uploads_at_once: u32,
    contents: Option<Arc<dyn ContentSource>>,
    flush_every: usize,
    adopt_at_most: usize,
    /// Ids and sizes of one listing of `o/` (a reconcile, or a first run with no ledger row).
    listing: Mutex<Option<Arc<HashMap<String, u64>>>>,
    /// Ids the index lists whose object is missing or the wrong length, not written again by this run.
    lost: Mutex<HashSet<String>>,
    damaged: AtomicU32,
    replan: AtomicBool,
    verified: AtomicBool,
    refused: AtomicBool,
    strays: Mutex<Strays>,
    /// What this run's own check of the index (`reconcile`) found deleted, by place; `None` when no check ran in this run.
    deleted_at_check: Mutex<Option<HashMap<String, i64>>>,
    /// When the cloud library last found files in the bucket that no index segment names (0: it found none): the check of
    /// the index against the bucket, which writes their entries, is then due in this run and does not wait for its seven
    /// days (Kotlin `unlistedAt`).
    unlisted_at: Arc<dyn Fn() -> i64 + Send + Sync>,
    /// The names of the index segments this run has read; `None` before any read. Before each segment this run uploads, the
    /// ones listed since are read and an entry whose id has a tombstone in them is dropped (spec/CLOUD_DELETE.md section
    /// 5.3). With nothing read yet (entries an earlier run left in the journal) every segment is looked at.
    seen_segments: Mutex<Option<HashSet<String>>>,
    /// Places a look before a segment upload found deleted since the run read the list (`deleted_meanwhile`).
    late: Mutex<HashMap<String, i64>>,
    /// The time of the tombstone that decides each deleted id, as this run's read of the list said: an entry written for
    /// such an id is later than it.
    deleted_at: Mutex<HashMap<String, i64>>,
    /// Ids to send as a new copy whatever the bucket holds of them ("Back up again").
    again: Mutex<HashSet<String>>,
    /// Ids this run wrote an entry for as a new copy, later than the tombstone it read: such an entry is not left out for a
    /// deletion seen earlier (`flush_live`).
    sent_anew: Mutex<HashSet<String>>,
    /// The marker this run read when it was a good one that says 1: what `raise_over_lines` writes over, and only while it
    /// still reads the same.
    good_marker: Mutex<Option<Vec<u8>>>,
    by_content: Mutex<Option<Arc<ContentIds>>>,
    /// The objects this run uploaded, by the SHA-256 of what was sent, with their size.
    uploaded: Mutex<HashMap<String, (String, u64)>>,
    /// The ids this run started to write: never taken on the content list's word.
    written: Mutex<HashSet<String>>,
    /// What this run's uploads stored, by object id, until the engine takes each for its ledger row (`stored_as`).
    stored: Mutex<HashMap<String, StoredCopy>>,
    spare_parts: Mutex<Vec<Vec<u8>>>,
    part_bytes: AtomicU64,
    most_parts: AtomicU64,
}

impl BucketBackupTarget {
    pub fn new(p: TargetParts) -> BucketBackupTarget {
        let state = Arc::new(CloudState::new(p.keep.clone(), Some(p.stamp.clone())));
        let index = CloudIndex::new(p.client.clone(), p.keys.clone(), p.keep, state.clone(), p.rng, &p.stamp);
        let lost = state.lost_ids().into_iter().collect();
        let damaged = state.damaged_segments().max(0) as u32;
        BucketBackupTarget {
            client: p.client,
            keys: p.keys,
            code: p.code,
            index,
            state,
            id: p.target_id,
            thumbnails: p.thumbnails,
            is_private: p.is_private,
            clock: p.clock,
            log: p.log,
            uploads_at_once: p.uploads_at_once.clamp(1, MAX),
            contents: p.contents,
            flush_every: p.flush_every,
            adopt_at_most: p.adopt_at_most,
            listing: Mutex::new(None),
            lost: Mutex::new(lost),
            damaged: AtomicU32::new(damaged),
            replan: AtomicBool::new(false),
            verified: AtomicBool::new(false),
            refused: AtomicBool::new(false),
            strays: Mutex::new(Strays::default()),
            deleted_at_check: Mutex::new(None),
            unlisted_at: Arc::new(|| 0),
            seen_segments: Mutex::new(None),
            late: Mutex::new(HashMap::new()),
            deleted_at: Mutex::new(HashMap::new()),
            again: Mutex::new(HashSet::new()),
            sent_anew: Mutex::new(HashSet::new()),
            good_marker: Mutex::new(None),
            by_content: Mutex::new(None),
            uploaded: Mutex::new(HashMap::new()),
            written: Mutex::new(HashSet::new()),
            stored: Mutex::new(HashMap::new()),
            spare_parts: Mutex::new(Vec::new()),
            part_bytes: AtomicU64::new(0),
            most_parts: AtomicU64::new(0),
        }
    }

    /// This target told when the library last saw files no segment names (Kotlin's `unlistedAt` argument).
    pub fn with_unlisted_at(mut self, unlisted_at: Arc<dyn Fn() -> i64 + Send + Sync>) -> BucketBackupTarget {
        self.unlisted_at = unlisted_at;
        self
    }

    /// What this target read of the journal and of the state is given up: the next question reads both files again
    /// (Kotlin `reopen`). For a target asked after its run ended, with every other writer of them shut out (the run flag).
    pub fn reopen(&self) {
        self.index.reopen();
        self.state.reopen();
    }

    pub fn index(&self) -> &CloudIndex {
        &self.index
    }

    pub fn state(&self) -> &CloudState {
        &self.state
    }

    pub fn strays(&self) -> Strays {
        *lock(&self.strays)
    }

    /// The most bytes of part buffers held at once (what 13.11 bounds).
    pub fn most_part_bytes(&self) -> u64 {
        self.most_parts.load(Ordering::SeqCst)
    }

    fn w(&self, message: &str) {
        self.log.w("BucketBackupTarget".to_owned(), message.to_owned());
    }

    /// The bucket's own time (spec/CLOUD_DELETE.md section 2.1), or `None` while no answer gave one: what needs it waits,
    /// and never takes the phone's clock in its place.
    fn bucket_now(&self) -> Option<i64> {
        self.client.bucket_clock.now_ms()
    }

    // ------------------------------------------------------------------------------------------------- failure classes

    /// Kotlin `guarded`: what the bucket said as the engine's failure classes; three transient failures in a row end the run.
    fn guard<T>(&self, r: Result<T, CloudError>) -> Result<T, Fail> {
        match r {
            Ok(v) => Ok(v),
            Err(CloudError::Unavailable(why)) => Err(Fail::Cloud(why)),
            Err(CloudError::Stopped) => Err(Fail::Stopped),
            Err(e) if crate::bucket::errors::is_transient(&e) && self.client.failed_in_a_row() >= BREAKER => Err(Fail::Cloud(CloudWhy::NoConnection)),
            Err(_) => Err(Fail::File),
        }
    }

    /// Kotlin `startOfRun`: the first requests; whatever stops them other than a stop ends the run as `NoConnection`.
    fn start_of_run<T>(&self, r: Result<T, Fail>) -> Result<T, Fail> {
        match r {
            Err(Fail::Cloud(w)) => Err(Fail::Cloud(w)),
            Err(Fail::Stopped) => Err(Fail::Stopped),
            Err(_) => Err(Fail::Cloud(CloudWhy::NoConnection)),
            Ok(v) => Ok(v),
        }
    }

    /// Whether `e` must end the run (a stop, an unusable bucket); anything else is for the caller to weigh.
    fn ends_the_run(e: &CloudError) -> Option<Fail> {
        match e {
            CloudError::Unavailable(w) => Some(Fail::Cloud(*w)),
            CloudError::Stopped => Some(Fail::Stopped),
            _ => None,
        }
    }

    /// An answer of the request's own (a 4xx that is not a rate limit or a timeout): the id is gone or not ours, or this key
    /// may not do it. Kotlin weighs the raw status before it classifies; the client here answers classified errors, so the
    /// reasons that only a 4xx gives (a key, a clock, a bucket a 404 names) count as refused too: the key was already shown
    /// to work by the requests before this one. A full bucket stays a reason to end (a 507 says it as well as a 403).
    fn refused(e: &CloudError) -> bool {
        match e {
            CloudError::Missing => true,
            CloudError::Refused { status, .. } => (400..=499).contains(status) && *status != 408 && *status != 429,
            CloudError::Unavailable(CloudWhy::WrongKey | CloudWhy::Clock | CloudWhy::NoBucket) => true,
            _ => false,
        }
    }

    // ------------------------------------------------------------------------------------------------------ preflight

    /// Kotlin `verifyRepository`: usable, not of a newer format, and holding a key object this phone's key opens. Once a run.
    fn verify_repository(&self) -> Result<(), Fail> {
        if self.verified.load(Ordering::SeqCst) {
            return Ok(());
        }
        let r = self.verify_once();
        if matches!(r, Err(Fail::Cloud(CloudWhy::NewerFormat | CloudWhy::WrongCode))) {
            self.refused.store(true, Ordering::SeqCst);
        }
        r?;
        self.verified.store(true, Ordering::SeqCst);
        Ok(())
    }

    fn verify_once(&self) -> Result<(), Fail> {
        // The first request: a listing needs only the right to list and tells a missing bucket from a missing object.
        self.guard(self.client.list_page("", 1, None))?;
        let marker = self.guard(self.client.marker())?;
        if marker.as_deref().is_some_and(repo::is_newer) {
            return Err(Fail::Cloud(CloudWhy::NewerFormat));
        }
        self.check_key_object()?;
        // The key object opens to this phone's key: a marker that is missing or damaged is written again. The version written
        // is never lower than the bucket said (its marker's text, or a line of format 2 in its index), so the index is read first.
        match marker.as_deref().and_then(repo::parse_repo).filter(|r| r.is_for(&self.code)) {
            None => {
                let raises = self.index.read().map_err(|e| self.guard::<()>(Err(e)).unwrap_err())?.raises_marker;
                let version = repo::repair_version(marker.as_deref(), raises, Some(self.state.format()));
                // The read took a while: a marker another device wrote meanwhile is not written over. This run goes on (the key
                // object opened), and the next one looks again.
                if self.guard(self.client.marker())? == marker {
                    self.write_marker(version)?;
                } else {
                    self.w("verify: the marker changed while the list was read, left as it is");
                }
            }
            Some(r) => {
                self.state.saw_format(r.version).map_err(|_| Fail::File)?;
                *lock(&self.good_marker) = marker.filter(|_| r.version < repo::MARKER_MAX);
            }
        }
        Ok(())
    }

    /// Kotlin `raiseOverLines`: a good marker that says 1 over a list that holds a line of format 2 or later (a version 1 app
    /// wrote it over a bucket that holds deletions, or this device saw it say 2 before) is raised again, so older apps
    /// refuse the bucket and do not bring deleted items back (spec/CLOUD_DELETE.md sections 4 and 16). Made right after a
    /// read of the list in this run, with the same read-back as any repair; a marker that changed since is left. A raise
    /// that cannot be made now is logged and the run goes on, unless what stopped it ends the run.
    fn raise_over_lines(&self, raises: bool) -> Result<(), Fail> {
        let Some(was) = lock(&self.good_marker).clone() else { return Ok(()) };
        if !raises && self.state.format() < repo::MARKER_MAX {
            return Ok(());
        }
        *lock(&self.good_marker) = None;
        let raised = self.client.marker().and_then(|now| if now.as_deref() == Some(&was[..]) { self.put_marker(repo::MARKER_MAX) } else { Ok(()) });
        if let Err(e) = raised {
            if let Some(f) = Self::ends_the_run(&e) {
                return Err(f);
            }
            self.w("raise: the marker could not be raised now, the run goes on");
        }
        Ok(())
    }

    /// The marker is informational: written again and read back; a read-back that differs is logged and no more. A 2
    /// carries when it was raised (`r`), by the bucket's own clock (every call so far gave it), never the phone's; none when
    /// the bucket gave no time ("just raised": the purge waits, which is safe).
    fn write_marker(&self, version: i32) -> Result<(), Fail> {
        self.guard(self.put_marker(version))
    }

    fn put_marker(&self, version: i32) -> Result<(), CloudError> {
        let text = repo::repo_json_of(&self.code, version, self.bucket_now()).ok_or(CloudError::BadAnswer("the marker's version"))?;
        self.client.put("repo.json", text, &[])?;
        self.state.saw_format(version).map_err(crate::backup::journal::local)?;
        *lock(&self.good_marker) = None;
        match self.client.marker() {
            Ok(Some(b)) if repo::parse_repo(&b).is_some_and(|r| r.is_for(&self.code)) => {}
            Ok(_) => self.w("writeMarker: the marker read back is not the one written, the run goes on"),
            Err(e) => {
                if Self::ends_the_run(&e).is_some() {
                    return Err(e);
                }
                self.w("writeMarker: the marker could not be read back, the run goes on");
            }
        }
        Ok(())
    }

    /// The key object must open to this phone's master key; one that is gone is written again and read back.
    fn check_key_object(&self) -> Result<(), Fail> {
        let master: &[u8; 32] = &self.keys.master;
        if !repo::usable(master) {
            return Err(Fail::Cloud(CloudWhy::NoSecrets));
        }
        let obj = match self.guard(self.client.key_object())? {
            Some(o) => o,
            None => {
                // The folder was wiped or replaced: the weekly check is due now, numbering restarts, the engine plans again.
                self.state.clear_reconciled().map_err(|_| Fail::File)?;
                self.state.restart_sequence().map_err(|_| Fail::File)?;
                self.replan.store(true, Ordering::SeqCst);
                let wrapped = repo::wrap_master(&self.code, master).map_err(|_| Fail::Cloud(CloudWhy::NoSecrets))?;
                self.guard(self.client.put("k", wrapped, &[]))?;
                self.guard(self.client.key_object())?.ok_or(Fail::Cloud(CloudWhy::WrongCode))?
            }
        };
        let opened = repo::unwrap_master(&self.code, &obj).map_err(|_| Fail::Cloud(CloudWhy::WrongCode))?;
        // In constant time, as Kotlin's `MessageDigest.isEqual`.
        if !crate::setup::cloud_setup::same(&opened[..], &master[..]) {
            return Err(Fail::Cloud(CloudWhy::WrongCode));
        }
        Ok(())
    }

    /// Kotlin `abortStale`: ours by the id this phone kept, anyone else's only when a day old. Never a reason to stop, except
    /// a stop and a bucket that cannot be used.
    fn abort_stale(&self) -> Result<(), Fail> {
        for (name, upload_id) in self.state.all() {
            match self.client.abort_upload(&name, &upload_id) {
                Ok(()) => {
                    let _ = self.state.remove(&name, &upload_id);
                }
                Err(e) => {
                    let refused = Self::refused(&e);
                    if !refused {
                        if let Some(f) = Self::ends_the_run(&e) {
                            return Err(f);
                        }
                    }
                    if refused || self.state.abort_failed(&name, &upload_id).unwrap_or(0) >= ABORT_TRIES {
                        let _ = self.state.remove(&name, &upload_id);
                    }
                }
            }
        }
        let cutoff = self.clock.now_ms() - FOREIGN_UPLOAD_AGE_MS;
        let foreign = self.client.list_uploads("o/").and_then(|all| {
            for u in all.iter().filter(|u| u.initiated_ms >= 1 && u.initiated_ms < cutoff) {
                self.client.abort_upload(&u.key, &u.upload_id)?;
            }
            Ok(())
        });
        if let Err(e) = foreign {
            if !Self::refused(&e) {
                if let Some(f) = Self::ends_the_run(&e) {
                    return Err(f);
                }
            }
        }
        Ok(())
    }

    // ------------------------------------------------------------------------------------------------------ reconcile

    /// Every object under `o/`. A listing that ended before its end is a failure here (`S3Client::list`), never a short
    /// map: the weekly check would call every entry past it lost and the list undamaged. The check is then not made this
    /// time, and what the last one wrote down stands.
    fn list_objects(&self) -> Result<HashMap<String, u64>, Fail> {
        let all = self.guard(self.client.list("o/"))?;
        Ok(all.into_iter().map(|o| (o.key.strip_prefix("o/").unwrap_or(&o.key).to_owned(), o.size)).collect())
    }

    fn reconcile(&self) -> Result<(), Fail> {
        let objects = self.list_objects()?;
        let read = self.index.read().map_err(|e| self.guard::<()>(Err(e)).unwrap_err())?;
        let stray_objects = objects.keys().filter(|k| !is_object_name(k)).count();
        let thumbs = self.guard(self.client.list("t/"))?;
        let stray_thumbs = thumbs.iter().filter(|t| !is_object_name(t.key.strip_prefix("t/").unwrap_or(&t.key))).count();
        *lock(&self.strays) = Strays { segments: read.strays, objects: stray_objects, thumbnails: stray_thumbs };
        if read.duplicate_seqs > 0 || read.strays > 0 || stray_objects > 0 || stray_thumbs > 0 {
            self.w(&format!("reconcile: index segments sharing a number={}, strays under x/={}, under o/={stray_objects}, under t/={stray_thumbs}", read.duplicate_seqs, read.strays));
        }
        // An id deleted from the backup is named too: an object of it still in the bucket (held, or not erased yet) is never
        // made into an entry again, and one that is gone is no loss, because only the entries of live ids are set beside the
        // listing (spec/CLOUD_DELETE.md section 3.6).
        let named: HashSet<&str> = read.entries.iter().map(|e| e.id.as_str()).chain(read.deleted.iter().map(|d| d.tombstone.id.as_str())).collect();
        *lock(&self.seen_segments) = Some(read.names.clone());
        *lock(&self.deleted_at_check) = Some(removed_at(&read));
        self.raise_over_lines(read.raises_marker)?;
        let mut missing: Vec<String> = Vec::new();
        for e in &read.entries {
            let want = object_length(KIND_ORIGINAL, e.size).ok();
            if objects.get(&e.id).copied() != want && !missing.contains(&e.id) {
                missing.push(e.id.clone());
            }
        }
        self.index.seed(read.entries.iter().filter(|e| !e.rebuilt).map(|e| e.id.clone())).map_err(|_| Fail::File)?;
        // After the last object an earlier unfinished check looked at, in the bucket's own order.
        let from = self.state.adopted_up_to();
        let mut todo: Vec<String> = objects.keys().filter(|k| !named.contains(k.as_str()) && k.as_str() > from.as_str() && is_object_name(k)).cloned().collect();
        todo.sort();
        let batch: Vec<String> = todo.iter().take(self.adopt_at_most).cloned().collect();
        let mut adopted = 0usize;
        for hex in &batch {
            if self.adopt(hex, objects[hex])? {
                adopted += 1;
            }
        }
        *lock(&self.lost) = missing.iter().cloned().collect();
        // Objects no entry names after this check: the ones left for the next run, and the ones looked at (now or before)
        // and left alone.
        let unnamed = objects.keys().filter(|k| !named.contains(k.as_str()) && is_object_name(k)).count() - adopted;
        // A segment that does not open also leaves a gap: the larger of the two is the damage, not their sum. **It is
        // damage only while a file may be missing from the list with it**: once every object the bucket holds has an entry
        // (the list's own, or one made again from its block, now or by an earlier check), nothing is, and a gap that can
        // never be filled is not said for ever.
        // An object of an id the list says was deleted is named by its tombstone, and a part of the list that cannot be
        // read may hold the later line that put it back: while such an object is held, a file may be missing too.
        let held_deleted = read.deleted.iter().filter(|d| objects.contains_key(&d.tombstone.id)).count();
        let damaged = if unnamed == 0 && held_deleted == 0 { 0 } else { read.unreadable.max(read.gaps.len()) + read.bad_lines };
        self.damaged.store(damaged as u32, Ordering::SeqCst);
        *lock(&self.listing) = Some(Arc::new(objects));
        self.replan.store(false, Ordering::SeqCst);
        let done = todo.len() <= self.adopt_at_most;
        let next = i32::try_from(read.max_seq).unwrap_or(i32::MAX - 1) + 1;
        self.state
            .set_reconciled(self.clock.now_ms(), next, &missing, damaged as i32, done, batch.last().map_or("", |s| s.as_str()))
            .map_err(|_| Fail::File)
    }

    /// An object no entry names: its own metadata block says what it is (someone else's, or one that does not open, is left).
    /// Whether it got an entry.
    fn adopt(&self, hex: &str, length: u64) -> Result<bool, Fail> {
        let Ok(id) = gcb_core::hex_array::<ID>(hex) else { return Ok(false) };
        if length < data_start(KIND_ORIGINAL) {
            return Ok(false);
        }
        let Some(entry) = self.meta_of(&id, hex, length)? else { return Ok(false) };
        if object_length(KIND_ORIGINAL, entry.size).ok() != Some(length) {
            return Ok(false);
        }
        // The block's own time and a mark: a full entry of this id beats this one whatever the times.
        self.index.add(CloudEntry { rebuilt: true, ..entry }).map_err(|_| Fail::File)?;
        Ok(true)
    }

    /// What the object's authenticated metadata block says (one ranged read of its first bytes), or `None`.
    fn meta_of(&self, id: &[u8; ID], hex: &str, total: u64) -> Result<Option<CloudEntry>, Fail> {
        // The answer's total must be the object's own length (the listing named it): another length is not about this object.
        let Some(first) = self.guard(self.client.first_bytes(&format!("o/{hex}"), data_start(KIND_ORIGINAL), Some(total)))? else { return Ok(None) };
        let Ok(json) = gcb_core::container::open_meta(&self.keys.master[..], id, &first) else { return Ok(None) };
        Ok(std::str::from_utf8(&json).ok().and_then(CloudEntry::from_json).filter(|e| e.id == hex))
    }

    fn entry_of(&self, s: &BackupSource, hex: &str, thumbnail: bool) -> CloudEntry {
        CloudEntry {
            id: hex.to_owned(),
            name: s.name.clone(),
            folder: s.relative_path.clone(),
            mime: s.mime.clone(),
            size: s.size_bytes,
            modified_ms: s.modified_ms,
            taken_ms: s.taken_ms,
            width: i32::try_from(s.width).unwrap_or(0),
            height: i32::try_from(s.height).unwrap_or(0),
            private_folder: (self.is_private)(s),
            sha256: None,
            thumbnail,
            at_ms: self.clock.now_ms(),
            rebuilt: false,
        }
    }

    fn id_of(&self, s: &BackupSource) -> Result<[u8; ID], Fail> {
        self.keys.cloud.id(&s.key, s.size_bytes, s.modified_ms).map_err(|_| Fail::File)
    }

    /// A segment that cannot be stored now stays in the journal; only a bucket that cannot be used at all is passed on.
    fn flush_quietly(&self) -> Result<(), Fail> {
        match self.flush_live() {
            Err(e) => Self::ends_the_run(&e).map_or(Ok(()), Err),
            Ok(()) => Ok(()),
        }
    }

    /// Kotlin `flushLive`: stores the journal, without the entries of ids deleted since the list was read, whichever look of
    /// this run read the tombstone. A look that fails stores nothing: the entries wait in the journal.
    fn flush_live(&self) -> Result<(), CloudError> {
        let mut seen = lock(&self.seen_segments);
        // Every deletion seen since the list was read, not this look's alone: an upload may end after the look that read its
        // id's tombstone, and its entry (dated by this phone) would then be stored by a flush that does not read that
        // segment again. A copy this run sent anew, later than its tombstone, stays.
        let gone = &mut |found: &HashMap<String, i64>| {
            let mut late = lock(&self.late);
            for (id, at) in found {
                let kept = late.entry(format!("o/{id}")).or_insert(*at);
                *kept = (*kept).max(*at);
            }
            let anew = lock(&self.sent_anew);
            let ids = late.keys().map(|place| place.strip_prefix("o/").unwrap_or(place)).chain(found.keys().map(String::as_str));
            ids.filter(|id| !anew.contains(*id)).map(str::to_owned).collect::<HashSet<String>>()
        };
        let dropped = &mut |n: usize| self.log.i("BucketBackupTarget".to_owned(), format!("flush: entries left out for ids deleted meanwhile={n}"));
        self.index.flush_live(seen.get_or_insert_with(HashSet::new), gone, dropped).map(|_| ())
    }

    /// Kotlin `entryTime`, when the entry of an upload is dated (spec/CLOUD_DELETE.md section 3.7): the phone's time, as
    /// ever, for an id no tombstone names; later than the tombstone, by the bucket's own clock, for one that has one, so the
    /// new copy is live whatever this phone's clock says. With no time from the bucket such an entry is not written: the
    /// file fails and is tried again.
    fn entry_time(&self, hex: &str) -> Result<i64, Fail> {
        let Some(t) = lock(&self.deleted_at).get(hex).copied() else { return Ok(self.clock.now_ms()) };
        let clock = self.bucket_now().ok_or(Fail::File)?;
        let at = clock.max(t.saturating_add(1));
        if at == i64::MAX {
            return Err(Fail::File);
        }
        Ok(at)
    }

    // ------------------------------------------------------------------------------------------------- part buffers

    /// A part buffer and the bytes it is counted as. A buffer is made only when none is spare, so there are never more than
    /// uploads ran at once.
    fn take_part(&self, capacity: u64) -> (Vec<u8>, u64) {
        if capacity <= MIN_PART {
            if let Some(b) = lock(&self.spare_parts).pop() {
                return (b, MIN_PART);
            }
        }
        let size = capacity.max(MIN_PART);
        let now = self.part_bytes.fetch_add(size, Ordering::SeqCst) + size;
        self.most_parts.fetch_max(now, Ordering::SeqCst);
        (Vec::with_capacity(size as usize), size)
    }

    fn give_back(&self, buffer: Option<Vec<u8>>, counted: u64) {
        // A larger part (a file over about 75 GB) goes with its file, and so does one whose bytes went out whole.
        match buffer {
            Some(mut b) if counted == MIN_PART => {
                b.clear();
                lock(&self.spare_parts).push(b);
            }
            _ => {
                self.part_bytes.fetch_sub(counted, Ordering::SeqCst);
            }
        }
    }
}

/// One file's upload (Kotlin `BucketBackupTarget.Upload`): the sealer, the part being filled, the parts sent.
struct Upload<'t> {
    t: &'t BucketBackupTarget,
    hex: String,
    object: String,
    total: u64,
    capacity: u64,
    single: bool,
    sealer: Option<gcb_core::container::Sealer>,
    sha: Option<gcb_core::hash::ContentHasher>,
    thumb: Option<Vec<u8>>,
    entry: CloudEntry,
    meta: Vec<(String, String)>,
    upload_id: Option<String>,
    etags: Vec<(u32, String)>,
    /// The MD5 of each sealed part as it was sent, in order: the tag a bucket makes of them is compared with its own.
    part_md5s: Vec<u8>,
    buf: Option<Vec<u8>>,
    /// The bytes `buf` is counted as in the target's part budget.
    counted: u64,
    closed: bool,
}

impl Upload<'_> {
    fn buf(&mut self) -> &mut Vec<u8> {
        if self.buf.is_none() && self.counted == 0 {
            let (b, counted) = self.t.take_part(self.capacity);
            self.buf = Some(b);
            self.counted = counted;
        }
        self.buf.get_or_insert_with(Vec::new)
    }

    fn release(&mut self) {
        if self.counted > 0 {
            self.t.give_back(self.buf.take(), self.counted);
        }
        self.buf = None;
        self.counted = 0;
    }

    /// Sends the first `capacity` bytes of the buffer as the next part.
    fn send_part(&mut self, len: usize) -> Result<(), Fail> {
        let t = self.t;
        let upload = match &self.upload_id {
            Some(u) => u.clone(),
            None => {
                let u = t.guard(t.client.create_upload(&self.object, &self.meta))?;
                // Kept before the state write (Kotlin sets uploadId first): a phone too full to save it still aborts it.
                self.upload_id = Some(u.clone());
                t.state.add(&self.object, &u).map_err(|_| Fail::File)?;
                u
            }
        };
        let number = self.etags.len() as u32 + 1;
        let object = self.object.clone();
        let buf = self.buf();
        let rest = buf.split_off(len);
        let part = std::mem::replace(buf, rest);
        self.part_md5s.extend_from_slice(&crate::md5::md5(&part));
        let written = t.guard(t.client.put_part(&object, &upload, number, part))?;
        self.etags.push((number, written.etag.ok_or(Fail::File)?));
        Ok(())
    }

    /// Plaintext in: sealed and held, a full part sent once more follows it.
    fn write(&mut self, data: &[u8]) -> Result<(), Fail> {
        if let Some(h) = self.sha.as_mut() {
            h.push(data);
        }
        let mut out = Vec::new();
        self.sealer.as_mut().ok_or(Fail::File)?.push(data, &mut out).map_err(|_| Fail::File)?;
        self.take(out)
    }

    fn take(&mut self, out: Vec<u8>) -> Result<(), Fail> {
        let cap = self.capacity as usize;
        self.buf().extend_from_slice(&out);
        if self.single {
            if self.buf().len() > cap {
                return Err(Fail::File);
            }
            return Ok(());
        }
        while self.buf().len() > cap {
            self.send_part(cap)?;
        }
        Ok(())
    }

    /// The content size written, once the last part is out (a single object waits for `commit`).
    fn finish(&mut self) -> Result<u64, Fail> {
        let mut out = Vec::new();
        let plain = self.sealer.take().ok_or(Fail::File)?.finish(&mut out).map_err(|_| Fail::File)?;
        self.take(out)?;
        if !self.single {
            let left = self.buf().len();
            if left > 0 {
                self.send_part(left)?;
            }
        }
        Ok(plain)
    }

    /// Thumbnail, then the object, then its length, and only then the entry: a kill in between leaves an object no entry names.
    fn commit(&mut self) -> Result<(), Fail> {
        let t = self.t;
        // An id that was deleted gets its thumbnail written whatever the file gives (an empty one when it gives none), as a
        // put back does: the purge then sees something of the id newer than the tombstone's segment before the original is there.
        let anew = lock(&t.again).contains(&self.hex) || lock(&t.deleted_at).contains_key(&self.hex);
        let thumb = match self.thumb.take() {
            None if anew => {
                let id = gcb_core::hex_array::<ID>(&self.hex).map_err(|_| Fail::File)?;
                Some(gcb_core::container::seal(&t.keys.master[..], KIND_THUMB, &id, &[], None).map_err(|_| Fail::File)?)
            }
            given => given,
        };
        if let Some(th) = thumb {
            t.guard(t.client.put(&format!("t/{}", self.hex), th, &[]))?;
        }
        // The tag a bucket gives the sealed bytes when its tag is their MD5 (one write), or the MD5 of the parts' MD5s and their count.
        let sealed_tag = match self.upload_id.clone() {
            None => {
                let body = self.buf().split_off(0);
                let tag = gcb_core::to_hex(&crate::md5::md5(&body));
                t.guard(t.client.put(&self.object, body, &self.meta))?;
                tag
            }
            Some(u) => {
                t.guard(t.client.complete_upload(&self.object, &u, &self.etags))?;
                let _ = t.state.remove(&self.object, &u);
                format!("{}-{}", gcb_core::to_hex(&crate::md5::md5(&self.part_md5s)), self.etags.len())
            }
        };
        self.closed = true;
        self.release();
        let head = t.guard(t.client.head(&self.object))?.filter(|h| h.size == self.total).ok_or(Fail::File)?;
        let sent = self.sha.take().ok_or(Fail::File)?.finish().map_err(|_| Fail::File)?;
        let at_ms = t.entry_time(&self.hex)?;
        if anew {
            lock(&t.sent_anew).insert(self.hex.clone());
        }
        t.index.add(CloudEntry { sha256: Some(sent.clone()), at_ms, ..self.entry.clone() }).map_err(|_| Fail::File)?;
        lock(&t.stored).remove(&self.hex);
        if lock(&t.by_content).is_some() {
            lock(&t.uploaded).entry(sent.clone()).or_insert_with(|| (self.hex.clone(), self.entry.size));
        }
        lock(&t.lost).remove(&self.hex);
        // An entry for an id with a tombstone goes at once, as a removal's segment does; any other at the next two hundred files.
        if anew || t.guard(t.index.pending_count())? >= t.flush_every {
            t.flush_quietly()?;
        }
        lock(&t.again).remove(&self.hex);
        // Last, once nothing of the commit can fail any more, so a commit that ends part way leaves no record for a later row of
        // this id. Only a bucket whose own tag of the stored object is the checksum of the bytes sent vouches for them, and the
        // tag is kept as the bucket wrote it, so a later HEAD's answer is compared with the same text.
        if let Some(given) = head.etag.as_deref().map(|e| e.trim().trim_matches('"')) {
            if given.eq_ignore_ascii_case(&sealed_tag) {
                lock(&t.stored).insert(self.hex.clone(), StoredCopy { sha256: sent, tag: given.to_owned() });
            }
        }
        Ok(())
    }

    fn discard(&mut self) {
        // Whatever an earlier try of this file recorded is not this one's: a row written for it later keeps none.
        lock(&self.t.stored).remove(&self.hex);
        if let (Some(u), false) = (self.upload_id.clone(), self.closed) {
            // Left in the upload list on failure: the next run's preflight aborts it.
            if self.t.client.abort_upload(&self.object, &u).is_ok() {
                let _ = self.t.state.remove(&self.object, &u);
            }
        }
        self.closed = true;
        self.release();
        self.sealer = None;
    }
}

impl Drop for Upload<'_> {
    fn drop(&mut self) {
        self.release();
    }
}

impl BucketBackupTarget {
    fn start_file(&self, s: &BackupSource) -> Result<Upload<'_>, Fail> {
        let id = self.id_of(s)?;
        let hex = gcb_core::to_hex(&id);
        let total = object_length(KIND_ORIGINAL, s.size_bytes).map_err(|_| Fail::TooBig)?;
        let part = part_size(total);
        if part > MAX_PART {
            return Err(Fail::TooBig);
        }
        // The thumbnail is made first, so the metadata can say whether there is one; failing to make it never fails the photo.
        let thumb = self.thumbnails.thumbnail(s.clone());
        let thumb = match thumb {
            Some(b) => Some(gcb_core::container::seal(&self.keys.master[..], KIND_THUMB, &id, &b, None).map_err(|_| Fail::File)?),
            None => None,
        };
        lock(&self.written).insert(hex.clone());
        let entry = self.entry_of(s, &hex, thumb.is_some());
        let sealer = gcb_core::container::Sealer::fresh(&self.keys.master[..], KIND_ORIGINAL, &id, Some(&entry.block_json()), Some(s.size_bytes)).map_err(|_| Fail::File)?;
        let single = total <= part;
        Ok(Upload {
            t: self,
            object: format!("o/{hex}"),
            hex,
            total,
            capacity: if single { total } else { part },
            single,
            sealer: Some(sealer),
            sha: Some(gcb_core::hash::ContentHasher::new(s.size_bytes)),
            thumb,
            entry,
            meta: vec![(TAG_HEADER.to_owned(), self.keys.cloud.tag(&id, s.size_bytes, s.modified_ms))],
            upload_id: None,
            etags: Vec::new(),
            part_md5s: Vec::new(),
            buf: None,
            counted: 0,
            closed: false,
        })
    }

    fn attempt(&self, s: &BackupSource, reader: &dyn SourceReader, halt: &dyn Halt, partial: &dyn Fn(u64), up: &mut Upload<'_>, first: Vec<u8>) -> Result<Attempt, Fail> {
        let mut total = 0u64;
        let mut reported = 0u64;
        let mut chunk = Some(first);
        loop {
            if halt.hold() {
                up.discard();
                return Ok(Attempt::Held);
            }
            if halt.stop() {
                up.discard();
                return Ok(Attempt::Stopped);
            }
            let b = match chunk.take() {
                Some(b) => b,
                None => match reader.read(s.clone(), total, READ) {
                    Ok(Some(b)) => b,
                    _ => return Err(Fail::File),
                },
            };
            if b.is_empty() {
                break;
            }
            up.write(&b)?;
            total += b.len() as u64;
            if total - reported >= crate::backup::engine::REPORT_EVERY {
                reported = total;
                partial(total);
            }
        }
        let size = up.finish()?;
        // The bytes read, the bytes sealed and the size the library gave must all agree.
        if size != total || total != s.size_bytes {
            up.discard();
            return Ok(Attempt::Failed);
        }
        // A bucket checks its own uploads (each part's hash, the length after): nothing is read back.
        up.commit()?;
        Ok(Attempt::Copied(total))
    }
}

impl KeyedTarget for BucketBackupTarget {
    fn id(&self) -> String {
        self.id.clone()
    }

    fn uploads_at_once(&self) -> u32 {
        self.uploads_at_once
    }

    fn upload_memory(&self, s: &BackupSource) -> u64 {
        object_length(KIND_ORIGINAL, s.size_bytes).map(part_size).ok().filter(|p| *p <= MAX_PART).unwrap_or(0)
    }

    fn upload_memory_budget(&self) -> u64 {
        u64::from(self.uploads_at_once) * MIN_PART
    }

    fn halt(&self, on: bool) {
        self.client.halt(on);
    }

    fn preflight(&self) -> Result<(), Fail> {
        let r = self.verify_repository().and_then(|_| self.abort_stale()).and_then(|_| self.guard(self.flush_live()));
        self.start_of_run(r)
    }

    fn needs_replan(&self) -> bool {
        self.replan.load(Ordering::SeqCst)
    }

    /// Kotlin `prepare`: once a week the index is set beside the bucket's own objects; a bucket out of reach is only not looked at.
    fn prepare(&self, _ledger_rows: usize) -> Result<(), Fail> {
        *lock(&self.lost) = self.state.lost_ids().into_iter().collect();
        self.damaged.store(self.state.damaged_segments().max(0) as u32, Ordering::SeqCst);
        *lock(&self.listing) = None;
        *lock(&self.deleted_at_check) = None;
        let last = self.state.reconciled_at_ms();
        let age = self.clock.now_ms() - last;
        // Not due yet, unless the library has since seen files the list does not name: their entries are written now, not
        // in up to a week.
        if last != 0 && (0..RECONCILE_EVERY_MS).contains(&age) && (self.unlisted_at)() <= last {
            return Ok(());
        }
        match self.verify_repository().and_then(|_| self.reconcile()) {
            Err(f @ (Fail::Cloud(_) | Fail::Stopped)) => Err(f),
            _ => Ok(()),
        }
    }

    fn is_there(&self, r: &BackupRecord) -> bool {
        let id = r.dest_path.strip_prefix("o/").unwrap_or(&r.dest_path);
        if lock(&self.lost).contains(id) {
            return false;
        }
        match lock(&self.listing).as_ref() {
            None => true,
            Some(known) => known.get(id).copied() == object_length(KIND_ORIGINAL, r.size_bytes).ok(),
        }
    }

    fn lost_count(&self) -> u32 {
        lock(&self.lost).len() as u32
    }

    fn damaged_count(&self) -> u32 {
        self.damaged.load(Ordering::SeqCst)
    }

    fn planned(&self, pending: usize, ledger_rows: usize) -> Result<(), Fail> {
        if ledger_rows > 0 || pending == 0 || lock(&self.listing).is_some() {
            return Ok(());
        }
        // No row at all: every id is looked for. One listing of the objects answers for all of them.
        let objects = self.start_of_run(self.list_objects())?;
        *lock(&self.listing) = Some(Arc::new(objects));
        Ok(())
    }

    /// Kotlin `deletions`, without the library's saved list: every segment is read, unless this run's own check read them a
    /// moment ago and no removed row asks whether its item is live again. Damage in the list does not stop the run; a list
    /// that cannot be fetched does, as "cannot be reached", so nothing is uploaded on a guess.
    fn deletions(&self, asked: &HashSet<String>) -> Result<Option<Deletions>, Fail> {
        if asked.is_empty() {
            if let Some(removed_at) = lock(&self.deleted_at_check).clone() {
                return Ok(Some(Deletions { removed_at, ..Deletions::default() }));
            }
        }
        let ids: HashSet<&str> = asked.iter().filter_map(|place| place.strip_prefix("o/").filter(|id| is_object_name(id))).collect();
        let read = self.start_of_run(self.index.read().map_err(|e| self.guard::<()>(Err(e)).unwrap_err()))?;
        self.start_of_run(self.raise_over_lines(read.raises_marker))?;
        *lock(&self.seen_segments) = Some(read.names.clone());
        lock(&self.deleted_at).extend(read.deleted.iter().map(|d| (d.tombstone.id.clone(), d.tombstone.at_ms)));
        let live_at = read.entries.iter().filter(|e| ids.contains(e.id.as_str())).map(|e| (format!("o/{}", e.id), e.at_ms)).collect();
        Ok(Some(Deletions { removed_at: removed_at(&read), live_at, fetched_bytes: read.bytes }))
    }

    fn back_up_again(&self, places: &HashSet<String>) {
        let mut again = lock(&self.again);
        again.extend(places.iter().filter_map(|p| p.strip_prefix("o/").filter(|id| is_object_name(id))).map(str::to_owned));
    }

    fn deleted_meanwhile(&self) -> HashMap<String, i64> {
        lock(&self.late).clone()
    }

    /// The preflight looks at the repository first, then stores the journal: nothing is written into a bucket that was refused.
    fn listed(&self) -> bool {
        let waiting = || self.index.pending_count().map(|n| n > 0);
        match waiting() {
            Ok(true) if !self.refused.load(Ordering::SeqCst) && self.preflight().is_err() => false,
            Ok(_) => waiting() == Ok(false),
            Err(_) => false,
        }
    }

    /// Its object is in the bucket with the length this file makes, and its own block opens to this file's id, size and time.
    fn already_has(&self, s: &BackupSource) -> Result<bool, Fail> {
        let id = self.id_of(s)?;
        let hex = gcb_core::to_hex(&id);
        let Ok(expected) = object_length(KIND_ORIGINAL, s.size_bytes) else { return Ok(false) };
        // "Back up again": whatever the bucket holds of this id belongs to the deletion. A new copy is written, and it is
        // what keeps the id from the purge.
        if lock(&self.again).contains(&hex) {
            return Ok(false);
        }
        let look = || -> Result<bool, Fail> {
            let known = lock(&self.listing).clone();
            let same_length = match known {
                Some(k) => k.get(&hex).copied() == Some(expected),
                None => self.guard(self.client.head(&format!("o/{hex}")))?.map(|h| h.size) == Some(expected),
            };
            let meta = if same_length { self.meta_of(&id, &hex, expected)?.filter(|m| m.size == s.size_bytes && m.modified_ms == s.modified_ms) } else { None };
            let Some(meta) = meta else { return Ok(false) };
            self.index.ensure_indexed(self.entry_of(s, &hex, meta.thumbnail)).map_err(|e| self.guard::<()>(Err(e)).unwrap_err())?;
            lock(&self.lost).remove(&hex);
            Ok(true)
        };
        match look() {
            Err(f @ (Fail::Cloud(_) | Fail::Stopped)) => Err(f),
            Err(_) => Ok(false),
            Ok(b) => Ok(b),
        }
    }

    fn path_for(&self, s: &BackupSource) -> String {
        self.id_of(s).map(|id| format!("o/{}", gcb_core::to_hex(&id))).unwrap_or_default()
    }

    fn stored_as(&self, s: &BackupSource) -> Option<StoredCopy> {
        let hex = gcb_core::to_hex(&self.id_of(s).ok()?);
        lock(&self.stored).remove(&hex)
    }

    fn read_contents(&self) -> bool {
        let read = self.contents.as_ref().and_then(|c| c.read()).map(Arc::new);
        let some = read.is_some();
        *lock(&self.by_content) = read;
        some
    }

    fn holder_of(&self, s: &BackupSource, sha256: &str) -> Result<Option<String>, Fail> {
        let own = gcb_core::to_hex(&self.id_of(s)?);
        if lock(&self.lost).contains(&own) {
            return Ok(None);
        }
        let size = s.size_bytes;
        if let Some((hex, sz)) = lock(&self.uploaded).get(sha256) {
            if *sz == size {
                return Ok(Some(format!("o/{hex}")));
            }
        }
        let Ok(expected) = object_length(KIND_ORIGINAL, size) else { return Ok(None) };
        let holders = lock(&self.by_content).as_ref().map(|c| c.holders(sha256)).unwrap_or_default();
        for (hex, sz) in holders {
            if sz != size || lock(&self.lost).contains(&hex) || lock(&self.written).contains(&hex) {
                continue;
            }
            let known = lock(&self.listing).clone();
            let whole = match known {
                Some(k) => Ok(k.get(&hex).copied() == Some(expected)),
                None => self.guard(self.client.head(&format!("o/{hex}"))).map(|h| h.map(|h| h.size) == Some(expected)),
            };
            match whole {
                Ok(true) => return Ok(Some(format!("o/{hex}"))),
                Ok(false) => {}
                Err(f @ (Fail::Cloud(_) | Fail::Stopped)) => return Err(f),
                Err(_) => return Ok(None),
            }
        }
        Ok(None)
    }

    fn copy(&self, s: &BackupSource, reader: &dyn SourceReader, halt: &dyn Halt, partial: &dyn Fn(u64)) -> Result<Attempt, Fail> {
        // A file the phone cannot open now fails before anything is started.
        let first = match reader.read(s.clone(), 0, READ) {
            Ok(Some(b)) => b,
            _ => return Ok(Attempt::Failed),
        };
        let mut up = self.start_file(s)?;
        let r = self.attempt(s, reader, halt, partial, &mut up, first);
        if r.is_err() {
            up.discard();
        }
        r
    }

    fn note_end(&self, result: &BackupResult) -> u32 {
        let before = self.state.unreachable_runs().max(0) as u32;
        let keep = endings::unreachable_to_keep(result, endings::unreachable_after(before, result));
        self.state.set_unreachable_runs(keep as i32) as u32
    }

    fn finish_run(&self) {
        let lost: Vec<String> = lock(&self.lost).iter().cloned().collect();
        let _ = self.state.set_loss(&lost, self.damaged.load(Ordering::SeqCst) as i32);
        // A bucket that was refused, or never looked at in this run, is left as it was found: the journal waits.
        if self.refused.load(Ordering::SeqCst) || !self.verified.load(Ordering::SeqCst) {
            return;
        }
        let _ = self.flush_live();
    }
}

/// `Repository::backup_target` (Kotlin `Repository.backupTarget`): the reasons not to start, then a client over a door of
/// its own (`WrongEndpoint` when the host may not reach the place), the run's keys, the state and the journal stamped for
/// this key and place, and with `skip_duplicates` the library's list over a read-only session of the run's own. The loaded
/// secrets are wiped on drop; the target holds its own copies.
pub fn open(
    repo: &crate::repository::Repository,
    parts: crate::repository::BackupParts,
    options: crate::repository::BackupOptions,
    cancel: Arc<Cancel>,
) -> Result<BucketBackupTarget, CloudWhy> {
    let crate::repository::Ready { to, saved, stamp } = repo.ready()?;
    let client = repo.client(&to, &saved.access, cancel.clone(), crate::bucket::client::MAX_TRIES).ok_or(CloudWhy::WrongEndpoint)?;
    let host = &repo.host;
    let contents: Option<Arc<dyn ContentSource>> = if options.skip_duplicates {
        match repo.reader(parts.link.clone(), cancel) {
            Ok(reader) => {
                let cache = Arc::new(crate::library::segments::SegmentCache::new(host.keep.clone(), &reader.stamp, host.log.clone()));
                let index = crate::library::index::LibraryIndex::new(reader, cache, crate::library::rows::Marks::None, host.clock.clone(), host.log.clone());
                Some(Arc::new(crate::library::rows::LibraryContents::new(index, host.log.clone())))
            }
            Err(why) => {
                host.log.w("BucketBackupTarget".to_owned(), format!("open: no list for this run, why={why:?}"));
                None
            }
        }
    } else {
        None
    };
    let private: HashSet<String> = parts.private_folders.into_iter().collect();
    // The library's saved list of this destination, read when a run is prepared (Kotlin `Repository.target`).
    let (library_keep, library_stamp, library_log) = (host.keep.clone(), stamp.clone(), host.log.clone());
    Ok(BucketBackupTarget::new(TargetParts {
        client: Arc::new(client),
        keys: Arc::new(RunKeys::new(&saved.master)),
        code: Zeroizing::new(*saved.code.secret()),
        keep: Some(host.keep.clone()),
        stamp,
        target_id: to.target_id(),
        thumbnails: parts.thumbnails,
        is_private: Arc::new(move |s: &BackupSource| private.contains(&s.relative_path)),
        clock: host.clock.clone(),
        rng: host.rng.clone(),
        log: host.log.clone(),
        uploads_at_once: options.uploads,
        contents,
        flush_every: FLUSH_EVERY,
        adopt_at_most: MAX_ADOPTED,
    })
    .with_unlisted_at(Arc::new(move || SegmentCache::new(library_keep.clone(), &library_stamp, library_log.clone()).manifest().map_or(0, |m| m.unlisted_at_ms))))
}

/// The defaults a phone's run uses (Kotlin's constructor defaults).
pub fn default_flush_every() -> usize {
    FLUSH_EVERY
}
