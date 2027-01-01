//! Kotlin `IndexMerge` and `IndexStats`: the bucket's index segments merged by the rules of version 1 among entries
//! (docs/CLOUD_BACKUP.md section 5), with the ids a format 2 tombstone decides left out (spec/CLOUD_DELETE.md sections 3.3 and
//! 3.6: a deleted id is no row, no copy and no holder), into `LibraryRows`, without keeping an entry per file. The segments
//! are read one at a time in the order the bucket listed them (a tie on `at` goes to the entry listed first), each parsed by
//! `gcb_core::index::parse_segment2`:
//! - an entry of the same id replaces the one kept when it is later (`at`), a full entry always beats a rebuilt one, and the
//!   first of equal ones stays;
//! - the plaintext hash is the one of the latest write that has one (its segment is remembered, for `LibraryIndex::entry`);
//! - entries are one row only when they are **the same file with the same bytes**: the same folder, name and size and the
//!   same plaintext hash. Two photos that share a folder and a name and differ in content are two rows, and an entry with
//!   no hash is always a row of its own;
//! - a segment whose number another segment lists in `replaces` is not read for its entries.

use crate::library::rows::{parse_id, Columns, FolderMarks, LibraryRows, Marks, Older, Row, ID, LOST, PRIVATE, THUMB, VIDEO};
use gcb_core::index::{parse_segment2, Entry, Tombstone};
use std::collections::{HashMap, HashSet};

/// What reading the index found (Kotlin `IndexStats`).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct IndexStats {
    /// Segments listed in the bucket, strays included.
    pub segments: u32,
    /// Segments that were not there, did not open or have no valid first line.
    pub unreadable: u32,
    /// Numbers from 1 to the highest seen that no segment carries and no segment replaces.
    pub gaps: u32,
    pub max_seq: u32,
    /// Segments that carry a number another segment carries too.
    pub duplicate_seqs: u32,
    pub strays: u32,
    /// Damaged lines of the segments that were read (not of the ones another segment replaces).
    pub bad_lines: u32,
    /// Lines of a later format or of a kind this reader does not know, in the segments that were read: skipped, counted.
    pub newer: u32,
    /// The damaged `del` lines among `bad_lines`: deletions that could not be read.
    pub damaged_tombstones: u32,
}

/// The merge's result: the rows, the stats and the entries (any copy) whose id the last backup check found missing.
pub struct Built {
    pub rows: LibraryRows,
    pub stats: IndexStats,
    pub lost: u32,
    /// The ids deleted from the backup (a tombstone later than every entry of the id), each with the tombstone that decides
    /// it. None of them is a row.
    pub deleted: HashMap<String, Tombstone>,
}

/// The merge was stopped by its `check` (a closed reader).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Stopped;

/// The name the entries of `build_with`'s `extra` are filed under among the rows' segments: no segment's name (those are 32
/// hex characters), and never read from the saved copies.
pub const UNLISTED: &str = "o";

/// Merges the segments `names` (32 hex each, in the bucket's order); `plain` opens one (`None`: not there or does not open).
/// `strays` are the objects under `x/` that are no segment's (counted, never read). `check` is asked before each segment.
pub fn build(
    names: &[String],
    plain: &dyn Fn(&str) -> Option<Vec<u8>>,
    strays: u32,
    lost_ids: &HashSet<String>,
    marks: Marks,
    check: &dyn Fn() -> bool,
) -> Result<Built, Stopped> {
    build_with(names, plain, strays, lost_ids, marks, &[], check)
}

/// `build` with `extra`: entries no segment holds, made from the own records of objects the list does not name
/// (`LibraryIndex::check_objects`). They are folded last, as the entries of one more segment called `UNLISTED`, so the same
/// rules decide (a full entry of the same id always beats them).
pub fn build_with(
    names: &[String],
    plain: &dyn Fn(&str) -> Option<Vec<u8>>,
    strays: u32,
    lost_ids: &HashSet<String>,
    marks: Marks,
    extra: &[Entry],
    check: &dyn Fn() -> bool,
) -> Result<Built, Stopped> {
    let n = names.len();
    let mut seq_of = vec![0u32; n];
    let mut malformed = vec![0u32; n];
    let mut newer = vec![0u32; n];
    let mut damaged_tombstones = vec![0u32; n];
    let mut tombstones_of: Vec<Vec<Tombstone>> = vec![Vec::new(); n];
    let mut replaces_of: Vec<Option<Vec<u32>>> = vec![None; n];
    let mut unreadable = 0u32;
    let mut acc = Acc::default();
    for (si, name) in names.iter().enumerate() {
        if !check() {
            return Err(Stopped);
        }
        let Some(seg) = plain(name).and_then(|p| parse_segment2(&p).ok()) else {
            unreadable += 1;
            continue;
        };
        seq_of[si] = seg.seq;
        malformed[si] = seg.damaged as u32;
        newer[si] = seg.newer as u32;
        damaged_tombstones[si] = seg.damaged_tombstones as u32;
        tombstones_of[si] = seg.tombstones;
        replaces_of[si] = Some(seg.replaces);
        for e in seg.entries {
            acc.fold(e, si as u32);
        }
    }
    let read: Vec<usize> = (0..n).filter(|si| replaces_of[*si].is_some()).collect();
    let seqs: Vec<u32> = read.iter().map(|si| seq_of[*si]).collect();
    let mut replaced = HashSet::new();
    for si in &read {
        for r in replaces_of[*si].iter().flatten() {
            if *r != seq_of[*si] {
                replaced.insert(*r);
            }
        }
    }
    let max = seqs.iter().copied().max().unwrap_or(0);
    let kept: Vec<usize> = read.iter().copied().filter(|si| !replaced.contains(&seq_of[*si])).collect();
    // The entries of `kept` folded again, without those of the ids in `without`.
    let again = |without: &HashMap<String, Tombstone>| -> Result<Acc, Stopped> {
        let mut fresh = Acc::default();
        for si in &kept {
            if !check() {
                return Err(Stopped);
            }
            let Some(seg) = plain(&names[*si]).and_then(|p| parse_segment2(&p).ok()) else { continue };
            for e in seg.entries {
                if !without.contains_key(&e.id) {
                    fresh.fold(e, *si as u32);
                }
            }
        }
        Ok(fresh)
    };
    // The common case folded every segment once; a segment another one replaces must not have contributed, so merge again without it.
    if kept.len() != read.len() {
        acc = again(&HashMap::new())?;
    }
    // The tombstones of the segments that are read (one in a replaced segment is not): the greatest `at` of each id, then the
    // later purge, decides against G, the greatest `at` of every entry of the id, rebuilt ones included. Only a tombstone
    // strictly later deletes; a tie goes to the entry.
    let mut deleted: HashMap<String, Tombstone> = HashMap::new();
    for t in kept.iter().flat_map(|si| &tombstones_of[*si]) {
        match deleted.get_mut(&t.id) {
            Some(w) if (t.at_ms, t.purge_after_ms) > (w.at_ms, w.purge_after_ms) => *w = t.clone(),
            Some(_) => {}
            None => {
                deleted.insert(t.id.clone(), t.clone());
            }
        }
    }
    deleted.retain(|id, t| acc.latest(id).is_none_or(|g| t.at_ms > g));
    if !deleted.is_empty() {
        acc = again(&deleted)?;
    }
    // An entry made from an object's own record is no index line: it never brings back an id a tombstone decides.
    for e in extra {
        if !deleted.contains_key(&e.id) {
            acc.fold(e.clone(), n as u32);
        }
    }
    let mut numbers: HashSet<u32> = seqs.iter().copied().collect();
    let distinct = numbers.len();
    numbers.extend(replaced.iter().copied());
    let present = numbers.iter().filter(|x| (1..=max).contains(*x)).count() as u32;
    let stats = IndexStats {
        segments: n as u32 + strays,
        unreadable,
        gaps: max - present,
        max_seq: max,
        duplicate_seqs: (seqs.len() - distinct) as u32,
        strays,
        bad_lines: kept.iter().map(|si| malformed[*si]).sum(),
        newer: kept.iter().map(|si| newer[*si]).sum(),
        damaged_tombstones: kept.iter().map(|si| damaged_tombstones[*si]).sum(),
    };
    let mut seg_names = names.to_vec();
    if !extra.is_empty() {
        seg_names.push(UNLISTED.to_owned());
    }
    Ok(acc.finish(seg_names, stats, lost_ids, marks, deleted))
}

#[cfg(test)]
#[path = "merge_tests.rs"]
mod tests;

const REBUILT: u8 = 32;

/// One id's best write so far.
struct Slot {
    id: [u8; ID],
    taken: i64,
    size: u64,
    modified: i64,
    at: i64,
    width: u32,
    height: u32,
    mime: u32,
    folder: u32,
    name: u32,
    flags: u8,
    seg: u32,
    hash_seg: i32,
    hash_at: i64,
    /// The greatest `at` of every entry folded for the id, whichever of them is the one shown.
    latest_at: i64,
    /// The plaintext hash kept for the id: the one of the latest write that has one, when it is 64 lower-case hex
    /// characters. Anything else says nothing about the bytes: the entry is then never taken for a copy of another.
    hash: Option<[u8; ID]>,
}

#[derive(Default)]
struct Acc {
    slots: Vec<Slot>,
    by_id: HashMap<[u8; ID], u32>,
    strings: Vec<String>,
    interned: HashMap<String, u32>,
}

impl Acc {
    fn intern(&mut self, s: String) -> u32 {
        if let Some(i) = self.interned.get(&s) {
            return *i;
        }
        let i = self.strings.len() as u32;
        self.strings.push(s.clone());
        self.interned.insert(s, i);
        i
    }

    /// The greatest `at` of the entries folded for `id`, or `None` when none names it (or it is no id).
    fn latest(&self, id: &str) -> Option<i64> {
        let slot = self.by_id.get(&parse_id(id)?)?;
        Some(self.slots[*slot as usize].latest_at)
    }

    fn fold(&mut self, e: Entry, si: u32) {
        // gcb_core's parser takes only an id of 64 lower-case hex.
        let Some(id) = parse_id(&e.id) else { return };
        let Some(&found) = self.by_id.get(&id) else {
            let hash_seg = if e.sha256.is_some() { si as i32 } else { -1 };
            let hash_at = e.at_ms;
            let slot = self.slot_of(id, e, si, hash_seg, hash_at);
            self.by_id.insert(id, self.slots.len() as u32);
            self.slots.push(slot);
            return;
        };
        let f = found as usize;
        self.slots[f].latest_at = self.slots[f].latest_at.max(e.at_ms);
        let best_rebuilt = self.slots[f].flags & REBUILT != 0;
        // A full entry always beats a rebuilt one; between the same kind the later `at` wins and the first listed of equal ones stays.
        let better = if best_rebuilt != e.rebuilt { best_rebuilt } else { e.at_ms > self.slots[f].at };
        let sha = e.sha256.clone();
        let at = e.at_ms;
        if better {
            let (hash_seg, hash_at, latest_at, hash) = (self.slots[f].hash_seg, self.slots[f].hash_at, self.slots[f].latest_at, self.slots[f].hash);
            self.slots[f] = self.slot_of(id, e, si, hash_seg, hash_at);
            self.slots[f].latest_at = latest_at;
            self.slots[f].hash = hash;
        }
        let s = &mut self.slots[f];
        if let Some(sha) = sha
            && (s.hash_seg < 0 || at > s.hash_at)
        {
            s.hash_seg = si as i32;
            s.hash_at = at;
            s.hash = parse_id(&sha);
        }
    }

    fn slot_of(&mut self, id: [u8; ID], e: Entry, si: u32, hash_seg: i32, hash_at: i64) -> Slot {
        let flags = (if e.private_folder { PRIVATE } else { 0 }) | (if e.thumbnail { THUMB } else { 0 }) | (if e.rebuilt { REBUILT } else { 0 });
        Slot {
            hash: e.sha256.as_deref().and_then(parse_id),
            id,
            taken: e.taken_ms,
            size: e.size,
            modified: e.modified_ms,
            at: e.at_ms,
            latest_at: e.at_ms,
            width: u32::try_from(e.width).unwrap_or(0),
            height: u32::try_from(e.height).unwrap_or(0),
            mime: self.intern(e.mime),
            folder: self.intern(e.folder),
            name: self.intern(e.name),
            flags,
            seg: si,
            hash_seg,
            hash_at,
        }
    }

    /// `a` is the copy to show of its file rather than `b`: the newest `mod`, then the later `at`, then the smaller id.
    fn newer(&self, a: usize, b: usize) -> bool {
        let (x, y) = (&self.slots[a], &self.slots[b]);
        if x.modified != y.modified {
            return x.modified > y.modified;
        }
        if x.at != y.at {
            return x.at > y.at;
        }
        x.id < y.id
    }

    /// Newest date taken first, no date (0) last, the smaller id first inside a date.
    fn before(&self, a: usize, b: usize) -> core::cmp::Ordering {
        let (x, y) = (&self.slots[a], &self.slots[b]);
        let (none_x, none_y) = (x.taken == 0, y.taken == 0);
        if none_x != none_y {
            return none_x.cmp(&none_y);
        }
        y.taken.cmp(&x.taken).then_with(|| x.id.cmp(&y.id))
    }

    fn finish(self, names: Vec<String>, stats: IndexStats, lost_ids: &HashSet<String>, marks: Marks, deleted: HashMap<String, Tombstone>) -> Built {
        let n = self.slots.len();
        // One copy of each file (the same folder, name, size and bytes) is a row, the others are its older copies. With
        // another hash they are two photos that share a name (two phones, a counter that started again), and each is a
        // row; an entry with no hash is the one shown for itself (nothing proves it is a copy of another).
        let group = |s: usize| self.slots[s].hash.map(|h| (self.slots[s].folder, self.slots[s].name, self.slots[s].size, h));
        let mut best: HashMap<(u32, u32, u64, [u8; ID]), usize> = HashMap::new();
        for s in 0..n {
            let Some(key) = group(s) else { continue };
            let cur = best.get(&key).copied();
            if cur.is_none_or(|c| self.newer(s, c)) {
                best.insert(key, s);
            }
        }
        let leader_of: Vec<usize> = (0..n).map(|s| group(s).map_or(s, |key| best[&key])).collect();
        let mut leaders: Vec<usize> = (0..n).filter(|s| leader_of[*s] == *s).collect();
        leaders.sort_by(|a, b| self.before(*a, *b));
        let mut row_of_slot = vec![-1i64; n];
        for (row, s) in leaders.iter().enumerate() {
            row_of_slot[*s] = row as i64;
        }
        let owner = |s: usize| row_of_slot[leader_of[s]] as u32;
        let mut older_count = vec![0u32; leaders.len()];
        let mut older_slots = Vec::new();
        for s in 0..n {
            if row_of_slot[s] < 0 {
                older_count[owner(s) as usize] += 1;
                older_slots.push(s);
            }
        }

        let mut mimes = Vec::new();
        let mut mime_index: HashMap<u32, u32> = HashMap::new();
        // The rows' folders only (the shared strings hold every name too): a dense table, and a number a row.
        let mut folders = Vec::new();
        let mut folder_index: HashMap<u32, u32> = HashMap::new();
        let mut rows = Vec::with_capacity(leaders.len());
        let mut flags = Vec::with_capacity(leaders.len());
        for (row, s) in leaders.iter().enumerate() {
            let slot = &self.slots[*s];
            let mime = *mime_index.entry(slot.mime).or_insert_with(|| {
                mimes.push(self.strings[slot.mime as usize].clone());
                mimes.len() as u32 - 1
            });
            let folder = *folder_index.entry(slot.folder).or_insert_with(|| {
                folders.push(self.strings[slot.folder as usize].clone());
                folders.len() as u32 - 1
            });
            // Only what the backup said (v1's `p`) is a flag: a folder's mark is asked when the row is drawn.
            let video = if self.strings[slot.mime as usize].starts_with("video/") { VIDEO } else { 0 };
            flags.push((slot.flags & (THUMB | PRIVATE)) | video);
            rows.push(Row {
                id: slot.id,
                taken_ms: slot.taken,
                size: slot.size,
                width: slot.width,
                height: slot.height,
                mime,
                folder,
                older: older_count[row],
                seg: slot.seg,
                hash_seg: slot.hash_seg,
            });
        }
        let mut by_id: Vec<u32> = (0..rows.len() as u32).collect();
        by_id.sort_by(|a, b| rows[*a as usize].id.cmp(&rows[*b as usize].id));

        older_slots.sort_by(|a, b| {
            let (x, y) = (&self.slots[*a], &self.slots[*b]);
            owner(*a).cmp(&owner(*b)).then_with(|| y.modified.cmp(&x.modified)).then_with(|| y.at.cmp(&x.at)).then_with(|| x.id.cmp(&y.id))
        });
        let older: Vec<Older> =
            older_slots.iter().map(|s| Older { owner: owner(*s), id: self.slots[*s].id, seg: self.slots[*s].seg, hash_seg: self.slots[*s].hash_seg }).collect();

        // What the last backup check found missing: marked on the row, counted for every copy.
        let mut lost = 0;
        for id in lost_ids {
            let Some(slot) = parse_id(id).and_then(|raw| self.by_id.get(&raw)) else { continue };
            lost += 1;
            let row = row_of_slot[*slot as usize];
            if row >= 0 {
                flags[row as usize] |= LOST;
            }
        }
        let entry_bytes = self.slots.iter().map(|s| s.size).fold(0u64, u64::saturating_add);
        let cols = Columns {
            rows,
            entry_count: n as u32,
            entry_bytes,
            mimes,
            by_id,
            seg_names: names,
            older,
            marks: FolderMarks::new(folders, marks),
        };
        Built { rows: LibraryRows::new(cols, flags), stats, lost, deleted }
    }
}
