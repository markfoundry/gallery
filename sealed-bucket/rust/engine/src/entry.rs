//! A file's entry in the index (Kotlin `CloudEntry`, `CloudRepo` and `Fingerprint`, docs/CLOUD_BACKUP.md sections 5 and 6):
//! the record the backup writes, the library reads and a restore creates a row for, the repository's own `repo.json` and
//! `k`, and a file's size and hash. Reading goes through `gcb_core::index` and `gcb_core::json`; writing spells JSON as the
//! Android app's `org.json` does (keys in the order given, no spaces, `/` escaped), as the iPhone port does too.

use gcb_core::format::META_PLAIN;
use gcb_core::index;
use std::collections::HashMap;
use std::fmt::Write as _;

/// The format version this build writes and reads (`CloudFormat.VERSION`).
pub const VERSION: i64 = 1;

/// The longest JSON the 2048-byte metadata block holds.
pub const MAX_BLOCK_JSON: usize = META_PLAIN - 2;

/// One backed-up file (docs/CLOUD_BACKUP.md section 5). `id` is the 64-hex object id. `sha256` is `None` in the metadata
/// block (the hash is known only after the last byte) and for a file found by `HEAD` after a lost ledger.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CloudEntry {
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
    /// Made again from the object's own metadata block (a cut name and folder, no hash): a full entry of the same id
    /// always beats it in [`merge`]. Written only when true, as `"rb":true`.
    pub rebuilt: bool,
}

/// What one line of a segment is.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Line {
    Entry(CloudEntry),
    /// A line of a newer format: skipped, never guessed at, and not damage.
    Newer,
    /// Not JSON, or a required field missing, or a field of the wrong type: damage.
    Malformed,
}

impl From<index::Entry> for CloudEntry {
    fn from(e: index::Entry) -> CloudEntry {
        CloudEntry {
            id: e.id,
            name: e.name,
            folder: e.folder,
            mime: e.mime,
            size: e.size,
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

impl CloudEntry {
    /// The entry's JSON in the Android app's order: `v`, `id`, `n`, `d`, `m`, `s`, `mod`, `t`, `w`, `h`, `p`, `h256` (when
    /// known and `with_hash`), `th`, `at`, `rb` (only when true).
    pub fn to_json(&self, with_hash: bool) -> String {
        let mut o = JsonObject::new();
        o.int("v", VERSION).text("id", &self.id).text("n", &self.name).text("d", &self.folder).text("m", &self.mime);
        o.uint("s", self.size).int("mod", self.modified_ms).int("t", self.taken_ms);
        o.int("w", i64::from(self.width)).int("h", i64::from(self.height)).flag("p", self.private_folder);
        if let (true, Some(h)) = (with_hash, &self.sha256) {
            o.text("h256", h);
        }
        o.flag("th", self.thumbnail).int("at", self.at_ms);
        if self.rebuilt {
            o.flag("rb", true);
        }
        o.finish()
    }

    /// The entry's index line (Kotlin `toJson()`), the inverse of [`CloudEntry::from_line`].
    pub fn to_line(&self) -> Vec<u8> {
        self.to_json(true).into_bytes()
    }

    /// The JSON for the metadata block: the hash left out, and a long folder, then a long name, cut to fit.
    pub fn block_json(&self) -> Vec<u8> {
        let mut e = CloudEntry { sha256: None, ..self.clone() };
        let mut json = e.to_line();
        if json.len() > MAX_BLOCK_JSON {
            e.folder.clear();
            json = e.to_line();
        }
        while json.len() > MAX_BLOCK_JSON && !e.name.is_empty() {
            e.name = drop_code_points(&e.name, 8);
            json = e.to_line();
        }
        json
    }

    /// What a line is (Kotlin `parseLine`): strict JSON only, types looked at and never coerced.
    pub fn parse_line(line: &str) -> Line {
        match index::parse_line(line) {
            index::Line::Entry(e) => Line::Entry((*e).into()),
            index::Line::Newer => Line::Newer,
            index::Line::Damaged => Line::Malformed,
        }
    }

    /// The entry of `line`, or `None` for a line of a newer format and for a damaged one (Kotlin `fromJson`).
    pub fn from_json(line: &str) -> Option<CloudEntry> {
        match CloudEntry::parse_line(line) {
            Line::Entry(e) => Some(e),
            _ => None,
        }
    }

    /// The entry a line's bytes hold: bytes that are not strict UTF-8 and damaged lines are `Damaged`, a newer line `Newer`.
    pub fn from_line(line: &[u8]) -> gcb_core::Result<CloudEntry> {
        let text = std::str::from_utf8(line).map_err(|_| gcb_core::Error::Damaged("not UTF-8"))?;
        match CloudEntry::parse_line(text) {
            Line::Entry(e) => Ok(e),
            Line::Newer => Err(gcb_core::Error::Newer),
            Line::Malformed => Err(gcb_core::Error::Damaged("not an entry")),
        }
    }
}

/// `text` without its last `n` code points (a Rust `str` never holds half of a surrogate pair).
pub fn drop_code_points(text: &str, n: usize) -> String {
    let keep = text.chars().count().saturating_sub(n);
    text.chars().take(keep).collect()
}

/// Entries as a plaintext of one JSON line each, one `\n` between two and none after the last.
pub fn lines(entries: &[CloudEntry]) -> Vec<u8> {
    entries.iter().map(|e| e.to_json(true)).collect::<Vec<_>>().join("\n").into_bytes()
}

/// The lines of `text` that hold something: split on `\n` only, and blank only when empty or nothing but space, tab and `\r`.
pub fn non_blank_lines(text: &str) -> Vec<&str> {
    text.split('\n').filter(|l| l.bytes().any(|c| !matches!(c, b' ' | b'\t' | b'\r'))).collect()
}

/// The entries of a list of lines; bytes that are not strict UTF-8 hold none, newer and damaged lines are left out.
pub fn parse_lines(plain: &[u8]) -> Vec<CloudEntry> {
    let Ok(text) = std::str::from_utf8(plain) else { return Vec::new() };
    non_blank_lines(text).into_iter().filter_map(CloudEntry::from_json).collect()
}

/// A segment's plaintext: a first line `{"seg":1,"seq":N,"replaces":[...]}`, then the entries.
pub fn segment(seq: u32, entries: &[CloudEntry], replaces: &[u32]) -> Vec<u8> {
    let list = replaces.iter().map(u32::to_string).collect::<Vec<_>>().join(",");
    let mut o = JsonObject::new();
    o.int("seg", 1).uint("seq", u64::from(seq)).raw("replaces", &format!("[{list}]"));
    let mut out = o.finish().into_bytes();
    out.push(b'\n');
    out.extend(lines(entries));
    out
}

/// A segment as read: its number, the numbers it replaces, its entries, and how many of its lines were damaged.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Segment {
    pub seq: u32,
    pub replaces: Vec<u32>,
    pub entries: Vec<CloudEntry>,
    pub malformed: usize,
}

/// A segment's plaintext, or `None` when it is unreadable (not UTF-8, or no header as its first non-blank line).
pub fn parse_segment(plain: &[u8]) -> Option<Segment> {
    let s = index::parse_segment(plain).ok()?;
    Some(Segment { seq: s.seq, replaces: s.replaces, entries: s.entries.into_iter().map(CloudEntry::from).collect(), malformed: s.damaged })
}

/// The entries of several segments as a reader sees them: one per id in the order ids first appear, the latest write
/// winning (a rebuilt entry only when nothing else names the id), and a hash kept from whichever write had one.
pub fn merge(all: Vec<CloudEntry>) -> Vec<CloudEntry> {
    let mut groups: Vec<Vec<CloudEntry>> = Vec::new();
    let mut at: HashMap<String, usize> = HashMap::new();
    for e in all {
        match at.get(&e.id) {
            Some(&i) => groups[i].push(e),
            None => {
                at.insert(e.id.clone(), groups.len());
                groups.push(vec![e]);
            }
        }
    }
    groups.into_iter().filter_map(merge_one).collect()
}

fn merge_one(same: Vec<CloudEntry>) -> Option<CloudEntry> {
    let full: Vec<&CloudEntry> = same.iter().filter(|e| !e.rebuilt).collect();
    let pool = if full.is_empty() { same.iter().collect() } else { full };
    // The first of the latest, as Kotlin's maxByOrNull.
    let mut latest = (*pool.first()?).clone();
    for e in pool.iter().skip(1) {
        if e.at_ms > latest.at_ms {
            latest = (*e).clone();
        }
    }
    if latest.sha256.is_none() {
        let mut by_time: Vec<&CloudEntry> = same.iter().collect();
        by_time.sort_by(|a, b| b.at_ms.cmp(&a.at_ms));
        latest.sha256 = by_time.into_iter().find_map(|e| e.sha256.clone());
    }
    Some(latest)
}

/// `text` as a JSON string the way Android's `org.json` (AOSP `JSONStringer`) writes it: `"`, `\` and `/` escaped with a
/// backslash, the short escapes, `\u00xx` for other control characters and for U+2028 and U+2029. Matches the iPhone
/// port's `JsonWriter`.
pub fn quote(text: &str) -> String {
    let mut out = String::with_capacity(text.len() + 2);
    out.push('"');
    for c in text.chars() {
        match c {
            '"' | '\\' | '/' => {
                out.push('\\');
                out.push(c);
            }
            '\t' => out.push_str("\\t"),
            '\u{8}' => out.push_str("\\b"),
            '\n' => out.push_str("\\n"),
            '\r' => out.push_str("\\r"),
            '\u{c}' => out.push_str("\\f"),
            '\u{0}'..='\u{1f}' | '\u{2028}' | '\u{2029}' => {
                let _ = write!(out, "\\u{:04x}", u32::from(c));
            }
            c => out.push(c),
        }
    }
    out.push('"');
    out
}

/// A JSON object written field by field in the order given, as Android's `JSONObject.toString()` spells it.
pub struct JsonObject {
    out: String,
}

impl Default for JsonObject {
    fn default() -> JsonObject {
        JsonObject::new()
    }
}

impl JsonObject {
    pub fn new() -> JsonObject {
        JsonObject { out: String::from("{") }
    }

    /// A field whose value is already JSON text.
    pub fn raw(&mut self, key: &str, json: &str) -> &mut JsonObject {
        if self.out.len() > 1 {
            self.out.push(',');
        }
        self.out.push_str(&quote(key));
        self.out.push(':');
        self.out.push_str(json);
        self
    }

    pub fn text(&mut self, key: &str, value: &str) -> &mut JsonObject {
        self.raw(key, &quote(value))
    }

    pub fn int(&mut self, key: &str, value: i64) -> &mut JsonObject {
        self.raw(key, &value.to_string())
    }

    pub fn uint(&mut self, key: &str, value: u64) -> &mut JsonObject {
        self.raw(key, &value.to_string())
    }

    pub fn flag(&mut self, key: &str, value: bool) -> &mut JsonObject {
        self.raw(key, if value { "true" } else { "false" })
    }

    pub fn finish(&mut self) -> String {
        let mut out = std::mem::take(&mut self.out);
        out.push('}');
        out
    }
}

/// The size and SHA-256 of some bytes: how a replace tells the original, its backup and the new file apart.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct Fingerprint {
    pub size: u64,
    pub sha256: String,
}

impl Fingerprint {
    /// The fingerprint of `bytes` held whole.
    pub fn of(bytes: &[u8]) -> Fingerprint {
        Fingerprint { size: bytes.len() as u64, sha256: gcb_core::hash::sha256_hex(bytes) }
    }
}

/// The repository's own objects (Kotlin `CloudRepo`): `repo.json`, the key object `k` and the code's check.
pub mod repo {
    use super::{JsonObject, VERSION};
    use crate::ports::{PortError, Rng};
    use gcb_core::format::{KIND_KEY, NO_ID};
    use gcb_core::json::{self, Value};
    use zeroize::Zeroizing;

    /// A fresh master key from the host's `Rng` (short answers are refused, never padded).
    pub fn new_master(rng: &dyn Rng) -> Result<Zeroizing<[u8; 32]>, PortError> {
        let drawn = Zeroizing::new(rng.bytes(32)?);
        let mut m = Zeroizing::new([0u8; 32]);
        if drawn.len() != 32 {
            return Err(PortError::Failed { what: "short random".to_owned() });
        }
        m.copy_from_slice(&drawn);
        Ok(m)
    }

    /// Whether `master` can be a master key at all: 32 zero bytes are what a wiped key looks like and are never used.
    pub fn usable(master: &[u8]) -> bool {
        master.len() == 32 && master.iter().any(|b| *b != 0)
    }

    /// `HMAC(HKDF(code, "gcb1", "gcb1/check"), "gcb1 key check")`, base64url.
    pub fn check(code: &[u8; 16]) -> String {
        gcb_core::keys::repo_check(code)
    }

    /// `repo.json` for a new repository: `{"gcb":1,"check":"..."}`.
    pub fn repo_json(code: &[u8; 16]) -> Vec<u8> {
        JsonObject::new().int("gcb", VERSION).text("check", &check(code)).finish().into_bytes()
    }

    /// What `repo.json` says: the version, and the check when it has one.
    #[derive(Debug, Clone, PartialEq, Eq)]
    pub struct Repo {
        pub version: i32,
        pub check: Option<String>,
    }

    impl Repo {
        /// It is the marker `code` writes.
        pub fn is_for(&self, code: &[u8; 16]) -> bool {
            i64::from(self.version) == VERSION && self.check.as_deref().is_some_and(|c| c == check(code))
        }
    }

    /// The marker in `bytes`, or `None` when it is not a strict JSON object with an integer `gcb` (damage). A version past
    /// an `i32` is a newer one, clamped to `i32::MAX`; a check of another type is no check.
    pub fn parse_repo(bytes: &[u8]) -> Option<Repo> {
        let o @ Value::Obj(_) = json::parse_bytes(bytes).ok()? else { return None };
        let version = match o.get("gcb")? {
            Value::Int(g) if *g > i64::from(i32::MAX) => i32::MAX,
            Value::Int(g) => i32::try_from(*g).ok()?,
            // A whole number past an i64: positive is a newer version.
            Value::Num(n) if is_big_whole(n) => i32::MAX,
            _ => return None,
        };
        let check = match o.get("check") {
            Some(Value::Str(s)) => Some(s.clone()),
            _ => None,
        };
        Some(Repo { version, check })
    }

    /// A number gcb_core kept as text because it is past an i64: positive digits only (no fraction, no exponent).
    fn is_big_whole(n: &str) -> bool {
        !n.is_empty() && n.bytes().all(|c| c.is_ascii_digit())
    }

    /// The version a marker's bytes say, or `None`: first as strict JSON, then by looking for the field itself, so a
    /// marker of a newer format that this reader cannot parse is still seen as newer.
    pub fn marker_version(bytes: &[u8]) -> Option<i32> {
        if let Some(r) = parse_repo(bytes) {
            return Some(r.version);
        }
        let digits = find_gcb_digits(&String::from_utf8_lossy(bytes))?;
        let trimmed = digits.trim_start_matches('0');
        Some(if trimmed.len() > 10 { i32::MAX } else { trimmed.parse::<i64>().map_or(0, |n| n.min(i64::from(i32::MAX)) as i32) })
    }

    /// Kotlin's `["']gcb["']\s*[:=]>?\s*["']?\+?(\d{1,64})`: the first match's digits.
    fn find_gcb_digits(text: &str) -> Option<String> {
        let b = text.as_bytes();
        let ws = |c: u8| matches!(c, b' ' | b'\t' | b'\n' | 0x0b | 0x0c | b'\r');
        let quote = |c: u8| c == b'"' || c == b'\'';
        let mut i = 0;
        while i + 5 <= b.len() {
            if quote(b[i]) && &b[i + 1..i + 4] == b"gcb" && quote(b[i + 4]) {
                let mut j = i + 5;
                while j < b.len() && ws(b[j]) {
                    j += 1;
                }
                if j < b.len() && (b[j] == b':' || b[j] == b'=') {
                    j += 1;
                    if j < b.len() && b[j] == b'>' {
                        j += 1;
                    }
                    while j < b.len() && ws(b[j]) {
                        j += 1;
                    }
                    if j < b.len() && quote(b[j]) {
                        j += 1;
                    }
                    if j < b.len() && b[j] == b'+' {
                        j += 1;
                    }
                    let start = j;
                    while j < b.len() && j - start < 64 && b[j].is_ascii_digit() {
                        j += 1;
                    }
                    if j > start {
                        return Some(text[start..j].to_owned());
                    }
                }
            }
            i += 1;
        }
        None
    }

    /// Whether a marker is of a format newer than this reader's: such a marker is never written over.
    pub fn is_newer(bytes: &[u8]) -> bool {
        i64::from(marker_version(bytes).unwrap_or(0)) > VERSION
    }

    /// The key object: `master` wrapped by a key made from `code`.
    pub fn wrap_master(code: &[u8; 16], master: &[u8; 32]) -> gcb_core::Result<Vec<u8>> {
        gcb_core::container::seal_key_object(code, master)
    }

    /// The master key, or an error for a wrong code, a changed object or one that is not ours. A key of zeros opens (as in
    /// Kotlin): the caller asks [`usable`].
    pub fn unwrap_master(code: &[u8; 16], key_object: &[u8]) -> gcb_core::Result<Zeroizing<[u8; 32]>> {
        let plain = Zeroizing::new(gcb_core::container::open_small(code, KIND_KEY, &NO_ID, key_object)?);
        let mut m = Zeroizing::new([0u8; 32]);
        match plain.split_first() {
            Some((&v, rest)) if i64::from(v) == VERSION && rest.len() == 32 => m.copy_from_slice(rest),
            _ => return Err(gcb_core::Error::Damaged("the key object is not one of ours")),
        }
        Ok(m)
    }
}
