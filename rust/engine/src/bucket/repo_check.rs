//! The `repo.json` marker and the folder checks (docs/CLOUD_BACKUP.md sections 3 and 4): what a folder holds before a setup
//! or a run trusts it. Kotlin: `CloudRepo` (marker parts of CloudEntry.kt), `CloudFormat.TOP_NAMES` and `prefixClashes`, and
//! the reads of `CloudSetup.probe`. The key object itself is opened by `gcb_core::container`; `S3Client::key_object` refuses
//! one far larger than a key object (`CloudWhy::BadRepository`).

use crate::bucket::client::S3Client;
use crate::error::{CloudError, CloudWhy};
use gcb_core::json::{self, Value};

/// The format version this build writes and reads.
pub const VERSION: i32 = 1;

/// What the repository puts first in its folder. A folder of the same name at the top of a bucket would be read as part of
/// the backup that has no folder.
pub const TOP_NAMES: [&str; 6] = ["o", "t", "x", "k", "s", "repo.json"];

/// Kotlin `CloudFormat.prefixClashes`: a folder (as `destination::folder_prefix` makes it) that has one of the repository's
/// own names as any of its parts: a repository in `phone/o/` would put its objects where the repository of `phone/` lists
/// them as its own (`CloudWhy::BadFolder`).
pub fn prefix_clashes(prefix: &str) -> bool {
    prefix.split('/').any(|p| TOP_NAMES.contains(&p))
}

/// `repo.json` as Kotlin writes it (`{"gcb":1,"check":"..."}`, byte for byte).
pub fn repo_json(code_secret: &[u8; 16]) -> Vec<u8> {
    let mut out = format!("{{\"gcb\":{VERSION},\"check\":");
    json::write_string(&mut out, &gcb_core::keys::repo_check(code_secret));
    out.push('}');
    out.into_bytes()
}

/// What `repo.json` says (Kotlin `CloudRepo.Repo`): the version, and the check when it has one.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Repo {
    pub version: i32,
    pub check: Option<String>,
}

impl Repo {
    /// It is the marker `code_secret` writes.
    pub fn is_for(&self, code_secret: &[u8; 16]) -> bool {
        self.version == VERSION && self.check.as_deref().is_some_and(|c| gcb_core::keys::repo_check_matches(code_secret, c))
    }
}

/// A JSON number as Kotlin's org.json reads `gcb`: an Int or a Long (one past `Int` is `Int.MAX_VALUE`, one below it no
/// version), a whole number past `Long` a newer version when positive; a fraction or an exponent is no version.
fn version_of(v: &Value) -> Option<i32> {
    match v {
        Value::Int(n) => match i32::try_from(*n) {
            Ok(n) => Some(n),
            Err(_) if *n > 0 => Some(i32::MAX),
            Err(_) => None,
        },
        Value::Num(text) => {
            let digits = text.strip_prefix('-').unwrap_or(text);
            (!digits.is_empty() && digits.bytes().all(|c| c.is_ascii_digit()) && !text.starts_with('-')).then_some(i32::MAX)
        }
        _ => None,
    }
}

/// Kotlin `CloudRepo.parseRepo`: strict UTF-8 and strict JSON, an object with an integer `gcb`; `check` a string or nothing.
/// Only the version decides anything a reader must refuse; fields it does not know are ignored. `None`: damage.
pub fn parse_repo(bytes: &[u8]) -> Option<Repo> {
    let value = json::parse_bytes(bytes).ok()?;
    let Value::Obj(_) = value else { return None };
    let version = version_of(value.get("gcb")?)?;
    let check = match value.get("check") {
        Some(Value::Str(s)) => Some(s.clone()),
        _ => None,
    };
    Some(Repo { version, check })
}

/// The first `["']gcb["']\s*[:=]>?\s*["']?\+?(\d{1,64})` in `text` (Kotlin `CloudRepo.gcbField`): the digits.
fn gcb_field(text: &str) -> Option<&str> {
    let b = text.as_bytes();
    let quote = |c: u8| c == b'"' || c == b'\'';
    let space = |c: u8| matches!(c, b' ' | b'\t' | b'\n' | 0x0b | 0x0c | b'\r');
    let skip = |mut i: usize, f: &dyn Fn(u8) -> bool| {
        while i < b.len() && f(b[i]) {
            i += 1;
        }
        i
    };
    for start in 0..b.len() {
        if !(quote(b[start]) && b[start + 1..].starts_with(b"gcb") && b.get(start + 4).is_some_and(|c| quote(*c))) {
            continue;
        }
        let mut i = skip(start + 5, &space);
        if !b.get(i).is_some_and(|c| *c == b':' || *c == b'=') {
            continue;
        }
        i += 1;
        if b.get(i) == Some(&b'>') {
            i += 1;
        }
        i = skip(i, &space);
        if b.get(i).is_some_and(|c| quote(*c)) {
            i += 1;
        }
        if b.get(i) == Some(&b'+') {
            i += 1;
        }
        let end = skip(i, &|c: u8| c.is_ascii_digit()).min(i + 64);
        if end > i {
            return Some(&text[i..end]);
        }
    }
    None
}

/// Kotlin `CloudRepo.markerVersion`: the version a marker's bytes say, or `None` when they say none. First as strict JSON;
/// when that fails (a byte-order mark, a key twice, invalid UTF-8, a number as a text) by looking for the field itself, so
/// a marker of a newer format this reader cannot parse is still seen as newer. Past `Int`: `i32::MAX`.
pub fn marker_version(bytes: &[u8]) -> Option<i32> {
    if let Some(r) = parse_repo(bytes) {
        return Some(r.version);
    }
    let text = String::from_utf8_lossy(bytes);
    let digits = gcb_field(&text)?.trim_start_matches('0');
    if digits.len() > 10 {
        return Some(i32::MAX);
    }
    Some(digits.parse::<i64>().map_or(0, |n| n.min(i64::from(i32::MAX)) as i32))
}

/// Kotlin `CloudRepo.isNewer`: a marker that exists and says it is newer is never written over, however it is spelled.
pub fn is_newer(bytes: &[u8]) -> bool {
    marker_version(bytes).unwrap_or(0) > VERSION
}

/// Whether `repo.json` is of a version this build reads (`CloudWhy::NewerFormat` otherwise).
pub fn check_repo_json(bytes: &[u8]) -> Result<(), CloudError> {
    if is_newer(bytes) { Err(CloudError::Unavailable(CloudWhy::NewerFormat)) } else { Ok(()) }
}

/// What a folder holds (the reads of Kotlin `CloudSetup.probe`, its answers but `Failed`, which is the `Err`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Folder {
    /// Nothing at all: a new repository can be made here.
    Empty,
    /// `repo.json` with a check: that backup's recovery code is needed, and must match `check`.
    Existing { check: String },
    /// A key object and no usable `repo.json`: a setup cut short, or a marker deleted, hidden or damaged.
    Partial,
    /// Files but no `repo.json`, or something that is not ours: nothing is made here.
    NotEmpty,
}

/// Looks at the folder and writes nothing: a listing of three names, `repo.json`, and the key object when the marker says
/// nothing usable. A marker of a newer format is `Unavailable(NewerFormat)` whatever else the file holds.
pub fn read_folder(client: &S3Client) -> Result<Folder, CloudError> {
    let names = client.list_page("", 3, None)?.keys.into_iter().filter(|l| !(l.key.is_empty() || (l.key == ".bzEmpty" && l.size == 0))).count();
    let marker = client.marker()?;
    if let Some(m) = &marker {
        check_repo_json(m)?;
        if let Some(check) = parse_repo(m).and_then(|r| r.check) {
            return Ok(Folder::Existing { check });
        }
    }
    if marker.is_none() && names == 0 {
        return Ok(Folder::Empty);
    }
    Ok(if client.key_object()?.is_some() { Folder::Partial } else { Folder::NotEmpty })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn repo(version: i32, check: Option<&str>) -> Option<Repo> {
        Some(Repo { version, check: check.map(str::to_owned) })
    }

    #[test]
    fn repo_json_holds_the_version_and_the_check_and_reads_back_for_its_code_only() {
        let code = [7u8; 16];
        let other = [8u8; 16];
        let bytes = repo_json(&code);
        let text = String::from_utf8(bytes.clone()).unwrap();
        assert_eq!(text, format!("{{\"gcb\":1,\"check\":\"{}\"}}", gcb_core::keys::repo_check(&code)));
        let r = parse_repo(&bytes).unwrap();
        assert!(r.is_for(&code));
        assert!(!r.is_for(&other));
        assert!(!Repo { version: 2, check: r.check.clone() }.is_for(&code), "a newer version is not this code's marker");
    }

    #[test]
    fn a_field_it_does_not_know_is_ignored_and_only_an_integer_version_counts() {
        assert_eq!(parse_repo(b"{\"gcb\":1,\"check\":\"x\",\"extra\":2}"), repo(1, Some("x")));
        assert_eq!(parse_repo(b"{\"gcb\":2,\"check\":\"x\",\"new\":{\"a\":1}}"), repo(2, Some("x")));
        assert_eq!(parse_repo(b"not json"), None);
        assert_eq!(parse_repo(b"{\"check\":\"x\"}"), None);
        assert_eq!(parse_repo(b"{\"gcb\":2}"), repo(2, None));
        assert_eq!(parse_repo(b"{\"gcb\":7,\"check\":5}"), repo(7, None));
        assert_eq!(parse_repo(b"{\"gcb\":1,\"check\":null}"), repo(1, None));
        assert_eq!(parse_repo(b"{\"gcb\":1,\"check\":[\"x\"]}"), repo(1, None));
        for bad in ["{\"gcb\":\"1\",\"check\":\"x\"}", "{\"gcb\":1.5}", "{\"gcb\":null}", "{\"gcb\":true}", "{\"gcb\":[1]}", "[1]", "{\"gcb\":1e2}", "{\"gcb\":-99999999999999999999}"] {
            assert_eq!(parse_repo(bad.as_bytes()), None, "{bad}");
        }
        assert_eq!(parse_repo(b"{\"gcb\":99999999999}"), repo(i32::MAX, None), "a version past Int is a newer format, not damage");
        assert_eq!(parse_repo(b"{\"gcb\":99999999999999999999999}"), repo(i32::MAX, None));
        assert_eq!(parse_repo(b"{\"gcb\":-99999999999}"), None);
    }

    #[test]
    fn a_marker_that_says_it_is_newer_is_seen_as_newer_however_it_is_spelled() {
        for newer in [
            "{\"gcb\":2}",
            "\u{feff}{\"gcb\":2}",
            "{\"gcb\":2,\"gcb\":2}",
            "{\"gcb\":\"2\"}",
            "{'gcb': 3}",
            "{\"gcb\"=>+2}",
            "{\"gcb\" :\n 99999999999999999999999999999}",
        ] {
            assert!(is_newer(newer.as_bytes()), "{newer}");
            assert_eq!(check_repo_json(newer.as_bytes()), Err(CloudError::Unavailable(CloudWhy::NewerFormat)), "{newer}");
        }
        for ours in ["{\"gcb\":1,\"check\":\"x\"}", "", "garbage", "{\"gcb\":\"one\"}", "{\"check\":\"x\"}", "{\"gcb\":0}", "{\"gcb\":1.5}"] {
            assert!(!is_newer(ours.as_bytes()), "{ours}");
            assert_eq!(check_repo_json(ours.as_bytes()), Ok(()), "{ours}");
        }
        let mut bad_utf8 = b"{\"gcb\":5,\"n\":\"".to_vec();
        bad_utf8.extend_from_slice(&[0xff, b'"', b'}']);
        assert_eq!(marker_version(&bad_utf8), Some(5));
        assert_eq!(marker_version(b"{\"gcb\":1}"), Some(1));
        assert_eq!(marker_version(b"{\"version\":2}"), None);
    }

    #[test]
    fn a_folder_with_one_of_the_repositorys_own_names_as_a_part_clashes() {
        for clash in ["o/", "phone/o/", "k/", "a/repo.json/", "x/y/", "s/", "t/"] {
            assert!(prefix_clashes(clash), "{clash}");
        }
        for fine in ["", "phone/", "photos/2026/", "oo/", "repo/"] {
            assert!(!prefix_clashes(fine), "{fine}");
        }
    }
}
