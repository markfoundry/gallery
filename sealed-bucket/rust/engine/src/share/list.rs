//! Kotlin `ShareList` and `ShareRecord` (docs/WEB_SHARING.md section 7): the phone's list of the links it made, in `Host.keep` as
//! `cloud-shares.json`, one file sealed with the list's own key (`CloudKeys::shares_key`, `HKDF(M, 32 zero bytes, "gcb1/shares")`)
//! and the destination's stamp in the authenticated data, so another repository's or place's list is not read as this one's. It
//! is put in place whole (`Store::replace`), so a kill leaves the old list or the new one. Per link it keeps what `ShareRecord`
//! holds, never a file name. A file that is there and does not open is **never written over**: `unreadable` says so, `all` is
//! empty, `live_count` is not known, `add` refuses, and only `start_over` (the owner's choice) removes it.

use crate::ports::{PortError, Rng, Store};
use crate::share::link::{ShareId, key_of, tier_number, tier_of};
use crate::share::org_json::{self, Obj};
use gcb_core::json::{self, Value};
use gcb_core::share::Tier;
use std::sync::{Arc, Mutex, PoisonError};
use zeroize::Zeroizing;

/// The file's name in the kept folder.
pub const FILE: &str = "cloud-shares.json";

/// Where a link stands now.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ShareState {
    Live,
    /// Its end has passed on the phone's clock.
    Ended,
    /// Tier 2, by the owner.
    Cancelled,
}

/// A record the list would not keep (a caller's mistake).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct NotARecord;

/// One link as the phone keeps it: the whole link text (Copy gives back exactly the link that was made), its id, `S`, tier,
/// the service's host (tier 2 only), when it was made and ends (0: never), how many photos and videos it holds, and whether it
/// was cancelled. Never a file name. `Debug` says nothing of it.
#[derive(Clone, PartialEq, Eq)]
pub struct ShareRecord {
    pub id: ShareId,
    s: Zeroizing<[u8; 32]>,
    pub tier: Tier,
    pub created_ms: i64,
    pub end_ms: i64,
    pub photos: u32,
    pub videos: u32,
    /// The link text: it holds `S`.
    pub link: Zeroizing<String>,
    pub service_host: Option<String>,
    pub cancelled: bool,
}

impl core::fmt::Debug for ShareRecord {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "ShareRecord(tier {}, hidden)", tier_number(self.tier))
    }
}

impl ShareRecord {
    #[allow(clippy::too_many_arguments)]
    pub fn new(id: ShareId, s: &[u8; 32], tier: Tier, created_ms: i64, end_ms: i64, photos: u32, videos: u32, link: &str, service_host: Option<&str>, cancelled: bool) -> Result<ShareRecord, NotARecord> {
        if end_ms < 0 || service_host.is_some() != (tier == Tier::Service) {
            return Err(NotARecord);
        }
        Ok(ShareRecord { id, s: Zeroizing::new(*s), tier, created_ms, end_ms, photos, videos, link: Zeroizing::new(link.to_owned()), service_host: service_host.map(str::to_owned), cancelled })
    }

    pub fn s(&self) -> &[u8; 32] {
        &self.s
    }

    pub fn state(&self, now_ms: i64) -> ShareState {
        if self.cancelled {
            ShareState::Cancelled
        } else if self.end_ms != 0 && now_ms >= self.end_ms {
            ShareState::Ended
        } else {
            ShareState::Live
        }
    }

    /// The record as written, wiped when it goes; sized once (escaping at most doubles a field, `\u00xx` aside) so a growing
    /// buffer leaves no copy of the key.
    fn json(&self) -> Zeroizing<String> {
        let s = Zeroizing::new(gcb_core::b64::encode(&self.s[..]));
        let host = self.service_host.as_deref().unwrap_or("");
        let mut o = Obj::with_capacity(256 + 2 * s.len() + 6 * (self.link.len() + host.len()))
            .str("id", self.id.hex())
            .str("s", &s)
            .int("tier", tier_number(self.tier))
            .int("c", self.created_ms)
            .int("e", self.end_ms)
            .int("photos", i64::from(self.photos))
            .int("videos", i64::from(self.videos))
            .str("link", &self.link)
            .bool("cancelled", self.cancelled);
        if let Some(h) = &self.service_host {
            o = o.str("host", h);
        }
        Zeroizing::new(o.end())
    }

    /// One link of an opened list, or `None` when a field is missing or of another type (never coerced).
    fn of(r: &Value) -> Option<ShareRecord> {
        let text = |k: &str| match r.get(k) {
            Some(Value::Str(s)) => Some(s.as_str()),
            _ => None,
        };
        let whole = |k: &str| match r.get(k) {
            Some(Value::Int(n)) => Some(*n),
            _ => None,
        };
        // An `Int` of org.json: a number that fits 32 bits.
        let small = |k: &str| whole(k).filter(|n| i32::try_from(*n).is_ok());
        let count = |k: &str| small(k).and_then(|n| u32::try_from(n).ok());
        let s = key_of(text("s")?)?;
        let host = text("host");
        let cancelled = match r.get("cancelled") {
            Some(Value::Bool(b)) => *b,
            _ => return None,
        };
        let tier = tier_of(small("tier")?)?;
        ShareRecord::new(ShareId::parse(text("id")?)?, &s, tier, whole("c")?, whole("e")?, count("photos")?, count("videos")?, text("link")?, host, cancelled).ok()
    }
}

/// How the list's file is sealed and opened (Kotlin `Gcm`: a 12-byte nonce, the ciphertext, a 16-byte tag; AES-256-GCM with the
/// authenticated data): `Gcm` ships, the tests may use `share::fakes::HashSeal`.
pub trait ListSeal: Send + Sync {
    /// `None` when it could not be sealed: the list is then not written at all, never in clear.
    fn seal(&self, key: &[u8; 32], nonce: &[u8; 12], plain: &[u8], ad: &[u8]) -> Option<Vec<u8>>;
    /// `None` for a wrong key, a changed byte or the wrong `ad`.
    fn open(&self, key: &[u8; 32], sealed: &[u8], ad: &[u8]) -> Option<Zeroizing<Vec<u8>>>;
}

/// The list's seal as Kotlin's `Gcm` makes it: AES-256-GCM, a 12-byte nonce from the caller's `Rng`, then the ciphertext and its
/// 16-byte tag.
pub struct Gcm;

impl ListSeal for Gcm {
    fn seal(&self, key: &[u8; 32], nonce: &[u8; 12], plain: &[u8], ad: &[u8]) -> Option<Vec<u8>> {
        use aes_gcm::aead::AeadInOut;
        use aes_gcm::{Aes256Gcm, KeyInit};
        // The buffer holds the plaintext until it is encrypted in place: wiped when the seal fails.
        let mut out = Zeroizing::new(nonce.to_vec());
        out.extend_from_slice(plain);
        // A plaintext past GCM's 64 GiB limit is the only failure (the list is far below it): nothing is written then.
        let tag = Aes256Gcm::new(key.into()).encrypt_inout_detached(nonce.into(), ad, (&mut out[12..]).into()).ok()?;
        out.extend_from_slice(&tag);
        Some(std::mem::take(&mut *out))
    }

    fn open(&self, key: &[u8; 32], sealed: &[u8], ad: &[u8]) -> Option<Zeroizing<Vec<u8>>> {
        use aes_gcm::aead::AeadInOut;
        use aes_gcm::{Aes256Gcm, KeyInit};
        if sealed.len() < 28 {
            return None;
        }
        let (nonce, rest) = sealed.split_at(12);
        let (ct, tag) = rest.split_at(rest.len() - 16);
        let nonce: &[u8; 12] = nonce.try_into().ok()?;
        let tag: &[u8; 16] = tag.try_into().ok()?;
        let mut plain = Zeroizing::new(ct.to_vec());
        Aes256Gcm::new(key.into()).decrypt_inout_detached(nonce.into(), ad, plain.as_mut_slice().into(), tag.into()).ok()?;
        Some(plain)
    }
}

/// Why the list did not change.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ListError {
    /// The file there cannot be read: it is kept as it is (Kotlin `ShareListUnreadable`).
    Unreadable,
    /// That link is in the list already (a caller's mistake).
    Duplicate,
    /// The kept folder could not be read or written.
    Port(PortError),
    /// The list could not be sealed: nothing was written (never the list in clear).
    NotSealed,
}

struct Loaded {
    records: Vec<ShareRecord>,
    damaged: bool,
}

/// One instance a file: the list is read once and kept, under this instance's lock.
pub struct ShareList {
    keep: Arc<dyn Store>,
    seal: Arc<dyn ListSeal>,
    rng: Arc<dyn Rng>,
    key: Zeroizing<[u8; 32]>,
    ad: Vec<u8>,
    loaded: Mutex<Option<Loaded>>,
}

impl ShareList {
    /// The list of the destination `stamp`, sealed with `keys.shares_key()`.
    pub fn new(keep: Arc<dyn Store>, keys: &gcb_core::keys::CloudKeys, stamp: &str, seal: Arc<dyn ListSeal>, rng: Arc<dyn Rng>) -> ShareList {
        ShareList { keep, seal, rng, key: Zeroizing::new(*keys.shares_key()), ad: format!("gcb1/shares/{stamp}").into_bytes(), loaded: Mutex::new(None) }
    }

    fn with<T>(&self, f: impl FnOnce(&mut Loaded) -> Result<T, ListError>) -> Result<T, ListError> {
        let mut guard = self.loaded.lock().unwrap_or_else(PoisonError::into_inner);
        if guard.is_none() {
            *guard = Some(self.read()?);
        }
        match guard.as_mut() {
            Some(l) => f(l),
            None => Err(ListError::Port(PortError::Gone)),
        }
    }

    fn read(&self) -> Result<Loaded, ListError> {
        let Some(sealed) = self.keep.read(FILE.to_owned()).map_err(ListError::Port)? else {
            return Ok(Loaded { records: Vec::new(), damaged: false });
        };
        let records = self.seal.open(&self.key, &sealed, &self.ad).and_then(|plain| parse(&plain));
        Ok(match records {
            Some(records) => Loaded { records, damaged: false },
            None => Loaded { records: Vec::new(), damaged: true },
        })
    }

    fn save(&self, loaded: &mut Loaded, records: Vec<ShareRecord>) -> Result<(), ListError> {
        let plain = json(&records);
        let nonce: [u8; 12] = self.rng.bytes(12).map_err(ListError::Port)?.try_into().map_err(|_| ListError::Port(PortError::Failed { what: "random".to_owned() }))?;
        let sealed = self.seal.seal(&self.key, &nonce, plain.as_bytes(), &self.ad).ok_or(ListError::NotSealed)?;
        self.keep.replace(FILE.to_owned(), sealed).map_err(ListError::Port)?;
        *loaded = Loaded { records, damaged: false };
        Ok(())
    }

    /// The file is there and does not open: what it held cannot be shown, and nothing is added to it until `start_over`.
    pub fn unreadable(&self) -> Result<bool, ListError> {
        self.with(|l| Ok(l.damaged))
    }

    /// Every link listed (none when the file there does not open: `unreadable` says so). `Err` when the kept folder could
    /// not be read: what it holds is not known, so the screen says so and nothing is written over it (Kotlin throws).
    pub fn all(&self) -> Result<Vec<ShareRecord>, ListError> {
        self.with(|l| Ok(l.records.clone()))
    }

    /// Links that still work at `now_ms`: what "Stop using this bucket" counts first. `None` when the list cannot be read
    /// (not known, never 0).
    pub fn live_count(&self, now_ms: i64) -> Option<u32> {
        self.with(|l| Ok((!l.damaged).then(|| l.records.iter().filter(|r| r.state(now_ms) == ShareState::Live).count() as u32))).ok().flatten()
    }

    /// Adds `record`; `Unreadable` when the file there cannot be read, which is kept as it is.
    pub fn add(&self, record: ShareRecord) -> Result<(), ListError> {
        self.with(|l| {
            if l.damaged {
                return Err(ListError::Unreadable);
            }
            if l.records.iter().any(|r| r.id == record.id) {
                return Err(ListError::Duplicate);
            }
            let mut next = l.records.clone();
            next.push(record);
            self.save(l, next)
        })
    }

    /// Removes the file, read or not (the owner chose a new list): its links are no longer listed and keep working until they end.
    pub fn start_over(&self) -> Result<(), ListError> {
        self.keep.delete(FILE.to_owned()).map_err(ListError::Port)?;
        *self.loaded.lock().unwrap_or_else(PoisonError::into_inner) = Some(Loaded { records: Vec::new(), damaged: false });
        Ok(())
    }

    /// The owner cancelled `id` (tier 2): it stays in the list as cancelled. False when it is not there or is a tier 1 link.
    pub fn mark_cancelled(&self, id: &ShareId) -> Result<bool, ListError> {
        self.with(|l| {
            let Some(at) = l.records.iter().position(|r| &r.id == id && r.tier == Tier::Service) else { return Ok(false) };
            let mut next = l.records.clone();
            if let Some(r) = next.get_mut(at) {
                r.cancelled = true;
            }
            self.save(l, next).map(|()| true)
        })
    }

    pub fn remove(&self, id: &ShareId) -> Result<bool, ListError> {
        self.with(|l| {
            if !l.records.iter().any(|r| &r.id == id) {
                return Ok(false);
            }
            let next = l.records.iter().filter(|r| &r.id != id).cloned().collect();
            self.save(l, next).map(|()| true)
        })
    }
}

/// The plaintext of a list, as Android's `org.json` writes it; every copy of it is wiped when it goes.
pub fn json(records: &[ShareRecord]) -> Zeroizing<String> {
    let each: Vec<Zeroizing<String>> = records.iter().map(ShareRecord::json).collect();
    let links = Zeroizing::new(org_json::array(&each));
    Zeroizing::new(Obj::with_capacity(links.len() + 32).int("v", 1).raw("links", &links).end())
}

/// The records of an opened list, or `None` when it is not one this version writes (it was authenticated, so that is another
/// version's or a bug).
pub fn parse(plain: &[u8]) -> Option<Vec<ShareRecord>> {
    let o = org_json::Wiped(json::parse_bytes(plain).ok()?);
    if o.get("v") != Some(&Value::Int(1)) {
        return None;
    }
    let Some(Value::Arr(links)) = o.get("links") else { return None };
    links.iter().map(|r| if matches!(r, Value::Obj(_)) { ShareRecord::of(r) } else { None }).collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn hex(b: &[u8]) -> String {
        gcb_core::to_hex(b)
    }

    #[test]
    fn gcm_matches_kotlins_fixed_vector_from_webcrypto() {
        let k: [u8; 32] = core::array::from_fn(|i| i as u8);
        let nonce: [u8; 12] = core::array::from_fn(|i| 0xa0 + i as u8);
        let sealed = Gcm.seal(&k, &nonce, b"sealed bucket", b"gcb1/test").unwrap();
        assert_eq!(hex(&sealed), "a0a1a2a3a4a5a6a7a8a9aaab957d1d4120af22dd1706ecb673d64fc43df573b7cf4741dc06b9c17c72");
        assert_eq!(Gcm.open(&k, &sealed, b"gcb1/test").unwrap().as_slice(), b"sealed bucket");
    }

    #[test]
    fn gcm_refuses_another_key_a_changed_byte_other_data_and_a_short_blob() {
        let k = [7u8; 32];
        let sealed = Gcm.seal(&k, &[1; 12], b"data", b"ad").unwrap();
        assert!(Gcm.open(&[8; 32], &sealed, b"ad").is_none());
        assert!(Gcm.open(&k, &sealed, b"other").is_none());
        let mut changed = sealed.clone();
        changed[13] ^= 1;
        assert!(Gcm.open(&k, &changed, b"ad").is_none());
        assert!(Gcm.open(&k, &sealed[..27], b"ad").is_none());
    }
}
