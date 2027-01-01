//! Kotlin CloudIndexTest: the journal on the phone (sealed, appended, read past a cut or changed record, stamped) and the
//! segments in the bucket (at most 256 entries, numbered, a failed upload keeping the rest, a reader that skips what does not
//! open and counts damage, gaps and strays). The state file's half is in `backup::state`'s own tests.

mod common;

use common::s3::IndexRig;
use gcb_core::format::KIND_INDEX;
use gcb_engine::backup::journal::{segment_id_hex, SEGMENT};
use gcb_engine::backup::state::CloudState;
use gcb_engine::entry::{self, CloudEntry};
use gcb_engine::ports::Method;
use gcb_engine::testkit::Fault;
use std::collections::HashSet;
use std::sync::Arc;

fn ids(entries: &[CloudEntry]) -> HashSet<String> {
    entries.iter().map(|e| e.id.clone()).collect()
}

fn first_len(bytes: &[u8]) -> usize {
    4 + u32::from_be_bytes(bytes[..4].try_into().unwrap()) as usize
}

#[test]
fn entries_are_sealed_in_the_journal_and_come_back_after_a_restart() {
    let rig = IndexRig::new();
    let index = rig.index();
    for n in 1..=3 {
        index.add(rig.entry(n, i64::from(n))).unwrap();
    }
    assert!(!String::from_utf8_lossy(&rig.journal()).contains("IMG_"));
    let again = rig.index();
    assert_eq!(again.pending_count().unwrap(), 3);
    again.flush().unwrap();
    assert!(rig.journal().is_empty());
    assert_eq!(rig.index_entries().len(), 3);
}

#[test]
fn a_record_cut_short_by_a_kill_is_ignored_and_the_rest_are_kept() {
    let rig = IndexRig::new();
    let index = rig.index();
    for n in 1..=3 {
        index.add(rig.entry(n, i64::from(n))).unwrap();
    }
    let all = rig.journal();
    rig.set_journal(all[..all.len() - 10].to_vec());
    assert_eq!(rig.index().pending_count().unwrap(), 2);
}

#[test]
fn records_written_after_a_cut_one_are_read_and_only_the_cut_one_is_lost() {
    let rig = IndexRig::new();
    let index = rig.index();
    for n in 1..=3 {
        index.add(rig.entry(n, i64::from(n))).unwrap();
    }
    let all = rig.journal();
    rig.set_journal(all[..all.len() - 10].to_vec());
    let next = rig.index();
    next.add(rig.entry(4, 4)).unwrap();
    next.add(rig.entry(5, 5)).unwrap();
    let again = rig.index();
    assert_eq!(again.pending_count().unwrap(), 4, "1, 2, 4 and 5");
    again.flush().unwrap();
    let want: HashSet<String> = [1, 2, 4, 5].iter().map(|n| rig.entry(*n, 0).id).collect();
    assert_eq!(ids(&rig.index_entries()), want);
}

#[test]
fn bytes_that_are_no_record_are_skipped_whatever_length_they_claim() {
    let rig = IndexRig::new();
    let index = rig.index();
    for n in 1..=3 {
        index.add(rig.entry(n, i64::from(n))).unwrap();
    }
    let bytes = rig.journal();
    let first = first_len(&bytes);
    let mut junk = vec![0x7f, 0xff, 0xff, 0xff];
    junk.extend([9u8; 37]);
    rig.set_journal([&bytes[..first], &junk, &bytes[first..]].concat());
    assert_eq!(rig.index().pending_count().unwrap(), 3, "all three");
}

#[test]
fn a_changed_journal_byte_leaves_that_record_out_and_the_ones_after_it_are_still_read() {
    let rig = IndexRig::new();
    let index = rig.index();
    for n in 1..=3 {
        index.add(rig.entry(n, i64::from(n))).unwrap();
    }
    let mut bytes = rig.journal();
    let second = first_len(&bytes);
    bytes[second + 20] ^= 1;
    rig.set_journal(bytes);
    let again = rig.index();
    assert_eq!(again.pending_count().unwrap(), 2, "the first and the third");
    again.flush().unwrap();
    assert_eq!(ids(&rig.index_entries()), [1, 3].iter().map(|n| rig.entry(*n, 0).id).collect());
}

#[test]
fn records_written_for_another_place_or_key_are_not_read_and_the_ones_around_them_are() {
    let rig = IndexRig::new();
    let here = rig.keys.cloud.stamp("cloud:s3.example/photos/phone/");
    let elsewhere = rig.keys.cloud.stamp("cloud:s3.example/photos/other/");
    let other_key = gcb_core::keys::CloudKeys::new(&common::s3::master_of(9)).stamp("cloud:s3.example/photos/phone/");
    assert_eq!(here.len(), 32);
    assert_eq!([&here, &elsewhere, &other_key].iter().collect::<HashSet<_>>().len(), 3);
    let mem = || Arc::new(CloudState::memory());
    rig.index_with(&here, mem()).add(rig.entry(1, 1)).unwrap();
    rig.index_with(&elsewhere, mem()).add(rig.entry(2, 2)).unwrap();
    rig.index_with(&here, mem()).add(rig.entry(3, 3)).unwrap();
    let mine = rig.index_with(&here, mem());
    assert_eq!(mine.pending_count().unwrap(), 2);
    mine.flush().unwrap();
    assert_eq!(ids(&mine.read().unwrap().entries), [1, 3].iter().map(|n| rig.entry(*n, 0).id).collect());
    assert_eq!(rig.index_with(&other_key, mem()).pending_count().unwrap(), 0, "the other place's record stays unread");
}

#[test]
fn a_segment_holds_at_most_256_entries_and_a_failed_upload_keeps_the_rest_in_the_journal() {
    let rig = IndexRig::new();
    let index = rig.index();
    for n in 1..=300 {
        index.add(rig.entry(n, i64::from(n))).unwrap();
    }
    assert_eq!(index.flush().unwrap(), 2);
    assert_eq!(rig.segments().len(), 2);
    assert_eq!(rig.index_entries().len(), 300);
    assert_eq!(SEGMENT, 256);
    for n in 301..=310 {
        index.add(rig.entry(n, i64::from(n))).unwrap();
    }
    let down = Arc::new(std::sync::atomic::AtomicBool::new(true));
    let d = down.clone();
    rig.bucket.inject(100, Fault::status(403, "AccessDenied"), move |s| s.method == Method::Put && d.load(std::sync::atomic::Ordering::SeqCst));
    assert!(index.flush().is_err());
    assert_eq!(rig.index().pending_count().unwrap(), 10);
    // The number is spent only once the segment is stored: the failed one leaves no gap.
    down.store(false, std::sync::atomic::Ordering::SeqCst);
    assert_eq!(index.flush().unwrap(), 1);
    let read = rig.index().read().unwrap();
    assert_eq!((read.max_seq, read.gaps.len(), read.entries.len()), (3, 0, 310));
}

#[test]
fn the_journal_holds_exactly_what_is_left_when_a_later_segment_fails() {
    let rig = IndexRig::new();
    let index = rig.index();
    for n in 1..=300 {
        index.add(rig.entry(n, i64::from(n))).unwrap();
    }
    index.flush().unwrap();
    assert_eq!(rig.index().pending_count().unwrap(), 0, "everything was stored and nothing is kept twice");
    for n in 301..=600 {
        index.add(rig.entry(n, i64::from(n))).unwrap();
    }
    let puts = std::sync::atomic::AtomicUsize::new(0);
    rig.bucket.inject(100, Fault::status(403, "AccessDenied"), move |s| s.method == Method::Put && puts.fetch_add(1, std::sync::atomic::Ordering::SeqCst) + 1 >= 2);
    assert!(index.flush().is_err(), "the second segment was stored");
    assert_eq!(rig.index().pending_count().unwrap(), 44, "the 44 that were not stored are all in the journal, and only they");
}

#[test]
fn the_same_file_written_twice_is_one_entry_and_the_latest_wins() {
    let rig = IndexRig::new();
    let index = rig.index();
    index.add(rig.entry(1, 5)).unwrap();
    index.flush().unwrap();
    index.add(CloudEntry { name: "later.jpg".to_owned(), ..rig.entry(1, 9) }).unwrap();
    index.flush().unwrap();
    let read = rig.index_entries();
    assert_eq!(read.len(), 1);
    assert_eq!(read[0].name, "later.jpg");
}

#[test]
fn ensure_indexed_adds_an_entry_only_when_the_buckets_index_lacks_it() {
    let rig = IndexRig::new();
    let index = rig.index();
    index.add(rig.entry(1, 1)).unwrap();
    index.flush().unwrap();
    let puts = rig.bucket.count(Method::Put, "");
    let fresh = rig.index();
    fresh.ensure_indexed(rig.entry(1, 1)).unwrap();
    fresh.flush().unwrap();
    assert_eq!(rig.bucket.count(Method::Put, ""), puts, "it was there: nothing new");
    fresh.ensure_indexed(rig.entry(2, 2)).unwrap();
    fresh.ensure_indexed(rig.entry(2, 2)).unwrap();
    fresh.flush().unwrap();
    assert_eq!(rig.index_entries().len(), 2);
}

fn rebuilt(rig: &IndexRig, n: u32) -> CloudEntry {
    CloudEntry { name: "IMG_".to_owned(), folder: String::new(), sha256: None, rebuilt: true, ..rig.entry(n, i64::from(n)) }
}

#[test]
fn a_file_found_again_gets_its_full_entry_even_when_its_object_was_adopted_as_a_rebuilt_one() {
    let rig = IndexRig::new();
    let index = rig.index();
    index.ensure_indexed(rig.entry(9, 9)).unwrap();
    index.add(rebuilt(&rig, 1)).unwrap();
    index.ensure_indexed(rig.entry(1, 1)).unwrap();
    index.flush().unwrap();
    let found = rig.index_entries().into_iter().find(|e| e.id == rig.entry(1, 1).id).unwrap();
    assert!(!found.rebuilt, "the full entry stands over the cut one");
    assert_eq!(found.name, "IMG_1.jpg");
    assert_eq!(found.sha256, Some("ab".repeat(32)));
}

#[test]
fn a_rebuilt_entry_of_the_journal_or_of_the_seed_does_not_count_as_indexed() {
    let rig = IndexRig::new();
    let index = rig.index();
    index.add(rebuilt(&rig, 1)).unwrap();
    index.flush().unwrap();
    let later = rig.index();
    later.add(rebuilt(&rig, 2)).unwrap();
    later.seed(Vec::new()).unwrap();
    later.ensure_indexed(rig.entry(2, 2)).unwrap();
    later.ensure_indexed(rig.entry(1, 1)).unwrap();
    later.flush().unwrap();
    let third = rig.index();
    third.add(rebuilt(&rig, 3)).unwrap();
    third.ensure_indexed(rig.entry(3, 3)).unwrap();
    third.flush().unwrap();
    let read = rig.index_entries();
    for n in 1..=3 {
        assert!(!read.iter().find(|e| e.id == rig.entry(n, 0).id).unwrap().rebuilt, "file {n}");
    }
}

#[test]
fn a_segment_that_does_not_open_is_skipped_by_a_reader() {
    let rig = IndexRig::new();
    let index = rig.index();
    index.add(rig.entry(1, 1)).unwrap();
    index.flush().unwrap();
    rig.bucket.put(&format!("x/{}", "0".repeat(32)), &[0u8; 100]);
    assert_eq!(rig.index_entries().len(), 1);
}

#[test]
fn segments_swapped_or_moved_to_another_name_do_not_open_and_are_counted() {
    let rig = IndexRig::new();
    let index = rig.index();
    index.add(rig.entry(1, 1)).unwrap();
    index.flush().unwrap();
    index.add(rig.entry(2, 2)).unwrap();
    index.flush().unwrap();
    let segs = rig.segments();
    let (a, b) = (rig.bucket.get(&segs[0]).unwrap(), rig.bucket.get(&segs[1]).unwrap());
    assert_eq!(rig.index_entries().len(), 2);
    rig.bucket.put(&segs[0], &b);
    rig.bucket.put(&segs[1], &a);
    let swapped = rig.index().read().unwrap();
    assert_eq!(swapped.unreadable, 2, "neither opens under the name it is at");
    assert!(swapped.entries.is_empty());
    rig.bucket.put(&segs[0], &a);
    rig.bucket.put(&segs[1], &b);
    rig.bucket.put(&format!("x/{}", "ab".repeat(16)), &a);
    let copied = rig.index().read().unwrap();
    assert_eq!((copied.unreadable, copied.entries.len()), (1, 2));
    rig.bucket.put("x/readme.txt", &a);
    let stray = rig.index().read().unwrap();
    assert_eq!((stray.unreadable, stray.strays), (1, 1));
}

fn put_segment(rig: &IndexRig, seq: u32, replaces: &[u32], extra: &[&str]) {
    let name = format!("{seq:032x}");
    let mut plain = entry::segment(seq, &[rig.entry(seq, i64::from(seq))], replaces);
    for line in extra {
        plain.extend(format!("\n{line}").into_bytes());
    }
    let sealed = gcb_core::container::seal(&rig.master, KIND_INDEX, &segment_id_hex(&name).unwrap(), &plain, None).unwrap();
    rig.bucket.put(&format!("x/{name}"), &sealed);
}

#[test]
fn a_line_that_is_not_an_entry_is_damage_counted_by_its_lines_and_one_of_a_newer_format_is_not() {
    let rig = IndexRig::new();
    put_segment(&rig, 1, &[], &[r#"{"v":3,"id":"future","n":"x","s":1}"#, r#"{"v":2,"k":"later","id":"future"}"#]);
    let newer = rig.index().read().unwrap();
    assert_eq!((newer.unreadable, newer.entries.len()), (0, 1), "a line of a newer format is skipped on purpose");
    assert_eq!((newer.bad_lines, newer.newer, newer.raises_marker), (0, 2, true), "skipped, counted apart, and it raises the marker");
    put_segment(&rig, 2, &[], &["this is not json", r#"{"id":"no-name-and-size"}"#]);
    let damaged = rig.index().read().unwrap();
    assert_eq!(damaged.unreadable, 0);
    assert_eq!(damaged.bad_lines, 2, "each damaged line is counted");
    assert_eq!(damaged.entries.len(), 2);
}

#[test]
fn a_gap_is_a_number_no_segment_carries_unless_another_segment_stands_in_for_it() {
    let rig = IndexRig::new();
    put_segment(&rig, 1, &[], &[]);
    put_segment(&rig, 3, &[], &[]);
    let gap = rig.index().read().unwrap();
    assert_eq!((gap.gaps.clone(), gap.max_seq), (vec![2], 3));
    put_segment(&rig, 4, &[2], &[]);
    let covered = rig.index().read().unwrap();
    assert!(covered.gaps.is_empty());
    assert_eq!((covered.max_seq, covered.unreadable, covered.entries.len()), (4, 0, 3));
}

#[test]
fn segments_are_numbered_from_the_buckets_own_and_a_wiped_x_restarts_at_one() {
    let rig = IndexRig::new();
    put_segment(&rig, 1, &[], &[]);
    put_segment(&rig, 5, &[], &[]);
    let state = Arc::new(CloudState::memory());
    let index = rig.index_with(&rig.stamp, state.clone());
    index.add(rig.entry(7, 7)).unwrap();
    index.flush().unwrap();
    assert_eq!(state.next_seq(), 7, "a phone that never looked numbers after the bucket's highest");
    assert_eq!(rig.index().read().unwrap().max_seq, 6);
    // Only o/ and x/ wiped (the key object kept): this phone's numbers would leave every lower one a gap for good.
    for k in rig.segments() {
        rig.bucket.remove(&k);
    }
    let again = rig.index_with(&rig.stamp, state.clone());
    again.add(rig.entry(8, 8)).unwrap();
    again.flush().unwrap();
    let read = rig.index().read().unwrap();
    assert_eq!((read.max_seq, read.gaps.len()), (1, 0));
}
