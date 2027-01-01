//! The restore engine (Kotlin RestoreEngineTest, design 3.5) over a fake bucket of chunks and a fake phone that keeps
//! every hidden row, every write and every publish: a file is shown only once it passed every check, a failure leaves
//! nothing behind, a kill at any step resumes to one file and one ledger row, and nothing is written to the bucket.

mod common;

use common::s5::{plain, sha, Env, C, TARGET};
use gcb_engine::error::{CloudWhy, OpenWhy, RestoreStatus};
use gcb_engine::restore::queue::RestoreWhy;
use gcb_engine::ports::{BackupRecord, PhoneSide, PortError, Store, StoreEntry};
use gcb_engine::restore::engine::{date_of, LedgerOf, LedgerSide, ListError, ReadFailure, RepoCheck, RestoreStop, Running, RESERVE_BYTES};
use gcb_engine::restore::job::RestoreState;
use gcb_engine::restore::queue::{QueueData, RestoreQueueFile, Shown, Step, FILE_NAME};
use gcb_engine::testkit::s5::Add;
use gcb_engine::testkit::MemStore;
use std::collections::HashMap;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

fn stop_at_sync(env: &Env, nth: usize, stop: RestoreStop) {
    let s = env.stop.clone();
    let mut syncs = 0;
    env.phone.with(|p| {
        p.on_event = Some(Box::new(move |what| {
            if what == "sync" {
                syncs += 1;
                // nth 0: every sync.
                if nth == 0 || syncs == nth {
                    s.set(Some(stop));
                }
            }
            false
        }))
    });
}

fn quiet(env: &Env) {
    env.phone.with(|p| p.on_event = None);
    env.stop.set(None);
}

fn failed(list: &[(RestoreWhy, u32)]) -> HashMap<RestoreWhy, u32> {
    list.iter().copied().collect()
}

// ------------------------------------------------------------------------------------------------------------ the path

#[test]
fn each_file_is_written_hidden_and_shown_only_once_every_chunk_and_its_hash_passed() {
    let mut env = Env::new();
    let a = env.put(1, plain(2 * C + 500, 1));
    let b = env.put_as(2, plain(300, 2), "VID_2.mp4", "Movies/", true);
    env.begin(&[&a, &b], false);
    let end = env.run();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(end.restored, 2);
    assert_eq!(end.bytes_done, a.size + b.size);
    let states = env.states.0.lock().unwrap().clone();
    assert!(states.len() > 4 && states.windows(2).all(|w| w[1].bytes_done >= w[0].bytes_done), "the card is told as it goes");
    for e in [&a, &b] {
        let row = env.phone.with(|p| p.copies_of(&env.plains[&e.id])).pop().unwrap();
        assert_eq!(row.relative_path, e.folder);
        assert_eq!(row.name, e.name);
        assert_eq!(row.taken_ms, e.taken_ms, "DATE_TAKEN is the entry's");
        // The ledger row points the new file, as a backup keys it, at the object already in the bucket.
        let s = env.phone.with(|p| p.sources()).into_iter().find(|s| s.media_id == row.media_id).unwrap();
        let r = env.rows_for(e);
        assert_eq!(r.len(), 1);
        assert_eq!(r[0], BackupRecord { key: s.key, size_bytes: s.size_bytes, modified_ms: s.modified_ms, dest_path: format!("o/{}", e.id), at_ms: r[0].at_ms, sha256: None, copy_tag: None });
    }
    assert!(env.phone.with(|p| p.pending.is_empty()), "no hidden row is left");
    // Hidden before a byte is written, shown only after the last one is synced.
    let events = env.phone.with(|p| p.events.clone());
    let first: Vec<&String> = events.iter().take_while(|e| *e != "publish").collect();
    assert_eq!(first[0], "create");
    assert_eq!(first.iter().filter(|e| **e == "write").count(), 3);
    assert_eq!(&first[first.len() - 2..], &["sync", "date"], "the last sync, then the file's own date");
    assert!(env.shown_only(&[&a, &b]));
    assert_eq!(env.bucket.window_starts(&a.id), vec![0, 1, 2], "one read a window");
}

#[test]
fn the_queue_keeps_ids_steps_and_counts_but_no_name_and_goes_on_where_it_stopped() {
    let mut env = Env::new();
    let a = env.put_as(1, plain(3 * C + 7, 3), "Holiday.jpg", "DCIM/Trip/", true);
    env.begin(&[&a], false);
    // The user's Stop at the second sync, and the queue's log as it is then.
    let steps = Arc::new(Mutex::new(String::new()));
    let (stop, keep, log) = (env.stop.clone(), env.keep.clone(), steps.clone());
    let mut syncs = 0;
    env.phone.with(|p| {
        p.on_event = Some(Box::new(move |what| {
            if what == "sync" {
                syncs += 1;
                if syncs == 2 {
                    stop.set(Some(RestoreStop::User));
                    *log.lock().unwrap() = String::from_utf8(keep.get("cloud-restore.json.log").unwrap_or_default()).unwrap();
                }
            }
            false
        }))
    });
    let stopped = env.run();
    assert_eq!(stopped.status, RestoreStatus::Stopped);
    assert_eq!(stopped.bytes_done, 2 * C);
    assert!(steps.lock().unwrap().lines().count() >= 2, "a first line and the first synced count");
    // The steps of the run were lines in the queue's log until the run's end folded them into the file.
    let text = String::from_utf8(env.keep.get(FILE_NAME).unwrap()).unwrap() + &steps.lock().unwrap();
    for word in ["Holiday", "Trip", "DCIM", "jpg", "image/"] {
        assert!(!text.contains(word), "{word}");
    }
    assert_eq!(env.phone.with(|p| p.pending.values().next().unwrap().synced) as u64, 2 * C, "the hidden row is kept with what was synced");
    quiet(&env);
    let end = env.again();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(env.bucket.window_starts(&a.id), vec![0, 1, 2, 3], "the second run fetched only what was not synced");
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&a.id]).len()), 1);
    assert!(env.shown_only(&[&a]));
}

// ------------------------------------------------------------------------------------------------ already on this phone

#[test]
fn what_is_on_the_phone_or_in_its_trash_is_left_out_and_a_file_with_no_hash_is_compared_before_it_is_shown() {
    let mut env = Env::new();
    let here = env.put(1, plain(500, 1));
    env.phone.add(Add { folder: "Download/".into(), ..Add::new("copy.jpg", &env.plains[&here.id]) });
    let trash = env.put(2, plain(600, 2));
    env.phone.add(Add { trashed: true, ..Add::new(".trashed-1800000000-IMG_2.jpg", &env.plains[&trash.id]) });
    let no_hash = env.put_as(3, plain(C + 5, 3), "IMG_3.jpg", "DCIM/Camera/", false);
    env.phone.add(Add { folder: "Pictures/".into(), ..Add::new("saved.jpg", &env.plains[&no_hash.id]) });
    let fresh = env.put_as(4, plain(700, 4), "IMG_4.jpg", "DCIM/Camera/", false);
    env.begin(&[&here, &trash, &no_hash, &fresh], false);
    let end = env.run();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(end.restored, 1);
    assert_eq!(end.already_here, 2);
    assert_eq!(end.in_trash, 1);
    assert_eq!(env.phone.with(|p| p.events.iter().filter(|e| *e == "create").count()), 2, "only the two with no hash were fetched");
    assert!(env.shown_only(&[&fresh]), "the one found after its download was never shown");
    assert!(env.phone.with(|p| p.pending.is_empty()));
    // The files that are the objects' bytes get the ledger rows they lacked; one in Trash gets none.
    assert_eq!(env.rows_for(&here).iter().map(|r| r.key.clone()).collect::<Vec<_>>(), vec!["Download/copy.jpg"]);
    assert_eq!(env.rows_for(&no_hash).iter().map(|r| r.key.clone()).collect::<Vec<_>>(), vec!["Pictures/saved.jpg"]);
    assert!(env.rows_for(&trash).is_empty());
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&here.id]).len()), 1);
}

#[test]
fn two_entries_of_the_same_bytes_are_restored_once() {
    let mut env = Env::new();
    let bytes = plain(900, 5);
    let a = env.put(1, bytes.clone());
    let b = env.put_as(2, bytes.clone(), "IMG_1 copy.jpg", "Pictures/", true);
    env.begin(&[&a, &b], false);
    let end = env.run();
    assert_eq!(end.restored, 1);
    assert_eq!(end.already_here, 1);
    assert_eq!(env.phone.with(|p| p.copies_of(&bytes).len()), 1);
    assert_eq!(env.phone.with(|p| p.publishes.len()), 1);
}

// ------------------------------------------------------------------------------------------------ the file's own date

#[test]
fn each_file_gets_its_own_date_on_the_hidden_file_just_before_it_is_shown() {
    let mut env = Env::new();
    let a = env.put(1, plain(2 * C + 5, 1));
    let mut no_taken = env.put(2, plain(400, 2));
    no_taken.taken_ms = 0;
    let mut none = env.put(3, plain(300, 3));
    none.taken_ms = 0;
    none.modified_ms = 0;
    for e in [&no_taken, &none] {
        env.list.entries.lock().unwrap().insert(e.id.clone(), e.clone());
    }
    env.begin(&[&a, &no_taken, &none], false);
    let end = env.run();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(end.restored, 3);
    assert_eq!(end.dates_not_kept, 0);
    // The date it was taken, else when it was last changed; nothing is asked for a file the list gives neither.
    let dates = env.phone.with(|p| p.dates.clone());
    assert_eq!(dates.iter().map(|d| d.1).collect::<Vec<_>>(), vec![a.taken_ms, no_taken.modified_ms]);
    let row = env.phone.with(|p| p.copies_of(&env.plains[&a.id])).pop().unwrap();
    assert_eq!(row.modified_ms, a.taken_ms / 1000 * 1000);
    assert_eq!(env.rows_for(&a)[0].modified_ms, row.modified_ms, "the ledger row says the same, so a backup uploads nothing");
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&no_taken.id]))[0].modified_ms, no_taken.modified_ms);
    let now = env.phone.with(|p| p.now_ms);
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&none.id]))[0].modified_ms, now, "no date to keep: the phone's own time");
    assert_eq!(date_of(&a), 1_690_000_000_001);
}

#[test]
fn a_phone_that_will_not_set_the_date_restores_the_file_all_the_same_and_counts_it() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    let b = env.put(2, plain(C + 600, 2));
    env.phone.with(|p| p.date_refused = true);
    env.begin(&[&a, &b], false);
    let end = env.run();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(end.restored, 2);
    assert!(end.failed.is_empty(), "never a failure");
    assert_eq!(end.dates_not_kept, 2);
    assert_eq!(env.queue().load().unwrap().state().dates_not_kept, 2, "the count is in the saved queue");
    let now = env.phone.with(|p| p.now_ms);
    for e in [&a, &b] {
        let r = env.phone.with(|p| p.copies_of(&env.plains[&e.id])).pop().unwrap();
        assert_eq!(r.modified_ms, now, "today's time");
        assert_eq!(env.rows_for(e)[0].modified_ms, r.modified_ms, "and the ledger row says it");
    }
}

#[test]
fn a_date_kept_on_a_resume_clears_the_count_of_the_try_before() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    env.phone.with(|p| {
        p.date_refused = true;
        p.on_event = Some(Box::new(|what| what == "publish"));
    });
    env.begin(&[&a], false);
    assert!(catch_unwind(AssertUnwindSafe(|| env.run())).is_err(), "the process was to die");
    assert!(env.queue().load().unwrap().items[0].date_lost);
    env.phone.with(|p| {
        p.on_event = None;
        p.date_refused = false;
    });
    let end = env.run();
    assert_eq!(end.restored, 1);
    assert_eq!(end.dates_not_kept, 0);
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&a.id]))[0].modified_ms, a.taken_ms / 1000 * 1000);
}

#[test]
fn a_file_shown_with_another_size_is_never_deleted_and_gets_no_ledger_row() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    env.phone.with(|p| p.shown_size_off = 1);
    env.begin(&[&a], false);
    let end = env.run();
    assert_eq!(end.failed, failed(&[(RestoreWhy::NotWritten, 1)]));
    assert!(!env.phone.with(|p| p.events.contains(&"delete".to_owned())), "a shown file is never asked to be deleted");
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&a.id]).len()), 1, "it stays on the phone");
    assert!(env.rows_for(&a).is_empty(), "nothing says it is backed up");
    assert!(env.queue().load().unwrap().orphans.is_empty());
}

// ------------------------------------------------------------------------------------------------ every reason

#[test]
fn a_damaged_or_missing_object_fails_alone_and_leaves_nothing_behind() {
    let mut env = Env::new();
    let ok = env.put(1, plain(2 * C + 10, 1));
    let tampered = env.put(2, plain(2 * C + 10, 2));
    env.bucket.with(|b| b.damaged.insert((tampered.id.clone(), 1)));
    let mut other_bytes = env.put(3, plain(500, 3));
    other_bytes.sha256 = Some(sha(&plain(500, 99)));
    env.list.entries.lock().unwrap().insert(other_bytes.id.clone(), other_bytes.clone());
    let short = env.put(4, plain(C + 100, 4));
    env.bucket.with(|b| {
        b.objects.get_mut(&short.id).unwrap().truncate((C + 50) as usize);
        b.block_size.insert(short.id.clone(), short.size);
    });
    let gone = env.put(5, plain(400, 5));
    env.bucket.with(|b| b.objects.remove(&gone.id));
    let unlisted = env.put(6, plain(400, 6));
    env.list.entries.lock().unwrap().remove(&unlisted.id);
    env.begin(&[&ok, &tampered, &other_bytes, &short, &gone, &unlisted], false);
    let end = env.run();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(end.restored, 1);
    assert_eq!(end.failed, failed(&[(RestoreWhy::Damaged, 3), (RestoreWhy::Missing, 2)]));
    assert_eq!(end.failed_ids, [&tampered, &other_bytes, &short, &gone, &unlisted].iter().map(|e| e.id.clone()).collect::<Vec<_>>());
    assert!(env.shown_only(&[&ok]), "only the good file was ever shown");
    assert_eq!(env.phone.with(|p| p.publishes.len()), 1);
    assert!(env.phone.with(|p| p.pending.is_empty()));
    assert_eq!(env.ledger.rows_of(TARGET).len(), 1, "a failed file gets no ledger row");
}

#[test]
fn a_file_the_phone_does_not_take_is_not_written_and_its_hidden_row_goes() {
    let mut env = Env::new();
    let a = env.put(1, plain(2 * C, 1));
    env.phone.with(|p| p.create_fails = true);
    env.begin(&[&a], false);
    assert_eq!(env.run().failed, failed(&[(RestoreWhy::NotWritten, 1)]));
    env.phone.with(|p| {
        p.create_fails = false;
        p.write_fails_at = Some(C + 1);
    });
    env.queue().retry_failed().unwrap();
    assert_eq!(env.run().failed, failed(&[(RestoreWhy::NotWritten, 1)]));
    assert!(env.phone.with(|p| p.pending.is_empty()));
    env.phone.with(|p| {
        p.write_fails_at = None;
        p.publish_fails = true;
    });
    env.queue().retry_failed().unwrap();
    assert_eq!(env.run().failed, failed(&[(RestoreWhy::NotWritten, 1)]));
    assert!(env.phone.with(|p| p.pending.is_empty() && p.publishes.is_empty()));
    assert!(env.ledger.rows_of(TARGET).is_empty());
}

#[test]
fn a_part_failure_is_counted_by_reason_and_try_again_queues_the_failed_only() {
    let mut env = Env::new();
    let ok = env.put(1, plain(500, 1));
    let damaged = env.put(2, plain(500, 2));
    env.bucket.with(|b| b.damaged.insert((damaged.id.clone(), 0)));
    let missing = env.put(3, plain(500, 3));
    env.bucket.with(|b| b.objects.remove(&missing.id));
    let unwritten = env.put(4, plain(2 * C, 4));
    env.phone.with(|p| p.write_fails_at = Some(C + 1));
    env.begin(&[&ok, &damaged, &missing, &unwritten], false);
    let end = env.run();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(end.restored, 1);
    assert_eq!(end.failed, failed(&[(RestoreWhy::Damaged, 1), (RestoreWhy::Missing, 1), (RestoreWhy::NotWritten, 1)]));
    assert_eq!(end.left(), 0);
    // The bucket is put right and the phone takes the file: Try again restores the three, and the first stays one.
    env.bucket.with(|b| b.damaged.clear());
    env.bucket.put(&missing.id, &env.plains[&missing.id]);
    env.phone.with(|p| p.write_fails_at = None);
    env.queue().retry_failed().unwrap();
    let after = env.run();
    assert_eq!(after.status, RestoreStatus::Done);
    assert_eq!(after.restored, 4);
    assert!(after.failed.is_empty());
    for e in [&ok, &damaged, &missing, &unwritten] {
        assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&e.id]).len()), 1);
    }
    assert_eq!(env.phone.with(|p| p.publishes.len()), 4);
}

// ------------------------------------------------------------------------------------------------ room, network, refusals

#[test]
fn a_phone_without_room_stops_before_the_file_and_part_way_and_goes_on_after_continue() {
    let mut env = Env::new();
    let a = env.put(1, plain(3 * C, 1));
    env.begin(&[&a], false);
    env.phone.with(|p| p.free = a.size + RESERVE_BYTES - 1);
    let no_room = env.run();
    assert_eq!(no_room.status, RestoreStatus::NoRoom);
    assert_eq!(no_room.need_bytes, 1);
    assert!(no_room.failed.is_empty(), "not failed");
    assert!(env.bucket.window_starts(&a.id).is_empty(), "nothing was fetched");
    assert!(env.phone.with(|p| p.events.is_empty()), "nothing was made");
    // Exactly the file plus the reserve is room enough.
    env.phone.with(|p| {
        p.free = a.size + RESERVE_BYTES;
        p.full_at = Some(C + 1);
    });
    let full = env.again();
    assert_eq!(full.status, RestoreStatus::NoRoom, "a full disk part way");
    assert!(full.need_bytes > 0);
    assert_eq!(env.phone.with(|p| p.pending.values().next().unwrap().synced) as u64, C, "the hidden row and what was synced stay");
    env.phone.with(|p| p.full_at = None);
    let end = env.again();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(env.bucket.window_starts(&a.id), vec![0, 1, 1, 2]);
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&a.id]).len()), 1);
}

#[test]
fn a_bucket_that_does_not_answer_pauses_with_the_file_kept_and_goes_on_from_where_it_was() {
    let mut env = Env::new();
    let a = env.put(1, plain(3 * C, 1));
    env.begin(&[&a], false);
    env.bucket.with(|b| {
        b.fails = Some(ReadFailure { why: OpenWhy::Unreachable, refused: None });
        b.windows_before = Some(1);
    });
    let paused = env.run();
    assert_eq!(paused.status, RestoreStatus::PausedNetwork);
    assert!(paused.failed.is_empty(), "not failed");
    assert_eq!(env.phone.with(|p| p.pending.values().next().unwrap().synced) as u64, C);
    env.bucket.with(|b| b.fails = None);
    let end = env.again();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(env.bucket.window_starts(&a.id).iter().filter(|f| **f == 0).count(), 1, "chunk 0 was not fetched again");
    assert!(env.shown_only(&[&a]));
}

#[test]
fn offline_or_on_mobile_data_without_the_switch_nothing_is_fetched() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    env.begin(&[&a], false);
    for why in [OpenWhy::Offline, OpenWhy::NeedsMetered] {
        env.bucket.with(|b| b.gate = Some(why));
        assert_eq!(env.again().status, RestoreStatus::PausedNetwork);
    }
    assert!(env.bucket.with(|b| b.requests.is_empty()), "nothing at all is asked, not even the repository check");
    env.bucket.with(|b| b.gate = None);
    assert_eq!(env.again().status, RestoreStatus::Done);
}

#[test]
fn a_refusal_or_a_bucket_whose_answers_cannot_be_used_stops_the_queue_with_its_words() {
    let mut env = Env::new();
    let a = env.put(1, plain(3 * C, 1));
    env.begin(&[&a], false);
    env.bucket.with(|b| {
        b.fails = Some(ReadFailure { why: OpenWhy::Refused, refused: Some(CloudWhy::NotAllowed) });
        b.windows_before = Some(1);
    });
    let refused = env.run();
    assert_eq!(refused.status, RestoreStatus::Refused);
    assert_eq!(refused.refused, Some(CloudWhy::NotAllowed));
    assert!(refused.failed.is_empty(), "not failed");
    env.bucket.with(|b| {
        b.fails = Some(ReadFailure { why: OpenWhy::BadAnswers, refused: None });
        b.windows_before = None;
    });
    assert_eq!(env.again().status, RestoreStatus::BadAnswers);
    env.bucket.with(|b| b.fails = None);
    assert_eq!(env.again().status, RestoreStatus::Done);
    assert!(env.shown_only(&[&a]));
}

#[test]
fn a_bucket_of_another_key_is_refused_before_anything_is_made() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    env.begin(&[&a], false);
    env.bucket.with(|b| b.check = Some(RepoCheck::Refused(CloudWhy::WrongCode)));
    let end = env.run();
    assert_eq!(end.status, RestoreStatus::Refused);
    assert_eq!(end.refused, Some(CloudWhy::WrongCode));
    assert!(env.phone.with(|p| p.events.is_empty()));
    assert!(env.bucket.window_starts(&a.id).is_empty());
}

// ------------------------------------------------------------------------------------------------ stops

#[test]
fn the_users_stop_and_androids_stop_are_told_apart_and_both_go_on() {
    let mut env = Env::new();
    let a = env.put(1, plain(3 * C, 1));
    env.begin(&[&a], false);
    stop_at_sync(&env, 1, RestoreStop::System);
    assert_eq!(env.run().status, RestoreStatus::PausedSystem);
    env.stop.set(None);
    stop_at_sync(&env, 1, RestoreStop::User);
    assert_eq!(env.again().status, RestoreStatus::Stopped);
    assert_eq!(env.run().status, RestoreStatus::Stopped, "a paused or stopped queue is not run until Continue");
    quiet(&env);
    assert_eq!(env.again().status, RestoreStatus::Done);
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&a.id]).len()), 1);
}

#[test]
fn a_phone_that_cannot_tell_what_is_on_it_pauses_and_judges_nothing() {
    let mut env = Env::new();
    let a = env.put(1, plain(3 * C, 1));
    env.begin(&[&a], false);
    let cannots: [fn(&mut gcb_engine::testkit::s5::PhoneState, bool); 3] = [|p, c| p.everything = !c, |p, c| p.originals = !c, |p, c| p.library_fails = c];
    for cannot in cannots {
        env.phone.with(|p| cannot(p, true));
        assert_eq!(env.again().status, RestoreStatus::CannotTell);
        env.phone.with(|p| cannot(p, false));
    }
    assert!(env.phone.with(|p| p.events.is_empty()), "nothing was made");
    assert!(env.bucket.window_starts(&a.id).is_empty(), "nothing of the object was read");
    // MediaStore stops answering while a file is part way: its row is not judged, and stays.
    stop_at_sync(&env, 1, RestoreStop::System);
    assert_eq!(env.again().status, RestoreStatus::PausedSystem);
    quiet(&env);
    env.phone.with(|p| p.look_fails = true);
    assert_eq!(env.again().status, RestoreStatus::CannotTell);
    assert_eq!(env.phone.with(|p| p.pending.len()), 1, "the hidden row is kept");
    env.phone.with(|p| p.look_fails = false);
    assert_eq!(env.again().status, RestoreStatus::Done);
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&a.id]).len()), 1);
}

#[test]
fn a_restore_never_runs_beside_a_backup() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    env.begin(&[&a], false);
    env.running.enter();
    assert_eq!(env.run().status, RestoreStatus::PausedBackup, "a backup got in first");
    assert!(env.bucket.with(|b| b.requests.is_empty()));
    env.running.exit();
    // While the restore runs, a backup cannot get in.
    let running = env.running.clone();
    let got_in: Arc<Mutex<Option<bool>>> = Arc::new(Mutex::new(None));
    let seen = got_in.clone();
    env.phone.with(|p| {
        p.on_event = Some(Box::new(move |_| {
            let mut g = seen.lock().unwrap();
            if g.is_none() {
                let entered = running.try_enter();
                if entered {
                    running.exit();
                }
                *g = Some(entered);
            }
            false
        }))
    });
    assert_eq!(env.again().status, RestoreStatus::Done);
    assert_eq!(*got_in.lock().unwrap(), Some(false));
    assert!(env.running.try_enter(), "and it lets go at the end");
}

#[test]
fn a_list_that_refuses_or_that_the_network_withholds_ends_the_run_with_its_own_reason() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    for (thrown, status) in [
        (ListError::Refused(CloudWhy::NotAllowed), RestoreStatus::Refused),
        (ListError::Unreachable, RestoreStatus::PausedNetwork),
        (ListError::NotWhole, RestoreStatus::PausedSystem),
        (ListError::Stopped, RestoreStatus::PausedSystem),
    ] {
        env.queue().delete().unwrap();
        env.begin(&[&a], false);
        *env.list.fails.lock().unwrap() = Some(thrown);
        let end = env.run();
        assert_eq!(end.status, status, "{thrown:?}");
        assert_eq!(end.refused, if status == RestoreStatus::Refused { Some(CloudWhy::NotAllowed) } else { None });
        assert_eq!(env.queue().load().unwrap().status, status);
        assert!(end.failed.is_empty());
    }
    assert!(env.phone.with(|p| p.events.is_empty()));
}

#[test]
fn a_stop_that_came_during_a_long_look_writes_no_ledger_row_and_continue_writes_it() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    env.begin(&[&a], false);
    let s = env.stop.clone();
    env.phone.with(|p| {
        p.on_event = Some(Box::new(move |what| {
            if what == "publish" {
                s.set(Some(RestoreStop::User));
            }
            false
        }))
    });
    assert_eq!(env.run().status, RestoreStatus::Stopped);
    assert!(env.rows_for(&a).is_empty(), "no row after the stop");
    assert_eq!(env.queue().load().unwrap().items[0].step, Step::Published);
    quiet(&env);
    assert_eq!(env.again().status, RestoreStatus::Done);
    assert_eq!(env.rows_for(&a).len(), 1, "Continue writes it, for the file as shown");
    assert_eq!(env.phone.with(|p| p.publishes.len()), 1);
}

#[test]
fn a_queue_removed_under_the_run_is_not_made_again_and_the_run_says_nothing() {
    let mut env = Env::new();
    let a = env.put(1, plain(2 * C, 1));
    let b = env.put(2, plain(300, 2));
    env.begin(&[&a, &b], false);
    // Clear (or Stop using) while the run waited for a slow phone: the file goes under it.
    let keep = env.keep.clone();
    env.phone.with(|p| {
        p.on_event = Some(Box::new(move |what| {
            if what == "create" {
                keep.delete(FILE_NAME.into()).unwrap();
            }
            false
        }))
    });
    let end = env.run();
    assert_eq!(end, RestoreState::default(), "a quiet end, nobody's to show");
    assert!(env.keep.get(FILE_NAME).is_none(), "the queue is not made again");
    assert!(env.states.0.lock().unwrap().is_empty());
    assert!(env.ledger.rows_of(TARGET).is_empty());
    assert!(env.phone.with(|p| p.publishes.is_empty() && p.pending.is_empty()), "the hidden row made just before went");
}

/// The kept store with a switch that makes every save fail (a full phone) or kills the process at the nth step.
struct Saves {
    inner: Arc<MemStore>,
    refuse: Arc<AtomicBool>,
    ticks: Option<Arc<Ticks>>,
    /// The saves that were one line in the queue's log.
    steps: Arc<AtomicUsize>,
}

impl Store for Saves {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read_range(name, offset, len)
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        if self.refuse.load(Ordering::SeqCst) {
            return Err(PortError::Full);
        }
        if let Some(t) = &self.ticks {
            t.tick("save");
        }
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        if self.refuse.load(Ordering::SeqCst) {
            return Err(PortError::Full);
        }
        if let Some(t) = &self.ticks {
            // Half of the step's line reaches the log, then the process is gone.
            t.tick_after("save", || self.inner.append(name.clone(), bytes[..bytes.len() / 2].to_vec()).unwrap());
        }
        self.steps.fetch_add(1, Ordering::SeqCst);
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), PortError> {
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, PortError> {
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        u64::MAX
    }
    fn locate(&self, _: String) -> Option<String> {
        None
    }
}

#[test]
fn a_row_whose_address_could_not_be_saved_goes_at_once() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    env.begin(&[&a], false);
    let refuse = Arc::new(AtomicBool::new(false));
    let r = refuse.clone();
    env.phone.with(|p| {
        p.on_event = Some(Box::new(move |what| {
            if what == "create" {
                r.store(true, Ordering::SeqCst);
            }
            false
        }))
    });
    let mut engine = env.engine();
    engine.queue = env.queue_over(Arc::new(Saves { inner: env.keep.clone(), refuse, ticks: None, steps: Arc::default() }));
    assert_eq!(engine.run().status, RestoreStatus::NoRoom);
    assert!(env.phone.with(|p| p.pending.is_empty()), "the hidden row nothing knows of went");
    assert_eq!(env.phone.with(|p| p.events.last().cloned()), Some("delete".to_owned()));
    assert_eq!(env.queue().load().unwrap().items[0].step, Step::Waiting, "the queue is as it was");
}

#[test]
fn a_restored_file_deleted_since_is_no_reason_to_skip_the_same_bytes_on_try_again() {
    let mut env = Env::new();
    let bytes = plain(900, 5);
    let b = env.put_as(2, bytes.clone(), "IMG_1 copy.jpg", "Pictures/", true);
    let a = env.put(1, bytes.clone());
    env.bucket.with(|x| x.damaged.insert((b.id.clone(), 0)));
    env.begin(&[&b, &a], false);
    let first = env.run();
    assert_eq!(first.restored, 1);
    assert_eq!(first.failed_count(), 1);
    // The restored copy is deleted on the phone, and b's object is whole again: Try again restores b.
    env.phone.with(|p| {
        let id = p.copies_of(&bytes)[0].media_id;
        p.items.remove(&id);
    });
    env.bucket.with(|x| x.damaged.clear());
    env.queue().retry_failed().unwrap();
    let second = env.run();
    assert_eq!(second.restored, 2);
    assert_eq!(second.already_here, 0);
    assert_eq!(env.phone.with(|p| p.copies_of(&bytes).len()), 1);
    assert_eq!(env.phone.with(|p| p.publishes.len()), 2);
}

// ------------------------------------------------------------------------------------------------ kills and resumes

/// The steps of one run, counted across the phone, the queue's saves and the ledger: the kth one is a kill.
struct Ticks {
    n: AtomicUsize,
    k: usize,
    at: Mutex<(String, String)>,
    phone: Mutex<Option<Arc<gcb_engine::testkit::s5::FakePhone>>>,
}

impl Ticks {
    /// Counts `what`; a kill (the phone crashes, the call panics) when it is the kth step.
    fn tick(&self, what: &str) {
        self.tick_after(what, || {});
    }

    /// `tick`, with what reaches the disk before the process is gone.
    fn tick_after(&self, what: &str, dying: impl FnOnce()) {
        if self.count(what) {
            dying();
            if let Some(p) = self.phone.lock().unwrap().as_ref() {
                p.with(|s| s.crash());
            }
            panic!("killed at {what}");
        }
    }

    /// True when `what` is the kth step (the caller kills); otherwise it is the step before the next.
    fn count(&self, what: &str) -> bool {
        let n = self.n.fetch_add(1, Ordering::SeqCst) + 1;
        let mut at = self.at.lock().unwrap();
        if n == self.k {
            at.0 = what.to_owned();
            return true;
        }
        at.1 = what.to_owned();
        false
    }
}

struct DyingLedger {
    inner: LedgerOf,
    ticks: Arc<Ticks>,
}

impl LedgerSide for DyingLedger {
    fn records(&self) -> HashMap<String, BackupRecord> {
        self.inner.records()
    }
    fn record(&self, record: BackupRecord) -> Result<(), PortError> {
        self.ticks.tick("record");
        self.inner.record(record)
    }
}

#[test]
fn a_kill_at_any_step_resumes_to_each_file_once_verified_with_one_ledger_row() {
    let mut k = 1;
    loop {
        let mut env = Env::new();
        let a = env.put(1, plain(2 * C + 500, 1));
        let b = env.put_as(2, plain(C + 10, 2), "IMG_2.jpg", "DCIM/Camera/", false);
        let here = env.put(3, plain(700, 3));
        env.phone.add(Add { folder: "Download/".into(), ..Add::new("copy.jpg", &env.plains[&here.id]) });
        env.begin(&[&a, &b, &here], false);
        let ticks = Arc::new(Ticks { n: AtomicUsize::new(0), k, at: Mutex::new((String::new(), String::new())), phone: Mutex::new(Some(env.phone.clone())) });
        let t = ticks.clone();
        env.phone.with(|p| p.on_event = Some(Box::new(move |what| t.count(what))));
        let mut engine = env.engine();
        let steps = Arc::new(AtomicUsize::new(0));
        engine.queue = env.queue_over(Arc::new(Saves { inner: env.keep.clone(), refuse: Arc::new(AtomicBool::new(false)), ticks: Some(ticks.clone()), steps: steps.clone() }));
        engine.ledger = Arc::new(DyingLedger { inner: LedgerOf { ledger: env.ledger.clone(), target_id: TARGET.to_owned() }, ticks: ticks.clone() });
        let killed = catch_unwind(AssertUnwindSafe(|| engine.run())).is_err();
        if !killed {
            assert!(steps.load(Ordering::SeqCst) > 8, "the saves of a run are steps in the log: {}", steps.load(Ordering::SeqCst));
            break;
        }
        quiet(&env);
        let end = env.run();
        let (killed_at, before) = ticks.at.lock().unwrap().clone();
        let at = format!("kill at step {k} ({killed_at} after {before})");
        assert_eq!(end.status, RestoreStatus::Done, "{at}");
        assert_eq!(end.restored, 2, "{at}");
        assert_eq!(end.already_here, 1, "{at}");
        assert!(end.failed.is_empty(), "{at}");
        assert_eq!(end.dates_not_kept, 0, "{at}");
        for e in [&a, &b, &here] {
            assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&e.id]).len()), 1, "{at}");
        }
        assert!(env.shown_only(&[&a, &b]), "{at}: an unverified file was shown");
        assert_eq!(env.phone.with(|p| p.publishes.len()), 2, "{at}");
        // A kill after a hidden row was made and before its address was saved leaves that row, hidden and never shown.
        let orphan = killed_at == "save" && before == "create";
        assert_eq!(env.phone.with(|p| p.pending.len()), usize::from(orphan), "{at}");
        let rows = env.ledger.rows_of(TARGET);
        // A kill after a publish and before its step was saved: what the row holds may be an edit, so no ledger row.
        let shown_unsaved = killed_at == "save" && before == "publish";
        let mut paths: Vec<String> = rows.iter().map(|r| r.dest_path.clone()).collect();
        paths.sort();
        if shown_unsaved {
            assert_eq!(paths.len(), 2, "{at}");
            assert!(paths.contains(&format!("o/{}", here.id)), "{at}");
        } else {
            let mut want: Vec<String> = [&a, &b, &here].iter().map(|e| format!("o/{}", e.id)).collect();
            want.sort();
            assert_eq!(paths, want, "{at}");
        }
        let sources: HashMap<String, _> = env.phone.with(|p| p.sources()).into_iter().map(|s| (s.key.clone(), s)).collect();
        for r in &rows {
            assert!(sources.get(&r.key).is_some_and(|s| s.size_bytes == r.size_bytes && s.modified_ms == r.modified_ms), "{at}");
        }
        k += 1;
    }
    assert!(k > 25, "every step was a kill point: {k}");
}

#[test]
fn a_resume_writes_the_ledger_row_only_for_the_file_exactly_as_its_publish_showed_it() {
    for edited in [false, true] {
        let mut env = Env::new();
        let a = env.put(1, plain(C + 40, 1));
        env.begin(&[&a], false);
        let mut engine = env.engine();
        let ticks = Arc::new(Ticks { n: AtomicUsize::new(0), k: 1, at: Mutex::new((String::new(), String::new())), phone: Mutex::new(None) });
        engine.ledger = Arc::new(DyingLedger { inner: LedgerOf { ledger: env.ledger.clone(), target_id: TARGET.to_owned() }, ticks });
        assert!(catch_unwind(AssertUnwindSafe(|| engine.run())).is_err(), "the process was to die");
        let saved = env.queue().load().unwrap().items[0].clone();
        assert_eq!(saved.step, Step::Published);
        let row = env.phone.with(|p| p.copies_of(&env.plains[&a.id])).pop().unwrap();
        assert_eq!(saved.shown, Some(Shown { media_id: row.media_id, size_bytes: row.size_bytes, modified_ms: row.modified_ms }));
        // Edited in place, the same size: only the time says it is not the file that was shown.
        if edited {
            env.phone.with(|p| p.edit(row.media_id, &plain(C + 40, 9), 1_860_000_000_000));
        }
        let end = env.run();
        assert_eq!(end.status, RestoreStatus::Done);
        assert_eq!(end.restored, 1);
        let s = env.phone.with(|p| p.sources()).pop().unwrap();
        if edited {
            assert!(env.rows_for(&a).is_empty(), "an edited file is never said to be backed up by the object");
        } else {
            let r = env.rows_for(&a);
            assert_eq!(r, vec![BackupRecord { key: s.key, size_bytes: s.size_bytes, modified_ms: s.modified_ms, dest_path: format!("o/{}", a.id), at_ms: r[0].at_ms, sha256: None, copy_tag: None }]);
        }
    }
}

#[test]
fn a_kept_part_is_hashed_again_from_the_phone_so_a_change_in_it_fails_the_file() {
    let mut env = Env::new();
    let a = env.put(1, plain(3 * C, 1));
    env.begin(&[&a], false);
    stop_at_sync(&env, 1, RestoreStop::User);
    env.run();
    quiet(&env);
    // A byte of the part already written changes on the phone while the restore waits.
    env.phone.with(|p| p.pending.values_mut().next().unwrap().bytes[100] ^= 1);
    let end = env.again();
    assert_eq!(end.failed, failed(&[(RestoreWhy::Damaged, 1)]));
    assert!(env.phone.with(|p| p.publishes.is_empty() && p.pending.is_empty()));
    assert_eq!(env.bucket.window_starts(&a.id), vec![0, 1, 2], "the kept chunk was not fetched again");
}

#[test]
fn a_hidden_row_that_went_or_lost_bytes_starts_the_file_again_and_junk_past_what_was_synced_is_cut() {
    let mut env = Env::new();
    let a = env.put(1, plain(3 * C, 1));
    env.begin(&[&a], false);
    stop_at_sync(&env, 0, RestoreStop::User);
    env.run();
    env.stop.set(None);
    // Android removed the hidden row (it expires after about a week).
    env.phone.with(|p| p.pending.clear());
    assert_eq!(env.run().status, RestoreStatus::Stopped);
    assert_eq!(env.again().status, RestoreStatus::Stopped);
    assert_eq!(env.phone.with(|p| p.pending.len()), 1);
    // The row holds less than was synced: the file starts again.
    env.phone.with(|p| p.pending.values_mut().next().unwrap().bytes.truncate(10));
    quiet(&env);
    let before = env.bucket.window_starts(&a.id).len();
    assert_eq!(env.again().status, RestoreStatus::Done);
    assert_eq!(env.bucket.window_starts(&a.id).len(), before + 3, "all three windows again");
    assert!(env.shown_only(&[&a]));
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&a.id]).len()), 1);
}

#[test]
fn junk_a_kill_left_past_the_synced_part_is_cut_and_an_entry_with_no_hash_is_fetched_again_whole() {
    let mut env = Env::new();
    // The last chunk is shorter than the junk: a file that kept it would be too long, and fail.
    let a = env.put(1, plain(2 * C + 500, 1));
    let b = env.put_as(2, plain(3 * C, 2), "IMG_2.jpg", "DCIM/Camera/", false);
    env.begin(&[&a, &b], false);
    stop_at_sync(&env, 2, RestoreStop::System);
    env.run();
    env.phone.with(|p| p.crash());
    env.stop.set(None);
    // a ends with one sync; b stops after its second.
    stop_at_sync(&env, 3, RestoreStop::System);
    assert_eq!(env.again().status, RestoreStatus::PausedSystem);
    assert_eq!(env.bucket.window_starts(&a.id), vec![0, 1, 2], "a: chunk 2 only after the junk was cut");
    env.phone.with(|p| p.crash());
    quiet(&env);
    let end = env.again();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(end.restored, 2);
    assert_eq!(env.bucket.window_starts(&b.id).iter().filter(|f| **f == 0).count(), 2, "b: nothing checks a kept part of it, so it came again whole");
    assert!(env.shown_only(&[&a, &b]));
    assert_eq!(env.phone.with(|p| p.publishes.len()), 2);
}

#[test]
fn a_file_longer_than_the_object_is_never_shown_even_when_every_written_byte_hashes_right() {
    let mut env = Env::new();
    // A phone whose cut does nothing: what a kill left past the synced part stays in the file, after the last chunk.
    let a = env.put(1, plain(2 * C + 500, 1));
    env.begin(&[&a], false);
    stop_at_sync(&env, 2, RestoreStop::System);
    env.run();
    env.phone.with(|p| {
        p.crash();
        p.cut_ignored = true;
    });
    quiet(&env);
    let end = env.again();
    assert_eq!(end.failed, failed(&[(RestoreWhy::Damaged, 1)]));
    assert!(env.phone.with(|p| p.publishes.is_empty() && p.pending.is_empty()));
}

#[test]
fn orphans_a_failure_left_go_at_the_next_run_and_one_that_will_not_go_is_kept() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    let row = env.phone.create(a.clone()).unwrap();
    env.begin(&[&a], false);
    let q = env.queue().load().unwrap();
    env.queue().save(&QueueData { orphans: vec![row.clone(), "content://media/external_primary/images/media/77".into()], ..q }).unwrap();
    env.phone.with(|p| p.delete_fails = true);
    env.run();
    assert_eq!(env.queue().load().unwrap().orphans, vec![row.clone()], "a gone row is forgotten, one that will not go is kept");
    env.phone.with(|p| p.delete_fails = false);
    env.queue().save(&QueueData { status: RestoreStatus::Going, ..env.queue().load().unwrap() }).unwrap();
    env.run();
    assert!(env.queue().load().unwrap().orphans.is_empty());
    assert!(!env.phone.with(|p| p.pending.contains_key(&row)));
}

#[test]
fn a_resume_keeps_the_reserve_for_what_is_left_of_the_file_and_goes_on_once_there_is_room() {
    let mut env = Env::new();
    let a = env.put(1, plain(3 * C, 1));
    env.begin(&[&a], false);
    env.bucket.with(|b| {
        b.fails = Some(ReadFailure { why: OpenWhy::Unreachable, refused: None });
        b.windows_before = Some(1);
    });
    assert_eq!(env.run().status, RestoreStatus::PausedNetwork);
    assert_eq!(env.phone.with(|p| p.pending.values().next().unwrap().synced) as u64, C, "one chunk kept");
    env.bucket.with(|b| b.fails = None);
    // What is left (two chunks) and the reserve, one byte short: the resume writes nothing more and keeps the hidden row.
    env.phone.with(|p| p.free = 2 * C + RESERVE_BYTES - 1);
    let writes = env.phone.with(|p| p.events.iter().filter(|e| *e == "write").count());
    let no_room = env.again();
    assert_eq!(no_room.status, RestoreStatus::NoRoom);
    assert_eq!(no_room.need_bytes, 1);
    assert!(no_room.failed.is_empty(), "not failed");
    assert_eq!(env.phone.with(|p| p.events.iter().filter(|e| *e == "write").count()), writes, "nothing more was written");
    assert_eq!(env.phone.with(|p| p.pending.values().next().unwrap().synced) as u64, C, "the kept part stays");
    // Exactly what is left and the reserve is room enough: the file goes on from the kept part.
    env.phone.with(|p| p.free = 2 * C + RESERVE_BYTES);
    assert_eq!(env.again().status, RestoreStatus::Done);
    assert_eq!(env.bucket.window_starts(&a.id).iter().filter(|f| **f == 0).count(), 1, "chunk 0 was not fetched again");
    assert!(env.shown_only(&[&a]));
}

#[test]
fn a_queue_the_kept_folder_cannot_read_now_pauses_the_run_and_is_not_taken_for_none() {
    let mut env = Env::new();
    let a = env.put(1, plain(500, 1));
    env.begin(&[&a], false);
    let flaky = common::s5::Flaky::new(env.keep.clone());
    flaky.fail.store(true, Ordering::SeqCst);
    let mut engine = env.engine();
    engine.queue = env.queue_over(flaky.clone());
    let end = engine.run();
    assert_eq!(end.status, RestoreStatus::PausedSystem, "paused, never Idle as if there were no queue (review B R7)");
    assert!(env.phone.with(|p| p.events.is_empty()));
    flaky.fail.store(false, Ordering::SeqCst);
    assert_eq!(engine.run().status, RestoreStatus::Done, "the queue was there all along");
}

#[test]
fn a_host_that_reads_back_more_than_asked_is_taken_for_the_asked_bytes_only_and_the_resume_ends_whole() {
    let mut env = Env::new();
    let a = env.put(1, plain(3 * C, 1));
    env.begin(&[&a], false);
    env.bucket.with(|b| {
        b.fails = Some(ReadFailure { why: OpenWhy::Unreachable, refused: None });
        b.windows_before = Some(1);
    });
    assert_eq!(env.run().status, RestoreStatus::PausedNetwork);
    env.bucket.with(|b| b.fails = None);
    // The resume hashes the kept part again as the phone reads it back; this host answers past what was asked.
    env.phone.with(|p| p.reads_past = 7);
    let end = env.again();
    assert!(end.failed.is_empty(), "never Damaged by the host's extra bytes (review B R8): {:?}", end.failed);
    assert_eq!((end.status, end.restored), (RestoreStatus::Done, 1));
    assert_eq!(env.phone.with(|p| p.publishes.clone()), vec![env.plains[&a.id].clone()], "shown whole, byte for byte");
}

// ------------------------------------------------------------------------------------------ deleted from the backup

#[test]
fn an_item_deleted_from_the_backup_ends_in_its_own_words_with_nothing_fetched_and_a_lost_one_is_missing() {
    let mut env = Env::new();
    let ok = env.put(1, plain(300, 1));
    let deleted = env.put(2, plain(400, 2));
    let lost = env.put(3, plain(500, 3));
    // Neither is in the list any more; a tombstone decides the first. Its object is still in the bucket (held).
    for e in [&deleted, &lost] {
        env.list.entries.lock().unwrap().remove(&e.id);
    }
    env.list.deleted.lock().unwrap().push(deleted.id.clone());
    env.begin(&[&ok, &deleted, &lost], false);
    let end = env.run();
    assert_eq!((end.status, end.restored), (RestoreStatus::Done, 1));
    assert_eq!(end.failed, failed(&[(RestoreWhy::DeletedFromBackup, 1), (RestoreWhy::Missing, 1)]), "deleted on purpose is not the same as lost");
    assert_eq!(end.failed_ids, vec![deleted.id.clone(), lost.id.clone()]);
    assert!(env.bucket.with(|b| b.requests.iter().all(|(_, id, _)| *id != deleted.id)), "nothing of the deleted item is fetched");
    assert_eq!(*env.list.asked_deleted.lock().unwrap(), vec![deleted.id.clone(), lost.id.clone()], "asked only of an id the list does not name");
    assert!(env.shown_only(&[&ok]));
    assert_eq!(env.ledger.rows_of(TARGET).len(), 1);
    // Try again asks the list again, and it says the same: never fetched.
    env.queue().retry_failed().unwrap();
    let again = env.run();
    assert_eq!(again.failed, failed(&[(RestoreWhy::DeletedFromBackup, 1), (RestoreWhy::Missing, 1)]));
    assert!(env.bucket.with(|b| b.requests.iter().all(|(_, id, _)| *id != deleted.id)));
}

#[test]
fn a_part_written_item_that_was_deleted_from_the_backup_loses_its_hidden_row_and_is_never_shown() {
    let mut env = Env::new();
    let a = env.put(1, plain(3 * C, 1));
    env.begin(&[&a], false);
    // The first run stops after a chunk: a hidden row with a synced part.
    env.bucket.with(|b| {
        b.fails = Some(gcb_engine::restore::engine::ReadFailure { why: OpenWhy::Unreachable, refused: None });
        b.windows_before = Some(1);
    });
    assert_eq!(env.run().status, RestoreStatus::PausedNetwork);
    let part = env.queue().load().unwrap().items[0].clone();
    assert_eq!((part.step, part.uri.is_some()), (Step::Writing, true));
    assert_eq!(env.phone.with(|p| p.pending.len()), 1);
    // Deleted on another device meanwhile.
    env.bucket.with(|b| b.fails = None);
    env.list.entries.lock().unwrap().remove(&a.id);
    env.list.deleted.lock().unwrap().push(a.id.clone());
    let end = env.again();
    assert_eq!((end.status, end.failed.clone()), (RestoreStatus::Done, failed(&[(RestoreWhy::DeletedFromBackup, 1)])));
    assert!(env.phone.with(|p| p.pending.is_empty() && p.publishes.is_empty()), "the hidden row went and nothing was shown");
    let item = env.queue().load().unwrap().items[0].clone();
    assert_eq!((item.step, item.uri, item.done), (Step::Failed, None, 0));
}
