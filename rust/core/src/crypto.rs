//! The primitives, in one place: AES-256-GCM, HMAC-SHA256, HKDF-SHA256, SHA-256, constant-time equality and the OS's
//! random bytes. Everything else calls these.

use crate::{Error, Result};
use aes_gcm::aead::AeadInOut;
use aes_gcm::{Aes256Gcm, KeyInit};
use hkdf::HmacImpl;
use hmac::Hmac;
use sha2::{Digest, Sha256};
use subtle::ConstantTimeEq;
use zeroize::Zeroizing;

/// A 32-byte key, wiped when dropped.
pub type Key = Zeroizing<[u8; 32]>;

/// One AES-256-GCM key. Its schedule is wiped when dropped (the `zeroize` feature of `aes-gcm`).
pub(crate) struct Gcm(Aes256Gcm);

impl Gcm {
    pub(crate) fn new(key: &[u8; 32]) -> Self {
        Gcm(Aes256Gcm::new(key.into()))
    }

    /// Seals `out[at..]` in place and appends its tag.
    pub(crate) fn seal_tail(&self, nonce: &[u8; 12], aad: &[u8], out: &mut Vec<u8>, at: usize) -> Result<()> {
        let buf = out.get_mut(at..).ok_or(Error::Refused("seal"))?;
        let tag = self.0.encrypt_inout_detached(nonce.into(), aad, buf.into()).map_err(|_| Error::Refused("too long to seal"))?;
        out.extend_from_slice(&tag);
        Ok(())
    }

    /// Opens `ciphertext || tag` and appends the plaintext to `out`. On a bad tag nothing is appended.
    pub(crate) fn open_append(&self, nonce: &[u8; 12], aad: &[u8], sealed: &[u8], out: &mut Vec<u8>) -> Result<()> {
        let cut = sealed.len().checked_sub(crate::format::TAG).ok_or(Error::Damaged("a chunk shorter than its tag"))?;
        let (ct, tag) = sealed.split_at(cut);
        let tag: &[u8; crate::format::TAG] = tag.try_into().map_err(|_| Error::Damaged("a chunk shorter than its tag"))?;
        let at = out.len();
        out.extend_from_slice(ct);
        let buf = out.get_mut(at..).ok_or(Error::Tag)?;
        // The tag is checked before anything is decrypted, so a failure leaves ciphertext only.
        if self.0.decrypt_inout_detached(nonce.into(), aad, buf.into(), tag.into()).is_err() {
            out.truncate(at);
            return Err(Error::Tag);
        }
        Ok(())
    }
}

pub(crate) fn hmac_sha256(key: &[u8], parts: &[&[u8]]) -> [u8; 32] {
    let mut mac = <Hmac<Sha256> as HmacImpl>::new_from_slice(key);
    for p in parts {
        HmacImpl::update(&mut mac, p);
    }
    HmacImpl::finalize(mac).into()
}

/// RFC 5869 HKDF-SHA256, 32 bytes out; `info` is the concatenation of its parts.
pub(crate) fn hkdf32(ikm: &[u8], salt: &[u8], info: &[&[u8]]) -> Key {
    let mut out = Zeroizing::new([0u8; 32]);
    // 32 bytes is far below HKDF's limit of 255 blocks, so expanding cannot fail.
    let _ = hkdf::Hkdf::<Sha256>::new(Some(salt), ikm).expand_multi_info(info, &mut out[..]);
    out
}

pub(crate) fn sha256(data: &[u8]) -> [u8; 32] {
    Sha256::digest(data).into()
}

/// Streaming SHA-256.
#[derive(Clone, Default)]
pub(crate) struct Sha(Sha256);

impl Sha {
    pub(crate) fn update(&mut self, data: &[u8]) {
        self.0.update(data);
    }

    pub(crate) fn finish(self) -> [u8; 32] {
        self.0.finalize().into()
    }
}

/// Equal bytes, in time that does not depend on where they differ.
pub(crate) fn same(a: &[u8], b: &[u8]) -> bool {
    a.ct_eq(b).into()
}

/// Fills `buf` from the operating system's random source.
#[cfg(feature = "os-random")]
pub fn random(buf: &mut [u8]) -> Result<()> {
    getrandom::fill(buf).map_err(|_| Error::NoRandom)
}
