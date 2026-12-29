//! A `Transport` in front of a `MemBucket` that checks Signature Version 4 on its own, the way the Kotlin `FakeS3Server` does:
//! from the request as it would go over the wire (the raw path and query as sent, the signed headers as received, `Host`
//! from the address, the real SHA-256 of the body against `x-amz-content-sha256`), with its own HMAC and canonical request,
//! so a signer that agrees with itself but not with S3 fails here. A presigned GET (`X-Amz-Signature` in the query) is
//! checked from its query (decoded and encoded again by this file's own encoder) and refused once its `X-Amz-Expires` has
//! passed on `presign_clock_ms`. A request that passes goes to the bucket as a `Call`; one that does not is answered as S3
//! answers it.

use crate::ports::{Call, Door, Header, HttpRequest, Method, NetError, Response, Transport};
use crate::testkit::{MemBucket, MemDoor, http_date};
use gcb_core::hash::{sha256, sha256_hex};
use std::sync::atomic::{AtomicBool, AtomicI64, Ordering};
use std::sync::{Arc, Mutex, PoisonError};

/// A request as this transport received it, and what it made of the signature.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Wire {
    pub method: Method,
    /// The raw path, as sent.
    pub path: String,
    /// The raw query, as sent.
    pub query: String,
    /// Names in lower case, `host` from the address.
    pub headers: Vec<(String, String)>,
    pub body_len: usize,
    /// The cap on the answer's body the request set (`HttpRequest::max_body`).
    pub max_body: Option<u64>,
    /// `None` when the signature checks out; otherwise what is wrong.
    pub problem: Option<String>,
}

impl Wire {
    pub fn header(&self, name: &str) -> Option<&str> {
        self.headers.iter().find(|(n, _)| n == name).map(|(_, v)| v.as_str())
    }

    pub fn signature_ok(&self) -> bool {
        self.problem.is_none()
    }
}

const EXPIRED: &str = "the presigned request has expired";
const BAD_EXPIRES: &str = "X-Amz-Expires is not 1 to 604800";

pub struct SignedBucket {
    pub bucket: MemBucket,
    door: Arc<MemDoor>,
    key_id: String,
    signing: String,
    pub region: String,
    /// The time a presigned request's expiry is measured against.
    pub presign_clock_ms: AtomicI64,
    /// A request signed further than this from the bucket's time is refused (`RequestTimeTooSkewed`, the right `Date`).
    pub max_skew_ms: Mutex<Option<i64>>,
    pub wire: Mutex<Vec<Wire>>,
    cancelled: AtomicBool,
}

impl SignedBucket {
    /// A transport to `bucket` that accepts requests signed with `key_id` and `signing` for `region`.
    pub fn new(bucket: &MemBucket, key_id: &str, signing: &str, region: &str) -> Arc<SignedBucket> {
        Arc::new(SignedBucket {
            bucket: bucket.clone(),
            door: bucket.door(),
            key_id: key_id.to_owned(),
            signing: signing.to_owned(),
            region: region.to_owned(),
            presign_clock_ms: AtomicI64::new(bucket.now_ms()),
            max_skew_ms: Mutex::new(None),
            wire: Mutex::new(Vec::new()),
            cancelled: AtomicBool::new(false),
        })
    }

    pub fn seen(&self) -> Vec<Wire> {
        self.wire.lock().unwrap_or_else(PoisonError::into_inner).clone()
    }

    /// A plain GET of a presigned address (the web viewer's way), with an optional `Range`.
    pub fn get_presigned(&self, url: &str, range: Option<&str>) -> Result<Response, NetError> {
        let headers = range.map(|r| vec![Header::new("Range", r)]).unwrap_or_default();
        self.send(HttpRequest { method: Method::Get, url: url.to_owned(), headers, body: None, max_body: None })
    }

    fn answer_error(&self, status: u16, code: &str) -> Response {
        let error_body = format!("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>{code}</Code><Message>{code}</Message></Error>").into_bytes();
        Response { status, headers: vec![Header::new("Date", &http_date(self.bucket.now_ms()))], body: Vec::new(), error_body }
    }
}

// ------------------------------------------------------------------------------------------- signature (independent)

fn hmac(key: &[u8], data: &[u8]) -> [u8; 32] {
    let mut k = [0u8; 64];
    if key.len() > 64 {
        k[..32].copy_from_slice(&sha256(key));
    } else {
        k[..key.len()].copy_from_slice(key);
    }
    let mut inner: Vec<u8> = k.iter().map(|b| b ^ 0x36).collect();
    inner.extend_from_slice(data);
    let mut outer: Vec<u8> = k.iter().map(|b| b ^ 0x5c).collect();
    outer.extend_from_slice(&sha256(&inner));
    sha256(&outer)
}

/// The signature of `to_sign` with the signing key of `day`, `region` (its own derivation, not `gcb_core::sigv4`'s).
pub fn signature_of(signing: &str, day: &str, region: &str, amz_date: &str, canonical: &str) -> String {
    let sts = format!("AWS4-HMAC-SHA256\n{amz_date}\n{day}/{region}/s3/aws4_request\n{}", sha256_hex(canonical.as_bytes()));
    let mut k = hmac(format!("AWS4{signing}").as_bytes(), day.as_bytes()).to_vec();
    for part in [region, "s3", "aws4_request"] {
        k = hmac(&k, part.as_bytes()).to_vec();
    }
    gcb_core::to_hex(&hmac(&k, sts.as_bytes()))
}

/// Percent-decoding (`+` stays a plus, as S3 reads a path and a query).
fn decode(s: &str) -> Option<String> {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        if b[i] == b'%' {
            let hex = s.get(i + 1..i + 3)?;
            out.push(u8::from_str_radix(hex, 16).ok()?);
            i += 3;
        } else {
            out.push(b[i]);
            i += 1;
        }
    }
    String::from_utf8(out).ok()
}

/// RFC 3986 as AWS asks for it, by a route of its own: every byte but `A-Za-z0-9-._~` as `%XX`.
fn aws_encode(s: &str) -> String {
    s.bytes().map(|c| if c.is_ascii_alphanumeric() || b"-._~".contains(&c) { char::from(c).to_string() } else { format!("%{c:02X}") }).collect()
}

fn tidy(v: &str) -> String {
    let mut out = String::new();
    for ch in v.trim().chars() {
        if !(ch == ' ' && out.ends_with(' ')) {
            out.push(ch);
        }
    }
    out
}

fn canonical_headers(names: &[&str], headers: &[(String, String)]) -> Result<String, String> {
    let mut out = String::new();
    for n in names {
        let v = headers.iter().find(|(k, _)| k == n).map(|(_, v)| v).ok_or(format!("signed header {n} missing"))?;
        out.push_str(&format!("{n}:{}\n", tidy(v)));
    }
    Ok(out)
}

fn pairs(query: &str) -> Vec<(String, String)> {
    if query.is_empty() {
        return Vec::new();
    }
    query.split('&').map(|p| p.split_once('=').map_or((p.to_owned(), String::new()), |(a, b)| (a.to_owned(), b.to_owned()))).collect()
}

/// `yyyyMMddTHHmmssZ` as Unix ms.
fn amz_ms(t: &str) -> Option<i64> {
    let ok = t.len() == 16 && t.as_bytes()[8] == b'T' && t.ends_with('Z');
    if !ok {
        return None;
    }
    let iso = format!("{}-{}-{}T{}:{}:{}Z", &t[0..4], &t[4..6], &t[6..8], &t[9..11], &t[11..13], &t[13..15]);
    crate::bucket::listing::iso_ms(&iso)
}

impl SignedBucket {
    fn verify(&self, method: Method, path: &str, query: &str, headers: &[(String, String)], body: &[u8]) -> Option<String> {
        let fields = pairs(query);
        if fields.iter().any(|(n, _)| n == "X-Amz-Signature") {
            return if headers.iter().any(|(n, _)| n == "authorization") { Some("only one way of signing is allowed".to_owned()) } else { self.verify_presigned(method, path, &fields, headers).err() };
        }
        self.verify_header(method, path, query, headers, body).err()
    }

    fn verify_header(&self, method: Method, path: &str, query: &str, headers: &[(String, String)], body: &[u8]) -> Result<(), String> {
        let auth = headers.iter().find(|(n, _)| n == "authorization").map(|(_, v)| v.as_str()).ok_or("no Authorization")?;
        let rest = auth.strip_prefix("AWS4-HMAC-SHA256 Credential=").ok_or("Authorization is not in the SigV4 form")?;
        let (cred, rest) = rest.split_once(", SignedHeaders=").ok_or("Authorization is not in the SigV4 form")?;
        let (signed_list, signature) = rest.split_once(", Signature=").ok_or("Authorization is not in the SigV4 form")?;
        let scope: Vec<&str> = cred.split('/').collect();
        let [id, day, region, "s3", "aws4_request"] = scope.as_slice() else { return Err("the scope is not in the SigV4 form".to_owned()) };
        if signature.len() != 64 || !signature.bytes().all(|c| c.is_ascii_hexdigit() && !c.is_ascii_uppercase()) {
            return Err("the signature is not 64 hex characters".to_owned());
        }
        if *id != self.key_id {
            return Err("InvalidAccessKeyId".to_owned());
        }
        if *region != self.region {
            return Err(format!("wrong region {region}"));
        }
        let date = headers.iter().find(|(n, _)| n == "x-amz-date").map(|(_, v)| v.as_str()).ok_or("no x-amz-date")?;
        if !date.starts_with(day) {
            return Err("date and scope differ".to_owned());
        }
        let payload = headers.iter().find(|(n, _)| n == "x-amz-content-sha256").map(|(_, v)| v.as_str()).ok_or("no x-amz-content-sha256")?;
        if payload == "UNSIGNED-PAYLOAD" {
            return Err("payload hash not signed".to_owned());
        }
        if payload != sha256_hex(body) {
            return Err("payload hash is not the body's".to_owned());
        }
        let names: Vec<&str> = signed_list.split(';').collect();
        let mut sorted = names.clone();
        sorted.sort_unstable();
        if names != sorted {
            return Err("signed headers not sorted".to_owned());
        }
        for required in ["host", "x-amz-content-sha256", "x-amz-date"] {
            if !names.contains(&required) {
                return Err(format!("{required} not signed"));
            }
        }
        let mut q = pairs(query);
        q.sort();
        let canonical_query = q.iter().map(|(a, b)| format!("{a}={b}")).collect::<Vec<_>>().join("&");
        let canonical = format!("{}\n{path}\n{canonical_query}\n{}\n{signed_list}\n{payload}", method.as_str(), canonical_headers(&names, headers)?);
        if signature_of(&self.signing, day, region, date, &canonical) != signature {
            return Err("SignatureDoesNotMatch".to_owned());
        }
        Ok(())
    }

    fn verify_presigned(&self, method: Method, path: &str, raw: &[(String, String)], headers: &[(String, String)]) -> Result<(), String> {
        let mut fields = Vec::new();
        for (n, v) in raw {
            fields.push((decode(n).ok_or("a field that does not decode")?, decode(v).ok_or("a field that does not decode")?));
        }
        let field = |name: &str| fields.iter().find(|(n, _)| n == name).map(|(_, v)| v.as_str());
        let mut names: Vec<&str> = fields.iter().map(|(n, _)| n.as_str()).collect();
        names.sort_unstable();
        names.dedup();
        if names.len() != fields.len() {
            return Err("a field is given twice".to_owned());
        }
        if field("X-Amz-Algorithm") != Some("AWS4-HMAC-SHA256") {
            return Err("not AWS4-HMAC-SHA256".to_owned());
        }
        let scope: Vec<&str> = field("X-Amz-Credential").unwrap_or("").split('/').collect();
        let [id, day, region, "s3", "aws4_request"] = scope.as_slice() else { return Err("the scope is not in the SigV4 form".to_owned()) };
        if *id != self.key_id {
            return Err("InvalidAccessKeyId".to_owned());
        }
        if *region != self.region {
            return Err(format!("wrong region {region}"));
        }
        let date = field("X-Amz-Date").ok_or("no X-Amz-Date")?;
        if !date.starts_with(day) {
            return Err("date and scope differ".to_owned());
        }
        let life = field("X-Amz-Expires").filter(|v| (1..=7).contains(&v.len()) && v.bytes().all(|c| c.is_ascii_digit())).and_then(|v| v.parse::<i64>().ok());
        let Some(life) = life.filter(|l| (1..=604_800).contains(l)) else { return Err(BAD_EXPIRES.to_owned()) };
        let signature = field("X-Amz-Signature").filter(|s| s.len() == 64 && s.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))).ok_or("the signature is not 64 hex characters")?;
        let signed: Vec<&str> = field("X-Amz-SignedHeaders").ok_or("no X-Amz-SignedHeaders")?.split(';').collect();
        let mut sorted = signed.clone();
        sorted.sort_unstable();
        if signed != sorted || !signed.contains(&"host") {
            return Err("signed headers not sorted or without host".to_owned());
        }
        let mut q: Vec<(String, String)> = fields.iter().filter(|(n, _)| n != "X-Amz-Signature").map(|(n, v)| (aws_encode(n), aws_encode(v))).collect();
        q.sort();
        let canonical_query = q.iter().map(|(a, b)| format!("{a}={b}")).collect::<Vec<_>>().join("&");
        // The path as S3 signs it: each part decoded to the key's own letters and encoded again.
        let canonical_path = path.split('/').map(|p| decode(p).map(|d| aws_encode(&d))).collect::<Option<Vec<_>>>().ok_or("a path that does not decode")?.join("/");
        let canonical = format!("{}\n{canonical_path}\n{canonical_query}\n{}\n{}\nUNSIGNED-PAYLOAD", method.as_str(), canonical_headers(&signed, headers)?, signed.join(";"));
        if signature_of(&self.signing, day, region, date, &canonical) != signature {
            return Err("SignatureDoesNotMatch".to_owned());
        }
        let at = amz_ms(date).ok_or("bad X-Amz-Date")?;
        if self.presign_clock_ms.load(Ordering::SeqCst) > at + life * 1000 {
            return Err(EXPIRED.to_owned());
        }
        Ok(())
    }
}

impl Transport for SignedBucket {
    fn send(&self, request: HttpRequest) -> Result<Response, NetError> {
        if self.cancelled.load(Ordering::SeqCst) {
            return Err(NetError::Stopped);
        }
        let rest = request.url.strip_prefix("https://").ok_or(NetError::InsecureUrl)?;
        let at = rest.find('/').ok_or(NetError::BadUrl)?;
        let (authority, target) = rest.split_at(at);
        if !authority.eq_ignore_ascii_case(&self.door.host()) {
            // Another host: this bucket never sees the request (a real network would go somewhere else).
            return Err(NetError::Unreachable);
        }
        let (path, query) = target.split_once('?').unwrap_or((target, ""));
        let mut headers: Vec<(String, String)> = request.headers.iter().map(|h| (h.name.to_ascii_lowercase(), h.value.clone())).collect();
        headers.push(("host".to_owned(), authority.to_owned()));
        let body = request.body.clone().unwrap_or_default();
        let problem = self.verify(request.method, path, query, &headers, &body);
        self.wire.lock().unwrap_or_else(PoisonError::into_inner).push(Wire {
            method: request.method,
            path: path.to_owned(),
            query: query.to_owned(),
            headers: headers.clone(),
            body_len: body.len(),
            max_body: request.max_body,
            problem: problem.clone(),
        });
        let limit = *self.max_skew_ms.lock().unwrap_or_else(PoisonError::into_inner);
        let signed_at = headers.iter().find(|(n, _)| n == "x-amz-date").and_then(|(_, v)| amz_ms(v));
        if let (Some(limit), Some(at)) = (limit, signed_at)
            && (at - self.bucket.now_ms()).abs() > limit
        {
            return Ok(self.answer_error(403, "RequestTimeTooSkewed"));
        }
        match problem.as_deref() {
            None => {}
            Some("InvalidAccessKeyId") => return Ok(self.answer_error(403, "InvalidAccessKeyId")),
            Some(EXPIRED) => return Ok(self.answer_error(403, "AccessDenied")),
            Some(BAD_EXPIRES) => return Ok(self.answer_error(400, "AuthorizationQueryParametersError")),
            Some(_) => return Ok(self.answer_error(403, "SignatureDoesNotMatch")),
        }
        let mut segments = path.trim_start_matches('/').splitn(2, '/');
        let bucket = segments.next().and_then(decode).unwrap_or_default();
        if bucket != self.door.bucket() {
            return Ok(self.answer_error(404, "NoSuchBucket"));
        }
        let key = segments.next().map(|k| decode(k).ok_or(NetError::BadUrl)).transpose()?;
        let presigned = query.contains("X-Amz-Signature=");
        let mut call = Call::new(request.method, key.as_deref().filter(|k| !k.is_empty()));
        for (n, v) in pairs(query) {
            let (n, v) = (decode(&n).ok_or(NetError::BadUrl)?, decode(&v).ok_or(NetError::BadUrl)?);
            if !(presigned && n.starts_with("X-Amz-")) {
                call.query.push((n, v));
            }
        }
        call.headers = request.headers.clone();
        call.payload_sha256 = sha256_hex(&body);
        call.body = request.body;
        match self.door.send(call) {
            // A real transport hands a redirect back as it came; the gateway refuses it.
            Err(NetError::HttpStatus { code }) if (300..400).contains(&code) => Ok(Response { status: code, ..Response::default() }),
            // As the host's transport does: no more of a body than the request's cap is read.
            Ok(mut r) => {
                if let Some(n) = request.max_body {
                    r.body.truncate(usize::try_from(n).unwrap_or(usize::MAX));
                }
                Ok(r)
            }
            other => other,
        }
    }

    fn cancel_all(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
        self.door.cancel();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn this_files_own_signer_gives_the_known_answers_of_the_aws_documentation() {
        // vectors/sigv4: "GET with a Range" of the AWS documentation, checked with this file's own HMAC and canonical form.
        let signing = ["wJalrXUtnFEMI", "/K7MDENG/", "bPxRfiCY", "EXAMPLEKEY"].concat();
        let canonical = "GET\n/test.txt\n\nhost:examplebucket.s3.amazonaws.com\nrange:bytes=0-9\nx-amz-content-sha256:e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855\nx-amz-date:20130524T000000Z\n\nhost;range;x-amz-content-sha256;x-amz-date\ne3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";
        assert_eq!(signature_of(&signing, "20130524", "us-east-1", "20130524T000000Z", canonical), "f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41");
    }

    #[test]
    fn decoding_keeps_a_plus_and_refuses_a_broken_escape() {
        assert_eq!(decode("a%20b+c%2B").as_deref(), Some("a b+c+"));
        assert_eq!(decode("%zz"), None);
        assert_eq!(aws_encode("a b~c*"), "a%20b~c%2A");
    }
}
