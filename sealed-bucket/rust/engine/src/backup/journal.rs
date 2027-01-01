//! Kotlin `CloudIndex` and `IndexRead`: the index of what is in the bucket, written as small sealed segments under `x/`
//! (docs/CLOUD_BACKUP.md section 5). An entry goes into the phone's journal (`cloud-index.journal` in `Host.keep`, one sealed
//! record per entry, appended) only after its object is complete and its length checked; `flush` stores the journal as
//! numbered segments of at most 256 entries and empties it as each is stored. The journal's records are byte compatible with
//! Kotlin's: a 4-byte big-endian length, then `nonce(12) || AES-256-GCM(entry JSON) || tag` under the journal key with the
//! authenticated data `gcb1/journal/<stamp>`.
//!
//! A record is an entry or a tombstone (spec/CLOUD_DELETE.md section 3.7). Tombstones only wait here: the removal writer puts
//! them in (`bury`) and its own flush stores them (`flush_removal`). A backup's `flush` stores entries alone and keeps every tombstone in the journal
//! it writes again. A journal that cannot be read is never taken for an empty one: every question fails until it can be.

use crate::bucket::client::S3Client;
use crate::backup::state::CloudState;
use crate::entry::{self, CloudEntry};
use crate::error::CloudError;
use crate::index_view::{self, Deleted, IndexView, SegmentAt, Tombstone};
use crate::ports::{PortError, Rng, Store};
use aes_gcm::aead::AeadInOut;
use aes_gcm::{Aes256Gcm, KeyInit};
use gcb_core::format::{ID, KIND_INDEX};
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
    /// The names (32 hex characters) of the segments listed, so a later look reads only the new ones (`new_tombstones`).
    pub names: HashSet<String>,
    /// The bytes of the segments this read fetched.
    pub bytes: u64,
}

/// What a writer of deletions and the purge decide from (the `view` and `segmentsAt` of Kotlin's `IndexRead`): the read's
/// counts, every line of every id as the read merged them, and each segment that was read with the provider's
/// last-modified time of its object (one with no time that can be read is given the earliest time there is: everything of
/// its ids then counts as written after it, and nothing of them is erased).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct WholeRead {
    pub read: IndexRead,
    pub view: IndexView,
    pub segments_at: Vec<SegmentAt>,
}

/// A segment's plaintext: the first line, the entries, then the tombstones, one line each (Kotlin `segmentOf`: with a
/// tombstone, one `\n` between two lines and none after the last).
pub fn segment_of(seq: u32, entries: &[CloudEntry], dead: &[Tombstone]) -> Vec<u8> {
    if dead.is_empty() {
        return entry::segment(seq, entries, &[]);
    }
    let first = String::from_utf8(entry::segment(seq, &[], &[])).unwrap_or_default();
    let lines: Vec<String> = entries.iter().map(|e| e.to_json(true)).chain(dead.iter().map(tombstone_line)).collect();
    format!("{}\n{}", first.trim_end_matches('\n'), lines.join("\n")).into_bytes()
}

/// A tombstone's line as a writer writes it: these five fields and no other (Kotlin `Tombstone.toJson`).
pub fn tombstone_line(t: &Tombstone) -> String {
    format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{}\",\"at\":{},\"pa\":{}}}", t.id, t.at_ms, t.purge_after_ms)
}

/// A `del` line read by the format's own rules, or `None` when `line` is not one (Kotlin `Tombstone.fromJson`: one content
/// line under a first line, which must come out as exactly one tombstone and nothing damaged).
pub fn tombstone_of_line(line: &str) -> Option<Tombstone> {
    let seg = index_view::parse_segment(format!("{{\"seg\":1,\"seq\":1,\"replaces\":[]}}\n{line}").as_bytes())?;
    if seg.malformed != 0 || !seg.entries.is_empty() || seg.tombstones.len() != 1 {
        return None;
    }
    seg.tombstones.into_iter().next()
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

/// What one record of the journal holds.
enum Record {
    Entry(CloudEntry),
    Grave(Tombstone),
}

#[derive(Default)]
struct Inner {
    pending: Vec<CloudEntry>,
    /// Tombstones that wait in the journal: stored only by the removal's own flush, never by a backup's `flush`.
    graves: Vec<Tombstone>,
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

    /// The journal, read. It counts as loaded only once it was read to its end: a journal that cannot be read now fails here
    /// at every question, and is never taken for an empty one (whose next rewrite would drop the records it did not read).
    fn lock(&self) -> Result<MutexGuard<'_, Inner>, PortError> {
        let mut g = self.inner.lock().unwrap_or_else(PoisonError::into_inner);
        if !g.loaded {
            let (pending, graves) = self.load()?;
            g.pending = pending;
            g.graves = graves;
            g.loaded = true;
        }
        Ok(g)
    }

    /// Every record that opens, in the order written. A record that does not open is skipped a byte at a time until the next
    /// one that does: a kill in a write leaves a cut record whose length would swallow the ones after it.
    fn load(&self) -> Result<(Vec<CloudEntry>, Vec<Tombstone>), PortError> {
        let Some(keep) = &self.keep else { return Ok((Vec::new(), Vec::new())) };
        let Some(bytes) = keep.read(FILE.to_owned())? else { return Ok((Vec::new(), Vec::new())) };
        let key = self.keys.cloud.journal_key();
        let (mut pending, mut graves) = (Vec::new(), Vec::new());
        let mut at = 0;
        while at + 4 <= bytes.len() {
            at = match self.record_at(&bytes, at, key) {
                Some((end, line)) => {
                    match line {
                        Some(Record::Entry(e)) => pending.push(e),
                        Some(Record::Grave(t)) => graves.push(t),
                        None => {}
                    }
                    end
                }
                None => at + 1,
            };
        }
        Ok((pending, graves))
    }

    /// The end of the record that begins at `at` and what it holds, or `None` when no record opens there. A record is an
    /// entry or a tombstone; anything else (a line of a later build) is passed over.
    fn record_at(&self, bytes: &[u8], at: usize, key: &[u8; 32]) -> Option<(usize, Option<Record>)> {
        let n = u32::from_be_bytes(bytes.get(at..at + 4)?.try_into().ok()?) as usize;
        if !(1..=MAX_RECORD).contains(&n) || at + 4 + n > bytes.len() {
            return None;
        }
        let plain = gcm_open(key, &bytes[at + 4..at + 4 + n], &self.ad)?;
        let line = std::str::from_utf8(&plain).ok();
        let record = line.and_then(|l| CloudEntry::from_json(l).map(Record::Entry).or_else(|| tombstone_of_line(l).map(Record::Grave)));
        Some((at + 4 + n, record))
    }

    /// One record: its length, then the line sealed with the journal key.
    fn record(&self, line: &[u8]) -> Result<Vec<u8>, PortError> {
        let nonce = self.rng.bytes(NONCE as u32)?;
        let blob = gcm_seal(self.keys.cloud.journal_key(), &nonce, line, &self.ad).ok_or(PortError::Failed { what: "seal".to_owned() })?;
        Ok([&(blob.len() as u32).to_be_bytes()[..], &blob].concat())
    }

    /// What was read of the journal is given up: the next question reads the file again (Kotlin `reopen`). For a holder that
    /// outlives other work on the same journal: a rewrite from what was read before would drop what that work left since.
    pub fn reopen(&self) {
        *self.inner.lock().unwrap_or_else(PoisonError::into_inner) = Inner::default();
    }

    pub fn pending_count(&self) -> Result<usize, CloudError> {
        Ok(self.lock().map_err(local)?.pending.len())
    }

    /// The entries not yet in a segment of the bucket.
    pub fn pending(&self) -> Result<Vec<CloudEntry>, CloudError> {
        Ok(self.lock().map_err(local)?.pending.clone())
    }

    /// The tombstones that wait in the journal.
    pub fn graves(&self) -> Result<Vec<Tombstone>, CloudError> {
        Ok(self.lock().map_err(local)?.graves.clone())
    }

    /// Puts `entry` in the journal (appended whole).
    pub fn add(&self, entry: CloudEntry) -> Result<(), PortError> {
        let mut g = self.lock()?;
        self.add_locked(&mut g, entry)
    }

    fn add_locked(&self, g: &mut Inner, entry: CloudEntry) -> Result<(), PortError> {
        if let Some(keep) = &self.keep {
            keep.append(FILE.to_owned(), self.record(&entry.to_line())?)?;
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

    /// The journal as `pending` holds it now, then the tombstones that wait, put in place whole (the store's replace is atomic).
    fn rewrite(&self, g: &Inner) -> Result<(), PortError> {
        let Some(keep) = &self.keep else { return Ok(()) };
        let mut out = Vec::new();
        for e in &g.pending {
            out.extend(self.record(&e.to_line())?);
        }
        for t in &g.graves {
            out.extend(self.record(tombstone_line(t).as_bytes())?);
        }
        keep.replace(FILE.to_owned(), out)
    }

    /// Stores the entries the journal holds as numbered segments and empties it as each is stored; a failure leaves the rest
    /// for the next time. Answers the segments written.
    ///
    /// No tombstone is stored here: a line of format 2 is never written under a marker that may say 1 (spec/CLOUD_DELETE.md
    /// section 3.7), so a backup run stores its entries and leaves a tombstone that waits for the removal that put it there.
    pub fn flush(&self) -> Result<u32, CloudError> {
        let mut g = self.lock().map_err(local)?;
        self.flush_locked(&mut g)
    }

    /// Kotlin `BucketBackupTarget.flushLive`, in one step as Kotlin's `synchronized(index)`: stores the journal without the
    /// entries of ids deleted since the list was read, whichever look of the run read the tombstone. With entries waiting,
    /// the segments listed since `seen` are read first; `gone` is told the ids they delete (each with its latest tombstone's
    /// time) and answers every id whose entries are to be left out (the run's, not this look's alone); `dropped` is told how
    /// many entries went, when any id was named. `gone` is told before anything is dropped, as Kotlin fills its `late`
    /// first: a drop that cannot be written ends the flush with the ids already kept. A look that fails stores nothing: the
    /// entries wait in the journal.
    pub fn flush_live(
        &self,
        seen: &mut HashSet<String>,
        gone: &mut dyn FnMut(&HashMap<String, i64>) -> HashSet<String>,
        dropped: &mut dyn FnMut(usize),
    ) -> Result<u32, CloudError> {
        let mut g = self.lock().map_err(local)?;
        if !g.pending.is_empty() {
            let found = self.new_tombstones(seen)?;
            let dead = gone(&found);
            if !dead.is_empty() {
                dropped(self.drop_locked(&mut g, &|id| dead.contains(id)).map_err(local)?);
            }
        }
        self.flush_locked(&mut g)
    }

    fn flush_locked(&self, g: &mut Inner) -> Result<u32, CloudError> {
        if g.pending.is_empty() {
            return Ok(0);
        }
        self.numbers(g)?;
        let mut written = 0;
        while !g.pending.is_empty() {
            let take = g.pending.len().min(SEGMENT);
            self.store(&g.pending[..take], &[])?;
            g.pending.drain(..take);
            self.rewrite(g).map_err(local)?;
            written += 1;
        }
        Ok(written)
    }

    /// The number the next segment gets is known, and is this bucket's.
    fn numbers(&self, g: &mut Inner) -> Result<(), CloudError> {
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
        Ok(())
    }

    /// One segment of `batch` and `dead`, sealed under a new name and stored; its number is spent only once it is.
    fn store(&self, batch: &[CloudEntry], dead: &[Tombstone]) -> Result<(), CloudError> {
        let seq = self.state.next_seq();
        let name: [u8; 16] = self.rng.bytes(16).map_err(local)?.try_into().map_err(|_| CloudError::BadAnswer("random bytes"))?;
        // The segment's own name goes into its key and authentication: a segment moved to another name does not open.
        let sealed = gcb_core::container::seal(&self.keys.master[..], KIND_INDEX, &segment_id(&name), &segment_of(u32::try_from(seq).unwrap_or(1), batch, dead), None)?;
        self.client.put(&format!("x/{}", gcb_core::to_hex(&name)), sealed, &[])?;
        // The number is spent only once the segment is stored: a failed upload leaves no gap.
        self.state.set_next_seq(seq + 1).map_err(local)
    }

    /// Puts a tombstone in the journal (appended whole, durable): its id is deleted from the backup once its segment is
    /// stored (`flush_removal`). **Called by the writer of deletions alone** (a source scan holds that), after the request
    /// was saved in its own queue and the marker read back as 2. A tombstone no writer may write is refused.
    pub fn bury(&self, t: &Tombstone) -> Result<(), CloudError> {
        let mut g = self.lock().map_err(local)?;
        let id_ok = t.id.len() == 2 * ID && t.id.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c));
        if !(id_ok && t.at_ms >= 0 && t.purge_after_ms >= t.at_ms && t.at_ms < i64::MAX - 1) {
            return Err(CloudError::BadAnswer("not a tombstone a writer may write"));
        }
        if let Some(keep) = &self.keep {
            keep.append(FILE.to_owned(), self.record(tombstone_line(t).as_bytes()).map_err(local)?).map_err(local)?;
        }
        g.graves.push(t.clone());
        Ok(())
    }

    /// The removal writer's own flush, **at once** and not at the next 200 files: `put_backs` (entries written again, later
    /// than their tombstones) and every tombstone the journal holds, as numbered segments. The caller read the marker
    /// back as 2 in this run. The backup's own waiting entries are not stored here: they wait for the backup's flush, which
    /// first looks for ids deleted since (`new_tombstones`). A failure is an error; the tombstones not yet stored stay in
    /// the journal.
    pub fn flush_removal(&self, put_backs: &[CloudEntry]) -> Result<(), CloudError> {
        let mut g = self.lock().map_err(local)?;
        if put_backs.is_empty() && g.graves.is_empty() {
            return Ok(());
        }
        self.numbers(&mut g)?;
        let mut entries = put_backs;
        while !entries.is_empty() || !g.graves.is_empty() {
            let batch = entries.len().min(SEGMENT);
            let dead = g.graves.len().min(SEGMENT - batch);
            self.store(&entries[..batch], &g.graves[..dead])?;
            entries = &entries[batch..];
            g.graves.drain(..dead);
            self.rewrite(&g).map_err(local)?;
        }
        Ok(())
    }

    /// Every segment of the bucket, read by the format 2 rules ([`read_index`]).
    pub fn read(&self) -> Result<IndexRead, CloudError> {
        read_index(&self.client, &self.keys.master)
    }

    /// The same read, with every line of every id and each segment's time ([`read_index_whole`]).
    pub fn read_whole(&self) -> Result<WholeRead, CloudError> {
        read_index_whole(&self.client, &self.keys.master)
    }

    /// The ids a reader of the bucket already found: `ensure_indexed` need not read the segments again.
    pub fn seed(&self, ids: impl IntoIterator<Item = String>) -> Result<(), PortError> {
        let mut g = self.lock()?;
        let mut set = g.known.take().unwrap_or_default();
        set.extend(ids);
        set.extend(g.pending.iter().filter(|i| !i.rebuilt).map(|i| i.id.clone()));
        g.known = Some(set);
        Ok(())
    }

    /// The ids that have a tombstone in a segment the bucket lists now and `seen` does not name (spec/CLOUD_DELETE.md section
    /// 5.3: read again before each segment a run uploads), each with the latest time a tombstone gives it. The names read
    /// are added to `seen` only once every one was read: a look cut short by a request that fails gives nothing and marks
    /// nothing, so the next look reads them all again. A new segment that is not there now is not marked either.
    pub fn new_tombstones(&self, seen: &mut HashSet<String>) -> Result<HashMap<String, i64>, CloudError> {
        let mut out: HashMap<String, i64> = HashMap::new();
        let mut read = Vec::new();
        for o in self.client.list("x/")? {
            let name = o.key.strip_prefix("x/").unwrap_or(&o.key);
            let Some(id) = segment_id_hex(name) else { continue };
            if seen.contains(name) {
                continue;
            }
            let bytes = match self.client.get(&o.key) {
                Ok(b) => b,
                Err(CloudError::Missing) => continue,
                Err(e) => return Err(e),
            };
            let seg = gcb_core::container::open_small(&self.keys.master[..], KIND_INDEX, &id, &bytes).ok().and_then(|p| index_view::parse_segment(&p));
            for t in seg.iter().flat_map(|s| &s.tombstones) {
                let at = out.entry(t.id.clone()).or_insert(t.at_ms);
                *at = (*at).max(t.at_ms);
            }
            read.push(name.to_owned());
        }
        seen.extend(read);
        Ok(out)
    }

    /// Takes the entries of `ids` out of the journal before they are stored: an id deleted on another device since this run
    /// read the list. Answers how many went.
    pub fn drop_ids(&self, ids: &HashSet<String>) -> Result<usize, CloudError> {
        let mut g = self.lock().map_err(local)?;
        self.drop_locked(&mut g, &|id| ids.contains(id)).map_err(local)
    }

    fn drop_locked(&self, g: &mut Inner, gone: &dyn Fn(&str) -> bool) -> Result<usize, PortError> {
        let before = g.pending.len();
        g.pending.retain(|e| !gone(&e.id));
        if g.pending.len() != before {
            self.rewrite(g)?;
        }
        Ok(before - g.pending.len())
    }

    /// Adds `entry` unless the bucket's index (or this run's journal) has its id already. Reads the segments once.
    pub fn ensure_indexed(&self, entry: CloudEntry) -> Result<(), CloudError> {
        let mut g = self.lock().map_err(local)?;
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
    read_index_whole(client, master).map(|w| w.read)
}

/// [`read_index`] with its view and the time of each segment read.
pub fn read_index_whole(client: &S3Client, master: &[u8; 32]) -> Result<WholeRead, CloudError> {
    let listed = client.list("x/")?;
    let (mut segments, mut segments_at, mut unreadable, mut strays, mut fetched) = (Vec::new(), Vec::new(), 0, 0, 0u64);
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
            Some(seg) => {
                segments_at.push(SegmentAt { segment: seg.clone(), modified_ms: o.modified_ms.unwrap_or(i64::MIN) });
                segments.push(Some(seg));
            }
            None => unreadable += 1,
        }
    }
    let seqs: Vec<u32> = segments.iter().flatten().map(|s| s.seq).collect();
    let replaced: HashSet<u32> = segments.iter().flatten().flat_map(|s| s.replaces.iter().copied().filter(move |r| *r != s.seq)).collect();
    let max = seqs.iter().copied().max().unwrap_or(0);
    let gaps = (1..=max).filter(|n| !seqs.contains(n) && !replaced.contains(n)).collect();
    let distinct: HashSet<u32> = seqs.iter().copied().collect();
    // The segments that did not open are part of the view (as nothing read): an id a tombstone decides is not an entry,
    // and what a purge decides from must know of them.
    segments.resize(segments.len() + unreadable, None);
    let view = IndexView::of(&segments);
    let read = IndexRead {
        entries: view.live.clone(),
        segments: listed.len(),
        unreadable,
        gaps,
        max_seq: max,
        duplicate_seqs: seqs.len() - distinct.len(),
        strays,
        bad_lines: view.bad_lines,
        deleted: view.deleted.clone(),
        newer: view.newer,
        damaged_tombstones: view.damaged_tombstones,
        raises_marker: view.raises_marker,
        names: listed.iter().map(|o| o.key.strip_prefix("x/").unwrap_or(&o.key)).filter(|n| segment_id_hex(n).is_some()).map(str::to_owned).collect(),
        bytes: fetched,
    };
    Ok(WholeRead { read, view, segments_at })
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
