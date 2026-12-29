//! Kotlin `CloudIndex` and `IndexRead`: the index of what is in the bucket, written as small sealed segments under `x/`
//! (docs/CLOUD_BACKUP.md section 5). An entry goes into the phone's journal (`cloud-index.journal` in `Host.keep`, one sealed
//! record per entry, appended) only after its object is complete and its length checked; `flush` stores the journal as
//! numbered segments of at most 256 entries and empties it as each is stored. The journal's records are byte compatible with
//! Kotlin's: a 4-byte big-endian length, then `nonce(12) || AES-256-GCM(entry JSON) || tag` under the journal key with the
//! authenticated data `gcb1/journal/<stamp>`.

use crate::bucket::client::S3Client;
use crate::backup::state::{push_json_string, CloudState};
use crate::entry::CloudEntry;
use crate::error::CloudError;
use crate::ports::{PortError, Rng, Store};
use aes_gcm::aead::AeadInOut;
use aes_gcm::{Aes256Gcm, KeyInit};
use gcb_core::format::{ID, KIND_INDEX};
use gcb_core::index::{self, Line};
use gcb_core::keys::{CloudKeys, Key};
use std::collections::{HashMap, HashSet};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

pub const FILE: &str = "cloud-index.journal";
/// Entries in one segment at most.
pub const SEGMENT: usize = 256;
/// A segment is stored after this many files, and at the end of a run.
pub const FLUSH_EVERY: usize = 200;
const MAX_RECORD: usize = 64 * 1024;
const NONCE: usize = 12;

/// The keys of one run: M and the keys made from it, wiped when dropped (Kotlin `CloudKeys`, which keeps M).
pub struct RunKeys {
    pub master: Key,
    pub cloud: CloudKeys,
}

impl RunKeys {
    pub fn new(master: &[u8; 32]) -> RunKeys {
        let mut m = Key::default();
        m.copy_from_slice(master);
        RunKeys { master: m, cloud: CloudKeys::new(master) }
    }
}

/// An index entry and whether it was made again from an object's own metadata block (Kotlin `CloudEntry.rebuilt`, `"rb":true`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Indexed {
    pub entry: CloudEntry,
    pub rebuilt: bool,
}

/// Kotlin `CloudEntry.toJson(withHash)`: the keys in the order Android's `JSONObject` keeps them, strings as it escapes them.
pub fn entry_json(e: &CloudEntry, rebuilt: bool, with_hash: bool) -> String {
    let mut o = String::from("{\"v\":1,\"id\":");
    push_json_string(&mut o, &e.id);
    o.push_str(",\"n\":");
    push_json_string(&mut o, &e.name);
    o.push_str(",\"d\":");
    push_json_string(&mut o, &e.folder);
    o.push_str(",\"m\":");
    push_json_string(&mut o, &e.mime);
    o.push_str(&format!(",\"s\":{},\"mod\":{},\"t\":{},\"w\":{},\"h\":{},\"p\":{}", e.size, e.modified_ms, e.taken_ms, e.width, e.height, e.private_folder));
    if let (true, Some(h)) = (with_hash, &e.sha256) {
        o.push_str(",\"h256\":");
        push_json_string(&mut o, h);
    }
    o.push_str(&format!(",\"th\":{},\"at\":{}", e.thumbnail, e.at_ms));
    if rebuilt {
        o.push_str(",\"rb\":true");
    }
    o.push('}');
    o
}

/// One parsed line as an entry (Kotlin `CloudEntry.fromJson`), or `None` for damage and a newer format's line.
pub fn entry_of_line(line: &str) -> Option<Indexed> {
    match index::parse_line(line) {
        Line::Entry(e) => Some(of_core(*e)),
        _ => None,
    }
}

fn of_core(e: index::Entry) -> Indexed {
    Indexed {
        entry: CloudEntry {
            id: e.id,
            name: e.name,
            folder: e.folder,
            mime: e.mime,
            size: e.size,
            modified_ms: e.modified_ms,
            taken_ms: e.taken_ms,
            width: u32::try_from(e.width).unwrap_or(0),
            height: u32::try_from(e.height).unwrap_or(0),
            private_folder: e.private_folder,
            sha256: e.sha256,
            thumbnail: e.thumbnail,
            at_ms: e.at_ms,
        },
        rebuilt: e.rebuilt,
    }
}

/// Kotlin `CloudEntry.segment`: the header line `{"seg":1,"seq":N,"replaces":[]}`, then one entry per line.
pub fn segment_plain(seq: i32, entries: &[Indexed]) -> Vec<u8> {
    let lines: Vec<String> = entries.iter().map(|i| entry_json(&i.entry, i.rebuilt, true)).collect();
    format!("{{\"seg\":1,\"seq\":{seq},\"replaces\":[]}}\n{}", lines.join("\n")).into_bytes()
}

/// Kotlin `CloudEntry.merge`: one entry per id in the order ids were first seen, the latest full write winning (a rebuilt one
/// only when no full one is there), the hash kept from the latest write that had one.
pub fn merge(all: Vec<Indexed>) -> Vec<Indexed> {
    let mut order: Vec<String> = Vec::new();
    let mut groups: HashMap<String, Vec<Indexed>> = HashMap::new();
    for i in all {
        if !groups.contains_key(&i.entry.id) {
            order.push(i.entry.id.clone());
        }
        groups.entry(i.entry.id.clone()).or_default().push(i);
    }
    order
        .into_iter()
        .filter_map(|id| {
            let same = groups.remove(&id)?;
            let full: Vec<&Indexed> = same.iter().filter(|i| !i.rebuilt).collect();
            let pool: Vec<&Indexed> = if full.is_empty() { same.iter().collect() } else { full };
            // The first of the latest, as Kotlin's maxByOrNull.
            let mut latest = *pool.first()?;
            for i in &pool {
                if i.entry.at_ms > latest.entry.at_ms {
                    latest = i;
                }
            }
            let mut out = latest.clone();
            if out.entry.sha256.is_none() {
                let mut by_time: Vec<&Indexed> = same.iter().collect();
                by_time.sort_by(|a, b| b.entry.at_ms.cmp(&a.entry.at_ms));
                out.entry.sha256 = by_time.iter().find_map(|i| i.entry.sha256.clone());
            }
            Some(out)
        })
        .collect()
}

/// What a segment's name binds: its 16 bytes, then 16 zero bytes.
pub fn segment_id(name: &[u8; 16]) -> [u8; ID] {
    let mut id = [0u8; ID];
    id[..16].copy_from_slice(name);
    id
}

/// `segment_id` of a name in hex (`x/<32 hex>` without `x/`), or `None` when it is not one.
pub fn segment_id_hex(name: &str) -> Option<[u8; ID]> {
    gcb_core::hex_array::<16>(name).ok().map(|n| segment_id(&n))
}

/// What reading the bucket's index found (Kotlin `IndexRead`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct IndexRead {
    pub entries: Vec<Indexed>,
    /// Segments listed.
    pub segments: usize,
    /// Segments that did not open or did not parse.
    pub unreadable: usize,
    /// Numbers from 1 to the highest seen that no segment carries, minus those another segment replaces.
    pub gaps: Vec<u32>,
    pub max_seq: u32,
    pub duplicate_seqs: usize,
    /// Objects under `x/` whose name is not a segment's: counted, never fetched.
    pub strays: usize,
    /// Damaged lines of the segments read, on top of the segments that did not open.
    pub bad_lines: usize,
}

/// Kotlin `Gcm.seal`: `nonce || ciphertext || tag`.
pub(crate) fn gcm_seal(key: &[u8; 32], nonce: &[u8], plain: &[u8], ad: &[u8]) -> Option<Vec<u8>> {
    let nonce: [u8; NONCE] = nonce.try_into().ok()?;
    let mut buf = plain.to_vec();
    let tag = Aes256Gcm::new(key.into()).encrypt_inout_detached((&nonce).into(), ad, buf.as_mut_slice().into()).ok()?;
    Some([&nonce[..], &buf, &tag[..]].concat())
}

/// Kotlin `Gcm.open`; `None` for a wrong key, a changed byte or another `ad`.
pub(crate) fn gcm_open(key: &[u8; 32], sealed: &[u8], ad: &[u8]) -> Option<Vec<u8>> {
    if sealed.len() < NONCE + 16 {
        return None;
    }
    let (nonce, rest) = sealed.split_at(NONCE);
    let (ct, tag) = rest.split_at(rest.len() - 16);
    let nonce: [u8; NONCE] = nonce.try_into().ok()?;
    let tag: [u8; 16] = tag.try_into().ok()?;
    let mut buf = ct.to_vec();
    Aes256Gcm::new(key.into()).decrypt_inout_detached((&nonce).into(), ad, buf.as_mut_slice().into(), (&tag).into()).ok()?;
    Some(buf)
}

#[derive(Default)]
struct Inner {
    pending: Vec<Indexed>,
    loaded: bool,
    known: Option<HashSet<String>>,
    numbers_checked: bool,
}

/// A failure of the phone's own files, as a bucket failure the callers weigh (Kotlin: an `IOException` that is not the bucket's).
pub(crate) fn local(_: PortError) -> CloudError {
    CloudError::BadAnswer("the phone's files")
}

/// The index of one destination: its journal on the phone and its segments in the bucket. Safe from several threads.
pub struct CloudIndex {
    client: Arc<S3Client>,
    keys: Arc<RunKeys>,
    /// `None`: no journal file (a test that needs none).
    keep: Option<Arc<dyn Store>>,
    state: Arc<CloudState>,
    rng: Arc<dyn Rng>,
    ad: Vec<u8>,
    inner: Mutex<Inner>,
}

impl CloudIndex {
    pub fn new(client: Arc<S3Client>, keys: Arc<RunKeys>, keep: Option<Arc<dyn Store>>, state: Arc<CloudState>, rng: Arc<dyn Rng>, stamp: &str) -> CloudIndex {
        CloudIndex { client, keys, keep, state, rng, ad: format!("gcb1/journal/{stamp}").into_bytes(), inner: Mutex::new(Inner::default()) }
    }

    fn lock(&self) -> MutexGuard<'_, Inner> {
        let mut g = self.inner.lock().unwrap_or_else(PoisonError::into_inner);
        if !g.loaded {
            g.loaded = true;
            g.pending = self.load();
        }
        g
    }

    /// Every record that opens, in the order written. A record that does not open is skipped a byte at a time until the next
    /// one that does: a kill in a write leaves a cut record whose length would swallow the ones after it.
    fn load(&self) -> Vec<Indexed> {
        let Some(keep) = &self.keep else { return Vec::new() };
        let Ok(Some(bytes)) = keep.read(FILE.to_owned()) else { return Vec::new() };
        let key = self.keys.cloud.journal_key();
        let mut out = Vec::new();
        let mut at = 0;
        while at + 4 <= bytes.len() {
            at = match self.record_at(&bytes, at, key) {
                Some((end, entry)) => {
                    out.extend(entry);
                    end
                }
                None => at + 1,
            };
        }
        out
    }

    fn record_at(&self, bytes: &[u8], at: usize, key: &[u8; 32]) -> Option<(usize, Option<Indexed>)> {
        let n = u32::from_be_bytes(bytes.get(at..at + 4)?.try_into().ok()?) as usize;
        if !(1..=MAX_RECORD).contains(&n) || at + 4 + n > bytes.len() {
            return None;
        }
        let plain = gcm_open(key, &bytes[at + 4..at + 4 + n], &self.ad)?;
        let entry = std::str::from_utf8(&plain).ok().and_then(entry_of_line);
        Some((at + 4 + n, entry))
    }

    fn record(&self, i: &Indexed) -> Result<Vec<u8>, PortError> {
        let nonce = self.rng.bytes(NONCE as u32)?;
        let blob = gcm_seal(self.keys.cloud.journal_key(), &nonce, entry_json(&i.entry, i.rebuilt, true).as_bytes(), &self.ad).ok_or(PortError::Failed { what: "seal".to_owned() })?;
        Ok([&(blob.len() as u32).to_be_bytes()[..], &blob].concat())
    }

    pub fn pending_count(&self) -> usize {
        self.lock().pending.len()
    }

    /// The entries not yet in a segment of the bucket.
    pub fn pending(&self) -> Vec<Indexed> {
        self.lock().pending.clone()
    }

    /// Puts `entry` in the journal (appended whole).
    pub fn add(&self, entry: Indexed) -> Result<(), PortError> {
        let mut g = self.lock();
        self.add_locked(&mut g, entry)
    }

    fn add_locked(&self, g: &mut Inner, entry: Indexed) -> Result<(), PortError> {
        if let Some(keep) = &self.keep {
            keep.append(FILE.to_owned(), self.record(&entry)?)?;
        }
        // An entry made again from an object's block does not make the file "indexed": its full entry is still wanted.
        if !entry.rebuilt {
            if let Some(k) = g.known.as_mut() {
                k.insert(entry.entry.id.clone());
            }
        }
        g.pending.push(entry);
        Ok(())
    }

    /// The journal as `pending` holds it now, put in place whole (the store's replace is atomic).
    fn rewrite(&self, g: &Inner) -> Result<(), PortError> {
        let Some(keep) = &self.keep else { return Ok(()) };
        let mut out = Vec::new();
        for e in &g.pending {
            out.extend(self.record(e)?);
        }
        keep.replace(FILE.to_owned(), out)
    }

    /// Stores what the journal holds as numbered segments and empties it as each is stored; a failure leaves the rest for the
    /// next time. Answers the segments written.
    pub fn flush(&self) -> Result<u32, CloudError> {
        let mut g = self.lock();
        if g.pending.is_empty() {
            return Ok(0);
        }
        // A folder whose segments were deleted while its key object was kept has no segment to number from: looked at once per index.
        if !g.numbers_checked {
            g.numbers_checked = true;
            if self.state.seq_known() && self.state.next_seq() > 1 && self.client.list("x/")?.is_empty() {
                self.state.restart_sequence().map_err(local)?;
            }
        }
        // A phone that never looked at the bucket's own segments must not number from 1.
        if !self.state.seq_known() {
            let max = self.read()?.max_seq;
            self.state.set_next_seq(i32::try_from(max).unwrap_or(i32::MAX - 1) + 1).map_err(local)?;
        }
        let mut written = 0;
        while !g.pending.is_empty() {
            let take = g.pending.len().min(SEGMENT);
            let seq = self.state.next_seq();
            let name: [u8; 16] = self.rng.bytes(16).map_err(local)?.try_into().map_err(|_| CloudError::BadAnswer("random bytes"))?;
            // The segment's own name goes into its key and authentication: a segment moved to another name does not open.
            let sealed = gcb_core::container::seal(&self.keys.master[..], KIND_INDEX, &segment_id(&name), &segment_plain(seq, &g.pending[..take]), None)?;
            self.client.put(&format!("x/{}", gcb_core::to_hex(&name)), sealed, &[])?;
            // The number is spent only once the segment is stored: a failed upload leaves no gap.
            self.state.set_next_seq(seq + 1).map_err(local)?;
            g.pending.drain(..take);
            self.rewrite(&g).map_err(local)?;
            written += 1;
        }
        Ok(written)
    }

    /// Every segment of the bucket, read and merged, with what is wrong with it. A segment another one replaces is not read
    /// for its entries, and its number is not a gap.
    pub fn read(&self) -> Result<IndexRead, CloudError> {
        let listed = self.client.list("x/")?;
        let (mut segments, mut unreadable, mut strays) = (Vec::new(), 0, 0);
        for o in &listed {
            // A name that is not a segment's is counted and never fetched (it may be as big as anyone made it).
            let Some(id) = segment_id_hex(o.key.strip_prefix("x/").unwrap_or(&o.key)) else {
                strays += 1;
                continue;
            };
            let bytes = match self.client.get(&o.key) {
                Ok(b) => b,
                Err(CloudError::Missing) => {
                    unreadable += 1;
                    continue;
                }
                Err(e) => return Err(e),
            };
            match gcb_core::container::open_small(&self.keys.master[..], KIND_INDEX, &id, &bytes).and_then(|p| index::parse_segment(&p)) {
                Ok(seg) => segments.push(seg),
                Err(_) => unreadable += 1,
            }
        }
        let seqs: Vec<u32> = segments.iter().map(|s| s.seq).collect();
        let replaced: HashSet<u32> = segments.iter().flat_map(|s| s.replaces.iter().copied().filter(move |r| *r != s.seq)).collect();
        let max = seqs.iter().copied().max().unwrap_or(0);
        let gaps = (1..=max).filter(|n| !seqs.contains(n) && !replaced.contains(n)).collect();
        let distinct: HashSet<u32> = seqs.iter().copied().collect();
        let (mut entries, mut bad_lines) = (Vec::new(), 0);
        for s in segments.into_iter().filter(|s| !replaced.contains(&s.seq)) {
            bad_lines += s.damaged;
            entries.extend(s.entries.into_iter().map(of_core));
        }
        Ok(IndexRead { entries: merge(entries), segments: listed.len(), unreadable, gaps, max_seq: max, duplicate_seqs: seqs.len() - distinct.len(), strays, bad_lines })
    }

    /// The ids a reader of the bucket already found: `ensure_indexed` need not read the segments again.
    pub fn seed(&self, ids: impl IntoIterator<Item = String>) {
        let mut g = self.lock();
        let mut set = g.known.take().unwrap_or_default();
        set.extend(ids);
        set.extend(g.pending.iter().filter(|i| !i.rebuilt).map(|i| i.entry.id.clone()));
        g.known = Some(set);
    }

    /// Adds `entry` unless the bucket's index (or this run's journal) has its id already. Reads the segments once.
    pub fn ensure_indexed(&self, entry: Indexed) -> Result<(), CloudError> {
        let mut g = self.lock();
        if g.known.is_none() {
            let mut set: HashSet<String> = self.read()?.entries.into_iter().filter(|i| !i.rebuilt).map(|i| i.entry.id).collect();
            set.extend(g.pending.iter().filter(|i| !i.rebuilt).map(|i| i.entry.id.clone()));
            g.known = Some(set);
        }
        if g.known.as_ref().is_some_and(|k| k.contains(&entry.entry.id)) {
            return Ok(());
        }
        self.add_locked(&mut g, entry).map_err(local)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry(id: char, at: i64, sha: Option<&str>) -> CloudEntry {
        CloudEntry {
            id: id.to_string().repeat(64),
            name: "IMG/1.jpg".to_owned(),
            folder: "DCIM/Camera".to_owned(),
            mime: "image/jpeg".to_owned(),
            size: 10,
            modified_ms: 5,
            taken_ms: 4,
            width: 3,
            height: 2,
            private_folder: false,
            sha256: sha.map(str::to_owned),
            thumbnail: true,
            at_ms: at,
        }
    }

    #[test]
    fn entry_json_is_kotlins_to_json() {
        let e = entry('a', 9, Some(&"b".repeat(64)));
        let want = format!(
            r#"{{"v":1,"id":"{}","n":"IMG\/1.jpg","d":"DCIM\/Camera","m":"image\/jpeg","s":10,"mod":5,"t":4,"w":3,"h":2,"p":false,"h256":"{}","th":true,"at":9}}"#,
            "a".repeat(64),
            "b".repeat(64)
        );
        assert_eq!(entry_json(&e, false, true), want);
        assert!(entry_json(&e, true, false).ends_with(r#""th":true,"at":9,"rb":true}"#));
        assert!(!entry_json(&e, false, false).contains("h256"));
        assert_eq!(entry_of_line(&want), Some(Indexed { entry: e, rebuilt: false }));
    }

    #[test]
    fn merge_keeps_the_latest_full_write_and_any_hash() {
        let a1 = Indexed { entry: entry('a', 1, Some(&"c".repeat(64))), rebuilt: false };
        let a2 = Indexed { entry: entry('a', 2, None), rebuilt: false };
        let a3 = Indexed { entry: entry('a', 9, None), rebuilt: true };
        let b = Indexed { entry: entry('b', 1, None), rebuilt: true };
        let m = merge(vec![a1, b.clone(), a3, a2]);
        assert_eq!(m.len(), 2);
        assert_eq!((m[0].entry.at_ms, m[0].rebuilt, m[0].entry.sha256.clone()), (2, false, Some("c".repeat(64))));
        assert_eq!(m[1], b);
    }

    #[test]
    fn records_open_as_kotlin_gcm() {
        let key = [7u8; 32];
        let sealed = gcm_seal(&key, &[1u8; 12], b"hello", b"gcb1/journal/s").unwrap();
        assert_eq!(sealed.len(), 12 + 5 + 16);
        assert_eq!(&sealed[..12], &[1u8; 12]);
        assert_eq!(gcm_open(&key, &sealed, b"gcb1/journal/s").unwrap(), b"hello");
        assert!(gcm_open(&key, &sealed, b"gcb1/journal/t").is_none());
    }

    #[test]
    fn segment_names_are_16_bytes_of_hex() {
        assert!(segment_id_hex(&"0a".repeat(16)).is_some());
        assert!(segment_id_hex(&"0A".repeat(16)).is_none());
        assert!(segment_id_hex(&"0a".repeat(32)).is_none());
        assert_eq!(&segment_id(&[9; 16])[16..], &[0u8; 16]);
    }

    #[test]
    fn a_segment_is_a_header_and_one_line_per_entry() {
        let e = Indexed { entry: entry('a', 1, None), rebuilt: false };
        let plain = segment_plain(3, std::slice::from_ref(&e));
        let seg = index::parse_segment(&plain).unwrap();
        assert_eq!((seg.seq, seg.replaces.len(), seg.damaged), (3, 0, 0));
        assert_eq!(of_core(seg.entries[0].clone()), e);
        assert!(plain.starts_with(b"{\"seg\":1,\"seq\":3,\"replaces\":[]}\n{"));
    }
}
