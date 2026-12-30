//! The library's "already on this phone" over a session (Kotlin `LibraryCaches.Parts.match`, review B R2/L5): the marks say
//! here for a file the ledger has a row for (tier A) and for one whose id under the session's key is an object's (tier B),
//! with no read; Info's place finds a copy by its bytes too (tier C); a closed session's ids match nothing.

mod common;

use common::s5::{entry, plain, sha};
use gcb_engine::library::rows::PhonePlace;
use gcb_engine::library::visit::LibraryHost;
use gcb_engine::ports::{BackupRecord, Clock, Ledger, Link, LinkSource, NoLog};
use gcb_engine::restore::marks::{phone_marks, session_phone};
use gcb_engine::testkit::s4::LibRig;
use gcb_engine::testkit::s5::{Add, FakePhone, MemLedger};
use gcb_engine::testkit::ManualClock;
use std::sync::Arc;

struct Wifi;

impl LinkSource for Wifi {
    fn link(&self) -> Link {
        Link::Unmetered
    }
}

#[test]
fn the_marks_of_a_session_say_here_by_the_ledger_and_by_the_id_and_info_finds_a_copy_by_its_bytes() {
    let rig = LibRig::new();
    let reader = rig.reader();
    let phone = Arc::new(FakePhone::new());
    let ledger = Arc::new(MemLedger::default());
    let host = LibraryHost { link: Arc::new(Wifi), phone: phone.clone(), ledger: ledger.clone(), saved_cap: 0, private_folder: gcb_engine::library::rows::Marks::None };
    let keys = gcb_core::keys::CloudKeys::new(&rig.master);
    let id_now = |s: &gcb_engine::ports::BackupSource| gcb_core::to_hex(&keys.id(&s.key, s.size_bytes, s.modified_ms).unwrap());

    // Tier A: a row the ledger says another object holds (a duplicate of another phone's file).
    let a = phone.add(Add::new("IMG_1.jpg", &plain(600, 1)));
    let sa = phone.with(|p| p.sources()).into_iter().find(|s| s.media_id == a.media_id).unwrap();
    let held = sha(b"another phone's object");
    ledger.record(reader.target_id.clone(), BackupRecord { key: sa.key.clone(), size_bytes: sa.size_bytes, modified_ms: sa.modified_ms, dest_path: format!("o/{held}"), at_ms: 1 }).unwrap();
    // Tier B: a file whose id under this session's key is the object's.
    let b = phone.add(Add { folder: "Pictures/".to_owned(), ..Add::new("IMG_2.jpg", &plain(700, 2)) });
    let sb = phone.with(|p| p.sources()).into_iter().find(|s| s.media_id == b.media_id).unwrap();
    // Tier C only: the bytes are here, under another name and time.
    let bytes = plain(800, 3);
    phone.add(Add { folder: "Download/".to_owned(), modified_ms: 1_760_000_000_000, ..Add::new("copy.jpg", &bytes) });
    let far = entry(&sha(b"an object of these bytes"), "IMG_3.jpg", "DCIM/Camera/", &bytes, 1_690_000_000_000, true);

    let clock = Arc::new(ManualClock::new(1_800_000_000_000));
    let look = session_phone(&host, clock.clone() as Arc<dyn Clock>, Arc::new(NoLog), &reader);
    let marks = phone_marks(&look).expect("the phone can be read");
    phone.with(|p| p.reads.clear());
    assert!(marks.is_here_cheaply(&held), "tier A, the ledger");
    assert!(marks.is_here_cheaply(&id_now(&sb)), "tier B, the id a backup gives the file now");
    assert!(!marks.is_here_cheaply(&far.id), "the marks read no file");
    assert!(phone.with(|p| p.reads.is_empty()), "the cheap tiers read no file");
    assert_eq!(marks.place(&far), PhonePlace::Here { folder: "Download/".to_owned() }, "Info finds the copy by its bytes");
    // A closed session's ids match nothing (its key is gone): only the ledger still answers for a new look.
    reader.close();
    clock.set(1_800_000_000_000 + 60_000);
    let after = phone_marks(&session_phone(&host, clock as Arc<dyn Clock>, Arc::new(NoLog), &reader)).unwrap();
    assert!(!after.is_here_cheaply(&id_now(&sb)));
    assert!(after.is_here_cheaply(&held));
}

#[test]
fn a_phone_that_cannot_be_read_gives_no_marks_rather_than_none_here() {
    let rig = LibRig::new();
    let reader = rig.reader();
    let phone = Arc::new(FakePhone::new());
    phone.with(|p| p.library_fails = true);
    let host = LibraryHost { link: Arc::new(Wifi), phone, ledger: Arc::new(MemLedger::default()), saved_cap: 0, private_folder: gcb_engine::library::rows::Marks::None };
    let look = session_phone(&host, Arc::new(ManualClock::new(1)), Arc::new(NoLog), &reader);
    assert!(phone_marks(&look).is_none(), "unknown, not 'not on this phone'");
}
