//! The port contracts the restore relies on (review B R5, R6), held by the test fakes every other test runs over:
//! `PhoneSide::delete` removes only a hidden row of this app, never a shown one (Android's `AndroidRestorePhone.delete`), so
//! Clear keeps the files a restore showed; `Store::replace` leaves the whole new bytes and `delete` of a missing name is fine.

mod common;

use common::s5::{entry, id, plain};
use gcb_engine::ports::{PhoneSide, RowState, Store};
use gcb_engine::restore::job::forget_queue;
use gcb_engine::restore::queue::{QueueData, QueuedItem, RestoreQueueFile, Step, FILE_NAME};
use gcb_engine::testkit::s5::FakePhone;
use gcb_engine::testkit::MemStore;
use std::sync::Arc;

#[test]
fn the_phone_deletes_a_hidden_row_of_its_own_and_refuses_a_shown_one_which_stays() {
    let phone = FakePhone::new();
    let bytes = plain(300, 1);
    let e = entry(&id(1), "IMG_1.jpg", "DCIM/Camera/", &bytes, 1, true);
    let hidden = phone.create(e.clone()).unwrap();
    phone.delete(hidden.clone()).unwrap();
    assert_eq!(phone.look(hidden.clone()).unwrap(), RowState::Gone);
    phone.delete(hidden).unwrap();
    let shown = phone.create(e).unwrap();
    assert!(phone.open_pending(shown.clone()).unwrap());
    phone.write_at(shown.clone(), 0, bytes.clone()).unwrap();
    phone.sync(shown.clone()).unwrap();
    phone.close_pending(shown.clone());
    phone.publish(shown.clone()).unwrap();
    assert!(phone.delete(shown.clone()).is_err(), "a shown row is refused");
    assert!(matches!(phone.look(shown).unwrap(), RowState::Published { .. }), "and it stays");
    assert_eq!(phone.with(|p| p.copies_of(&bytes)).len(), 1);
}

#[test]
fn clear_forgets_the_queue_and_its_hidden_rows_but_never_a_file_the_restore_showed() {
    let keep = Arc::new(MemStore::new());
    let phone = Arc::new(FakePhone::new());
    let (a, b) = (plain(300, 1), plain(400, 2));
    let shown = phone.create(entry(&id(1), "IMG_1.jpg", "DCIM/Camera/", &a, 1, true)).unwrap();
    phone.open_pending(shown.clone()).unwrap();
    phone.write_at(shown.clone(), 0, a.clone()).unwrap();
    phone.sync(shown.clone()).unwrap();
    phone.close_pending(shown.clone());
    phone.publish(shown.clone()).unwrap();
    let hidden = phone.create(entry(&id(2), "IMG_2.jpg", "DCIM/Camera/", &b, 1, true)).unwrap();
    let q = RestoreQueueFile::new(keep.clone(), Some("a".repeat(32)));
    let data = q.begin(&[(id(1), 300), (id(2), 400)], false).unwrap().unwrap();
    let items = vec![
        QueuedItem { step: Step::Restored, uri: Some(shown.clone()), done: 300, ..data.items[0].clone() },
        QueuedItem { step: Step::Writing, uri: Some(hidden.clone()), ..data.items[1].clone() },
    ];
    q.save(&QueueData { items, ..data }).unwrap();
    forget_queue(keep.clone(), phone.as_ref()).unwrap();
    assert!(keep.get(FILE_NAME).is_none(), "the queue is forgotten");
    assert_eq!(phone.look(hidden).unwrap(), RowState::Gone, "its hidden row went");
    assert_eq!(phone.with(|p| p.copies_of(&a)).len(), 1, "the restored file stays on the phone");
}

#[test]
fn the_kept_folder_replaces_whole_and_a_delete_of_nothing_is_fine() {
    let keep = MemStore::new();
    keep.replace("f".to_owned(), vec![1; 10]).unwrap();
    keep.replace("f".to_owned(), vec![2; 3]).unwrap();
    assert_eq!(keep.read("f".to_owned()).unwrap(), Some(vec![2; 3]), "the new bytes whole, nothing of the old");
    keep.delete("f".to_owned()).unwrap();
    keep.delete("f".to_owned()).unwrap();
    assert_eq!(keep.read("f".to_owned()).unwrap(), None);
}

#[test]
fn a_header_printed_for_debugging_shows_its_name_never_its_value() {
    let value: String = std::iter::repeat_n('q', 9).collect();
    let shown = format!("{:?}", gcb_engine::ports::Header::new("x-owner", &value));
    assert!(shown.contains("x-owner") && shown.contains("value_bytes: 9"), "{shown}");
    assert!(!shown.contains(&value), "the value is never printed");
}
