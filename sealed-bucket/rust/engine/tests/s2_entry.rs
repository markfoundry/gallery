//! The entry codec (Kotlin CloudFormatTest's entry half, CloudStrictness, the iPhone port's CloudEntryTests) and the
//! repository vectors the Kotlin WebFixturesTest wrote (`vectors/repo`): every segment opens, parses to the counts
//! Kotlin saw, merges to the rows Kotlin merged, and every entry Rust writes reads back to itself.

mod common;

use common::bucket_dir;
use gcb_core::format::{KIND_INDEX, KIND_ORIGINAL};
use gcb_core::json::{self, Value};
use gcb_engine::entry::{self, CloudEntry, Fingerprint, Line, MAX_BLOCK_JSON, repo};
use gcb_engine::testkit::MemBucket;
use std::path::PathBuf;

fn hex_id() -> String {
    let master: [u8; 32] = std::array::from_fn(|i| (i * 5 + 3) as u8);
    gcb_core::to_hex(&gcb_core::keys::CloudKeys::new(&master).id("DCIM/IMG_1.jpg", 10, 1_700_000_000_000).unwrap())
}

fn sample() -> CloudEntry {
    CloudEntry {
        id: hex_id(),
        name: "IMG_1.jpg".to_owned(),
        folder: "DCIM/".to_owned(),
        mime: "image/jpeg".to_owned(),
        size: 10,
        modified_ms: 1_700_000_000_000,
        taken_ms: 1_699_999_999_000,
        width: 4000,
        height: 3000,
        private_folder: false,
        sha256: None,
        thumbnail: true,
        at_ms: 1_735_300_000_000,
        rebuilt: false,
    }
}

#[test]
fn an_entry_is_written_in_the_android_apps_key_order_with_no_spaces() {
    let id = hex_id();
    let plain = format!(
        "{{\"v\":1,\"id\":\"{id}\",\"n\":\"IMG_1.jpg\",\"d\":\"DCIM\\/\",\"m\":\"image\\/jpeg\",\"s\":10,\"mod\":1700000000000,\"t\":1699999999000,\"w\":4000,\"h\":3000,\"p\":false,\"th\":true,\"at\":1735300000000}}"
    );
    assert_eq!(sample().to_json(true), plain);
    let h = "ab".repeat(32);
    let e = CloudEntry { sha256: Some(h.clone()), rebuilt: true, ..sample() };
    assert_eq!(
        e.to_json(true),
        format!(
            "{{\"v\":1,\"id\":\"{id}\",\"n\":\"IMG_1.jpg\",\"d\":\"DCIM\\/\",\"m\":\"image\\/jpeg\",\"s\":10,\"mod\":1700000000000,\"t\":1699999999000,\"w\":4000,\"h\":3000,\"p\":false,\"h256\":\"{h}\",\"th\":true,\"at\":1735300000000,\"rb\":true}}"
        )
    );
    assert!(!e.to_json(false).contains("h256"));
    assert_eq!(e.to_line(), e.to_json(true).into_bytes());
    assert_eq!(CloudEntry::from_line(&e.to_line()), Ok(e.clone()));
    assert_eq!(CloudEntry::from_json(&e.to_json(true)), Some(e));
    // rb is written only when true.
    assert!(!sample().to_json(true).contains("rb"));
}

#[test]
fn a_string_is_escaped_as_androids_json_stringer_does() {
    assert_eq!(
        entry::quote("a\"b\\c/d\te\u{8}f\n\r\u{c}g\u{1}\u{1f}h\u{2028}\u{2029} \u{7f}\u{e9}\u{1F600}"),
        "\"a\\\"b\\\\c\\/d\\te\\bf\\n\\r\\fg\\u0001\\u001fh\\u2028\\u2029 \u{7f}\u{e9}\u{1F600}\""
    );
    // Whatever the escaping, the strict reader gets the same text back.
    let odd = "a\"\\/\u{0}\u{2028}\u{1F600}";
    assert_eq!(json::parse(&entry::quote(odd)), Ok(Value::Str(odd.to_owned())));
    // And a whole entry with every odd character round trips.
    let e = CloudEntry { name: odd.to_owned(), folder: "x/\u{7}/".to_owned(), width: -1, height: i32::MIN, modified_ms: i64::MIN, ..sample() };
    assert_eq!(CloudEntry::from_json(&e.to_json(true)), Some(e));
}

#[test]
fn a_line_of_a_newer_format_is_skipped_and_a_json_null_hash_is_no_hash() {
    let line = sample().to_json(true);
    let newer = line.replacen("\"v\":1", "\"v\":2", 1);
    assert_eq!(CloudEntry::parse_line(&newer), Line::Newer);
    assert_eq!(CloudEntry::from_json(&newer), None);
    assert_eq!(CloudEntry::from_line(newer.as_bytes()), Err(gcb_core::Error::Newer));
    let null_hash = line.replacen("\"th\"", "\"h256\":null,\"th\"", 1);
    assert_eq!(CloudEntry::from_json(&null_hash).unwrap().sha256, None);
    let empty_hash = line.replacen("\"th\"", "\"h256\":\"\",\"th\"", 1);
    assert_eq!(CloudEntry::parse_line(&empty_hash), Line::Malformed);
    let read = entry::parse_lines(format!("{newer}\n{line}").as_bytes());
    assert_eq!(read, vec![sample()]);
    // Bytes that are not UTF-8 hold no entries, and damage is named as such.
    let mut bad = line.clone().into_bytes();
    bad.push(0xff);
    assert!(entry::parse_lines(&bad).is_empty());
    assert!(matches!(CloudEntry::from_line(&bad), Err(gcb_core::Error::Damaged(_))));
    assert_eq!(CloudEntry::parse_line("not json"), Line::Malformed);
    assert_eq!(CloudEntry::parse_line(&line.replacen("\"s\":10", "\"s\":\"10\"", 1)), Line::Malformed);
}

#[test]
fn a_very_long_folder_and_name_are_cut_to_fit_the_block_and_stay_valid_utf8() {
    let long = CloudEntry { folder: "x".repeat(3000), name: format!("{}.jpg", "\u{e9}".repeat(2000)), sha256: Some("ab".repeat(32)), ..sample() };
    let json = long.block_json();
    assert!(json.len() <= MAX_BLOCK_JSON);
    let back = CloudEntry::from_line(&json).unwrap();
    assert_eq!(back.folder, "");
    assert!(back.name.starts_with('\u{e9}'));
    assert!(long.name.starts_with(&back.name));
    assert_eq!(back.id, long.id);
    assert_eq!(back.sha256, None);
    // A folder that fits alone is kept; only the name is cut when the folder is gone and it still does not fit.
    let short = CloudEntry { sha256: Some("cd".repeat(32)), ..sample() };
    assert_eq!(short.block_json(), CloudEntry { sha256: None, ..sample() }.to_line());
}

#[test]
fn a_name_is_cut_on_whole_code_points() {
    let long = format!("{}a", "\u{1F600}".repeat(900));
    let json = CloudEntry { name: long.clone(), ..sample() }.block_json();
    assert!(json.len() <= MAX_BLOCK_JSON);
    let back = CloudEntry::from_line(&json).unwrap();
    assert!(!back.name.is_empty());
    assert!(long.starts_with(&back.name));
    assert_eq!(entry::drop_code_points("\u{1F600}\u{1F600}\u{1F600}\u{1F600}", 2), "\u{1F600}\u{1F600}");
    assert_eq!(entry::drop_code_points("ab", 8), "");
    // The cut is 8 code points at a time: the name left is the longest such prefix that fits.
    let n = back.name.chars().count();
    assert_eq!((long.chars().count() - n) % 8, 0);
    let one_more = CloudEntry { name: long.chars().take(n + 8).collect(), folder: String::new(), ..sample() };
    assert!(one_more.to_line().len() > MAX_BLOCK_JSON);
}

#[test]
fn a_segment_carries_its_number_and_a_first_line_the_entry_parser_drops() {
    let a = sample();
    let plain = entry::segment(7, std::slice::from_ref(&a), &[1, 2, 3]);
    let text = String::from_utf8(plain.clone()).unwrap();
    let first = text.split('\n').next().unwrap();
    assert_eq!(first, "{\"seg\":1,\"seq\":7,\"replaces\":[1,2,3]}");
    assert_eq!(CloudEntry::from_json(first), None);
    let seg = entry::parse_segment(&plain).unwrap();
    assert_eq!((seg.seq, seg.replaces.clone(), seg.entries.clone(), seg.malformed), (7, vec![1, 2, 3], vec![a.clone()], 0));
    // A segment with no header is unreadable, not entries with no number.
    assert_eq!(entry::parse_segment(&entry::lines(std::slice::from_ref(&a))), None);
    // An empty one is the header and a newline; damaged lines are counted and the good ones kept.
    assert_eq!(entry::segment(1, &[], &[]), b"{\"seg\":1,\"seq\":1,\"replaces\":[]}\n".to_vec());
    let mut damaged = entry::segment(2, std::slice::from_ref(&a), &[]);
    damaged.extend("\n{\"id\":\"x\"}\n  \r\n\u{a0}".bytes());
    let seg = entry::parse_segment(&damaged).unwrap();
    assert_eq!((seg.entries.len(), seg.malformed), (1, 2));
}

#[test]
fn lines_split_on_newline_only_and_blank_is_ascii_white_space_only() {
    assert_eq!(entry::non_blank_lines("a\n\n \t\r\nb\rc\n\u{2028}"), vec!["a", "b\rc", "\u{2028}"]);
    let two = entry::lines(&[sample(), CloudEntry { id: "f".repeat(64), ..sample() }]);
    assert_eq!(two.iter().filter(|b| **b == b'\n').count(), 1);
    assert!(!two.ends_with(b"\n"));
}

#[test]
fn a_reader_merges_by_id_latest_write_wins_and_keeps_any_hash() {
    let a = sample();
    let b = CloudEntry { id: "f".repeat(64), name: "IMG_2.jpg".to_owned(), ..sample() };
    let newer = CloudEntry { at_ms: a.at_ms + 5, sha256: Some("cd".repeat(32)), ..a.clone() };
    let merged = entry::merge(vec![a.clone(), b.clone(), newer.clone()]);
    assert_eq!(merged, vec![newer.clone(), b]);
    let with_hash = CloudEntry { sha256: Some("ab".repeat(32)), at_ms: 10, ..sample() };
    let later = CloudEntry { sha256: None, at_ms: 20, name: "renamed.jpg".to_owned(), ..sample() };
    let one = entry::merge(vec![with_hash.clone(), later.clone()]);
    assert_eq!((one[0].name.as_str(), one[0].sha256.clone()), ("renamed.jpg", Some("ab".repeat(32))));
    let two = entry::merge(vec![with_hash, CloudEntry { sha256: Some("cd".repeat(32)), ..later }]);
    assert_eq!(two[0].sha256, Some("cd".repeat(32)));
    // A rebuilt entry never beats a full one, whatever the times; alone it stands.
    let rebuilt = CloudEntry { rebuilt: true, at_ms: a.at_ms + 1000, name: "IMG_".to_owned(), ..a.clone() };
    assert_eq!(entry::merge(vec![rebuilt.clone(), a.clone()]), vec![a.clone()]);
    assert_eq!(entry::merge(vec![rebuilt.clone()]), vec![rebuilt]);
    // Ties go to the first written, as Kotlin's maxByOrNull.
    let twin = CloudEntry { name: "twin.jpg".to_owned(), ..a.clone() };
    assert_eq!(entry::merge(vec![a.clone(), twin.clone()])[0].name, a.name);
}

#[test]
fn a_fingerprint_is_the_size_and_the_hex_sha256() {
    let f = Fingerprint::of(b"abc");
    assert_eq!(f.size, 3);
    assert_eq!(f.sha256, "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
}

// The repository marker and the key object (CloudFormatTest.aRepositoryOpensWithItsCodeAndNoOther...).

fn code_of(seed: u8) -> [u8; 16] {
    std::array::from_fn(|i| seed.wrapping_add(i as u8 * 11))
}

#[test]
fn a_repository_opens_with_its_code_and_no_other_and_the_check_says_which_is_wrong() {
    let (code, other) = (code_of(1), code_of(2));
    let m: [u8; 32] = std::array::from_fn(|i| (i * 3 + 1) as u8);
    let key_object = repo::wrap_master(&code, &m).unwrap();
    assert_eq!(*repo::unwrap_master(&code, &key_object).unwrap(), m);
    assert!(repo::unwrap_master(&other, &key_object).is_err());
    assert_eq!(repo::check(&code), repo::check(&code));
    assert_ne!(repo::check(&code), repo::check(&other));
    let marker = repo::repo_json(&code);
    assert_eq!(String::from_utf8(marker.clone()).unwrap(), format!("{{\"gcb\":1,\"check\":\"{}\"}}", repo::check(&code)));
    let r = repo::parse_repo(&marker).unwrap();
    assert_eq!(r, repo::Repo { version: 1, check: Some(repo::check(&code)) });
    assert!(r.is_for(&code));
    assert!(!r.is_for(&other));
    let rp = |t: &str| repo::parse_repo(t.as_bytes());
    let some = |v: i32, c: Option<&str>| Some(repo::Repo { version: v, check: c.map(str::to_owned) });
    assert_eq!(rp("{\"gcb\":1,\"check\":\"x\",\"extra\":2}"), some(1, Some("x")));
    assert_eq!(rp("{\"gcb\":2,\"check\":\"x\",\"new\":{\"a\":1}}"), some(2, Some("x")));
    assert_eq!(rp("not json"), None);
    assert_eq!(rp("{\"check\":\"x\"}"), None);
    assert_eq!(rp("{\"gcb\":2}"), some(2, None));
    assert_eq!(rp("{\"gcb\":7,\"check\":5}"), some(7, None));
    assert_eq!(rp("{\"gcb\":1,\"check\":null}"), some(1, None));
    assert_eq!(rp("{\"gcb\":1,\"check\":[\"x\"]}"), some(1, None));
    for bad in ["{\"gcb\":\"1\",\"check\":\"x\"}", "{\"gcb\":1.5}", "{\"gcb\":null}", "{\"gcb\":true}", "{\"gcb\":[1]}", "[1]", "{\"gcb\":-3000000000}"] {
        assert_eq!(rp(bad), None, "{bad}");
    }
    assert_eq!(rp("{\"gcb\":99999999999}"), some(i32::MAX, None), "a version past Int is newer, not damage");
    assert_eq!(rp("{\"gcb\":99999999999999999999999}"), some(i32::MAX, None));
    // The key object holds only the wrapped key: the master does not appear in it.
    assert!(!key_object.windows(32).any(|w| w == m));
}

#[test]
fn a_marker_that_says_it_is_newer_is_seen_as_newer_however_it_is_spelled() {
    let newer = |t: &[u8]| repo::is_newer(t);
    assert!(!newer(&repo::repo_json(&code_of(3))));
    assert!(newer(b"{\"gcb\":3}"));
    assert!(newer(b"\xef\xbb\xbf{\"gcb\":3}"), "a byte order mark");
    assert!(newer(b"{\"gcb\":3,\"gcb\":3}"), "a key twice");
    assert!(newer(b"{'gcb' => '+3'}"));
    assert!(newer(b"{\"gcb\" = 5 \xff}"), "invalid UTF-8");
    assert!(newer(b"{\"gcb\":\"9\"}"), "a number as a text");
    assert_eq!(repo::marker_version(b"{\"gcb\":\"0000000000000000000002\"}"), Some(2));
    assert_eq!(repo::marker_version(b"{\"gcb\":\"123456789012\"}"), Some(i32::MAX));
    for not in [&b""[..], b"{\"gcb\":2}", b"{\"gcb\":\"2\"}", b"{'gcb' => '+2'}", b"garbage", b"{\"gcb\":1.5}", b"{\"gcb\":0}", b"{\"gcb\":\"1\"}", b"{\"check\":\"x\"}"] {
        assert!(!newer(not), "{}", String::from_utf8_lossy(not));
    }
}

#[test]
fn a_key_of_zeros_opens_and_is_not_usable() {
    let code = code_of(4);
    let zeros = repo::wrap_master(&code, &[0u8; 32]).unwrap();
    assert!(!repo::usable(&*repo::unwrap_master(&code, &zeros).unwrap()));
    assert!(repo::usable(&[1u8; 32]));
    assert!(!repo::usable(&[1u8; 31]));
    let rng = gcb_engine::testkit::SeqRng::default();
    let (a, b) = (repo::new_master(&rng).unwrap(), repo::new_master(&rng).unwrap());
    assert!(repo::usable(&*a) && *a != *b);
}

// The repository the Kotlin WebFixturesTest wrote.

fn vectors() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../vectors/repo")
}

fn field<'a>(v: &'a Value, key: &str) -> &'a Value {
    v.get(key).unwrap_or_else(|| panic!("no {key}"))
}

fn text(v: &Value, key: &str) -> String {
    match field(v, key) {
        Value::Str(s) => s.clone(),
        other => panic!("{key} is {other:?}"),
    }
}

fn int(v: &Value, key: &str) -> i64 {
    match field(v, key) {
        Value::Int(n) => *n,
        other => panic!("{key} is {other:?}"),
    }
}

fn flag(v: &Value, key: &str) -> bool {
    field(v, key) == &Value::Bool(true)
}

fn list<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    match field(v, key) {
        Value::Arr(a) => a,
        other => panic!("{key} is {other:?}"),
    }
}

fn expected_entry(v: &Value) -> CloudEntry {
    CloudEntry {
        id: text(v, "id"),
        name: text(v, "name"),
        folder: text(v, "folder"),
        mime: text(v, "mime"),
        size: int(v, "size") as u64,
        modified_ms: int(v, "modifiedMs"),
        taken_ms: int(v, "takenMs"),
        width: int(v, "width") as i32,
        height: int(v, "height") as i32,
        private_folder: flag(v, "privateFolder"),
        sha256: match field(v, "sha256") {
            Value::Str(s) => Some(s.clone()),
            _ => None,
        },
        thumbnail: flag(v, "thumbnail"),
        at_ms: int(v, "atMs"),
        rebuilt: flag(v, "rebuilt"),
    }
}

/// The vector bucket in a `MemBucket` (through the directory loader), its expected answers and its master key.
fn kotlin_repo() -> (MemBucket, Value, zeroize::Zeroizing<[u8; 32]>) {
    let bucket = MemBucket::new("s3.example.test", "vectors-test");
    assert_eq!(bucket_dir::load(&bucket, &vectors().join("bucket")).unwrap(), 6);
    let expected = json::parse_bytes(&std::fs::read(vectors().join("expected.json")).unwrap()).unwrap();
    let code = gcb_core::code::parse(&text(&expected, "code")).unwrap();
    // The one bucket object S2 writes the same every time: Kotlin's repo.json, byte for byte.
    assert_eq!(repo::repo_json(&code), bucket.get("repo.json").unwrap(), "repo.json as the Kotlin tests wrote it");
    let marker = repo::parse_repo(&bucket.get("repo.json").unwrap()).unwrap();
    assert!(marker.is_for(&code), "repo.json is the code's");
    assert_eq!(marker.check.as_deref(), Some(text(&expected, "check").as_str()));
    let master = repo::unwrap_master(&code, &bucket.get("k").unwrap()).unwrap();
    assert!(repo::usable(&*master));
    (bucket, expected, master)
}

fn segment_id(name: &str) -> [u8; 32] {
    let mut id = [0u8; 32];
    id[..16].copy_from_slice(&gcb_core::hex_array::<16>(name).unwrap());
    id
}

#[test]
fn the_kotlin_repositorys_segments_read_to_the_counts_and_rows_kotlin_saw() {
    let (bucket, expected, master) = kotlin_repo();
    let mut all = Vec::new();
    for s in list(&expected, "segments") {
        let name = text(s, "name");
        let plain = gcb_core::container::open_small(&*master, KIND_INDEX, &segment_id(&name), &bucket.get(&format!("x/{name}")).unwrap()).unwrap();
        let seg = entry::parse_segment(&plain).unwrap();
        assert_eq!(i64::from(seg.seq), int(s, "seq"), "{name}");
        assert_eq!(seg.entries.len() as i64, int(s, "entries"), "{name}");
        assert_eq!(seg.malformed as i64, int(s, "badLines"), "{name}");
        all.extend(seg.entries);
    }
    // Kotlin's merged rows are the top-level entries and their older versions, each the merge of its id.
    let mut want: Vec<CloudEntry> = Vec::new();
    for e in list(&expected, "entries") {
        want.push(expected_entry(e));
        want.extend(list(e, "older").iter().map(expected_entry));
    }
    let mut got = entry::merge(all.clone());
    got.sort_by(|a, b| a.id.cmp(&b.id));
    want.sort_by(|a, b| a.id.cmp(&b.id));
    assert_eq!(got, want);
    assert!(got.iter().any(|e| e.rebuilt), "the vector holds a rebuilt entry that no full one names");
    // Every entry Kotlin wrote is written again by Rust to a line that reads back to the same entry, and a segment
    // of them all reads back whole.
    for e in &all {
        assert_eq!(CloudEntry::from_line(&e.to_line()).as_ref(), Ok(e));
    }
    assert_eq!(entry::parse_segment(&entry::segment(9, &all, &[])).unwrap().entries, all);
}

#[test]
fn the_kotlin_originals_metadata_block_opens_to_its_entry_without_the_hash() {
    let (bucket, expected, master) = kotlin_repo();
    let original = field(&expected, "original");
    let id_hex = text(original, "id");
    let id = gcb_core::hex_array::<32>(&id_hex).unwrap();
    let sealed = bucket.get(&format!("o/{id_hex}")).unwrap();
    let meta = gcb_core::container::open_meta(&*master, &id, &sealed[..gcb_core::format::data_start(KIND_ORIGINAL) as usize]).unwrap();
    let block = CloudEntry::from_line(&meta).unwrap();
    assert_eq!(block, expected_entry(field(original, "block")));
    assert_eq!(block.sha256, None);
    // Rust's block for the same entry fits and reads to the same thing.
    let ours = block.block_json();
    assert!(ours.len() <= MAX_BLOCK_JSON);
    assert_eq!(CloudEntry::from_line(&ours), Ok(block));
}

#[test]
fn a_repository_rust_writes_reads_back_through_the_directory_form() {
    // The other direction: Rust seals repo.json, k and a segment into a bucket, writes it as files the way the Kotlin
    // tests load one, and reads it back from the files.
    let code = code_of(9);
    let m: [u8; 32] = std::array::from_fn(|i| (i * 13 + 7) as u8);
    let src = MemBucket::new("s3.example.test", "rust-written");
    src.put("repo.json", &repo::repo_json(&code));
    src.put("k", &repo::wrap_master(&code, &m).unwrap());
    let name = "00112233445566778899aabbccddeeff";
    let entries = vec![sample(), CloudEntry { id: "e".repeat(64), name: "b/\"q\".jpg".to_owned(), sha256: Some("ab".repeat(32)), ..sample() }];
    src.put(&format!("x/{name}"), &gcb_core::container::seal(&m, KIND_INDEX, &segment_id(name), &entry::segment(1, &entries, &[]), None).unwrap());
    let dir = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../target/s2-roundtrip");
    let _ = std::fs::remove_dir_all(&dir);
    assert_eq!(bucket_dir::dump(&src, &dir).unwrap(), 3);
    let back = MemBucket::new("s3.example.test", "read-back");
    bucket_dir::load(&back, &dir).unwrap();
    std::fs::remove_dir_all(&dir).unwrap();
    assert!(repo::parse_repo(&back.get("repo.json").unwrap()).unwrap().is_for(&code));
    let master = repo::unwrap_master(&code, &back.get("k").unwrap()).unwrap();
    let plain = gcb_core::container::open_small(&*master, KIND_INDEX, &segment_id(name), &back.get(&format!("x/{name}")).unwrap()).unwrap();
    assert_eq!(entry::parse_segment(&plain).unwrap().entries, entries);
}
