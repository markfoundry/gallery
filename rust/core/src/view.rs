//! CLOUD_DELETE.md sections 3.3 to 3.5: the view of an index at a clock (the live, held and due ids) and what it could not read.
//! The clock is the caller's: this crate has none.

use crate::index::{Entry, Segment2, Tombstone};
use std::collections::{BTreeMap, BTreeSet};

/// What a view could not read, counted as CLOUD_BACKUP.md section 5 counts it.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct Damage {
    /// Segments that did not open, are not UTF-8 or have no valid first line.
    pub unreadable: usize,
    /// Numbers up to the highest one that no segment carries or replaces.
    pub gaps: usize,
    /// Damaged lines of the segments read, damaged tombstones included.
    pub bad_lines: usize,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct View {
    /// The entry shown for each live id, with the hash the version 1 rule gives it, sorted by id.
    pub live: Vec<Entry>,
    /// The winning tombstone of each id it decides whose purge time is after the clock, sorted by id.
    pub held: Vec<Tombstone>,
    /// The winning tombstone of each id it decides whose purge time is at or before the clock, sorted by id.
    pub due: Vec<Tombstone>,
    pub damage: Damage,
}

impl View {
    /// The due ids a purge may name as far as the index can tell: all of them when nothing is damaged, none otherwise
    /// (section 6.1; the listing's conditions are the caller's).
    pub fn purgeable(&self) -> Vec<&str> {
        if self.damage != Damage::default() {
            return Vec::new();
        }
        self.due.iter().map(|t| t.id.as_str()).collect()
    }

    /// The live ids whose hash is `h256`, smallest first: a held or due id is never a holder (section 3.6).
    pub fn holders(&self, h256: &str) -> Vec<&str> {
        self.live.iter().filter(|e| e.sha256.as_deref() == Some(h256)).map(|e| e.id.as_str()).collect()
    }
}

/// The view of `segments` in the order the bucket lists them (`None` for one that did not open or is unreadable) at `now_ms`.
pub fn view(segments: &[Option<Segment2>], now_ms: i64) -> View {
    let opened: Vec<&Segment2> = segments.iter().flatten().collect();
    // A segment that lists its own number does not replace itself.
    let replaced: BTreeSet<u32> = opened.iter().flat_map(|s| s.replaces.iter().copied().filter(|n| *n != s.seq)).collect();
    let max = opened.iter().map(|s| s.seq).max().unwrap_or(0);
    let known = opened.iter().map(|s| s.seq).chain(replaced.iter().copied()).filter(|n| *n <= max).collect::<BTreeSet<_>>();
    let read: Vec<&Segment2> = opened.iter().copied().filter(|s| !replaced.contains(&s.seq)).collect();
    let damage = Damage {
        unreadable: segments.len() - opened.len(),
        gaps: (max as usize).saturating_sub(known.len()),
        bad_lines: read.iter().map(|s| s.damaged).sum(),
    };
    let mut ids: BTreeMap<&str, (Vec<&Entry>, Vec<&Tombstone>)> = BTreeMap::new();
    for s in &read {
        for e in &s.entries {
            ids.entry(&e.id).or_default().0.push(e);
        }
        for t in &s.tombstones {
            ids.entry(&t.id).or_default().1.push(t);
        }
    }
    let (mut live, mut held, mut due) = (Vec::new(), Vec::new(), Vec::new());
    for (entries, tombstones) in ids.into_values() {
        // The greatest `at` of every entry, rebuilt ones included, against the winning tombstone: a tie goes to the entry.
        let latest = entries.iter().map(|e| e.at_ms).max();
        match winner(&tombstones) {
            Some(t) if latest.is_none_or(|at| t.at_ms > at) => {
                if t.purge_after_ms > now_ms { held.push(t.clone()) } else { due.push(t.clone()) }
            }
            _ => live.extend(shown(&entries)),
        }
    }
    View { live, held, due, damage }
}

/// The greatest `at`, then the larger `pa`. Two equal in both are the same for every purpose.
fn winner<'a>(tombstones: &[&'a Tombstone]) -> Option<&'a Tombstone> {
    tombstones.iter().copied().max_by_key(|t| (t.at_ms, t.purge_after_ms))
}

/// The version 1 merge among entries: one without `rb` beats one with it, then the greater `at`, a tie keeping the first
/// listed. A winner without a hash takes the hash of the latest entry that has one, a tie again keeping the first listed.
fn shown(entries: &[&Entry]) -> Option<Entry> {
    // Whether `e` beats the best so far.
    let beats = |b: &Entry, e: &Entry| if b.rebuilt == e.rebuilt { e.at_ms > b.at_ms } else { b.rebuilt };
    let best = entries.iter().copied().reduce(|b, e| if beats(b, e) { e } else { b })?;
    let hashed = entries.iter().copied().filter(|e| e.sha256.is_some()).reduce(|b, e| if e.at_ms > b.at_ms { e } else { b });
    let mut out = best.clone();
    if out.sha256.is_none() {
        out.sha256 = hashed.and_then(|e| e.sha256.clone());
    }
    Some(out)
}
