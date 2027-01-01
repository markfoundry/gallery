//! "Already on this phone" (Kotlin LocalMatchTest and PhoneCopiesTest, design 3.4) on a fake library: each tier, the
//! redacted view, the bracketed read, Trash and the cap. A name, a date or a size is never proof, and any doubt
//! restores the file rather than skipping it.

mod common;

use common::s5::{id_of, plain, sha};
use gcb_engine::entry::CloudEntry;
use gcb_engine::library::rows::PhonePlace;
use gcb_engine::ports::{BackupRecord, BackupSource, PhoneRow, PhoneSide, View};
use gcb_engine::restore::local_match::{Found, How, LocalMatch, PhoneCopies, CANDIDATES, TRIES};
use gcb_engine::testkit::s5::{Add, FakePhone};
use std::collections::HashMap;
use std::sync::{Arc, Mutex};

struct World {
    phone: Arc<FakePhone>,
    records: HashMap<String, BackupRecord>,
}

impl World {
    fn new() -> World {
        World { phone: Arc::new(FakePhone::new()), records: HashMap::new() }
    }

    fn matcher(&self) -> LocalMatch {
        LocalMatch::new(self.phone.clone(), self.records.clone(), id_of())
    }

    fn source_of(&self, row: &PhoneRow) -> BackupSource {
        self.phone.with(|p| p.sources()).into_iter().find(|s| s.media_id == row.media_id).unwrap()
    }

    fn reads(&self) -> Vec<(i64, View)> {
        self.phone.with(|p| p.reads.clone())
    }

    fn clear_reads(&self) {
        self.phone.with(|p| p.reads.clear());
    }
}

/// An object id no library file has.
fn other_id(n: u32) -> String {
    sha(format!("other {n}").as_bytes())
}

fn entry(id: &str, name: &str, size: u64, taken_ms: i64, sha256: Option<String>) -> CloudEntry {
    CloudEntry {
        id: id.to_owned(),
        name: name.to_owned(),
        folder: "DCIM/Camera/".to_owned(),
        mime: "image/jpeg".to_owned(),
        size,
        modified_ms: 1_600_000_000_000,
        taken_ms,
        width: 0,
        height: 0,
        private_folder: false,
        sha256,
        thumbnail: true,
        at_ms: 1_700_000_000_000,
        rebuilt: false,
    }
}

fn by_hash(size: u64, data: &[u8]) -> CloudEntry {
    entry(&other_id(1), "IMG_1.jpg", size, 1_690_000_000_000, Some(sha(data)))
}

fn here(folder: &str, how: How, new_row: Option<BackupSource>) -> Found {
    Found::Here { folder: folder.to_owned(), how, new_row }
}

fn rec(s: &BackupSource, id: &str) -> BackupRecord {
    BackupRecord { key: s.key.clone(), size_bytes: s.size_bytes, modified_ms: s.modified_ms, dest_path: format!("o/{id}"), at_ms: 1, sha256: None, copy_tag: None }
}

// ------------------------------------------------------------------------------------------------------------ tier A

#[test]
fn a_ledger_row_naming_the_object_finds_its_file_while_the_file_is_as_the_row_says() {
    let mut w = World::new();
    let row = w.phone.add(Add { modified_ms: 1_700_000_000_000, ..Add::new("IMG_1.jpg", &plain(500, 1)) });
    let s = w.source_of(&row);
    // A restored file: its key and time are not the ones the object's id was made of, only the ledger row ties them.
    let id = other_id(7);
    w.records.insert(s.key.clone(), rec(&s, &id));
    assert_eq!(w.matcher().find(&entry(&id, "IMG_1.jpg", 500, 0, None)), here("DCIM/Camera/", How::Ledger, None));
    assert!(w.reads().is_empty(), "the ledger tier reads no file");
    assert!(w.matcher().is_here_cheaply(&id));
    // The file was edited since: the row no longer says what the file is.
    w.phone.with(|p| p.edit(row.media_id, &plain(500, 2), 1_700_000_100_000));
    assert_eq!(w.matcher().find(&entry(&id, "IMG_1.jpg", 500, 0, None)), Found::NeedsDownload);
    assert!(!w.matcher().is_here_cheaply(&id));
}

// ------------------------------------------------------------------------------------------------------------ tier B

#[test]
fn the_id_a_backup_would_give_a_file_now_finds_it_and_asks_for_the_ledger_row_it_lacks() {
    let mut w = World::new();
    let row = w.phone.add(Add::new("IMG_2.jpg", &plain(400, 3)));
    let s = w.source_of(&row);
    let id = (id_of())(&s);
    assert_eq!(w.matcher().find(&entry(&id, "IMG_2.jpg", 400, 0, None)), here("DCIM/Camera/", How::Id, Some(s.clone())));
    assert!(w.reads().is_empty());
    // With its row in the ledger there is nothing to write.
    w.records.insert(s.key.clone(), rec(&s, &id));
    assert_eq!(w.matcher().find(&entry(&id, "IMG_2.jpg", 400, 0, None)), here("DCIM/Camera/", How::Ledger, None));
}

#[test]
fn two_files_that_share_a_folder_and_a_name_are_told_apart() {
    let w = World::new();
    let a = w.phone.add(Add { id: Some(11), ..Add::new("IMG_3.jpg", &plain(300, 4)) });
    let b = w.phone.add(Add { id: Some(12), ..Add::new("IMG_3.jpg", &plain(300, 5)) });
    let (sa, sb) = (w.source_of(&a), w.source_of(&b));
    assert_eq!(sa.key, "DCIM/Camera/IMG_3.jpg#11");
    assert_eq!(w.matcher().find(&entry(&(id_of())(&sb), "IMG_3.jpg", 300, 0, None)), here("DCIM/Camera/", How::Id, Some(sb)));
    // The id of the plain key is neither file's.
    let plain_key = (id_of())(&BackupSource { key: "DCIM/Camera/IMG_3.jpg".into(), ..sa });
    assert_eq!(w.matcher().find(&entry(&plain_key, "IMG_3.jpg", 300, 0, None)), Found::NeedsDownload);
}

#[test]
fn a_file_in_trash_is_never_found_by_the_cheap_tiers() {
    let w = World::new();
    let row = w.phone.add(Add { trashed: true, ..Add::new("IMG_4.jpg", &plain(200, 6)) });
    let as_if_live = BackupSource {
        key: "DCIM/Camera/IMG_4.jpg".into(),
        name: "IMG_4.jpg".into(),
        relative_path: "DCIM/Camera/".into(),
        size_bytes: 200,
        modified_ms: row.modified_ms,
        taken_ms: row.taken_ms,
        mime: "image/jpeg".into(),
        width: 0,
        height: 0,
        uri: String::new(),
        media_id: row.media_id,
        untyped: false,
    };
    let id = (id_of())(&as_if_live);
    assert!(!w.matcher().is_here_cheaply(&id));
    assert_eq!(w.matcher().find(&entry(&id, "IMG_4.jpg", 200, 0, None)), Found::NeedsDownload);
}

// ------------------------------------------------------------------------------------------------------------ tier C

#[test]
fn a_file_whose_bytes_hash_to_the_entrys_is_here_and_gets_the_ledger_row_it_lacks() {
    let mut w = World::new();
    let data = plain(1000, 7);
    let row = w.phone.add(Add { folder: "Pictures/".into(), modified_ms: 1_710_000_000_000, ..Add::new("Copy of holiday.jpg", &data) });
    w.phone.add(Add::new("IMG_9.jpg", &plain(1000, 8)));
    let s = w.source_of(&row);
    assert_eq!(w.matcher().find(&by_hash(1000, &data)), here("Pictures/", How::Content, Some(s.clone())));
    w.records.insert(s.key.clone(), rec(&s, &other_id(3)));
    assert_eq!(w.matcher().find(&by_hash(1000, &data)), here("Pictures/", How::Content, None), "a file the ledger has as it is now needs no row");
}

#[test]
fn the_same_folder_name_size_and_date_with_other_bytes_is_not_a_match() {
    let w = World::new();
    w.phone.add(Add { modified_ms: 1_700_000_000_000, taken_ms: 1_690_000_000_000, ..Add::new("IMG_1.jpg", &plain(800, 9)) });
    let e = entry(&other_id(1), "IMG_1.jpg", 800, 1_690_000_000_000, Some(sha(&plain(800, 10))));
    assert_eq!(w.matcher().find(&e), Found::NotHere);
    assert_eq!(w.matcher().place(&e, true), PhonePlace::NotFound);
}

#[test]
fn a_copy_backed_up_without_location_access_matches_the_redacted_view_and_earns_no_ledger_row() {
    let w = World::new();
    let redacted = plain(600, 12);
    w.phone.add(Add { redacted: Some(redacted.clone()), ..Add::new("IMG_5.jpg", &plain(600, 11)) });
    assert_eq!(w.matcher().find(&by_hash(600, &redacted)), here("DCIM/Camera/", How::Redacted, None));
    assert_eq!(w.reads().iter().map(|r| r.1).collect::<Vec<_>>(), vec![View::Original, View::Redacted], "the original first, the redacted view second");
}

#[test]
fn the_redacted_view_is_read_only_after_an_original_read_that_did_not_match() {
    let w = World::new();
    let redacted = plain(600, 14);
    let row = w.phone.add(Add { redacted: Some(redacted.clone()), ..Add::new("IMG_6.jpg", &plain(600, 13)) });
    w.phone.with(|p| p.unreadable.insert(row.media_id));
    assert_eq!(w.matcher().find(&by_hash(600, &redacted)), Found::NotHere);
    assert_eq!(w.reads(), vec![(row.media_id, View::Original)], "an original that could not be read is never stood in for by the redacted view");
    // An original that matched needs no second read.
    w.phone.with(|p| p.unreadable.clear());
    w.clear_reads();
    let data = plain(700, 15);
    w.phone.add(Add { redacted: Some(plain(700, 16)), ..Add::new("IMG_7.jpg", &data) });
    w.matcher().find(&by_hash(700, &data));
    assert_eq!(w.reads().iter().map(|r| r.1).collect::<Vec<_>>(), vec![View::Original]);
}

#[test]
fn an_original_match_beats_a_redacted_one_and_a_library_file_beats_one_in_trash() {
    let w = World::new();
    let data = plain(900, 17);
    w.phone.add(Add { redacted: Some(data.clone()), taken_ms: 1_690_000_000_000, ..Add::new("IMG_8.jpg", &plain(900, 18)) });
    let exact = w.phone.add(Add { folder: "Download/".into(), taken_ms: 1_000, ..Add::new("other.jpg", &data) });
    let e = entry(&other_id(1), "IMG_8.jpg", 900, 1_690_000_000_000, Some(sha(&data)));
    assert_eq!(w.matcher().find(&e), here("Download/", How::Content, Some(w.source_of(&exact))));
    w.phone.with(|p| {
        p.items.clear();
        p.reads.clear();
    });
    w.phone.add(Add { trashed: true, ..Add::new("IMG_8.jpg", &data) });
    let live = w.phone.add(Add { redacted: Some(data.clone()), ..Add::new("kept.jpg", &plain(900, 19)) });
    assert_eq!(w.matcher().find(&e), here("DCIM/Camera/", How::Redacted, None));
    assert_eq!(w.reads()[0].0, live.media_id);
}

// ------------------------------------------------------------------------------------------------------------ bracketed reads

#[test]
fn a_row_that_changes_while_it_is_read_is_read_again_and_one_that_keeps_changing_is_not_a_match() {
    let w = World::new();
    let data = plain(500, 20);
    let row = w.phone.add(Add::new("IMG_1.jpg", &data));
    let mut changes = 1;
    w.phone.with(|p| {
        p.during_read = Some(Box::new(move |items, id, _| {
            if changes > 0 {
                changes -= 1;
                items.get_mut(&id).unwrap().row.generation += 1;
            }
        }))
    });
    let found = w.matcher().find(&by_hash(500, &data));
    assert_eq!(found, here("DCIM/Camera/", How::Content, Some(w.source_of(&row))));
    assert_eq!(w.reads().len(), 2, "read once more after the change");
    w.clear_reads();
    w.phone.with(|p| p.during_read = Some(Box::new(|items, id, _| items.get_mut(&id).unwrap().row.generation += 1)));
    assert_eq!(w.matcher().find(&by_hash(500, &data)), Found::NotHere);
    assert_eq!(w.reads().iter().filter(|r| r.1 == View::Original).count(), TRIES, "tried three times, then left as not a match");
}

#[test]
fn bytes_written_during_the_read_never_count_even_when_they_hash_to_the_entry() {
    let w = World::new();
    let wanted = plain(500, 21);
    let row = w.phone.add(Add::new("IMG_1.jpg", &plain(500, 22)));
    // Another app writes the wanted bytes into the file while it is read: the row moves on, so what was read goes.
    let w2 = wanted.clone();
    w.phone.with(|p| {
        p.during_read = Some(Box::new(move |items, id, _| {
            let it = items.get_mut(&id).unwrap();
            if it.bytes != w2 {
                it.bytes = w2.clone();
                it.row.generation += 1;
            }
        }))
    });
    // The second read sees the row as it stays: that one is a real match of the file as it is now.
    assert_eq!(w.matcher().find(&by_hash(500, &wanted)), here("DCIM/Camera/", How::Content, Some(w.source_of(&row))));
    assert_eq!(w.reads().len(), 2);
}

#[test]
fn a_row_that_goes_or_is_short_during_the_read_is_not_a_match() {
    let w = World::new();
    let data = plain(500, 23);
    w.phone.add(Add::new("IMG_1.jpg", &data));
    w.phone.with(|p| {
        p.during_read = Some(Box::new(|items, id, _| {
            items.remove(&id);
        }))
    });
    assert_eq!(w.matcher().find(&by_hash(500, &data)), Found::NotHere);
    w.phone.with(|p| p.during_read = None);
    let cut = w.phone.add(Add::new("IMG_2.jpg", &data));
    // The row says 500 bytes and the read gives fewer: a file being written.
    w.phone.with(|p| p.items.get_mut(&cut.media_id).unwrap().bytes.truncate(499));
    assert_eq!(w.matcher().find(&by_hash(500, &data[..499])), Found::NotHere);
}

#[test]
fn each_row_is_read_once_a_restore_while_it_stays_as_it_was() {
    let w = World::new();
    let data = plain(500, 24);
    w.phone.add(Add::new("a.jpg", &plain(500, 25)));
    w.phone.add(Add::new("b.jpg", &plain(500, 26)));
    let mut m = w.matcher();
    m.find(&entry(&other_id(1), "IMG_1.jpg", 500, 0, Some(sha(&data))));
    m.find(&entry(&other_id(2), "IMG_1.jpg", 500, 0, Some(sha(&data))));
    let originals: Vec<(i64, View)> = w.reads().into_iter().filter(|r| r.1 == View::Original).collect();
    assert_eq!(originals.len(), 2, "two rows, each read as the original once");
    assert_ne!(originals[0], originals[1]);
}

// ------------------------------------------------------------------------------------------------------------ Trash, the cap, tier D

#[test]
fn a_match_only_in_trash_is_left_out_and_counted_not_restored_nor_recorded() {
    let w = World::new();
    let data = plain(500, 27);
    w.phone.add(Add { trashed: true, ..Add::new(".trashed-1800000000-IMG_1.jpg", &data) });
    assert_eq!(w.matcher().find(&by_hash(500, &data)), Found::InTrash);
    assert_eq!(w.matcher().place(&by_hash(500, &data), true), PhonePlace::InTrash);
}

#[test]
fn at_most_eight_rows_of_the_size_are_read_and_a_match_past_them_is_restored() {
    let w = World::new();
    let data = plain(500, 28);
    // Nine rows of the size, none of the entry's name: the newest come first, so the oldest one, the real copy, is ninth.
    let real = w.phone.add(Add { id: Some(1), ..Add::new("copy.jpg", &data) });
    for i in 2..=9 {
        w.phone.add(Add { id: Some(i), ..Add::new(&format!("other_{i}.jpg"), &plain(500, 100 + i as u32)) });
    }
    assert_eq!(w.matcher().find(&by_hash(500, &data)), Found::NotHere);
    assert_eq!(w.reads().iter().filter(|r| r.1 == View::Original).count(), CANDIDATES);
    assert!(!w.reads().iter().any(|r| r.0 == real.media_id));
    // The same row under the entry's name is read first, and found.
    w.clear_reads();
    w.phone.with(|p| p.items.remove(&1));
    w.phone.add(Add { id: Some(1), ..Add::new("IMG_1.jpg", &data) });
    assert!(matches!(w.matcher().find(&by_hash(500, &data)), Found::Here { .. }));
    assert_eq!(w.reads()[0].0, 1);
}

#[test]
fn an_entry_with_no_hash_is_downloaded_then_compared_as_tier_c() {
    let w = World::new();
    let data = plain(500, 29);
    let row = w.phone.add(Add::new("IMG_1.jpg", &data));
    let e = entry(&other_id(1), "IMG_1.jpg", 500, 1_690_000_000_000, None);
    let mut m = w.matcher();
    assert_eq!(m.find(&e), Found::NeedsDownload);
    assert!(w.reads().is_empty(), "nothing is read before the download");
    assert_eq!(m.match_downloaded(&e, &sha(&data)), here("DCIM/Camera/", How::Content, Some(w.source_of(&row))));
    assert_eq!(m.match_downloaded(&e, &sha(&plain(500, 30))), Found::NotHere);
    w.phone.with(|p| p.items.get_mut(&row.media_id).unwrap().row.trashed = true);
    assert_eq!(w.matcher().match_downloaded(&e, &sha(&data)), Found::InTrash);
    assert_eq!(w.matcher().place(&e, true), PhonePlace::NotChecked);
}

#[test]
fn a_phone_that_cannot_tell_skips_nothing_and_restores_nothing() {
    let w = World::new();
    let data = plain(500, 31);
    w.phone.add(Add::new("IMG_1.jpg", &data));
    let e = by_hash(500, &data);
    w.phone.with(|p| p.everything = false);
    assert_eq!(w.matcher().find(&e), Found::CannotTell, "partial photo access");
    w.phone.with(|p| {
        p.everything = true;
        p.originals = false;
    });
    assert_eq!(w.matcher().find(&e), Found::CannotTell, "location access off");
    assert_eq!(w.matcher().match_downloaded(&e, &sha(&data)), Found::CannotTell);
    w.phone.with(|p| {
        p.originals = true;
        p.location_lost_on_read = true;
    });
    assert_eq!(w.matcher().find(&e), Found::CannotTell, "location access taken back during the read: never a redacted read instead");
    assert!(w.reads().iter().all(|r| r.1 != View::Redacted));
    w.phone.with(|p| {
        p.location_lost_on_read = false;
        p.size_query_fails = true;
    });
    assert_eq!(w.matcher().find(&e), Found::CannotTell, "MediaStore did not answer");
    w.phone.with(|p| {
        p.size_query_fails = false;
        p.library_fails = true;
    });
    assert_eq!(w.matcher().find(&e), Found::CannotTell);
    assert!(!w.matcher().is_here_cheaply(&e.id));
    assert_eq!(w.matcher().place(&e, false), PhonePlace::NotChecked);
}

#[test]
fn place_says_where_and_how_far_it_looked() {
    let w = World::new();
    let data = plain(500, 32);
    let row = w.phone.add(Add { folder: "DCIM/Trip/".into(), ..Add::new("IMG_1.jpg", &data) });
    let s = w.source_of(&row);
    assert_eq!(w.matcher().place(&entry(&(id_of())(&s), "IMG_1.jpg", 500, 0, None), false), PhonePlace::Here { folder: "DCIM/Trip/".into() });
    let e = by_hash(500, &data);
    assert_eq!(w.matcher().place(&e, false), PhonePlace::NotChecked);
    assert!(w.reads().is_empty());
    assert_eq!(w.matcher().place(&e, true), PhonePlace::Here { folder: "DCIM/Trip/".into() });
    assert_eq!(w.matcher().place(&by_hash(500, &plain(500, 33)), true), PhonePlace::NotFound);
}

// ------------------------------------------------------------------------------------------------------------ PhoneCopies

fn copies(w: &World) -> (PhoneCopies, Arc<Mutex<u32>>) {
    let reads = Arc::new(Mutex::new(0));
    let r = reads.clone();
    let records = w.records.clone();
    let c = PhoneCopies::new(
        w.phone.clone(),
        Arc::new(move || {
            *r.lock().unwrap() += 1;
            records.clone()
        }),
        id_of(),
    );
    (c, reads)
}

#[test]
fn the_phones_own_copy_is_the_very_file_by_the_ledger_or_the_id_and_checked_now() {
    let mut w = World::new();
    let restored = w.phone.add(Add { modified_ms: 1_700_000_000_000, ..Add::new("IMG_1.jpg", &plain(500, 1)) });
    let rs = w.source_of(&restored);
    let id = other_id(7);
    w.records.insert(rs.key.clone(), rec(&rs, &id));
    let backed = w.phone.add(Add::new("IMG_2.jpg", &plain(400, 2)));
    let bs = w.source_of(&backed);
    let (c, reads) = copies(&w);
    assert_eq!(c.uri_of(&id), Some(rs.uri.clone()), "tier A: the ledger row names it");
    assert_eq!(c.uri_of(&(id_of())(&bs)), Some(bs.uri.clone()), "tier B: the id a backup gives it now");
    assert_eq!(c.uri_of(&other_id(9)), None);
    assert_eq!(*reads.lock().unwrap(), 1, "the ledger is read once, at the first look");
    // Edited since, or put in Trash: not the object any more, though the look of the library still names it.
    w.phone.with(|p| p.edit(restored.media_id, &plain(500, 3), 1_700_000_100_000));
    assert_eq!(c.uri_of(&id), None);
    w.phone.with(|p| p.items.get_mut(&backed.media_id).unwrap().row.trashed = true);
    assert_eq!(c.uri_of(&(id_of())(&bs)), None);
    // The same tiers as the cheap marks.
    let (fresh, _) = copies(&w);
    let mut m = w.matcher();
    for probe in [id.clone(), (id_of())(&bs), other_id(9)] {
        assert_eq!(fresh.source_of(&probe).is_some(), m.is_here_cheaply(&probe), "{probe}");
    }
}

#[test]
fn a_phone_that_cannot_be_asked_has_nothing_on_it_and_is_asked_again_at_the_next_look() {
    let w = World::new();
    let row = w.phone.add(Add::new("IMG_2.jpg", &plain(400, 2)));
    let s = w.source_of(&row);
    let (c, _) = copies(&w);
    w.phone.with(|p| p.library_fails = true);
    assert_eq!(c.uri_of(&(id_of())(&s)), None);
    w.phone.with(|p| p.library_fails = false);
    assert_eq!(c.uri_of(&(id_of())(&s)), Some(s.uri.clone()));
    assert!(w.phone.library().is_ok());
}
