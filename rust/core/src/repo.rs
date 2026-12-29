//! `repo.json` (CLOUD_BACKUP.md sections 2 and 6, CLOUD_DELETE.md section 4): the version a marker says, and what a reader of
//! format 2 makes of it. A newer marker is refused in any spelling; a damaged one is a warning, never a refusal.

use crate::json::{self, Value};
use crate::{Error, Result};

/// The newest marker this reader takes: `gcb` 1, or 2 once a tombstone was written. 3 and above are refused.
pub const MARKER_MAX: i32 = 2;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Repo {
    /// `gcb`. A number past an i32 is `i32::MAX`: a newer version, never damage.
    pub version: i32,
    /// Informational only: opening `k` is the test.
    pub check: Option<String>,
}

/// What a strict `repo.json` says, or `None` when it is not an object with a whole `gcb` (damage, not a newer format).
pub fn parse_repo(bytes: &[u8]) -> Option<Repo> {
    let o = json::parse_bytes(bytes).ok()?;
    let version = match o.get("gcb")? {
        Value::Int(g) => i32::try_from(*g).ok().or((*g > 0).then_some(i32::MAX))?,
        // Only a whole number past an i64 is kept as digits alone.
        Value::Num(t) if t.bytes().all(|c| c.is_ascii_digit()) => i32::MAX,
        _ => return None,
    };
    let check = match o.get("check") {
        Some(Value::Str(c)) => Some(c.clone()),
        _ => None,
    };
    Some(Repo { version, check })
}

/// The version a marker's bytes say: strictly first, then by looking for the field itself as the Kotlin, Swift and viewer
/// readers do (`["']gcb["']\s*[:=]>?\s*["']?\+?(\d{1,64})`), so a newer marker this reader cannot parse is still seen as newer.
pub fn marker_version(bytes: &[u8]) -> Option<i32> {
    if let Some(repo) = parse_repo(bytes) {
        return Some(repo.version);
    }
    // The pattern is ASCII, and no byte of a UTF-8 sequence is, so the raw bytes match where a lenient decoding would.
    let digits = (0..bytes.len()).find_map(|i| gcb_field(bytes, i))?;
    let value: Vec<u8> = digits.iter().copied().skip_while(|c| *c == b'0').collect();
    if value.len() > 10 {
        return Some(i32::MAX);
    }
    let n = value.iter().fold(0u64, |n, c| n * 10 + u64::from(c - b'0'));
    Some(i32::try_from(n).unwrap_or(i32::MAX))
}

/// The digits of the pattern when it matches at `i`. Each part's characters differ from the next part's, so a greedy walk
/// finds what the pattern finds.
fn gcb_field(s: &[u8], mut i: usize) -> Option<&[u8]> {
    let at = |i: usize, ok: fn(u8) -> bool| s.get(i).is_some_and(|c| ok(*c));
    let quote: fn(u8) -> bool = |c| c == b'"' || c == b'\'';
    let space: fn(u8) -> bool = |c| matches!(c, b' ' | b'\t' | b'\n' | 0x0b | 0x0c | b'\r');
    if !at(i, quote) || s.get(i + 1..i + 4) != Some(b"gcb") || !at(i + 4, quote) {
        return None;
    }
    i += 5;
    while at(i, space) {
        i += 1;
    }
    if !at(i, |c| c == b':' || c == b'=') {
        return None;
    }
    i += 1;
    if at(i, |c| c == b'>') {
        i += 1;
    }
    while at(i, space) {
        i += 1;
    }
    if at(i, quote) {
        i += 1;
    }
    if at(i, |c| c == b'+') {
        i += 1;
    }
    let n = s.get(i..)?.iter().take(64).take_while(|c| c.is_ascii_digit()).count();
    s.get(i..i + n).filter(|d| !d.is_empty())
}

/// Whether a marker says a version above [`MARKER_MAX`] in any spelling: such a marker is refused and never written over.
pub fn is_newer(bytes: &[u8]) -> bool {
    marker_version(bytes).is_some_and(|v| v > MARKER_MAX)
}

/// What a reader of format 2 makes of a `repo.json` it found.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Marker {
    /// Strict JSON with a `gcb` of 1 or 2.
    Version(i32),
    /// Says no version this reader takes and none newer (garbage, an empty file, a `gcb` of 0, a 1 or 2 the strict reader
    /// refuses): a warning, which a writer repairs once `k` opens.
    Damaged,
}

/// A marker this reader takes, or [`Error::Newer`] for a `gcb` above [`MARKER_MAX`] however it is spelled, which is checked
/// before the index is read.
pub fn read_marker(bytes: &[u8]) -> Result<Marker> {
    if is_newer(bytes) {
        return Err(Error::Newer);
    }
    Ok(match parse_repo(bytes) {
        Some(r) if (1..=MARKER_MAX).contains(&r.version) => Marker::Version(r.version),
        _ => Marker::Damaged,
    })
}
