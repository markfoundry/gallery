//! Kotlin `Purge`, `PurgeBucket` and `BucketPurge` (spec/CLOUD_DELETE.md section 6; `vectors/lines2/purge.json`): **the
//! only code that takes anything out of a bucket**. It can name nothing but `o/<id>` and `t/<id>` of an id that a tombstone
//! decides, that has been due for a whole day in a list read whole and without damage, under a marker that has said 2 for a
//! day, and whose every data version was written before the segment that holds the tombstone. Any doubt keeps the object:
//! a time that cannot be read is "written now", a listing that is not whole ends the purge, a failed request ends it too.

use super::types::{PurgeAsk, PurgePause, PurgeResult, PurgeStep};
use crate::bucket::client::S3Client;
use crate::bucket::erase::{ErasableKind, ObjectVersion, erasable_name, is_id};
use crate::error::CloudError;
use crate::index_view::{DAY_MS, SegmentAt, Tombstone};
use gcb_core::repo::{MARKER_MAX, Marker};
use std::collections::{BTreeMap, HashMap, HashSet};

/// What the bucket did with one erase (Kotlin `Erased`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Erased {
    /// The version is gone (or was gone already: a 404 is taken as done).
    Gone,
    /// The key may not erase a version: the name was hidden instead (a delete marker). The bytes are still stored.
    Hidden,
    /// The key may neither erase nor hide. Nothing changed.
    Refused,
}

/// The bucket as the purge sees it (Kotlin `PurgeBucket`). On the phone it is [`BucketPurge`]; a test hands in what a
/// listing would say. An error from any of the four ends the purge where it is.
pub trait PurgeBucket {
    /// Every version of exactly this object, from the listing made for this purge (it may be minutes old by the time an id
    /// is reached).
    fn listed(&mut self, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError>;

    /// The same, asked now.
    fn now(&mut self, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError>;

    /// Erases one version (`None`: the name itself, where the provider lists no versions; `"null"`: the version of that
    /// name). The only way anything leaves a bucket.
    fn erase(&mut self, kind: ErasableKind, id: &str, version: Option<&str>) -> Result<Erased, CloudError>;

    /// Hides the name (an erase by name on a bucket that keeps versions): for a key already known to be unable to erase.
    fn hide(&mut self, kind: ErasableKind, id: &str) -> Result<Erased, CloudError>;
}

/// A purge that a failed request ended. `so_far` is what it had done by then: the ids wholly gone, the ids kept, the
/// requests answered. The id it was at is in none of its lists (part of it may be gone): the next purge lists it again and
/// takes out what is left. The writer's step hands on the error alone, as Kotlin's throw does.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PurgeFailed {
    pub error: CloudError,
    pub so_far: PurgeResult,
}

/// What a purge has done so far.
struct Tally {
    erased: Vec<String>,
    kept: BTreeMap<String, Tombstone>,
    hidden: u32,
    refused: bool,
    requests: u32,
}

impl Tally {
    fn result(self) -> PurgeResult {
        PurgeResult { erased: self.erased, kept: self.kept, paused: None, hidden: self.hidden, cannot_erase: self.refused, requests: self.requests }
    }
}

fn paused(why: PurgePause) -> Result<PurgeResult, PurgeFailed> {
    Ok(PurgeResult { paused: Some(why), ..PurgeResult::default() })
}

/// Kotlin `Purge.run`, over what the writer hands it. `ask.stop` is asked before each id; a purge that stops answers what
/// it did, as one that ends. A request that fails ends it with what it had done ([`PurgeFailed`]): nothing more is asked,
/// nothing more is erased. (`ask.preload` is the step's: this only asks `bucket`.)
pub fn run(ask: &PurgeAsk<'_>, bucket: &mut dyn PurgeBucket) -> Result<PurgeResult, PurgeFailed> {
    let Some(clock) = ask.clock_ms else {
        return paused(PurgePause::Clock);
    };
    let raised = match ask.marker {
        Some(Marker::Accepted { version, raised_ms }) if version == MARKER_MAX => raised_ms,
        _ => None,
    };
    // `clock - raised` as Kotlin's `Long` takes it: a raise time so far back that the difference passes 64 bits reads as
    // less than a day, and the purge waits.
    if !raised.is_some_and(|r| clock >= r && clock.wrapping_sub(r) >= DAY_MS) {
        return paused(PurgePause::Marker);
    }
    if ask.view.paused() {
        return paused(PurgePause::Index);
    }
    let replaced: HashSet<u32> = ask.segments.iter().flat_map(|s| s.segment.replaces.iter().copied().filter(move |r| *r != s.segment.seq)).collect();
    let read: Vec<&SegmentAt> = ask.segments.iter().filter(|s| !replaced.contains(&s.segment.seq)).collect();
    let mut tally = Tally { erased: Vec::new(), kept: BTreeMap::new(), hidden: 0, refused: ask.cannot_erase, requests: 0 };
    let mut ids = ask.view.purgeable(clock);
    ids.sort_unstable();
    for id in ids {
        if ask.already.contains(id) {
            continue;
        }
        if (ask.stop)() {
            break;
        }
        if !is_id(id) {
            continue;
        }
        let Some(tombstone) = ask.view.of_id(id).tombstone else {
            continue;
        };
        if let Err(error) = one(id, tombstone, &read, bucket, &mut tally) {
            return Err(PurgeFailed { error, so_far: tally.result() });
        }
    }
    Ok(tally.result())
}

/// One id, in the order of section 6.1: kept, hidden, or its thumbnail's versions erased and then its original's.
fn one(id: &str, t: Tombstone, read: &[&SegmentAt], bucket: &mut dyn PurgeBucket, tally: &mut Tally) -> Result<(), CloudError> {
    // The earliest segment that holds this very line: nothing of the id written as late as it is erased.
    let holds = |s: &&&SegmentAt| s.segment.tombstones.iter().any(|x| x.id == id && x.at_ms == t.at_ms && x.purge_after_ms == t.purge_after_ms);
    let Some(since) = read.iter().filter(holds).map(|s| s.modified_ms).min() else {
        tally.kept.insert(id.to_owned(), t);
        return Ok(());
    };
    // Whole seconds, equal kept. A delete marker is a hide, not a write of the object.
    let late = |v: &ObjectVersion| !v.marker && v.modified_ms.div_euclid(1000) >= since.div_euclid(1000);
    let o = bucket.listed(ErasableKind::Original, id)?;
    let listed_thumb = bucket.listed(ErasableKind::Thumb, id)?;
    if o.iter().chain(&listed_thumb).any(late) {
        tally.kept.insert(id.to_owned(), t);
        return Ok(());
    }
    // A key that cannot erase: a name already hidden is left alone, the versions under it wait for a key that can.
    if tally.refused && hidden_already(&o) && (listed_thumb.is_empty() || hidden_already(&listed_thumb)) {
        tally.hidden += 1;
        return Ok(());
    }
    // Checked again just before the erase: the first listing may be minutes old, and an erase by name would take a
    // thumbnail a put back wrote since.
    let th = bucket.now(ErasableKind::Thumb, id)?;
    if th.iter().any(late) {
        tally.kept.insert(id.to_owned(), t);
        return Ok(());
    }
    let (mut hid, mut stuck) = (false, false);
    for v in &th {
        if hid || stuck {
            break;
        }
        let did = erase_one(bucket, ErasableKind::Thumb, id, v, tally.refused)?;
        tally.requests += 1;
        match did {
            Erased::Gone => {}
            Erased::Hidden => (hid, tally.refused) = (true, true),
            Erased::Refused => (stuck, tally.refused) = (true, true),
        }
    }
    if stuck {
        tally.hidden += 1;
        return Ok(());
    }
    // Listed again: a data version that was not there before is a put back writing now, and the original stays.
    let again = bucket.now(ErasableKind::Thumb, id)?;
    if again.iter().any(|x| !x.marker && (x.unversioned() || !th.iter().any(|v| v.id == x.id))) {
        tally.kept.insert(id.to_owned(), t);
        return Ok(());
    }
    for v in &o {
        if stuck {
            break;
        }
        if hid && tally.refused && v.marker {
            continue;
        }
        let did = erase_one(bucket, ErasableKind::Original, id, v, tally.refused)?;
        tally.requests += 1;
        match did {
            Erased::Gone => {}
            Erased::Hidden => (hid, stuck, tally.refused) = (true, true, true),
            Erased::Refused => (stuck, tally.refused) = (true, true),
        }
    }
    if hid || stuck {
        tally.hidden += 1;
    } else {
        tally.erased.push(id.to_owned());
    }
    Ok(())
}

/// The name's latest version is a delete marker: it was hidden before. With none marked latest, the one with the greatest
/// time, the first of them as listed (Kotlin `maxByOrNull`).
fn hidden_already(versions: &[ObjectVersion]) -> bool {
    let newest = || versions.iter().reduce(|best, v| if v.modified_ms > best.modified_ms { v } else { best });
    versions.iter().find(|v| v.latest).or_else(newest).is_some_and(|v| v.marker)
}

fn erase_one(bucket: &mut dyn PurgeBucket, kind: ErasableKind, id: &str, v: &ObjectVersion, hide_only: bool) -> Result<Erased, CloudError> {
    if hide_only && v.id.is_some() { bucket.hide(kind, id) } else { bucket.erase(kind, id, v.id.as_deref()) }
}

const NOT_AN_ID: CloudError = CloudError::BadAnswer("not an object id");

/// The time of a version the listing gave no readable time for: "written now", so nothing of its id is erased.
const WRITTEN_NOW: i64 = i64::MAX;

fn one_version(modified_ms: Option<i64>) -> ObjectVersion {
    ObjectVersion { id: None, modified_ms: modified_ms.unwrap_or(WRITTEN_NOW), marker: false, latest: true }
}

/// The purge's bucket on the phone (Kotlin `BucketPurge`, section 6.2): the versions of a name where the provider keeps
/// them (`ListObjectVersions`), one version with no id where it does not, and **the one caller of `S3Client::erase`**.
pub struct BucketPurge<'a> {
    s3: &'a S3Client,
    /// `None` until a listing said whether this provider keeps versions.
    versioned: Option<bool>,
    first: HashMap<String, Vec<ObjectVersion>>,
    preloaded: bool,
}

impl<'a> BucketPurge<'a> {
    pub fn new(s3: &'a S3Client) -> BucketPurge<'a> {
        BucketPurge { s3, versioned: None, first: HashMap::new(), preloaded: false }
    }

    /// With many ids to look at, one listing of everything under `o/` and `t/` (about a request per thousand versions) in
    /// place of two per id. What it says may be minutes old by the time an id is reached, which is why each id's thumbnail
    /// is asked about again just before it is erased. Each listing is read whole or this fails.
    pub fn preload(&mut self) -> Result<(), CloudError> {
        for kind in [ErasableKind::Original, ErasableKind::Thumb] {
            match self.s3.versions(kind.folder())? {
                None => {
                    self.versioned = Some(false);
                    for o in self.s3.list(kind.folder())? {
                        self.first.insert(o.key, vec![one_version(o.modified_ms)]);
                    }
                }
                Some(all) => {
                    self.versioned = Some(true);
                    self.first.extend(all.0);
                }
            }
        }
        self.preloaded = true;
        Ok(())
    }

    /// A name that answers a plain read while the version listing has nothing for it is not understood: it counts as
    /// written now, and its id is kept.
    fn present(&self, name: &str, versions: Vec<ObjectVersion>) -> Result<Vec<ObjectVersion>, CloudError> {
        Ok(if versions.is_empty() && self.s3.head(name)?.is_some() { vec![one_version(None)] } else { versions })
    }
}

impl PurgeBucket for BucketPurge<'_> {
    fn listed(&mut self, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError> {
        if !self.preloaded {
            return self.now(kind, id);
        }
        let name = erasable_name(kind, id).ok_or(NOT_AN_ID)?;
        match self.first.get(&name) {
            Some(versions) => Ok(versions.clone()),
            None => self.present(&name, Vec::new()),
        }
    }

    fn now(&mut self, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError> {
        let name = erasable_name(kind, id).ok_or(NOT_AN_ID)?;
        let all = if self.versioned == Some(false) { None } else { self.s3.versions(&name)? };
        let Some(all) = all else {
            self.versioned = Some(false);
            // One version, with no id: the erase is by name and final. A time that cannot be read is "written now". A page
            // that says more follow and names no place to go on from was not read to its end (stricter than Kotlin, which
            // takes the page as it is): nothing is decided from it.
            let page = self.s3.list_page(&name, 1000, None)?;
            if page.unfinished {
                return Err(CloudError::BadAnswer("the listing ended before its end"));
            }
            return Ok(page.keys.into_iter().filter(|o| o.key == name).map(|o| one_version(o.modified_ms)).collect());
        };
        self.versioned = Some(true);
        self.present(&name, all.get(&name).map(<[ObjectVersion]>::to_vec).unwrap_or_default())
    }

    fn erase(&mut self, kind: ErasableKind, id: &str, version: Option<&str>) -> Result<Erased, CloudError> {
        if self.s3.erase(kind, id, version)? {
            return Ok(Erased::Gone);
        }
        // The key may not erase a version: the name is hidden instead, and the words never say "erased".
        if version.is_some() { self.hide(kind, id) } else { Ok(Erased::Refused) }
    }

    fn hide(&mut self, kind: ErasableKind, id: &str) -> Result<Erased, CloudError> {
        Ok(if self.s3.erase(kind, id, None)? { Erased::Hidden } else { Erased::Refused })
    }
}

/// Step 6 of the writer's run (Kotlin `Removals.run`, "Step 6: the purge"): by the clock and over the list the writer hands
/// it, in a bucket made for this one purge from the writer's own client.
pub struct Purge;

impl PurgeStep for Purge {
    fn run(&self, client: &S3Client, ask: &PurgeAsk<'_>) -> Result<PurgeResult, CloudError> {
        let mut bucket = BucketPurge::new(client);
        if ask.preload {
            bucket.preload()?;
        }
        run(ask, &mut bucket).map_err(|failed| failed.error)
    }
}

/// The purge the writer of deletions runs (`purge::step`).
pub fn step() -> Box<dyn PurgeStep> {
    Box::new(Purge)
}
