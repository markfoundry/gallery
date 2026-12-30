//! CLOUD_BACKUP.md section 5: one file's metadata line, and an index segment (its first line, entries, damaged lines counted).
//! CLOUD_DELETE.md sections 3.1 and 3.2: the same read by the format 2 rules, which add the tombstone line.
//! `parse_line` and `parse_segment` stay the version 1 reader; `parse_line2` and `parse_segment2` are format 2's.
//! A line holding a lone surrogate escape (`"\ud800"`) is damage here, counted and shown like any other damage, where the
//! Kotlin reader kept it: no writer makes one (a writer puts characters as they are, and UTF-8 has no lone surrogate).

use crate::json::{self, Value};
use crate::{Error, Result};

/// The newest line format this reader knows: a line whose `v` is above it is skipped.
pub const LINE_MAX: i64 = 2;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Entry {
    pub id: String,
    pub name: String,
    pub folder: String,
    pub mime: String,
    pub size: u64,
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

#[derive(Debug, PartialEq, Eq)]
pub enum Line {
    Entry(Box<Entry>),
    /// A `v` above 1: skipped, never guessed at, not damage.
    Newer,
    Damaged,
}

struct Damage;

fn field<'a, T>(o: &'a Value, key: &str, pick: impl Fn(&'a Value) -> Option<T>) -> core::result::Result<Option<T>, Damage> {
    match o.get(key) {
        None => Ok(None),
        Some(v) => pick(v).map(Some).ok_or(Damage),
    }
}

fn text(o: &Value, key: &str) -> core::result::Result<Option<String>, Damage> {
    field(o, key, |v| if let Value::Str(s) = v { Some(s.clone()) } else { None })
}

fn int(o: &Value, key: &str) -> core::result::Result<Option<i64>, Damage> {
    field(o, key, |v| if let Value::Int(n) = v { Some(*n) } else { None })
}

fn flag(o: &Value, key: &str) -> core::result::Result<Option<bool>, Damage> {
    field(o, key, |v| if let Value::Bool(b) = v { Some(*b) } else { None })
}

fn int32(o: &Value, key: &str) -> core::result::Result<i32, Damage> {
    int(o, key)?.map_or(Ok(0), |n| i32::try_from(n).map_err(|_| Damage))
}

/// Exactly 64 lower-case hex characters.
pub fn is_id(text: &str) -> bool {
    text.len() == 64 && text.bytes().all(|c| matches!(c, b'0'..=b'9' | b'a'..=b'f'))
}

fn entry_of(o: &Value) -> core::result::Result<Line, Damage> {
    if int(o, "v")?.unwrap_or(1) > 1 {
        return Ok(Line::Newer);
    }
    entry_fields(o).map(|e| Line::Entry(Box::new(e)))
}

/// The fields of a version 1 entry, `v` aside.
fn entry_fields(o: &Value) -> core::result::Result<Entry, Damage> {
    let id = text(o, "id")?.filter(|s| is_id(s)).ok_or(Damage)?;
    let name = text(o, "n")?.ok_or(Damage)?;
    let size = int(o, "s")?.and_then(|n| u64::try_from(n).ok()).ok_or(Damage)?;
    // A JSON null is "no hash" here and only here; an empty hash is damage.
    let sha256 = if o.get("h256") == Some(&Value::Null) { None } else { text(o, "h256")? };
    if sha256.as_deref() == Some("") {
        return Err(Damage);
    }
    Ok(Entry {
        id,
        name,
        folder: text(o, "d")?.unwrap_or_default(),
        mime: text(o, "m")?.unwrap_or_default(),
        size,
        modified_ms: int(o, "mod")?.unwrap_or(0),
        taken_ms: int(o, "t")?.unwrap_or(0),
        width: int32(o, "w")?,
        height: int32(o, "h")?,
        private_folder: flag(o, "p")?.unwrap_or(false),
        sha256,
        thumbnail: flag(o, "th")?.unwrap_or(false),
        at_ms: int(o, "at")?.unwrap_or(0),
        rebuilt: flag(o, "rb")?.unwrap_or(false),
    })
}

/// One metadata line: an entry, a newer format's line, or damage (not JSON, a required field missing, a field of the wrong type).
pub fn parse_line(line: &str) -> Line {
    match json::parse(line) {
        Ok(o @ Value::Obj(_)) => entry_of(&o).unwrap_or(Line::Damaged),
        _ => Line::Damaged,
    }
}

/// A format 2 `del` line: the id was deleted from the backup at `at_ms`, and its objects may be erased once a purger's clock
/// reaches `purge_after_ms` (`pa`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Tombstone {
    pub id: String,
    pub at_ms: i64,
    pub purge_after_ms: i64,
}

#[derive(Debug, PartialEq, Eq)]
pub enum Line2 {
    Entry(Box<Entry>),
    Tombstone(Tombstone),
    /// A `v` above 2, or a `v` 2 line of a kind this reader does not know: skipped, never guessed at, not damage, but counted.
    Newer,
    /// Damage. `tombstone`: a `v` 2 `del` line that rule 7 refuses, which deletes nothing and is counted on its own as well.
    /// `v2`: its `v` is the integer 2 (it raises the marker all the same).
    Damaged { tombstone: bool, v2: bool },
}

impl Line2 {
    const DAMAGED: Line2 = Line2::Damaged { tombstone: false, v2: false };

    /// Whether the line's `v` is an integer of 2 or more: a repair then writes a marker of 2 (CLOUD_DELETE.md section 4).
    pub fn raises_marker(&self) -> bool {
        match self {
            Line2::Entry(_) => false,
            Line2::Tombstone(_) | Line2::Newer => true,
            Line2::Damaged { v2, .. } => *v2,
        }
    }
}

/// One content line by the format 2 rules (CLOUD_DELETE.md section 3.2), the first rule that fits deciding.
pub fn parse_line2(line: &str) -> Line2 {
    match json::parse(line) {
        Ok(o @ Value::Obj(_)) => line2_of(&o).unwrap_or(Line2::DAMAGED),
        _ => Line2::DAMAGED,
    }
}

fn line2_of(o: &Value) -> core::result::Result<Line2, Damage> {
    let v = int(o, "v")?.unwrap_or(1);
    if v > LINE_MAX {
        return Ok(Line2::Newer);
    }
    // A line without `v`, or with a `v` of 1 or less, is never a tombstone: the version 1 rules decide, `k` ignored.
    if v <= 1 {
        return entry_fields(o).map(|e| Line2::Entry(Box::new(e)));
    }
    let Some(Value::Str(kind)) = o.get("k") else { return Ok(Line2::Damaged { tombstone: false, v2: true }) };
    if kind != "del" {
        return Ok(Line2::Newer);
    }
    Ok(tombstone_of(o).map_or(Line2::Damaged { tombstone: true, v2: true }, Line2::Tombstone))
}

/// Rule 7: the fields of a `del` line.
fn tombstone_of(o: &Value) -> core::result::Result<Tombstone, Damage> {
    let id = text(o, "id")?.filter(|s| is_id(s)).ok_or(Damage)?;
    let at_ms = int(o, "at")?.filter(|n| *n >= 0).ok_or(Damage)?;
    let purge_after_ms = int(o, "pa")?.filter(|n| *n >= at_ms).ok_or(Damage)?;
    Ok(Tombstone { id, at_ms, purge_after_ms })
}

#[derive(Debug, PartialEq, Eq)]
pub struct Segment {
    pub seq: u32,
    pub replaces: Vec<u32>,
    pub entries: Vec<Entry>,
    pub damaged: usize,
}

/// Lines end at `\n` only; a line is blank when it holds nothing but ASCII space, tab and `\r`.
fn content_lines(text: &str) -> impl Iterator<Item = &str> {
    text.split('\n').filter(|l| l.bytes().any(|c| !matches!(c, b' ' | b'\t' | b'\r')))
}

fn seq_of(v: &Value) -> Option<u32> {
    match v {
        Value::Int(n) => u32::try_from(*n).ok().filter(|n| (1..=i32::MAX as u32).contains(n)),
        _ => None,
    }
}

/// A segment's number, the numbers it replaces and its content lines after the first. Unreadable (not UTF-8, or no
/// `{"seg":1,"seq":N,...}` first line) is damage as a whole.
fn open_segment(bytes: &[u8]) -> Result<(u32, Vec<u32>, impl Iterator<Item = &str>)> {
    let unreadable = Error::Damaged("an unreadable segment");
    let text = std::str::from_utf8(bytes).map_err(|_| unreadable)?;
    let mut lines = content_lines(text);
    let head = json::parse(lines.next().ok_or(unreadable)?).map_err(|_| unreadable)?;
    if head.get("seg") != Some(&Value::Int(1)) {
        return Err(unreadable);
    }
    let seq = head.get("seq").and_then(seq_of).ok_or(unreadable)?;
    let replaces = match head.get("replaces") {
        None => Vec::new(),
        Some(Value::Arr(a)) => a.iter().map(seq_of).collect::<Option<_>>().ok_or(unreadable)?,
        Some(_) => return Err(unreadable),
    };
    Ok((seq, replaces, lines))
}

/// A segment's plaintext by the version 1 rules (every `v` above 1 skipped).
pub fn parse_segment(bytes: &[u8]) -> Result<Segment> {
    let (seq, replaces, lines) = open_segment(bytes)?;
    let (mut entries, mut damaged) = (Vec::new(), 0);
    for l in lines {
        match parse_line(l) {
            Line::Entry(e) => entries.push(*e),
            Line::Damaged => damaged += 1,
            Line::Newer => {}
        }
    }
    Ok(Segment { seq, replaces, entries, damaged })
}

#[derive(Debug, PartialEq, Eq)]
pub struct Segment2 {
    pub seq: u32,
    pub replaces: Vec<u32>,
    /// In the order written: a tie between two entries goes to the one listed first.
    pub entries: Vec<Entry>,
    pub tombstones: Vec<Tombstone>,
    /// Damaged lines, damaged tombstones included (CLOUD_DELETE.md section 3.5).
    pub damaged: usize,
    /// The damaged tombstones among them.
    pub damaged_tombstones: usize,
    /// Lines this reader skips: not damage, but they pause a purge.
    pub newer: usize,
    /// A line whose `v` is an integer of 2 or more was read.
    pub raises_marker: bool,
}

/// A segment's plaintext by the format 2 rules, unreadable as [`parse_segment`] says.
pub fn parse_segment2(bytes: &[u8]) -> Result<Segment2> {
    let (seq, replaces, lines) = open_segment(bytes)?;
    let mut s = Segment2 { seq, replaces, entries: Vec::new(), tombstones: Vec::new(), damaged: 0, damaged_tombstones: 0, newer: 0, raises_marker: false };
    for l in lines {
        let line = parse_line2(l);
        s.raises_marker |= line.raises_marker();
        match line {
            Line2::Entry(e) => s.entries.push(*e),
            Line2::Tombstone(t) => s.tombstones.push(t),
            Line2::Damaged { tombstone, .. } => {
                s.damaged += 1;
                s.damaged_tombstones += usize::from(tombstone);
            }
            Line2::Newer => s.newer += 1,
        }
    }
    Ok(s)
}
