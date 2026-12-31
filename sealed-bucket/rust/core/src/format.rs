//! The byte layout of spec/FORMAT.md section 4: header, lengths, nonces, authenticated data.

use crate::{Error, Result};

pub const VERSION: u8 = 1;
pub const KIND_ORIGINAL: u8 = 1;
pub const KIND_THUMB: u8 = 2;
pub const KIND_INDEX: u8 = 3;
pub const KIND_KEY: u8 = 4;
pub const KIND_SHARE: u8 = 5;
/// A batch of user data, `u/<32 hex>` (docs/USER_DATA_SYNC.md section 2): the container of a segment, sealed with the master key.
pub const KIND_USER_DATA: u8 = 6;

pub const HEADER: usize = 24;
pub const SALT: usize = 16;
pub const TAG: usize = 16;
pub const META_PLAIN: usize = 2048;
pub const META_BLOCK: usize = META_PLAIN + TAG;
pub const ID: usize = 32;
/// The id field of the key object.
pub const NO_ID: [u8; ID] = [0; ID];

const MAGIC: &[u8; 3] = b"GCB";

/// The one chunk exponent a kind has. A kind this version does not know has none.
pub fn chunk_log2(kind: u8) -> Result<u8> {
    match kind {
        KIND_ORIGINAL => Ok(20),
        KIND_THUMB | KIND_INDEX | KIND_KEY | KIND_SHARE | KIND_USER_DATA => Ok(16),
        _ => Err(Error::Refused("no such kind")),
    }
}

pub fn chunk_size(kind: u8) -> Result<u64> {
    Ok(1u64 << chunk_log2(kind)?)
}

/// Where chunk 0 starts: after the header, and after the metadata block for an original.
pub fn data_start(kind: u8) -> u64 {
    (HEADER + if kind == KIND_ORIGINAL { META_BLOCK } else { 0 }) as u64
}

/// `max(1, ceil(P / C))`.
pub fn chunk_count(plain: u64, chunk: u64) -> u64 {
    plain.div_ceil(chunk.max(1)).max(1)
}

/// What a complete object weighs: `24 [+ 2064] + P + 16 n`.
pub fn object_length(kind: u8, plain: u64) -> Result<u64> {
    let n = chunk_count(plain, chunk_size(kind)?);
    data_start(kind)
        .checked_add(plain)
        .and_then(|v| v.checked_add(n.checked_mul(TAG as u64)?))
        .ok_or(Error::Refused("too long"))
}

/// The content length of an object of `length` bytes, when a writer could have made it: the canonical round trip, so a
/// full chunk followed by an empty one, or a last chunk shorter than a tag, is refused.
pub fn plain_length(kind: u8, length: u64) -> Result<u64> {
    let damaged = Error::Damaged("not a length the format makes");
    let body = length.checked_sub(data_start(kind)).filter(|b| *b >= TAG as u64).ok_or(damaged)?;
    let step = chunk_size(kind)? + TAG as u64;
    let plain = body - TAG as u64 * body.div_ceil(step);
    if object_length(kind, plain)? == length { Ok(plain) } else { Err(damaged) }
}

/// Where chunk `index` starts in the object.
pub fn chunk_start(kind: u8, index: u64) -> Result<u64> {
    index
        .checked_mul(chunk_size(kind)? + TAG as u64)
        .and_then(|v| v.checked_add(data_start(kind)))
        .ok_or(Error::Refused("too long"))
}

pub fn header(kind: u8, salt: &[u8; SALT]) -> Result<[u8; HEADER]> {
    let log2 = chunk_log2(kind)?;
    let mut h = [0u8; HEADER];
    let (head, tail) = h.split_at_mut(8);
    head.copy_from_slice(&[MAGIC[0], MAGIC[1], MAGIC[2], VERSION, kind, log2, 0, 0]);
    tail.copy_from_slice(salt);
    Ok(h)
}

/// The salt of a header, after checking it is ours: `GCB`, version 1, the expected kind, its exponent, reserved zero.
/// Only the first 24 bytes of `bytes` are read.
pub fn parse_header(bytes: &[u8], expected_kind: u8) -> Result<[u8; SALT]> {
    let (head, _) = bytes.split_first_chunk::<HEADER>().ok_or(Error::Damaged("not a backup object"))?;
    let (fixed, salt) = head.split_first_chunk::<8>().ok_or(Error::Damaged("not a backup object"))?;
    let [g, c, b, version, kind, log2, r0, r1] = *fixed;
    if [g, c, b] != *MAGIC {
        return Err(Error::Damaged("not a backup object"));
    }
    if version != VERSION {
        return Err(Error::Damaged("another version of the format"));
    }
    let want = chunk_log2(expected_kind).map_err(|_| Error::Damaged("a different kind of object"))?;
    if kind != expected_kind || log2 != want || r0 != 0 || r1 != 0 {
        return Err(Error::Damaged("a different kind of object"));
    }
    salt.try_into().map_err(|_| Error::Damaged("not a backup object"))
}

/// The first 24 bytes of `bytes` as a header array, unchecked (see [`parse_header`]).
pub fn header_of(bytes: &[u8]) -> Result<[u8; HEADER]> {
    bytes.first_chunk::<HEADER>().copied().ok_or(Error::Damaged("cut short"))
}

/// Three zero bytes, the 64-bit counter big-endian, then the flag (1 on the last chunk).
pub fn nonce(counter: u64, last: bool) -> [u8; 12] {
    let c = counter.to_be_bytes();
    [0, 0, 0, c[0], c[1], c[2], c[3], c[4], c[5], c[6], c[7], u8::from(last)]
}

/// `"gcb1" || header || id`.
pub fn aad(header: &[u8; HEADER], id: &[u8; ID]) -> Vec<u8> {
    [&b"gcb1"[..], header, id].concat()
}

/// The id field of a segment or a share manifest: the 16 bytes of its 32-hex name, then 16 zero bytes.
pub fn name_id(name_hex: &str) -> Result<[u8; ID]> {
    let raw: [u8; 16] = crate::hex_array(name_hex)?;
    let mut id = [0u8; ID];
    let (head, _) = id.split_at_mut(16);
    head.copy_from_slice(&raw);
    Ok(id)
}
