//! Chunk windows: one chunk opened on its own, and a ranged read planned and decrypted. The caller's key is a copy it wipes;
//! [`crate::Keys::open_chunk`] keeps the key in Rust instead.

use crate::{FfiError, count_of, header_of, id_of, key_of, refused};
use gcb_core::container;

/// The most content one ranged read returns, so a whole original never crosses in one call.
pub const MAX_RANGE: u64 = 8 << 20;

/// The one request for content bytes `first..=last`: `Range: bytes=from-to_inclusive` of the object.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct RangePlan {
    pub from: i64,
    pub to_inclusive: i64,
}

/// Chunk `index` of an object of `kind` whose content is `plain` bytes: the counter and the last flag come from these, and
/// `sealed` must be exactly that chunk's length.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn open_chunk(key: Vec<u8>, kind: u8, id: Vec<u8>, header: Vec<u8>, plain: i64, index: i64, sealed: Vec<u8>) -> Result<Vec<u8>, FfiError> {
    let key = key_of(&zeroize::Zeroizing::new(key))?;
    Ok(container::open_chunk(&key, kind, &header_of(&header)?, &id_of(&id)?, count_of(plain)?, count_of(index)?, &sealed)?)
}

fn plan(size: i64, first: i64, last: i64) -> Result<container::RangePlan, FfiError> {
    let (size, first, last) = (count_of(size)?, count_of(first)?, count_of(last)?);
    if last.checked_sub(first).is_some_and(|n| n >= MAX_RANGE) {
        return Err(refused("at most 8 MiB a ranged read"));
    }
    Ok(container::plan_range(size, first, last)?)
}

/// Where content bytes `first..=last` of an original of `size` bytes are: whole chunks only.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn plan_range(size: i64, first: i64, last: i64) -> Result<RangePlan, FfiError> {
    let p = plan(size, first, last)?;
    let to = |n: u64| i64::try_from(n).map_err(|_| refused("too long"));
    Ok(RangePlan { from: to(p.from())?, to_inclusive: to(p.to_inclusive())? })
}

/// Content bytes `first..=last` from the answer to [`plan_range`]'s request (planned again here, never trusted from the
/// caller). The host has checked the 206 and its `Content-Range`.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn decrypt_range(key: Vec<u8>, id: Vec<u8>, header: Vec<u8>, size: i64, first: i64, last: i64, sealed: Vec<u8>) -> Result<Vec<u8>, FfiError> {
    let key = key_of(&zeroize::Zeroizing::new(key))?;
    let p = plan(size, first, last)?;
    Ok(container::decrypt_range(&key, &header_of(&header)?, &id_of(&id)?, &p, &sealed)?)
}
