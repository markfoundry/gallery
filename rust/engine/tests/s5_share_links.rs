//! Kotlin ShareLinksTest (the part that needs no destination yet: `LinkFiles` with the target id and master key passed in): the
//! site and the list stamped for their destination, the service door that asks the site's consent before every request, the
//! live count, and the forget that takes both files. Claims are built at runtime.

use gcb_core::share::Tier;
use gcb_engine::ports::{HttpRequest, Method, NetError, Response, ShareDoors, Store, Transport};
use gcb_engine::share::fakes::HashSeal;
use gcb_engine::share::link::ShareId;
use gcb_engine::share::links::LinkFiles;
use gcb_engine::share::list::{self, ShareRecord};
use gcb_engine::share::registrar::{ServiceWhy, ShareRegistrar};
use gcb_engine::share::site::{self, ShareSite, ShareSiteStore};
use gcb_engine::testkit::{MemStore, MemWrap, SeqRng, VecLog};
use std::sync::{Arc, Mutex};

const TARGET: &str = "cloud:s3.example.com/photos/phone/";
const MASTER: [u8; 32] = [4; 32];

fn claim() -> String {
    (0..43).map(|i| char::from(b'a' + (i * 5 % 26) as u8)).collect()
}

fn files() -> (Arc<MemStore>, LinkFiles) {
    let keep = Arc::new(MemStore::new());
    let sites = Arc::new(ShareSiteStore { keep: keep.clone(), wrap: Arc::new(MemWrap::default()) });
    let f = LinkFiles { keep: keep.clone(), sites, rng: Arc::new(SeqRng::default()), log: Arc::new(VecLog::default()), seal: Arc::new(HashSeal) };
    (keep, f)
}

/// The host's socket: answers 204 and keeps what it was sent.
#[derive(Default)]
struct Wire {
    sent: Mutex<Vec<HttpRequest>>,
}

impl Transport for Wire {
    fn send(&self, request: HttpRequest) -> Result<Response, NetError> {
        self.sent.lock().unwrap().push(request);
        Ok(Response { status: 204, ..Response::default() })
    }

    fn cancel_all(&self) {}
}

#[derive(Default)]
struct Doors {
    asked: Mutex<Vec<String>>,
    wire: Mutex<Option<Arc<Wire>>>,
}

impl ShareDoors for Doors {
    fn open(&self, host: String) -> Option<Arc<dyn Transport>> {
        self.asked.lock().unwrap().push(host);
        self.wire.lock().unwrap().clone().map(|w| w as Arc<dyn Transport>)
    }
}

fn record(n: u8, end: i64) -> ShareRecord {
    let id = ShareId::parse(&format!("{:032x}", n)).unwrap();
    ShareRecord::new(id, &[n; 32], Tier::Presigned, 1_000, end, 1, 0, "https://v.example/#1.x", None, false).unwrap()
}

#[test]
fn the_list_is_stamped_for_its_destination_and_counted_live() {
    let (keep, f) = files();
    assert_eq!(f.live_count(TARGET, Some(&MASTER), 0), Some(0), "no list, no links");
    f.with_list(TARGET, &MASTER, |l| {
        l.add(record(1, 2_000)).unwrap();
        l.add(record(2, 0)).unwrap();
    })
    .unwrap();
    assert_eq!(f.live_count(TARGET, Some(&MASTER), 1_999), Some(2));
    assert_eq!(f.live_count(TARGET, Some(&MASTER), 2_000), Some(1));
    assert_eq!(f.live_count("cloud:other/", Some(&MASTER), 0), None, "another destination's list is not known, never 0");
    assert_eq!(f.live_count(TARGET, None, 0), None, "no key here: not known");
    assert!(f.with_list(TARGET, &[0; 32], |_| ()).is_none(), "a master key of zeros is no key");
    let back = f.with_list(TARGET, &MASTER, |l| l.all().unwrap()).unwrap();
    assert_eq!(back[0].link.as_str(), "https://v.example/#1.x", "Copy gives back exactly the link that was made");
    keep.replace(format!("{}.tmp", list::FILE), vec![1]).unwrap();
    keep.replace(format!("{}.tmp", site::FILE), vec![1]).unwrap();
    f.forget();
    assert!(keep.names().is_empty(), "the list, the site and what a Kotlin write left beside them: {:?}", keep.names());
}

#[test]
fn the_service_goes_through_a_door_of_its_own_only_with_a_claim_and_the_sites_consent_asked_every_time() {
    let (keep, f) = files();
    let doors = Doors::default();
    assert!(f.service(TARGET, &doors).is_none(), "no site");
    f.save_site(&ShareSite::new("https://share.example", None, "share.example", TARGET).unwrap()).unwrap();
    assert!(f.service(TARGET, &doors).is_none(), "no claim");
    let mine = claim();
    f.save_site(&ShareSite::new("https://share.example", Some(&mine), "share.example", TARGET).unwrap()).unwrap();
    assert!(f.service(TARGET, &doors).is_none(), "the host may not use that address");
    assert_eq!(doors.asked.lock().unwrap().clone(), vec!["share.example".to_owned()]);
    let wire = Arc::new(Wire::default());
    *doors.wire.lock().unwrap() = Some(wire.clone());
    let r = f.service(TARGET, &doors).unwrap();
    let id = ShareId::parse(&"ab".repeat(16)).unwrap();
    r.cancel(&id).unwrap();
    // Consent taken back on the site: the very next request is not sent.
    let site = f.site(TARGET).unwrap().with_consent(false);
    f.save_site(&site).unwrap();
    assert_eq!(r.cancel(&id), Err(ServiceWhy::NotAllowed));
    f.save_site(&site.with_consent(true).with_claim(None).unwrap()).unwrap();
    assert_eq!(r.cancel(&id), Err(ServiceWhy::NoClaim), "a removed claim stops the next request");
    let sent = wire.sent.lock().unwrap().clone();
    assert_eq!(sent.len(), 1, "nothing reached the socket without consent or a claim");
    assert_eq!((sent[0].method, sent[0].url.as_str()), (Method::Delete, format!("https://share.example/api/owner/shares/{}", id.hex()).as_str()));
    assert!(sent[0].headers.iter().any(|h| h.name == "X-Gallery-Owner" && h.value == mine), "the claim read from the site, in its header only");
    let agents: Vec<&str> = sent[0].headers.iter().filter(|h| h.name.eq_ignore_ascii_case("User-Agent")).map(|h| h.value.as_str()).collect();
    assert_eq!(agents, vec![gcb_engine::share::gateway::USER_AGENT], "the app's fixed User-Agent, never the host stack's (review B S1)");
    f.forget();
    assert!(keep.get(site::FILE).is_none() && f.site(TARGET).is_none(), "the site goes with Stop using");
    assert_eq!(r.cancel(&id), Err(ServiceWhy::NotAllowed));
}
