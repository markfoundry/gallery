//! SigV4 for S3 at a date the host gives as `yyyyMMddTHHmmssZ`, as the app's signer and the vectors take it. Rust signs for
//! the `s3` service only.

use crate::{FfiError, Field, HttpRequest, count_of, pairs};
use gcb_core::sigv4::{self, Credentials, Request};
use zeroize::Zeroizing;

/// The header form's answer: the three fields to add, the signed header names and the signature.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct Signed {
    pub headers: Vec<Field>,
    pub signed_headers: String,
    pub signature: String,
}

/// A presigned address and its signature.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct Presigned {
    pub url: String,
    pub signature: String,
}

/// The header form at `amz_date`: names signed in lower case, `host` required.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn sign_request_at(key_id: String, application_key: String, region: String, request: HttpRequest, amz_date: String) -> Result<Signed, FfiError> {
    let application_key = Zeroizing::new(application_key);
    let signer = Credentials::new(&key_id, &application_key);
    let (query, headers) = (pairs(&request.query), pairs(&request.headers));
    let r = Request { method: &request.method, path: &request.path, query: &query, headers: &headers, payload_sha256: &request.payload_sha256 };
    let s = sigv4::sign(&signer, &region, &r, &amz_date)?;
    Ok(Signed { headers: s.headers.into_iter().map(|(name, value)| Field { name, value }).collect(), signed_headers: s.signed_headers, signature: s.signature })
}

/// A GET address for the raw `path` (starting with `/`, path style: `/<bucket>/<key>`) at `host`, living `expires_s` seconds
/// (1 to 7 days) from `amz_date`. Only `host` is signed, so the address answers ranged reads.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn presign_url(key_id: String, application_key: String, region: String, host: String, path: String, amz_date: String, expires_s: i64) -> Result<Presigned, FfiError> {
    let application_key = Zeroizing::new(application_key);
    let signer = Credentials::new(&key_id, &application_key);
    let (url, signature) = sigv4::presign(&signer, &region, &host, &path, &amz_date, count_of(expires_s)?)?;
    Ok(Presigned { url, signature })
}
