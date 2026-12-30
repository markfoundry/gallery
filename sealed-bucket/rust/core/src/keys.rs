//! CLOUD_BACKUP.md sections 2 and 3: the per-object keys, the keys made from M, the id, the tag, the stamp and repo.json's check.

use crate::crypto::{hkdf32, hmac_sha256, same};
use crate::format::{ID, SALT};
use crate::{Error, Result};

pub use crate::crypto::Key;

/// The key of one object: `HKDF(ikm, header salt, "gcb1/obj" || kind || id)`. `ikm` is M, the code's secret for `k`, or S for a share.
pub fn object_key(ikm: &[u8], kind: u8, id: &[u8; ID], salt: &[u8; SALT]) -> Key {
    hkdf32(ikm, salt, &[b"gcb1/obj", &[kind], id])
}

/// The metadata block's key: the same HKDF with `"gcb1/meta"`.
pub fn meta_key(ikm: &[u8], kind: u8, id: &[u8; ID], salt: &[u8; SALT]) -> Key {
    hkdf32(ikm, salt, &[b"gcb1/meta", &[kind], id])
}

/// The key of an object, from its header (the salt is read from the header, after the header is checked).
pub fn object_key_of(ikm: &[u8], kind: u8, id: &[u8; ID], header: &[u8]) -> Result<Key> {
    Ok(object_key(ikm, kind, id, &crate::format::parse_header(header, kind)?))
}

fn check_bytes(code_secret: &[u8; 16]) -> [u8; 32] {
    let k = hkdf32(code_secret, b"gcb1", &[b"gcb1/check"]);
    hmac_sha256(&k[..], &[b"gcb1 key check"])
}

/// repo.json's `check`: `HMAC(HKDF(code, "gcb1", "gcb1/check"), "gcb1 key check")`, base64url without padding.
pub fn repo_check(code_secret: &[u8; 16]) -> String {
    crate::b64::encode(&check_bytes(code_secret))
}

/// Whether repo.json's `check` text is this code's, compared in constant time. Informational only: opening `k` is the test.
pub fn repo_check_matches(code_secret: &[u8; 16], check: &str) -> bool {
    crate::b64::decode(check).is_ok_and(|b| same(&b, &check_bytes(code_secret)))
}

/// The keys made from M with a zero salt.
pub struct CloudKeys {
    id_key: Key,
    mac_key: Key,
    stamp_key: Key,
    journal_key: Key,
    shares_key: Key,
}

impl core::fmt::Debug for CloudKeys {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("CloudKeys(hidden)")
    }
}

impl CloudKeys {
    pub fn new(master: &[u8; 32]) -> Self {
        let k = |info: &[u8]| hkdf32(master, &[0u8; 32], &[info]);
        CloudKeys {
            id_key: k(b"gcb1/id"),
            mac_key: k(b"gcb1/mac"),
            stamp_key: k(b"gcb1/stamp"),
            journal_key: k(b"gcb1/journal"),
            shares_key: k(b"gcb1/shares"),
        }
    }

    /// `HMAC(idKey, "gcb1/id" || u16(len) || key || u64(size) || u64(mod))`, the key as UTF-8 with no normalisation.
    pub fn id(&self, source_key: &str, size: u64, modified_ms: i64) -> Result<[u8; ID]> {
        self.id_of_bytes(source_key.as_bytes(), size, modified_ms)
    }

    /// [`CloudKeys::id`] of a source key the host has already encoded: Kotlin's UTF-8 turns a lone surrogate into `?`,
    /// which a Rust `&str` cannot hold, and an id that changed would upload the file twice.
    pub fn id_of_bytes(&self, k: &[u8], size: u64, modified_ms: i64) -> Result<[u8; ID]> {
        let len = u16::try_from(k.len()).map_err(|_| Error::Refused("source key too long"))?;
        Ok(hmac_sha256(&self.id_key[..], &[b"gcb1/id", &len.to_be_bytes(), k, &size.to_be_bytes(), &modified_ms.to_be_bytes()]))
    }

    /// `x-amz-meta-gcb-m`: the first 16 bytes of `HMAC(macKey, "gcb1/m" || id || u64(size) || u64(mod))`, base64url.
    pub fn tag(&self, id: &[u8; ID], size: u64, modified_ms: i64) -> String {
        let t = hmac_sha256(&self.mac_key[..], &[b"gcb1/m", id, &size.to_be_bytes(), &modified_ms.to_be_bytes()]);
        crate::b64::encode(t.first_chunk::<16>().map_or(&[][..], |h| &h[..]))
    }

    /// The stamp of one destination: the first 16 bytes, in hex, of `HMAC(stampKey, "gcb1/stamp" || target id)`.
    pub fn stamp(&self, target_id: &str) -> String {
        self.stamp_of_bytes(target_id.as_bytes())
    }

    /// [`CloudKeys::stamp`] of a target id the host has already encoded (the folder in it is typed text).
    pub fn stamp_of_bytes(&self, target_id: &[u8]) -> String {
        let t = hmac_sha256(&self.stamp_key[..], &[b"gcb1/stamp", target_id]);
        crate::to_hex(t.first_chunk::<16>().map_or(&[][..], |h| &h[..]))
    }

    /// The key that seals the phone's local index journal (never in a bucket).
    pub fn journal_key(&self) -> &[u8; 32] {
        &self.journal_key
    }

    /// The key of the phone's sealed list of share links (never in a bucket).
    pub fn shares_key(&self) -> &[u8; 32] {
        &self.shares_key
    }
}
