//! The writer of deletions against a bucket that answers every request (spec/CLOUD_DELETE.md section 5), as Kotlin's
//! `RemovalsTest` has it, test for test where the writer decides: what is written and in which order, what is refused, and
//! what a kill at any request leaves. The purge (step 6) is another file's: here it is a fake that erases nothing, so what
//! these tests hold of it is what the writer hands it and what the writer does with its answer.

mod common;

use common::removals::*;
use gcb_engine::backup::engine::{NoControl, NoNotes};
use gcb_engine::bucket::client::S3Client;
use gcb_engine::entry::repo;
use gcb_engine::error::{BackupEnd, CloudWhy};
use gcb_engine::ports::{Call, Clock, Door, Method, PortError, Store};
use gcb_engine::purge::types::{PurgePause, PurgeResult};
use gcb_engine::removals::files::{RemovalQueue, RemovalStep};
use gcb_engine::removals::writer::{Asked, RemovalEnd, RemovalMode};
use gcb_engine::testkit::s3::MemoryLedger;
use gcb_engine::testkit::Fault;
use std::collections::{BTreeMap, BTreeSet};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

const HELD: RemovalMode = RemovalMode::Remove { hold_days: 30 };

fn queue_of(w: &World) -> RemovalQueue {
    RemovalQueue::new(w.c.keep.clone() as Arc<dyn Store>, QUEUE, w.c.keys.clone(), w.c.rng.clone(), &w.c.stamp)
}

fn within_a_minute(at: i64, of: i64) -> bool {
    (of..of + MINUTE).contains(&at)
}

fn none() -> Vec<String> {
    Vec::new()
}

// ------------------------------------------------------------------------------------------------------------ a delete

#[test]
fn a_request_reaches_nothing_and_a_run_writes_the_marker_then_the_tombstones_then_the_ledger() {
    let w = World::new();
    let ids = w.backup(3);
    w.pass(HOUR);
    let from = w.requests();
    queued(&w.request(&ids[..2], HELD));
    assert_eq!(w.requests(), from, "a tap reaches no bucket");
    assert!(w.removed_places().is_empty());
    assert_eq!(w.removals().pending().unwrap().len(), 1);

    // What the phone had saved when each write arrived.
    let seen: Arc<Mutex<(Vec<usize>, Vec<usize>, Vec<i32>)>> = Arc::default();
    let (queue, bucket, notes) = (queue_of(&w), w.c.bucket.clone(), seen.clone());
    w.c.bucket.on_request(move |r| {
        let rows = queue.rows().unwrap();
        if r.method == Method::Put && r.key == "repo.json" {
            notes.lock().unwrap().0.push(rows.iter().map(|row| row.items.len()).sum());
        }
        if r.method == Method::Put && r.key.starts_with("x/") {
            let mut n = notes.lock().unwrap();
            n.1.push(rows.iter().map(|row| row.items.iter().filter(|i| i.wrote.is_some()).count()).sum());
            n.2.push(repo::parse_repo(&bucket.get("repo.json").unwrap()).unwrap().version);
        }
    });
    let run = w.run();
    w.c.bucket.clear_on_request();
    assert_eq!((run.end, run.marked, run.waiting), (RemovalEnd::Done, 2, 0));
    assert_eq!(w.writes(from), ["PUT re", "PUT x/"], "the marker, then one segment, and nothing else");
    let seen = seen.lock().unwrap().clone();
    assert_eq!(seen.0, [2], "the request was saved before the marker was raised");
    assert_eq!(seen.1, [2], "each line was recorded before its segment was sent");
    assert_eq!(seen.2, [2], "and the marker said 2 by then");
    let mine: Vec<_> = w.c.bucket.requests().into_iter().skip(from).collect();
    let raise = mine.iter().position(|r| r.method == Method::Put && r.key == "repo.json").unwrap();
    let segment = mine.iter().position(|r| r.method == Method::Put && r.key.starts_with("x/")).unwrap();
    assert!(mine[..raise].iter().any(|r| r.method == Method::Get && r.key.starts_with("x/")), "the list was read before the marker");
    assert!(mine[raise..segment].iter().any(|r| r.method == Method::Get && r.key == "repo.json"), "the marker was read back before the tombstone");

    let view = w.view();
    for id in &ids[..2] {
        let x = view.of_id(id);
        let t = x.tombstone.clone().unwrap();
        assert!(x.deleted());
        assert!(within_a_minute(t.at_ms, w.bucket_now()), "by the bucket's clock");
        assert_eq!(t.purge_after_ms - t.at_ms, 30 * DAY);
        assert!(w.both(id), "nothing of it is erased");
    }
    assert!(!view.of_id(&ids[2]).deleted());
    assert_eq!(w.removed_places(), World::places(&ids[..2]));
    assert_eq!(*w.told.deleted.lock().unwrap(), ids[..2]);
    let (version, raised) = w.marker();
    assert_eq!(version, 2);
    assert!(within_a_minute(raised.unwrap(), w.bucket_now()), "raised at the bucket's time");
    assert!(w.removals().pending().unwrap().is_empty());
    assert!(w.graves().is_empty());
    assert!(w.c.keep.get(QUEUE).is_none(), "an empty queue is no file");
    assert_eq!(w.erases(), 0);

    // The file is on the phone still: no run uploads it again, on this phone or one with an empty ledger.
    assert_eq!(w.backup_again(), (BackupEnd::Complete, 0));
    let before = w.c.bucket.count(Method::Put, "o/");
    let fresh = w.c.engine_with(Arc::new(MemoryLedger::new())).run(&w.c.target(), &w.all_sources(), &NoControl, &NoNotes, &w.c.cancel()).unwrap();
    assert_eq!((fresh.end, w.c.bucket.count(Method::Put, "o/")), (BackupEnd::Complete, before));
    assert!(w.view().of_id(&ids[0]).deleted());
}

#[test]
fn a_tombstone_takes_the_buckets_time_whatever_the_phone_says() {
    for off in [-400 * DAY, 400 * DAY] {
        let w = World::new();
        let ids = w.backup(1);
        w.pass(HOUR);
        w.phone_off(off);
        w.delete(&ids, 30);
        assert!(within_a_minute(w.winner(&ids[0]).at_ms, w.bucket_now()), "{off}");
        assert!(within_a_minute(w.marker().1.unwrap(), w.bucket_now()), "{off}: the marker's raise time too");
    }
}

#[test]
fn a_tombstone_is_later_than_an_entry_from_a_phone_whose_clock_is_ahead() {
    let w = World::new();
    w.phone_off(900 * DAY);
    let ids = w.backup(1);
    w.phone_off(-900 * DAY);
    let entry_at = w.view().of_id(&ids[0]).latest_entry_at.unwrap();
    assert!(entry_at > w.bucket_now() + 800 * DAY);
    w.pass(HOUR);
    w.delete(&ids, 7);
    let t = w.winner(&ids[0]);
    assert_eq!(t.at_ms, entry_at + 1);
    assert_eq!(t.purge_after_ms - t.at_ms, 7 * DAY);
    assert!(w.view().of_id(&ids[0]).deleted());
}

#[test]
fn with_no_time_from_the_bucket_nothing_is_written_and_the_purge_is_not_run() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&ids[..1], 0);
    w.pass(3 * DAY);
    w.c.bucket.quirks(|q| q.no_date = true);
    let (from, asked) = (w.requests(), w.purge.asked().len());
    queued(&w.request(&ids[1..], HELD));
    let run = w.run();
    assert_eq!(run.end, RemovalEnd::WaitingForTime);
    assert_eq!(w.writes(from), none());
    assert_eq!(w.removals().pending().unwrap().len(), 1);
    assert_eq!(w.purge.asked().len(), asked, "the purge was not reached");
    assert!(run.purge.is_none());
    // A run with nothing queued: the purge waits too.
    let alone = World::new();
    let its = alone.backup(1);
    alone.pass(HOUR);
    alone.delete(&its, 0);
    alone.pass(3 * DAY);
    alone.c.bucket.quirks(|q| q.no_date = true);
    let (at, asked) = (alone.requests(), alone.purge.asked().len());
    assert_eq!(alone.run().end, RemovalEnd::WaitingForTime);
    assert_eq!(alone.writes(at), none());
    assert_eq!(alone.purge.asked().len(), asked);
    assert!(alone.both(&its[0]));
}

#[test]
fn a_marker_that_does_not_read_back_as_two_writes_no_tombstone() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.request(&ids, HELD);
    let one = w.c.bucket.get("repo.json").unwrap();
    // A proxy, or a bucket that answers with an older copy: the write is taken, the read after it says 1.
    let bucket = w.c.bucket.clone();
    w.c.bucket.on_request(move |r| {
        if r.method == Method::Get && r.key == "repo.json" {
            bucket.put("repo.json", &one);
        }
    });
    let from = w.requests();
    let run = w.run();
    assert_eq!(run.end, RemovalEnd::WaitingForMarker);
    assert_eq!(w.writes(from), ["PUT re"]);
    assert!(w.graves().is_empty());
    assert!(!w.view().of_id(&ids[0]).deleted());
    assert!(w.removed_places().is_empty());
    assert_eq!(w.removals().pending().unwrap().len(), 1, "the request waits");
    assert!(w.removals().pending().unwrap()[0].items[0].wrote.is_none(), "and no line was recorded for it");
    assert!(w.purge.asked().is_empty(), "no purge under a marker that is not 2");
    w.c.bucket.clear_on_request();
    assert_eq!(w.run().marked, 1);
    assert!(w.view().of_id(&ids[0]).deleted());
}

#[test]
fn a_marker_another_device_wrote_while_the_list_was_read_is_not_written_over() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.request(&ids, HELD);
    let other = format!("{{\"gcb\":1,\"check\":\"{}\",\"x\":1}}", repo::check(&w.c.code)).into_bytes();
    let (bucket, done, theirs) = (w.c.bucket.clone(), AtomicBool::new(false), other.clone());
    w.c.bucket.on_request(move |r| {
        if r.method == Method::Get && r.key.starts_with("x/") && !done.swap(true, Ordering::SeqCst) {
            bucket.put("repo.json", &theirs);
        }
    });
    let from = w.requests();
    assert_eq!(w.run().end, RemovalEnd::WaitingForMarker);
    assert_eq!(w.writes(from), none());
    assert_eq!(w.c.bucket.get("repo.json").unwrap(), other);
    assert_eq!(w.removals().pending().unwrap().len(), 1);
}

#[test]
fn beside_a_backup_or_a_restore_nothing_is_read_or_written() {
    let w = World::new();
    let ids = w.backup(1);
    w.request(&ids, HELD);
    let from = w.requests();
    w.running.enter();
    let run = w.run();
    assert_eq!(run.end, RemovalEnd::Busy);
    assert_eq!(w.requests(), from);
    assert!(w.running.try_enter() == false, "the flag another run holds was not given back by this one");
    w.running.exit();
    assert_eq!(w.run().end, RemovalEnd::Done);
    assert!(w.running.try_enter(), "and the flag is given back");
}

#[test]
fn a_newer_format_or_another_backups_key_writes_nothing() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.request(&ids, HELD);
    let marker = w.c.bucket.get("repo.json").unwrap();
    w.c.bucket.put("repo.json", format!("{{\"gcb\":3,\"check\":\"{}\"}}", repo::check(&w.c.code)).as_bytes());
    let mut from = w.requests();
    let run = w.run();
    assert_eq!((run.end, run.why), (RemovalEnd::Cannot, Some(CloudWhy::NewerFormat)));
    assert_eq!(w.writes(from), none());

    w.c.bucket.put("repo.json", &marker);
    let key = w.c.bucket.get("k").unwrap();
    w.c.bucket.put("k", &repo::wrap_master(&w.c.code, &common::s3::master_of(9)).unwrap());
    from = w.requests();
    let run = w.run();
    assert_eq!((run.end, run.why), (RemovalEnd::Cannot, Some(CloudWhy::WrongCode)));
    assert_eq!(w.writes(from), none());
    w.c.bucket.remove("k");
    assert_eq!(w.run().end, RemovalEnd::Cannot);
    assert_eq!(w.writes(from), none(), "a missing key object is not made again here");
    assert!(w.purge.asked().is_empty(), "and no purge runs in another backup's bucket");

    w.c.bucket.put("k", &key);
    assert_eq!(w.removals().pending().unwrap().len(), 1);
    assert_eq!(w.run().marked, 1);
}

#[test]
fn a_request_made_for_another_place_is_forgotten_and_never_applied() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    queued(&w.removals_for("another place").request(&ids, HELD, &none_seen()));
    assert!(w.c.keep.get(QUEUE).is_some());
    let from = w.requests();
    assert!(w.removals().pending().unwrap().is_empty());
    assert_eq!(w.run().end, RemovalEnd::Done);
    assert_eq!(w.writes(from), none());
    assert!(!w.view().of_id(&ids[0]).deleted());
    // And a file that was changed opens to nothing.
    queued(&w.request(&ids, HELD));
    let mut bytes = w.c.keep.get(QUEUE).unwrap();
    let mid = bytes.len() / 2;
    bytes[mid] ^= 1;
    w.c.keep.replace(QUEUE.to_owned(), bytes).unwrap();
    assert!(w.removals().pending().unwrap().is_empty());
}

#[test]
fn only_what_can_be_asked_is_queued() {
    let w = World::new();
    let ids = w.backup(1);
    let r = w.removals();
    let ask = |ids: &[String], mode| r.request(ids, mode, &none_seen());
    assert!(refused(&ask(&[], HELD)));
    assert!(refused(&ask(&["repo.json".to_owned()], HELD)));
    assert!(refused(&ask(&[format!("../{}", "a".repeat(61))], HELD)));
    assert!(refused(&ask(&["AB".repeat(32)], HELD)));
    for days in [1, 5, 8, 29, 31, 91, 365, u32::MAX] {
        assert!(refused(&ask(&ids, RemovalMode::Remove { hold_days: days })), "{days}");
    }
    assert!(refused(&ask(&ids, RemovalMode::EraseNow)), "Erase now only over the tombstone that was seen");
    assert!(refused(&ask(&ids, RemovalMode::PutBack)));
    let other = tombstone(&"ab".repeat(32), 1, 2);
    assert!(refused(&r.request(&ids, RemovalMode::EraseNow, &[(ids[0].clone(), other)].into())));
    // One id that is none refuses the whole request.
    assert!(refused(&ask(&[ids[0].clone(), "zz".repeat(32)], HELD)));
    assert!(w.c.keep.get(QUEUE).is_none());
    // The holds that can be asked for are these and no other.
    for (n, days) in [0, 7, 30, 90].into_iter().enumerate() {
        let id = format!("{:064x}", n + 1);
        queued(&ask(&[id], RemovalMode::Remove { hold_days: days }));
    }
    assert_eq!(r.pending().unwrap().iter().map(|row| row.hold_days).collect::<Vec<_>>(), [0, 7, 30, 90]);
}

#[test]
fn a_cancel_takes_out_what_has_not_reached_the_bucket() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    let row = queued(&w.request(&ids, HELD));
    assert_eq!(w.removals().cancel(row).unwrap(), 2);
    assert_eq!(w.removals().cancel(row).unwrap(), 0);
    let from = w.requests();
    assert_eq!(w.run().end, RemovalEnd::Done);
    assert_eq!(w.writes(from), none());
    assert!(!w.view().of_id(&ids[0]).deleted());
}

#[test]
fn a_list_that_cannot_be_fetched_writes_nothing_and_damage_stops_only_the_purge() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    w.request(&ids[..1], RemovalMode::Remove { hold_days: 0 });
    let broken = Arc::new(AtomicBool::new(true));
    let on = broken.clone();
    w.c.bucket.inject(usize::MAX, Fault::status(500, "InternalError"), move |r| on.load(Ordering::SeqCst) && r.method == Method::Get && r.key.starts_with("x/"));
    let from = w.requests();
    assert_eq!(w.run().end, RemovalEnd::Unreachable);
    assert_eq!(w.writes(from), none());
    assert_eq!(w.removals().pending().unwrap().len(), 1);
    assert!(w.purge.asked().is_empty(), "no purge over a list that was not read");
    broken.store(false, Ordering::SeqCst);
    // A segment with a line that cannot be read: the delete is written (it only hides), and the purge is told of the damage.
    w.put_segment(&["{\"v\":2,\"k\":\"del\",\"id\":\"zz\"}".to_owned()]);
    assert_eq!(w.run().marked, 1);
    assert!(w.view().of_id(&ids[0]).deleted());
    w.pass(3 * DAY);
    w.run();
    let asked = w.purge.last();
    assert!(asked.paused, "the view the purge is handed says it is damaged");
    assert_eq!(asked.purgeable, none(), "so it names nothing to erase");
    assert!(w.both(&ids[0]));
}

#[test]
fn a_listing_that_is_not_whole_ends_the_run_before_anything_is_written_or_purged() {
    let w = World::new();
    let ids = w.backup(3);
    w.pass(HOUR);
    w.delete(&ids[..1], 0);
    w.pass(3 * DAY);
    // The listing of the index says more follow and gives no token: it was not read to its end.
    w.c.bucket.quirks(|q| {
        q.list_page_size = Some(1);
        q.list_drops_token = true;
    });
    queued(&w.request(&ids[1..2], HELD));
    let (from, asked) = (w.requests(), w.purge.asked().len());
    let run = w.run();
    assert_eq!(run.end, RemovalEnd::Unreachable);
    assert_eq!(w.writes(from), none());
    assert_eq!(w.purge.asked().len(), asked, "the purge does not run over a listing that is not whole");
    assert_eq!(w.pending_ids(), ids[1..2]);
    // With nothing queued too: a run that only purges.
    w.removals().cancel(w.removals().pending().unwrap()[0].row_id).unwrap();
    assert_eq!(w.run().end, RemovalEnd::Unreachable);
    assert_eq!(w.purge.asked().len(), asked);
    w.c.bucket.quirks(|q| q.list_drops_token = false);
    assert_eq!(w.run().end, RemovalEnd::Done);
    assert_eq!(w.purge.asked().len(), asked + 1);
}

#[test]
fn a_delete_killed_at_any_request_ends_the_same_after_the_next_run() {
    at_every_request(
        false,
        |w| {
            let ids = w.backup(3);
            w.pass(HOUR);
            queued(&w.request(&ids[..2], HELD));
            ids
        },
        |w, stop| {
            let _ = w.removals().run(true, stop);
        },
        |w, ids, said| {
            let view = w.view();
            for id in &ids[..2] {
                let x = view.of_id(id);
                assert!(x.deleted(), "{said}");
                let distinct: BTreeSet<(i64, i64)> = x.tombstones.iter().map(|t| (t.at_ms, t.purge_after_ms)).collect();
                assert_eq!(distinct.len(), 1, "{said}: one tombstone, however often its line was stored");
                let t = x.tombstone.unwrap();
                assert_eq!(t.purge_after_ms - t.at_ms, 30 * DAY, "{said}");
            }
            assert!(!view.of_id(&ids[2]).deleted(), "{said}: what was not chosen is live");
            assert!(view.of_id(&ids[2]).tombstones.is_empty(), "{said}");
            assert!(ids.iter().all(|id| w.both(id)), "{said}: nothing is erased");
            assert_eq!(w.erases(), 0, "{said}");
            assert_eq!(w.removed_places(), World::places(&ids[..2]), "{said}");
            assert!(w.removals().pending().unwrap().is_empty(), "{said}");
            assert!(w.graves().is_empty(), "{said}");
            let (version, raised) = w.marker();
            assert_eq!(version, 2, "{said}");
            assert!(raised.is_some(), "{said}");
        },
    );
}

/// A bucket that stops answering at any request, with the phone's files left as the run made them (no kill): each step is
/// safe to repeat, no tombstone is written twice and no request is lost.
#[test]
fn a_delete_whose_bucket_fails_at_any_request_is_finished_by_the_next_run() {
    let mut at = 1;
    loop {
        let w = World::new();
        let ids = w.backup(3);
        w.pass(HOUR);
        queued(&w.request(&ids[..2], HELD));
        let mut first = None;
        let failed = w.failing_from(at, || first = Some(w.run()));
        let said = format!("failing from request {at}");
        if failed {
            assert_ne!(first.unwrap().end, RemovalEnd::Busy, "{said}");
            // Whatever the first run got done, nothing of the request is lost before the next one.
            let (waiting, view) = (w.pending_ids(), w.view());
            assert!(ids[..2].iter().all(|id| waiting.contains(id) || view.of_id(id).deleted()), "{said}: an id is queued or deleted");
            let again = w.run();
            assert_eq!((again.end, again.waiting), (RemovalEnd::Done, 0), "{said}");
        }
        let view = w.view();
        for id in &ids[..2] {
            let x = view.of_id(id);
            assert!(x.deleted(), "{said}");
            assert_eq!(x.tombstones.iter().map(|t| (t.at_ms, t.purge_after_ms)).collect::<BTreeSet<_>>().len(), 1, "{said}: one tombstone");
        }
        assert!(view.of_id(&ids[2]).tombstones.is_empty(), "{said}");
        assert_eq!(w.removed_places(), World::places(&ids[..2]), "{said}");
        assert!(w.removals().pending().unwrap().is_empty() && w.graves().is_empty(), "{said}");
        assert_eq!(w.marker().0, 2, "{said}");
        assert_eq!(w.erases(), 0, "{said}");
        if !failed {
            assert!(at > 3);
            return;
        }
        at += 1;
    }
}

// ------------------------------------------------------------------------------------------------------------ a put back

#[test]
fn a_put_back_looks_at_both_objects_writes_the_thumbnail_and_then_an_entry_later_than_the_tombstone() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&ids[..1], 30);
    let t = w.winner(&ids[0]);
    let thumb = w.c.bucket.get(&format!("t/{}", ids[0])).unwrap();
    w.pass(HOUR);
    let from = w.requests();
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    // (Looking up the tombstone that was seen read the list; the request itself reached nothing.)
    let asked = w.requests();
    assert!(w.c.bucket.requests()[from..].iter().all(|r| r.method == Method::Get));
    let run = w.run();
    assert_eq!((run.end, run.put_back), (RemovalEnd::Done, 1));
    assert_eq!(w.writes(asked), ["PUT t/", "PUT x/"]);
    let mine: Vec<_> = w.c.bucket.requests().into_iter().skip(asked).collect();
    let put = mine.iter().position(|r| r.method == Method::Put).unwrap();
    assert!(mine[..put].iter().any(|r| r.method == Method::Head && r.key == format!("o/{}", ids[0])));
    assert!(mine[..put].iter().any(|r| r.method == Method::Head && r.key == format!("t/{}", ids[0])));
    let x = w.view().of_id(&ids[0]);
    assert!(!x.deleted());
    assert!(x.latest_entry_at.unwrap() > t.at_ms);
    assert!(within_a_minute(x.latest_entry_at.unwrap(), w.bucket_now()));
    assert_eq!(w.c.bucket.get(&format!("t/{}", ids[0])).unwrap(), thumb);
    assert!(w.removed_places().is_empty());
    assert!(w.removals().pending().unwrap().is_empty());
    // The purge is never handed it as something to erase, however long after.
    w.pass(100 * DAY);
    w.run();
    w.run();
    assert!(w.purge.asked().iter().all(|a| !a.purgeable.contains(&ids[0])));
    assert!(w.both(&ids[0]));
    assert_eq!(w.erases(), 0);
}

#[test]
fn a_put_back_of_an_original_that_is_gone_writes_nothing() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    w.c.bucket.remove(&format!("o/{}", ids[0]));
    let from = w.requests();
    let run = w.run_without_purge();
    assert_eq!((run.erased_before, run.put_back), (1, 0));
    assert_eq!(w.writes(from), none());
    assert!(w.view().of_id(&ids[0]).deleted());
    assert_eq!(w.removed_places(), World::places(&ids));
    assert!(w.removals().pending().unwrap().is_empty());
}

#[test]
fn a_put_back_whose_thumbnail_is_gone_writes_an_empty_one() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    w.c.bucket.remove(&format!("t/{}", ids[0]));
    assert_eq!(w.run().put_back, 1);
    assert_eq!(w.c.open_thumb(&ids[0]).len(), 0);
    assert!(!w.view().of_id(&ids[0]).entry.unwrap().thumbnail);
}

#[test]
fn a_put_back_while_the_bucket_does_not_answer_for_an_object_waits() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    let down = Arc::new(AtomicBool::new(true));
    let on = down.clone();
    w.c.bucket.inject(usize::MAX, Fault::status(500, "InternalError"), move |r| on.load(Ordering::SeqCst) && r.method == Method::Head && r.key.starts_with("o/"));
    let from = w.requests();
    let run = w.run_without_purge();
    assert_eq!((run.put_back, run.waiting), (0, 1));
    assert_eq!(w.writes(from), none());
    let row = &w.removals().pending().unwrap()[0];
    assert!(!row.items[0].claimed, "it is a cancel's to take out again");
    down.store(false, Ordering::SeqCst);
    assert_eq!(w.run().put_back, 1);
}

#[test]
fn a_put_back_copies_back_an_original_that_was_only_hidden() {
    let w = World::versioned();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    let name = format!("o/{}", ids[0]);
    let bytes = w.c.bucket.get(&name).unwrap();
    // Another purger whose key could not erase hid the name: the bytes are a version still.
    assert_eq!(w.c.bucket.door().send(Call::new(Method::Delete, Some(&name))).unwrap().status, 204);
    assert!(!w.has(&name));
    w.pass(HOUR);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    assert_eq!(w.run().put_back, 1);
    assert_eq!(w.c.bucket.get(&name).unwrap(), bytes);
    assert!(!w.view().of_id(&ids[0]).deleted());
}

#[test]
fn a_put_back_over_a_tombstone_that_is_not_the_one_seen_writes_nothing() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    let seen = w.winner(&ids[0]);
    // Erased now on another device meanwhile.
    w.put_segment(&[del(&ids[0], seen.at_ms + 5, seen.at_ms + 5)]);
    let from = w.requests();
    queued(&w.removals().request(&ids, RemovalMode::PutBack, &seen_of(&seen)));
    let run = w.run_without_purge();
    assert_eq!(run.erased_elsewhere, 1);
    assert_eq!(w.writes(from), none());
    assert!(w.view().of_id(&ids[0]).deleted());
}

#[test]
fn a_put_back_a_day_past_its_time_is_too_late() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 7);
    let seen = w.winner(&ids[0]);
    w.pass(8 * DAY + 2 * HOUR);
    let from = w.requests();
    queued(&w.removals().request(&ids, RemovalMode::PutBack, &seen_of(&seen)));
    let run = w.run_without_purge();
    assert_eq!(run.too_late, 1);
    assert_eq!(w.writes(from), none());
    assert!(w.view().of_id(&ids[0]).deleted());
}

#[test]
fn an_item_put_back_whose_original_is_gone_at_the_next_look_is_hidden_again() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    assert_eq!(w.run().put_back, 1);
    assert!(!w.view().of_id(&ids[0]).deleted());
    // A purge elsewhere was at its erase while the entry was written.
    w.c.bucket.remove(&format!("o/{}", ids[0]));
    w.pass(HOUR);
    let told = (w.told.deleted.lock().unwrap().len(), w.told.gone.lock().unwrap().len());
    let run = w.run();
    assert_eq!(run.erased_before, 1);
    let t = w.winner(&ids[0]);
    assert!(w.view().of_id(&ids[0]).deleted());
    assert_eq!(t.at_ms, t.purge_after_ms, "due at once");
    assert_eq!(w.removed_places(), World::places(&ids));
    // As Kotlin: the rest of the device is told of neither (its next read of the list finds it out).
    assert_eq!((w.told.deleted.lock().unwrap().len(), w.told.gone.lock().unwrap().len()), told);
    // Looked at and done with: a later run asks nothing more about it.
    let from = w.requests();
    w.run_without_purge();
    assert_eq!(w.requests(), from);
}

#[test]
fn a_put_back_killed_at_any_request_ends_the_same_after_the_next_run() {
    at_every_request(
        false,
        |w| {
            let ids = w.backup(2);
            w.pass(HOUR);
            w.delete(&ids[..1], 30);
            w.pass(HOUR);
            queued(&w.request_over(&ids[0], RemovalMode::PutBack));
            ids
        },
        |w, stop| {
            let _ = w.removals().run(true, stop);
        },
        |w, ids, said| {
            let x = w.view().of_id(&ids[0]);
            assert!(!x.deleted(), "{said}");
            assert!(x.latest_entry_at.unwrap() > x.tombstone.unwrap().at_ms, "{said}");
            assert!(ids.iter().all(|id| w.both(id)), "{said}");
            assert!(w.removed_places().is_empty(), "{said}");
            assert!(w.removals().pending().unwrap().is_empty(), "{said}");
            assert_eq!(w.erases(), 0, "{said}");
        },
    );
}

#[test]
fn one_wrong_not_found_never_hides_an_item_or_empties_its_thumbnail() {
    let w = World::new();
    let ids = w.backup(1);
    let (o, t) = (format!("o/{}", ids[0]), format!("t/{}", ids[0]));
    let thumb = w.c.bucket.get(&t).unwrap();
    w.pass(HOUR);
    w.delete(&ids, 30);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    let not_found_once = |name: &str| {
        let name = name.to_owned();
        w.c.bucket.inject(1, Fault::status(404, "NoSuchKey"), move |r| r.method == Method::Head && r.key == name);
    };
    // Before the put back: the original, then the thumbnail, each answered "not found" once while the listing still shows it.
    for name in [&o, &t] {
        not_found_once(name);
        let from = w.requests();
        let run = w.run_without_purge();
        assert_eq!(run.erased_before, 0, "{name}: not taken for erased");
        assert_eq!(run.waiting, 1, "{name}: it waits for a run that gets an answer");
        assert_eq!(w.writes(from), none(), "{name}: nothing was written");
    }
    assert_eq!(w.run().put_back, 1);
    assert_eq!(w.c.bucket.get(&t).unwrap(), thumb);
    assert!(w.view().of_id(&ids[0]).entry.unwrap().thumbnail);
    // After it, at the second look: the same wrong answer hides nothing, and the look is made again by the next run.
    for name in [&o, &t] {
        w.pass(HOUR);
        not_found_once(name);
        let from = w.requests();
        let run = w.run();
        assert_eq!(run.erased_before, 0, "{name}");
        assert_eq!(w.writes(from), none(), "{name}: no tombstone, no empty thumbnail");
        assert!(!w.view().of_id(&ids[0]).deleted(), "{name}");
    }
    assert_eq!(w.c.bucket.get(&t).unwrap(), thumb);
    assert!(w.removed_places().is_empty());
    w.pass(100 * DAY);
    w.run();
    assert!(w.both(&ids[0]));
}

/// A put back of one deleted item waits; `scene` is run with the name the bucket is to answer wrongly for, before the put
/// back (original, then thumbnail) and at the second look after it. Nothing may be hidden, emptied or written in any.
fn wrong_answers_hide_nothing(w: &World, ids: &[String], wrong: &dyn Fn(&str)) {
    let (o, t) = (format!("o/{}", ids[0]), format!("t/{}", ids[0]));
    let thumb = w.c.bucket.get(&t).unwrap();
    for name in [&o, &t] {
        wrong(name);
        let from = w.requests();
        let run = w.run_without_purge();
        assert_eq!(run.erased_before, 0, "{name}: not taken for erased");
        assert_eq!(w.writes(from), none(), "{name}: nothing was written");
        assert_eq!(w.removals().pending().unwrap().len(), 1, "{name}: the put back waits");
    }
    wrong("-");
    assert_eq!(w.run().put_back, 1);
    for name in [&o, &t] {
        w.pass(HOUR);
        wrong(name);
        let from = w.requests();
        let run = w.run();
        assert_eq!(run.erased_before, 0, "{name}");
        assert_eq!(w.writes(from), none(), "{name}: no tombstone, no empty thumbnail");
        assert!(!w.view().of_id(&ids[0]).deleted(), "{name}");
    }
    wrong("-");
    w.pass(HOUR);
    w.run();
    assert!(w.both(&ids[0]) && !w.view().of_id(&ids[0]).deleted());
    assert_eq!(w.c.bucket.get(&t).unwrap(), thumb);
    assert!(w.removed_places().is_empty());
}

#[test]
fn a_not_found_beside_a_listing_that_fails_hides_nothing_before_or_after_a_put_back() {
    for (status, error) in [(500, "InternalError"), (403, "AccessDenied")] {
        let w = World::new();
        let ids = w.backup(1);
        w.pass(HOUR);
        w.delete(&ids, 30);
        queued(&w.request_over(&ids[0], RemovalMode::PutBack));
        let name = Arc::new(Mutex::new("-".to_owned()));
        let (head, list) = (name.clone(), name.clone());
        w.c.bucket.inject(100_000, Fault::status(404, "NoSuchKey"), move |r| r.method == Method::Head && r.key == *head.lock().unwrap());
        w.c.bucket.inject(100_000, Fault::status(status, error), move |r| r.method == Method::Get && r.has("list-type") && r.param("prefix").is_some_and(|p| p == *list.lock().unwrap()));
        wrong_answers_hide_nothing(&w, &ids, &|n| *name.lock().unwrap() = n.to_owned());
    }
}

#[test]
fn a_not_found_beside_a_listing_page_that_is_cut_short_hides_nothing() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    let name = Arc::new(Mutex::new("-".to_owned()));
    let (head, list, bucket) = (name.clone(), name.clone(), w.c.bucket.clone());
    w.c.bucket.inject(100_000, Fault::status(404, "NoSuchKey"), move |r| r.method == Method::Head && r.key == *head.lock().unwrap());
    // The listing of that one name answers a page with no key on it that says more follow.
    w.c.bucket.on_request(move |r| {
        let cut = r.method == Method::Get && r.has("list-type") && r.param("prefix").is_some_and(|p| p == *list.lock().unwrap());
        bucket.quirks(|q| q.list_page_size = cut.then_some(0));
    });
    wrong_answers_hide_nothing(&w, &ids, &|n| *name.lock().unwrap() = n.to_owned());
}

#[test]
fn a_marker_that_reads_back_as_two_under_another_code_writes_no_tombstone() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.request(&ids, HELD);
    let other_code = common::s3::code_of(77);
    assert_ne!(other_code, w.c.code);
    let theirs = repo::repo_json_of(&other_code, 2, Some(w.bucket_now())).unwrap();
    // Another device set the bucket up anew between this run's write and its read back: a 2, and not this code's.
    let (bucket, written, other) = (w.c.bucket.clone(), AtomicBool::new(false), theirs.clone());
    w.c.bucket.on_request(move |r| {
        if r.key == "repo.json" && r.method == Method::Put {
            written.store(true, Ordering::SeqCst);
        } else if r.key == "repo.json" && r.method == Method::Get && written.load(Ordering::SeqCst) {
            bucket.put("repo.json", &other);
        }
    });
    let from = w.requests();
    let run = w.run();
    w.c.bucket.clear_on_request();
    assert_eq!(run.end, RemovalEnd::WaitingForMarker);
    assert_eq!(w.writes(from), ["PUT re"]);
    assert!(w.graves().is_empty(), "no line under a marker that is another code's");
    assert!(!w.view().of_id(&ids[0]).deleted());
    assert_eq!(w.c.bucket.get("repo.json").unwrap(), theirs);
    assert_eq!(w.removals().pending().unwrap().len(), 1, "the request waits");
    assert!(w.removals().pending().unwrap()[0].items[0].wrote.is_none());
    assert!(w.purge.asked().is_empty());
}

#[test]
fn each_segment_is_read_with_the_time_the_list_gives_for_its_own_object() {
    let w = World::new();
    let ids = w.backup(1);
    let first = w.c.segments();
    assert_eq!(first.len(), 1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    let listed: BTreeMap<String, i64> = w.c.client().list_page("x/", 1000, None).unwrap().keys.into_iter().map(|k| (k.key, k.modified_ms.unwrap())).collect();
    assert_eq!(listed.len(), 2);
    let (entries_at, tombstone_at) = (listed[&first[0]], *listed.iter().find(|(k, _)| **k != first[0]).unwrap().1);
    assert!(tombstone_at >= entries_at + HOUR, "the two were stored an hour apart");
    let read = w.c.index().read_whole().unwrap();
    let at = |with_tombstone: bool| read.segments_at.iter().filter(|s| s.segment.tombstones.is_empty() != with_tombstone).map(|s| s.modified_ms).collect::<Vec<_>>();
    assert_eq!((at(false), at(true)), (vec![entries_at], vec![tombstone_at]));
}

#[test]
fn a_put_back_in_the_last_hour_of_its_day_is_too_late() {
    // The purge of any device may start a whole day after the purge time: a put back is not begun so close to it that its
    // thumbnail could land between that purge's last look and its erase of the original.
    for (past, allowed) in [(DAY - HOUR - MINUTE, true), (DAY - HOUR + MINUTE, false)] {
        let w = World::new();
        let ids = w.backup(1);
        w.pass(HOUR);
        w.delete(&ids, 7);
        let seen = w.winner(&ids[0]);
        w.pass(seen.purge_after_ms - w.bucket_now() + past);
        let from = w.requests();
        queued(&w.removals().request(&ids, RemovalMode::PutBack, &seen_of(&seen)));
        let run = w.run_without_purge();
        assert_eq!((run.put_back, run.too_late), if allowed { (1, 0) } else { (0, 1) }, "{past}");
        assert_eq!(w.view().of_id(&ids[0]).deleted(), !allowed, "{past}");
        if !allowed {
            assert_eq!(w.writes(from), none());
        }
    }
}

#[test]
fn a_put_back_asked_in_time_holds_the_item_on_this_phone_until_it_is_written() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&ids, 7);
    let seen = w.winner(&ids[0]);
    // Asked for on the last held day, with no network: it waits in the queue.
    w.pass(6 * DAY);
    queued(&w.removals().request(&ids[..1], RemovalMode::PutBack, &seen_of(&seen)));
    assert_eq!(w.removals().pending_put_backs().unwrap(), ids[..1], "a screen shows it as waiting, not as back");
    assert!(w.removals().pending().unwrap()[0].items[0].holds);
    // Three days on the phone is online again, and the bucket does not answer for the original at first.
    w.pass(3 * DAY);
    let down = Arc::new(AtomicBool::new(true));
    let (on, name) = (down.clone(), format!("o/{}", ids[0]));
    w.c.bucket.inject(usize::MAX, Fault::status(500, "InternalError"), move |r| on.load(Ordering::SeqCst) && r.method == Method::Head && r.key == name);
    let first = w.run();
    assert_eq!((first.end, first.waiting, first.too_late), (RemovalEnd::Done, 1, 0));
    let asked = w.purge.last();
    assert_eq!(asked.purgeable, ids[1..], "the other one, due for a day, is the purge's");
    assert!(asked.already.contains(&ids[0]), "the one the user asked to keep is not: its put back still waits");
    down.store(false, Ordering::SeqCst);
    let second = w.run();
    assert_eq!(second.put_back, 1, "written late, because it was asked for in time and its objects are still there");
    assert!(w.removals().pending_put_backs().unwrap().is_empty());
    assert!(!w.view().of_id(&ids[0]).deleted());
    w.pass(100 * DAY);
    w.run();
    assert!(!w.purge.last().purgeable.contains(&ids[0]));
    assert!(w.both(&ids[0]));
}

#[test]
fn a_put_back_asked_in_time_whose_objects_another_phone_erased_says_so() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 7);
    let seen = w.winner(&ids[0]);
    w.pass(6 * DAY);
    queued(&w.removals().request(&ids, RemovalMode::PutBack, &seen_of(&seen)));
    w.pass(3 * DAY);
    // Another phone's purge got there first.
    w.c.bucket.remove(&format!("o/{}", ids[0]));
    w.c.bucket.remove(&format!("t/{}", ids[0]));
    let from = w.requests();
    let run = w.run();
    assert_eq!((run.erased_before, run.put_back), (1, 0));
    assert_eq!(w.writes(from), none());
    assert!(w.view().of_id(&ids[0]).deleted());
    assert!(w.removals().pending().unwrap().is_empty());
}

#[test]
fn a_second_request_for_an_id_that_still_waits_is_refused() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&ids[..1], 30);
    let seen = w.winner(&ids[0]);
    let back = queued(&w.removals().request(&ids[..1], RemovalMode::PutBack, &seen_of(&seen)));
    // A delete of the same id before the put back was applied: both would be judged against one reading of the list.
    assert_eq!(w.request(&ids, HELD), Asked::Refused { why: None, already_asked: ids[..1].to_vec() }, "the screen is told which ids wait");
    assert!(refused(&w.removals().request(&ids[..1], RemovalMode::EraseNow, &seen_of(&seen))));
    assert_eq!(w.pending_ids(), ids[..1], "nothing of the refused requests was saved");
    // The way to change one's mind is the cancel, and then the new request.
    assert_eq!(w.removals().cancel(back).unwrap(), 1);
    queued(&w.request(&ids, HELD));
    assert!(refused(&w.request(&ids[1..], RemovalMode::Remove { hold_days: 7 })), "the same again is refused too");
    let run = w.run();
    assert_eq!(run.marked, 2, "the one deleted now, and the one deleted before whose put back was cancelled");
    assert!(w.view().of_id(&ids[0]).deleted() && w.view().of_id(&ids[1]).deleted());
    // Once a run has settled an id it can be asked about again.
    queued(&w.request_over(&ids[1], RemovalMode::PutBack));
}

#[test]
fn a_put_back_is_looked_at_once_more_by_the_next_run_and_then_no_more() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    assert_eq!(w.run_without_purge().put_back, 1);
    assert_eq!(w.records().put_backs().unwrap(), ids, "on record in the run that made it");
    let from = w.requests();
    assert_eq!(w.run_without_purge().end, RemovalEnd::Done);
    let looks: Vec<String> = w.c.bucket.requests().iter().skip(from).filter(|r| r.method == Method::Head).map(|r| r.key.clone()).collect();
    assert_eq!(looks, [format!("o/{}", ids[0]), format!("t/{}", ids[0])], "its two objects are looked at again");
    assert_eq!(w.writes(from), none());
    assert!(w.records().put_backs().unwrap().is_empty(), "then the record goes");
    let from = w.requests();
    w.run_without_purge();
    assert_eq!(w.requests(), from, "and a later run asks nothing more");
}

#[test]
fn a_put_back_found_too_late_is_not_the_purges_in_the_run_that_says_so() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&ids, 7);
    w.pass(9 * DAY);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    assert!(!w.removals().pending().unwrap()[0].items[0].holds, "asked too late to hold it");
    let run = w.run();
    assert_eq!((run.too_late, run.waiting), (1, 0));
    let asked = w.purge.last();
    assert!(asked.already.contains(&ids[0]), "the user is told of it before a later run erases it");
    assert_eq!(asked.purgeable, ids[1..]);
    w.run();
    let mut both = ids.clone();
    both.sort();
    assert_eq!(w.purge.last().purgeable, both, "the run after it may");
}

#[test]
fn a_put_back_asked_while_a_run_is_going_is_not_the_purges_in_that_run() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 7);
    w.pass(9 * DAY);
    let seen = w.winner(&ids[0]);
    // The screen's request lands after the run read its queue: at the run's second read of the list.
    let (screen, reads, segments, asked) = (w.removals(), AtomicUsize::new(0), w.c.segments().len(), ids.clone());
    w.c.bucket.on_request(move |r| {
        if r.method == Method::Get && r.key.starts_with("x/") && reads.fetch_add(1, Ordering::SeqCst) == segments {
            queued(&screen.request(&asked, RemovalMode::PutBack, &seen_of(&seen)));
        }
    });
    let run = w.run();
    w.c.bucket.clear_on_request();
    assert_eq!((run.end, run.waiting), (RemovalEnd::Done, 1));
    let handed = w.purge.last();
    assert!(handed.already.contains(&ids[0]) && handed.purgeable.is_empty(), "nothing is erased of an id with a put back in the queue");
}

// ------------------------------------------------------------------------------------------------------------ erase now

#[test]
fn erase_now_makes_an_item_due_and_nothing_of_it_goes_in_the_tap_or_in_the_run_that_wrote_it() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&ids, 30);
    let seen = w.winner(&ids[0]);
    w.pass(2 * DAY);
    let from = w.requests();
    queued(&w.removals().request(&ids[..1], RemovalMode::EraseNow, &seen_of(&seen)));
    assert_eq!(w.requests(), from);
    let run = w.run();
    assert_eq!(run.marked, 1);
    let t = w.winner(&ids[0]);
    assert_eq!(t.at_ms, t.purge_after_ms);
    assert!(t.at_ms > seen.at_ms);
    assert_eq!(w.purge.last().purgeable, none(), "not in the run that wrote it");
    assert!(w.told.gone.lock().unwrap().contains(&ids[0]), "its time has come: its saved copies go");
    w.pass(23 * HOUR);
    w.run();
    assert_eq!(w.purge.last().purgeable, none(), "not within the day");
    w.pass(2 * HOUR);
    w.run();
    assert_eq!(w.purge.last().purgeable, ids[..1], "a day on it is the purge's, and the other waits for its thirty days");
    assert_eq!(w.erases(), 0, "the writer itself erases nothing");
}

#[test]
fn erase_now_over_a_tombstone_that_is_not_the_one_seen_writes_nothing() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    let seen = w.winner(&ids[0]);
    queued(&w.removals().request(&ids, RemovalMode::PutBack, &seen_of(&seen)));
    assert_eq!(w.run().put_back, 1);
    // Put back meanwhile: the Erase now of the old screen does nothing.
    let from = w.requests();
    queued(&w.removals().request(&ids, RemovalMode::EraseNow, &seen_of(&seen)));
    let run = w.run();
    assert_eq!((run.marked, run.put_back_elsewhere), (0, 1));
    assert_eq!(w.writes(from), none());
    assert!(!w.view().of_id(&ids[0]).deleted());
}

// ------------------------------------------------------------------------------------------- what the purge is handed

#[test]
fn the_purge_is_handed_the_earlier_of_the_two_clocks() {
    for behind in ["phone", "bucket"] {
        let w = World::new();
        let ids = w.backup(1);
        w.pass(HOUR);
        w.delete(&ids, 7);
        // One clock says nine days on, the other only two.
        let (bucket, phone) = if behind == "phone" { (9 * DAY, 2 * DAY) } else { (2 * DAY, 9 * DAY) };
        w.c.bucket.set_now_ms(w.bucket_now() + bucket);
        w.phone_off(phone);
        w.run();
        let asked = w.purge.last();
        let earlier = w.bucket_now().min(w.c.clock.now_ms());
        assert!(within_a_minute(asked.clock_ms.unwrap(), earlier), "{behind}: {:?} is not {earlier}", asked.clock_ms);
        assert_eq!(asked.purgeable, none(), "{behind}: nine days by one clock is two by the other");
    }
}

#[test]
fn the_purge_is_handed_the_marker_with_the_time_this_run_raised_it_at() {
    let w = World::new();
    let ids = w.backup(1);
    // Due long ago by its own line, written by another device, under a marker this run raises.
    w.put_segment(&[del(&ids[0], T0 + 10 * DAY, T0 + 10 * DAY)]);
    w.pass(100 * DAY);
    w.run();
    let (version, raised) = w.marker();
    assert_eq!(version, 2);
    assert!(within_a_minute(raised.unwrap(), w.bucket_now()));
    let asked = w.purge.last();
    assert_eq!(asked.marker, Some(gcb_core::repo::Marker::Accepted { version: 2, raised_ms: raised }), "the purge waits a day from this");
    assert_eq!(asked.segments, 2, "and each segment read, with its time");
    // The raise time is written once: a later run leaves it.
    w.pass(23 * HOUR);
    w.run();
    assert_eq!(w.marker(), (2, raised));
}

#[test]
fn a_marker_that_says_two_with_no_raise_time_is_given_one_before_the_purge() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 0);
    w.c.bucket.put("repo.json", format!("{{\"gcb\":2,\"check\":\"{}\"}}", repo::check(&w.c.code)).as_bytes());
    w.pass(50 * DAY);
    w.run();
    let (version, raised) = w.marker();
    assert_eq!(version, 2);
    assert!(within_a_minute(raised.unwrap(), w.bucket_now()));
    assert_eq!(w.purge.last().marker, Some(gcb_core::repo::Marker::Accepted { version: 2, raised_ms: raised }));
}

#[test]
fn what_the_purge_found_is_kept_and_told_and_nothing_of_a_paused_one_is() {
    let w = World::new();
    let ids = w.backup(4);
    w.pass(HOUR);
    w.delete(&ids, 0);
    w.pass(3 * DAY);
    let kept = w.winner(&ids[1]);
    // Paused: nothing is recorded and nobody is told.
    w.purge.answer(PurgeResult { paused: Some(PurgePause::Marker), erased: vec![ids[0].clone()], ..PurgeResult::default() });
    let gone = w.told.gone.lock().unwrap().len();
    let run = w.run();
    assert_eq!(run.purge.as_ref().unwrap().paused, Some(PurgePause::Marker));
    assert!(w.records().erased().unwrap().is_empty());
    assert_eq!(w.told.gone.lock().unwrap().len(), gone);
    // Found: one erased, one kept, and this key cannot erase a version.
    w.purge.answer(PurgeResult { erased: vec![ids[0].clone()], kept: BTreeMap::from([(ids[1].clone(), kept.clone())]), cannot_erase: true, hidden: 1, requests: 2, ..PurgeResult::default() });
    let run = w.run();
    assert_eq!(run.purge.as_ref().unwrap().erased, ids[..1]);
    assert_eq!(w.told.gone.lock().unwrap()[gone..], ids[..1], "its saved copies go");
    let asked = w.purge.last();
    assert!(!asked.cannot_erase && asked.already.is_empty());
    assert_eq!(asked.purgeable, { let mut all = ids.clone(); all.sort(); all });
    // The next run asks nothing about what is gone, and says what it knows of the key.
    w.run();
    let next = w.purge.last();
    assert_eq!(next.already, BTreeSet::from([ids[0].clone()]));
    assert!(next.cannot_erase, "known before this run");
    assert!(!next.purgeable.contains(&ids[0]));
    assert_eq!(w.records().kept_under(&ids[1]).unwrap(), Some(kept.clone()));
    assert!(!w.records().cannot_erase(KEY_ID).unwrap(), "the answer of that run said the key can erase");
    assert!(!w.records().cannot_erase("another key").unwrap());
    // Kept is on record: it can be put back however long after, over the tombstone it was kept under.
    w.purge.answer(PurgeResult { kept: BTreeMap::from([(ids[1].clone(), kept.clone())]), ..PurgeResult::default() });
    w.run();
    w.pass(30 * DAY);
    queued(&w.removals().request(&ids[1..2], RemovalMode::PutBack, &seen_of(&kept)));
    w.purge.answer(PurgeResult { kept: BTreeMap::from([(ids[1].clone(), kept.clone())]), ..PurgeResult::default() });
    let run = w.run();
    assert_eq!((run.put_back, run.too_late), (1, 0));
    assert!(!w.view().of_id(&ids[1]).deleted());
    // And one that was not kept is too late by then.
    queued(&w.request_over(&ids[2], RemovalMode::PutBack));
    assert_eq!(w.run().too_late, 1);
    // A live id is no longer on record as kept.
    w.run();
    assert_eq!(w.records().kept_under(&ids[1]).unwrap(), None);
}

#[test]
fn a_purge_of_many_ids_is_asked_to_list_the_versions_whole() {
    let w = World::new();
    let ids = w.backup(52);
    w.pass(HOUR);
    w.delete(&ids[..50], 0);
    w.pass(3 * DAY);
    w.run();
    assert!(!w.purge.last().preload, "fifty ids are asked about one by one");
    w.delete(&ids[50..51], 0);
    w.pass(3 * DAY);
    w.purge.answer(PurgeResult { erased: vec![ids[0].clone()], ..PurgeResult::default() });
    w.run();
    assert!(w.purge.last().preload, "fifty-one are not");
    // One of them is on record as gone by now: it does not count.
    w.run();
    assert!(!w.purge.last().preload);
}

#[test]
fn a_purge_that_fails_ends_the_run_with_nothing_recorded() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    queued(&w.request(&ids, RemovalMode::Remove { hold_days: 0 }));
    w.purge.fails.store(true, Ordering::SeqCst);
    let run = w.run();
    assert_eq!(run.end, RemovalEnd::Unreachable);
    assert!(run.purge.is_none());
    assert_eq!(run.marked, 1, "what was written before it is settled all the same");
    assert!(w.records().erased().unwrap().is_empty());
    assert!(w.running.try_enter(), "and the flag is given back");
}

// ------------------------------------------------------------------------------------------------------------ back up again

#[test]
fn back_up_again_sends_a_new_copy_later_than_the_tombstone_at_once() {
    let w = World::new();
    let ids = w.backup(2);
    let source = w.source(&ids[0]);
    w.pass(HOUR);
    w.delete(&ids[..1], 0);
    w.pass(3 * DAY);
    // The purge took it.
    w.c.bucket.remove(&format!("o/{}", ids[0]));
    w.c.bucket.remove(&format!("t/{}", ids[0]));
    let t = w.winner(&ids[0]);
    assert!(!w.removals().back_up_again("no such file").unwrap(), "a key the ledger has no removed row of");
    assert!(w.removals().back_up_again(&source.key).unwrap());
    assert!(w.removals().back_up_again(&source.key).unwrap(), "asked twice it is still so");
    // The phone's clock is far behind: the entry is later than the tombstone all the same.
    w.phone_off(-300 * DAY);
    let from = w.requests();
    assert_eq!(w.c.run(&w.c.target(), &[source]).end, BackupEnd::Complete);
    let mine: Vec<String> = w.c.bucket.requests().iter().skip(from).filter(|r| r.method == Method::Put).map(|r| r.key.chars().take(2).collect()).collect();
    assert_eq!(mine, ["t/", "o/", "x/"], "the thumbnail, the original, and its segment at once");
    let x = w.view().of_id(&ids[0]);
    assert!(!x.deleted());
    assert!(x.latest_entry_at.unwrap() > t.at_ms);
    assert!(w.both(&ids[0]));
    assert!(w.removed_places().is_empty());
    // And the purge is not handed the new copy, now or later.
    w.phone_off(300 * DAY);
    w.pass(40 * DAY);
    w.run();
    assert!(!w.purge.last().purgeable.contains(&ids[0]));
}

// ------------------------------------------------------------------------------------------------------------ the journal

#[test]
fn a_tombstone_a_killed_removal_left_in_the_journal_is_stored_by_the_writers_next_run_under_a_marker_it_raised() {
    let w = World::new();
    let ids = w.backup(1);
    // What a removal killed before its segment leaves.
    let t = tombstone(&ids[0], w.bucket_now() + 5, w.bucket_now() + 5);
    w.c.index().bury(&t).unwrap();
    assert_eq!(w.graves(), [t.clone()], "it is there after a restart");
    w.backup(1);
    assert!(!w.view().of_id(&ids[0]).deleted(), "a run's own segment does not carry it");
    assert_eq!(w.graves(), [t.clone()]);
    assert_eq!(w.marker().0, 1);
    let from = w.requests();
    assert_eq!(w.run_without_purge().end, RemovalEnd::Done);
    assert_eq!(w.writes(from), ["PUT re", "PUT x/"]);
    assert_eq!(w.winner(&ids[0]), t);
    assert!(w.graves().is_empty());
}

#[test]
fn a_tombstone_no_writer_may_write_is_never_put_in_the_journal() {
    let w = World::new();
    let id = "ab".repeat(32);
    for bad in [tombstone("repo.json", 5, 5), tombstone(&"AB".repeat(32), 5, 5), tombstone(&id, -1, 5), tombstone(&id, 9, 8), tombstone(&id, i64::MAX - 1, i64::MAX), tombstone(&id, i64::MAX, i64::MAX)] {
        assert!(w.c.index().bury(&bad).is_err(), "{bad:?}");
    }
    assert!(w.graves().is_empty());
    assert!(w.c.index().bury(&tombstone(&id, i64::MAX - 2, i64::MAX)).is_ok());
}

#[test]
fn what_a_phone_saw_as_two_it_never_writes_as_less() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    assert_eq!(w.c.state().format(), 2);
    w.c.bucket.remove("repo.json");
    for name in w.c.segments() {
        w.c.bucket.remove(&name);
    }
    w.backup(1);
    assert_eq!(w.marker().0, 2);
}

#[test]
fn a_put_back_and_many_tombstones_are_stored_in_segments_of_256_lines_with_the_entries_first() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    // 300 tombstones of ids no entry names wait in the journal beside it.
    for n in 0..300 {
        w.c.index().bury(&tombstone(&format!("{:064x}", n + 1), T0 + DAY, T0 + 2 * DAY)).unwrap();
    }
    let before = w.c.segments().len();
    assert_eq!(w.run().put_back, 1);
    assert_eq!(w.c.segments().len(), before + 2, "301 lines are two segments");
    assert!(w.graves().is_empty());
    let read = w.c.index().read_whole().unwrap();
    assert_eq!((read.read.gaps.len(), read.read.duplicate_seqs, read.read.bad_lines), (0, 0, 0));
    let mut sizes: Vec<(usize, usize)> = read.segments_at.iter().map(|s| (s.segment.entries.len(), s.segment.tombstones.len())).filter(|(e, t)| e + t > 1).collect();
    sizes.sort();
    assert_eq!(sizes, [(0, 45), (1, 255)]);
    assert_eq!(read.view.deleted.len(), 300);
}

#[test]
fn a_segment_with_tombstones_is_its_first_line_its_entries_then_its_tombstones_with_no_line_end_after_the_last() {
    let w = World::new();
    w.backup(1);
    let entries = w.c.index_entries();
    let dead = [tombstone(&"a".repeat(64), T0, T0 + DAY), tombstone(&"b".repeat(64), T0 + 1, T0 + DAY)];
    let bytes = gcb_engine::backup::journal::segment_of(7, &entries, &dead);
    let text = String::from_utf8(bytes).unwrap();
    let lines: Vec<&str> = text.split('\n').collect();
    assert_eq!(lines.len(), 4, "no line end after the last line");
    assert!(lines[0].contains("\"seq\":7"));
    assert_eq!(lines[1], entries[0].to_json(true));
    assert_eq!(lines[2], del(&"a".repeat(64), T0, T0 + DAY));
    assert_eq!(lines[3], del(&"b".repeat(64), T0 + 1, T0 + DAY));
}

#[test]
fn a_segment_the_list_gives_no_time_for_is_read_as_written_before_any_time() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    assert!(w.c.index().read_whole().unwrap().segments_at.iter().all(|s| s.modified_ms > 0));
    w.c.bucket.quirks(|q| q.list_without_times = true);
    let read = w.c.index().read_whole().unwrap();
    assert!(!read.segments_at.is_empty());
    assert!(read.segments_at.iter().all(|s| s.modified_ms == i64::MIN), "so no version of an object reads as older than it");
}

// ------------------------------------------------------------------------------------------- a screen and a run at once

#[test]
fn an_undo_while_a_run_is_going_is_never_applied_by_that_run() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    let row = queued(&w.request(&ids, RemovalMode::Remove { hold_days: 0 }));
    // The screen's writer and the worker's are two objects over the same files; the Undo lands after the run read its queue.
    let (screen, undone) = (w.removals(), Arc::new(AtomicI64::new(-1)));
    let took = undone.clone();
    w.c.bucket.on_request(move |r| {
        if took.load(Ordering::SeqCst) < 0 && r.method == Method::Put && r.key == "repo.json" {
            took.store(screen.cancel(row).unwrap() as i64, Ordering::SeqCst);
        }
    });
    let run = w.run();
    w.c.bucket.clear_on_request();
    assert_eq!(undone.load(Ordering::SeqCst), 2, "the Undo was told it took both out");
    assert_eq!((run.end, run.marked), (RemovalEnd::Done, 0));
    assert!(ids.iter().all(|id| !w.view().of_id(id).deleted()), "no tombstone was written");
    assert!(w.graves().is_empty());
    assert!(w.removed_places().is_empty());
    assert!(w.removals().pending().unwrap().is_empty(), "and the run did not put the row back");
    // However long after: nothing of them is the purge's.
    w.pass(40 * DAY);
    w.run();
    assert_eq!(w.purge.last().purgeable, none());
    assert!(ids.iter().all(|id| w.both(id)));
}

#[test]
fn a_request_made_while_a_run_is_going_is_kept_for_the_next_run() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    w.request(&ids[..1], HELD);
    let (screen, asked, second) = (w.removals(), Arc::new(Mutex::new(None)), ids[1..].to_vec());
    let said = asked.clone();
    w.c.bucket.on_request(move |r| {
        let mut said = said.lock().unwrap();
        if said.is_none() && r.method == Method::Put && r.key == "repo.json" {
            *said = Some(screen.request(&second, HELD, &none_seen()));
        }
    });
    assert_eq!(w.run().marked, 1);
    w.c.bucket.clear_on_request();
    queued(asked.lock().unwrap().as_ref().unwrap());
    assert_eq!(w.pending_ids(), ids[1..], "the second request is still there");
    assert!(!w.view().of_id(&ids[1]).deleted());
    assert_eq!(w.run().marked, 1);
    assert!(w.view().of_id(&ids[1]).deleted());
}

#[test]
fn an_undo_after_the_line_was_recorded_takes_nothing_out_and_says_so() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    let row = queued(&w.request(&ids, HELD));
    let (screen, undone) = (w.removals(), Arc::new(AtomicI64::new(-1)));
    let took = undone.clone();
    w.c.bucket.on_request(move |r| {
        if took.load(Ordering::SeqCst) < 0 && r.method == Method::Put && r.key.starts_with("x/") {
            took.store(screen.cancel(row).unwrap() as i64, Ordering::SeqCst);
        }
    });
    assert_eq!(w.run().marked, 1);
    w.c.bucket.clear_on_request();
    assert_eq!(undone.load(Ordering::SeqCst), 0, "too late for a cancel: the screen asks for a put back");
    assert!(w.view().of_id(&ids[0]).deleted());
    assert_eq!(w.removed_places(), World::places(&ids));
}

#[test]
fn an_undo_of_a_put_back_that_has_started_takes_nothing_out() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    let row = queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    let (screen, undone) = (w.removals(), Arc::new(AtomicI64::new(-1)));
    let took = undone.clone();
    w.c.bucket.on_request(move |r| {
        if took.load(Ordering::SeqCst) < 0 && r.method == Method::Put && r.key.starts_with("t/") {
            took.store(screen.cancel(row).unwrap() as i64, Ordering::SeqCst);
        }
    });
    assert_eq!(w.run().put_back, 1);
    w.c.bucket.clear_on_request();
    assert_eq!(undone.load(Ordering::SeqCst), 0, "its thumbnail was being written: it is put back, and the cancel says it took nothing out");
    assert!(!w.view().of_id(&ids[0]).deleted());
    assert!(w.removals().pending().unwrap().is_empty());
}

#[test]
fn an_undo_kept_on_a_screen_never_names_a_later_request() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    let first = queued(&w.request(&ids[..1], HELD));
    assert_eq!(w.removals().cancel(first).unwrap(), 1);
    assert!(w.c.keep.get(QUEUE).is_none(), "the queue is empty, and its file gone");
    let second = queued(&w.request(&ids[1..], HELD));
    assert!(second > first);
    assert_eq!(w.removals().cancel(first).unwrap(), 0, "the old Undo takes nothing of the new request");
    assert_eq!(w.removals().pending().unwrap().len(), 1);
}

// ------------------------------------------------------------------------------------- a writer kept across other work

#[test]
fn a_writer_kept_across_a_backup_reads_its_files_again_at_each_run() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    let kept = w.removals();
    // Its first run reads the journal, the state and the records as they are now.
    assert_eq!(kept.run(true, &|| false).unwrap().end, RemovalEnd::Done);
    // A backup since: one more segment (the next number is spent), and an entry that waits in the journal for its flush.
    w.backup(1);
    let mut waiting = w.view().of_id(&ids[1]).entry.unwrap();
    waiting.at_ms = w.c.clock.now_ms() + 1;
    w.c.index().add(waiting).unwrap();
    queued(&kept.request(&ids[..1], HELD, &none_seen()));
    assert_eq!(kept.run(true, &|| false).unwrap().marked, 1);
    assert_eq!(w.c.journal_count(), 1, "the backup's waiting entry is still in the journal");
    let read = w.c.index().read().unwrap();
    assert_eq!(read.duplicate_seqs, 0, "and no segment number was used twice");
    assert!(read.gaps.is_empty());
}

#[test]
fn a_writer_kept_across_another_writers_put_back_still_looks_at_it_again() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    let kept = w.removals();
    assert_eq!(kept.run(true, &|| false).unwrap().end, RemovalEnd::Done);
    w.delete(&ids, 30);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    assert_eq!(w.run().put_back, 1);
    // A purge elsewhere was at its erase while the entry was written.
    w.c.bucket.remove(&format!("o/{}", ids[0]));
    w.pass(HOUR);
    assert_eq!(kept.run(true, &|| false).unwrap().erased_before, 1, "the record of the put back is read at this run, not when the writer was made");
    assert!(w.view().of_id(&ids[0]).deleted());
}

#[test]
fn a_put_back_killed_right_after_its_segment_was_stored_is_still_looked_at_again() {
    let given = |w: &World| {
        let ids = w.backup(1);
        w.pass(HOUR);
        w.delete(&ids, 30);
        w.pass(HOUR);
        queued(&w.request_over(&ids[0], RemovalMode::PutBack));
        ids
    };
    // Which request of the run stores the segment.
    let rehearsal = World::new();
    given(&rehearsal);
    let (count, segment_at) = (Arc::new(AtomicUsize::new(0)), Arc::new(AtomicUsize::new(0)));
    let (n, at) = (count.clone(), segment_at.clone());
    rehearsal.c.bucket.on_request(move |r| {
        let now = n.fetch_add(1, Ordering::SeqCst) + 1;
        if r.method == Method::Put && r.key.starts_with("x/") {
            at.store(now, Ordering::SeqCst);
        }
    });
    rehearsal.run();
    let segment_at = segment_at.load(Ordering::SeqCst);
    assert!(segment_at > 0);

    let w = World::new();
    let ids = given(&w);
    assert!(w.killed_at(segment_at, true, |stop| {
        let _ = w.removals().run(true, stop);
    }));
    assert!(!w.view().of_id(&ids[0]).deleted(), "the entry reached the bucket");
    // The purge it raced took the original.
    w.c.bucket.remove(&format!("o/{}", ids[0]));
    let run = w.run();
    assert_eq!((run.end, run.erased_before), (RemovalEnd::Done, 1), "an entry with no object does not stay live");
    assert!(w.view().of_id(&ids[0]).deleted());
    assert_eq!(w.removed_places(), World::places(&ids));
}

// --------------------------------------------------------------------- a run that does not look for items to erase

#[test]
fn the_first_delete_ever_is_settled_by_a_run_that_does_not_purge() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    queued(&w.request(&ids[..1], HELD));
    let run = w.run_without_purge();
    assert_eq!((run.end, run.marked, run.put_back_elsewhere, run.waiting), (RemovalEnd::Done, 1, 0, 0));
    assert!(run.purge.is_none() && w.purge.asked().is_empty());
    assert!(w.view().of_id(&ids[0]).deleted());
    assert_eq!(w.removed_places(), World::places(&ids[..1]), "the phone's file is never sent again");
    assert_eq!(*w.told.deleted.lock().unwrap(), ids[..1], "a restore that waits for it is told");
    assert!(w.told.gone.lock().unwrap().is_empty(), "held: its saved copies stay");
    assert!(w.removals().pending().unwrap().is_empty());
}

#[test]
fn a_delete_within_a_day_of_a_look_is_settled_by_a_run_that_does_not_purge() {
    let w = World::new();
    let ids = w.backup(3);
    w.pass(HOUR);
    w.delete(&ids[..1], 30);
    w.told.deleted.lock().unwrap().clear();
    w.pass(HOUR);
    queued(&w.request(&ids[1..2], HELD));
    let run = w.run_without_purge();
    assert_eq!((run.end, run.marked, run.put_back_elsewhere), (RemovalEnd::Done, 1, 0));
    assert_eq!(w.removed_places(), World::places(&ids[..2]));
    assert_eq!(*w.told.deleted.lock().unwrap(), ids[1..2]);
    assert_eq!(w.removed_at(&format!("o/{}", ids[1])), w.winner(&ids[1]).at_ms);
    assert!(w.removals().pending().unwrap().is_empty());
}

#[test]
fn an_erase_now_within_a_day_of_a_look_is_settled_by_its_own_tombstone() {
    let w = World::new();
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&ids[..1], 30);
    let seen = w.winner(&ids[0]);
    w.told.deleted.lock().unwrap().clear();
    w.pass(HOUR);
    queued(&w.removals().request(&ids[..1], RemovalMode::EraseNow, &seen_of(&seen)));
    let run = w.run_without_purge();
    assert_eq!((run.end, run.marked), (RemovalEnd::Done, 1));
    let now = w.winner(&ids[0]);
    assert!(now.at_ms > seen.at_ms && now.purge_after_ms == now.at_ms, "its own line won");
    assert_eq!(*w.told.deleted.lock().unwrap(), ids[..1]);
    assert_eq!(*w.told.gone.lock().unwrap(), ids[..1], "its time has come: it is said to be going, and its saved copies go");
    assert!(w.both(&ids[0]), "nothing is erased by this run");
}

/// `Date` has whole seconds: the answer to the list read again sets the bucket clock back behind the line this run wrote a
/// moment into that second (Kotlin 6aeaf4c7).
#[test]
fn an_erase_now_is_due_in_its_own_run_though_a_later_answer_sets_the_clock_back() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    let seen = w.winner(&ids[0]);
    w.pass(HOUR);
    queued(&w.removals().request(&ids, RemovalMode::EraseNow, &seen_of(&seen)));
    // 300 ms pass on the phone before each queued id (where a run asks whether to stop), and none between the last answer
    // and the settling; the bucket's own `Date` stays in the same second.
    let clock = w.c.clock.clone();
    let run = w
        .removals()
        .run(false, &move || {
            clock.advance(300);
            false
        })
        .unwrap();
    assert_eq!(run.end, RemovalEnd::Done);
    assert_eq!(w.winner(&ids[0]).at_ms, w.bucket_now() + 300, "written 300 ms after the answer it took the time from");
    assert_eq!(*w.told.gone.lock().unwrap(), ids, "due by the clock it was written by");
}

#[test]
fn a_put_back_is_settled_by_a_run_that_does_not_purge() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&ids, 30);
    w.pass(HOUR);
    queued(&w.request_over(&ids[0], RemovalMode::PutBack));
    let run = w.run_without_purge();
    assert_eq!((run.end, run.put_back), (RemovalEnd::Done, 1));
    assert!(!w.view().of_id(&ids[0]).deleted());
    assert!(w.removed_places().is_empty(), "the phone's file counts as backed up again");
}

// ------------------------------------------------------------------------------------------------------------ the ledger

/// A ledger that refuses every write with `with`.
fn refusing(w: &World, with: PortError) -> gcb_engine::removals::writer::Removals {
    struct Refuses(Arc<MemoryLedger>, PortError);
    impl gcb_engine::ports::Ledger for Refuses {
        fn records(&self, t: String) -> Vec<gcb_engine::ports::BackupRecord> {
            self.0.records(t)
        }
        fn record(&self, _: String, _: gcb_engine::ports::BackupRecord) -> Result<(), PortError> {
            Err(self.1.clone())
        }
        fn last_run(&self, t: String) -> Option<gcb_engine::ports::BackupRun> {
            self.0.last_run(t)
        }
        fn set_last_run(&self, _: String, _: gcb_engine::ports::BackupRun) {}
        fn skipped(&self, t: String) -> Vec<gcb_engine::ports::BackupSkip> {
            self.0.skipped(t)
        }
        fn skip(&self, _: String, _: gcb_engine::ports::BackupSkip) {}
        fn last_finish(&self, t: String) -> Option<Vec<u8>> {
            self.0.last_finish(t)
        }
        fn set_finish(&self, _: String, _: Vec<u8>) {}
        fn mark_finish_shown(&self, _: String, _: i64) {}
        fn has_room(&self) -> bool {
            true
        }
        fn clear(&self, _: String) {}
        fn forget(&self, _: String, _: String) {}
        fn removed(&self, t: String) -> Vec<gcb_engine::ports::BackupRemoved> {
            self.0.removed(t)
        }
        fn mark_removed(&self, _: String, _: String, _: i64) -> Result<u32, PortError> {
            Err(self.1.clone())
        }
        fn record_removed(&self, _: String, _: gcb_engine::ports::BackupRemoved) -> Result<(), PortError> {
            Err(self.1.clone())
        }
        fn unremove(&self, _: String, _: String) -> Result<u32, PortError> {
            Err(self.1.clone())
        }
    }
    let client: Arc<S3Client> = w.c.client();
    let mut parts = w.removals_parts(client, &w.c.target_id);
    parts.ledger = Arc::new(Refuses(w.c.ledger.clone(), with));
    gcb_engine::removals::writer::Removals::new(parts)
}

#[test]
fn a_ledger_with_no_room_ends_the_run_and_the_next_one_settles_what_was_written() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    queued(&w.request(&ids, HELD));
    let run = refusing(&w, PortError::Full).run(true, &|| false).unwrap();
    assert_eq!(run.end, RemovalEnd::Unreachable);
    assert!(w.view().of_id(&ids[0]).deleted(), "its line is stored");
    let rows = w.removals().pending().unwrap();
    assert_eq!(rows[0].items[0].step, RemovalStep::Marked, "and it waits to be settled");
    assert!(w.running.try_enter(), "the flag is given back");
    w.running.exit();
    w.pass(HOUR);
    let again = w.run();
    assert_eq!((again.end, again.marked, again.waiting), (RemovalEnd::Done, 1, 0));
    assert_eq!(w.view().of_id(&ids[0]).tombstones.len(), 1, "no second tombstone");
    assert_eq!(w.removed_places(), World::places(&ids));
    assert_eq!(w.removed_at(&format!("o/{}", ids[0])), w.winner(&ids[0]).at_ms, "dated by its tombstone, not by the run that settled it");
}

#[test]
fn a_ledger_that_refuses_a_write_with_room_fails_the_run_and_frees_the_flag() {
    let w = World::new();
    let ids = w.backup(1);
    w.pass(HOUR);
    queued(&w.request(&ids, HELD));
    let failed = refusing(&w, PortError::Failed { what: "the ledger".to_owned() }).run(true, &|| false);
    assert_eq!(failed.unwrap_err(), PortError::Failed { what: "the ledger".to_owned() });
    assert!(w.running.try_enter(), "the flag is given back");
    w.running.exit();
    assert_eq!(w.run().marked, 1);
    assert_eq!(w.view().of_id(&ids[0]).tombstones.len(), 1);
}

#[test]
fn a_run_that_is_stopped_between_ids_writes_what_it_recorded_in_the_next_run_once() {
    let w = World::new();
    let ids = w.backup(3);
    w.pass(HOUR);
    queued(&w.request(&ids, HELD));
    let asked = AtomicUsize::new(0);
    let run = w.removals().run(true, &|| asked.fetch_add(1, Ordering::SeqCst) >= 2).unwrap();
    assert_eq!(run.end, RemovalEnd::Unreachable);
    assert_eq!(w.graves().len(), 2, "two lines wait in the journal, recorded in their row");
    assert!(ids.iter().all(|id| !w.view().of_id(id).deleted()), "nothing of them is in the bucket yet");
    let again = w.run();
    assert_eq!((again.end, again.marked), (RemovalEnd::Done, 3));
    assert!(ids.iter().all(|id| w.view().of_id(id).tombstones.len() == 1));
    assert!(w.graves().is_empty());
}
