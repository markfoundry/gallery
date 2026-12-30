//! The in-memory bucket behaves as S3 and the Kotlin FakeS3Server do: every stream's tests rest on it.

mod common;

use gcb_core::hash::sha256_hex;
use gcb_engine::cancel::Cancel;
use gcb_engine::md5;
use gcb_engine::ports::{Call, Door, Header, Method, NetError};
use gcb_engine::testkit::{Fault, MemBucket, MIN_PART};
use std::sync::Arc;

fn bucket() -> MemBucket {
    MemBucket::new("s3.example.test", "photos-test")
}

fn put(key: &str, bytes: &[u8]) -> Call {
    let mut c = Call::new(Method::Put, Some(key));
    c.body = Some(bytes.to_vec());
    c.payload_sha256 = sha256_hex(bytes);
    c
}

fn get(key: &str) -> Call {
    Call::new(Method::Get, Some(key))
}

fn ranged(key: &str, range: &str) -> Call {
    let mut c = get(key);
    c.headers.push(Header::new("Range", range));
    c
}

fn list(prefix: &str, max: usize, after: Option<&str>) -> Call {
    let mut c = Call::new(Method::Get, None);
    c.query = vec![("list-type".to_owned(), "2".to_owned()), ("prefix".to_owned(), prefix.to_owned()), ("max-keys".to_owned(), max.to_string())];
    if let Some(a) = after {
        c.query.push(("continuation-token".to_owned(), a.to_owned()));
    }
    c
}

/// Every `<Key>` of a listing page and its continuation, read the plain way.
fn keys_of(xml: &[u8]) -> (Vec<String>, Option<String>) {
    let text = String::from_utf8(xml.to_vec()).unwrap();
    let keys = text.split("<Key>").skip(1).map(|r| r.split("</Key>").next().unwrap().replace("&amp;", "&").replace("&lt;", "<")).collect();
    let next = text.split("<NextContinuationToken>").nth(1).map(|r| r.split('<').next().unwrap().to_owned());
    (keys, next)
}

#[test]
fn put_then_get_and_head_with_an_md5_etag() {
    let b = bucket();
    let d = b.door();
    let r = d.send(put("o/ab", b"hello")).unwrap();
    assert_eq!(r.status, 200);
    assert_eq!(r.header("etag"), Some(md5::etag(b"hello").as_str()));
    let g = d.send(get("o/ab")).unwrap();
    assert_eq!((g.status, g.body.as_slice()), (200, &b"hello"[..]));
    let h = d.send(Call::new(Method::Head, Some("o/ab"))).unwrap();
    assert_eq!((h.status, h.header("content-length"), h.body.len()), (200, Some("5"), 0));
    assert!(g.header("Date").unwrap().ends_with(" GMT"));
}

#[test]
fn a_missing_key_is_404_with_no_such_key_but_a_head_has_no_text() {
    let b = bucket();
    let d = b.door();
    let g = d.send(get("nope")).unwrap();
    assert_eq!(g.status, 404);
    assert!(String::from_utf8_lossy(&g.error_body).contains("<Code>NoSuchKey</Code>"));
    let h = d.send(Call::new(Method::Head, Some("nope"))).unwrap();
    assert_eq!((h.status, h.error_body.len()), (404, 0));
}

#[test]
fn a_body_whose_hash_is_not_the_signed_one_is_refused() {
    let b = bucket();
    let mut c = put("x", b"abc");
    c.payload_sha256 = sha256_hex(b"abd");
    let r = b.door().send(c).unwrap();
    assert_eq!(r.status, 400);
    assert!(b.get("x").is_none());
}

#[test]
fn ranges_answer_206_with_content_range_and_416_past_the_end() {
    let b = bucket();
    b.put("v", b"0123456789");
    let d = b.door();
    let r = d.send(ranged("v", "bytes=2-5")).unwrap();
    assert_eq!((r.status, r.body.as_slice(), r.header("content-range")), (206, &b"2345"[..], Some("bytes 2-5/10")));
    let open = d.send(ranged("v", "bytes=7-")).unwrap();
    assert_eq!((open.body.as_slice(), open.header("content-range")), (&b"789"[..], Some("bytes 7-9/10")));
    let past_end = d.send(ranged("v", "bytes=8-100")).unwrap();
    assert_eq!((past_end.status, past_end.header("content-range")), (206, Some("bytes 8-9/10")));
    let suffix = d.send(ranged("v", "bytes=-3")).unwrap();
    assert_eq!(suffix.body, b"789");
    let none = d.send(ranged("v", "bytes=10-")).unwrap();
    assert_eq!((none.status, none.header("content-range")), (416, Some("bytes */10")));
    b.quirks(|q| q.ignores_range = true);
    let whole = d.send(ranged("v", "bytes=2-5")).unwrap();
    assert_eq!((whole.status, whole.body.len(), whole.header("content-range")), (200, 10, None));
}

#[test]
fn listing_is_ascending_utf8_with_continuation_and_prefix() {
    let b = bucket();
    // U+FFFD sorts before U+10000 in UTF-8 (and after it in UTF-16): S3 lists by bytes.
    for k in ["o/b", "o/a", "o/\u{10000}", "o/\u{fffd}", "o/a&b", "x/1", "o/"] {
        b.put(k, k.as_bytes());
    }
    let d = b.door();
    let mut seen = Vec::new();
    let mut after: Option<String> = None;
    let mut pages = 0;
    loop {
        let r = d.send(list("o/", 2, after.as_deref())).unwrap();
        let (keys, next) = keys_of(&r.body);
        assert!(keys.len() <= 2);
        seen.extend(keys);
        pages += 1;
        match next {
            Some(n) => after = Some(n),
            None => break,
        }
    }
    assert_eq!(seen, ["o/", "o/a", "o/a&b", "o/b", "o/\u{fffd}", "o/\u{10000}"]);
    assert_eq!(pages, 3);
    let mut sorted = seen.clone();
    sorted.sort();
    assert_eq!(seen, sorted, "Rust's str order is UTF-8 byte order");
}

#[test]
fn a_listing_page_size_quirk_overrides_max_keys() {
    let b = bucket();
    for i in 0..5 {
        b.put(&format!("k{i}"), b"x");
    }
    b.quirks(|q| q.list_page_size = Some(1));
    let r = b.door().send(list("", 1000, None)).unwrap();
    let (keys, next) = keys_of(&r.body);
    assert_eq!((keys.len(), next.is_some()), (1, true));
}

#[test]
fn delete_removes_and_a_versioned_bucket_hides_instead() {
    let b = bucket();
    b.put("k", b"1");
    assert_eq!(b.door().send(Call::new(Method::Delete, Some("k"))).unwrap().status, 204);
    assert_eq!((b.get("k"), b.versions("k")), (None, 0));

    let v = MemBucket::versioned("h.test", "b-test");
    let d = v.door();
    d.send(put("k", b"1")).unwrap();
    d.send(put("k", b"2")).unwrap();
    d.send(Call::new(Method::Delete, Some("k"))).unwrap();
    assert_eq!(v.versions("k"), 3, "two versions and a delete marker stay");
    assert_eq!(d.send(get("k")).unwrap().status, 404);
    assert!(keys_of(&d.send(list("", 1000, None)).unwrap().body).0.is_empty());
    assert!(v.dump().is_empty());
}

#[test]
fn injected_faults_answer_in_place_of_the_bucket_and_are_counted() {
    let b = bucket();
    b.put("k", b"x");
    b.inject(2, Fault::status(503, "SlowDown"), |s| s.method == Method::Get);
    let d = b.door();
    let r = d.send(get("k")).unwrap();
    assert_eq!(r.status, 503);
    assert!(String::from_utf8_lossy(&r.error_body).contains("SlowDown"));
    assert_eq!(d.send(get("k")).unwrap().status, 503);
    assert_eq!(d.send(get("k")).unwrap().status, 200);
    b.inject(1, Fault::Status { code: 301, error_code: None, headers: vec![] }, |_| true);
    assert_eq!(d.send(get("k")).unwrap_err(), NetError::HttpStatus { code: 301 });
    b.inject(1, Fault::Drop, |_| true);
    assert_eq!(d.send(get("k")).unwrap_err(), NetError::Unreachable);
    assert_eq!(b.count(Method::Get, "k"), 5);
}

#[test]
fn consent_off_refuses_before_the_bucket_sees_the_call() {
    let b = bucket();
    b.set_allowed(false);
    assert_eq!(b.door().send(get("k")).unwrap_err(), NetError::ConsentRequired);
    assert!(b.requests().is_empty());
    b.set_allowed(true);
    assert_eq!(b.door().send(get("k")).unwrap().status, 404);
}

#[test]
fn a_cancel_ends_a_slow_call_and_refuses_the_next_but_not_another_door() {
    let b = bucket();
    b.put("k", b"x");
    b.inject(1, Fault::Slow { ms: 10_000 }, |_| true);
    let cancel = Cancel::new();
    let d = b.door();
    cancel.watch(d.clone());
    let started = std::time::Instant::now();
    std::thread::scope(|s| {
        let call = s.spawn(|| d.send(get("k")));
        std::thread::sleep(std::time::Duration::from_millis(30));
        cancel.cancel();
        assert_eq!(call.join().unwrap().unwrap_err(), NetError::Stopped);
    });
    assert!(started.elapsed().as_secs() < 5);
    assert_eq!(d.send(get("k")).unwrap_err(), NetError::Stopped);
    assert_eq!(b.door().send(get("k")).unwrap().status, 200);
    let late = b.door();
    cancel.watch(late.clone());
    assert_eq!(late.send(get("k")).unwrap_err(), NetError::Stopped, "a door watched after the stop is cancelled at once");
}

#[test]
fn parallel_calls_are_counted_at_once() {
    let b = bucket();
    b.inject(4, Fault::Slow { ms: 50 }, |_| true);
    let d: Arc<dyn Door> = b.door();
    std::thread::scope(|s| {
        for i in 0..4 {
            let d = d.clone();
            s.spawn(move || d.send(put(&format!("p{i}"), b"x")).unwrap());
        }
    });
    assert_eq!(b.keys().len(), 4);
    assert!(b.most_at_once() >= 2, "the slow calls overlapped");
}

#[test]
fn a_skewed_phone_clock_is_refused_with_the_right_date_until_adjusted() {
    let b = bucket();
    b.quirks(|q| q.max_skew_ms = Some(15 * 60_000));
    b.set_phone_skew_ms(-3_600_000);
    let d = b.door();
    let r = d.send(get("k")).unwrap();
    assert_eq!(r.status, 403);
    assert!(String::from_utf8_lossy(&r.error_body).contains("RequestTimeTooSkewed"));
    d.adjust_clock(b.now_ms());
    assert_eq!(d.now_ms(), b.now_ms());
    assert_eq!(d.send(get("k")).unwrap().status, 404);
}

fn param_call(method: Method, key: &str, query: &[(&str, &str)], body: Option<Vec<u8>>) -> Call {
    let mut c = Call::new(method, Some(key));
    c.query = query.iter().map(|(k, v)| (k.to_string(), v.to_string())).collect();
    if let Some(b) = body {
        c.payload_sha256 = sha256_hex(&b);
        c.body = Some(b);
    }
    c
}

fn field(xml: &[u8], name: &str) -> String {
    let t = String::from_utf8_lossy(xml);
    t.split(&format!("<{name}>")).nth(1).unwrap().split('<').next().unwrap().to_owned()
}

#[test]
fn multipart_needs_two_parts_the_answered_etags_and_5_mb_but_the_last() {
    let b = bucket();
    let d = b.door();
    let id = field(&d.send(param_call(Method::Post, "big", &[("uploads", "")], None)).unwrap().body, "UploadId");
    let one = vec![1u8; MIN_PART];
    let two = vec![2u8; 10];
    let e1 = d.send(param_call(Method::Put, "big", &[("partNumber", "1"), ("uploadId", &id)], Some(one.clone()))).unwrap().header("etag").unwrap().to_owned();
    let e2 = d.send(param_call(Method::Put, "big", &[("partNumber", "2"), ("uploadId", &id)], Some(two.clone()))).unwrap().header("etag").unwrap().to_owned();
    let listed = d.send(param_call(Method::Get, "big", &[("uploadId", &id)], None)).unwrap();
    assert_eq!(String::from_utf8_lossy(&listed.body).matches("<Part>").count(), 2);
    let uploads = d.send({
        let mut c = Call::new(Method::Get, None);
        c.query = vec![("uploads".to_owned(), String::new())];
        c
    });
    assert!(String::from_utf8_lossy(&uploads.unwrap().body).contains(&id));
    let doc = |a: &str, b: &str| format!("<CompleteMultipartUpload><Part><PartNumber>1</PartNumber><ETag>{a}</ETag></Part><Part><PartNumber>2</PartNumber><ETag>{b}</ETag></Part></CompleteMultipartUpload>").into_bytes();
    let wrong = d.send(param_call(Method::Post, "big", &[("uploadId", &id)], Some(doc(&e2, &e2)))).unwrap();
    assert_eq!(wrong.status, 400);
    let ok = d.send(param_call(Method::Post, "big", &[("uploadId", &id)], Some(doc(&e1, &e2)))).unwrap();
    assert_eq!(ok.status, 200);
    assert_eq!(b.get("big").unwrap(), [one, two].concat());
    assert_eq!(b.open_uploads(), 0);

    let small = field(&d.send(param_call(Method::Post, "s", &[("uploads", "")], None)).unwrap().body, "UploadId");
    let s1 = d.send(param_call(Method::Put, "s", &[("partNumber", "1"), ("uploadId", &small)], Some(vec![0; 10]))).unwrap().header("etag").unwrap().to_owned();
    let s2 = d.send(param_call(Method::Put, "s", &[("partNumber", "2"), ("uploadId", &small)], Some(vec![0; 10]))).unwrap().header("etag").unwrap().to_owned();
    let r = d.send(param_call(Method::Post, "s", &[("uploadId", &small)], Some(doc(&s1, &s2)))).unwrap();
    assert!(String::from_utf8_lossy(&r.error_body).contains("EntityTooSmall"));
    assert_eq!(d.send(param_call(Method::Delete, "s", &[("uploadId", &small)], None)).unwrap().status, 204);
    assert_eq!(b.open_uploads(), 0);
}

#[test]
fn bad_writes_store_or_answer_what_was_not_sent() {
    let b = bucket();
    let d = b.door();
    b.quirks(|q| q.wrong_etags = 1);
    let r = d.send(put("a", b"abc")).unwrap();
    assert_ne!(r.header("etag"), Some(md5::etag(b"abc").as_str()));
    assert_eq!(b.get("a").unwrap(), b"abc");
    b.quirks(|q| q.flips_bit = 1);
    let r = d.send(put("b", b"abc")).unwrap();
    assert_ne!(b.get("b").unwrap(), b"abc");
    assert_eq!(r.header("etag"), Some(md5::etag(&b.get("b").unwrap()).as_str()));
    b.quirks(|q| q.stores_wrong = 1);
    d.send(put("c", b"abc")).unwrap();
    assert_eq!(b.get("c").unwrap().len(), 4);
    d.send(put("c", b"abc")).unwrap();
    assert_eq!(b.get("c").unwrap(), b"abc", "only the next write is bad");
}

#[test]
fn a_bucket_goes_to_a_directory_and_back() {
    let b = bucket();
    b.put("repo.json", b"{}");
    b.put("o/aa/bb", b"sealed");
    b.put("x/0001", b"segment");
    let root = std::path::Path::new(env!("CARGO_TARGET_TMPDIR")).join(format!("bucket-dir-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&root);
    assert_eq!(common::bucket_dir::dump(&b, &root).unwrap(), 3);
    let again = bucket();
    assert_eq!(common::bucket_dir::load(&again, &root).unwrap(), 3);
    assert_eq!(again.dump(), b.dump());
    std::fs::remove_dir_all(&root).unwrap();
    let bad = bucket();
    bad.put("o/../k", b"x");
    assert!(common::bucket_dir::dump(&bad, &root).is_err());
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn metadata_comes_back_on_head_and_get() {
    let b = bucket();
    let d = b.door();
    let mut c = put("o/m", b"x");
    c.headers.push(Header::new("X-Amz-Meta-Size", "12"));
    d.send(c).unwrap();
    assert_eq!(d.send(Call::new(Method::Head, Some("o/m"))).unwrap().header("x-amz-meta-size"), Some("12"));
    assert_eq!(d.send(get("o/m")).unwrap().header("x-amz-meta-size"), Some("12"));
}

#[test]
fn an_encrypting_bucket_answers_its_headers_and_an_etag_that_is_not_the_md5() {
    let b = bucket();
    b.quirks(|q| q.encryption_headers = vec![("x-amz-server-side-encryption".to_owned(), "aws:kms".to_owned())]);
    let r = b.door().send(put("k", b"abc")).unwrap();
    assert_eq!(r.header("x-amz-server-side-encryption"), Some("aws:kms"));
    let tag = r.header("etag").unwrap();
    assert_eq!(tag.len(), 34);
    assert_ne!(tag, md5::etag(b"abc"));
}

#[test]
fn a_key_that_is_both_an_object_and_a_folder_cannot_go_to_a_directory() {
    let b = bucket();
    b.put("a", b"1");
    b.put("a/b", b"2");
    let root = std::path::Path::new(env!("CARGO_TARGET_TMPDIR")).join(format!("bucket-clash-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&root);
    assert!(common::bucket_dir::dump(&b, &root).is_err());
    let _ = std::fs::remove_dir_all(&root);
}

#[test]
fn the_mem_store_appends_keeps_its_room_and_can_break() {
    use gcb_engine::ports::{PortError, Store};
    use gcb_engine::testkit::MemStore;
    let s = MemStore::new();
    s.append("j".into(), b"ab".to_vec()).unwrap();
    s.append("j".into(), b"cd".to_vec()).unwrap();
    assert_eq!(s.read("j".into()).unwrap().unwrap(), b"abcd");
    assert_eq!(s.read_range("j".into(), 1, 2).unwrap().unwrap(), b"bc");
    *s.room.lock().unwrap() = Some(6);
    assert_eq!(s.replace("k".into(), b"xyz".to_vec()), Err(PortError::Full));
    s.replace("k".into(), b"xy".to_vec()).unwrap();
    assert_eq!(s.free_bytes(), 0);
    s.broken.store(true, std::sync::atomic::Ordering::SeqCst);
    assert!(matches!(s.append("j".into(), b"e".to_vec()), Err(PortError::Failed { .. })));
    assert_eq!(s.list("j".into()).unwrap().len(), 1);
}

#[test]
fn a_bucket_can_answer_another_range_or_another_object() {
    let b = bucket();
    b.put("v", b"0123456789");
    let d = b.door();
    b.quirks(|q| q.range_shift = 1);
    let r = d.send(ranged("v", "bytes=2-5")).unwrap();
    assert_eq!((r.body.as_slice(), r.header("content-range")), (&b"3456"[..], Some("bytes 3-6/10")));
    b.quirks(|q| {
        q.range_shift = 0;
        q.content_range_total_shift = 5;
    });
    assert_eq!(d.send(ranged("v", "bytes=2-5")).unwrap().header("content-range"), Some("bytes 2-5/15"));
}

#[test]
fn random_etags_differ_for_the_same_bytes() {
    let b = bucket();
    b.quirks(|q| q.random_etags = true);
    let d = b.door();
    let one = d.send(put("k", b"abc")).unwrap().header("etag").unwrap().to_owned();
    let two = d.send(put("k", b"abc")).unwrap().header("etag").unwrap().to_owned();
    assert_ne!(one, two);
    assert_ne!(one, md5::etag(b"abc"));
    assert_eq!(b.get("k").unwrap(), b"abc");
}

#[test]
fn a_flipped_bit_moves_each_time_so_a_second_write_answers_another_etag() {
    let b = bucket();
    let d = b.door();
    b.quirks(|q| q.flips_bit = 2);
    let first = d.send(put("a", &[7; 50])).unwrap().header("etag").map(str::to_owned);
    let second = d.send(put("a", &[7; 50])).unwrap().header("etag").map(str::to_owned);
    assert_ne!(first, second);
    assert_eq!(b.get("a").unwrap().len(), 50, "the length is kept");
}

#[test]
fn a_listing_of_empty_pages_never_ends_and_each_has_a_new_token() {
    let b = bucket();
    b.put("o/a", b"1");
    b.quirks(|q| q.list_empty_forever = true);
    let d = b.door();
    let (keys, t1) = keys_of(&d.send(list("o/", 10, None)).unwrap().body);
    assert_eq!((keys.len(), t1.as_deref()), (0, Some("page-1")));
    let (_, t2) = keys_of(&d.send(list("o/", 10, t1.as_deref())).unwrap().body);
    assert_eq!(t2.as_deref(), Some("page-2"));
}

#[test]
fn a_padded_token_is_sent_back_and_still_continues_where_it_left() {
    let b = bucket();
    for k in ["o/a", "o/b", "o/c"] {
        b.put(k, b"1");
    }
    b.quirks(|q| q.list_token_padding = 3000);
    let d = b.door();
    let (keys, token) = keys_of(&d.send(list("o/", 2, None)).unwrap().body);
    assert_eq!(keys, ["o/a", "o/b"]);
    let token = token.unwrap();
    assert!(token.len() > 3000 && token.ends_with("ttt"));
    let (keys, next) = keys_of(&d.send(list("o/", 2, Some(&token))).unwrap().body);
    assert_eq!((keys, next), (vec!["o/c".to_owned()], None));
}

#[test]
fn a_listing_can_name_another_size_than_the_object_has() {
    let b = bucket();
    b.put("o/a", b"abc");
    b.quirks(|q| {
        q.listed_sizes.insert("o/a".to_owned(), 99);
    });
    let body = String::from_utf8(b.door().send(list("o/", 10, None)).unwrap().body).unwrap();
    assert!(body.contains("<Size>99</Size>"), "{body}");
    assert_eq!(b.get("o/a").unwrap(), b"abc");
}

#[test]
fn a_ranged_answer_can_say_a_total_no_number_holds() {
    let b = bucket();
    b.put("o/a", &[1; 100]);
    b.quirks(|q| {
        q.content_range_totals.insert("o/a".to_owned(), "99999999999999999999999".to_owned());
    });
    let r = b.door().send(ranged("o/a", "bytes=0-9")).unwrap();
    assert_eq!(r.header("content-range"), Some("bytes 0-9/99999999999999999999999"));
}

#[test]
fn a_listing_of_parts_honours_its_marker_and_max_unless_told_to_start_from_the_first() {
    let b = bucket();
    let d = b.door();
    let xml = d.send(param_call(Method::Post, "big", &[("uploads", "")], None)).unwrap().body;
    let id = field(&xml, "UploadId");
    for n in 1..=3u8 {
        let n_text = n.to_string();
        d.send(param_call(Method::Put, "big", &[("partNumber", &n_text), ("uploadId", &id)], Some(vec![n; 10]))).unwrap();
    }
    let parts = |q: &[(&str, &str)]| {
        let mut all = vec![("uploadId", id.as_str())];
        all.extend_from_slice(q);
        let body = String::from_utf8(d.send(param_call(Method::Get, "big", &all, None)).unwrap().body).unwrap();
        body.split("<PartNumber>").skip(1).map(|p| p.split('<').next().unwrap().to_owned()).collect::<Vec<_>>()
    };
    assert_eq!(parts(&[("part-number-marker", "1"), ("max-parts", "1")]), ["2"]);
    assert_eq!(parts(&[]), ["1", "2", "3"]);
    b.quirks(|q| q.list_parts_from_start = true);
    assert_eq!(parts(&[("part-number-marker", "1"), ("max-parts", "1")]), ["1"]);
}

#[test]
fn a_listing_of_parts_names_the_etag_of_what_is_held_not_the_one_answered() {
    let b = bucket();
    let d = b.door();
    let id = field(&d.send(param_call(Method::Post, "big", &[("uploads", "")], None)).unwrap().body, "UploadId");
    b.quirks(|q| q.wrong_etags = 1);
    let answered = d.send(param_call(Method::Put, "big", &[("partNumber", "1"), ("uploadId", &id)], Some(vec![5; 10]))).unwrap();
    let listed = d.send(param_call(Method::Get, "big", &[("uploadId", &id)], None)).unwrap().body;
    assert_eq!(field(&listed, "ETag").replace("&quot;", "\""), md5::etag(&[5; 10]));
    assert_ne!(answered.header("etag"), Some(md5::etag(&[5; 10]).as_str()));
}

#[test]
fn a_hook_runs_in_the_middle_of_a_call_with_no_lock_held_and_is_counted() {
    let b = bucket();
    let inner = b.clone();
    b.on_request(move |seen| {
        if seen.method == Method::Get {
            // The bucket can be used from inside: an object appears while the call is under way.
            inner.put("o/late", b"x");
            assert!(!inner.requests().is_empty());
        }
    });
    let d = b.door();
    assert_eq!(d.send(get("o/late")).unwrap().body, b"x");
    b.clear_on_request();
    b.remove("o/late");
    assert_eq!(d.send(get("o/late")).unwrap().status, 404);
}

#[test]
fn a_hook_that_holds_a_call_counts_it_as_being_answered() {
    let b = bucket();
    let gate = Arc::new(std::sync::Barrier::new(2));
    let g = gate.clone();
    b.on_request(move |_| {
        g.wait();
    });
    let d1 = b.door();
    let d2 = b.door();
    let t = std::thread::spawn(move || d1.send(get("a")).map(|r| r.status));
    assert_eq!(d2.send(get("b")).unwrap().status, 404);
    assert_eq!(t.join().unwrap(), Ok(404));
    assert_eq!(b.most_at_once(), 2);
}
