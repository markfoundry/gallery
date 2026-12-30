//! base64url without padding, as the format writes keys, checks, tags and link parts.

use crate::{Error, Result};

const A: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";

fn char_of(six: u32) -> char {
    A.get((six & 63) as usize).map_or('A', |c| char::from(*c))
}

fn value_of(c: u8) -> Result<u32> {
    match c {
        b'A'..=b'Z' => Ok(u32::from(c - b'A')),
        b'a'..=b'z' => Ok(u32::from(c - b'a') + 26),
        b'0'..=b'9' => Ok(u32::from(c - b'0') + 52),
        b'-' => Ok(62),
        b'_' => Ok(63),
        _ => Err(Error::Damaged("not base64url")),
    }
}

pub fn encode(bytes: &[u8]) -> String {
    let mut s = String::with_capacity(bytes.len().div_ceil(3) * 4);
    for c in bytes.chunks(3) {
        let mut n = 0u32;
        for (i, b) in c.iter().enumerate() {
            n |= u32::from(*b) << (16 - 8 * i);
        }
        for i in 0..=c.len() {
            s.push(char_of(n >> (18 - 6 * i)));
        }
    }
    s
}

/// Strict: no padding, no other alphabet, and the unused low bits of the last character must be zero, so a value has one text.
pub fn decode(text: &str) -> Result<Vec<u8>> {
    let t = text.as_bytes();
    if t.len() % 4 == 1 {
        return Err(Error::Damaged("not base64url"));
    }
    let mut out = Vec::with_capacity(t.len() / 4 * 3 + 2);
    for c in t.chunks(4) {
        let mut n = 0u32;
        for (i, ch) in c.iter().enumerate() {
            n |= value_of(*ch)? << (18 - 6 * i);
        }
        let keep = c.len() - 1;
        if n & ((1u32 << (24 - 8 * keep)) - 1) != 0 {
            return Err(Error::Damaged("not base64url"));
        }
        out.extend(n.to_be_bytes().iter().skip(1).take(keep));
    }
    Ok(out)
}

/// Exactly 32 bytes of strict base64url (a link's `S`, an item's `K_o` and `K_t`).
pub fn decode32(text: &str) -> Result<crate::keys::Key> {
    let raw = zeroize::Zeroizing::new(decode(text)?);
    let mut k = crate::keys::Key::default();
    if raw.len() != k.len() {
        return Err(Error::Damaged("not a 32-byte key"));
    }
    k.copy_from_slice(&raw);
    Ok(k)
}
