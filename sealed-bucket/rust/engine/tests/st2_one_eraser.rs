//! Who may take anything out of a bucket (spec/CLOUD_DELETE.md section 12.2; Kotlin `OneWriterOfDeletionsTest` and its
//! `@SealedBucketInternal` rule): one call erases, and nothing of a backup run, a restore, the library, a setup or the host's
//! facade can name it, the listing of versions or the copy back. This reads the sources of the engine and of the ffi crate,
//! comments left out, and fails for a use from anywhere but the purge and the writer of deletions, each one file named below.
//! A rule whose subject is gone fails too, so a rename cannot empty it.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::Path;

type Sources = BTreeMap<String, String>;

fn in_a_name(c: char) -> bool {
    c.is_alphanumeric() || c == '_'
}

/// Where the string that opens at `at` (a `"`) ends: one past its closing `"`, a `\` taking the character after it along.
fn string_end(src: &[char], at: usize) -> usize {
    let mut i = at + 1;
    while i < src.len() {
        match src[i] {
            '\\' => i += 2,
            '"' => return i + 1,
            _ => i += 1,
        }
    }
    src.len()
}

/// Where a raw string that starts at `at` (`r"`, `r#"`, with `b` or `c` before it) ends, or `None` when none starts there.
fn raw_string_end(src: &[char], at: usize) -> Option<usize> {
    let mut i = at;
    if matches!(src[i], 'b' | 'c') {
        i += 1;
    }
    if src.get(i) != Some(&'r') {
        return None;
    }
    let hashes = src[i + 1..].iter().take_while(|c| **c == '#').count();
    let open = i + 1 + hashes;
    if src.get(open) != Some(&'"') {
        return None;
    }
    let mut j = open + 1;
    while j < src.len() {
        if src[j] == '"' && src[j + 1..].iter().take(hashes).filter(|c| **c == '#').count() == hashes {
            return Some(j + 1 + hashes);
        }
        j += 1;
    }
    Some(src.len())
}

/// `src` without its comments: `//` to the end of its line and `/* */`, nested as Rust nests them. A string, a raw string and
/// a character are copied whole, so a `/*` or a `//` inside one (`"bytes 0-99/*"`) starts no comment and hides nothing.
fn code(src: &str) -> String {
    let src: Vec<char> = src.chars().collect();
    let mut out = String::new();
    let mut i = 0;
    while i < src.len() {
        let (c, next) = (src[i], src.get(i + 1).copied());
        let starts_a_token = i == 0 || !in_a_name(src[i - 1]);
        let end = match c {
            '/' if next == Some('/') => {
                i += src[i..].iter().position(|c| *c == '\n').unwrap_or(src.len() - i);
                continue;
            }
            '/' if next == Some('*') => {
                let mut depth = 1;
                i += 2;
                while i < src.len() && depth > 0 {
                    match (src[i], src.get(i + 1)) {
                        ('/', Some('*')) => (depth, i) = (depth + 1, i + 2),
                        ('*', Some('/')) => (depth, i) = (depth - 1, i + 2),
                        _ => i += 1,
                    }
                }
                continue;
            }
            '"' => string_end(&src, i),
            'r' | 'b' | 'c' if starts_a_token => raw_string_end(&src, i).unwrap_or(i + 1),
            // A character (`'"'`, `'\''`, `'\u{2f}'`), not a lifetime.
            '\'' if next == Some('\\') => src[i + 3..].iter().position(|c| *c == '\'').map_or(src.len(), |n| i + 3 + n + 1),
            '\'' if src.get(i + 2) == Some(&'\'') => i + 3,
            _ => i + 1,
        };
        let end = end.min(src.len());
        out.extend(&src[i..end]);
        i = end;
    }
    out
}

fn read(dir: &Path, name: &str, out: &mut Sources) {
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
fn sources() -> Sources {
    let engine = Path::new(env!("CARGO_MANIFEST_DIR"));
    let mut out = BTreeMap::new();
    read(&engine.join("src"), "engine/src", &mut out);
    read(&engine.join("../ffi/src"), "ffi/src", &mut out);
    out
}

/// Made-up sources for a rule to be tried on, read as the real ones are.
fn made_up(files: &[(&str, &str)]) -> Sources {
    files.iter().map(|(name, text)| ((*name).to_owned(), code(text))).collect()
}

fn files_with(all: &Sources, what: &str) -> BTreeSet<String> {
    all.iter().filter(|(_, text)| text.contains(what)).map(|(name, _)| name.clone()).collect()
}

fn squeezed(text: &str) -> String {
    text.chars().filter(|c| !c.is_whitespace()).collect()
}

/// The name `word` on its own: not a part of a longer name (`erase`, not `erased` or `can_erase`).
fn has_word(text: &str, word: &str) -> bool {
    text.match_indices(word).any(|(at, _)| !text[..at].chars().next_back().is_some_and(in_a_name) && !text[at + word.len()..].chars().next().is_some_and(in_a_name))
}

/// A call of the function `name` in any form: `x.name(..)`, or by its path (`S3Client::name(&x, ..)`, `Self::name`, the
/// path handed on as a function). A path that goes on (`erase::ObjectVersion`) is a module, not a call.
fn has_call(text: &str, name: &str) -> bool {
    let text = squeezed(text);
    let path = format!("::{name}");
    text.contains(&format!(".{name}(")) || text.match_indices(&path).any(|(at, _)| !text[at + path.len()..].starts_with("::") && !text[at + path.len()..].chars().next().is_some_and(in_a_name))
}

const CLIENT: &str = "engine/src/bucket/client.rs";
const ERASE: &str = "engine/src/bucket/erase.rs";
const LISTING: &str = "engine/src/bucket/listing.rs";
const BUCKET_MOD: &str = "engine/src/bucket/mod.rs";

/// The purge's file (the twin of Kotlin `Purge.kt`) and the file of the writer of deletions (the twin of `Removals.kt`), each
/// by its exact path: row 10 of docs/RUST_WIRING.md section 11 names the purge's here and row 9 the writer's, one file
/// each. A path is matched whole: no `purge_x.rs`, no `purgeable.rs`, no folder.
const PURGE: &[&str] = &["engine/src/purge/run.rs"];
const REMOVALS: &[&str] = &["engine/src/removals/writer.rs"];

enum Form {
    /// The name on its own anywhere in the code: a call in any form, an import, a path.
    Word(&'static str),
    Call(&'static str),
    Text(&'static str),
}

/// What may be named, the only files that may (beside the file that declares the three calls), and why. As in Kotlin: only
/// the purge erases, only the writer copies back, and only the writer runs the purge or makes the bucket it erases in.
fn rules() -> Vec<(Form, Vec<&'static str>, &'static str)> {
    let purge = || PURGE.to_vec();
    let writer = || REMOVALS.to_vec();
    let both = || [PURGE, REMOVALS].concat();
    vec![
        (Form::Word("erase"), [&[LISTING, BUCKET_MOD], PURGE].concat(), "only the purge erases an object"),
        (Form::Call("erase"), purge(), "only the purge erases an object"),
        (Form::Call("versions"), both(), "only the purge and the writer list the versions of a name"),
        (Form::Word("copy_back"), writer(), "only a put back copies a version back"),
        (Form::Call("copy_back"), writer(), "only a put back copies a version back"),
        (Form::Word("erasable_name"), purge(), "a name to erase is made in one place"),
        (Form::Word("ErasableKind"), purge(), "nothing of a run names a kind to erase"),
        (Form::Word("ObjectVersion"), [&[LISTING], PURGE, REMOVALS].concat(), "a version is read by the listing and weighed by the purge"),
        (Form::Text("bucket::erase"), [&[LISTING], PURGE, REMOVALS].concat(), "nothing else reaches into the file of the three calls"),
        (Form::Word("BucketPurge"), both(), "the bucket the purge erases in is the purge's, made by the writer"),
        (Form::Word("Purge"), both(), "the purge is run by the writer, after its guards"),
        (Form::Text("purge::"), writer(), "the purge is run by the writer, after its guards"),
        (Form::Word("Removals"), writer(), "the writer is named by its own file until a place makes it"),
        (Form::Text("removals::"), vec![], "the writer is named by its own file until a place makes it"),
        // Under another name the two rules above would see nothing: `use crate::purge as p; p::step()`.
        (Form::Text("purgeas"), vec![], "the purge's module is given no other name"),
        (Form::Text("removalsas"), vec![], "the writer's module is given no other name"),
    ]
}

/// Every use a rule does not allow, as `file: why (what)`.
fn strays(all: &Sources) -> Vec<String> {
    let mut out = Vec::new();
    for (form, allowed, why) in rules() {
        let (what, found): (String, Box<dyn Fn(&str) -> bool>) = match form {
            Form::Word(w) => (format!("the name {w}"), Box::new(move |t| has_word(t, w))),
            Form::Call(c) => (format!("a call of {c}"), Box::new(move |t| has_call(t, c))),
            Form::Text(x) => (x.to_owned(), Box::new(move |t| squeezed(t).contains(x))),
        };
        out.extend(all.iter().filter(|(file, text)| file.as_str() != ERASE && !allowed.contains(&file.as_str()) && found(text)).map(|(file, _)| format!("{file}: {why} ({what})")));
    }
    out
}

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
fn a_comment_opener_inside_a_string_or_a_character_hides_nothing() {
    // What follows a `/*` in a string is code: it is read, not hidden up to the next `*/` or the end of the file.
    for kept in [
        "f(\"bytes 0-99/*\");\nc.erase(k);",
        "f(\"bytes 0-99/*\");\nc.erase(k);\ng(\"bytes */100\");",
        "f(\"a \\\" /*\"); c.erase(k);",
        "f(\"a \\\\\"); c.erase(k); g(\"/*\");",
        "f(r\"/*\"); c.erase(k);",
        "f(r#\"a \" /*\"#); c.erase(k);",
        "f(br##\"a \"# /*\"##); c.erase(k);",
        "f('\"'); c.erase(k); g('\"', \"/*\");",
        "f('\\'', '/', '*'); c.erase(k); g(b'\"');",
        "f(\"//\"); c.erase(k);",
        "fn f<'a>(x: &'a str) { c.erase(k); g(\"/*\") }",
        "let r = 1; let br = r\"/*\"; c.erase(k);",
    ] {
        assert_eq!(code(kept), kept, "nothing of it is a comment");
        assert!(has_call(&code(kept), "erase"), "{kept}");
    }
    // And a comment is still left out, nested ones and one after a string too.
    for (src, left) in [
        ("a /* b /* c.erase() */ d.erase() */ e", "a  e"),
        ("f(\"/*\"); /* c.erase(k) */ g()", "f(\"/*\");  g()"),
        ("f(\"x\"); // c.erase(k)\ng()", "f(\"x\"); \ng()"),
        ("f('\"'); // c.erase(\"k\")\ng()", "f('\"'); \ng()"),
        ("f(r#\"x\"#); /* c.erase(k) */", "f(r#\"x\"#); "),
        ("let r#type = 1; /* c.erase(k) */", "let r#type = 1; "),
        ("a /* never closed c.erase(k)", "a "),
    ] {
        assert_eq!(code(src), left);
        assert!(!has_call(&code(src), "erase"), "{src}");
    }
    // The sources have such a string today, and what follows it is read.
    let tests = &sources()["engine/src/library/chunks_tests.rs"];
    let at = tests.find("\"bytes 0-99/*\"").expect("the string that used to hide the lines after it");
    assert!(tests[at..].contains("said_total(\"bytes 0-99\")") && tests.trim_end().ends_with('}'), "the lines after it are read");
}

#[test]
fn only_the_purge_may_list_versions_erase_or_copy_back() {
    let all = sources();
    // The three are declared in one file, by these names.
    for declared in ["pub fn versions(&self, name: &str) -> Result<Option<Versions>, CloudError>", "pub fn erase(&self, kind: ErasableKind", "pub fn copy_back(&self"] {
        assert_eq!(files_with(&all, declared), BTreeSet::from([ERASE.to_owned()]), "{declared}");
    }
    for subject in ["erase", "copy_back", "erasable_name", "ErasableKind", "ObjectVersion"] {
        assert!(has_word(&all[ERASE], subject), "{subject} is gone from the file that declares it");
    }
    assert_eq!(strays(&all), Vec::<String>::new());
    // The two files that name the module say this of it and no more.
    let naming = |file: &str| all[file].lines().filter(|l| has_word(l, "erase")).map(str::trim).map(str::to_owned).collect::<Vec<_>>();
    assert_eq!(naming(LISTING), vec!["use crate::bucket::erase::ObjectVersion;"]);
    assert_eq!(naming(BUCKET_MOD), vec!["pub mod erase;"]);
    // The purge and the writer are files that exist, each named once.
    for file in PURGE.iter().chain(REMOVALS) {
        assert!(all.contains_key(*file), "{file} is named and is not there");
    }
    assert!(PURGE.len() <= 1 && REMOVALS.len() <= 1 && PURGE.iter().all(|f| !REMOVALS.contains(f)));
}

#[test]
fn every_form_of_the_three_calls_is_caught_wherever_it_is() {
    let base = [(ERASE, "pub fn erase(&self) {}"), (LISTING, "use crate::bucket::erase::ObjectVersion;"), (BUCKET_MOD, "pub mod erase;")];
    let caught = |file: &str, text: &str| {
        let mut files = base.to_vec();
        files.push((file, text));
        strays(&made_up(&files)).into_iter().filter(|s| s.starts_with(&format!("{file}: "))).count() > 0
    };
    assert_eq!(strays(&made_up(&base)), Vec::<String>::new(), "the three files as they are break no rule");
    let reader = "engine/src/library/reader.rs";
    for call in [
        "c.erase(kind, id, None)",
        "c.versions(\"o/\")",
        "c.copy_back(id, v)",
        // By the path, the client handed over as an argument.
        "S3Client::versions(&c, \"o/\")",
        "S3Client::erase(&c, kind, id, None)",
        "S3Client::copy_back(&c, id, v)",
        "<S3Client>::erase(&c, kind, id, None)",
        "Self::versions(self, name)",
        "names.iter().map(|n| (S3Client::versions)(&c, n))",
        "let f = S3Client::copy_back; f(&c, id, v)",
        "let f: fn(&S3Client, &str) -> _ = S3Client::versions;",
        "c\n    .erase (kind, id, None)",
        "S3Client :: copy_back (&c, id, v)",
        // Past a string that opens a comment to a scan that does not know strings.
        "f(\"bytes 0-99/*\"); c.erase(kind, id, None)",
        "use crate::bucket::erase::*;",
        "use crate::bucket::{client, erase};",
        "use crate::bucket::erase::{ErasableKind as K};",
        "let n = erasable_name(kind, id);",
        "fn weigh(v: &ObjectVersion) {}",
        "BucketPurge::new(c)",
        "Purge::run(bucket)",
        "crate::purge::run(bucket)",
        "Removals::new(files)",
        "crate::removals::open(files)",
        "use crate::purge as p; p::step()",
        "use gcb_engine::{purge as quiet}; quiet::step()",
        "use crate::removals\n    as w; w::open(files)",
    ] {
        assert!(caught(reader, call), "in the library: {call}");
        assert!(caught("ffi/src/engine_facade.rs", call), "in the facade: {call}");
        assert!(caught("engine/src/share/links.rs", call), "in the share code: {call}");
    }
    // No file is let through by the start of its name: until rows 9 and 10 name one file each, none may.
    for file in ["engine/src/purge.rs", "engine/src/purge_x.rs", "engine/src/purgeable.rs", "engine/src/purge/mod.rs", "engine/src/removals.rs", "engine/src/removals/mod.rs", "engine/src/removals/put_back.rs"] {
        for call in ["c.erase(kind, id, None)", "c.versions(name)", "c.copy_back(id, v)"] {
            assert!(caught(file, call), "{file}: {call}");
        }
    }
    // What is no use of them: a longer name, a field, a module path that goes on, a word in a comment.
    for fine in ["let erased = can_erase(x);", "page.versions.len()", "let versions = 1; f(versions)", "x.reversions()", "// c.erase(k)", "/* S3Client::versions */", "self.keep.delete(name)"] {
        assert!(!caught(reader, fine), "{fine}");
    }
}

#[test]
fn no_backup_or_restore_run_and_no_host_can_reach_them() {
    let all = sources();
    let runs: Vec<&String> = all.keys().filter(|f| ["engine/src/backup/", "engine/src/restore/", "engine/src/library/", "engine/src/setup/", "engine/src/share/", "engine/src/repository.rs", "ffi/src/"].iter().any(|p| f.starts_with(p))).collect();
    assert!(runs.len() > 40, "{} files", runs.len());
    for file in runs {
        for name in ["erase", "copy_back", "erasable_name", "ErasableKind", "ObjectVersion"] {
            assert!(!has_word(&all[file], name), "{file} names {name}");
        }
        for call in ["erase", "versions", "copy_back"] {
            assert!(!has_call(&all[file], call), "{file} calls {call}");
        }
        for text in ["bucket::erase", "x-amz-copy-source", "\"versionId\"", "\"versions\""] {
            assert!(!squeezed(&all[file]).contains(text), "{file} names {text}");
        }
    }
}

/// Every line that names the method a delete is sent with, in any spelling (`Method::Delete`, an import of it under another
/// name, `DELETE`), by file.
fn delete_lines(all: &Sources) -> BTreeMap<String, Vec<String>> {
    let names = |l: &str| has_word(l, "Delete") || has_word(l, "DELETE");
    all.iter().map(|(file, text)| (file.clone(), text.lines().filter(|l| names(l)).map(|l| l.trim().to_owned()).collect::<Vec<_>>())).filter(|(_, lines)| !lines.is_empty()).collect()
}

const PORTS: &str = "engine/src/ports.rs";
const FFI_PORTS: &str = "ffi/src/engine_ports.rs";
const SHARE_GATEWAY: &str = "engine/src/share/gateway.rs";
const SHARE_REGISTRAR: &str = "engine/src/share/registrar.rs";
const FAKE_BUCKET: &str = "engine/src/testkit/mem_bucket.rs";
const FAKE_COUNTS: &str = "engine/src/testkit/s4.rs";

#[test]
fn the_only_delete_requests_of_a_bucket_are_the_erase_and_an_unfinished_uploads_end() {
    let all = sources();
    let naming = delete_lines(&all);
    // Every file of the engine and of the ffi crate that names the method at all, each for a reason of its own.
    assert_eq!(naming.keys().map(String::as_str).collect::<Vec<_>>(), vec![CLIENT, ERASE, PORTS, SHARE_GATEWAY, SHARE_REGISTRAR, FAKE_BUCKET, FAKE_COUNTS, FFI_PORTS]);
    // The port declares the method and its name on the wire; the ffi crate hands the same list of methods to the host.
    assert_eq!(naming[PORTS], vec!["Delete,", "Method::Delete => \"DELETE\","]);
    assert_eq!(naming[FFI_PORTS], vec!["HttpMethod ~ p::Method { Get, Head, Put, Post, Delete }"]);
    // The share service is another server with its own gateway: it deletes a link there, never an object here. Two named
    // files, as in Kotlin (`ShareGateway.kt`, `ServiceRegistrar.kt`): the gate that lets it through to a share path only,
    // and the two calls that cancel a link.
    assert_eq!(naming[SHARE_GATEWAY], vec!["Method::Delete => path == SHARES || is_share_path(path),"]);
    assert_eq!(naming[SHARE_REGISTRAR].len(), 2, "{:?}", naming[SHARE_REGISTRAR]);
    assert!(naming[SHARE_REGISTRAR][0].starts_with("let a = self.call(\"cancel\", Method::Delete, format!(\"/api/owner/shares/{}\", id.hex()), None)"));
    assert!(naming[SHARE_REGISTRAR][1].starts_with("let a = self.call(\"cancelAll\", Method::Delete, \"/api/owner/shares\".to_owned(), None)"));
    // The fakes answer such a request and count them; they send none (these lines are all that name the method there).
    assert_eq!(naming[FAKE_BUCKET].len(), 2, "{:?}", naming[FAKE_BUCKET]);
    assert!(naming[FAKE_BUCKET].iter().all(|l| l.starts_with("(Method::Delete, ") && l.contains(") => ")), "the fake bucket answers: {:?}", naming[FAKE_BUCKET]);
    assert_eq!(naming[FAKE_COUNTS], vec!["self.bucket.requests().iter().filter(|s| matches!(s.method, Method::Put | Method::Post | Method::Delete)).count()"]);
    for (file, text) in all.iter().filter(|(f, _)| f.starts_with("engine/src/testkit/")) {
        assert!(!has_word(text, "abort_upload"), "{file} ends an upload");
    }
    // What is left is the bucket's: the client's one delete ends an upload that was never completed, and never without its id.
    let (abort, erase) = (&naming[CLIENT], &naming[ERASE]);
    assert_eq!(abort.len(), 1, "{abort:?}");
    assert!(abort[0].contains("&[(\"uploadId\", upload_id)]"), "{abort:?}");
    let client = &all[CLIENT];
    let aborting = &client[client.find("pub fn abort_upload(").unwrap()..client.find("pub fn list_parts(").unwrap()];
    assert!(squeezed(aborting).starts_with("pubfnabort_upload(&self,key:&str,upload_id:&str)->Result<(),CloudError>{ifupload_id.is_empty(){returnErr(listing::NO_UPLOAD_ID);}letcall=self.call(Method::Delete,"), "an abort is not sent without an upload id");
    assert_eq!(erase.len(), 1, "{erase:?}");
    assert!(erase[0].contains("self.call(Method::Delete, Some(&name), &query"), "{erase:?}");
    // The erase can name nothing but o/<id> and t/<id>: its name comes from the one place that makes one, and a query of a version only.
    let text = &all[ERASE];
    let body = &text[text.find("pub fn erase(&self").unwrap()..text.find("pub fn copy_back(&self").unwrap()];
    assert!(body.contains("let name = erasable_name(kind, id).ok_or(NOT_AN_ID)?;"));
    assert!(body.contains("version_id.map(|v| (\"versionId\", v))"));
    assert_eq!(body.matches("let name").count(), 1);
}

#[test]
fn a_delete_under_any_name_is_seen_in_every_folder() {
    for (file, line) in [
        ("ffi/src/engine_facade.rs", "door.send(Call::new(Method::Delete, key))"),
        ("ffi/src/lib.rs", "use gcb_engine::ports::Method::{Delete as D};"),
        ("engine/src/share/links.rs", "use crate::ports::Method::{Get, Delete as Gone};"),
        ("engine/src/share/creator.rs", "self.call(\"x\", Method::Delete, path, None)"),
        ("engine/src/library/reader.rs", "use crate::ports::Method::Delete;"),
        ("engine/src/library/reader.rs", "use crate::ports::Method::*; send(Delete)"),
        ("engine/src/backup/target.rs", "self.call( Method :: Delete , key)"),
        ("engine/src/backup/target.rs", "Method::DELETE"),
        ("engine/src/restore/engine.rs", "send(\"DELETE\", key)"),
        ("engine/src/restore/engine.rs", "send(b\"DELETE \", key)"),
        ("engine/src/setup/caches.rs", "f(\"bytes 0-9/*\"); g(Method::Delete)"),
    ] {
        assert_eq!(delete_lines(&made_up(&[(file, line)])).keys().collect::<Vec<_>>(), vec![file], "{line}");
    }
    // A file of the host's own stores, a marker's name and a comment name no request.
    for fine in ["let _ = self.keep.delete(name);", "fn delete(&self, uri: String) -> Result<(), PortError>;", "<DeleteMarker>", "s.event(\"delete\")", "// Method::Delete", "let deleted = 1;"] {
        assert_eq!(delete_lines(&made_up(&[("engine/src/library/reader.rs", fine)])).len(), 0, "{fine}");
    }
}
