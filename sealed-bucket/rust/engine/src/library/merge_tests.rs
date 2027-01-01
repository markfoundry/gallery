//! Kotlin `IndexMergeTest`: the merge and the packed rows on their own (no bucket).

use super::*;
use crate::library::rows::LibraryRows;
use crate::testkit::s4::{entry, id, name, plain, sha};
use std::collections::{BTreeMap, HashSet};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

#[derive(Clone)]
struct E(Entry);

/// Kotlin's `e(n, ...)`: taken 100 + n, mod 10, at 1 unless changed.
fn e(n: u32) -> E {
    let mut x = entry(n);
    x.folder = "DCIM/".to_owned();
    x.taken_ms = 100 + i64::from(n);
    x.modified_ms = 10;
    x.at_ms = 1;
    E(x)
}

impl E {
    fn name(mut self, v: &str) -> E {
        v.clone_into(&mut self.0.name);
        self
    }
    fn folder(mut self, v: &str) -> E {
        v.clone_into(&mut self.0.folder);
        self
    }
    fn taken(mut self, v: i64) -> E {
        self.0.taken_ms = v;
        self
    }
    fn modified(mut self, v: i64) -> E {
        self.0.modified_ms = v;
        self
    }
    fn at(mut self, v: i64) -> E {
        self.0.at_ms = v;
        self
    }
    fn sha(mut self, v: Option<String>) -> E {
        self.0.sha256 = v;
        self
    }
    fn size(mut self, v: u64) -> E {
        self.0.size = v;
        self
    }
    fn rebuilt(mut self) -> E {
        self.0.rebuilt = true;
        self.0.sha256 = None;
        self
    }
    fn private(mut self) -> E {
        self.0.private_folder = true;
        self
    }
    fn id(mut self, v: &str) -> E {
        v.clone_into(&mut self.0.id);
        self
    }
    fn get(&self) -> Entry {
        self.0.clone()
    }
}

struct Plains(BTreeMap<String, Vec<u8>>);

impl Plains {
    fn names(&self) -> Vec<String> {
        self.0.keys().cloned().collect()
    }

    fn build(&self, names: &[String], strays: u32, lost: &HashSet<String>, marks: Marks) -> Built {
        build(names, &|n| self.0.get(n).cloned(), strays, lost, marks, &|| true).unwrap()
    }

    fn merge(&self) -> Built {
        self.build(&self.names(), 0, &HashSet::new(), Marks::None)
    }

    fn marked(&self, marks: Marks) -> Built {
        self.build(&self.names(), 0, &HashSet::new(), marks)
    }
}

fn bucket(segs: &[(u32, Vec<Entry>, Vec<u32>)]) -> Plains {
    Plains(segs.iter().enumerate().map(|(i, (seq, es, rep))| (name(i as u32 + 1), plain(*seq, es, rep, &[]))).collect())
}

fn seg(seq: u32, es: &[&E]) -> (u32, Vec<Entry>, Vec<u32>) {
    (seq, es.iter().map(|x| x.get()).collect(), Vec::new())
}

fn ids(rows: &LibraryRows) -> Vec<String> {
    (0..rows.size()).map(|i| rows.id(i)).collect()
}

#[test]
fn rows_are_newest_first_with_no_date_last_and_the_id_breaks_a_tie() {
    let b = bucket(&[seg(1, &[&e(1).taken(50), &e(2).taken(0), &e(3).taken(90), &e(4).taken(50), &e(5).taken(0), &e(6).taken(-7)])]);
    let rows = b.merge().rows;
    let mut tied50 = vec![id(1), id(4)];
    tied50.sort();
    let mut tied0 = vec![id(2), id(5)];
    tied0.sort();
    let want: Vec<String> = [vec![id(3)], tied50, vec![id(6)], tied0].concat();
    assert_eq!(want, ids(&rows));
    assert_eq!(vec![90, 50, 50, -7, 0, 0], (0..rows.size()).map(|i| rows.taken_ms(i)).collect::<Vec<_>>());
}

#[test]
fn the_same_folder_name_and_bytes_are_one_row_with_the_newest_copy_shown_and_the_others_older() {
    // Four writes of the same bytes as A.jpg in DCIM/ (its time changed and it was sent again); the same name in another
    // folder, and another name in the same folder, are other files even with those bytes.
    let bytes = Some(sha("the same bytes"));
    let a1 = e(1).name("A.jpg").modified(5).at(9).sha(bytes.clone()).size(777);
    let a2 = e(2).name("A.jpg").modified(30).at(1).sha(bytes.clone()).size(777);
    let a3 = e(3).name("A.jpg").modified(30).at(2).sha(bytes.clone()).size(777);
    let a4 = e(4).name("A.jpg").modified(30).at(2).sha(bytes.clone()).size(777);
    let other = e(5).name("A.jpg").folder("Pictures/").sha(bytes.clone()).size(777);
    let same = e(6).name("B.jpg").sha(bytes).size(777);
    let b = bucket(&[seg(1, &[&a1, &a2, &a3]), seg(2, &[&a4, &other, &same])]);
    let rows = b.merge().rows;
    assert_eq!(3, rows.size());
    assert_eq!(6, rows.entry_count());
    let shown = a3.0.id.clone().min(a4.0.id.clone());
    let twin = a3.0.id.clone().max(a4.0.id.clone());
    let row = rows.index_of(&shown);
    assert!(row >= 0);
    assert_eq!(3, rows.older_count(row as u32));
    assert_eq!(0, rows.older_count(rows.index_of(&other.0.id) as u32));
    assert_eq!(0, rows.older_count(rows.index_of(&same.0.id) as u32));
    assert_eq!(-1, rows.index_of(&a1.0.id), "an older copy is no row");
    assert_eq!(-1, rows.index_of(&a2.0.id));
    let older: Vec<String> = rows.older_where(row as u32).into_iter().map(|w| w.id).collect();
    assert_eq!(vec![twin, a2.0.id.clone(), a1.0.id.clone()], older);
    assert_eq!([&a1, &a2, &a3, &a4, &other, &same].iter().map(|x| x.0.size).sum::<u64>(), rows.entry_bytes());
}

#[test]
fn two_different_photos_with_one_folder_and_name_are_two_rows_and_never_one_behind_the_other() {
    // IMG_0001.jpg twice in DCIM/Camera/, uploaded at different times (two phones, or a counter that started again): other
    // bytes, so other photos.
    let first = e(1).name("IMG_0001.jpg").taken(1_000).modified(1_000).at(5);
    let second = e(2).name("IMG_0001.jpg").taken(9_000).modified(9_000).at(50);
    let rows = bucket(&[seg(1, &[&first]), seg(2, &[&second])]).merge().rows;
    assert_eq!(vec![second.0.id.clone(), first.0.id.clone()], ids(&rows), "each photo is a row of its own");
    assert_eq!((0, 0), (rows.older_count(0), rows.older_count(1)));
    // Exactly the same size too (two shots of one scene): the size says nothing, only the bytes do.
    let same_size = bucket(&[seg(1, &[&first.clone().size(4_000), &second.clone().size(4_000)])]).merge().rows;
    assert_eq!(2, same_size.size(), "the same folder, name and size and other bytes: two photos");
    // The same bytes at another size cannot be (a hash names one length), and is never folded on the hash alone.
    let odd = bucket(&[seg(1, &[&first, &second.clone().sha(first.0.sha256.clone())])]).merge().rows;
    assert_eq!(2, odd.size());
}

#[test]
fn an_entry_with_no_hash_is_never_taken_for_a_copy_of_another() {
    // No hash says what its bytes are (rebuilt from the object's block, or found again after a lost ledger): the same
    // folder, name and size prove nothing.
    let full = e(1).name("A.jpg").modified(30).size(500);
    let rebuilt = e(2).name("A.jpg").modified(20).sha(None).rebuilt().size(500);
    let found = e(3).name("A.jpg").modified(10).sha(None).size(500);
    let rows = bucket(&[seg(1, &[&full, &rebuilt, &found])]).merge().rows;
    assert_eq!(3, rows.size());
    assert_eq!(HashSet::from([full.0.id.clone(), rebuilt.0.id.clone(), found.0.id.clone()]), ids(&rows).into_iter().collect());
    // A hash that is no hash (not 64 lower-case hex) is none.
    let bad = bucket(&[seg(1, &[&full.clone().sha(Some("zz".to_owned())), &e(4).name("A.jpg").sha(Some("zz".to_owned())).size(500)])]).merge().rows;
    assert_eq!(2, bad.size());
    // A later write of the same id with a real hash makes it a copy again: the hash kept is the latest write's.
    let later = bucket(&[seg(1, &[&full, &found.clone().at(1)]), seg(2, &[&found.clone().at(2).sha(full.0.sha256.clone())])]).merge().rows;
    assert_eq!((1, 1), (later.size(), later.older_count(0)));
}

#[test]
fn an_entry_made_from_an_objects_own_record_is_filed_under_its_own_name_and_never_brings_a_deleted_id_back() {
    let a = e(1).at(10);
    let del = format!(r#"{{"v":2,"k":"del","id":"{}","at":50,"pa":90}}"#, a.0.id);
    let plains = Plains([(name(1), plain(1, &[a.get(), e(2).get()], &[], &[&del]))].into());
    let record = e(1).name("IMG_").sha(None).at(60).rebuilt();
    let third = e(3).sha(None).rebuilt();
    let built = build_with(&plains.names(), &|n| plains.0.get(n).cloned(), 0, &HashSet::new(), Marks::None, &[record.get(), third.get()], &|| true).unwrap();
    assert_eq!(HashSet::from([id(2), id(3)]), built.rows.every_where().into_iter().map(|w| w.id).collect());
    assert_eq!(vec![name(1), UNLISTED.to_owned()], built.rows.seg_names().to_vec());
    let at = built.rows.where_of(&id(3)).unwrap();
    assert_eq!((1, -1), (at.seg, at.hash_seg), "its segment is the one no bucket holds");
    // A full entry of the same id always beats the record, whatever the times; with no extra there is no such name.
    let full = build_with(&plains.names(), &|n| plains.0.get(n).cloned(), 0, &HashSet::new(), Marks::None, &[e(2).name("cut").sha(None).at(999).rebuilt().get()], &|| true).unwrap();
    assert_eq!(0, full.rows.where_of(&id(2)).unwrap().seg);
    assert_eq!(vec![name(1)], plains.merge().rows.seg_names().to_vec());
}

#[test]
fn a_segment_another_one_replaces_is_not_read_and_leaves_no_gap() {
    let old1 = e(1).name("OLD1.jpg");
    let old2 = e(2).name("OLD2.jpg");
    let merged = e(3).name("NEW.jpg");
    let damaged = e(7).id("x");
    let b = bucket(&[seg(1, &[&old1, &damaged]), seg(2, &[&old2]), (3, vec![merged.get()], vec![1, 2, 3, 40])]);
    let built = b.merge();
    assert_eq!(vec![merged.0.id.clone()], ids(&built.rows));
    assert_eq!(0, built.stats.gaps, "1 and 2 are replaced, not gaps");
    assert_eq!(0, built.stats.bad_lines, "the damaged line of a segment that is replaced is not counted");
    assert_eq!(3, built.stats.max_seq);
    assert_eq!(0, built.stats.unreadable);
    let none = HashSet::new();
    let without = b.build(&[name(1), name(2)], 0, &none, Marks::None);
    assert_eq!(2, without.rows.size());
    assert_eq!(0, without.stats.gaps);
    assert_eq!(1, without.stats.bad_lines);
    assert_eq!(1, b.build(&[name(2)], 0, &none, Marks::None).stats.gaps);
}

#[test]
fn a_segment_that_replaces_only_itself_is_still_read() {
    let b = bucket(&[(1, vec![e(1).get()], vec![1])]);
    let built = b.merge();
    assert_eq!(1, built.rows.size());
    assert_eq!(0, built.stats.gaps);
}

#[test]
fn a_number_far_beyond_the_others_is_a_gap_count_not_a_list_of_billions() {
    let max = i32::MAX as u32;
    let b = bucket(&[seg(1, &[&e(1)]), seg(max, &[&e(2)])]);
    let built = b.merge();
    assert_eq!(max - 2, built.stats.gaps);
    assert_eq!(max, built.stats.max_seq);
    assert_eq!(2, built.rows.size());
}

#[test]
fn the_first_listed_of_equal_writes_stays_and_a_full_entry_always_beats_a_rebuilt_one() {
    let first = e(1).name("FIRST.jpg").at(5);
    let second = e(1).name("SECOND.jpg").at(5);
    let b = bucket(&[seg(1, &[&first]), seg(2, &[&second])]);
    let names = vec![name(1), name(2)];
    let reversed: Vec<String> = names.iter().rev().cloned().collect();
    let none = HashSet::new();
    let in_order = b.build(&names, 0, &none, Marks::None);
    let back = b.build(&reversed, 0, &none, Marks::None);
    assert_eq!(0, in_order.rows.where_of(&first.0.id).unwrap().seg);
    assert_eq!(0, back.rows.where_of(&first.0.id).unwrap().seg);
    assert_eq!(name(1), in_order.rows.seg_names()[0]);
    assert_eq!(name(2), back.rows.seg_names()[0]);
    // A later write wins, a rebuilt one does not, however late, and in either order.
    let later = e(2).name("LATER.jpg").at(9);
    let rebuilt = e(2).name("REBUILT.jpg").at(99).rebuilt();
    let c = bucket(&[seg(1, &[&later]), seg(2, &[&rebuilt])]);
    assert_eq!(0, c.merge().rows.where_of(&later.0.id).unwrap().seg);
    let d = bucket(&[seg(1, &[&rebuilt]), seg(2, &[&later])]);
    assert_eq!(1, d.merge().rows.where_of(&later.0.id).unwrap().seg, "a full entry listed after a rebuilt one still wins");
    // An earlier full write beats a rebuilt one listed before it.
    let early_full = e(2).name("EARLY.jpg").at(1);
    let f = bucket(&[seg(1, &[&rebuilt]), seg(2, &[&early_full])]);
    assert_eq!(1, f.merge().rows.where_of(&early_full.0.id).unwrap().seg);
    // Only rebuilt ones: the latest of them.
    let r1 = e(3).at(1).rebuilt();
    let r2 = e(3).at(2).rebuilt();
    assert_eq!(1, bucket(&[seg(1, &[&r1]), seg(2, &[&r2])]).merge().rows.where_of(&r1.0.id).unwrap().seg);
    // Equal times with other fields: the first listed stays (a later-or-equal rule would take the second).
    let a = e(4).name("A.jpg").at(7).taken(500);
    let z = e(4).name("Z.jpg").at(7).taken(900);
    let rows = bucket(&[seg(1, &[&a]), seg(2, &[&z])]).merge().rows;
    assert_eq!(500, rows.taken_ms(rows.index_of(&a.0.id) as u32));
}

#[test]
fn the_hash_comes_from_the_latest_write_that_has_one_and_is_found_again_through_its_segment() {
    let with_hash = e(1).at(3).sha(Some(sha("old")));
    let latest = e(1).at(8).sha(None);
    let newer_hash = e(1).at(5).sha(Some(sha("newer")));
    let b = bucket(&[seg(1, &[&with_hash]), seg(2, &[&latest]), seg(3, &[&newer_hash])]);
    let w = b.merge().rows.where_of(&with_hash.0.id).unwrap();
    assert_eq!(1, w.seg, "the newest write is in segment 2");
    assert_eq!(2, w.hash_seg, "the latest hash is in segment 3");
    assert_eq!(-1, bucket(&[seg(1, &[&e(2).sha(None)])]).merge().rows.where_of(&id(2)).unwrap().hash_seg);
    // Equal times: the first listed hash stays.
    let h1 = e(5).at(4).sha(Some(sha("one")));
    let h2 = e(5).at(4).sha(Some(sha("two")));
    assert_eq!(0, bucket(&[seg(1, &[&h1]), seg(2, &[&h2])]).merge().rows.where_of(&id(5)).unwrap().hash_seg);
}

#[test]
fn a_folder_marked_or_unmarked_after_the_merge_counts_at_the_next_look() {
    let b = bucket(&[seg(1, &[&e(1).folder("Secret/").taken(100), &e(2).folder("Secret/").taken(400), &e(3).folder("DCIM/").taken(300).private(), &e(4).folder("DCIM/").taken(50)])]);
    let marked: Arc<Mutex<Arc<HashSet<String>>>> = Arc::new(Mutex::new(Arc::new(HashSet::new())));
    let set = |names: &[&str]| *marked.lock().unwrap() = Arc::new(names.iter().map(|s| s.to_string()).collect());
    let private_of = |rows: &LibraryRows| (1..=4).filter(|n| rows.is_private(rows.index_of(&id(*n)) as u32)).collect::<HashSet<u32>>();
    let counted = Arc::new(Mutex::new(Vec::<String>::new()));
    let (m, c) = (marked.clone(), counted.clone());
    let per_call = b.marked(Marks::Each(Arc::new(move |f| {
        c.lock().unwrap().push(f.to_owned());
        m.lock().unwrap().contains(f)
    })));
    let m2 = marked.clone();
    let per_change = b.marked(Marks::Set(Arc::new(move || m2.lock().unwrap().clone())));
    for rows in [per_call.rows.clone(), per_change.rows.clone(), per_call.rows.with_on_phone(&[id(4)]), per_change.rows.with_on_phone(&[])] {
        set(&[]);
        assert_eq!(HashSet::from([3]), private_of(&rows), "the backup's own mark stays a reason");
        set(&["Secret/"]);
        assert_eq!(HashSet::from([1, 2, 3]), private_of(&rows), "marked while the list is open: private at the next look");
        set(&["DCIM/"]);
        assert_eq!(HashSet::from([3, 4]), private_of(&rows), "unmarked: sharp again; another folder marked");
        set(&[]);
        assert_eq!(HashSet::from([3]), private_of(&rows));
    }
    let asked = counted.lock().unwrap();
    assert!(!asked.is_empty() && asked.iter().all(|f| f == "Secret/" || f == "DCIM/"));
}

#[test]
fn lost_objects_are_marked_on_their_row_and_counted_for_every_copy() {
    let newest = e(1).name("A.jpg").modified(9);
    let older = e(2).name("A.jpg").modified(1);
    let b = bucket(&[seg(1, &[&newest, &older, &e(3)])]);
    let lost: HashSet<String> = [newest.0.id.clone(), older.0.id.clone(), id(99), "not an id".to_owned(), id(3).to_uppercase()].into();
    let built = b.build(&b.names(), 0, &lost, Marks::None);
    assert_eq!(2, built.lost, "the two that are in the list");
    let rows = built.rows;
    assert!(rows.lost(rows.index_of(&newest.0.id) as u32));
    assert!(!rows.lost(rows.index_of(&id(3)) as u32));
}

#[test]
fn an_id_is_found_exactly_and_nothing_else_is() {
    let es: Vec<E> = (1..=300).map(e).collect();
    let refs: Vec<&E> = es.iter().collect();
    let rows = bucket(&[seg(1, &refs)]).merge().rows;
    for n in 1..=300 {
        assert_eq!(id(n), rows.id(rows.index_of(&id(n)) as u32));
    }
    assert_eq!(-1, rows.index_of(&id(301)));
    assert_eq!(-1, rows.index_of(&id(5).to_uppercase()));
    assert_eq!(-1, rows.index_of(&id(5)[..63]));
    assert_eq!(-1, rows.index_of(""));
    assert_eq!(-1, LibraryRows::empty().index_of(&id(1)));
}

#[test]
fn on_phone_marks_exactly_the_files_given_and_leaves_the_rows_as_they_were() {
    let rows = bucket(&[seg(1, &[&e(1), &e(2), &e(3)])]).merge().rows;
    let marked = rows.with_on_phone(&[id(2), id(99)]);
    let on = |r: &LibraryRows| (1..=3).map(|n| r.on_phone(r.index_of(&id(n)) as u32)).collect::<Vec<_>>();
    assert_eq!(vec![false, true, false], on(&marked));
    assert_eq!(vec![false, false, false], on(&rows), "the first rows are not changed");
    let again = marked.with_on_phone(&[id(3)]);
    assert_eq!(vec![false, false, true], on(&again));
    assert_eq!(ids(&rows), ids(&again));
}

#[test]
fn the_columns_weigh_about_eighty_bytes_a_row() {
    let n = 20_000u32;
    let segs: BTreeMap<String, Vec<u8>> = (0..n / 256 + 1)
        .map(|s| {
            let es: Vec<Entry> = (s * 256..n.min((s + 1) * 256)).map(|i| e(i + 1).taken(1_000 + i64::from(i)).get()).collect();
            (name(s + 1), plain(s + 1, &es, &[], &[]))
        })
        .collect();
    let rows = Plains(segs).merge().rows;
    assert_eq!(n, rows.size());
    let per_row = rows.memory_bytes() / u64::from(n);
    assert!((70..=100).contains(&per_row), "about 80 bytes a row, not {per_row}");
}

#[test]
fn a_stop_ends_the_merge_before_the_next_segment() {
    let b = bucket(&[seg(1, &[&e(1)]), seg(2, &[&e(2)])]);
    let asked = AtomicUsize::new(0);
    let names = b.names();
    let r = build(&names, &|n| b.0.get(n).cloned(), 0, &HashSet::new(), Marks::None, &|| asked.fetch_add(1, Ordering::SeqCst) < 1);
    assert!(r.is_err());
    assert_eq!(2, asked.load(Ordering::SeqCst));
}

#[test]
fn an_unreadable_segment_counts_and_strays_add_to_the_segments() {
    let mut b = bucket(&[seg(1, &[&e(1)]), seg(3, &[&e(2)]), seg(3, &[&e(3)])]);
    b.0.insert(name(9), b"not a segment".to_vec());
    let names = vec![name(1), name(2), name(3), name(9), name(10)];
    let built = b.build(&names, 2, &HashSet::new(), Marks::None);
    assert_eq!(7, built.stats.segments);
    assert_eq!(2, built.stats.unreadable, "one not a segment, one not there");
    assert_eq!(1, built.stats.duplicate_seqs);
    assert_eq!(1, built.stats.gaps);
    assert_eq!(2, built.stats.strays);
    assert_eq!(3, built.rows.size());
}
