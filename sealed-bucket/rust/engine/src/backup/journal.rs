//! Kotlin `CloudIndex` and `IndexRead`: the index of what is in the bucket, written as small sealed segments under `x/`
//! (docs/CLOUD_BACKUP.md section 5). An entry goes into the phone's journal (`cloud-index.journal` in `Host.keep`, one sealed
//! record per entry, appended) only after its object is complete and its length checked; `flush` stores the journal as
//! numbered segments of at most 256 entries and empties it as each is stored. The journal's records are byte compatible with
//! Kotlin's: a 4-byte big-endian length, then `nonce(12) || AES-256-GCM(entry JSON) || tag` under the journal key with the
//! authenticated data `gcb1/journal/<stamp>`.

use crate::bucket::client::S3Client;
use crate::backup::state::CloudState;
use crate::entry::{self, CloudEntry};
use crate::error::CloudError;
use crate::index_view::{self, Deleted, IndexView};
use crate::ports::{PortError, Rng, Store};
use aes_gcm::aead::AeadInOut;
use aes_gcm::{Aes256Gcm, KeyInit};
use gcb_core::format::{ID, KIND_INDEX};
use gcb_core::keys::{CloudKeys, Key};
use std::collections::HashSet;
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
    pub entries: Vec<CloudEntry>,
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
    /// The ids deleted from the backup (a tombstone later than every entry of the id): not in `entries`, never a loss when
    /// their object is gone, never adopted again from an object left in the bucket.
    pub deleted: Vec<Deleted>,
    /// Lines of a later format or of a kind this reader does not know: skipped and counted.
    pub newer: usize,
    /// The damaged `del` lines among `bad_lines`: deletions that could not be read, so they delete nothing.
    pub damaged_tombstones: usize,
    /// A line whose `v` is an integer of 2 or more was read.
    pub raises_marker: bool,
    /// The bytes of the segments this read fetched.
    pub bytes: u64,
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
    pending: Vec<CloudEntry>,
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
    fn load(&self) -> Vec<CloudEntry> {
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

    fn record_at(&self, bytes: &[u8], at: usize, key: &[u8; 32]) -> Option<(usize, Option<CloudEntry>)> {
        let n = u32::from_be_bytes(bytes.get(at..at + 4)?.try_into().ok()?) as usize;
        if !(1..=MAX_RECORD).contains(&n) || at + 4 + n > bytes.len() {
            return None;
        }
        let plain = gcm_open(key, &bytes[at + 4..at + 4 + n], &self.ad)?;
        let entry = std::str::from_utf8(&plain).ok().and_then(CloudEntry::from_json);
        Some((at + 4 + n, entry))
    }

    fn record(&self, i: &CloudEntry) -> Result<Vec<u8>, PortError> {
        let nonce = self.rng.bytes(NONCE as u32)?;
        let blob = gcm_seal(self.keys.cloud.journal_key(), &nonce, &i.to_line(), &self.ad).ok_or(PortError::Failed { what: "seal".to_owned() })?;
        Ok([&(blob.len() as u32).to_be_bytes()[..], &blob].concat())
    }

    pub fn pending_count(&self) -> usize {
        self.lock().pending.len()
    }

    /// The entries not yet in a segment of the bucket.
    pub fn pending(&self) -> Vec<CloudEntry> {
        self.lock().pending.clone()
    }

    /// Puts `entry` in the journal (appended whole).
    pub fn add(&self, entry: CloudEntry) -> Result<(), PortError> {
        let mut g = self.lock();
        self.add_locked(&mut g, entry)
    }

    fn add_locked(&self, g: &mut Inner, entry: CloudEntry) -> Result<(), PortError> {
        if let Some(keep) = &self.keep {
            keep.append(FILE.to_owned(), self.record(&entry)?)?;
        }
        // An entry made again from an object's block does not make the file "indexed": its full entry is still wanted.
        if !entry.rebuilt {
            if let Some(k) = g.known.as_mut() {
                k.insert(entry.id.clone());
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
            if self.state.seq_known() && self.state.next_seq() > 1 && self.client.list_page("x/", 1, None)?.keys.is_empty() {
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
            let sealed = gcb_core::container::seal(&self.keys.master[..], KIND_INDEX, &segment_id(&name), &entry::segment(u32::try_from(seq).unwrap_or(1), &g.pending[..take], &[]), None)?;
            self.client.put(&format!("x/{}", gcb_core::to_hex(&name)), sealed, &[])?;
            // The number is spent only once the segment is stored: a failed upload leaves no gap.
            self.state.set_next_seq(seq + 1).map_err(local)?;
            g.pending.drain(..take);
            self.rewrite(&g).map_err(local)?;
            written += 1;
        }
        Ok(written)
    }

    /// Every segment of the bucket, read by the format 2 rules ([`read_index`]).
    pub fn read(&self) -> Result<IndexRead, CloudError> {
        read_index(&self.client, &self.keys.master)
    }

    /// The ids a reader of the bucket already found: `ensure_indexed` need not read the segments again.
    pub fn seed(&self, ids: impl IntoIterator<Item = String>) {
        let mut g = self.lock();
        let mut set = g.known.take().unwrap_or_default();
        set.extend(ids);
        set.extend(g.pending.iter().filter(|i| !i.rebuilt).map(|i| i.id.clone()));
        g.known = Some(set);
    }

    /// Adds `entry` unless the bucket's index (or this run's journal) has its id already. Reads the segments once.
    pub fn ensure_indexed(&self, entry: CloudEntry) -> Result<(), CloudError> {
        let mut g = self.lock();
        if g.known.is_none() {
            let mut set: HashSet<String> = self.read()?.entries.into_iter().filter(|i| !i.rebuilt).map(|i| i.id).collect();
            set.extend(g.pending.iter().filter(|i| !i.rebuilt).map(|i| i.id.clone()));
            g.known = Some(set);
        }
        if g.known.as_ref().is_some_and(|k| k.contains(&entry.id)) {
            return Ok(());
        }
        self.add_locked(&mut g, entry).map_err(local)
    }
}

/// Kotlin `CloudIndex.read`: every segment of the bucket read by the format 2 rules ([`IndexView`]), the merged entries of
/// the live ids, the ids a tombstone decides, and what is wrong. No line is skipped without being counted. A segment
/// another one replaces is not read for its lines, and its number is not a gap.
pub fn read_index(client: &S3Client, master: &[u8; 32]) -> Result<IndexRead, CloudError> {
    let listed = client.list("x/")?;
    let (mut segments, mut unreadable, mut strays, mut fetched) = (Vec::new(), 0, 0, 0u64);
    for o in &listed {
        // A name that is not a segment's is counted and never fetched (it may be as big as anyone made it).
        let Some(id) = segment_id_hex(o.key.strip_prefix("x/").unwrap_or(&o.key)) else {
            strays += 1;
            continue;
        };
        let bytes = match client.get(&o.key) {
            Ok(b) => b,
            Err(CloudError::Missing) => {
                unreadable += 1;
                continue;
            }
            Err(e) => return Err(e),
        };
        fetched += bytes.len() as u64;
        match gcb_core::container::open_small(&master[..], KIND_INDEX, &id, &bytes).ok().and_then(|p| index_view::parse_segment(&p)) {
            Some(seg) => segments.push(Some(seg)),
            None => unreadable += 1,
        }
    }
    let seqs: Vec<u32> = segments.iter().flatten().map(|s| s.seq).collect();
    let replaced: HashSet<u32> = segments.iter().flatten().flat_map(|s| s.replaces.iter().copied().filter(move |r| *r != s.seq)).collect();
    let max = seqs.iter().copied().max().unwrap_or(0);
    let gaps = (1..=max).filter(|n| !seqs.contains(n) && !replaced.contains(n)).collect();
    let distinct: HashSet<u32> = seqs.iter().copied().collect();
    // The segments that did not open are part of the view (as nothing read): an id a tombstone decides is not an entry.
    segments.resize(segments.len() + unreadable, None);
    let view = IndexView::of(&segments);
    Ok(IndexRead {
        entries: view.live,
        segments: listed.len(),
        unreadable,
        gaps,
        max_seq: max,
        duplicate_seqs: seqs.len() - distinct.len(),
        strays,
        bad_lines: view.bad_lines,
        deleted: view.deleted,
        newer: view.newer,
        damaged_tombstones: view.damaged_tombstones,
        raises_marker: view.raises_marker,
        bytes: fetched,
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn records_open_as_kotlin_gcm() {
        let key = [7u8; 32];
        let sealed = gcm_seal(&key, &[1u8; 12], b"hello", b"gcb1/journal/s").unwrap();
        assert_eq!(sealed.len(), 12 + 5 + 16);
        assert_eq!(&sealed[..12], &[1u8; 12]);
        assert_eq!(gcm_open(&key, &sealed, b"gcb1/journal/s").unwrap(), b"hello");
        assert!(gcm_open(&key, &sealed, b"gcb1/journal/t").is_none());
        assert!(gcm_open(&[8u8; 32], &sealed, b"gcb1/journal/s").is_none());
    }

    #[test]
    fn segment_names_are_16_bytes_of_hex() {
        assert!(segment_id_hex(&"0a".repeat(16)).is_some());
        assert!(segment_id_hex(&"0A".repeat(16)).is_none());
        assert!(segment_id_hex(&"0a".repeat(32)).is_none());
        assert_eq!(&segment_id(&[9; 16])[16..], &[0u8; 16]);
    }
}
