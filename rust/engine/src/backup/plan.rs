//! Kotlin `domain/BackupPlan` (`BackupPlanner`, `BackupSpace`): what a run still has to copy, from the ledger alone. Of
//! `domain/BackupLayout` only the bucket's part is here: a bucket files each photo by its id, so the folders, safe names and
//! numbered names of a drive backup stay with the drive engine in the app.

use crate::ports::{BackupRecord, BackupSkip, BackupSource};
use std::collections::HashMap;

/// The ledger's reason for a file the destination refuses for its size.
pub const TOO_BIG: &str = "too_big";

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

/// The ledger's rows by key (the ledger keeps one per key: a later row wins).
pub fn by_key<T: Clone>(rows: &[T], key: impl Fn(&T) -> &str) -> HashMap<String, T> {
    rows.iter().map(|r| (key(r).to_owned(), r.clone())).collect()
}

/// A source is done when the ledger has its key with the same size and modified time and `is_there` still finds the copy (one
/// that is gone is pending again, counted as missing); a file changed since is pending again. A file skipped with the same size
/// and time is left out. Pending files come newest first (by the date taken, the plan's order kept for equal dates).
pub fn plan(sources: &[BackupSource], ledger: &HashMap<String, BackupRecord>, skipped: &HashMap<String, BackupSkip>, is_there: impl Fn(&BackupRecord) -> bool) -> BackupPlan {
    let mut p = BackupPlan::default();
    for s in sources {
        let r = ledger.get(&s.key);
        let skip = skipped.get(&s.key);
        match r {
            Some(r) if r.size_bytes == s.size_bytes && r.modified_ms == s.modified_ms => {
                if is_there(r) {
                    p.done += 1;
                } else {
                    p.missing += 1;
                    p.pending.push(s.clone());
                }
            }
            _ if skip.is_some_and(|k| k.size_bytes == s.size_bytes && k.modified_ms == s.modified_ms) => p.skipped += 1,
            _ => p.pending.push(s.clone()),
        }
    }
    p.pending.sort_by(|a, b| b.taken_ms.cmp(&a.taken_ms));
    p
}

/// A destination keeps a little for itself: a run must leave this much free.
pub const RESERVE_BYTES: u64 = 32 * 1024 * 1024;

/// Kotlin `BackupSpace.check`: `Some((needed, free))` when the run is refused. `free` `None`: the destination does not say.
pub fn space_refused(needed: u64, free: Option<u64>) -> Option<(u64, u64)> {
    match free {
        Some(f) if needed > 0 && needed.saturating_add(RESERVE_BYTES) > f => Some((needed, f)),
        _ => None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::RefCell;

    fn src(key: &str, size: u64, modified: i64) -> BackupSource {
        let (dir, name) = key.rsplit_once('/').unwrap_or(("", key));
        BackupSource {
            key: key.to_owned(),
            name: name.to_owned(),
            relative_path: format!("{dir}/"),
            size_bytes: size,
            modified_ms: modified,
            taken_ms: modified,
            mime: "image/jpeg".to_owned(),
            width: 0,
            height: 0,
            uri: format!("content://{key}"),
            media_id: 1,
            untyped: false,
        }
    }

    fn s(key: &str) -> BackupSource {
        src(key, 1_000, 100_000)
    }

    fn record(key: &str, size: u64, modified: i64) -> BackupRecord {
        BackupRecord { key: key.to_owned(), size_bytes: size, modified_ms: modified, dest_path: format!("2026/12/{key}"), at_ms: 5 }
    }

    fn ledger(rows: &[BackupRecord]) -> HashMap<String, BackupRecord> {
        by_key(rows, |r| &r.key)
    }

    fn keys(p: &BackupPlan) -> Vec<&str> {
        p.pending.iter().map(|s| s.key.as_str()).collect()
    }

    #[test]
    fn everything_is_pending_with_an_empty_ledger() {
        let p = plan(&[s("a/1.jpg"), src("a/2.jpg", 500, 100_000)], &HashMap::new(), &HashMap::new(), |_| true);
        assert_eq!((p.pending.len(), p.pending_bytes(), p.done), (2, 1_500, 0));
    }

    #[test]
    fn a_file_in_the_ledger_with_the_same_size_and_time_is_done() {
        let p = plan(&[s("a/1.jpg"), s("a/2.jpg")], &ledger(&[record("a/1.jpg", 1_000, 100_000)]), &HashMap::new(), |_| true);
        assert_eq!((keys(&p), p.done), (vec!["a/2.jpg"], 1));
    }

    #[test]
    fn a_file_changed_since_it_was_backed_up_is_pending_again() {
        let l = ledger(&[record("a/1.jpg", 1_000, 100_000), record("a/2.jpg", 1_000, 100_000)]);
        let p = plan(&[src("a/1.jpg", 2_000, 100_000), src("a/2.jpg", 1_000, 200_000)], &l, &HashMap::new(), |_| true);
        assert_eq!(keys(&p), vec!["a/2.jpg", "a/1.jpg"]);
    }

    #[test]
    fn pending_files_come_newest_first() {
        let mut a = s("a/old.jpg");
        a.taken_ms = 1_000;
        let mut b = s("a/new.jpg");
        b.taken_ms = 9_000;
        let mut c = s("a/mid.jpg");
        c.taken_ms = 5_000;
        assert_eq!(keys(&plan(&[a, b, c], &HashMap::new(), &HashMap::new(), |_| true)), vec!["a/new.jpg", "a/mid.jpg", "a/old.jpg"]);
    }

    #[test]
    fn the_space_check() {
        assert_eq!(space_refused(1_000, Some(10_000_000_000)), None);
        assert_eq!(space_refused(5_000_000_000, Some(1_000_000_000)), Some((5_000_000_000, 1_000_000_000)));
        assert!(space_refused(1_000_000, Some(1_000_000)).is_some(), "the reserve counts against the free space");
        assert_eq!(space_refused(1_000_000, Some(1_000_000 + RESERVE_BYTES)), None);
        assert_eq!(space_refused(u64::MAX / 2, None), None);
        assert_eq!(space_refused(0, Some(0)), None);
    }

    #[test]
    fn a_recorded_copy_that_is_not_there_anymore_is_pending_again() {
        let (a, b) = (s("a/1.jpg"), s("a/2.jpg"));
        let l = ledger(&[record(&a.key, 1_000, 100_000), record(&b.key, 1_000, 100_000)]);
        let p = plan(&[a, b.clone()], &l, &HashMap::new(), |r| r.key != b.key);
        assert_eq!((keys(&p), p.done, p.missing), (vec!["a/2.jpg"], 1, 1));
    }

    #[test]
    fn the_destination_is_only_asked_about_files_the_ledger_calls_done() {
        let asked = RefCell::new(Vec::new());
        plan(&[s("a/1.jpg"), src("a/2.jpg", 5, 100_000)], &ledger(&[record("a/2.jpg", 4, 100_000)]), &HashMap::new(), |r| {
            asked.borrow_mut().push(r.key.clone());
            true
        });
        assert!(asked.borrow().is_empty());
    }

    #[test]
    fn a_file_the_destination_refused_is_left_out_until_it_changes() {
        let big = src("a/big.mp4", 5_000_000_000, 100_000);
        let skip = BackupSkip { key: big.key.clone(), size_bytes: big.size_bytes, modified_ms: big.modified_ms, reason: TOO_BIG.to_owned(), at_ms: 9 };
        let skips = by_key(&[skip], |k| &k.key);
        let p = plan(std::slice::from_ref(&big), &HashMap::new(), &skips, |_| true);
        assert_eq!((p.pending.len(), p.skipped), (0, 1));
        let mut edited = big.clone();
        edited.modified_ms += 5_000;
        assert_eq!(plan(&[edited], &HashMap::new(), &skips, |_| true).pending.len(), 1);
        let mut grown = big;
        grown.size_bytes += 1;
        assert_eq!(plan(&[grown], &HashMap::new(), &skips, |_| true).pending.len(), 1);
    }
}
