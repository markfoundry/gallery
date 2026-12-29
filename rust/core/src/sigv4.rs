//! AWS Signature Version 4 for S3 as pure functions: the host passes the request and the time, and gets the headers (or the
//! presigned address) back. Nothing is sent from here.

use crate::crypto::hmac_sha256;
use crate::{Error, Result};
use zeroize::Zeroizing;

const ALGORITHM: &str = "AWS4-HMAC-SHA256";
pub const UNSIGNED_PAYLOAD: &str = "UNSIGNED-PAYLOAD";
pub const MAX_EXPIRES_S: u64 = 604_800;

/// The key id and the application key. `Debug` prints neither.
pub struct Credentials {
    key_id: String,
    value: Zeroizing<String>,
}

impl Credentials {
    /// The key id and the application key (the value).
    pub fn new(key_id: &str, value: &str) -> Self {
        Credentials { key_id: key_id.to_string(), value: Zeroizing::new(value.to_string()) }
    }
}

impl core::fmt::Debug for Credentials {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("Credentials(hidden)")
    }
}

/// A request to sign. `path` is raw (`/bucket/key`) and encoded here; `headers` must include `host`.
pub struct Request<'a> {
    pub method: &'a str,
    pub path: &'a str,
    pub query: &'a [(&'a str, &'a str)],
    pub headers: &'a [(&'a str, &'a str)],
    pub payload_sha256: &'a str,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Signed {
    /// What to add to the request: `x-amz-date`, `x-amz-content-sha256`, `Authorization`.
    pub headers: Vec<(String, String)>,
    pub signed_headers: String,
    pub signature: String,
}

/// Every byte but `A-Za-z0-9-._~` (and `/` in a path) as `%XX`.
pub fn uri_encode(s: &str, keep_slash: bool) -> String {
    let mut out = String::with_capacity(s.len());
    for &c in s.as_bytes() {
        if c.is_ascii_alphanumeric() || matches!(c, b'-' | b'.' | b'_' | b'~') || (keep_slash && c == b'/') {
            out.push(char::from(c));
        } else {
            out.push('%');
            out.push_str(&crate::to_hex(&[c]).to_ascii_uppercase());
        }
    }
    out
}

pub fn canonical_query(query: &[(&str, &str)]) -> String {
    let mut q: Vec<(String, String)> = query.iter().map(|(n, v)| (uri_encode(n, false), uri_encode(v, false))).collect();
    q.sort();
    q.iter().map(|(n, v)| format!("{n}={v}")).collect::<Vec<_>>().join("&")
}

/// `yyyyMMddTHHmmssZ` of a Unix time in milliseconds (the host's clock, corrected by the bucket's `Date` if it must be).
pub fn amz_date(unix_ms: i64) -> String {
    let secs = unix_ms.div_euclid(1000);
    let (days, rem) = (secs.div_euclid(86_400), secs.rem_euclid(86_400));
    // Civil date from days since 1970-01-01 (H. Hinnant's algorithm).
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + i64::from(m <= 2);
    format!("{y:04}{m:02}{d:02}T{:02}{:02}{:02}Z", rem / 3600, rem / 60 % 60, rem % 60)
}

/// The day part of a checked `yyyyMMddTHHmmssZ`.
fn day_of(date: &str) -> Result<&str> {
    let b = date.as_bytes();
    let ok = b.len() == 16 && b.iter().enumerate().all(|(i, c)| match i {
        8 => *c == b'T',
        15 => *c == b'Z',
        _ => c.is_ascii_digit(),
    });
    date.get(..8).filter(|_| ok).ok_or(Error::Refused("bad date"))
}

fn scope(day: &str, region: &str) -> String {
    format!("{day}/{region}/s3/aws4_request")
}

fn signature(c: &Credentials, region: &str, date: &str, day: &str, canonical: &str) -> String {
    let to_sign = format!("{ALGORITHM}\n{date}\n{}\n{}", scope(day, region), crate::hash::sha256_hex(canonical.as_bytes()));
    let seed = Zeroizing::new(format!("AWS4{}", c.value.as_str()));
    let mut k = Zeroizing::new(hmac_sha256(seed.as_bytes(), &[day.as_bytes()]));
    for part in [region, "s3", "aws4_request"] {
        k = Zeroizing::new(hmac_sha256(&k[..], &[part.as_bytes()]));
    }
    crate::to_hex(&hmac_sha256(&k[..], &[to_sign.as_bytes()]))
}

/// Header form. Names are signed in lower case (a name given twice keeps the last value), values trimmed and inner runs of
/// spaces made one.
pub fn sign(c: &Credentials, region: &str, r: &Request, date: &str) -> Result<Signed> {
    let day = day_of(date)?;
    let mut all: Vec<(String, String)> = Vec::new();
    let mut put = |n: String, v: String| match all.iter_mut().find(|(k, _)| *k == n) {
        Some(slot) => slot.1 = v,
        None => all.push((n, v)),
    };
    for (n, v) in r.headers {
        let mut tidy = String::new();
        for ch in v.trim().chars() {
            if !(ch == ' ' && tidy.ends_with(' ')) {
                tidy.push(ch);
            }
        }
        put(n.to_ascii_lowercase(), tidy);
    }
    put("x-amz-date".into(), date.into());
    put("x-amz-content-sha256".into(), r.payload_sha256.into());
    if !all.iter().any(|(n, _)| n == "host") {
        return Err(Error::Refused("host is signed"));
    }
    all.sort();
    let signed_headers = all.iter().map(|(n, _)| n.as_str()).collect::<Vec<_>>().join(";");
    let mut canonical = format!("{}\n{}\n{}\n", r.method, uri_encode(r.path, true), canonical_query(r.query));
    for (n, v) in &all {
        canonical.push_str(&format!("{n}:{v}\n"));
    }
    canonical.push_str(&format!("\n{signed_headers}\n{}", r.payload_sha256));
    let sig = signature(c, region, date, day, &canonical);
    let auth = format!("{ALGORITHM} Credential={}/{}, SignedHeaders={signed_headers}, Signature={sig}", c.key_id, scope(day, region));
    Ok(Signed {
        headers: vec![("x-amz-date".into(), date.into()), ("x-amz-content-sha256".into(), r.payload_sha256.into()), ("Authorization".into(), auth)],
        signed_headers,
        signature: sig,
    })
}

/// Query form, path style: `https://<host><path>?<signed query>&X-Amz-Signature=...`, `host` the only signed header, the
/// payload unsigned, living 1 second to 7 days from `date`. `Range` is not signed, so the address answers ranged reads.
/// Returns the address and the signature.
pub fn presign(c: &Credentials, region: &str, host: &str, path: &str, date: &str, expires_s: u64) -> Result<(String, String)> {
    let day = day_of(date)?;
    if !(1..=MAX_EXPIRES_S).contains(&expires_s) || !path.starts_with('/') {
        return Err(Error::Refused("a presigned address lives 1 second to 7 days, for a path that starts with /"));
    }
    let host = host.trim();
    let signer = format!("{}/{}", c.key_id, scope(day, region));
    let expires = expires_s.to_string();
    let q = canonical_query(&[
        ("X-Amz-Algorithm", ALGORITHM),
        ("X-Amz-Credential", &signer),
        ("X-Amz-Date", date),
        ("X-Amz-Expires", &expires),
        ("X-Amz-SignedHeaders", "host"),
    ]);
    let canonical = format!("GET\n{}\n{q}\nhost:{host}\n\nhost\n{UNSIGNED_PAYLOAD}", uri_encode(path, true));
    let sig = signature(c, region, date, day, &canonical);
    Ok((format!("https://{host}{}?{q}&X-Amz-Signature={sig}", uri_encode(path, true)), sig))
}
