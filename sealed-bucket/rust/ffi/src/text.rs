//! The format's readers of what a bucket or a server sends: an index line and a whole segment (one call a segment, every
//! row in its answer), an object's header, a `Content-Range` and a presigned object address. Each verdict is typed, so a
//! host tells damage from a newer format without reading a message. Read-only: no key, nothing sealed.

use gcb_core::format;
use gcb_core::{Error, container, index, repo, share};

/// One file's entry as a segment or the journal holds it (spec/FORMAT.md section 5). Sizes and times as `i64`.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct IndexEntry {
    pub id: String,
    pub name: String,
    pub folder: String,
    pub mime: String,
    pub size: i64,
    pub modified_ms: i64,
    pub taken_ms: i64,
    pub width: i32,
    pub height: i32,
    pub private_folder: bool,
    pub sha256: Option<String>,
    pub thumbnail: bool,
    pub at_ms: i64,
    pub rebuilt: bool,
}

impl From<index::Entry> for IndexEntry {
    fn from(e: index::Entry) -> Self {
        IndexEntry {
            id: e.id,
            name: e.name,
            folder: e.folder,
            mime: e.mime,
            // The reader took it from an i64 that is not negative.
            size: i64::try_from(e.size).unwrap_or(i64::MAX),
            modified_ms: e.modified_ms,
            taken_ms: e.taken_ms,
            width: e.width,
            height: e.height,
            private_folder: e.private_folder,
            sha256: e.sha256,
            thumbnail: e.thumbnail,
            at_ms: e.at_ms,
            rebuilt: e.rebuilt,
        }
    }
}

/// What one line is.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum LineRead {
    Entry { entry: IndexEntry },
    /// A `v` above 1: skipped, never guessed at, not damage.
    Newer,
    /// Not strict JSON, not UTF-8, a required field missing or a field of the wrong type.
    Damaged,
}

/// A readable segment: its number, the numbers it replaces (each 1 to 2,147,483,647), its entries in order, and how many of
/// its lines after the first were damaged (the good ones are kept; a newer format's line is neither).
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct IndexSegment {
    pub seq: i32,
    pub replaces: Vec<i32>,
    pub entries: Vec<IndexEntry>,
    pub damaged: i64,
}

/// One metadata line as the UTF-8 the host encoded (the journal decodes leniently first, as it always did).
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn parse_line(line: Vec<u8>) -> LineRead {
    match std::str::from_utf8(&line).map(index::parse_line) {
        Ok(index::Line::Entry(e)) => LineRead::Entry { entry: (*e).into() },
        Ok(index::Line::Newer) => LineRead::Newer,
        Ok(index::Line::Damaged) | Err(_) => LineRead::Damaged,
    }
}

/// A segment's plaintext, read whole in one call; `None` when it is unreadable (not UTF-8, or no segment header first).
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn parse_segment(plain: Vec<u8>) -> Option<IndexSegment> {
    let s = index::parse_segment(&plain).ok()?;
    // Numbers of 1 to i32::MAX, as the reader checked.
    let n = |v: u32| i32::try_from(v).unwrap_or(i32::MAX);
    Some(IndexSegment {
        seq: n(s.seq),
        replaces: s.replaces.into_iter().map(n).collect(),
        entries: s.entries.into_iter().map(IndexEntry::from).collect(),
        damaged: i64::try_from(s.damaged).unwrap_or(i64::MAX),
    })
}

/// A format 2 `del` line (spec/CLOUD_DELETE.md section 3.1): the id was deleted from the backup at `at_ms`, and its objects may
/// be erased once a purger's clock reaches `purge_after_ms`.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct IndexTombstone {
    pub id: String,
    pub at_ms: i64,
    pub purge_after_ms: i64,
}

/// A readable segment by the format 2 rules (section 3.2): as [`IndexSegment`], with its tombstones, the damaged tombstones
/// among its damaged lines, the lines this reader skips (counted: they pause a purge) and whether any line's `v` is an integer
/// of 2 or more (a repair then writes a marker of 2).
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct IndexSegment2 {
    pub seq: i32,
    pub replaces: Vec<i32>,
    pub entries: Vec<IndexEntry>,
    pub tombstones: Vec<IndexTombstone>,
    pub damaged: i64,
    pub damaged_tombstones: i64,
    pub newer: i64,
    pub raises_marker: bool,
}

/// A segment's plaintext by the format 2 rules, read whole in one call; `None` when it is unreadable, as [`parse_segment`] says.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn parse_segment2(plain: Vec<u8>) -> Option<IndexSegment2> {
    let s = index::parse_segment2(&plain).ok()?;
    let n = |v: u32| i32::try_from(v).unwrap_or(i32::MAX);
    let count = |v: usize| i64::try_from(v).unwrap_or(i64::MAX);
    Some(IndexSegment2 {
        seq: n(s.seq),
        replaces: s.replaces.into_iter().map(n).collect(),
        entries: s.entries.into_iter().map(IndexEntry::from).collect(),
        tombstones: s.tombstones.into_iter().map(|t| IndexTombstone { id: t.id, at_ms: t.at_ms, purge_after_ms: t.purge_after_ms }).collect(),
        damaged: count(s.damaged),
        damaged_tombstones: count(s.damaged_tombstones),
        newer: count(s.newer),
        raises_marker: s.raises_marker,
    })
}

/// What a `repo.json` is to a reader of format 2 (spec/CLOUD_DELETE.md section 4).
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum MarkerRead {
    /// Strict JSON with a `gcb` of 1 or 2. `raised_ms` is the `r` of a 2; none for a 2 is "just raised".
    Accepted { version: i32, raised_ms: Option<i64> },
    /// Says no version this reader takes and none newer: a warning, never a refusal. `says` is the 1 or 2 its text says.
    Damaged { says: Option<i32> },
    /// A `gcb` above 2 in any spelling: refused, never written over.
    Newer,
}

/// The marker's verdict, typed: [`repo::read_marker`].
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn read_marker(bytes: Vec<u8>) -> MarkerRead {
    match repo::read_marker(&bytes) {
        Ok(repo::Marker::Accepted { version, raised_ms }) => MarkerRead::Accepted { version, raised_ms },
        Ok(repo::Marker::Damaged { says }) => MarkerRead::Damaged { says },
        Err(_) => MarkerRead::Newer,
    }
}

/// The version a repair of the marker writes, never a lower one than was seen: [`repo::repair_version`].
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn repair_version(says: Option<i32>, saved: Option<i32>, raises: bool) -> i32 {
    repo::repair_version(says, saved, raises)
}

/// What an object's first 24 bytes are, checked against the kind the caller expects.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum HeaderRead {
    /// One of ours of that kind: its 16-byte salt.
    Ok { salt: Vec<u8> },
    /// Shorter than a header, or not `GCB`.
    NotOurs,
    /// Another version of the format.
    OtherVersion,
    /// Another kind, another chunk exponent, a reserved byte set, or a kind the format does not have.
    OtherKind,
}

/// The salt of a header after [`format::parse_header`]'s checks, the refusal typed by which check failed. Only the first 24
/// bytes are read.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn parse_header(header: Vec<u8>, expected_kind: u8) -> HeaderRead {
    match format::parse_header(&header, expected_kind) {
        Ok(salt) => HeaderRead::Ok { salt: salt.to_vec() },
        Err(Error::Damaged("another version of the format")) => HeaderRead::OtherVersion,
        Err(Error::Damaged("a different kind of object")) => HeaderRead::OtherKind,
        Err(_) => HeaderRead::NotOurs,
    }
}

/// Whether a `Content-Range` says exactly bytes `from` to `to` of `total` ([`container::content_range_is`]). A missing
/// header or a negative number is never that range.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn content_range_is(header: Option<String>, from: i64, to: i64, total: i64) -> bool {
    let n = |v: i64| u64::try_from(v).ok();
    match (header, n(from), n(to), n(total)) {
        (Some(h), Some(a), Some(b), Some(t)) => container::content_range_is(&h, a, b, t),
        _ => false,
    }
}

/// Whether a `Content-Range` says bytes 0 to `count - 1` of `total`, or of any total when `total` is `None`
/// ([`container::content_range_starts`]). A count of 0 or less, or a negative total, is never a start.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn content_range_starts(header: Option<String>, count: i64, total: Option<i64>) -> bool {
    let Ok(count) = u64::try_from(count) else { return false };
    let total = match total.map(u64::try_from) {
        None => None,
        Some(Ok(t)) => Some(t),
        Some(Err(_)) => return false,
    };
    container::content_range_starts(header.as_deref(), count, total)
}

/// Whether `url` is the https address of the object `name` (`o/<id>`, `t/<id>`, `s/<id>`): [`share::is_object_url`].
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn is_object_url(url: String, name: String) -> bool {
    share::is_object_url(&url, &name)
}
