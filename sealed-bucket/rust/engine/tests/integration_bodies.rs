//! A body never crosses the host's `Transport` whole when the engine wants a part of it (review A, P2-3): every ranged or
//! capped GET tells the host how much it reads (`HttpRequest::max_body`), and the gateway refuses a longer body from a host
//! that read past it. Over the real gateway and S1's client, to a bucket that ignores `Range` as some providers do.

use gcb_engine::bucket::client::S3Client;
use gcb_engine::bucket::gateway::{AccessKeys, Gateway};
use gcb_engine::cancel::Cancel;
use gcb_engine::destination::Destination;
use gcb_engine::error::{CloudError, CloudWhy};
use gcb_engine::ports::{Door, HttpRequest, NetError, NoLog, Response, Transport};
use gcb_engine::testkit::{Allow, ManualClock, MemBucket, SignedBucket};
use std::sync::Arc;

const VIDEO: usize = 3 << 20;

/// The bucket, the signature-checking transport in front of it, and a client over a gateway to a transport.
struct Net {
    bucket: MemBucket,
    wire: Arc<SignedBucket>,
}

fn key_id() -> String {
    ["KEYID", "BODIES0001"].concat()
}

fn signing() -> String {
    ["sig", "BODIESKEY0001"].concat()
}

impl Net {
    fn new() -> Net {
        let bucket = MemBucket::new("s3.example.test", "photos-test");
        bucket.put("o/video", &(0..VIDEO).map(|i| (i % 251) as u8).collect::<Vec<u8>>());
        bucket.put("k", &vec![7u8; 10_000]);
        bucket.quirks(|q| q.ignores_range = true);
        let wire = SignedBucket::new(&bucket, &key_id(), &signing(), "us-west-004");
        Net { bucket, wire }
    }

    fn client(&self, transport: Arc<dyn Transport>) -> S3Client {
        let to = Destination { host: "s3.example.test".to_owned(), bucket: self.bucket.door().bucket(), prefix: String::new(), region: "us-west-004".to_owned() };
        let access = AccessKeys { key_id: key_id(), sk: signing().into() };
        let door: Arc<dyn Door> = Arc::new(Gateway::new(to, access, transport, Arc::new(Allow::default()), Arc::new(ManualClock::new(self.bucket.now_ms()))).unwrap());
        S3Client::new(door, "", Arc::new(ManualClock::new(self.bucket.now_ms())), Arc::new(NoLog), Cancel::new()).with_tries(1)
    }

    /// The caps the requests set, in order, and the bodies the transport read for them.
    fn caps(&self) -> Vec<Option<u64>> {
        self.wire.seen().iter().map(|w| w.max_body).collect()
    }
}

/// A host's transport that reads every body whole, whatever the request says.
struct ReadsAll(Arc<SignedBucket>, std::sync::Mutex<Vec<usize>>);

impl Transport for ReadsAll {
    fn send(&self, request: HttpRequest) -> Result<Response, NetError> {
        let r = self.0.send(HttpRequest { max_body: None, ..request })?;
        self.1.lock().unwrap().push(r.body.len());
        Ok(r)
    }

    fn cancel_all(&self) {
        self.0.cancel_all();
    }
}

#[test]
fn a_ranged_read_of_a_server_that_ignores_range_reads_one_byte_past_the_range_not_the_video() {
    let net = Net::new();
    let client = net.client(net.wire.clone());
    let a = client.get_ranged("o/video", 0, 99).unwrap();
    assert_eq!((a.status, a.bytes.len()), (200, 0), "a 200 of the whole object is not read");
    assert_eq!(net.caps(), vec![Some(101)], "the host was told to read 101 bytes at most");
    assert!(client.get_range("o/video", 1000, 64).is_err(), "and the range read refuses the 200");
    assert_eq!(client.first_bytes("o/video", 4096, None).unwrap(), None, "adoption's first bytes: not there, not read");
    assert_eq!(net.caps()[1..], [Some(65), Some(4097)]);
}

#[test]
fn a_capped_get_keeps_its_too_large_answer_with_the_host_reading_one_byte_past_the_cap() {
    let net = Net::new();
    let client = net.client(net.wire.clone());
    assert_eq!(client.key_object(), Err(CloudError::Unavailable(CloudWhy::BadRepository)), "a 10 kB k is not ours");
    assert_eq!(net.caps(), vec![Some(4097)]);
}

#[test]
fn the_gateway_refuses_a_body_longer_than_the_cap_from_a_host_that_read_past_it() {
    let net = Net::new();
    let host = Arc::new(ReadsAll(net.wire.clone(), std::sync::Mutex::new(Vec::new())));
    let client = net.client(host.clone());
    assert!(client.get_ranged("o/video", 0, 99).is_err(), "fail closed: the caller never gets the longer body");
    assert!(matches!(client.get_capped("k", 4096), Err(CloudError::BadAnswer(_))));
    assert_eq!(*host.1.lock().unwrap(), vec![VIDEO, 10_000], "what this host read, which a host must not");
}

#[test]
fn a_listing_that_comes_round_to_a_token_it_gave_before_is_a_bad_answer_not_a_loop() {
    let bucket = MemBucket::new("s3.example.test", "photos-test");
    for i in 0..3 {
        bucket.put(&format!("o/{i}"), b"x");
    }
    bucket.quirks(|q| {
        q.list_goes_round = true;
        q.list_page_size = Some(1);
    });
    let client = S3Client::new(bucket.door(), "", Arc::new(ManualClock::new(bucket.now_ms())), Arc::new(NoLog), Cancel::new()).with_tries(1);
    assert_eq!(client.list("o/").map(|l| l.len()), Err(CloudError::BadAnswer("a listing that goes round")));
}

#[test]
fn every_call_the_client_makes_caps_the_body_the_host_reads() {
    let net = Net::new();
    let client = net.client(net.wire.clone());
    client.check_bucket().unwrap();
    client.list_page("o/", 10, None).unwrap();
    client.list("o/").unwrap();
    client.list_uploads("").unwrap();
    client.head("o/video").unwrap();
    client.put("o/small", vec![1, 2, 3], &[]).unwrap();
    client.versions("o/").unwrap();
    client.erase(gcb_engine::bucket::erase::ErasableKind::Original, &"ab".repeat(32), None).unwrap();
    let id = client.create_upload("o/big", &[]).unwrap();
    let part = client.put_part("o/big", &id, 1, vec![9; 1000]).unwrap();
    assert_eq!(client.list_parts("o/big", &id).unwrap().len(), 1);
    // The fake refuses a one-part upload this small; the call is still made, and that is what is checked.
    let _ = client.complete_upload("o/big", &id, &[(1, part.etag.unwrap())]);
    let other = client.create_upload("o/left", &[]).unwrap();
    client.abort_upload("o/left", &other).unwrap();
    let seen = net.wire.seen();
    assert!(seen.len() >= 14, "{}", seen.len());
    let open: Vec<String> = seen.iter().filter(|w| w.max_body != Some(8 * 1024 * 1024 + 1)).map(|w| format!("{:?} {}?{} {:?}", w.method, w.path, w.query, w.max_body)).collect();
    assert!(open.is_empty(), "calls whose answer the host may read whole: {open:?}");
}
