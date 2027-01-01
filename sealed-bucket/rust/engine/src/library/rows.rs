//! Kotlin `CloudLibraryApi` (the library half), `PackedRows` and `FolderMarks`: the rows a screen shows, the state of a
//! visit and its health. The restore half of `CloudLibraryApi` is S5's (`restore::queue`).

use crate::entry::CloudEntry;
use crate::error::CloudWhy;
use std::collections::HashSet;
use std::sync::{Arc, Mutex, PoisonError};

/// Info's "On this phone: yes, in DCIM/Camera / in Trash / not found / not checked".
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PhonePlace {
    Here { folder: String },
    InTrash,
    NotFound,
    NotChecked,
}

/// What the list could not say (Kotlin `LibraryHealth`). Counts only.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct LibraryHealth {
    /// Index segments that do not open or have no valid first line (plus one when the listing was cut).
    pub unreadable: u32,
    /// Segment numbers no segment carries.
    pub gaps: u32,
    /// Damaged lines of segments that open.
    pub bad_lines: u32,
    /// Items the last backup check found missing in the bucket.
    pub lost: u32,
    /// The bucket's key object is missing: the list was read with this phone's key.
    pub key_object_missing: bool,
    /// Deletions in the list that could not be read (they are among `bad_lines`): an item deleted from the backup may
    /// still be shown.
    pub damaged_deletes: u32,
    /// Whether the bucket's own objects were compared with the list in this visit.
    pub objects: ObjectsCheck,
    /// Files in the bucket that no part of the list names, shown here from their own records (the next backup writes
    /// them into the list).
    pub unlisted: u32,
    /// Files in the bucket that no part of the list names and that are **not** shown: their records could not be read in
    /// this visit.
    pub hidden: u32,
    /// Whether another look could show some of `hidden` (a read failed, or records were kept for the next). False: only
    /// the backup's own check adds them.
    pub more_to_read: bool,
}

/// How far a visit has set the list beside the bucket's own objects (Kotlin `ObjectsCheck`): one listing of `o/`, a page of
/// 1,000 names a request.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum ObjectsCheck {
    /// Not looked at: a saved list, or a visit that has not come to it yet.
    #[default]
    NotChecked,
    /// Being looked at now ("Checking your library"); the rows are what the list names so far.
    Checking,
    /// Every object was listed and compared with the list.
    Checked,
    /// The look could not be finished (the network, mobile data not allowed, a listing that does not end): files may be in
    /// the bucket and not here.
    Partial,
}

impl LibraryHealth {
    /// A part of the list cannot be read (a segment, a number no segment carries, a line). What it named may still be
    /// shown: `complete` says.
    pub fn damaged(&self) -> bool {
        self.unreadable != 0 || self.gaps != 0 || self.bad_lines != 0
    }

    /// **Everything the bucket holds is in the rows**: its objects were listed in this visit and each one is named, by the
    /// list or by its own record. A damaged part of the list does not take this away once that is so (what it named is
    /// shown from the objects themselves); a look that was not made, or not finished, or that left files out, always does.
    pub fn complete(&self) -> bool {
        self.objects == ObjectsCheck::Checked && self.hidden == 0
    }
}

/// What the library screen shows (Kotlin `LibraryState`); `rows` is the list to draw, `None`: nothing to draw.
#[derive(Debug, Clone)]
pub enum LibraryState {
    Idle,
    /// `done` of `total` segments fetched (`total` 0 while the listing is read), with the saved list meanwhile when there is one.
    Reading { done: u32, total: u32, rows: Option<LibraryRows>, saved_at_ms: i64 },
    Ready { rows: LibraryRows, health: LibraryHealth, saved_at_ms: i64, fresh: bool },
    Offline { rows: Option<LibraryRows>, saved_at_ms: i64 },
    NeedsMeteredOk { estimate_bytes: u64, rows: Option<LibraryRows>, saved_at_ms: i64 },
    /// `rows` only when the saved list is still this backup's (the bucket could not be reached); never for a refused repository.
    Refused { why: CloudWhy, rows: Option<LibraryRows>, saved_at_ms: i64 },
}

impl LibraryState {
    pub fn rows(&self) -> Option<&LibraryRows> {
        match self {
            LibraryState::Idle => None,
            LibraryState::Ready { rows, .. } => Some(rows),
            LibraryState::Reading { rows, .. } | LibraryState::Offline { rows, .. } | LibraryState::NeedsMeteredOk { rows, .. } | LibraryState::Refused { rows, .. } => {
                rows.as_ref()
            }
        }
    }
}

/// One row, for fakes and tests (Kotlin `LibraryRow`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LibraryRow {
    pub entry: CloudEntry,
    pub on_phone: PhonePlace,
    pub private_folder: bool,
}

// ------------------------------------------------------------------------------------------------------------ the marks

/// How a folder's private mark is asked (Kotlin `privateFolder` and `privateMarks`).
#[derive(Clone, Default)]
pub enum Marks {
    /// No folder is marked.
    #[default]
    None,
    /// Asked at every look (one look-up in the store's set).
    Each(Arc<dyn Fn(&str) -> bool + Send + Sync>),
    /// The marked folders as they are now, a new `Arc` at every change: each folder is looked up once per change.
    Set(Arc<dyn Fn() -> Arc<HashSet<String>> + Send + Sync>),
}

/// Whether a folder of the rows is marked private now (Kotlin `FolderMarks`): a mark made at any time applies to the next look.
pub(crate) struct FolderMarks {
    folders: Vec<String>,
    marks: Marks,
    seen: Mutex<Option<(Arc<HashSet<String>>, Arc<Vec<bool>>)>>,
}

impl FolderMarks {
    pub(crate) fn new(folders: Vec<String>, marks: Marks) -> FolderMarks {
        FolderMarks { folders, marks, seen: Mutex::new(None) }
    }

    fn is_marked(&self, folder: u32) -> bool {
        let Some(name) = self.folders.get(folder as usize) else { return false };
        match &self.marks {
            Marks::None => false,
            Marks::Each(ask) => ask(name),
            Marks::Set(source) => {
                let now = source();
                let mut seen = self.seen.lock().unwrap_or_else(PoisonError::into_inner);
                let answers = match &*seen {
                    Some((set, answers)) if Arc::ptr_eq(set, &now) => answers.clone(),
                    _ => {
                        let answers = Arc::new(self.folders.iter().map(|f| now.contains(f)).collect::<Vec<_>>());
                        *seen = Some((now, answers.clone()));
                        answers
                    }
                };
                answers.get(folder as usize).copied().unwrap_or(false)
            }
        }
    }

    fn memory_bytes(&self) -> u64 {
        self.folders.iter().map(|f| 24 + f.len() as u64).sum::<u64>() + self.folders.len() as u64
    }
}

// ------------------------------------------------------------------------------------------------------------ the rows

pub(crate) const ID: usize = 32;
pub(crate) const PRIVATE: u8 = 1;
pub(crate) const THUMB: u8 = 2;
pub(crate) const VIDEO: u8 = 4;
pub(crate) const LOST: u8 = 8;
pub(crate) const PHONE: u8 = 16;

/// One row's columns: plain values only, no pointer, so a long list is one block of memory.
#[derive(Debug, Clone, Copy)]
pub(crate) struct Row {
    pub id: [u8; ID],
    pub taken_ms: i64,
    pub size: u64,
    pub width: u32,
    pub height: u32,
    pub mime: u32,
    pub folder: u32,
    pub older: u32,
    /// The segment its newest write is in, and the one its plaintext hash came from (-1: none).
    pub seg: u32,
    pub hash_seg: i32,
}

/// An older copy of a row's file (the same folder, name and bytes).
#[derive(Debug, Clone, Copy)]
pub(crate) struct Older {
    pub owner: u32,
    pub id: [u8; ID],
    pub seg: u32,
    pub hash_seg: i32,
}

/// Where an entry can be read from (Kotlin `PackedRows.Where`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub(crate) struct Where {
    pub id: String,
    pub seg: u32,
    pub hash_seg: i32,
}

pub(crate) struct Columns {
    pub rows: Vec<Row>,
    pub entry_count: u32,
    pub entry_bytes: u64,
    pub mimes: Vec<String>,
    /// Row numbers sorted by id.
    pub by_id: Vec<u32>,
    /// The segments' names in the order the bucket listed them: what `seg` points into.
    pub seg_names: Vec<String>,
    /// Sorted by their row, then newest first.
    pub older: Vec<Older>,
    pub marks: FolderMarks,
}

/// The list of the bucket (Kotlin `PackedRows` behind `LibraryRows`): sorted by date taken, newest first, rows without a date
/// last, by id inside a date. One row per file; copies with the same folder, name and bytes are folded under the newest. No
/// names: the index reads them from the saved segment when asked. Cheap to clone (the columns are shared).
#[derive(Clone)]
pub struct LibraryRows {
    cols: Arc<Columns>,
    /// One byte a row: the flags (`withOnPhone` copies only these).
    flags: Arc<Vec<u8>>,
    /// The phone was asked (see `marks_known`).
    marks_known: bool,
}

impl core::fmt::Debug for LibraryRows {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.debug_struct("LibraryRows").field("size", &self.size()).field("entries", &self.cols.entry_count).finish()
    }
}

pub(crate) fn hex(id: &[u8; ID]) -> String {
    gcb_core::to_hex(id)
}

/// The 32 bytes of an id of 64 lower-case hex characters, or `None`.
pub(crate) fn parse_id(text: &str) -> Option<[u8; ID]> {
    if text.len() != 2 * ID {
        return None;
    }
    gcb_core::hex_array::<ID>(text).ok()
}

impl LibraryRows {
    pub(crate) fn new(cols: Columns, flags: Vec<u8>) -> LibraryRows {
        LibraryRows { cols: Arc::new(cols), flags: Arc::new(flags), marks_known: false }
    }

    /// No rows (Kotlin `LibraryRows.EMPTY`).
    pub fn empty() -> LibraryRows {
        let cols = Columns {
            rows: Vec::new(),
            entry_count: 0,
            entry_bytes: 0,
            mimes: Vec::new(),
            by_id: Vec::new(),
            seg_names: Vec::new(),
            older: Vec::new(),
            marks: FolderMarks::new(Vec::new(), Marks::None),
        };
        LibraryRows::new(cols, Vec::new())
    }

    fn row(&self, i: u32) -> Option<&Row> {
        self.cols.rows.get(i as usize)
    }

    fn has(&self, i: u32, bit: u8) -> bool {
        self.flags.get(i as usize).is_some_and(|f| f & bit != 0)
    }

    pub fn size(&self) -> u32 {
        self.cols.rows.len() as u32
    }

    /// Every entry the list holds, older copies included, and their bytes (the footer's "N items, X GB in the bucket").
    pub fn entry_count(&self) -> u32 {
        self.cols.entry_count
    }

    pub fn entry_bytes(&self) -> u64 {
        self.cols.entry_bytes
    }

    pub fn id(&self, i: u32) -> String {
        self.row(i).map(|r| hex(&r.id)).unwrap_or_default()
    }

    pub fn taken_ms(&self, i: u32) -> i64 {
        self.row(i).map_or(0, |r| r.taken_ms)
    }

    pub fn size_bytes(&self, i: u32) -> u64 {
        self.row(i).map_or(0, |r| r.size)
    }

    pub fn mime(&self, i: u32) -> String {
        self.row(i).and_then(|r| self.cols.mimes.get(r.mime as usize)).cloned().unwrap_or_default()
    }

    pub fn is_video(&self, i: u32) -> bool {
        self.has(i, VIDEO)
    }

    pub fn width(&self, i: u32) -> u32 {
        self.row(i).map_or(0, |r| r.width)
    }

    pub fn height(&self, i: u32) -> u32 {
        self.row(i).map_or(0, |r| r.height)
    }

    /// The backup said so when it ran (v1's `p`), or the row's folder is marked private now.
    pub fn is_private(&self, i: u32) -> bool {
        self.has(i, PRIVATE) || self.row(i).is_some_and(|r| self.cols.marks.is_marked(r.folder))
    }

    /// The bucket holds a thumbnail (`th`).
    pub fn has_thumb(&self, i: u32) -> bool {
        self.has(i, THUMB)
    }

    /// Known to be on this phone (the cheap checks only).
    pub fn on_phone(&self, i: u32) -> bool {
        self.has(i, PHONE)
    }

    /// Whether the phone was asked for these rows (Kotlin: the rows are not `MarksPending`). False while the look at the
    /// phone has not come back, or when the phone could not be asked: then no row is marked, and "Not on this phone" is not
    /// known (a filter lists none, a tile asks the phone first).
    pub fn marks_known(&self) -> bool {
        self.marks_known
    }

    /// These rows with nothing known of the phone yet (Kotlin `MarksPending`).
    pub fn marks_pending(&self) -> LibraryRows {
        LibraryRows { cols: self.cols.clone(), flags: Arc::new(self.flags.iter().map(|f| f & !PHONE).collect()), marks_known: false }
    }

    /// The last backup check found the object missing.
    pub fn lost(&self, i: u32) -> bool {
        self.has(i, LOST)
    }

    /// Older copies of the same file in the bucket ("+N older").
    pub fn older_count(&self, i: u32) -> u32 {
        self.row(i).map_or(0, |r| r.older)
    }

    /// The row of `id`, or -1.
    pub fn index_of(&self, id: &str) -> i64 {
        let Some(raw) = parse_id(id) else { return -1 };
        self.find(&raw).map_or(-1, i64::from)
    }

    fn find(&self, raw: &[u8; ID]) -> Option<u32> {
        let rows = &self.cols.rows;
        let at = self.cols.by_id.binary_search_by(|r| rows[*r as usize].id.cmp(raw)).ok()?;
        Some(self.cols.by_id[at])
    }

    /// These rows with exactly the files of `on_phone` (ids) marked as on this phone; every other column is shared.
    pub fn with_on_phone(&self, on_phone: &[String]) -> LibraryRows {
        let mut next: Vec<u8> = self.flags.iter().map(|f| f & !PHONE).collect();
        for id in on_phone {
            if let Some(row) = parse_id(id).and_then(|raw| self.find(&raw)) {
                next[row as usize] |= PHONE;
            }
        }
        LibraryRows { cols: self.cols.clone(), flags: Arc::new(next), marks_known: true }
    }

    /// Where the entry of `id` can be read (a row, or an older copy), or `None` when this list does not hold it.
    pub(crate) fn where_of(&self, id: &str) -> Option<Where> {
        let raw = parse_id(id)?;
        if let Some(row) = self.find(&raw) {
            let r = &self.cols.rows[row as usize];
            return Some(Where { id: id.to_owned(), seg: r.seg, hash_seg: r.hash_seg });
        }
        self.cols.older.iter().find(|o| o.id == raw).map(|o| Where { id: id.to_owned(), seg: o.seg, hash_seg: o.hash_seg })
    }

    /// Whether the list names `id`, as a row or as an older copy.
    pub(crate) fn holds(&self, raw: &[u8; ID]) -> bool {
        self.find(raw).is_some() || self.cols.older.iter().any(|o| o.id == *raw)
    }

    /// Whether every id `other` names (its rows and their older copies) is named here too.
    pub(crate) fn holds_all(&self, other: &LibraryRows) -> bool {
        let mine: HashSet<&[u8; ID]> = self.cols.rows.iter().map(|r| &r.id).chain(self.cols.older.iter().map(|o| &o.id)).collect();
        other.cols.rows.iter().map(|r| &r.id).chain(other.cols.older.iter().map(|o| &o.id)).all(|id| mine.contains(id))
    }

    /// Where the entry of every id of these rows can be read: each row's, then each older copy's.
    pub(crate) fn every_where(&self) -> Vec<Where> {
        let rows = self.cols.rows.iter().map(|r| Where { id: hex(&r.id), seg: r.seg, hash_seg: r.hash_seg });
        rows.chain(self.cols.older.iter().map(|o| Where { id: hex(&o.id), seg: o.seg, hash_seg: o.hash_seg })).collect()
    }

    /// The older copies of the file of row `row`, newest first.
    pub(crate) fn older_where(&self, row: u32) -> Vec<Where> {
        let older = &self.cols.older;
        let lo = older.partition_point(|o| o.owner < row);
        older[lo..].iter().take_while(|o| o.owner == row).map(|o| Where { id: hex(&o.id), seg: o.seg, hash_seg: o.hash_seg }).collect()
    }

    pub(crate) fn seg_names(&self) -> &[String] {
        &self.cols.seg_names
    }

    /// What the columns weigh, so a test can hold it to its budget.
    pub fn memory_bytes(&self) -> u64 {
        let c = &self.cols;
        let strings = |v: &[String]| v.iter().map(|s| 24 + s.len() as u64).sum::<u64>();
        (c.rows.len() * core::mem::size_of::<Row>() + c.older.len() * core::mem::size_of::<Older>() + c.by_id.len() * 4 + self.flags.len()) as u64
            + strings(&c.mimes)
            + strings(&c.seg_names)
            + c.marks.memory_bytes()
    }
}

// ------------------------------------------------------------------------------------------------------------ run-side lists

use crate::backup::content_ids::{ContentIds, ContentSource};
use crate::error::OpenWhy;
use crate::library::index::{EntryError, LibraryIndex, Visit};
use crate::ports::Log;

/// What a backup run reads of the bucket to skip files it holds already (Kotlin `LibraryContents`, docs/CLOUD_BACKUP.md
/// 13.14): the library's index over a session of the run's own, so the segments the library saved are not asked for again.
/// Only a list read now is used; the session is closed once it is read.
pub struct LibraryContents {
    index: LibraryIndex,
    log: Arc<dyn Log>,
}

impl LibraryContents {
    pub fn new(index: LibraryIndex, log: Arc<dyn Log>) -> LibraryContents {
        LibraryContents { index, log }
    }

    pub fn close(&self) {
        self.index.reader().close();
    }
}

impl ContentSource for LibraryContents {
    fn read(&self) -> Option<ContentIds> {
        let out = match self.index.visit(false, &|_, _| {}, None) {
            Visit::Done { .. } => self.index.contents(),
            other => {
                let kind = match other {
                    Visit::Offline(_) => "Offline",
                    Visit::NeedsMetered { .. } => "NeedsMetered",
                    Visit::Refused(_) => "Refused",
                    Visit::Unreachable(_) => "Unreachable",
                    _ => "Closed",
                };
                self.log.i("LibraryContents".to_owned(), format!("read: no list now, {kind}"));
                None
            }
        };
        self.close();
        out
    }
}

/// Why the restore's list cannot answer now (Kotlin's exceptions of `LibraryRestoreList.entry`): nothing is decided.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ListError {
    /// The list cannot be had for the network (none, mobile data not allowed, the bucket did not answer): pause for it.
    Network(OpenWhy),
    /// The bucket refuses: the run stops with this reason.
    Refused(CloudWhy),
    /// Not whole now, or a part that holds the id cannot be read now: the run pauses.
    NotWhole,
    /// The session is closed: the run's stop.
    Closed,
}

struct ReadState {
    whole: bool,
    network: Option<OpenWhy>,
}

/// The restore's list (Kotlin `LibraryRestoreList`): the bucket's index read once per run over the run's own session, so a run
/// names files only from the bucket's own list. `entry` is `Ok(None)` **only when a list that is complete now does not name
/// the id**: the list was read, the bucket's own objects were listed and compared with it (`LibraryIndex::check_objects`),
/// and every object is named, by a segment or by its own record.
pub struct LibraryRestoreList {
    index: LibraryIndex,
    allow_metered: bool,
    read: Mutex<Option<ReadState>>,
}

impl LibraryRestoreList {
    pub fn new(index: LibraryIndex, allow_metered: bool) -> LibraryRestoreList {
        LibraryRestoreList { index, allow_metered, read: Mutex::new(None) }
    }

    pub fn entry(&self, id: &str) -> Result<Option<CloudEntry>, ListError> {
        let mut read = self.read.lock().unwrap_or_else(PoisonError::into_inner);
        if read.is_none() {
            *read = Some(self.read_list()?);
        }
        let r = read.as_ref().ok_or(ListError::NotWhole)?;
        match self.index.entry_or_err(id) {
            Ok(Some(e)) => Ok(Some(e)),
            Ok(None) if r.whole => Ok(None),
            Ok(None) => Err(r.network.map_or(ListError::NotWhole, ListError::Network)),
            Err(EntryError::Closed) => Err(ListError::Closed),
            Err(_) => Err(ListError::NotWhole),
        }
    }

    /// `id` is one the list says was deleted from the backup (Kotlin `deleted`). False before a read, for a look at the
    /// objects that did not end complete, and unless **the list itself was read whole** in this run (its listing to the
    /// end, every segment opened: `LibraryIndex::read_whole`, as `LibraryVisit::deleted` asks): a part that was not read
    /// may hold the entry that put the file back after the deletion. Such an item fails as missing, is not restored, and
    /// the run goes on. (A held object of a deleted id is not counted against the list: the purge never erases one while
    /// the list is damaged, so such a count would never clear.)
    pub fn deleted(&self, id: &str) -> bool {
        let read = self.read.lock().unwrap_or_else(PoisonError::into_inner);
        read.as_ref().is_some_and(|r| r.whole) && self.index.read_whole() == Some(true) && self.index.deleted().is_some_and(|d| d.contains_key(id))
    }

    fn read_list(&self) -> Result<ReadState, ListError> {
        // What is saved still names files truly (its parts are sealed with this key); only an id it does not name proves nothing.
        let saved = |s: Option<_>, why| s.map(|_| ReadState { whole: false, network: Some(why) }).ok_or(ListError::Network(why));
        match self.index.visit(self.allow_metered, &|_, _| {}, None) {
            // The bucket's own objects are listed and compared with the list: a file whose entry is in no segment is
            // named from its own record, and only a look that ended whole lets an id be called missing.
            Visit::Done { .. } => match self.index.check_objects(self.allow_metered, &|_, _| {}) {
                Some(checked) => Ok(ReadState { whole: checked.health.complete(), network: None }),
                None => Err(ListError::Closed),
            },
            Visit::Unreachable(s) => saved(s, OpenWhy::Unreachable),
            Visit::Offline(s) => saved(s, OpenWhy::Offline),
            Visit::NeedsMetered { saved: s, .. } => saved(s, OpenWhy::NeedsMetered),
            Visit::Refused(why) => Err(ListError::Refused(why)),
            Visit::Closed => Err(ListError::Closed),
        }
    }
}
