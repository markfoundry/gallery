//! A thin foreign-language face of `gcb-core` for the phones: four calls, bytes in and bytes out. With the `uniffi` feature
//! the same functions are exported through UniFFI (Kotlin and Swift bindings are generated from the built library); without
//! it this is a plain Rust crate, and `gcb-core` never depends on UniFFI either way.
#![forbid(unsafe_code)]

use gcb_core::container;
use gcb_core::format::{ID, KIND_ORIGINAL};
use gcb_core::sigv4::{self, Credentials, Request};
use zeroize::Zeroizing;

#[cfg(feature = "uniffi")]
uniffi::setup_scaffolding!();

/// Why a call was refused. Never carries a key, a name or a byte of content.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Error))]
pub enum FfiError {
    /// Bytes no writer of this version makes.
    Damaged { why: String },
    /// An authentication tag that does not verify: a wrong key, a changed byte, a chunk out of place or cut.
    Tag,
    /// Made by a newer version of the format.
    Newer,
    /// A caller's mistake: an argument out of range or of the wrong length.
    Refused { why: String },
}

impl core::fmt::Display for FfiError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            FfiError::Damaged { why } => write!(f, "damaged: {why}"),
            FfiError::Tag => f.write_str("the authentication tag does not verify"),
            FfiError::Newer => f.write_str("made by a newer version"),
            FfiError::Refused { why } => write!(f, "refused: {why}"),
        }
    }
}

impl std::error::Error for FfiError {}

impl From<gcb_core::Error> for FfiError {
    fn from(e: gcb_core::Error) -> Self {
        match e {
            gcb_core::Error::Damaged(why) => FfiError::Damaged { why: why.into() },
            gcb_core::Error::Tag => FfiError::Tag,
            gcb_core::Error::Newer => FfiError::Newer,
            other => FfiError::Refused { why: other.to_string() },
        }
    }
}

/// One header or query field.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct Field {
    pub name: String,
    pub value: String,
}

/// A request to sign: `path` raw (`/bucket/key`), `headers` with `host`, the payload's SHA-256 in hex or `UNSIGNED-PAYLOAD`.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct HttpRequest {
    pub method: String,
    pub path: String,
    pub query: Vec<Field>,
    pub headers: Vec<Field>,
    pub payload_sha256: String,
}

fn id_of(id: &[u8]) -> Result<[u8; ID], FfiError> {
    id.try_into().map_err(|_| FfiError::Refused { why: "an id field is 32 bytes".into() })
}

/// The plaintext of a whole object of `kind`. `ikm` is M (the code's 16 bytes for `k`, a link's S for kind 5); `id` the
/// 32-byte id field (an object's id, a segment's or manifest's name then 16 zero bytes, or 32 zero bytes for `k`). An
/// original (kind 1) is opened through its metadata block, which must be an entry for this id; its content is returned.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn open_object(ikm: Vec<u8>, kind: u8, id: Vec<u8>, sealed: Vec<u8>) -> Result<Vec<u8>, FfiError> {
    let ikm = Zeroizing::new(ikm);
    let id = id_of(&id)?;
    Ok(if kind == KIND_ORIGINAL { container::open_original(&ikm, &id, &sealed)?.1 } else { container::open_small(&ikm, kind, &id, &sealed)? })
}

/// `plain` sealed as `kind` with a fresh salt. `meta_json` is the metadata line, required for kind 1 and refused otherwise.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn seal_object(ikm: Vec<u8>, kind: u8, id: Vec<u8>, plain: Vec<u8>, meta_json: Option<Vec<u8>>) -> Result<Vec<u8>, FfiError> {
    let ikm = Zeroizing::new(ikm);
    Ok(container::seal(&ikm, kind, &id_of(&id)?, &plain, meta_json.as_deref())?)
}

/// The key of one object, `HKDF(ikm, salt, "gcb1/obj" || kind || id)`, with the salt read from the object's 24-byte
/// header (after it is checked): a share item's `K_o` or `K_t`. The returned copy is the caller's to wipe.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn derive_key(ikm: Vec<u8>, kind: u8, id: Vec<u8>, header: Vec<u8>) -> Result<Vec<u8>, FfiError> {
    let ikm = Zeroizing::new(ikm);
    Ok(gcb_core::keys::object_key_of(&ikm, kind, &id_of(&id)?, &header)?.to_vec())
}

fn pairs(fields: &[Field]) -> Vec<(&str, &str)> {
    fields.iter().map(|x| (x.name.as_str(), x.value.as_str())).collect()
}

/// SigV4 header form for S3 at `unix_ms` (the host's clock): the `x-amz-date`, `x-amz-content-sha256` and `Authorization`
/// fields to add to the request.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn sign_request(key_id: String, application_key: String, region: String, request: HttpRequest, unix_ms: i64) -> Result<Vec<Field>, FfiError> {
    let application_key = Zeroizing::new(application_key);
    let creds = Credentials::new(&key_id, &application_key);
    let (query, headers) = (pairs(&request.query), pairs(&request.headers));
    let r = Request { method: &request.method, path: &request.path, query: &query, headers: &headers, payload_sha256: &request.payload_sha256 };
    let signed = sigv4::sign(&creds, &region, &r, &sigv4::amz_date(unix_ms))?;
    Ok(signed.headers.into_iter().map(|(name, value)| Field { name, value }).collect())
}

