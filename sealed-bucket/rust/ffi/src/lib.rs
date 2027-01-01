//! The foreign-language face of `gcb-core` for the phones: bytes in and bytes out, one flat error type. With the `uniffi`
//! feature everything here is exported through UniFFI (Kotlin and Swift bindings are generated from the built library);
//! without it this is a plain Rust crate, and `gcb-core` never depends on UniFFI either way.
//!
//! Rules at the boundary: a key that comes in is wrapped in a `zeroize` type at once; a key Rust keeps lives in [`Keys`] or a
//! [`Sealer`]; sizes, counts and times cross as `i64` (Kotlin's `Long`) and are read bit for bit where the format hashes them;
//! text that feeds a MAC crosses as the bytes the host encoded; an original crosses at most 1 MiB a call.
//! The readers of what a bucket sends ([`parse_segment`], [`parse_header`], ...) answer with typed verdicts; a segment
//! crosses whole, its rows in one answer.
#![forbid(unsafe_code)]

mod chunks;
mod code;
pub mod engine_facade;
pub mod engine_ports;
mod keys;
mod repo;
mod sealer;
mod sign;
mod text;

pub use chunks::{RangePlan, decrypt_range, open_chunk, plan_range};
pub use code::{CodeRead, code_format, code_normalize, code_parse, code_random};
pub use keys::{ItemKeys, Keys};
pub use repo::{open_key_object, repo_check, repo_check_matches, seal_key_object};
pub use sealer::{MAX_PUSH, Sealer};
pub use sign::{Presigned, Signed, presign_url, sign_request_at};
pub use text::{
    HeaderRead, IndexEntry, IndexSegment, IndexSegment2, IndexTombstone, LineRead, MarkerRead, content_range_is, content_range_starts, is_object_url, parse_header, parse_line,
    parse_segment, parse_segment2, read_marker, repair_version,
};

use gcb_core::container;
use gcb_core::format::{ID, KIND_ORIGINAL};
use gcb_core::sigv4::{self, Credentials, Request};
use zeroize::Zeroizing;

#[cfg(feature = "uniffi")]
uniffi::setup_scaffolding!();

/// Why a call was refused. Flat: the foreign side gets one exception class a variant and a message, never a key, a name or
/// a byte of content.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Error), uniffi(flat_error))]
pub enum FfiError {
    /// Bytes no writer of this version makes.
    Damaged { why: String },
    /// An authentication tag that does not verify: a wrong key, a changed byte, a chunk out of place or cut.
    Tag,
    /// Made by a newer version of the format.
    Newer,
    /// A caller's mistake: an argument out of range or of the wrong length, a sealer used after it ended.
    Refused { why: String },
    /// The operating system gave no random bytes: nothing was sealed.
    NoRandom,
}

impl core::fmt::Display for FfiError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            FfiError::Damaged { why } => write!(f, "damaged: {why}"),
            FfiError::Tag => f.write_str("the authentication tag does not verify"),
            FfiError::Newer => f.write_str("made by a newer version"),
            FfiError::Refused { why } => write!(f, "refused: {why}"),
            FfiError::NoRandom => f.write_str("no random bytes"),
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
            gcb_core::Error::NoRandom => FfiError::NoRandom,
            other => FfiError::Refused { why: other.to_string() },
        }
    }
}

pub(crate) fn refused(why: &str) -> FfiError {
    FfiError::Refused { why: why.into() }
}

pub(crate) fn id_of(id: &[u8]) -> Result<[u8; ID], FfiError> {
    id.try_into().map_err(|_| refused("an id field is 32 bytes"))
}

pub(crate) fn key_of(key: &[u8]) -> Result<Zeroizing<[u8; 32]>, FfiError> {
    key.try_into().map(Zeroizing::new).map_err(|_| refused("a key is 32 bytes"))
}

pub(crate) fn header_of(header: &[u8]) -> Result<[u8; gcb_core::format::HEADER], FfiError> {
    header.try_into().map_err(|_| refused("a header is 24 bytes"))
}

/// A length, a count or an index: never negative.
pub(crate) fn count_of(n: i64) -> Result<u64, FfiError> {
    u64::try_from(n).map_err(|_| refused("a length is not negative"))
}

/// One header or query field. `Debug` shows the name and the value's length only: a value may be a signature or the share
/// claim (as the engine's `Header`).
#[derive(Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct Field {
    pub name: String,
    pub value: String,
}

impl core::fmt::Debug for Field {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.debug_struct("Field").field("name", &self.name).field("value_bytes", &self.value.len()).finish()
    }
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

/// The plaintext of a whole object of `kind`. `ikm` is M (the code's 16 bytes for `k`, a link's S for kind 5); `id` the
/// 32-byte id field (an object's id, a segment's or manifest's name then 16 zero bytes, or 32 zero bytes for `k`). An
/// original (kind 1) is opened through its metadata block, which must be an entry for this id; its content is returned.
/// For an original this is for tests only: a phone opens one chunk window at a time ([`open_chunk`]).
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

/// The JSON of an original's metadata block under `ikm` (M), from the object's first 2,088 bytes. [`Keys::open_meta`]
/// does the same with M kept in Rust.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn open_meta(ikm: Vec<u8>, id: Vec<u8>, head_and_meta: Vec<u8>) -> Result<Vec<u8>, FfiError> {
    let ikm = Zeroizing::new(ikm);
    Ok(container::open_meta(&ikm, &id_of(&id)?, &head_and_meta)?)
}

pub(crate) fn pairs(fields: &[Field]) -> Vec<(&str, &str)> {
    fields.iter().map(|x| (x.name.as_str(), x.value.as_str())).collect()
}

/// SigV4 header form for S3 at `unix_ms` (the host's clock): the `x-amz-date`, `x-amz-content-sha256` and `Authorization`
/// fields to add to the request.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn sign_request(key_id: String, application_key: String, region: String, request: HttpRequest, unix_ms: i64) -> Result<Vec<Field>, FfiError> {
    let application_key = Zeroizing::new(application_key);
    let signer = Credentials::new(&key_id, &application_key);
    let (query, headers) = (pairs(&request.query), pairs(&request.headers));
    let r = Request { method: &request.method, path: &request.path, query: &query, headers: &headers, payload_sha256: &request.payload_sha256 };
    let signed = sigv4::sign(&signer, &region, &r, &sigv4::amz_date(unix_ms))?;
    Ok(signed.headers.into_iter().map(|(name, value)| Field { name, value }).collect())
}
