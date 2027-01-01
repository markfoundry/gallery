//! Row 11 of docs/RUST_WIRING.md section 11, the twins of Kotlin `BucketVersionsTest` and of `S3ClientTest`'s unfinished
//! page: what the purge and a removal ask of a bucket beyond a backup's calls (spec/CLOUD_DELETE.md sections 2.1 and 6.2).
//! The bucket's own clock, the provider's last-modified times, the versions of a name, the one erase and the copy back,
//! against `MemBucket` in each of the three ways a provider keeps versions.

mod common;

use common::s1::ClientRig;
use gcb_engine::bucket::client::{RangedAnswer, S3Client, S3Head};
use gcb_engine::bucket::erase::{ErasableKind, MAX_VERSION_PAGES};
use gcb_engine::bucket::gateway::{AccessKeys, Gateway};
use gcb_engine::cancel::Cancel;
use gcb_engine::destination::Destination;
use gcb_engine::error::CloudError;
use gcb_engine::md5;
use gcb_engine::ports::{Call, Door, Header, Method, NetError, NoLog, Response};
use gcb_engine::testkit::{Allow, Fault, ManualClock, MemBucket, Seen, SignedBucket};
use std::sync::{Arc, Mutex};

fn id() -> String {
    "ab".repeat(32)
}

fn versioned() -> (MemBucket, S3Client, Arc<ManualClock>) {
    let bucket = MemBucket::versioned("s3.example.test", "photos-test");
    let clock = Arc::new(ManualClock::new(bucket.now_ms()));
    let s3 = S3Client::new(bucket.door(), "", clock.clone(), Arc::new(NoLog), Cancel::new());
    (bucket, s3, clock)
}

#[test]
fn a_listing_and_a_head_give_the_providers_last_modified_time() {
    let rig = ClientRig::new("");
    let s3 = rig.s3();
    rig.bucket.set_now_ms(1_800_000_123_456);
    s3.put(&format!("t/{}", id()), vec![0; 40], &[]).unwrap();
    let listed = s3.list_page("t/", 1000, None).unwrap().keys;
    assert_eq!(listed.iter().map(|l| l.modified_ms).collect::<Vec<_>>(), vec![Some(1_800_000_123_456)]);
    assert_eq!(s3.list("t/").unwrap()[0].modified_ms, Some(1_800_000_123_456));
    assert_eq!(s3.head(&format!("t/{}", id())).unwrap().unwrap().modified_ms, Some(1_800_000_123_000), "a HEAD has whole seconds");
}

#[test]
fn a_bucket_without_versions_says_so_or_answers_one_version_with_no_id() {
    let rig = ClientRig::new("");
    let s3 = rig.s3();
    let name = format!("o/{}", id());
    s3.put(&name, vec![0; 40], &[]).unwrap();
    rig.bucket.quirks(|q| q.versions_not_implemented = true);
    assert_eq!(s3.versions(&name), Ok(None));
    rig.bucket.quirks(|q| q.versions_not_implemented = false);
    // A provider that says so with the code alone, under a status that is tried again first.
    rig.bucket.inject(5, Fault::status(500, "NotImplemented"), |s: &Seen| s.has("versions"));
    assert_eq!(s3.versions(&name), Ok(None));
    let all = s3.versions(&name).unwrap().unwrap();
    let one = all.get(&name).unwrap();
    assert_eq!(one.len(), 1);
    // The id is kept as listed: it is what an erase must name once the bucket keeps versions, and it says the object has no id of its own.
    assert_eq!((one[0].id.as_deref(), one[0].unversioned(), one[0].marker, one[0].latest), (Some("null"), true, false, true));
    assert_eq!(s3.erase(ErasableKind::Original, &id(), one[0].id.as_deref()), Ok(true));
    let sent = rig.bucket.requests().into_iter().filter(|s| s.method == Method::Delete).next_back().unwrap();
    assert_eq!(sent.param("versionId"), Some("null"));
    assert_eq!(rig.bucket.get(&name), None);
    assert_eq!(s3.erase(ErasableKind::Original, &id(), None), Ok(true), "gone already is done");
}

#[test]
fn a_bucket_with_versions_keeps_every_write_a_hide_is_a_marker_and_only_an_erase_by_version_removes() {
    let (bucket, s3, _) = versioned();
    let (name, other) = (format!("o/{}", id()), format!("o/{}0", id()));
    bucket.set_now_ms(1_000_000);
    s3.put(&name, vec![1; 40], &[]).unwrap();
    bucket.set_now_ms(3_000_000);
    s3.put(&name, vec![2; 40], &[]).unwrap();
    s3.put(&other, vec![9; 40], &[]).unwrap();
    let v = s3.versions(&name).unwrap().unwrap();
    assert_eq!(v.names(), vec![name.as_str(), other.as_str()], "the prefix names more than one object: the caller keeps the name it asked for");
    assert_eq!(v.get(&name).unwrap().iter().map(|x| x.modified_ms).collect::<Vec<_>>(), vec![3_000_000, 1_000_000]);
    // A delete by name hides: the bytes stay, a marker is the latest.
    bucket.set_now_ms(5_000_000);
    assert_eq!(s3.erase(ErasableKind::Original, &id(), None), Ok(true));
    assert_eq!(s3.head(&name), Ok(None));
    let v = s3.versions(&name).unwrap().unwrap();
    let of_name = v.get(&name).unwrap();
    assert_eq!(of_name.iter().map(|x| x.marker).collect::<Vec<_>>(), vec![true, false, false]);
    assert!(of_name[0].latest && !of_name[1].latest);
    assert!(of_name.iter().all(|x| !x.unversioned()));
    // A copy back of a data version makes the name readable again.
    s3.copy_back(&id(), of_name.last().unwrap().id.as_deref().unwrap()).unwrap();
    assert_eq!(s3.get(&name).unwrap()[0], 1);
    // Each version erased by its id, the marker too: nothing is left.
    for x in s3.versions(&name).unwrap().unwrap().get(&name).unwrap() {
        assert_eq!(s3.erase(ErasableKind::Original, &id(), x.id.as_deref()), Ok(true));
    }
    assert_eq!(s3.versions(&name).unwrap().unwrap().get(&name), None);
    assert_eq!(s3.head(&name), Ok(None));
    assert_eq!(s3.get(&other).unwrap()[0], 9, "the other object was never named");
}

#[test]
fn a_key_that_may_not_erase_is_told_so_and_nothing_changes() {
    let (bucket, s3, _) = versioned();
    let name = format!("t/{}", id());
    s3.put(&name, vec![0; 40], &[]).unwrap();
    bucket.quirks(|q| q.cannot_erase_versions = true);
    let version = s3.versions(&name).unwrap().unwrap().get(&name).unwrap()[0].id.clone();
    assert_eq!(s3.erase(ErasableKind::Thumb, &id(), version.as_deref()), Ok(false));
    assert_eq!(s3.versions(&name).unwrap().unwrap().get(&name).unwrap().len(), 1);
    bucket.quirks(|q| q.cannot_delete_by_name = true);
    assert_eq!(s3.erase(ErasableKind::Thumb, &id(), None), Ok(false));
    assert!(bucket.get(&name).is_some());
    // Anything else the bucket says is passed on: it is not a "may not".
    bucket.inject(1, Fault::status(400, "InvalidArgument"), |s: &Seen| s.method == Method::Delete);
    assert_eq!(s3.erase(ErasableKind::Thumb, &id(), None), Err(CloudError::Refused { status: 400, code: Some("InvalidArgument".to_owned()) }));
}

#[test]
fn a_version_listing_in_pages_is_read_to_its_end_and_one_cut_short_decides_nothing() {
    let (bucket, s3, _) = versioned();
    let name = format!("t/{}", id());
    for n in 0..5u8 {
        s3.put(&name, vec![n; 40], &[]).unwrap();
    }
    bucket.quirks(|q| q.versions_page_size = Some(2));
    bucket.clear_requests();
    assert_eq!(s3.versions("t/").unwrap().unwrap().get(&name).unwrap().len(), 5);
    let pages: Vec<Seen> = bucket.requests().into_iter().filter(|s| s.has("versions")).collect();
    assert_eq!(pages.len(), 3);
    assert_eq!((pages[0].param("key-marker"), pages[0].param("version-id-marker")), (None, None));
    assert!(pages[1].param("key-marker").is_some() && pages[1].param("version-id-marker").is_some(), "both markers are sent back");
    // More follow and nothing names where: the listing was not read to its end, and nothing is decided from it.
    bucket.quirks(|q| q.versions_drop_marker = true);
    assert_eq!(s3.versions("t/"), Err(CloudError::BadAnswer("the version listing ended before its end")));
    assert!(MAX_VERSION_PAGES >= 100_000);
}

/// A bucket whose version listing never ends: every page names one more version of a name and says where the next one starts. `ends_after`:
/// the page at which it ends after all, so a client without a bound comes back (with a listing) and the test can fail.
struct EndlessVersions {
    seen: Mutex<Vec<(Method, Option<String>)>>,
    ends_after: usize,
}

impl Door for EndlessVersions {
    fn host(&self) -> String {
        "s3.example.test".to_owned()
    }
    fn bucket(&self) -> String {
        "photos-test".to_owned()
    }
    fn send(&self, call: Call) -> Result<Response, NetError> {
        let mut seen = self.seen.lock().unwrap();
        seen.push((call.method, call.key.clone()));
        let n = seen.len();
        let more = n < self.ends_after;
        let body = format!("<ListVersionsResult><IsTruncated>{more}</IsTruncated><NextKeyMarker>o/{n}</NextKeyMarker><NextVersionIdMarker>v{n}</NextVersionIdMarker><Version><Key>o/a</Key><VersionId>v{n}</VersionId><IsLatest>true</IsLatest><LastModified>2023-11-14T22:13:20.000Z</LastModified></Version></ListVersionsResult>");
        Ok(Response { status: 200, body: body.into_bytes(), ..Response::default() })
    }
    fn now_ms(&self) -> i64 {
        1_700_000_000_000
    }
    fn adjust_clock(&self, _server_ms: i64) {}
    fn cancel(&self) {}
}

#[test]
fn a_version_listing_that_never_ends_stops_at_the_bound_and_nothing_is_decided_or_erased() {
    let door = Arc::new(EndlessVersions { seen: Mutex::new(Vec::new()), ends_after: MAX_VERSION_PAGES + 3 });
    let s3 = S3Client::new(door.clone(), "", Arc::new(ManualClock::new(1_700_000_000_000)), Arc::new(NoLog), Cancel::new());
    // No list of versions comes back, not even the part that was read: there is nothing to pick a version to erase from.
    assert_eq!(s3.versions("o/").map(|all| all.is_some()), Err(CloudError::BadAnswer("the version listing does not end")));
    let seen = door.seen.lock().unwrap();
    assert_eq!(seen.len(), MAX_VERSION_PAGES + 1, "the bound, and not one page past it");
    assert!(seen.iter().all(|(method, key)| *method == Method::Get && key.is_none()), "pages of the listing were asked for and nothing else: no object was named, none erased");
    // A listing of exactly the bound is read to its end.
    drop(seen);
    let full = Arc::new(EndlessVersions { seen: Mutex::new(Vec::new()), ends_after: MAX_VERSION_PAGES });
    let s3 = S3Client::new(full.clone(), "", Arc::new(ManualClock::new(1_700_000_000_000)), Arc::new(NoLog), Cancel::new());
    assert_eq!(s3.versions("o/").unwrap().unwrap().get("o/a").unwrap().len(), MAX_VERSION_PAGES);
}

#[test]
fn an_abort_is_never_sent_without_an_upload_id() {
    let rig = ClientRig::new("pre/");
    let s3 = rig.s3();
    s3.put("o/kept", vec![7; 30], &[]).unwrap();
    rig.bucket.clear_requests();
    // `DELETE o/kept?uploadId=` is the object's own delete to a server that passes an empty id over: it is not sent.
    assert_eq!(s3.abort_upload("o/kept", ""), Err(CloudError::BadAnswer("no upload id")));
    assert_eq!(rig.bucket.requests().len(), 0, "no request at all");
    assert_eq!(rig.bucket.get("pre/o/kept"), Some(vec![7; 30]));
    // One with an id is sent as before.
    let id = s3.create_upload("o/kept", &[]).unwrap();
    s3.abort_upload("o/kept", &id).unwrap();
    assert_eq!((rig.bucket.count(Method::Delete, "pre/o/kept"), rig.bucket.open_uploads()), (1, 0));
    assert_eq!(rig.bucket.get("pre/o/kept"), Some(vec![7; 30]));
}

#[test]
fn an_erase_can_name_nothing_but_an_original_or_a_thumbnail_of_an_id() {
    let rig = ClientRig::new("");
    let s3 = rig.s3();
    s3.put("repo.json", b"{}".to_vec(), &[]).unwrap();
    s3.put("k", vec![7; 40], &[]).unwrap();
    rig.bucket.clear_requests();
    for bad in [String::new(), "k".to_owned(), "../k".to_owned(), "AB".repeat(32), "ab".repeat(31), "ab".repeat(32) + "/x", "ab".repeat(31) + "g1", "repo.json".to_owned()] {
        assert_eq!(s3.erase(ErasableKind::Original, &bad, None), Err(CloudError::BadAnswer("not an object id")), "{bad}");
        assert_eq!(s3.erase(ErasableKind::Thumb, &bad, Some("null")), Err(CloudError::BadAnswer("not an object id")), "{bad}");
        assert_eq!(s3.copy_back(&bad, "v1"), Err(CloudError::BadAnswer("not an object id")), "{bad}");
    }
    assert_eq!(rig.bucket.requests().len(), 0, "no request was made for a name that is not one");
    assert_eq!(rig.bucket.keys(), vec!["k".to_owned(), "repo.json".to_owned()]);
}

#[test]
fn an_erase_names_the_object_under_the_folder_and_nothing_beside_it() {
    let rig = ClientRig::new("pre/");
    let s3 = rig.s3();
    for key in [format!("o/{}", id()), format!("t/{}", id()), format!("o/{}0", id()), "k".to_owned()] {
        s3.put(&key, vec![1; 40], &[]).unwrap();
    }
    rig.bucket.put(&format!("o/{}", id()), b"outside the folder");
    assert_eq!(s3.erase(ErasableKind::Thumb, &id(), None), Ok(true));
    assert_eq!(rig.bucket.keys(), vec![format!("o/{}", id()), "pre/k".to_owned(), format!("pre/o/{}", id()), format!("pre/o/{}0", id())]);
    let v = s3.versions("o/").unwrap().unwrap();
    assert_eq!(v.names(), vec![format!("o/{}", id()), format!("o/{}0", id())], "names come back without the folder");
}

fn key_id() -> String {
    ["KEYID", "EXAMPLE0001"].concat()
}

fn signing() -> String {
    ["sig", "EXAMPLEKEY0001"].concat()
}

/// A gateway in front of a signature-checking bucket that keeps versions.
fn signed(bucket_name: &str) -> (MemBucket, Arc<SignedBucket>, Gateway, Arc<ManualClock>) {
    let bucket = MemBucket::versioned("s3.example.test", bucket_name);
    let wire = SignedBucket::new(&bucket, &key_id(), &signing(), "us-west-004");
    let clock = Arc::new(ManualClock::new(bucket.now_ms()));
    let to = Destination { host: "s3.example.test".to_owned(), bucket: bucket_name.to_owned(), prefix: String::new(), region: "us-west-004".to_owned() };
    let gateway = Gateway::new(to, AccessKeys { key_id: key_id(), sk: signing().into() }, wire.clone(), Arc::new(Allow::default()), clock.clone()).unwrap();
    (bucket, wire, gateway, clock)
}

#[test]
fn a_copy_is_allowed_only_from_this_very_bucket() {
    let (_, wire, door, _) = signed("photos-test");
    for source in [format!("/another-bucket/o/{}?versionId=v1", id()), format!("another/o/{}", id()), format!("/photos-testx/o/{}", id()), format!("photos-test/o/{}", id()), String::new()] {
        let mut call = Call::new(Method::Put, Some(&format!("o/{}", id())));
        call.headers.push(Header::new("x-amz-copy-source", &source));
        assert_eq!(door.send(call), Err(NetError::BadRequestHeader { header: "x-amz-copy-source".to_owned() }), "{source}");
    }
    assert_eq!(wire.seen().len(), 0, "none of them was sent");
    // Any other header a caller may not add is still refused.
    let mut call = Call::new(Method::Put, Some("o/x"));
    call.headers.push(Header::new("x-amz-copy-source-range", "/photos-test/o/x"));
    assert_eq!(door.send(call), Err(NetError::BadRequestHeader { header: "x-amz-copy-source-range".to_owned() }));
}

#[test]
fn the_versions_the_erase_and_the_copy_back_are_signed_the_way_s3_checks_them() {
    let (bucket, wire, door, clock) = signed("photos-test");
    let s3 = S3Client::new(Arc::new(door), "my photos/", clock, Arc::new(NoLog), Cancel::new()).with_tries(1);
    let name = format!("o/{}", id());
    s3.put(&name, vec![1; 40], &[]).unwrap();
    assert_eq!(s3.erase(ErasableKind::Original, &id(), None), Ok(true));
    let v = s3.versions(&name).unwrap().unwrap();
    let data = v.get(&name).unwrap().iter().find(|x| !x.marker).unwrap().id.clone().unwrap();
    s3.copy_back(&id(), &data).unwrap();
    assert_eq!(bucket.get(&format!("my photos/{name}")), Some(vec![1; 40]));
    assert_eq!(s3.erase(ErasableKind::Original, &id(), Some(&data)), Ok(true));
    let seen = wire.seen();
    assert_eq!(seen.len(), 5);
    for w in &seen {
        assert!(w.signature_ok(), "{} {}?{}: {:?}", w.method.as_str(), w.path, w.query, w.problem);
    }
    let copy = &seen[3];
    assert_eq!(copy.header("x-amz-copy-source"), Some(format!("/photos-test/my%20photos/o/{}?versionId={data}", id()).as_str()), "the source is this bucket's own path, encoded as a path");
}

#[test]
fn a_listing_page_that_says_more_follow_and_gives_no_token_is_unfinished() {
    // Kotlin `S3ClientTest`: the page says so. The whole listing (`list`) is then refused: no caller gets a short list.
    let rig = ClientRig::new("");
    let s3 = rig.s3();
    for n in 0..5 {
        rig.bucket.put(&format!("q/{n}"), &[1]);
    }
    let whole = s3.list_page("q/", 1000, None).unwrap();
    assert_eq!((whole.keys.len(), whole.next.clone(), whole.unfinished), (5, None, false));
    rig.bucket.quirks(|q| q.list_page_size = Some(2));
    let first = s3.list_page("q/", 1000, None).unwrap();
    assert_eq!((first.keys.len(), first.next.is_some(), first.unfinished), (2, true, false));
    rig.bucket.quirks(|q| q.list_drops_token = true);
    let cut = s3.list_page("q/", 1000, None).unwrap();
    assert_eq!((cut.keys.len(), cut.next.clone(), cut.unfinished), (2, None, true), "more follow, and nothing to ask for them with");
    assert_eq!(s3.list("q/"), Err(CloudError::BadAnswer(gcb_engine::bucket::client::LIST_UNFINISHED)), "a part of the names is never given as all of them");
}

#[test]
fn a_ranged_read_keeps_the_etag_of_its_answer() {
    let rig = ClientRig::new("");
    let s3 = rig.s3();
    let bytes: Vec<u8> = (0..200u8).collect();
    s3.put("o/a", bytes.clone(), &[]).unwrap();
    let a = s3.get_ranged("o/a", 10, 19).unwrap();
    assert_eq!(a, RangedAnswer { status: 206, content_range: Some("bytes 10-19/200".to_owned()), bytes: bytes[10..20].to_vec(), etag: Some(md5::etag(&bytes)) });
    rig.bucket.quirks(|q| q.ignores_range = true);
    let whole = s3.get_ranged("o/a", 10, 19).unwrap();
    assert_eq!((whole.status, whole.bytes.len(), whole.etag), (200, 0, Some(md5::etag(&bytes))), "the tag is kept whatever the status");
}

fn head_with(headers: &[(&str, &str)]) -> S3Head {
    let rig = ClientRig::new("");
    let mut all = vec![("Content-Length".to_owned(), "40".to_owned())];
    all.extend(headers.iter().map(|(n, v)| ((*n).to_owned(), (*v).to_owned())));
    rig.bucket.inject(1, Fault::Status { code: 200, error_code: None, headers: all }, |s: &Seen| s.method == Method::Head);
    rig.s3().head("o/a").unwrap().unwrap()
}

#[test]
fn a_head_says_the_storage_class_and_an_archive_state_as_they_came() {
    // Kotlin `S3Head.standard`: the standard class, or a provider that names none; any class named otherwise, or an archive state, is not.
    let plain = head_with(&[]);
    assert_eq!((plain.storage_class.clone(), plain.archive.clone(), plain.modified_ms, plain.standard()), (None, None, None, true));
    assert!(head_with(&[("x-amz-storage-class", " standard ")]).standard());
    assert!(!head_with(&[("x-amz-storage-class", "STANDARD_IA")]).standard() && !head_with(&[("x-amz-storage-class", "")]).standard());
    let cold = head_with(&[("x-amz-storage-class", "GLACIER")]);
    assert_eq!((cold.storage_class.as_deref(), cold.standard()), (Some("GLACIER"), false));
    let tiered = head_with(&[("x-amz-storage-class", "STANDARD"), ("x-amz-archive-status", "ARCHIVE_ACCESS")]);
    assert_eq!((tiered.archive.as_deref(), tiered.standard()), (Some("ARCHIVE_ACCESS"), false));
    let thawing = head_with(&[("x-amz-restore", "ongoing-request=\"true\"")]);
    assert_eq!((thawing.archive.as_deref(), thawing.standard()), (Some("ongoing-request=\"true\""), false));
    let both = head_with(&[("x-amz-restore", "r"), ("x-amz-archive-status", "a")]);
    assert_eq!(both.archive.as_deref(), Some("a"), "the archive status first");
    assert_eq!(head_with(&[("Last-Modified", "Sun, 06 Nov 1994 08:49:37 GMT")]).modified_ms, Some(784_111_777_000));
    assert_eq!(head_with(&[("Last-Modified", "1994-11-06T08:49:37Z")]).modified_ms, None);
}
