//! Kotlin `CachePolicy`, `ChunkCache` and `LibraryCaches` (and the folder-level half of `SealedStore`): what one destination
//! keeps in `Host.cache` (thumbnails, a big photo open now, the sealed copies of opened originals), how long, and what goes
//! first. `CachePolicy` is pure (no store, no clock of its own). Not ported yet: `SealedStore`'s per-object reads and writes
//! and its open leases (a sparse file per object: the `Store` port has no write at an offset); its counts and sweeps work
//! from its index file (`cloud-media/<stamp>/index`), so what a Kotlin build kept is counted, swept and cleared.

use crate::ports::{Rng, Store};
use crate::repository::{Host, delete_tree, files};
use std::cmp::Ordering;
use std::collections::HashSet;
use std::sync::{Arc, Mutex, OnceLock, PoisonError};

/// How long this phone keeps what was opened, and what goes first when there is too much (docs/CLOUD_BACKUP.md 13.9).
pub mod policy {
    use super::Ordering;
    use std::collections::HashSet;

    pub const HOUR_MS: i64 = 3_600_000;
    pub const DAY_MS: i64 = 24 * HOUR_MS;
    /// What was opened is kept this long after it was last opened.
    pub const KEEP_MS: i64 = DAY_MS;
    /// A photo or video taken this recently is "of the last week".
    pub const RECENT_MS: i64 = 7 * DAY_MS;
    /// What is of the last week is kept this long after it was last opened.
    pub const KEEP_RECENT_MS: i64 = 7 * DAY_MS;
    /// Decimal units, as Android's storage settings count them.
    pub const MB: u64 = 1_000_000;
    pub const GB: u64 = 1_000_000_000;
    /// Free space the store never takes.
    pub const RESERVE_BYTES: u64 = GB;
    /// The caps the owner may choose, and the one he starts with.
    pub const CAP_CHOICES: [u64; 4] = [GB, 2 * GB, 5 * GB, 10 * GB];
    pub const DEFAULT_CAP: u64 = 2 * GB;

    /// What the store keeps of one object: its date taken (0: not known), when it was last opened, its bytes on the phone.
    #[derive(Debug, Clone, PartialEq, Eq)]
    pub struct Kept {
        pub id: String,
        pub taken_ms: i64,
        pub last_access_ms: i64,
        pub bytes: u64,
    }

    /// `bytes` when it is one of the choices, or the same choice saved in binary units by an earlier build; else the default.
    pub fn cap_or_default(bytes: Option<i64>) -> u64 {
        let Some(b) = bytes else { return DEFAULT_CAP };
        CAP_CHOICES.iter().copied().find(|c| i64::try_from(*c).is_ok_and(|c| c == b) || i64::try_from((c / GB) << 30).is_ok_and(|g| g == b)).unwrap_or(DEFAULT_CAP)
    }

    /// Taken in the 7 days before `now_ms` (a date in the future counts); a date of 0 or below is not known: never recent.
    pub fn is_recent(taken_ms: i64, now_ms: i64) -> bool {
        taken_ms > 0 && now_ms.wrapping_sub(taken_ms) < RECENT_MS
    }

    /// When `k` may go: last opened plus a day, or a week while it is of the last week. A last open after `now_ms` counts as now.
    pub fn expires_at_ms(k: &Kept, now_ms: i64) -> i64 {
        k.last_access_ms.min(now_ms).saturating_add(if is_recent(k.taken_ms, now_ms) { KEEP_RECENT_MS } else { KEEP_MS })
    }

    pub fn is_expired(k: &Kept, now_ms: i64) -> bool {
        now_ms >= expires_at_ms(k, now_ms)
    }

    /// What the store may hold now: the owner's cap, never more than leaves `RESERVE_BYTES` free (what it holds counts as room).
    pub fn cap_for(cap: u64, saved_bytes: u64, free_bytes: u64) -> u64 {
        cap.min(saved_bytes.saturating_add(free_bytes).saturating_sub(RESERVE_BYTES))
    }

    /// The order objects go in when there is too much: the earliest to expire first, then the least recently opened.
    pub fn eviction_order(now_ms: i64) -> impl Fn(&Kept, &Kept) -> Ordering {
        move |a, b| expires_at_ms(a, now_ms).cmp(&expires_at_ms(b, now_ms)).then(a.last_access_ms.cmp(&b.last_access_ms))
    }

    /// Every expired object but `open`, then others in eviction order while what stays is over `cap`.
    pub fn to_evict(kept: &[Kept], open: &HashSet<String>, cap: u64, now_ms: i64) -> Vec<String> {
        removals(kept, open, kept.iter().map(|k| k.bytes).sum(), cap, now_ms)
    }

    fn removals(kept: &[Kept], open: &HashSet<String>, total: u64, cap: u64, now_ms: i64) -> Vec<String> {
        let (mut expired, mut alive): (Vec<&Kept>, Vec<&Kept>) = kept.iter().filter(|k| !open.contains(&k.id)).partition(|k| is_expired(k, now_ms));
        let order = eviction_order(now_ms);
        expired.sort_by(|a, b| order(a, b));
        alive.sort_by(|a, b| order(a, b));
        let mut left = total.saturating_sub(expired.iter().map(|k| k.bytes).sum());
        let mut out: Vec<String> = expired.iter().map(|k| k.id.clone()).collect();
        for k in alive {
            if left <= cap {
                break;
            }
            out.push(k.id.clone());
            left = left.saturating_sub(k.bytes);
        }
        out
    }

    /// What a write needs: the objects to remove first, or `admitted` false (nothing is removed then).
    #[derive(Debug, Clone, PartialEq, Eq)]
    pub struct Admit {
        pub admitted: bool,
        pub evict: Vec<String>,
    }

    /// Whether `incoming` more bytes may be kept under `cap`: the expired go first, then others until it fits. When it does
    /// not fit even with everything but `open` gone, it is not kept and nothing is removed for it.
    pub fn admit(incoming: i64, kept: &[Kept], open: &HashSet<String>, cap: u64, now_ms: i64) -> Admit {
        let pinned: u64 = kept.iter().filter(|k| open.contains(&k.id)).map(|k| k.bytes).sum();
        let Ok(incoming) = u64::try_from(incoming) else { return Admit { admitted: false, evict: Vec::new() } };
        if pinned.saturating_add(incoming) > cap {
            return Admit { admitted: false, evict: Vec::new() };
        }
        let total = kept.iter().map(|k| k.bytes).sum::<u64>().saturating_add(incoming);
        Admit { admitted: true, evict: removals(kept, open, total, cap, now_ms) }
    }

    /// Thumbnails go least recently used first, those of the last week last.
    pub fn thumb_order(now_ms: i64) -> impl Fn(&Kept, &Kept) -> Ordering {
        move |a, b| is_recent(a.taken_ms, now_ms).cmp(&is_recent(b.taken_ms, now_ms)).then(a.last_access_ms.cmp(&b.last_access_ms))
    }

    /// The thumbnails a trim removes so that at most `goal` bytes stay.
    pub fn thumbs_to_evict(kept: &[Kept], goal: u64, now_ms: i64) -> Vec<String> {
        let mut total: u64 = kept.iter().map(|k| k.bytes).sum();
        let mut sorted: Vec<&Kept> = kept.iter().collect();
        let order = thumb_order(now_ms);
        sorted.sort_by(|a, b| order(a, b));
        let mut out = Vec::new();
        for k in sorted {
            if total <= goal {
                break;
            }
            out.push(k.id.clone());
            total = total.saturating_sub(k.bytes);
        }
        out
    }
}

/// The saved copies' default cap.
pub const DEFAULT_CAP: u64 = policy::DEFAULT_CAP;

/// How much the saved copies hold ("N items, X MB saved on this phone").
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct SavedCopies {
    pub count: u64,
    pub bytes: u64,
}

/// Kotlin `ChunkCache`: `cache/cloud-open`, one folder per big photo open now, `cloud-open/<32 hex>/`. What a killed process
/// left goes once a process, before its first folder; Stop using takes every folder.
pub struct ChunkCache;

fn swept() -> &'static Mutex<HashSet<String>> {
    static SWEPT: OnceLock<Mutex<HashSet<String>>> = OnceLock::new();
    SWEPT.get_or_init(|| Mutex::new(HashSet::new()))
}

impl ChunkCache {
    /// A new folder name of its own under `root` (`root/<32 hex>`); the first of a process clears what a killed one left.
    pub fn new_folder(store: &dyn Store, root: &str, rng: &dyn Rng) -> Option<String> {
        let mut done = swept().lock().unwrap_or_else(PoisonError::into_inner);
        if done.insert(root.to_owned()) {
            delete_tree(store, root);
        }
        let raw = rng.bytes(16).ok()?;
        (raw.len() == 16).then(|| format!("{root}/{}", gcb_core::to_hex(&raw)))
    }

    /// App start: every folder a killed process left goes, once per process and never after its first folder.
    pub fn sweep_once(store: &dyn Store, root: &str) {
        let mut done = swept().lock().unwrap_or_else(PoisonError::into_inner);
        if done.insert(root.to_owned()) {
            delete_tree(store, root);
        }
    }

    /// Every folder of what was open (Stop using).
    pub fn sweep(store: &dyn Store, root: &str) {
        delete_tree(store, root);
    }
}

/// `SealedStore`'s index: `sealed-store 1`, then one line per object, `id taken last-opened bytes length`.
const SEALED_INDEX: &str = "index";
const SEALED_INDEX_VERSION: &str = "sealed-store 1";

/// Kotlin `LibraryCaches`: where a destination's library keeps its caches (`cache/cloud-thumbs`, `cache/cloud-open`,
/// `cache/cloud-media`) and the saved list (`keep/cloud-library`).
pub struct LibraryCaches {
    host: Arc<Host>,
}

impl LibraryCaches {
    pub fn new(host: Arc<Host>) -> LibraryCaches {
        LibraryCaches { host }
    }

    /// The cache's free space now.
    pub fn free(&self) -> u64 {
        self.host.cache.free_bytes()
    }

    /// What the saved copies of `stamp` hold now (its index's objects, what is past its time gone first); copies kept
    /// under another key or place go now.
    pub fn saved_of(&self, stamp: &str, cap: u64) -> SavedCopies {
        self.drop_others(stamp);
        let kept = self.sweep_stamp(stamp, cap);
        SavedCopies { count: kept.len() as u64, bytes: kept.iter().map(|k| k.bytes).sum() }
    }

    /// The copies of every stamp but `stamp` go (another key or place).
    pub fn drop_others(&self, stamp: &str) {
        let Ok(names) = self.host.cache.list(format!("{}/", files::MEDIA)) else { return };
        let mine = format!("{}/{stamp}/", files::MEDIA);
        for n in names.into_iter().filter(|n| !n.name.starts_with(&mine)) {
            let _ = self.host.cache.delete(n.name);
        }
    }

    /// Every stamp's copies past their time or over the cap go, each stamp on its own (Kotlin `SealedStore.sweepAll`).
    pub fn sweep_saved(&self, cap: u64) {
        let Ok(names) = self.host.cache.list(format!("{}/", files::MEDIA)) else { return };
        let mut stamps: Vec<String> = names.iter().filter_map(|n| n.name.strip_prefix(&format!("{}/", files::MEDIA))?.split_once('/').map(|(s, _)| s.to_owned())).collect();
        stamps.sort();
        stamps.dedup();
        for stamp in stamps {
            self.sweep_stamp(&stamp, cap);
        }
    }

    /// One stamp's index read, what [`policy::to_evict`] names deleted (its data and map) and the index written again: the
    /// objects that stay. Nothing is open here (the per-object store with its leases is not ported yet).
    fn sweep_stamp(&self, stamp: &str, cap: u64) -> Vec<policy::Kept> {
        let dir = format!("{}/{stamp}", files::MEDIA);
        let (kept, dirty) = index_of(&*self.host.cache, &dir);
        let now = self.host.clock.now_ms();
        let saved: u64 = kept.iter().map(|(k, _)| k.bytes).sum();
        let plain: Vec<policy::Kept> = kept.iter().map(|(k, _)| k.clone()).collect();
        let gone: HashSet<String> = policy::to_evict(&plain, &HashSet::new(), policy::cap_for(cap, saved, self.free()), now).into_iter().collect();
        if gone.is_empty() && !dirty {
            return plain;
        }
        for id in &gone {
            let _ = self.host.cache.delete(format!("{dir}/{id}"));
            let _ = self.host.cache.delete(format!("{dir}/{id}.map"));
        }
        let stay: Vec<(policy::Kept, u64)> = kept.into_iter().filter(|(k, _)| !gone.contains(&k.id)).collect();
        write_index(&*self.host.cache, &dir, &stay);
        stay.into_iter().map(|(k, _)| k).collect()
    }

    /// What a killed process left open goes (once a process), and every saved copy past its time.
    pub fn sweep_open(&self, cap: u64) {
        ChunkCache::sweep_once(&*self.host.cache, files::OPEN);
        self.sweep_saved(cap);
    }

    /// The saved thumbnail and the saved copy of each of `ids` under `stamp` go now (Kotlin `forgetIds`; its `cap` only
    /// makes the store there). A name that is no id is never joined to a folder.
    pub fn forget_ids(&self, stamp: &str, ids: &HashSet<String>) {
        for id in ids.iter().filter(|id| gcb_core::index::is_id(id)) {
            let _ = self.host.cache.delete(format!("{}/{stamp}/{id}", files::THUMBS));
        }
        forget_copies(&*self.host.cache, stamp, ids.iter().map(String::as_str));
    }

    /// "Clear saved copies": every kept original goes.
    pub fn clear_saved(&self) {
        delete_tree(&*self.host.cache, files::MEDIA);
    }

    /// A visit's Clear: the saved list and the saved thumbnails go; the kept originals are `clear_saved`'s.
    pub fn forget_saved(&self) {
        delete_tree(&*self.host.keep, files::LIBRARY);
        delete_tree(&*self.host.cache, files::THUMBS);
    }

    /// Stop using, a new destination: every kept thumbnail, every saved copy and everything open goes.
    pub fn forget(&self) {
        delete_tree(&*self.host.cache, files::THUMBS);
        delete_tree(&*self.host.cache, files::MEDIA);
        ChunkCache::sweep(&*self.host.cache, files::OPEN);
    }
}

/// The index of a stamp's folder (Kotlin `SealedStore.load`): each line's object and its object length, only when its
/// data and map files are both there; a line that is not one is skipped. Files no kept line names go. `true` beside:
/// the index named what is not kept, so it is written again.
fn index_of(cache: &dyn Store, dir: &str) -> (Vec<(policy::Kept, u64)>, bool) {
    let files: HashSet<String> = cache.list(format!("{dir}/")).unwrap_or_default().into_iter().map(|e| e.name).collect();
    let index = format!("{dir}/{SEALED_INDEX}");
    let text = match cache.read(index.clone()) {
        Ok(Some(bytes)) => String::from_utf8(bytes).unwrap_or_default(),
        _ => String::new(),
    };
    let mut lines = text.split('\n');
    let mut listed = 0;
    let mut kept = Vec::new();
    if lines.next() == Some(SEALED_INDEX_VERSION) {
        for line in lines {
            if !line.is_empty() {
                listed += 1;
            }
            let [id, taken, access, bytes, length] = line.split(' ').collect::<Vec<_>>()[..] else { continue };
            if !gcb_core::index::is_id(id) || !files.contains(&format!("{dir}/{id}")) || !files.contains(&format!("{dir}/{id}.map")) {
                continue;
            }
            let (Ok(taken_ms), Ok(last_access_ms), Ok(bytes), Ok(length)) = (taken.parse(), access.parse(), bytes.parse(), length.parse()) else { continue };
            kept.push((policy::Kept { id: id.to_owned(), taken_ms, last_access_ms, bytes }, length));
        }
    }
    let ids: HashSet<&str> = kept.iter().map(|(k, _)| k.id.as_str()).collect();
    for f in &files {
        let id = f.strip_prefix(&format!("{dir}/")).unwrap_or(f);
        if *f != index && !ids.contains(id.strip_suffix(".map").unwrap_or(id)) {
            let _ = cache.delete(f.clone());
        }
    }
    let dirty = listed != kept.len();
    (kept, dirty)
}

/// The index of `dir` written again with the objects in `stay`.
fn write_index(cache: &dyn Store, dir: &str, stay: &[(policy::Kept, u64)]) {
    let mut text = format!("{SEALED_INDEX_VERSION}\n");
    for (k, length) in stay {
        text.push_str(&format!("{} {} {} {} {length}\n", k.id, k.taken_ms, k.last_access_ms, k.bytes));
    }
    let _ = cache.replace(format!("{dir}/{SEALED_INDEX}"), text.into_bytes());
}

/// Kotlin `SealedStore.forget` for each of `ids`: everything kept of it under `stamp` goes (its data and its map), and
/// the index is written again when it named one. A name that is no id is never joined to the folder.
pub(crate) fn forget_copies<'a>(cache: &dyn Store, stamp: &str, ids: impl IntoIterator<Item = &'a str>) {
    let ids: HashSet<&str> = ids.into_iter().filter(|id| gcb_core::index::is_id(id)).collect();
    if ids.is_empty() {
        return;
    }
    let dir = format!("{}/{stamp}", files::MEDIA);
    let (kept, _) = index_of(cache, &dir);
    for id in &ids {
        let _ = cache.delete(format!("{dir}/{id}"));
        let _ = cache.delete(format!("{dir}/{id}.map"));
    }
    let stay: Vec<(policy::Kept, u64)> = kept.iter().filter(|(k, _)| !ids.contains(k.id.as_str())).cloned().collect();
    if stay.len() != kept.len() {
        write_index(cache, &dir, &stay);
    }
}
