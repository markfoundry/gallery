//! Kotlin `net/BucketGateway` and `BucketPolicy`: the shipped `Door`. Every request of a cloud backup goes through here, and
//! here the rules hold before the host's `Transport` is handed anything:
//!
//!  1. No consent for this host and bucket, no request (`NetError::ConsentRequired`), asked before every call.
//!  2. The address is built from the destination's own host and bucket, path style (`https://host/bucket/key`), and must pass
//!     `check_url`: https, port 443, exactly that host, no user name, a path in that bucket.
//!  3. The caller may add only `Content-Type`, `Range`, `x-amz-meta-*` and a copy source inside this very bucket
//!     (`copies_inside`); the gateway adds `Authorization`, `x-amz-date`,
//!     `x-amz-content-sha256` and a fixed `User-Agent`. No cookie, referer or identifier can be sent. The transport sends
//!     `Host` from the address.
//!  4. The request is signed with Signature Version 4 (`gcb_core::sigv4`) over the real payload hash, on the gateway's own
//!     clock (the phone's, moved by `adjust_clock` to what the bucket said).
//!  5. A 3xx is an error (`NetError::HttpStatus`) and is never followed, so the signature cannot reach another host.

use crate::destination::{Destination, HostCheck, bucket_name, endpoint_host};
use crate::ports::{Call, Clock, Consent, Door, Header, HttpRequest, NetError, Response, Transport, Transports};
use gcb_core::sigv4;
use std::sync::Arc;
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use zeroize::Zeroizing;

/// The fixed `User-Agent` of every bucket request.
pub const USER_AGENT: &str = "Photos-cloud-backup";

/// The bucket's access key pair. `sk` is wiped on drop and never printed.
#[derive(Clone)]
pub struct AccessKeys {
    pub key_id: String,
    pub sk: Zeroizing<String>,
}

impl core::fmt::Debug for AccessKeys {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("AccessKeys")
    }
}

/// The headers a caller may add (matched without case).
pub fn allowed(name: &str) -> bool {
    let n = name.to_ascii_lowercase();
    n == "content-type" || n == "range" || n.starts_with("x-amz-meta-")
}

/// Kotlin `BucketGateway.copiesInside`: a copy of an object is allowed only **from this very bucket** (a put back of an item
/// whose name was only hidden copies its own older version back): the source is `/<bucket>/<key>`, so nothing of another
/// bucket can be asked for with this key.
pub fn copies_inside(name: &str, value: &str, bucket: &str) -> bool {
    name.to_lowercase() == "x-amz-copy-source" && value.strip_prefix('/').and_then(|v| v.strip_prefix(bucket)).is_some_and(|v| v.starts_with('/'))
}

/// A header value a request can carry as it is: printable ASCII and tabs (what Android's HTTP stack sends unchanged).
fn sendable(value: &str) -> bool {
    value.bytes().all(|b| b == b'\t' || (0x20..0x7f).contains(&b))
}

/// A header name of printable ASCII without spaces, so it is signed in the case and order it is sent in.
fn sendable_name(name: &str) -> bool {
    !name.is_empty() && name.bytes().all(|b| (0x21..0x7f).contains(&b))
}

/// Kotlin `BucketPolicy.check`: whether `url` may be sent for the destination `host` and `bucket`: https, port 443 (or
/// none), exactly that host in any case, no user name or fragment, a path that is the bucket or in it.
pub fn check_url(url: &str, host: &str, bucket: &str) -> Result<(), NetError> {
    let (scheme, rest) = url.split_once("://").ok_or(NetError::BadUrl)?;
    if scheme.is_empty() || !scheme.bytes().all(|c| c.is_ascii_alphanumeric() || matches!(c, b'+' | b'-' | b'.')) || url.contains(char::is_whitespace) {
        return Err(NetError::BadUrl);
    }
    if !scheme.eq_ignore_ascii_case("https") {
        return Err(NetError::InsecureUrl);
    }
    let (rest, fragment) = match rest.split_once('#') {
        Some((r, _)) => (r, true),
        None => (rest, false),
    };
    let end = rest.find(['/', '?']).unwrap_or(rest.len());
    let (authority, tail) = rest.split_at(end);
    if authority.contains('@') || fragment {
        return Err(NetError::BadUrl);
    }
    let (h, port) = if authority.starts_with('[') {
        let close = authority.find(']').ok_or(NetError::BadUrl)?;
        (&authority[..=close], authority[close + 1..].strip_prefix(':'))
    } else {
        match authority.rsplit_once(':') {
            Some((h, p)) => (h, Some(p)),
            None => (authority, None),
        }
    };
    if h.is_empty() {
        return Err(NetError::BadUrl);
    }
    if !h.eq_ignore_ascii_case(host) {
        return Err(NetError::HostNotAllowed);
    }
    match port {
        None | Some("443") => {}
        Some(p) if p.is_empty() => {}
        Some(_) => return Err(NetError::HostNotAllowed),
    }
    let path = tail.split('?').next().unwrap_or("");
    let root = format!("/{bucket}");
    if path != root && !path.starts_with(&format!("{root}/")) {
        return Err(NetError::BadUrl);
    }
    Ok(())
}

/// Kotlin `BucketPolicy.forDestination`: a destination whose host and bucket are valid as saved (nothing is ever sent to
/// one that is not).
fn valid(to: &Destination) -> bool {
    endpoint_host(&to.host) == HostCheck::Ok(to.host.clone()) && bucket_name(&to.bucket).as_deref() == Some(to.bucket.as_str())
}

pub struct Gateway {
    pub to: Destination,
    pub access: AccessKeys,
    pub transport: Arc<dyn Transport>,
    pub consent: Arc<dyn Consent>,
    pub clock: Arc<dyn Clock>,
    /// How far the phone's clock is from the bucket's, as the bucket's own `Date` taught it.
    skew_ms: AtomicI64,
    cancelled: AtomicBool,
}

impl Gateway {
    /// The door to `to`, or `None` when its host or bucket is not one a request may go to.
    pub fn new(to: Destination, access: AccessKeys, transport: Arc<dyn Transport>, consent: Arc<dyn Consent>, clock: Arc<dyn Clock>) -> Option<Gateway> {
        valid(&to).then(|| Gateway { to, access, transport, consent, clock, skew_ms: AtomicI64::new(0), cancelled: AtomicBool::new(false) })
    }

    /// The request `call` becomes: its address and every header, signed.
    fn request(&self, call: Call) -> Result<HttpRequest, NetError> {
        for h in &call.headers {
            if !(allowed(&h.name) || copies_inside(&h.name, &h.value, &self.to.bucket)) || !sendable_name(&h.name) || !sendable(&h.value) {
                return Err(NetError::BadRequestHeader { header: h.name.clone() });
            }
        }
        let path = match &call.key {
            Some(k) => format!("/{}/{k}", self.to.bucket),
            None => format!("/{}", self.to.bucket),
        };
        let query: Vec<(&str, &str)> = call.query.iter().map(|(k, v)| (k.as_str(), v.as_str())).collect();
        let q = sigv4::canonical_query(&query);
        let url = format!("https://{}{}{}{q}", self.to.host, sigv4::uri_encode(&path, true), if q.is_empty() { "" } else { "?" });
        check_url(&url, &self.to.host, &self.to.bucket)?;
        let mut signed_over: Vec<(&str, &str)> = call.headers.iter().map(|h| (h.name.as_str(), h.value.as_str())).collect();
        signed_over.push(("Host", &self.to.host));
        let keys = sigv4::Credentials::new(&self.access.key_id, &self.access.sk);
        let r = sigv4::Request { method: call.method.as_str(), path: &path, query: &query, headers: &signed_over, payload_sha256: &call.payload_sha256 };
        let signed = sigv4::sign(&keys, &self.to.region, &r, &sigv4::amz_date(self.now_ms())).map_err(|_| NetError::BadUrl)?;
        let mut headers = call.headers.clone();
        headers.extend(signed.headers.iter().map(|(n, v)| Header::new(n, v)));
        headers.push(Header::new("User-Agent", USER_AGENT));
        Ok(HttpRequest { method: call.method, url, headers, body: call.body, max_body: call.max_body })
    }
}

impl Door for Gateway {
    fn host(&self) -> String {
        self.to.host.clone()
    }

    fn bucket(&self) -> String {
        self.to.bucket.clone()
    }

    fn send(&self, call: Call) -> Result<Response, NetError> {
        if self.cancelled.load(Ordering::SeqCst) {
            return Err(NetError::Stopped);
        }
        if !self.consent.allows(self.to.host.clone(), self.to.bucket.clone()) {
            return Err(NetError::ConsentRequired);
        }
        let request = self.request(call)?;
        let cap = request.max_body;
        let mut response = self.transport.send(request)?;
        if self.cancelled.load(Ordering::SeqCst) {
            return Err(NetError::Stopped);
        }
        // A host that read past the cap the request set: fail closed, never hand the caller more than it asked for.
        if cap.is_some_and(|n| response.body.len() as u64 > n) {
            return Err(NetError::BadAnswer { what: "a body longer than the request's cap".to_owned() });
        }
        if (300..400).contains(&response.status) {
            return Err(NetError::HttpStatus { code: response.status });
        }
        response.error_body.truncate(4096);
        Ok(response)
    }

    /// The phone's clock plus what a bucket's own time taught it.
    fn now_ms(&self) -> i64 {
        self.clock.now_ms() + self.skew_ms.load(Ordering::SeqCst)
    }

    fn adjust_clock(&self, server_ms: i64) {
        self.skew_ms.store(server_ms - self.clock.now_ms(), Ordering::SeqCst);
    }

    /// Closes this door's connections (its transport is its own) and refuses every later call.
    fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
        self.transport.cancel_all();
    }
}

/// The shipped `BucketDoors`: for each client a new `Gateway` with a transport of its own.
pub struct GatewayDoors {
    pub transports: Arc<dyn Transports>,
    pub consent: Arc<dyn Consent>,
    pub clock: Arc<dyn Clock>,
}

impl crate::repository::BucketDoors for GatewayDoors {
    fn open(&self, to: Destination, access: AccessKeys) -> Option<Arc<dyn Door>> {
        let door = Gateway::new(to, access, self.transports.open(), self.consent.clone(), self.clock.clone())?;
        Some(Arc::new(door))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    const HOST: &str = "s3.us-west-004.backblazeb2.com";

    fn refused(url: &str) -> NetError {
        check_url(url, HOST, "my.photos").expect_err(url)
    }

    #[test]
    fn the_saved_host_and_bucket_pass_on_https_port_443() {
        for u in [
            "https://s3.us-west-004.backblazeb2.com/my.photos",
            "https://s3.us-west-004.backblazeb2.com/my.photos/o/abc",
            "https://s3.us-west-004.backblazeb2.com:443/my.photos/o/abc?x=1",
            "https://S3.US-WEST-004.BACKBLAZEB2.COM/my.photos/o/abc",
        ] {
            assert_eq!(check_url(u, HOST, "my.photos"), Ok(()), "{u}");
        }
    }

    #[test]
    fn anything_but_the_exact_host_on_https_is_refused() {
        assert_eq!(refused("http://s3.us-west-004.backblazeb2.com/my.photos/o"), NetError::InsecureUrl);
        for u in [
            "https://evil.example.com/my.photos/o",
            "https://my.photos.s3.us-west-004.backblazeb2.com/o",
            "https://x.s3.us-west-004.backblazeb2.com/my.photos/o",
            "https://s3.us-west-004.backblazeb2.com.evil.example/my.photos/o",
            "https://s3.us-west-004.backblazeb2.com:8443/my.photos/o",
            "https://127.0.0.1/my.photos/o",
        ] {
            assert_eq!(refused(u), NetError::HostNotAllowed, "{u}");
        }
        assert_eq!(refused("https://user@s3.us-west-004.backblazeb2.com/my.photos/o"), NetError::BadUrl);
        assert_eq!(refused("https://user:pw@s3.us-west-004.backblazeb2.com/my.photos/o"), NetError::BadUrl);
        assert!(matches!(refused("https://[::1]/my.photos/o"), NetError::BadUrl | NetError::HostNotAllowed));
        assert_eq!(refused("not a url"), NetError::BadUrl);
        assert_eq!(refused("//s3.us-west-004.backblazeb2.com/my.photos"), NetError::BadUrl);
    }

    #[test]
    fn a_path_outside_the_saved_bucket_is_refused() {
        for u in [
            "https://s3.us-west-004.backblazeb2.com/other/o",
            "https://s3.us-west-004.backblazeb2.com/my.photos2/o",
            "https://s3.us-west-004.backblazeb2.com/",
            "https://s3.us-west-004.backblazeb2.com/my.photos/o#frag",
        ] {
            assert_eq!(refused(u), NetError::BadUrl, "{u}");
        }
    }

    #[test]
    fn a_destination_with_an_address_a_local_name_or_a_bad_bucket_is_no_door_at_all() {
        for (h, b) in [("127.0.0.1", "photos"), ("localhost", "photos"), ("1.2.3.4", "photos"), ("[::1]", "photos"), ("s3.example.com:8443", "photos"), ("http://s3.example.com", "photos"), ("S3.Example.com", "photos"), ("s3.example.com", "Bad Bucket"), ("s3.example.com", "")] {
            let to = Destination { host: h.to_owned(), bucket: b.to_owned(), prefix: String::new(), region: "auto".to_owned() };
            assert!(!valid(&to), "{h} {b}");
        }
        assert!(valid(&Destination { host: "s3.example.com".to_owned(), bucket: "photos".to_owned(), prefix: String::new(), region: "auto".to_owned() }));
    }

    #[test]
    fn only_the_three_kinds_of_header_may_be_added() {
        for name in ["Range", "range", "Content-Type", "x-amz-meta-gcb-m", "X-Amz-Meta-Other"] {
            assert!(allowed(name), "{name}");
        }
        for name in ["Cookie", "Referer", "Origin", "Authorization", "X-Amz-Date", "x-amz-storage-class", "X-Forwarded-For", "User-Agent", "Host", "Expect"] {
            assert!(!allowed(name), "{name}");
        }
        assert!(!sendable("a\nb") && !sendable("é") && sendable("bytes=0-9\t"));
        // A copy source is the one more, and only from this very bucket.
        assert!(!allowed("x-amz-copy-source"));
        assert!(copies_inside("x-amz-copy-source", "/photos/o/a?versionId=v1", "photos") && copies_inside("X-Amz-Copy-Source", "/photos/", "photos"));
        for value in ["/photosx/o/a", "photos/o/a", "/other/o/a", "/photos", "", "//photos/o/a", "/Photos/o/a"] {
            assert!(!copies_inside("x-amz-copy-source", value, "photos"), "{value}");
        }
        assert!(!copies_inside("x-amz-copy-source-range", "/photos/o/a", "photos") && !copies_inside("x-amz-meta-copy-source", "/photos/o/a", "photos"));
        assert!(!sendable_name("x-amz-meta-\u{3a9}") && !sendable_name("x-amz-meta-a b") && sendable_name("x-amz-meta-a"));
    }
}
