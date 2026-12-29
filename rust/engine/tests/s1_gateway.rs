//! The gateway against a signature-checking transport in front of the bucket (Kotlin BucketGatewayTest and
//! FakeS3ServerPresignTest): what it sends, what it refuses, that it never follows a redirect, and that S3Client's every
//! call is signed the way S3 checks it.

use gcb_core::hash::sha256_hex;
use gcb_core::sigv4;
use gcb_engine::bucket::client::S3Client;
use gcb_engine::bucket::gateway::{AccessKeys, Gateway, GatewayDoors, USER_AGENT};
use gcb_engine::cancel::Cancel;
use gcb_engine::destination::Destination;
use gcb_engine::error::CloudError;
use gcb_engine::ports::{Call, Clock, Consent, Door, Header, HttpRequest, Method, NetError, NoLog, Response, Transport, Transports};
use gcb_engine::repository::BucketDoors;
use gcb_engine::testkit::{Allow, Fault, ManualClock, MemBucket, SignedBucket};
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};

fn key_id() -> String {
    ["KEYID", "EXAMPLE0001"].concat()
}

fn signing() -> String {
    ["sig", "EXAMPLEKEY0001"].concat()
}

fn access(id: &str, sk: &str) -> AccessKeys {
    AccessKeys { key_id: id.to_owned(), sk: sk.to_owned().into() }
}

struct Net {
    bucket: MemBucket,
    wire: Arc<SignedBucket>,
    consent: Arc<Allow>,
    clock: Arc<ManualClock>,
}

impl Net {
    fn new(bucket_name: &str) -> Net {
        let bucket = MemBucket::new("s3.example.test", bucket_name);
        Net { wire: SignedBucket::new(&bucket, &key_id(), &signing(), "us-west-004"), consent: Arc::new(Allow::default()), clock: Arc::new(ManualClock::new(bucket.now_ms())), bucket }
    }

    fn to(&self) -> Destination {
        Destination { host: "s3.example.test".to_owned(), bucket: self.bucket.door().bucket(), prefix: String::new(), region: "us-west-004".to_owned() }
    }

    fn gateway_with(&self, keys: AccessKeys, consent: Arc<dyn Consent>) -> Gateway {
        Gateway::new(self.to(), keys, self.wire.clone(), consent, self.clock.clone()).unwrap()
    }

    fn gateway(&self) -> Gateway {
        self.gateway_with(access(&key_id(), &signing()), self.consent.clone())
    }
}

fn put(g: &Gateway, key: &str, body: &[u8], meta: &[(&str, &str)]) -> Result<Response, NetError> {
    let mut c = Call::new(Method::Put, Some(key));
    c.headers.push(Header::new("Content-Type", "application/octet-stream"));
    c.headers.extend(meta.iter().map(|(n, v)| Header::new(n, v)));
    c.payload_sha256 = sha256_hex(body);
    c.body = Some(body.to_vec());
    g.send(c)
}

#[test]
fn a_put_is_signed_with_the_real_payload_hash_and_sends_only_the_allowed_headers() {
    let net = Net::new("photos-test");
    let body: Vec<u8> = (0..5000u32).map(|i| (i * 31) as u8).collect();
    assert_eq!(put(&net.gateway(), "o/abc", &body, &[("x-amz-meta-gcb-m", "tag")]).unwrap().status, 200);
    let seen = net.wire.seen();
    let seen = seen.first().unwrap();
    assert!(seen.signature_ok(), "{:?}", seen.problem);
    assert_eq!(seen.header("x-amz-content-sha256"), Some(sha256_hex(&body).as_str()));
    assert_eq!(seen.header("content-type"), Some("application/octet-stream"));
    assert_eq!(seen.header("user-agent"), Some(USER_AGENT));
    assert_eq!(net.bucket.get("o/abc").unwrap(), body);
    let allowed = ["authorization", "x-amz-date", "x-amz-content-sha256", "x-amz-meta-gcb-m", "content-type", "range", "user-agent", "host"];
    let extra: Vec<&str> = seen.headers.iter().map(|(n, _)| n.as_str()).filter(|n| !allowed.contains(n)).collect();
    assert!(extra.is_empty(), "no cookie, referer, origin or identifier: {extra:?}");
    let head = net.gateway().send(Call::new(Method::Head, Some("o/abc"))).unwrap();
    assert_eq!(head.header("x-amz-meta-gcb-m"), Some("tag"));
}

#[test]
fn no_consent_means_no_request_and_withdrawing_stops_the_next_one() {
    let net = Net::new("photos-test");
    net.consent.0.store(false, Ordering::SeqCst);
    assert_eq!(net.gateway().send(Call::new(Method::Head, None)), Err(NetError::ConsentRequired));
    assert_eq!(net.wire.seen().len(), 0);
    net.consent.0.store(true, Ordering::SeqCst);
    net.gateway().send(Call::new(Method::Head, None)).unwrap();
    assert_eq!(net.wire.seen().len(), 1);
    net.consent.0.store(false, Ordering::SeqCst);
    assert_eq!(put(&net.gateway(), "o/x", &[0; 10], &[]), Err(NetError::ConsentRequired));
    assert_eq!(net.wire.seen().len(), 1, "withdrawn: not one more request");
}

#[test]
fn a_header_that_is_not_on_the_list_is_refused_before_any_request_is_made() {
    let net = Net::new("photos-test");
    for name in ["Cookie", "Referer", "Origin", "Authorization", "X-Amz-Date", "x-amz-storage-class", "X-Forwarded-For", "User-Agent", "Host", "Expect"] {
        let mut c = Call::new(Method::Get, Some("o/x"));
        c.headers.push(Header::new(name, "v"));
        assert_eq!(net.gateway().send(c), Err(NetError::BadRequestHeader { header: name.to_owned() }), "{name}");
    }
    let mut c = Call::new(Method::Get, Some("o/x"));
    c.headers.push(Header::new("x-amz-meta-name", "line\nbreak"));
    assert!(matches!(net.gateway().send(c), Err(NetError::BadRequestHeader { .. })), "a value that cannot be sent as it is");
    assert_eq!(net.wire.seen().len(), 0);
}

#[test]
fn a_redirect_is_never_followed_and_every_redirect_status_is_an_error() {
    let net = Net::new("photos-test");
    let other = Net::new("other-bucket");
    for code in [301, 302, 303, 307, 308] {
        net.bucket.inject(1, Fault::Status { code, error_code: None, headers: vec![("Location".to_owned(), "https://elsewhere.test/other-bucket/o/x".to_owned())] }, |_| true);
        assert_eq!(net.gateway().send(Call::new(Method::Get, Some("o/x"))), Err(NetError::HttpStatus { code }));
    }
    assert_eq!(net.wire.seen().len(), 5);
    assert_eq!(other.wire.seen().len(), 0, "the Authorization header never reached another host");
}

#[test]
fn a_wrong_key_and_a_wrong_signing_value_are_answered_403_with_the_code_in_the_error_text() {
    let net = Net::new("photos-test");
    let wrong_id = net.gateway_with(access("NOTTHEKEY00000001", "x"), net.consent.clone()).send(Call::new(Method::Get, None)).unwrap();
    assert_eq!(wrong_id.status, 403);
    assert!(String::from_utf8_lossy(&wrong_id.error_body).contains("InvalidAccessKeyId"));
    let wrong = net.gateway_with(access(&key_id(), &["wrong", "value"].concat()), net.consent.clone()).send(Call::new(Method::Get, Some("o/x"))).unwrap();
    assert_eq!(wrong.status, 403);
    assert!(String::from_utf8_lossy(&wrong.error_body).contains("SignatureDoesNotMatch"));
    assert!(net.wire.seen().iter().all(|w| !w.signature_ok()));
}

/// A transport whose every answer is a 500 with a long text.
struct Loud;

impl Transport for Loud {
    fn send(&self, _: HttpRequest) -> Result<Response, NetError> {
        Ok(Response { status: 500, error_body: vec![b'x'; 20_000], ..Response::default() })
    }

    fn cancel_all(&self) {}
}

#[test]
fn the_error_text_is_capped_at_4_kib() {
    let net = Net::new("photos-test");
    let g = Gateway::new(net.to(), access(&key_id(), &signing()), Arc::new(Loud), net.consent.clone(), net.clock.clone()).unwrap();
    let r = g.send(Call::new(Method::Get, Some("o/x"))).unwrap();
    assert_eq!((r.status, r.error_body.len()), (500, 4096));
}

#[test]
fn a_head_gives_the_length_and_no_body_and_a_ranged_get_gives_the_window() {
    let net = Net::new("photos-test");
    let body: Vec<u8> = (0..3000u32).map(|i| i as u8).collect();
    put(&net.gateway(), "o/r", &body, &[]).unwrap();
    let head = net.gateway().send(Call::new(Method::Head, Some("o/r"))).unwrap();
    assert_eq!((head.status, head.header("Content-Length"), head.body.len()), (200, Some("3000"), 0));
    let mut c = Call::new(Method::Get, Some("o/r"));
    c.headers.push(Header::new("Range", "bytes=100-199"));
    let r = net.gateway().send(c).unwrap();
    assert_eq!((r.status, r.body.clone()), (206, body[100..200].to_vec()));
    assert_eq!(net.gateway().send(Call::new(Method::Head, Some("o/missing"))).unwrap().status, 404);
    assert!(net.wire.seen().iter().all(|w| w.signature_ok()));
}

#[test]
fn a_key_with_spaces_and_symbols_and_a_dotted_bucket_are_signed_as_sent() {
    let net = Net::new("my.photos.2026");
    let g = net.gateway();
    put(&g, "pre fix/o/a b$c+d", &[0; 7], &[]).unwrap();
    assert!(net.wire.seen()[0].signature_ok(), "{:?}", net.wire.seen()[0].problem);
    assert!(net.bucket.get("pre fix/o/a b$c+d").is_some());
    let mut list = Call::new(Method::Get, None);
    list.query = vec![("list-type".to_owned(), "2".to_owned()), ("prefix".to_owned(), "pre fix/o/".to_owned()), ("max-keys".to_owned(), "1".to_owned())];
    assert_eq!(g.send(list).unwrap().status, 200);
    assert!(net.wire.seen()[1].signature_ok(), "{:?}", net.wire.seen()[1].problem);
}

#[test]
fn a_dropped_connection_is_an_unreachable_error_that_can_be_retried() {
    let net = Net::new("photos-test");
    net.bucket.inject(5, Fault::Drop, |_| true);
    let e = net.gateway().send(Call::new(Method::Head, Some("o/x"))).unwrap_err();
    assert_eq!(e, NetError::Unreachable);
    assert!(e.retryable());
}

struct Asked(Mutex<Vec<(String, String)>>, fn(&str, &str) -> bool);

impl Consent for Asked {
    fn allows(&self, host: String, bucket: String) -> bool {
        let ok = (self.1)(&host, &bucket);
        self.0.lock().unwrap().push((host, bucket));
        ok
    }
}

#[test]
fn consent_is_asked_for_the_destinations_own_host_and_bucket() {
    let net = Net::new("photos-test");
    let asked = Arc::new(Asked(Mutex::new(Vec::new()), |_, _| false));
    assert_eq!(net.gateway_with(access(&key_id(), &signing()), asked.clone()).send(Call::new(Method::Head, None)), Err(NetError::ConsentRequired));
    assert_eq!(*asked.0.lock().unwrap(), [("s3.example.test".to_owned(), "photos-test".to_owned())]);
    let other = Arc::new(Asked(Mutex::new(Vec::new()), |h, b| h == "s3.example.test" && b == "another"));
    assert_eq!(net.gateway_with(access(&key_id(), &signing()), other).send(Call::new(Method::Head, None)), Err(NetError::ConsentRequired), "consent for another bucket of the host is not consent for this one");
    assert_eq!(net.wire.seen().len(), 0);
}

#[test]
fn a_destination_that_is_no_valid_place_gets_no_door() {
    let net = Net::new("photos-test");
    let mut to = net.to();
    to.host = "127.0.0.1".to_owned();
    assert!(Gateway::new(to, access(&key_id(), &signing()), net.wire.clone(), net.consent.clone(), net.clock.clone()).is_none());
}

// ------------------------------------------------------------------------------------------------ the client through it

fn client(net: &Net, door: Arc<dyn Door>) -> S3Client {
    S3Client::new(door, "pre fix/", net.clock.clone(), Arc::new(NoLog), Cancel::new())
}

#[test]
fn every_call_of_the_client_is_signed_the_way_s3_checks_it() {
    let net = Net::new("photos-test");
    let s3 = client(&net, Arc::new(net.gateway()));
    let one = vec![1u8; gcb_engine::testkit::MIN_PART];
    s3.put("o/a+b c", b"hello".to_vec(), &[("x-amz-meta-gcb-m".to_owned(), "t".to_owned())]).unwrap();
    assert_eq!(s3.get("o/a+b c").unwrap(), b"hello");
    assert_eq!(s3.get_range("o/a+b c", 1, 3).unwrap(), b"ell");
    assert_eq!(s3.head("o/a+b c").unwrap().unwrap().tag(), Some("t"));
    assert_eq!(s3.list("o/").unwrap().len(), 1);
    let id = s3.create_upload("o/big", &[]).unwrap();
    let e1 = s3.put_part("o/big", &id, 1, one).unwrap().etag.unwrap();
    let e2 = s3.put_part("o/big", &id, 2, vec![2; 3]).unwrap().etag.unwrap();
    assert_eq!(s3.list_parts("o/big", &id).unwrap().len(), 2);
    assert_eq!(s3.list_uploads("o/").unwrap().len(), 1);
    s3.complete_upload("o/big", &id, &[(1, e1), (2, e2)]).unwrap();
    s3.delete("o/a+b c").unwrap();
    let other = s3.create_upload("o/x", &[]).unwrap();
    s3.abort_upload("o/x", &other).unwrap();
    s3.check_bucket().unwrap();
    let seen = net.wire.seen();
    assert_eq!(seen.len(), 15);
    for w in &seen {
        assert!(w.signature_ok(), "{} {}?{}: {:?}", w.method.as_str(), w.path, w.query, w.problem);
    }
}

#[test]
fn a_phone_clock_an_hour_off_is_corrected_from_the_buckets_date_and_only_the_first_call_is_signed_with_it() {
    let net = Net::new("photos-test");
    *net.wire.max_skew_ms.lock().unwrap() = Some(15 * 60_000);
    net.clock.set(net.bucket.now_ms() - 3_600_000);
    let s3 = client(&net, Arc::new(net.gateway()));
    s3.put("o/a", vec![1; 10], &[]).unwrap();
    s3.put("o/b", vec![1; 10], &[]).unwrap();
    let dates: Vec<String> = net.wire.seen().iter().map(|w| w.header("x-amz-date").unwrap().to_owned()).collect();
    assert_eq!(dates.len(), 3);
    assert_eq!(dates[0], sigv4::amz_date(net.bucket.now_ms() - 3_600_000));
    assert!(dates[1].as_str() >= sigv4::amz_date(net.bucket.now_ms()).as_str(), "signed with the bucket's time from then on");
}

#[test]
fn a_bad_answer_or_a_refused_key_through_the_gateway_reach_the_client_as_their_classes() {
    let net = Net::new("photos-test");
    let wrong = client(&net, Arc::new(net.gateway_with(access("OTHERKEYID0000001", &signing()), net.consent.clone())));
    assert_eq!(wrong.list_page("", 1, None), Err(CloudError::Unavailable(gcb_engine::error::CloudWhy::WrongKey)));
    net.consent.0.store(false, Ordering::SeqCst);
    assert_eq!(client(&net, Arc::new(net.gateway())).get("o/x"), Err(CloudError::Unavailable(gcb_engine::error::CloudWhy::NotAllowed)));
}

// ------------------------------------------------------------------------------------------------ cancel and the doors

struct Fresh {
    bucket: MemBucket,
    opened: Mutex<Vec<Arc<SignedBucket>>>,
}

impl Transports for Fresh {
    fn open(&self) -> Arc<dyn Transport> {
        let t = SignedBucket::new(&self.bucket, &key_id(), &signing(), "us-west-004");
        self.opened.lock().unwrap().push(t.clone());
        t
    }
}

#[test]
fn each_door_has_a_transport_of_its_own_so_a_cancel_ends_only_its_calls() {
    let net = Net::new("photos-test");
    let fresh = Arc::new(Fresh { bucket: net.bucket.clone(), opened: Mutex::new(Vec::new()) });
    let doors = GatewayDoors { transports: fresh.clone(), consent: net.consent.clone(), clock: net.clock.clone() };
    let a = doors.open(net.to(), access(&key_id(), &signing())).unwrap();
    let b = doors.open(net.to(), access(&key_id(), &signing())).unwrap();
    assert_eq!(fresh.opened.lock().unwrap().len(), 2);
    net.bucket.inject(1, Fault::Slow { ms: 10_000 }, |s| s.key == "o/slow");
    let a2 = a.clone();
    let slow = std::thread::spawn(move || a2.send(Call::new(Method::Get, Some("o/slow"))));
    while net.bucket.requests().is_empty() {
        std::thread::yield_now();
    }
    let cancel = Cancel::new();
    cancel.watch(a.clone());
    cancel.cancel();
    assert_eq!(slow.join().unwrap(), Err(NetError::Stopped), "the call in flight ends at once");
    assert_eq!(a.send(Call::new(Method::Head, None)), Err(NetError::Stopped), "and the door refuses every later one");
    assert_eq!(b.send(Call::new(Method::Head, None)).unwrap().status, 200, "another client's door is untouched");
    let mut bad = net.to();
    bad.bucket = "Bad Bucket".to_owned();
    assert!(doors.open(bad, access(&key_id(), &signing())).is_none());
}

#[test]
fn the_door_signs_with_the_phone_clock_plus_what_the_bucket_taught_it() {
    let net = Net::new("photos-test");
    let g = net.gateway();
    assert_eq!(g.now_ms(), net.clock.now_ms());
    g.adjust_clock(net.clock.now_ms() + 90_000);
    assert_eq!(g.now_ms(), net.clock.now_ms() + 90_000);
    net.clock.advance(1_000);
    assert_eq!(g.now_ms(), net.clock.now_ms() + 90_000, "the skew stays as the clock moves on");
}

// ------------------------------------------------------------------------------------------------ presigned addresses


const SIGNED_AT: &str = "20231114T221320Z";
const SIGNED_AT_MS: i64 = 1_700_000_000_000;

fn presigned(net: &Net, key: &str, life: u64, id: &str, sk: &str, region: &str) -> String {
    let path = format!("/{}/{key}", net.bucket.door().bucket());
    sigv4::presign(&sigv4::Credentials::new(id, sk), region, "s3.example.test", &path, SIGNED_AT, life).unwrap().0
}

fn presign_net() -> Net {
    let net = Net::new("photos-test");
    net.bucket.put("phone/o/abc", &(0..5000u32).map(|i| i as u8).collect::<Vec<_>>());
    net.wire.presign_clock_ms.store(SIGNED_AT_MS + 1000, Ordering::SeqCst);
    net
}

#[test]
fn a_presigned_ranged_get_is_answered_with_the_range() {
    let net = presign_net();
    let url = presigned(&net, "phone/o/abc", 3600, &key_id(), &signing(), "us-west-004");
    let a = net.wire.get_presigned(&url, Some("bytes=10-19")).unwrap();
    assert_eq!((a.status, a.header("Content-Range")), (206, Some("bytes 10-19/5000")));
    assert_eq!(a.body, (10..20u8).collect::<Vec<_>>());
    assert!(net.wire.seen()[0].signature_ok());
    assert_eq!(net.wire.get_presigned(&url, None).unwrap().status, 200);
}

#[test]
fn the_path_of_a_presigned_address_is_checked_from_the_key_as_s3_checks_it() {
    let net = presign_net();
    let key = "phone/Fotos \u{e9}t\u{e9}/a+b~c d/o/abc";
    net.bucket.put(key, &[1; 100]);
    let url = presigned(&net, key, 3600, &key_id(), &signing(), "us-west-004");
    assert!(url.contains("/Fotos%20%C3%A9t%C3%A9/a%2Bb~c%20d/o/abc?"), "{url}");
    assert_eq!(net.wire.get_presigned(&url, Some("bytes=10-19")).unwrap().status, 206);
    assert_eq!(net.wire.get_presigned(&url.replace("b~c", "b%7Ec"), Some("bytes=10-19")).unwrap().status, 206, "another spelling of the same key");
    assert_eq!(net.wire.get_presigned(&url.replace("a%2Bb", "a%2Cb"), Some("bytes=10-19")).unwrap().status, 403, "another key");
}

#[test]
fn a_presigned_address_is_refused_once_its_life_has_passed_and_not_before() {
    let net = presign_net();
    let url = presigned(&net, "phone/o/abc", 60, &key_id(), &signing(), "us-west-004");
    net.wire.presign_clock_ms.store(SIGNED_AT_MS + 60_000, Ordering::SeqCst);
    assert_eq!(net.wire.get_presigned(&url, Some("bytes=10-19")).unwrap().status, 206, "the last moment still reads");
    net.wire.presign_clock_ms.store(SIGNED_AT_MS + 60_001, Ordering::SeqCst);
    let late = net.wire.get_presigned(&url, Some("bytes=10-19")).unwrap();
    assert_eq!(late.status, 403);
    assert!(String::from_utf8_lossy(&late.error_body).contains("AccessDenied"));
    assert_eq!(net.wire.seen().last().unwrap().problem.as_deref(), Some("the presigned request has expired"));
}

#[test]
fn a_changed_presigned_address_is_refused() {
    let net = presign_net();
    let url = presigned(&net, "phone/o/abc", 3600, &key_id(), &signing(), "us-west-004");
    let flipped = format!("{}{}", &url[..url.len() - 1], if url.ends_with('0') { "1" } else { "0" });
    for (what, other) in [
        ("another object", url.replace("/o/abc?", "/o/abd?")),
        ("a longer life", url.replace("X-Amz-Expires=3600", "X-Amz-Expires=3601")),
        ("a changed signature", flipped),
        ("another region", presigned(&net, "phone/o/abc", 3600, &key_id(), &signing(), "us-east-1")),
        ("another value", presigned(&net, "phone/o/abc", 3600, &key_id(), &[signing(), "x".to_owned()].concat(), "us-west-004")),
    ] {
        assert_eq!(net.wire.get_presigned(&other, Some("bytes=10-19")).unwrap().status, 403, "{what}");
        assert!(!net.wire.seen().last().unwrap().signature_ok(), "{what}");
    }
    let other_id = net.wire.get_presigned(&presigned(&net, "phone/o/abc", 3600, "other-id", &signing(), "us-west-004"), None).unwrap();
    assert!(String::from_utf8_lossy(&other_id.error_body).contains("InvalidAccessKeyId"), "another key id is its own error");
}

#[test]
fn a_header_signature_and_a_query_signature_together_are_refused() {
    let net = presign_net();
    let url = presigned(&net, "phone/o/abc", 3600, &key_id(), &signing(), "us-west-004");
    let r = net.wire.send(HttpRequest { method: Method::Get, url, headers: vec![Header::new("Authorization", "AWS4-HMAC-SHA256 Credential=x")], body: None, max_body: None }).unwrap();
    assert_eq!(r.status, 403);
    assert_eq!(net.wire.seen().last().unwrap().problem.as_deref(), Some("only one way of signing is allowed"));
}

#[test]
fn a_life_outside_one_second_to_seven_days_is_refused_whatever_its_signature() {
    let net = presign_net();
    let url = presigned(&net, "phone/o/abc", 3600, &key_id(), &signing(), "us-west-004");
    for life in ["0", "604801", "-1", "1e3"] {
        let a = net.wire.get_presigned(&url.replace("X-Amz-Expires=3600", &format!("X-Amz-Expires={life}")), None).unwrap();
        assert_eq!(a.status, 400, "{life}");
        assert!(String::from_utf8_lossy(&a.error_body).contains("AuthorizationQueryParametersError"), "{life}");
    }
}
