//! Kotlin `IndexView`, `IdView`, `Deleted` and `Segment2` (spec/CLOUD_DELETE.md sections 3.3 to 3.5): the format 2 view of an
//! index. For each id, whether it is live (its entry is shown) or deleted (a tombstone later than every one of its entries
//! decides it: hidden everywhere, held or due by the reader's clock), and what could not be read. A tie between an entry and
//! a tombstone goes to the entry; a damaged tombstone deletes nothing. The lines are read by `gcb_core::index::parse_segment2`
//! and nothing here parses; this side only reads (no tombstone is written by this engine yet).

use crate::entry::{self, CloudEntry};
use std::collections::{HashMap, HashSet};

pub use gcb_core::index::Tombstone;

/// How long an id is due before a purge may name it.
pub const DAY_MS: i64 = 86_400_000;

/// An id a tombstone decides: the winning tombstone, and the entry shown when any entry names the id.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Deleted {
    pub tombstone: Tombstone,
    pub entry: Option<CloudEntry>,
}

impl Deleted {
    /// Hidden with its objects kept: the purge time has not come at `now_ms`. A purge time equal to the clock is due.
    pub fn held_at(&self, now_ms: i64) -> bool {
        self.tombstone.purge_after_ms > now_ms
    }
}

/// Every line of one id (section 3.3): the entry shown when any entry names it, the winning tombstone when any names it,
/// `latest_entry_at` (G: the greatest `at` of all its entries, rebuilt ones included) and every tombstone read.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct IdView {
    pub entry: Option<CloudEntry>,
    pub tombstone: Option<Tombstone>,
    pub latest_entry_at: Option<i64>,
    pub tombstones: Vec<Tombstone>,
}

impl IdView {
    /// A tombstone decides the id: it is strictly later than every entry (a tie goes to the entry).
    pub fn deleted(&self) -> bool {
        self.tombstone.as_ref().is_some_and(|t| self.latest_entry_at.is_none_or(|g| t.at_ms > g))
    }
}

/// A segment read by the format 2 rules (section 3.2).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Segment2 {
    pub seq: u32,
    pub replaces: Vec<u32>,
    pub entries: Vec<CloudEntry>,
    pub tombstones: Vec<Tombstone>,
    /// The damaged lines, the damaged tombstones among them.
    pub malformed: usize,
    pub damaged_tombstones: usize,
    /// Lines of a later format or of a kind this reader does not know: skipped, not damage, but counted.
    pub newer: usize,
    /// A line whose `v` is an integer of 2 or more was read: a repair of the marker writes 2 (section 4).
    pub raises_marker: bool,
}

/// A segment of the index as a purge needs it (Kotlin `SegmentAt`): its number, what it replaces, the tombstones it holds,
/// and when the provider says its object was written. `modified_ms` is `i64::MIN` when the listing gave no time that can
/// be read: every object then counts as written as late as it, and a purge keeps the ids it names.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SegmentAt {
    pub seq: u32,
    pub replaces: Vec<u32>,
    pub tombstones: Vec<Tombstone>,
    pub modified_ms: i64,
}

impl SegmentAt {
    pub fn of(segment: &Segment2, modified_ms: Option<i64>) -> SegmentAt {
        SegmentAt { seq: segment.seq, replaces: segment.replaces.clone(), tombstones: segment.tombstones.clone(), modified_ms: modified_ms.unwrap_or(i64::MIN) }
    }
}

/// A segment's plaintext by the format 2 rules, or `None` when it is unreadable (as `entry::parse_segment` says).
pub fn parse_segment(plain: &[u8]) -> Option<Segment2> {
    let s = gcb_core::index::parse_segment2(plain).ok()?;
    Some(Segment2 {
        seq: s.seq,
        replaces: s.replaces,
        entries: s.entries.into_iter().map(CloudEntry::from).collect(),
        tombstones: s.tombstones,
        malformed: s.damaged,
        damaged_tombstones: s.damaged_tombstones,
        newer: s.newer,
        raises_marker: s.raises_marker,
    })
}

/// The view of an index.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct IndexView {
    /// The entry shown for each live id, in the order the ids were first listed.
    pub live: Vec<CloudEntry>,
    /// The ids a tombstone decides, in the order they were first listed.
    pub deleted: Vec<Deleted>,
    /// Segments that did not open, are not UTF-8 or have no valid first line.
    pub unreadable: usize,
    /// How many numbers up to the highest one no segment carries or replaces.
    pub gaps: usize,
    /// Damaged lines of the segments read, damaged tombstones included.
    pub bad_lines: usize,
    /// The damaged tombstones among them: deletions that could not be read.
    pub damaged_tombstones: usize,
    pub newer: usize,
    pub raises_marker: bool,
    ids: HashMap<String, IdView>,
}

impl IndexView {
    /// Every line of `id` as this view read them; an id no line names has none.
    pub fn of_id(&self, id: &str) -> IdView {
        self.ids.get(id).cloned().unwrap_or_default()
    }

    /// Any damage or any newer line: a tombstone or an entry may be in the part that cannot be read, so nothing is erased
    /// and nothing freed (section 3.5).
    pub fn paused(&self) -> bool {
        self.unreadable > 0 || self.gaps > 0 || self.bad_lines > 0 || self.newer > 0
    }

    pub fn held(&self, now_ms: i64) -> Vec<&Deleted> {
        self.deleted.iter().filter(|d| d.held_at(now_ms)).collect()
    }

    pub fn due(&self, now_ms: i64) -> Vec<&Deleted> {
        self.deleted.iter().filter(|d| !d.held_at(now_ms)).collect()
    }

    /// The ids a purge may name as far as the index can tell (section 6.1, conditions 2 and 3): due for a whole day at
    /// `now_ms`, and nothing paused. `now - pa` is taken only after `now >= pa`, so it cannot overflow.
    pub fn purgeable(&self, now_ms: i64) -> Vec<&str> {
        if self.paused() {
            return Vec::new();
        }
        let due_a_day = |t: &Tombstone| now_ms >= t.purge_after_ms && now_ms - t.purge_after_ms >= DAY_MS;
        self.deleted.iter().filter(|d| due_a_day(&d.tombstone)).map(|d| d.tombstone.id.as_str()).collect()
    }

    /// The live ids whose content hash is `sha256`: a deleted id is never a holder (section 3.6).
    pub fn holders(&self, sha256: &str) -> Vec<&str> {
        self.live.iter().filter(|e| e.sha256.as_deref() == Some(sha256)).map(|e| e.id.as_str()).collect()
    }

    /// The view of `segments` in the order the bucket lists them; `None` for one that did not open or is unreadable.
    pub fn of(segments: &[Option<Segment2>]) -> IndexView {
        let opened: Vec<&Segment2> = segments.iter().flatten().collect();
        // A segment that lists its own number does not replace itself; one that is replaced still replaces what it lists.
        let replaced: HashSet<u32> = opened.iter().flat_map(|s| s.replaces.iter().copied().filter(|r| *r != s.seq)).collect();
        let max = opened.iter().map(|s| s.seq).max().unwrap_or(0);
        let known: HashSet<u32> = opened.iter().map(|s| s.seq).chain(replaced.iter().copied()).filter(|n| *n <= max).collect();
        let read: Vec<&Segment2> = opened.iter().copied().filter(|s| !replaced.contains(&s.seq)).collect();
        let mut entries: HashMap<&str, Vec<CloudEntry>> = HashMap::new();
        let mut tombstones: HashMap<&str, Vec<Tombstone>> = HashMap::new();
        let mut order: Vec<&str> = Vec::new();
        let mut seen: HashSet<&str> = HashSet::new();
        for s in &read {
            for e in &s.entries {
                if seen.insert(&e.id) {
                    order.push(&e.id);
                }
                entries.entry(&e.id).or_default().push(e.clone());
            }
            for t in &s.tombstones {
                if seen.insert(&t.id) {
                    order.push(&t.id);
                }
                tombstones.entry(&t.id).or_default().push(t.clone());
            }
        }
        let mut view = IndexView {
            unreadable: segments.len() - opened.len(),
            gaps: (max as usize).saturating_sub(known.len()),
            bad_lines: read.iter().map(|s| s.malformed).sum(),
            damaged_tombstones: read.iter().map(|s| s.damaged_tombstones).sum(),
            newer: read.iter().map(|s| s.newer).sum(),
            raises_marker: read.iter().any(|s| s.raises_marker),
            ..IndexView::default()
        };
        for id in order {
            let same = entries.remove(id).unwrap_or_default();
            // G, the greatest `at` of every entry of the id, rebuilt ones included: the tombstone decides only when strictly later.
            let latest = same.iter().map(|e| e.at_ms).max();
            let shown = entry::merge(same).into_iter().next();
            let all = tombstones.remove(id).unwrap_or_default();
            let x = IdView { entry: shown.clone(), tombstone: winner(&all), latest_entry_at: latest, tombstones: all };
            match &x.tombstone {
                Some(t) if x.deleted() => view.deleted.push(Deleted { tombstone: t.clone(), entry: shown }),
                _ => view.live.extend(shown),
            }
            view.ids.insert(id.to_owned(), x);
        }
        view
    }
}

/// The greatest `at`, then the later purge. Two equal in both are the same for every purpose.
fn winner(tombstones: &[Tombstone]) -> Option<Tombstone> {
    tombstones.iter().max_by_key(|t| (t.at_ms, t.purge_after_ms)).cloned()
}
