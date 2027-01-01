//! A marker written as 2 says when it was raised (`r`), by the bucket's own clock and never the phone's (Kotlin
//! `BucketBackupTarget.writeMarker`, `CloudSetup.putMarker`; spec/CLOUD_DELETE.md section 4). The purge reads `r` and erases
//! nothing until a day after it, so a phone whose clock is wrong must not be able to date it. No `r` when the bucket gave
//! no time: "just raised", and the purge waits.

mod common;

use common::s3::Cloud;
use gcb_engine::entry::repo;
use gcb_engine::error::BackupEnd;
use gcb_engine::setup::cloud_setup::{self, Created};
use gcb_engine::setup::code::CloudCode;

const DAY: i64 = 86_400_000;
const BUCKET_NOW: i64 = 1_900_000_000_000;

/// A repository whose phone is `off` ms away from the bucket's time.
fn cloud(off: i64) -> Cloud {
    let c = Cloud::new();
    c.bucket.set_now_ms(BUCKET_NOW);
    c.clock.set(BUCKET_NOW + off);
    c
}

fn marker(c: &Cloud) -> Vec<u8> {
    c.bucket.get("repo.json").unwrap()
}

#[test]
fn a_run_that_writes_a_marker_of_2_dates_it_by_the_buckets_clock_never_the_phones() {
    for off in [0, -7 * DAY, 400 * DAY] {
        // No marker, on a device that saw it say 2 before: the run writes a 2.
        let c = cloud(off);
        c.state().saw_format(2).unwrap();
        c.bucket.remove("repo.json");
        assert_eq!(c.run(&c.target(), &[c.phone.add(1, 300)]).end, BackupEnd::Complete);
        assert_eq!(marker(&c), repo::repo_json_of(&c.code, 2, Some(BUCKET_NOW)).unwrap(), "the phone is {off} ms off");
    }
}

#[test]
fn a_run_writes_no_raise_time_when_the_bucket_gave_no_time_and_none_into_a_marker_of_1() {
    let c = cloud(3 * DAY);
    c.state().saw_format(2).unwrap();
    c.bucket.remove("repo.json");
    c.bucket.quirks(|q| q.no_date = true);
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 300)]).end, BackupEnd::Complete);
    assert_eq!(marker(&c), repo::repo_json_of(&c.code, 2, None).unwrap(), "just raised: never the phone's time in its place");
    // A marker of 1 has no raise time, whatever the clock says.
    let c = cloud(0);
    c.bucket.remove("repo.json");
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 300)]).end, BackupEnd::Complete);
    assert_eq!(marker(&c), repo::repo_json(&c.code));
}

#[test]
fn a_setup_that_writes_a_marker_of_2_dates_it_by_the_buckets_clock_never_the_phones() {
    for off in [0, -7 * DAY, 400 * DAY] {
        let c = cloud(off);
        let code = CloudCode::of_secret(&c.code);
        // A damaged marker whose text still says 2 is written again as 2.
        c.bucket.put("repo.json", br#"{'gcb': 2}"#);
        assert_eq!(cloud_setup::write_marker(&c.client(), &code, &c.master, &|| true), Created::Done);
        assert_eq!(marker(&c), repo::repo_json_of(&c.code, 2, Some(BUCKET_NOW)).unwrap(), "the phone is {off} ms off");
    }
    let c = cloud(3 * DAY);
    let code = CloudCode::of_secret(&c.code);
    c.bucket.put("repo.json", br#"{'gcb': 2}"#);
    c.bucket.quirks(|q| q.no_date = true);
    assert_eq!(cloud_setup::write_marker(&c.client(), &code, &c.master, &|| true), Created::Done);
    assert_eq!(marker(&c), repo::repo_json_of(&c.code, 2, None).unwrap());
}
