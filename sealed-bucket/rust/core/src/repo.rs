//! `repo.json` (CLOUD_BACKUP.md sections 2 and 6, CLOUD_DELETE.md section 4): what a marker is to a reader of format 2. A newer
//! marker is refused in any spelling; a damaged one is a warning, never a refusal. Rust reads no marker before format 2.

use crate::json::{self, Value};
use crate::{Error, Result};

/// The newest marker this reader takes: `gcb` 1, or 2 once a tombstone was written. 3 and above are refused.
pub const MARKER_MAX: i32 = 2;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Repo {
    /// `gcb`, held to the i32 range: a number past it is a newer version (or, below it, no version), never damage.
    pub version: i32,
    /// Informational only: opening `k` is the test.
    pub check: Option<String>,
    /// `r`, when the marker was raised to 2, when it is a JSON integer of 0 or more.
    pub raised_ms: Option<i64>,
}

/// What a strict `repo.json` says, or `None` when it is not an object whose `gcb` is a JSON integer.
pub fn parse_repo(bytes: &[u8]) -> Option<Repo> {
    let o = json::parse_bytes(bytes).ok()?;
    let version = match o.get("gcb")? {
        Value::Int(g) => i32::try_from(*g).unwrap_or(if *g > 0 { i32::MAX } else { i32::MIN }),
        // A whole number past an i64 is kept as written: digits, after a `-` when it is negative.
        Value::Num(t) if t.strip_prefix('-').unwrap_or(t).bytes().all(|c| c.is_ascii_digit()) => {
            if t.starts_with('-') { i32::MIN } else { i32::MAX }
        }
        _ => return None,
    };
    let check = match o.get("check") {
        Some(Value::Str(c)) => Some(c.clone()),
        _ => None,
    };
    let raised_ms = match o.get("r") {
        Some(Value::Int(r)) if *r >= 0 => Some(*r),
        _ => None,
    };
    Some(Repo { version, check, raised_ms })
}

/// The version a marker's bytes say: strictly first, then by looking for the field itself as version 1's readers do
/// (`["']gcb["']\s*[:=]>?\s*["']?\+?(\d{1,64})`), so a newer marker this reader cannot parse is still seen as newer.
pub fn marker_version(bytes: &[u8]) -> Option<i32> {
    parse_repo(bytes).map(|r| r.version).or_else(|| says(bytes))
}

/// What a marker's text says by the pattern alone, a number past an i32 being `i32::MAX`.
fn says(bytes: &[u8]) -> Option<i32> {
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

/// What a reader of format 2 makes of a `repo.json` it found (`vectors/lines2/markers.json`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Marker {
    /// Strict JSON with a `gcb` of 1 or 2. `raised_ms` is the `r` of a 2; `None` for a 2 is "just raised" (a writer writes it
    /// once and a purge waits a day from then), and always for a 1.
    Accepted { version: i32, raised_ms: Option<i64> },
    /// Says no version this reader takes and none newer: a warning, never a refusal. `says` is the 1 or 2 its text says,
    /// which counts for a repair (a `gcb` of 0 or less, or a text that says nothing, says none).
    Damaged { says: Option<i32> },
}

/// A marker this reader takes or shows as damaged, or [`Error::Newer`] for a `gcb` above [`MARKER_MAX`] however it is spelled,
/// which is checked before the index is read.
pub fn read_marker(bytes: &[u8]) -> Result<Marker> {
    if let Some(r) = parse_repo(bytes) {
        return match r.version {
            v if v > MARKER_MAX => Err(Error::Newer),
            v if v >= 1 => Ok(Marker::Accepted { version: v, raised_ms: r.raised_ms.filter(|_| v == 2) }),
            _ => Ok(Marker::Damaged { says: None }),
        };
    }
    match says(bytes) {
        Some(v) if v > MARKER_MAX => Err(Error::Newer),
        v => Ok(Marker::Damaged { says: v.filter(|v| *v >= 1) }),
    }
}

/// The version a repair writes: never lower than what the marker says, the format saved on this phone, or 2 when the index
/// holds a line that raises the marker (section 4). A reader writes nothing; this is for the host that does.
pub fn repair_version(says: Option<i32>, saved: Option<i32>, raises: bool) -> i32 {
    [1, says.unwrap_or(1), saved.unwrap_or(1), if raises { 2 } else { 1 }].into_iter().max().unwrap_or(1)
}
