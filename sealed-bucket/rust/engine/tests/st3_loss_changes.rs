//! Kotlin `CloudStateLossChangesTest`: `loss_changes` moves when the list of lost files changes, and only then (a host shows
//! "backed up" by that list). The count is one for the process, so this file holds one test: nothing else writes a state
//! while it reads the count.

use gcb_engine::backup::state::{loss_changes, CloudState};
use gcb_engine::ports::Store;
use gcb_engine::testkit::MemStore;
use std::sync::atomic::Ordering;
use std::sync::Arc;

fn ids(list: &[&str]) -> Vec<String> {
    list.iter().map(|s| (*s).to_owned()).collect()
}

#[test]
fn the_count_moves_when_the_list_of_lost_files_changes_and_only_then() {
    let keep = Arc::new(MemStore::new());
    let state = || CloudState::new(Some(keep.clone() as Arc<dyn Store>), None);
    // A check that finds a file lost moves the count, and one that finds the same does not.
    let s = state();
    let before = loss_changes();
    s.set_reconciled(1, 2, &ids(&["aa"]), 0, true, "").unwrap();
    assert_eq!(before + 1, loss_changes());
    s.set_reconciled(2, 2, &ids(&["aa"]), 0, true, "").unwrap();
    assert_eq!(before + 1, loss_changes(), "the same list is no change");
    s.set_reconciled(3, 2, &[], 0, true, "").unwrap();
    assert_eq!(before + 2, loss_changes(), "a file put right is one");
    s.set_reconciled(4, 2, &ids(&["aa", "bb"]), 0, true, "").unwrap();
    s.set_reconciled(5, 2, &ids(&["bb", "aa"]), 7, false, "x").unwrap();
    assert_eq!(before + 3, loss_changes(), "the same files in another order, with another count of damaged parts, are the same list");

    // The end of a run moves the count only when the list changed.
    let s = state();
    let before = loss_changes();
    s.set_loss(&ids(&["aa", "bb"]), 0).unwrap();
    assert_eq!(before, loss_changes(), "another instance on the same file holds what was written: the same files");
    s.set_loss(&ids(&["bb"]), 0).unwrap();
    assert_eq!(before + 1, loss_changes());
    s.set_loss(&ids(&["bb"]), 0).unwrap();
    s.set_loss(&ids(&["bb"]), 3).unwrap();
    assert_eq!(before + 1, loss_changes(), "the same files, or only another count of damaged parts, is no change");
    assert_eq!(3, state().damaged_segments(), "the count of damaged parts is written all the same");
    s.set_loss(&ids(&["aa"]), 3).unwrap();
    assert_eq!(before + 2, loss_changes());
    assert!(state().lost_ids().contains(&"aa".to_owned()), "another instance on the same file reads what was written");

    // A list that could not be written did not move.
    let before = loss_changes();
    keep.broken.store(true, Ordering::SeqCst);
    assert!(s.set_loss(&ids(&["zz"]), 3).is_err());
    assert!(s.set_reconciled(9, 2, &ids(&["yy"]), 0, true, "").is_err());
    assert_eq!(before, loss_changes());
}
