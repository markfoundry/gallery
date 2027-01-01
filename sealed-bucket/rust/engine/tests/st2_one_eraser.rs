//! Who may take anything out of a bucket (spec/CLOUD_DELETE.md section 12.2; Kotlin `OneWriterOfDeletionsTest` and its
//! `@SealedBucketInternal` rule): one call erases, and nothing of a backup run, a restore, the library, a setup or the host's
//! facade can name it, the listing of versions or the copy back. This reads the sources of the engine and of the ffi crate,
//! comments left out, and fails for a use from anywhere but the purge and the writer of deletions (neither is ported yet:
//! until then nothing calls them). A rule whose subject is gone fails too, so a rename cannot empty it.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::Path;

/// `src` without block comments and without `//` comments (a line's own, or after code with no string before them).
fn code(src: &str) -> String {
    let mut out = String::new();
    let mut rest = src;
    while let Some(at) = rest.find("/*") {
        out.push_str(&rest[..at]);
        rest = rest[at..].find("*/").map_or("", |end| &rest[at + end + 2..]);
    }
    out.push_str(rest);
    out.lines().map(|line| match line.find("//") { Some(at) if !line[..at].contains('"') => &line[..at], _ => line }).collect::<Vec<_>>().join("\n")
}

fn read(dir: &Path, name: &str, out: &mut BTreeMap<String, String>) {
    let mut entries: Vec<_> = fs::read_dir(dir).unwrap().map(|e| e.unwrap().path()).collect();
    entries.sort();
    for path in entries {
        let here = format!("{name}/{}", path.file_name().unwrap().to_str().unwrap());
        if path.is_dir() {
            read(&path, &here, out);
        } else if here.ends_with(".rs") {
            out.insert(here, code(&fs::read_to_string(&path).unwrap()));
        }
    }
}

/// Every source file that ships, by `engine/src/...` or `ffi/src/...`, comments left out. The fakes (`testkit`) are in: a
/// host's debug build may hold them.
fn sources() -> BTreeMap<String, String> {
    let engine = Path::new(env!("CARGO_MANIFEST_DIR"));
    let mut out = BTreeMap::new();
    read(&engine.join("src"), "engine/src", &mut out);
    read(&engine.join("../ffi/src"), "ffi/src", &mut out);
    out
}

fn files_with(all: &BTreeMap<String, String>, what: &str) -> BTreeSet<String> {
    all.iter().filter(|(_, text)| text.contains(what)).map(|(name, _)| name.clone()).collect()
}

/// Where the purge and the writer of deletions will live: the only places that may use the three calls.
fn is_the_purge(file: &str) -> bool {
    file.starts_with("engine/src/purge") || file.starts_with("engine/src/removals")
}

const CLIENT: &str = "engine/src/bucket/client.rs";
const ERASE: &str = "engine/src/bucket/erase.rs";

#[test]
fn the_scan_reads_the_sources_and_leaves_comments_out() {
    let all = sources();
    for must in [CLIENT, ERASE, "engine/src/backup/target.rs", "engine/src/backup/engine.rs", "engine/src/restore/engine.rs", "engine/src/repository.rs", "engine/src/testkit/mem_bucket.rs", "ffi/src/engine_facade.rs"] {
        assert!(all.contains_key(must), "{must} is not read");
    }
    assert!(all.len() > 60, "{} files", all.len());
    assert_eq!(code("a.erase(x); // b.erase(y)\n/* c.erase(z)\n */ d /// e.erase()\nlet s = \"// kept\";"), "a.erase(x); \n d \nlet s = \"// kept\";");
    assert!(fs::read_to_string(Path::new(env!("CARGO_MANIFEST_DIR")).join("src/bucket/erase.rs")).unwrap().contains("`erase` is the only call"), "the comments are there to leave out");
}

#[test]
fn only_the_purge_may_list_versions_erase_or_copy_back() {
    let all = sources();
    // The three are declared in one file, by these names.
    for declared in ["pub fn versions(&self, name: &str) -> Result<Option<Versions>, CloudError>", "pub fn erase(&self, kind: ErasableKind", "pub fn copy_back(&self"] {
        assert_eq!(files_with(&all, declared), BTreeSet::from([ERASE.to_owned()]), "{declared}");
    }
    let rules = [
        (".erase(", "only the purge erases an object"),
        (".versions(", "only the purge lists the versions of a name"),
        (".copy_back(", "only a put back copies a version back"),
        ("erasable_name(", "a name to erase is made in one place"),
        ("ErasableKind", "nothing of a run names a kind to erase"),
    ];
    for (call, why) in rules {
        let used: BTreeSet<String> = files_with(&all, call).into_iter().filter(|f| f != ERASE && !is_the_purge(f)).collect();
        assert_eq!(used, BTreeSet::new(), "{why} ({call})");
    }
    // Nothing else reaches into that file: the listing's reader takes the shape of a version from it, and no more.
    let reaching: BTreeSet<String> = files_with(&all, "bucket::erase").into_iter().filter(|f| !is_the_purge(f)).collect();
    assert_eq!(reaching, BTreeSet::from(["engine/src/bucket/listing.rs".to_owned()]));
    let listing = &all["engine/src/bucket/listing.rs"];
    assert_eq!(listing.matches("bucket::erase").count(), 1);
    assert!(listing.contains("use crate::bucket::erase::ObjectVersion;"));
}

#[test]
fn no_backup_or_restore_run_and_no_host_can_reach_them() {
    let all = sources();
    let runs: Vec<&String> = all.keys().filter(|f| ["engine/src/backup/", "engine/src/restore/", "engine/src/library/", "engine/src/setup/", "engine/src/share/", "engine/src/repository.rs", "ffi/src/"].iter().any(|p| f.starts_with(p))).collect();
    assert!(runs.len() > 40, "{} files", runs.len());
    for file in runs {
        for name in [".erase(", ".versions(", ".copy_back(", "erasable_name", "ErasableKind", "bucket::erase", "ObjectVersion", "x-amz-copy-source", "\"versionId\"", "\"versions\""] {
            assert!(!all[file].contains(name), "{file} names {name}");
        }
    }
}

#[test]
fn the_only_delete_requests_of_a_bucket_are_the_erase_and_an_unfinished_uploads_end() {
    let all = sources();
    // What sends: the fakes answer such a request and send none; `ports.rs` declares the method.
    let sending: BTreeSet<String> = files_with(&all, "Method::Delete").into_iter().filter(|f| f.starts_with("engine/src/") && !f.starts_with("engine/src/testkit/") && f != "engine/src/ports.rs").collect();
    // The share service is another server with its own gateway: it deletes a link there, never an object here.
    let bucket: BTreeSet<String> = sending.into_iter().filter(|f| !f.starts_with("engine/src/share/")).collect();
    assert_eq!(bucket, BTreeSet::from([CLIENT.to_owned(), ERASE.to_owned()]));
    let lines = |file: &str| all[file].lines().filter(|l| l.contains("Method::Delete")).map(str::trim).map(str::to_owned).collect::<Vec<_>>();
    let (abort, erase) = (lines(CLIENT), lines(ERASE));
    assert_eq!(abort.len(), 1, "{abort:?}");
    assert!(abort[0].contains("&[(\"uploadId\", upload_id)]"), "the client's one delete ends an upload that was never completed: {abort:?}");
    assert_eq!(erase.len(), 1, "{erase:?}");
    assert!(erase[0].contains("self.call(Method::Delete, Some(&name), &query"), "{erase:?}");
    // The erase can name nothing but o/<id> and t/<id>: its name comes from the one place that makes one, and a query of a version only.
    let text = &all[ERASE];
    let body = &text[text.find("pub fn erase(&self").unwrap()..text.find("pub fn copy_back(&self").unwrap()];
    assert!(body.contains("let name = erasable_name(kind, id).ok_or(NOT_AN_ID)?;"));
    assert!(body.contains("version_id.map(|v| (\"versionId\", v))"));
    assert_eq!(body.matches("let name").count(), 1);
    // The fakes in the source tree send nothing: no client call is made from them.
    for (file, text) in all.iter().filter(|(f, _)| f.starts_with("engine/src/testkit/")) {
        assert!(!text.contains(".abort_upload(") && !text.contains("Call::new(Method::Delete") && !text.contains(".call(Method::Delete"), "{file} sends a delete");
    }
}
