//! Kotlin `SegmentCache`: the index segments as this phone saved them (design sections 3.1 and 4). `cloud-library/x/<name>`
//! in `Host.keep` holds each segment's bytes **exactly as the bucket sent them**, still sealed, so a later visit, an offline
//! one included, reads the list without asking for a segment again. A copy is kept only while the bucket still lists its
//! name **with the same size** (`retain`). `cloud-library/list.json` remembers the last listing in the bucket's own order and
//! when it was complete; it and `cloud-library/stamp` hold the destination's stamp: another stamp drops everything at first
//! use, so one key's copies are never read with another's. The names and the JSON are Kotlin's, so a phone that updates keeps
//! its cache. `Store::replace` is atomic, so there is no written-beside file to sweep.

use crate::ports::{Log, Store};
use gcb_core::json::{self, Value};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, PoisonError};

/// The folder of `Host.keep` that holds the saved list.
pub const ROOT: &str = "cloud-library";
const DIR: &str = "cloud-library/x/";
const MANIFEST: &str = "cloud-library/list.json";
const STAMP: &str = "cloud-library/stamp";
const TAG: &str = "SegmentCache";

/// The biggest segment that is read or kept: anything over this is not a segment of ours.
pub const MAX_SEGMENT: u64 = 4 * 1024 * 1024;
/// Nothing new is kept when the phone has less than this free (design section 3.7).
pub const MIN_FREE_BYTES: u64 = 1024 * 1024 * 1024;
/// A list file over this is damage (a bucket of 100,000 items names about 400 segments).
const MAX_MANIFEST: usize = 4 * 1024 * 1024;
const MAX_STAMP: usize = 256;

/// What the last listing of `x/` said (Kotlin `SegmentCache.Manifest`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Manifest {
    /// The segments' names (32 lower-case hex) with their sizes, in the order the bucket listed them.
    pub names: Vec<(String, u64)>,
    pub strays: u32,
    pub saved_at_ms: i64,
    /// The listing was not read to its end.
    pub cut: bool,
    /// Names whose body came bigger than a segment can be although the listing gave that size.
    pub too_big: BTreeMap<String, u64>,
}

/// A segment's name is 32 lower-case hex characters, and nothing else is ever used as a name here.
pub fn valid(name: &str) -> bool {
    name.len() == 32 && name.bytes().all(|c| matches!(c, b'0'..=b'9' | b'a'..=b'f'))
}

pub struct SegmentCache {
    keep: Arc<dyn Store>,
    stamp: String,
    log: Arc<dyn Log>,
    prepared: AtomicBool,
    preparing: Mutex<()>,
}

impl SegmentCache {
    pub fn new(keep: Arc<dyn Store>, stamp: &str, log: Arc<dyn Log>) -> SegmentCache {
        SegmentCache { keep, stamp: stamp.to_owned(), log, prepared: AtomicBool::new(false), preparing: Mutex::new(()) }
    }

    /// The first use drops what another stamp (or a damaged stamp with a damaged list) left.
    fn prepare(&self) {
        if self.prepared.load(Ordering::SeqCst) {
            return;
        }
        let _once = self.preparing.lock().unwrap_or_else(PoisonError::into_inner);
        if self.prepared.load(Ordering::SeqCst) {
            return;
        }
        let listed = self.read_manifest();
        let owner = match &listed {
            Some((stamp, _)) => Some(stamp.clone()),
            None => self.read_stamp(),
        };
        if owner.as_deref() != Some(self.stamp.as_str()) {
            Self::forget(&*self.keep);
            // A failure to record the stamp is not fatal: the next use finds no stamp and starts empty again.
            self.write_stamp();
            self.write_manifest(&Manifest::default());
        } else {
            if self.read_stamp().as_deref() != Some(self.stamp.as_str()) {
                self.write_stamp();
            }
            // A list file that cannot be read under this stamp: the copies stay (the next visit fetches only what is missing).
            if listed.is_none() {
                self.write_manifest(&Manifest::default());
            }
        }
        self.prepared.store(true, Ordering::SeqCst);
        self.log.d(TAG.to_owned(), format!("prepare: {} saved", self.saved_names().len()));
    }

    /// The bytes saved for `name` exactly as fetched, or `None`.
    pub fn read(&self, name: &str) -> Option<Vec<u8>> {
        if !valid(name) {
            return None;
        }
        self.prepare();
        self.keep.read(format!("{DIR}{name}")).ok().flatten().filter(|b| b.len() as u64 <= MAX_SEGMENT)
    }

    /// Whether `name` is saved with exactly `size` bytes (what the bucket's listing says it has).
    pub fn has(&self, name: &str, size: u64) -> bool {
        if !valid(name) {
            return false;
        }
        self.prepare();
        let path = format!("{DIR}{name}");
        self.keep.list(path.clone()).unwrap_or_default().iter().any(|e| e.name == path && e.size == size)
    }

    /// Saves `bytes` as `name`. False when it could not be kept (the phone is low on room, the bytes are over `MAX_SEGMENT`,
    /// the write failed): no failure of a visit, the caller reads it from memory this time.
    pub fn save(&self, name: &str, bytes: &[u8]) -> bool {
        if !valid(name) || bytes.len() as u64 > MAX_SEGMENT {
            return false;
        }
        self.prepare();
        if self.keep.free_bytes() < MIN_FREE_BYTES {
            return false;
        }
        self.keep.replace(format!("{DIR}{name}"), bytes.to_vec()).is_ok()
    }

    /// The names saved now (no order: the order of a merge is the manifest's).
    pub fn saved(&self) -> HashSet<String> {
        self.prepare();
        self.saved_names()
    }

    /// Every saved copy's name and size, from one listing (a visit asks this once, not once a name).
    pub fn saved_sizes(&self) -> HashMap<String, u64> {
        self.prepare();
        self.saved_entries().into_iter().collect()
    }

    fn saved_entries(&self) -> Vec<(String, u64)> {
        let listed = self.keep.list(DIR.to_owned()).unwrap_or_default();
        listed.into_iter().filter_map(|e| e.name.strip_prefix(DIR).filter(|n| valid(n)).map(|n| (n.to_owned(), e.size))).collect()
    }

    fn saved_names(&self) -> HashSet<String> {
        self.saved_entries().into_iter().map(|(n, _)| n).collect()
    }

    /// What the saved copies weigh together.
    pub fn bytes(&self) -> u64 {
        self.prepare();
        self.saved_entries().iter().map(|(_, s)| s).sum()
    }

    /// Keeps only what `listed` (the bucket's **complete** listing of `x/`: name to size) still names with the same size.
    pub fn retain(&self, listed: &HashMap<String, u64>) {
        self.prepare();
        for e in self.keep.list(DIR.to_owned()).unwrap_or_default() {
            let name = e.name.strip_prefix(DIR).unwrap_or_default();
            if !valid(name) || listed.get(name) != Some(&e.size) {
                let _ = self.keep.delete(e.name.clone());
            }
        }
    }

    /// Removes the saved copy of `name`.
    pub fn drop_copy(&self, name: &str) {
        if !valid(name) {
            return;
        }
        self.prepare();
        let _ = self.keep.delete(format!("{DIR}{name}"));
    }

    /// What the last listing said, or `None` when there is none for this destination on this phone.
    pub fn manifest(&self) -> Option<Manifest> {
        self.prepare();
        self.read_manifest().map(|(_, m)| m)
    }

    /// Remembers `manifest` (false when it could not be written).
    pub fn remember(&self, manifest: &Manifest) -> bool {
        self.prepare();
        self.write_manifest(manifest)
    }

    /// "Clear saved copies": every saved segment and the listing go; the next visit reads the list again.
    pub fn clear(&self) {
        let _once = self.preparing.lock().unwrap_or_else(PoisonError::into_inner);
        Self::forget(&*self.keep);
        self.prepared.store(false, Ordering::SeqCst);
    }

    /// Stop using: the saved list goes.
    pub fn forget(keep: &dyn Store) {
        for e in keep.list(format!("{ROOT}/")).unwrap_or_default() {
            let _ = keep.delete(e.name);
        }
    }

    // -------------------------------------------------------------------------------------------------------- list.json

    fn read_manifest(&self) -> Option<(String, Manifest)> {
        let bytes = self.keep.read(MANIFEST.to_owned()).ok().flatten()?;
        if bytes.len() > MAX_MANIFEST {
            return None;
        }
        let o = json::parse_bytes(&bytes).ok()?;
        let pairs = |v: &Value| -> Option<Vec<(String, u64)>> {
            let Value::Arr(a) = v else { return None };
            a.iter()
                .map(|p| match p {
                    Value::Arr(x) => match x.as_slice() {
                        [Value::Str(n), Value::Int(s)] if valid(n) && *s >= 0 => Some((n.clone(), *s as u64)),
                        _ => None,
                    },
                    _ => None,
                })
                .collect()
        };
        let names = pairs(o.get("names")?)?;
        let too_big = match o.get("big") {
            None | Some(Value::Null) => BTreeMap::new(),
            Some(v) => pairs(v)?.into_iter().collect(),
        };
        let Some(Value::Str(stamp)) = o.get("stamp") else { return None };
        let Some(Value::Int(strays)) = o.get("strays") else { return None };
        let Some(Value::Int(at)) = o.get("at") else { return None };
        let cut = matches!(o.get("cut"), Some(Value::Bool(true)));
        Some((stamp.clone(), Manifest { names, strays: u32::try_from(*strays).ok()?, saved_at_ms: *at, cut, too_big }))
    }

    /// Kotlin's field order (Android's `JSONObject` keeps insertion order): v, stamp, at, strays, names, then cut and big.
    fn write_manifest(&self, m: &Manifest) -> bool {
        let pairs = |v: &mut String, list: &mut dyn Iterator<Item = (&String, &u64)>| {
            v.push('[');
            for (i, (n, s)) in list.enumerate() {
                if i > 0 {
                    v.push(',');
                }
                v.push('[');
                json::write_string(v, n);
                v.push_str(&format!(",{s}]"));
            }
            v.push(']');
        };
        let mut o = String::from("{\"v\":1,\"stamp\":");
        json::write_string(&mut o, &self.stamp);
        o.push_str(&format!(",\"at\":{},\"strays\":{},\"names\":", m.saved_at_ms, m.strays));
        pairs(&mut o, &mut m.names.iter().map(|(n, s)| (n, s)));
        if m.cut {
            o.push_str(",\"cut\":true");
        }
        if !m.too_big.is_empty() {
            o.push_str(",\"big\":");
            pairs(&mut o, &mut m.too_big.iter());
        }
        o.push('}');
        self.keep.replace(MANIFEST.to_owned(), o.into_bytes()).is_ok()
    }

    fn read_stamp(&self) -> Option<String> {
        let b = self.keep.read(STAMP.to_owned()).ok().flatten()?;
        if b.len() > MAX_STAMP {
            return None;
        }
        String::from_utf8(b).ok()
    }

    fn write_stamp(&self) -> bool {
        self.keep.replace(STAMP.to_owned(), self.stamp.as_bytes().to_vec()).is_ok()
    }
}

#[cfg(test)]
#[path = "segments_tests.rs"]
mod tests;
