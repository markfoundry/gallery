//! The backup engine against a bucket the Kotlin tests wrote (vectors/repo/bucket, made by WebFixturesTest), both ways:
//! a Rust run reads Kotlin's marker, key object, segments and objects (no upload of what is there, a twin found by Kotlin's
//! hash, the numbering carried on), and what a Rust run writes for a file Kotlin wrote is what Kotlin wrote: the same id,
//! the same object and thumbnail lengths, a metadata block of the same entry and the same index line.

mod common;

use common::s3::{Cloud, Opts};
use gcb_core::json::Value;
use gcb_engine::backup::engine::{NoControl, NoNotes};
use gcb_engine::ports::{BackupSource, Method};
use gcb_engine::testkit::s3::{MemoryLedger, Thumbs};
use std::path::PathBuf;
use std::sync::Arc;

fn vectors() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../vectors/repo")
}

fn expected() -> Value {
    gcb_core::json::parse(&String::from_utf8(std::fs::read(vectors().join("expected.json")).unwrap()).unwrap()).unwrap()
}

fn text<'a>(v: &'a Value, path: &[&str]) -> &'a str {
    match path.iter().fold(Some(v), |v, k| v.and_then(|v| v.get(k))) {
        Some(Value::Str(s)) => s,
        other => panic!("no text at {path:?}: {other:?}"),
    }
}

fn number(v: &Value, path: &[&str]) -> i64 {
    match path.iter().fold(Some(v), |v, k| v.and_then(|v| v.get(k))) {
        Some(Value::Int(n)) => *n,
        other => panic!("no number at {path:?}: {other:?}"),
    }
}

/// Kotlin's keys (the recovery code opens `k` to the master key) and its bucket loaded into the rig's.
fn kotlin_cloud(load: bool) -> (Cloud, Value) {
    let v = expected();
    let code = gcb_core::code::parse(text(&v, &["code"])).unwrap();
    let k = std::fs::read(vectors().join("bucket/k")).unwrap();
    let master = gcb_core::container::open_key_object(&code, &k).unwrap();
    let c = Cloud::with_keys(*master, *code);
    if load {
        let n = common::bucket_dir::load(&c.bucket, &vectors().join("bucket")).unwrap();
        assert_eq!(n, 6);
    } else {
        c.bucket.put("repo.json", &std::fs::read(vectors().join("bucket/repo.json")).unwrap());
        c.bucket.put("k", &k);
    }
    (c, v)
}

fn id_check(v: &Value) -> String {
    text(v, &["idCheck", "id"]).to_owned()
}

/// Kotlin's video as the phone has it: its name, folder, size and times, and the bytes its object holds.
fn kotlin_video(c: &Cloud, v: &Value) -> BackupSource {
    let id = id_check(v);
    let object = std::fs::read(vectors().join(format!("bucket/o/{id}"))).unwrap();
    let hex: [u8; 32] = gcb_core::hex_array(&id).unwrap();
    let (_, bytes) = gcb_core::container::open_original(&c.master, &hex, &object).unwrap();
    assert_eq!(bytes.len() as i64, number(v, &["original", "size"]));
    let s = c.phone.add_as(1, "VID_0001.mp4", "DCIM/Camera/", bytes.len(), number(v, &["idCheck", "modifiedMs"]));
    c.phone.put(1, bytes);
    BackupSource { taken_ms: 1_734_999_000_000, mime: "video/mp4".to_owned(), width: 1920, height: 1080, ..s }
}

fn kotlin_thumbnail(c: &Cloud, v: &Value) -> Vec<u8> {
    let id = id_check(v);
    let hex: [u8; 32] = gcb_core::hex_array(&id).unwrap();
    let sealed = std::fs::read(vectors().join(format!("bucket/t/{id}"))).unwrap();
    let t = gcb_core::container::open_small(&c.master, gcb_core::format::KIND_THUMB, &hex, &sealed).unwrap();
    assert_eq!(t.len() as i64, number(v, &["thumbnail", "size"]));
    t
}

#[test]
fn a_rust_run_over_a_bucket_kotlin_wrote_finds_its_video_there_and_its_twin_by_kotlins_hash() {
    let (c, v) = kotlin_cloud(true);
    let video = kotlin_video(&c, &v);
    assert_eq!(c.id_of(&video), id_check(&v), "Rust names the file as Kotlin did");
    let copy = c.phone.add_as(2, "copy.mp4", "Download/", video.size_bytes as usize, 1_735_500_000_000);
    c.phone.put(2, c.phone.content(1));
    let before = c.object_keys();
    let r = c.run(&c.target_with(Opts { contents: Some(c.contents()), ..c.opts() }), &[video.clone(), copy.clone()]);
    assert_eq!(r.end, gcb_engine::error::BackupEnd::Complete);
    assert_eq!((r.copied, r.already_there, r.duplicates, r.failed), (0, 1, 1, 0), "nothing sent: one there, one found by Kotlin's hash");
    assert_eq!(c.object_keys(), before);
    assert_eq!(c.bucket.count(Method::Put, "o/"), 0);
    let row = c.ledger.row(&c.target_id, &copy.key).unwrap();
    assert_eq!(row.dest_path, format!("o/{}", id_check(&v)));
}

#[test]
fn a_rust_run_adds_to_a_bucket_kotlin_wrote_and_its_index_reads_both_with_the_numbering_carried_on() {
    let (c, v) = kotlin_cloud(true);
    let kotlin = c.index().read().unwrap();
    // Six rows, one with an older version under the same name: seven entries by id.
    let rows = match v.get("entries") {
        Some(Value::Arr(rows)) => rows.clone(),
        other => panic!("no rows: {other:?}"),
    };
    let mut ids: Vec<String> = rows.iter().map(|r| text(r, &["id"]).to_owned()).collect();
    for r in &rows {
        if let Some(Value::Arr(older)) = r.get("older") {
            ids.extend(older.iter().map(|o| text(o, &["id"]).to_owned()));
        }
    }
    ids.sort();
    let mut read: Vec<String> = kotlin.entries.iter().map(|e| e.id.clone()).collect();
    read.sort();
    assert_eq!(read, ids, "Rust reads Kotlin's segments to the entries Kotlin's merge gives");
    assert_eq!(kotlin.max_seq as i64, number(&v, &["stats", "maxSeq"]));
    let new = c.phone.add(7, 4000);
    let r = c.run(&c.target(), std::slice::from_ref(&new));
    assert_eq!((r.copied, r.failed), (1, 0));
    let both = c.index().read().unwrap();
    assert_eq!(both.entries.len(), kotlin.entries.len() + 1);
    assert!(both.entries.iter().any(|e| e.id == c.id_of(&new)));
    assert_eq!(both.max_seq, kotlin.max_seq + 1, "the segment Rust wrote is numbered after Kotlin's last");
    assert_eq!(both.segments, kotlin.segments + 1);
    assert_eq!(c.open_original(&c.id_of(&new)), c.phone.content(7));
}

#[test]
fn what_a_rust_run_writes_for_kotlins_video_is_what_kotlin_wrote() {
    let (c, v) = kotlin_cloud(false);
    let video = kotlin_video(&c, &v);
    let thumb = kotlin_thumbnail(&c, &v);
    let id = id_check(&v);
    let hex: [u8; 32] = gcb_core::hex_array(&id).unwrap();
    let meta = |bytes: &[u8]| gcb_core::container::open_meta(&c.master, &hex, bytes).unwrap();
    let kotlin_object = std::fs::read(vectors().join(format!("bucket/o/{id}"))).unwrap();
    let kotlin_meta = meta(&kotlin_object);
    let kotlin_entry = gcb_engine::entry::CloudEntry::from_json(std::str::from_utf8(&kotlin_meta).unwrap()).unwrap();
    let (k, _) = kotlin_cloud(true);
    let kotlins_in_index = k.index_entries().into_iter().find(|e| e.id == id).unwrap();
    assert_eq!(kotlins_in_index.sha256.as_deref(), Some(text(&v, &["original", "sha256"])));
    // Kotlin's times: the block's when the upload started, the index line's when the object was in.
    c.clock.set(kotlin_entry.at_ms);
    let (clock, key, at) = (c.clock.clone(), format!("o/{id}"), kotlins_in_index.at_ms);
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.key == key {
            clock.set(at);
        }
    });
    let target = c.target_with(Opts { thumbnails: Arc::new(Thumbs(Some(thumb))), ..c.opts() });
    let r = c.engine_with(Arc::new(MemoryLedger::new())).run(&target, std::slice::from_ref(&video), &NoControl, &NoNotes, &c.cancel()).unwrap();
    assert_eq!((r.copied, r.failed), (1, 0));
    let ours = c.object(&format!("o/{id}"));
    assert_eq!(ours.len() as i64, number(&v, &["original", "objectLength"]), "the object is as long as Kotlin's");
    assert_eq!(ours.len(), kotlin_object.len());
    let our_meta = meta(&ours);
    let our_entry = gcb_engine::entry::CloudEntry::from_json(std::str::from_utf8(&our_meta).unwrap()).unwrap();
    // The vector's block was written by the JVM's org.json (its own key order, `/` not escaped), a phone's by Android's,
    // whose text S2's codec writes: the two blocks say the same entry.
    assert_eq!(line(&our_entry), line(&kotlin_entry), "the metadata block says what Kotlin's says");
    let kotlin_thumb = std::fs::read(vectors().join(format!("bucket/t/{id}"))).unwrap();
    assert_eq!(c.object(&format!("t/{id}")).len(), kotlin_thumb.len(), "the thumbnail object is as long as Kotlin's");
    // The index line Rust wrote is the line Kotlin's segment holds for the video (with its hash, which the block has not).
    let ours_in_index = c.index_entries().into_iter().find(|e| e.id == id).unwrap();
    assert_eq!(line(&ours_in_index), line(&kotlins_in_index));
    if let Ok(dir) = std::env::var("GCB_S3_DUMP") {
        // For the Kotlin side to read: the bucket as this run left it.
        common::bucket_dir::dump(&c.bucket, std::path::Path::new(&dir)).unwrap();
    }
}

/// An index line as text, so a failure shows both.
fn line(e: &gcb_engine::entry::CloudEntry) -> String {
    String::from_utf8(e.to_line()).unwrap()
}
