//! `Keys`: M and the keys made from it, held in Rust. The id, tag and stamp keys never leave; the journal and shares keys
//! leave as copies because the phone's own files are still sealed on the platform.

use crate::sealer::Sealer;
use crate::{FfiError, count_of, header_of, id_of, refused};
use gcb_core::container;
use gcb_core::format::{KIND_ORIGINAL, ID};
use gcb_core::keys::{self, CloudKeys, Key};
use std::sync::{Arc, RwLock};

struct Held {
    master: Key,
    keys: CloudKeys,
}

/// M and its keys. Readers run side by side (parallel uploads); [`Keys::wipe`] or dropping the object wipes them all, and a
/// wiped `Keys` refuses every call.
#[cfg_attr(feature = "uniffi", derive(uniffi::Object))]
pub struct Keys(RwLock<Option<Held>>);

impl core::fmt::Debug for Keys {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("Keys(hidden)")
    }
}

/// A share item's `K_o` and, with a thumbnail, `K_t`. Copies: the caller wipes them.
#[derive(Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct ItemKeys {
    pub original: Vec<u8>,
    pub thumb: Option<Vec<u8>>,
}

impl core::fmt::Debug for ItemKeys {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("ItemKeys(hidden)")
    }
}

impl Keys {
    fn with<T>(&self, f: impl FnOnce(&Held) -> Result<T, FfiError>) -> Result<T, FfiError> {
        let guard = self.0.read().map_err(|_| refused("the keys failed"))?;
        f(guard.as_ref().ok_or_else(|| refused("the keys were wiped"))?)
    }
}

#[cfg_attr(feature = "uniffi", uniffi::export)]
impl Keys {
    /// From M, 32 bytes (the argument's transit copy is wiped here).
    #[cfg_attr(feature = "uniffi", uniffi::constructor)]
    pub fn new(master: Vec<u8>) -> Result<Arc<Self>, FfiError> {
        let master = crate::key_of(&zeroize::Zeroizing::new(master))?;
        let keys = CloudKeys::new(&master);
        Ok(Arc::new(Keys(RwLock::new(Some(Held { master, keys })))))
    }

    /// A file's id from its source key as the UTF-8 the host encoded, its size and its modified time. `size` is read as the
    /// unsigned 64 bits Kotlin writes for a `Long`.
    pub fn id(&self, source_key: Vec<u8>, size: i64, modified_ms: i64) -> Result<Vec<u8>, FfiError> {
        self.with(|h| Ok(h.keys.id_of_bytes(&source_key, size as u64, modified_ms)?.to_vec()))
    }

    /// `x-amz-meta-gcb-m` for an id, a size and a modified time.
    pub fn tag(&self, id: Vec<u8>, size: i64, modified_ms: i64) -> Result<String, FfiError> {
        let id = id_of(&id)?;
        self.with(|h| Ok(h.keys.tag(&id, size as u64, modified_ms)))
    }

    /// The stamp of one destination, from its target id as the UTF-8 the host encoded.
    pub fn stamp(&self, target_id: Vec<u8>) -> Result<String, FfiError> {
        self.with(|h| Ok(h.keys.stamp_of_bytes(&target_id)))
    }

    /// A copy of the journal key: the caller wipes it.
    pub fn journal_key(&self) -> Result<Vec<u8>, FfiError> {
        self.with(|h| Ok(h.keys.journal_key().to_vec()))
    }

    /// A copy of the key of the phone's list of share links: the caller wipes it.
    pub fn shares_key(&self) -> Result<Vec<u8>, FfiError> {
        self.with(|h| Ok(h.keys.shares_key().to_vec()))
    }

    /// A copy of one object's key, the salt read from its checked 24-byte header: the caller wipes it.
    pub fn object_key(&self, kind: u8, id: Vec<u8>, header: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let id = id_of(&id)?;
        self.with(|h| Ok(keys::object_key_of(&h.master[..], kind, &id, &header)?.to_vec()))
    }

    /// The JSON of an original's metadata block, from its first 2,088 bytes.
    pub fn open_meta(&self, id: Vec<u8>, head_and_meta: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let id = id_of(&id)?;
        self.with(|h| Ok(container::open_meta(&h.master[..], &id, &head_and_meta)?))
    }

    /// Chunk `index` of an object of `plain` content bytes, its key made here (it never crosses).
    pub fn open_chunk(&self, kind: u8, id: Vec<u8>, header: Vec<u8>, plain: i64, index: i64, sealed: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let (id, header) = (id_of(&id)?, header_of(&header)?);
        let (plain, index) = (count_of(plain)?, count_of(index)?);
        self.with(|h| {
            let key = keys::object_key_of(&h.master[..], kind, &id, &header)?;
            Ok(container::open_chunk(&key, kind, &header, &id, plain, index, &sealed)?)
        })
    }

    /// A share item's keys from the headers of `o/<id>` and `t/<id>`.
    pub fn item_keys(&self, id: Vec<u8>, original_header: Vec<u8>, thumb_header: Option<Vec<u8>>) -> Result<ItemKeys, FfiError> {
        let id = id_of(&id)?;
        self.with(|h| {
            let (ko, kt) = gcb_core::share::item_keys(&h.master, &id, &original_header, thumb_header.as_deref())?;
            Ok(ItemKeys { original: ko.to_vec(), thumb: kt.map(|k| k.to_vec()) })
        })
    }

    /// A whole small object (kinds 2 to 6) sealed under M with a fresh salt. An original goes through [`Keys::sealer`].
    pub fn seal(&self, kind: u8, id: Vec<u8>, plain: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let id = small(kind, &id)?;
        self.with(|h| Ok(container::seal(&h.master[..], kind, &id, &plain, None)?))
    }

    /// A whole small object (kinds 2 to 6) opened under M. An original is opened a chunk at a time ([`Keys::open_chunk`]).
    pub fn open(&self, kind: u8, id: Vec<u8>, sealed: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let id = small(kind, &id)?;
        self.with(|h| Ok(container::open_small(&h.master[..], kind, &id, &sealed)?))
    }

    /// A streamed seal under M (an original with its metadata line, or any kind): see [`Sealer`].
    pub fn sealer(&self, kind: u8, id: Vec<u8>, meta_json: Option<Vec<u8>>, expected: Option<i64>) -> Result<Arc<Sealer>, FfiError> {
        self.with(|h| Sealer::make(&h.master[..], kind, &id, meta_json.as_deref(), expected).map(Arc::new))
    }

    /// Wipes M and every key made from it; every later call is refused.
    pub fn wipe(&self) {
        // A poisoned lock still holds the keys: take them out and drop (wipe) them all the same.
        let mut guard = self.0.write().unwrap_or_else(std::sync::PoisonError::into_inner);
        guard.take();
    }
}

fn small(kind: u8, id: &[u8]) -> Result<[u8; ID], FfiError> {
    if kind == KIND_ORIGINAL {
        return Err(refused("an original crosses a chunk at a time"));
    }
    id_of(id)
}
