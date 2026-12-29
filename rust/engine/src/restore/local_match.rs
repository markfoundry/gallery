//! Kotlin `LocalMatch`, `Found`, `How` and `library/PhoneCopies`: "already on this phone" (design 3.4), and the phone's
//! own copy of an object a screen opens before the bucket's.
//!
//! Tiers in order: A (a ledger row names the object and its file is in the library as the row says), B (the id a backup
//! would give a library file now), C (library rows of exactly the entry's size, Trash included, at most `cap`, each read
//! between two looks at its row: as the original first, the redacted view only after an original read that did not
//! match), D (`match_downloaded`: an entry with no hash, compared after its download). Name, date and size never prove a
//! match: they only choose and order the rows that are read. Every doubt ends as `NotHere`, so a file is restored rather
//! than skipped; a phone that cannot tell at all is `CannotTell`.

use crate::entry::{CloudEntry, Fingerprint};
use crate::library::rows::PhonePlace;
use crate::ports::{BackupRecord, BackupSource, PhoneRow, PhoneSide, PortError, View};
use std::collections::HashMap;
use std::sync::{Arc, Mutex, PoisonError};

/// Same-size rows read for one entry, at most.
pub const CANDIDATES: usize = 8;
/// Reads of one row before it counts as still changing.
pub const TRIES: usize = 3;
const OBJECT_PREFIX: &str = "o/";

/// The id (64 lower-case hex) a backup files a library file under (its key, size and modified time).
pub type IdOf = Arc<dyn Fn(&BackupSource) -> String + Send + Sync>;

/// What `LocalMatch` found for one entry of the bucket.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Found {
    /// On this phone, out of Trash, in `folder`. `new_row`: the library file whose bytes are the object's and that the
    /// ledger has no row for as it is now; the restore gives it one pointing at the object (design 3.6).
    Here { folder: String, how: How, new_row: Option<BackupSource> },
    /// Only in the phone's Trash: left out.
    InTrash,
    /// Looked for by content and not found, or not certain: it is restored.
    NotHere,
    /// The list has no hash for it (tier D): download it, then `match_downloaded`.
    NeedsDownload,
    /// The phone cannot tell now (partial access, location access off, MediaStore did not answer).
    CannotTell,
}

/// Which tier found a match.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum How {
    Ledger,
    Id,
    Content,
    Redacted,
}

/// The library as one look read it, with the maps the tiers use (the last file of a key wins, as Kotlin's `associateBy`).
struct Library {
    sources: Vec<BackupSource>,
    by_key: HashMap<String, usize>,
    by_media: HashMap<i64, usize>,
    by_id: Option<HashMap<String, usize>>,
}

impl Library {
    fn new(sources: Vec<BackupSource>) -> Library {
        let by_key = sources.iter().enumerate().map(|(n, s)| (s.key.clone(), n)).collect();
        let by_media = sources.iter().enumerate().map(|(n, s)| (s.media_id, n)).collect();
        Library { sources, by_key, by_media, by_id: None }
    }
}

fn by_object(records: &HashMap<String, BackupRecord>) -> HashMap<String, Vec<BackupRecord>> {
    let mut out: HashMap<String, Vec<BackupRecord>> = HashMap::new();
    for r in records.values() {
        let id = r.dest_path.strip_prefix(OBJECT_PREFIX).unwrap_or(&r.dest_path);
        out.entry(id.to_owned()).or_default().push(r.clone());
    }
    out
}

/// The photo-location access was taken back during a tier C read.
struct NoLocation;

/// One instance per restore, so a candidate is read at most once while its row stays as it was.
pub struct LocalMatch {
    phone: Arc<dyn PhoneSide>,
    records: HashMap<String, BackupRecord>,
    by_object: HashMap<String, Vec<BackupRecord>>,
    id_of: IdOf,
    cap: usize,
    library: Option<Library>,
    /// Hashes read this restore, by the row as it was through the read (a row that changed is another key).
    hashes: HashMap<PhoneRow, [Option<Fingerprint>; 2]>,
}

impl LocalMatch {
    /// `records`: this destination's ledger rows by key, as they are when the restore starts.
    pub fn new(phone: Arc<dyn PhoneSide>, records: HashMap<String, BackupRecord>, id_of: IdOf) -> LocalMatch {
        LocalMatch::with_cap(phone, records, id_of, CANDIDATES)
    }

    pub fn with_cap(phone: Arc<dyn PhoneSide>, records: HashMap<String, BackupRecord>, id_of: IdOf, cap: usize) -> LocalMatch {
        let by_object = by_object(&records);
        LocalMatch { phone, records, by_object, id_of, cap, library: None, hashes: HashMap::new() }
    }

    /// Tiers A and B only (no read of a file): the library screen's "on this phone" mark. False when the phone did not answer.
    pub fn is_here_cheaply(&mut self, id: &str) -> bool {
        self.load_library() && self.cheap(id).is_some()
    }

    /// Where `entry`'s file is on this phone for Info: the cheap tiers, and tier C too when `by_content`.
    pub fn place(&mut self, entry: &CloudEntry, by_content: bool) -> PhonePlace {
        if self.load_library() {
            if let Some(Found::Here { folder, .. }) = self.cheap(&entry.id) {
                return PhonePlace::Here { folder };
            }
        }
        if !by_content {
            return PhonePlace::NotChecked;
        }
        match self.find(entry) {
            Found::Here { folder, .. } => PhonePlace::Here { folder },
            Found::InTrash => PhonePlace::InTrash,
            Found::NotHere => PhonePlace::NotFound,
            Found::NeedsDownload | Found::CannotTell => PhonePlace::NotChecked,
        }
    }

    /// Tiers A to C for `entry`; `NeedsDownload` when it has no hash and the cheap tiers did not find it.
    pub fn find(&mut self, entry: &CloudEntry) -> Found {
        if !self.phone.sees_everything() || !self.phone.reads_originals() || !self.load_library() {
            return Found::CannotTell;
        }
        if let Some(found) = self.cheap(&entry.id) {
            return found;
        }
        match &entry.sha256 {
            Some(sha) => self.by_content(entry, sha),
            None => Found::NeedsDownload,
        }
    }

    /// Tier D: `entry` (which had no hash) was downloaded, and its bytes hash to `sha256`. The same reads as tier C.
    pub fn match_downloaded(&mut self, entry: &CloudEntry, sha256: &str) -> Found {
        if !self.phone.sees_everything() || !self.phone.reads_originals() || !self.load_library() {
            return Found::CannotTell;
        }
        self.by_content(entry, sha256)
    }

    /// A ledger row was written for `record`'s file: it counts as recorded for the rest of this restore.
    pub fn recorded(&mut self, record: &BackupRecord) {
        self.records.insert(record.key.clone(), record.clone());
    }

    /// Reads the library once; a read that failed is tried again at the next question.
    fn load_library(&mut self) -> bool {
        if self.library.is_none() {
            match self.phone.library() {
                Ok(sources) => self.library = Some(Library::new(sources)),
                Err(_) => return false,
            }
        }
        true
    }

    fn is_recorded(&self, s: &BackupSource) -> bool {
        self.records.get(&s.key).is_some_and(|r| r.size_bytes == s.size_bytes && r.modified_ms == s.modified_ms)
    }

    fn cheap(&mut self, id: &str) -> Option<Found> {
        let lib = self.library.as_ref()?;
        // A: the ledger names the object, and its file is in the library as the row says (an older copy of an edited
        // file is not: its row moved on).
        for r in self.by_object.get(id).map(Vec::as_slice).unwrap_or(&[]) {
            let Some(&n) = lib.by_key.get(&r.key) else { continue };
            let s = &lib.sources[n];
            if s.size_bytes == r.size_bytes && s.modified_ms == r.modified_ms {
                return Some(Found::Here { folder: s.relative_path.clone(), how: How::Ledger, new_row: None });
            }
        }
        // B: a library file a backup would file under this very id now.
        if lib.by_id.is_none() {
            let ids = lib.sources.iter().enumerate().map(|(n, s)| ((self.id_of)(s), n)).collect();
            self.library.as_mut()?.by_id = Some(ids);
        }
        let lib = self.library.as_ref()?;
        let &n = lib.by_id.as_ref()?.get(id)?;
        let s = lib.sources[n].clone();
        let new_row = if self.is_recorded(&s) { None } else { Some(s.clone()) };
        Some(Found::Here { folder: s.relative_path, how: How::Id, new_row })
    }

    fn by_content(&mut self, entry: &CloudEntry, sha: &str) -> Found {
        let want = sha.to_lowercase();
        let Ok(rows) = self.phone.same_size(entry.size) else { return Found::CannotTell };
        let mut chosen: Vec<PhoneRow> = rows.into_iter().filter(|r| r.size_bytes == entry.size).collect();
        let name = plain_name(&entry.name);
        chosen.sort_by_key(|r| (r.trashed, plain_name(&r.name) != name, r.taken_ms.abs_diff(entry.taken_ms), std::cmp::Reverse(r.media_id)));
        chosen.truncate(self.cap);
        // A file in the library beats one in Trash; the original view beats the redacted one (only that one earns a row).
        let (live, trashed): (Vec<PhoneRow>, Vec<PhoneRow>) = chosen.into_iter().partition(|r| !r.trashed);
        for group in [live, trashed] {
            let mut read_as_original = Vec::new();
            for c in group {
                let fp = match self.hash_of(&c, View::Original) {
                    Err(NoLocation) => return Found::CannotTell,
                    Ok(None) => continue,
                    Ok(Some(fp)) => fp,
                };
                if fp.sha256 == want {
                    return self.hit(&c, How::Content);
                }
                read_as_original.push(c);
            }
            // The redacted view only of a row whose original was read and did not match.
            for c in read_as_original {
                match self.hash_of(&c, View::Redacted) {
                    Err(NoLocation) => return Found::CannotTell,
                    Ok(Some(fp)) if fp.sha256 == want => return self.hit(&c, How::Redacted),
                    _ => {}
                }
            }
        }
        Found::NotHere
    }

    fn hit(&self, row: &PhoneRow, how: How) -> Found {
        if row.trashed {
            return Found::InTrash;
        }
        // A ledger row only for the file exactly as it is (the original view), and only when the library item is the row read.
        let new_row = if how == How::Content {
            self.library
                .as_ref()
                .and_then(|lib| lib.by_media.get(&row.media_id).map(|&n| &lib.sources[n]))
                .filter(|s| s.size_bytes == row.size_bytes && s.modified_ms == row.modified_ms && !self.is_recorded(s))
                .cloned()
        } else {
            None
        };
        Found::Here { folder: row.relative_path.clone(), how, new_row }
    }

    /// `c`'s bytes as `view`, read between two looks at its row: the row must be the same before and after and the bytes
    /// read its size, or the read is thrown away and done again, `TRIES` times. `None`: gone, not read, or still changing.
    fn hash_of(&mut self, c: &PhoneRow, view: View) -> Result<Option<Fingerprint>, NoLocation> {
        let slot = if view == View::Original { 0 } else { 1 };
        for _ in 0..TRIES {
            let Some(before) = self.row_now(c) else { return Ok(None) };
            if before.size_bytes != c.size_bytes || before.trashed != c.trashed {
                return Ok(None);
            }
            if let Some(fp) = self.hashes.get(&before).and_then(|h| h[slot].clone()) {
                return Ok(Some(fp));
            }
            let fp = match self.phone.hash(before.clone(), view) {
                Ok(fp) => fp,
                Err(PortError::NoLocationAccess) => return Err(NoLocation),
                Err(_) => return Ok(None),
            };
            let Some(after) = self.row_now(c) else { return Ok(None) };
            if after == before && fp.size == before.size_bytes {
                self.hashes.entry(before).or_default()[slot] = Some(fp.clone());
                return Ok(Some(fp));
            }
        }
        Ok(None)
    }

    fn row_now(&self, c: &PhoneRow) -> Option<PhoneRow> {
        self.phone.row(c.clone()).ok().flatten()
    }
}

/// A name as it compares for ordering: without case, and without the prefix Android gives a file in Trash.
fn plain_name(name: &str) -> String {
    let rest = name.strip_prefix(".trashed-").and_then(|r| {
        let digits = r.bytes().take_while(u8::is_ascii_digit).count();
        (digits > 0).then(|| r[digits..].strip_prefix('-')).flatten()
    });
    rest.unwrap_or(name).to_lowercase()
}

// ------------------------------------------------------------------------------------------------------ PhoneCopies

struct CopiesLibrary {
    sources: Vec<BackupSource>,
    by_key: HashMap<String, usize>,
    by_id: HashMap<String, usize>,
    by_object: HashMap<String, Vec<BackupRecord>>,
}

/// The phone's own copy of an object of the bucket (docs/CLOUD_BACKUP.md section 13.9): tiers A and B, which name the
/// very file, then its row read again (gone, edited since or in Trash: not the object). The same tiers as
/// `LocalMatch::is_here_cheaply`. The library and the ledger are read once, at the first look that succeeds.
pub struct PhoneCopies {
    phone: Arc<dyn PhoneSide>,
    /// This destination's ledger rows by key, read at the first look.
    records: Arc<dyn Fn() -> HashMap<String, BackupRecord> + Send + Sync>,
    id_of: IdOf,
    library: Mutex<Option<Arc<CopiesLibrary>>>,
}

impl PhoneCopies {
    pub fn new(phone: Arc<dyn PhoneSide>, records: Arc<dyn Fn() -> HashMap<String, BackupRecord> + Send + Sync>, id_of: IdOf) -> PhoneCopies {
        PhoneCopies { phone, records, id_of, library: Mutex::new(None) }
    }

    fn library(&self) -> Option<Arc<CopiesLibrary>> {
        let mut held = self.library.lock().unwrap_or_else(PoisonError::into_inner);
        if let Some(l) = held.as_ref() {
            return Some(l.clone());
        }
        // Kept only when it was read: one failure does not make the phone empty for the rest of the session.
        let sources = self.phone.library().ok()?;
        let records = (self.records)();
        let by_key = sources.iter().enumerate().map(|(n, s)| (s.key.clone(), n)).collect();
        let by_id = sources.iter().enumerate().map(|(n, s)| ((self.id_of)(s), n)).collect();
        let lib = Arc::new(CopiesLibrary { by_object: by_object(&records), sources, by_key, by_id });
        *held = Some(lib.clone());
        Some(lib)
    }

    /// The library file that is the object `id` (tiers A then B), as the library listed it.
    pub fn source_of(&self, id: &str) -> Option<BackupSource> {
        let lib = self.library()?;
        for r in lib.by_object.get(id).map(Vec::as_slice).unwrap_or(&[]) {
            let Some(&n) = lib.by_key.get(&r.key) else { continue };
            let s = &lib.sources[n];
            // An older copy of an edited file is not: its row moved on with the file.
            if s.size_bytes == r.size_bytes && s.modified_ms == r.modified_ms {
                return Some(s.clone());
            }
        }
        lib.by_id.get(id).map(|&n| lib.sources[n].clone())
    }

    /// The content address of the file on this phone that is the object `id`, checked now (still in the library, the same
    /// size and modified time, not in Trash); `None` when it is not, or the phone cannot tell now.
    pub fn uri_of(&self, id: &str) -> Option<String> {
        let s = self.source_of(id)?;
        let probe = PhoneRow {
            media_id: s.media_id,
            relative_path: s.relative_path.clone(),
            name: s.name.clone(),
            size_bytes: s.size_bytes,
            modified_ms: s.modified_ms,
            generation: 0,
            taken_ms: s.taken_ms,
            trashed: false,
            video: false,
            untyped: false,
        };
        let now = self.phone.row(probe).ok().flatten()?;
        if now.trashed || now.size_bytes != s.size_bytes || now.modified_ms != s.modified_ms {
            return None;
        }
        Some(s.uri)
    }
}
