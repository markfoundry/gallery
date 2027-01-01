//! The bucket's own clock through the client (Kotlin `BucketVersionsTest`, spec/CLOUD_DELETE.md section 2.1): the `Date` of
//! the latest answer plus the time since on the host's elapsed clock, and never the phone's time.

mod common;

use common::s1::ClientRig;
use gcb_engine::error::{CloudError, CloudWhy};
use gcb_engine::ports::Method;
use gcb_engine::testkit::{Fault, Seen};

#[test]
fn the_buckets_clock_is_the_date_of_its_latest_answer_plus_the_time_since_and_nothing_before_one() {
    let rig = ClientRig::new("");
    let s3 = rig.s3();
    assert_eq!(s3.bucket_clock.now_ms(), None, "no answer yet: no clock, never the phone's");
    // The phone is a day off the bucket: the bucket's time is never the phone's.
    rig.clock.set(1_900_000_000_000 - 86_400_000);
    rig.bucket.set_now_ms(1_900_000_000_000);
    s3.list_page("", 1, None).unwrap();
    assert_eq!(s3.bucket_clock.now_ms(), Some(1_900_000_000_000));
    rig.clock.advance(90_000);
    assert_eq!(s3.bucket_clock.now_ms(), Some(1_900_000_090_000), "the time since counts, asleep or not");
    // An answer that is an error carries the time too; one with no Date leaves the clock as it was.
    rig.bucket.set_now_ms(1_900_000_500_000);
    assert_eq!(s3.get("o/nothing"), Err(CloudError::Missing));
    assert_eq!(s3.bucket_clock.now_ms(), Some(1_900_000_500_000));
    rig.bucket.quirks(|q| q.no_date = true);
    rig.clock.advance(1_000);
    s3.list_page("", 1, None).unwrap();
    assert_eq!(s3.bucket_clock.now_ms(), Some(1_900_000_501_000));
    // A refusal's Date counts as any other (a 403 that is no clock trouble).
    rig.bucket.quirks(|q| q.no_date = false);
    rig.bucket.set_now_ms(1_900_000_900_000);
    rig.clock.set(1_900_000_900_000);
    rig.bucket.inject(1, Fault::status(403, "AccessDenied"), |s: &Seen| s.method == Method::Head);
    assert_eq!(s3.head("o/x"), Err(CloudError::Unavailable(CloudWhy::WrongKey)));
    assert_eq!(s3.bucket_clock.now_ms(), Some(1_900_000_900_000));
    // Each client has a clock of its own: another one has seen nothing yet.
    assert_eq!(rig.s3().bucket_clock.now_ms(), None);
}
