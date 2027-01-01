//! Kotlin `CloudReaderTest`: the read-only session checks the repository once, refuses what it must, never writes, follows the
//! consent request by request, and a close ends what is in flight at once and for good.

use gcb_engine::error::{CloudError, CloudWhy, OpenWhy};
use gcb_engine::library::reader::{marker_is_newer, CloudReader, OpenFail, RepoCheck};
use gcb_engine::ports::{Link, Method};
use gcb_engine::testkit::s4::{LibRig, TRIES};
use gcb_engine::testkit::Fault;
use std::sync::Arc;
use std::time::{Duration, Instant};

fn read_everything(r: &CloudReader) {
    let _ = r.reads().list_page("x/", 1000, None);
    let _ = r.reads().get_limited(&format!("t/{}", "a".repeat(64)), 256 * 1024);
    let _ = r.reads().get_ranged(&format!("o/{}", "b".repeat(64)), 0, 2087);
}

fn wait_until(what: &str, ok: impl Fn() -> bool) {
    let end = Instant::now() + Duration::from_secs(5);
    while !ok() {
        assert!(Instant::now() < end, "never happened: {what}");
        std::thread::sleep(Duration::from_millis(5));
    }
}

#[test]
fn a_bucket_of_this_phone_is_read_and_nothing_is_ever_written_whatever_is_missing_or_damaged() {
    let rig = LibRig::new();
    let r = rig.reader();
    assert_eq!(RepoCheck::Ok { key_object_missing: false }, r.check());
    read_everything(&r);
    r.close();
    rig.put("repo.json", b"not json");
    assert_eq!(RepoCheck::Ok { key_object_missing: false }, rig.reader().check());
    rig.remove("repo.json");
    assert_eq!(RepoCheck::Ok { key_object_missing: false }, rig.reader().check());
    rig.remove("k");
    let r = rig.reader();
    assert_eq!(RepoCheck::Ok { key_object_missing: true }, r.check());
    read_everything(&r);
    assert_eq!(0, rig.writes(), "a reader never writes");
    assert!(rig.bucket.requests().len() > 8, "the reads were made");
}

#[test]
fn a_repository_of_a_newer_format_is_refused_and_nothing_more_is_read() {
    let rig = LibRig::new();
    for marker in [r#"{"gcb":3,"check":"x"}"#, r#"{"gcb":"3"}"#] {
        rig.put("repo.json", marker.as_bytes());
        rig.bucket.clear_requests();
        assert_eq!(RepoCheck::Refused(CloudWhy::NewerFormat), rig.reader().check(), "{marker}");
        let keys: Vec<String> = rig.bucket.requests().into_iter().map(|s| s.key).collect();
        assert_eq!(vec!["repo.json".to_owned()], keys, "the key object is not even asked for");
    }
    assert_eq!(0, rig.writes());
}

#[test]
fn a_marker_says_newer_however_it_is_spelled_and_only_then() {
    for newer in [&br#"{"gcb":3}"#[..], br#"{"gcb":99999999999999999999999}"#, br#"{'gcb': '3'}"#, br#"{"gcb" => +7}"#, b"\xef\xbb\xbf{\"gcb\":3}", br#"{"gcb":3,"gcb":1}"#] {
        assert!(marker_is_newer(newer), "{}", String::from_utf8_lossy(newer));
    }
    for not in [&br#"{"gcb":1,"check":"x"}"#[..], br#"{"gcb":0}"#, br#"{"gcb":-5}"#, b"garbage", b"", br#"{"gcb":1.5}"#, br#"{"version":2}"#] {
        assert!(!marker_is_newer(not), "{}", String::from_utf8_lossy(not));
    }
    for two in [&br#"{"gcb":2}"#[..], br#"{"gcb":2,"check":"x","r":7}"#, br#"{'gcb': '2'}"#] {
        assert!(!marker_is_newer(two), "a 2 is this reader's own: {}", String::from_utf8_lossy(two));
    }
}

#[test]
fn a_key_object_that_does_not_open_to_this_phones_key_is_a_different_backup() {
    let rig = LibRig::new();
    let other_master: [u8; 32] = core::array::from_fn(|i| i as u8 + 100);
    let other_code: [u8; 16] = core::array::from_fn(|i| i as u8 + 50);
    let cases: Vec<(&str, Vec<u8>)> = vec![
        ("another master under the same code", gcb_core::container::seal_key_object(&rig.code, &other_master).unwrap()),
        ("this master under another code", gcb_core::container::seal_key_object(&other_code, &rig.master).unwrap()),
        ("a key of zeros", gcb_core::container::seal_key_object(&rig.code, &[0u8; 32]).unwrap()),
        ("bytes that are no key object", (0..120u8).collect()),
    ];
    for (what, k) in cases {
        rig.put("k", &k);
        assert_eq!(RepoCheck::Refused(CloudWhy::WrongCode), rig.reader().check(), "{what}");
    }
    rig.put("k", &vec![0u8; 4097]);
    assert_eq!(RepoCheck::Refused(CloudWhy::BadRepository), rig.reader().check(), "far too big to be ours");
    assert_eq!(0, rig.writes());
}

#[test]
fn the_answer_is_kept_once_final_and_an_unreachable_bucket_is_asked_again() {
    let rig = LibRig::new();
    rig.bucket.inject(TRIES, Fault::status(503, "SlowDown"), |s| s.key == "repo.json");
    let r = rig.reader();
    assert_eq!(RepoCheck::Unreachable, r.check());
    assert_eq!(RepoCheck::Ok { key_object_missing: false }, r.check(), "the code was kept for Try again");
    let asked = rig.bucket.requests().len();
    assert_eq!(RepoCheck::Ok { key_object_missing: false }, r.check(), "once a visit");
    assert_eq!(asked, rig.bucket.requests().len());
    assert_eq!(None, r.check_refusal());
}

#[test]
fn consent_withdrawn_stops_the_very_next_request() {
    let rig = LibRig::new();
    let r = rig.reader();
    assert!(r.reads().list_page("x/", 1000, None).is_ok());
    rig.bucket.set_allowed(false);
    let before = rig.bucket.requests().len();
    assert_eq!(Err(CloudError::Unavailable(CloudWhy::NotAllowed)), r.reads().list_page("x/", 1000, None));
    assert_eq!(RepoCheck::Refused(CloudWhy::NotAllowed), r.check());
    assert_eq!(before, rig.bucket.requests().len(), "nothing reached the bucket");
}

#[test]
fn closing_ends_the_request_in_flight_at_once_and_every_later_one_and_wipes_the_key() {
    let rig = LibRig::new();
    rig.bucket.inject(1, Fault::Slow { ms: 20_000 }, |s| s.key == "repo.json");
    let r = rig.reader();
    let r2 = r.clone();
    let thread = std::thread::spawn(move || r2.check());
    wait_until("the request reached the bucket", || rig.bucket.requests().iter().any(|s| s.key == "repo.json"));
    let at = Instant::now();
    r.close();
    assert_eq!(RepoCheck::Closed, thread.join().unwrap());
    assert!(at.elapsed() < Duration::from_secs(5), "at once, not when the bucket answered");
    let before = rig.bucket.requests().len();
    assert_eq!(Err(CloudError::Stopped), r.reads().list_page("x/", 1000, None));
    assert_eq!(Some(OpenWhy::Closed), r.new_reads().err());
    assert_eq!(before, rig.bucket.requests().len(), "nothing more reaches the bucket");
    assert_eq!(Err(OpenFail::Closed), r.with_master(|m| *m));
    assert_eq!(Some(OpenWhy::Closed), r.gate(true));
    assert_eq!(Link::Offline, r.link());
}

#[test]
fn a_videos_own_client_ends_alone_or_with_the_session() {
    let rig = LibRig::new();
    let r = rig.reader();
    let (video, cancel) = r.new_reads().unwrap();
    cancel.cancel();
    assert_eq!(Err(CloudError::Stopped), video.list_page("x/", 1000, None));
    assert!(r.reads().list_page("x/", 1000, None).is_ok(), "the session's own client goes on");
    let (third, _) = r.new_reads().unwrap();
    let gone = Arc::downgrade(&cancel);
    drop((video, cancel));
    assert!(gone.upgrade().is_none(), "a client cancelled alone is not kept by the session");
    let slow = format!("t/{}", "c".repeat(64));
    let key = slow.clone();
    rig.bucket.inject(1, Fault::Slow { ms: 20_000 }, move |s| s.key == key);
    let s2 = slow.clone();
    let t = third.clone();
    let thread = std::thread::spawn(move || t.get_limited(&s2, 1024));
    wait_until("the window was asked for", || rig.bucket.requests().iter().any(|s| s.key == slow));
    r.close();
    assert_eq!(Err(CloudError::Stopped), thread.join().unwrap(), "the video's request ended with the session");
    assert_eq!(Err(CloudError::Stopped), third.list_page("x/", 1000, None));
}

#[test]
fn a_close_while_a_key_is_in_use_returns_at_once_and_the_key_goes_after() {
    let rig = LibRig::new();
    let r = rig.reader();
    let (in_use_tx, in_use_rx) = std::sync::mpsc::channel();
    let (release_tx, release_rx) = std::sync::mpsc::channel::<()>();
    let user = {
        let r = r.clone();
        std::thread::spawn(move || {
            r.with_master(|_| {
                in_use_tx.send(()).unwrap();
                release_rx.recv().unwrap();
            })
        })
    };
    in_use_rx.recv().unwrap();
    let at = Instant::now();
    r.close();
    assert!(at.elapsed() < Duration::from_secs(1), "the close returns while the key is in use");
    assert!(r.closed());
    assert_eq!(Err(CloudError::Stopped), r.reads().list_page("x/", 1000, None));
    release_tx.send(()).unwrap();
    assert!(user.join().unwrap().is_ok());
    assert_eq!(Err(OpenFail::Closed), r.with_master(|m| *m));
}

#[test]
fn the_network_rule_is_asked_when_a_request_is_about() {
    let rig = LibRig::new();
    let r: Arc<CloudReader> = rig.reader();
    assert_eq!(None, r.gate(false));
    rig.link.set(Link::Metered);
    assert_eq!(Some(OpenWhy::NeedsMetered), r.gate(false));
    assert_eq!(None, r.gate(true), "the user's tap");
    rig.link.set(Link::Offline);
    assert_eq!(Some(OpenWhy::Offline), r.gate(true));
    assert_eq!(0, rig.bucket.count(Method::Get, ""), "asking the rule asks nothing of the bucket");
}
