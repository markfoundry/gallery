//! Kotlin ServiceRegistrarTest, ShareGatewayTest (its consent and policy cases) and ShareSiteTest: the owner calls over a fake
//! `ShareDoor`, the gateway's rules over a fake `Transport`, and the sealed share site. Claims are built at runtime.

use gcb_engine::ports::{HttpRequest, Method, NetError, Response, ShareDoor, Store, Transport};
use gcb_engine::share::fakes::FakeDoor;
use gcb_engine::share::gateway::{self, ClaimSource, MAX_ANSWER, OWNER_HEADER, ShareConsent, ShareGateway, SharePolicy};
use gcb_engine::share::link::ShareId;
use gcb_engine::share::registrar::{self, ServiceRegistrar, ServiceWhy, ShareRegistrar};
use gcb_engine::share::site::{FILE, ShareSite, ShareSiteStore};
use gcb_engine::testkit::{MemStore, MemWrap, VecLog};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use zeroize::Zeroizing;

/// 43 base64url characters made from `n`: the shape the service takes, never a real one.
fn claim(n: u8) -> String {
    const A: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
    (0..43).map(|i| char::from(A[(i * 7 + usize::from(n) * 13) % 64])).collect()
}

fn id() -> ShareId {
    ShareId::parse(&"0123456789abcdef".repeat(2)).unwrap()
}

fn keys(n: usize) -> Vec<String> {
    let mut k = vec![id().object_name()];
    for i in 1..=n {
        k.push(format!("o/{i:064x}"));
        k.push(format!("t/{i:064x}"));
    }
    k
}

fn registrar(door: &Arc<FakeDoor>, log: &Arc<VecLog>) -> ServiceRegistrar {
    ServiceRegistrar::new(door.clone(), log.clone())
}

#[test]
fn a_registration_puts_exactly_the_end_and_the_keys_and_expects_201() {
    let door = Arc::new(FakeDoor::new("share.example"));
    let log = Arc::new(VecLog::default());
    let r = registrar(&door, &log);
    door.answer(201, "").answer(409, r#"{"error":"exists"}"#);
    r.register(&id(), 1_900_000_000_000, &keys(2)).unwrap();
    let seen = door.sent();
    assert_eq!((seen[0].method, seen[0].path.as_str()), (Method::Put, format!("/api/owner/shares/{}", id().hex()).as_str()));
    let body = String::from_utf8(seen[0].body.clone().unwrap()).unwrap();
    // Android's org.json writes `exp` then `keys`, `/` escaped; the service reads either spelling.
    let want = format!(r#"{{"exp":1900000000000,"keys":[{}]}}"#, keys(2).iter().map(|k| format!("\"{}\"", k.replace('/', "\\/"))).collect::<Vec<_>>().join(","));
    assert_eq!(body, want);
    assert_eq!(r.register(&id(), 0, &keys(1)), Err(ServiceWhy::IdExists));
    assert_eq!(door.sent().len(), 2, "never tried again");
    assert_eq!(r.host(), "share.example");
}

#[test]
fn a_registration_the_contract_has_not_is_never_sent() {
    let door = Arc::new(FakeDoor::new("share.example"));
    let r = registrar(&door, &Arc::new(VecLog::default()));
    let other = ShareId::parse(&"f".repeat(32)).unwrap();
    for (what, exp, k) in [("a negative end", -1, keys(1)), ("no keys", 0, vec![]), ("another manifest first", 0, vec![other.object_name()]), ("too many", 0, keys(501))] {
        assert_eq!(r.register(&id(), exp, &k), Err(ServiceWhy::Invalid), "{what}");
    }
    assert!(door.sent().is_empty());
}

#[test]
fn ping_cancel_and_cancel_all_expect_their_own_status() {
    let door = Arc::new(FakeDoor::new("share.example"));
    let r = registrar(&door, &Arc::new(VecLog::default()));
    door.answer(200, r#"{"v":2,"ok":true}"#).answer(204, "").answer(204, "").answer(200, r#"{"ok":true}"#);
    r.ping().unwrap();
    r.cancel(&id()).unwrap();
    r.cancel_all().unwrap();
    let seen: Vec<String> = door.sent().iter().map(|s| format!("{} {}", s.method.as_str(), s.path)).collect();
    assert_eq!(seen, vec!["GET /api/owner/ping".to_owned(), format!("DELETE /api/owner/shares/{}", id().hex()), "DELETE /api/owner/shares".to_owned()]);
    assert_eq!(r.cancel(&id()), Err(ServiceWhy::ServiceError), "a 200 for a cancel is not the contract's 204");
}

#[test]
fn every_other_answer_is_a_plain_failure() {
    let cases: Vec<(u16, &str, ServiceWhy)> = vec![
        (401, "", ServiceWhy::ClaimRefused),
        (404, r#"{"error":"not_found"}"#, ServiceWhy::NotAService),
        (200, "<html>a page</html>", ServiceWhy::NotAService),
        (200, r#"{"ok":true,"v":3}"#, ServiceWhy::NotAService),
        (200, r#"{"ok":true,"v":2,"x":1}"#, ServiceWhy::NotAService),
        (200, r#"{"ok":true,"v":2,"v":2}"#, ServiceWhy::NotAService),
        (400, r#"{"error":"invalid"}"#, ServiceWhy::Invalid),
        (403, "", ServiceWhy::ClaimRefused),
        (500, r#"{"error":"server"}"#, ServiceWhy::ServiceError),
        (503, "", ServiceWhy::ServiceError),
    ];
    for (status, body, want) in &cases {
        let door = Arc::new(FakeDoor::new("share.example"));
        door.answer(*status, body);
        assert_eq!(registrar(&door, &Arc::new(VecLog::default())).ping(), Err(*want), "{status} {body}");
    }
    for (e, want) in [
        (NetError::HttpStatus { code: 302 }, ServiceWhy::ServiceError),
        (NetError::BadAnswer { what: "too long".to_owned() }, ServiceWhy::ServiceError),
        (NetError::ConsentRequired, ServiceWhy::NotAllowed),
        (NetError::HostNotAllowed, ServiceWhy::NotAllowed),
        (NetError::BadRequestHeader { header: OWNER_HEADER.to_owned() }, ServiceWhy::NoClaim),
        (NetError::Unreachable, ServiceWhy::Unreachable),
        (NetError::CertificateDates, ServiceWhy::Unreachable),
        (NetError::Stopped, ServiceWhy::Stopped),
    ] {
        let door = Arc::new(FakeDoor::new("share.example"));
        door.fail(e.clone());
        assert_eq!(registrar(&door, &Arc::new(VecLog::default())).ping(), Err(want), "{e:?}");
    }
    // A PUT whose connection closed with no answer is not sent again: the caller decides.
    let door = Arc::new(FakeDoor::new("share.example"));
    door.fail(NetError::Unreachable);
    assert_eq!(registrar(&door, &Arc::new(VecLog::default())).register(&id(), 0, &keys(1)), Err(ServiceWhy::Unreachable));
    assert_eq!(door.sent().len(), 1);
}

#[test]
fn the_logs_name_the_call_and_the_status_only_never_the_claim_an_id_or_a_key() {
    let door = Arc::new(FakeDoor::new("share.example"));
    let log = Arc::new(VecLog::default());
    let r = registrar(&door, &log);
    door.answer(200, r#"{"ok":true,"v":2}"#).answer(201, "").answer(204, "").answer(500, "").fail(NetError::Unreachable);
    r.ping().unwrap();
    r.register(&id(), 0, &keys(3)).unwrap();
    r.cancel(&id()).unwrap();
    let _ = r.cancel_all();
    let _ = r.ping();
    r.stop();
    let _ = r.ping();
    let lines: Vec<String> = log.all().iter().map(|l| l.trim_start_matches("I ServiceRegistrar ").to_owned()).collect();
    assert_eq!(lines, vec!["ping: 200", "register: 201", "cancel: 204", "cancelAll: 500", "ping: Unreachable", "ping: stopped"]);
    for line in log.all() {
        let hexy = line.as_bytes().windows(16).any(|w| w.iter().all(u8::is_ascii_hexdigit));
        assert!(!line.contains(id().hex()) && !hexy && !line.contains("/api/"), "{line}");
    }
}

#[test]
fn a_retry_answer_to_a_registration_is_its_own_reason_and_only_that_exact_answer_is() {
    let door = Arc::new(FakeDoor::new("share.example"));
    let r = registrar(&door, &Arc::new(VecLog::default()));
    door.answer(503, r#"{"error":"retry"}"#);
    assert_eq!(r.register(&id(), 0, &keys(1)), Err(ServiceWhy::Retry));
    for body in ["", r#"{"error":"server"}"#, r#"{"error":"retry","x":1}"#, r#"{"error":"retry","error":"retry"}"#] {
        door.answer(503, body);
        assert_eq!(r.register(&id(), 0, &keys(1)), Err(ServiceWhy::ServiceError), "{body}");
    }
    door.answer(503, r#"{"error":"retry"}"#);
    assert_eq!(r.ping(), Err(ServiceWhy::ServiceError), "a ping is not a registration");
    assert!(registrar::is_pong(br#"{"v":2,"ok":true}"#) && !registrar::is_pong(&[0xff]));
}

// ------------------------------------------------------------------------------------------------------------ the gateway

#[derive(Default)]
struct FakeTransport {
    seen: Mutex<Vec<HttpRequest>>,
    answer: Mutex<Option<Response>>,
    cancelled: AtomicBool,
}

impl Transport for FakeTransport {
    fn send(&self, request: HttpRequest) -> Result<Response, NetError> {
        self.seen.lock().unwrap().push(request);
        Ok(self.answer.lock().unwrap().clone().unwrap_or(Response { status: 200, body: br#"{"ok":true,"v":2}"#.to_vec(), ..Response::default() }))
    }

    fn cancel_all(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
    }
}

struct Switch(AtomicBool);

impl ShareConsent for Switch {
    fn allows(&self, host: &str) -> bool {
        host == "share.example" && self.0.load(Ordering::SeqCst)
    }
}

struct Held(Mutex<Option<String>>);

impl ClaimSource for Held {
    fn claim(&self) -> Option<Zeroizing<String>> {
        self.0.lock().unwrap().clone().map(Zeroizing::new)
    }
}

struct Gate {
    transport: Arc<FakeTransport>,
    consent: Arc<Switch>,
    held: Arc<Held>,
    door: ShareGateway,
}

fn gate() -> Gate {
    let transport = Arc::new(FakeTransport::default());
    let consent = Arc::new(Switch(AtomicBool::new(true)));
    let held = Arc::new(Held(Mutex::new(Some(claim(3)))));
    let door = ShareGateway { policy: SharePolicy::for_site("share.example").unwrap(), transport: transport.clone(), consent: consent.clone(), claim: held.clone(), user_agent: Some("Gallery/1".to_owned()) };
    Gate { transport, consent, held, door }
}

#[test]
fn only_the_four_owner_calls_go_out_with_the_fixed_headers() {
    let g = gate();
    g.door.send(Method::Get, "/api/owner/ping".to_owned(), None).unwrap();
    g.door.send(Method::Put, format!("/api/owner/shares/{}", id().hex()), Some(b"{}".to_vec())).unwrap();
    let seen = g.transport.seen.lock().unwrap().clone();
    assert_eq!(seen[0].url, "https://share.example/api/owner/ping");
    let names: Vec<(&str, &str)> = seen[0].headers.iter().map(|h| (h.name.as_str(), h.value.as_str())).collect();
    let mine = claim(3);
    assert_eq!(names, vec![(OWNER_HEADER, mine.as_str()), ("Accept", "application/json"), ("User-Agent", "Gallery/1")]);
    assert!(seen[1].headers.iter().any(|h| h.name == "Content-Type"), "a body says its type");
    for (m, path, body) in [
        (Method::Get, "/api/owner/shares".to_owned(), None),
        (Method::Post, "/api/owner/shares".to_owned(), Some(b"{}".to_vec())),
        (Method::Put, format!("/api/owner/shares/{}", id().hex()), None),
        (Method::Delete, "/api/owner/ping".to_owned(), None),
        (Method::Delete, format!("/api/owner/shares/{}", id().hex().to_uppercase()), None),
        (Method::Delete, "/api/owner/shares/../ping".to_owned(), None),
        (Method::Get, "/api/owner/ping?x=1".to_owned(), None),
        (Method::Put, format!("/api/owner/shares/{}", id().hex()), Some(vec![b' '; gateway::MAX_BODY + 1])),
    ] {
        assert!(!gateway::allowed(m, &path, body.as_deref()), "{m:?} {path}");
        assert!(g.door.send(m, path, body).is_err());
    }
    assert_eq!(g.transport.seen.lock().unwrap().len(), 2, "nothing else reached the transport");
}

#[test]
fn no_consent_or_no_claim_means_no_request_and_a_redirect_or_a_long_answer_is_an_error() {
    let g = gate();
    g.consent.0.store(false, Ordering::SeqCst);
    assert_eq!(g.door.send(Method::Get, "/api/owner/ping".to_owned(), None), Err(NetError::ConsentRequired));
    g.consent.0.store(true, Ordering::SeqCst);
    *g.held.0.lock().unwrap() = None;
    assert!(matches!(g.door.send(Method::Get, "/api/owner/ping".to_owned(), None), Err(NetError::BadRequestHeader { .. })));
    *g.held.0.lock().unwrap() = Some(claim(3)[1..].to_owned());
    assert!(matches!(g.door.send(Method::Get, "/api/owner/ping".to_owned(), None), Err(NetError::BadRequestHeader { .. })), "not a claim the service takes");
    assert!(g.transport.seen.lock().unwrap().is_empty(), "no socket without consent or a claim");
    *g.held.0.lock().unwrap() = Some(claim(3));
    *g.transport.answer.lock().unwrap() = Some(Response { status: 302, ..Response::default() });
    assert_eq!(g.door.send(Method::Get, "/api/owner/ping".to_owned(), None), Err(NetError::HttpStatus { code: 302 }));
    *g.transport.answer.lock().unwrap() = Some(Response { status: 200, body: vec![b'x'; MAX_ANSWER + 1], ..Response::default() });
    assert!(matches!(g.door.send(Method::Get, "/api/owner/ping".to_owned(), None), Err(NetError::BadAnswer { .. })));
    *g.transport.answer.lock().unwrap() = Some(Response { status: 404, error_body: br#"{"error":"not_found"}"#.to_vec(), ..Response::default() });
    let a = g.door.send(Method::Get, "/api/owner/ping".to_owned(), None).unwrap();
    assert_eq!((a.status, a.body.as_slice()), (404, &br#"{"error":"not_found"}"#[..]));
    g.door.cancel();
    assert!(g.transport.cancelled.load(Ordering::SeqCst));
}

#[test]
fn a_policy_is_only_for_a_dns_name_as_the_site_keeps_it() {
    assert!(SharePolicy::for_site("share.example").is_some());
    for bad in ["Share.example", "share.example:443", "1.2.3.4", "localhost", "https://share.example", "share"] {
        assert!(SharePolicy::for_site(bad).is_none(), "{bad}");
    }
}

// --------------------------------------------------------------------------------------------------------------- the site

const TARGET: &str = "cloud:s3.example.com/photos/phone/";

fn store() -> (Arc<MemStore>, Arc<MemWrap>, ShareSiteStore) {
    let keep = Arc::new(MemStore::new());
    let wrap = Arc::new(MemWrap::default());
    (keep.clone(), wrap.clone(), ShareSiteStore { keep, wrap })
}

#[test]
fn the_site_comes_back_and_nothing_in_the_file_is_readable() {
    let (keep, _, s) = store();
    let mine = claim(5);
    s.save(&ShareSite::new("https://d1.cloudfront.net", Some(&mine), "d1.cloudfront.net", TARGET).unwrap()).unwrap();
    let raw = keep.get(FILE).unwrap();
    for word in [mine.as_str(), "cloudfront", "s3.example.com", "viewer", "consent"] {
        assert!(!raw.windows(word.len()).any(|w| w == word.as_bytes()), "{word} is readable in the file");
    }
    let back = s.load(TARGET).unwrap();
    assert_eq!(back.viewer, "https://d1.cloudfront.net");
    assert_eq!(back.claim_text().as_deref().map(String::as_str), Some(mine.as_str()));
    assert_eq!(back.host(), "d1.cloudfront.net");
    assert!(back.service_ready());
    assert_eq!(format!("{back:?}"), "ShareSite(hidden)");
}

#[test]
fn another_destinations_site_or_a_file_that_does_not_open_reads_as_none() {
    let (keep, wrap, s) = store();
    s.save(&ShareSite::new("https://d1.cloudfront.net", Some(&claim(5)), "d1.cloudfront.net", TARGET).unwrap()).unwrap();
    assert!(s.load("cloud:s3.example.com/photos/other/").is_none());
    wrap.lost.store(true, Ordering::SeqCst);
    assert!(s.load(TARGET).is_none());
    wrap.lost.store(false, Ordering::SeqCst);
    keep.replace(FILE.to_owned(), vec![7; 40]).unwrap();
    assert!(s.load(TARGET).is_none());
    s.clear().unwrap();
    assert!(keep.get(FILE).is_none());
    assert!(s.load(TARGET).is_none());
}

#[test]
fn a_changed_host_asks_again_and_the_service_needs_the_claim_and_consent_for_that_host() {
    let site = ShareSite::new("https://d1.cloudfront.net", Some(&claim(5)), "", TARGET).unwrap();
    assert!(!site.service_ready(), "no consent yet");
    let allowed = site.with_consent(true);
    assert!(allowed.service_ready());
    assert!(allowed.consents("d1.cloudfront.net"));
    assert!(!allowed.consents("d2.cloudfront.net"));
    assert!(allowed.with_viewer("https://d1.cloudfront.net").unwrap().service_ready(), "the same host keeps it");
    let moved = allowed.with_viewer("https://d2.cloudfront.net").unwrap();
    assert!(!moved.service_ready(), "another host asks again");
    assert!(!moved.consents("d1.cloudfront.net") && !moved.consents("d2.cloudfront.net"));
    assert!(!allowed.with_claim(None).unwrap().service_ready(), "no claim, no service");
    assert!(!ShareSite::new("https://d1.cloudfront.net", None, "", TARGET).unwrap().has_claim(), "a viewer alone is a site for tier 1");
    assert!(!allowed.with_consent(false).service_ready());
}

#[test]
fn only_a_viewer_origin_and_a_claim_the_service_takes_are_kept() {
    for bad in ["d1.cloudfront.net", "https://d1.cloudfront.net/", "http://d1.cloudfront.net", "https://1.2.3.4", "https://d1.cloudfront.net/x"] {
        assert!(ShareSite::new(bad, None, "", TARGET).is_err(), "{bad}");
    }
    let mine = claim(5);
    let plus = format!("{}+{}", &mine[..4], &mine[5..]);
    for bad in [String::new(), mine[1..].to_owned(), format!("{mine}="), plus] {
        assert!(ShareSite::new("https://d1.cloudfront.net", Some(&bad), "", TARGET).is_err(), "{bad}");
    }
}
