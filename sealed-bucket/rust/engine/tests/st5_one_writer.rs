//! Who may write a deletion (spec/CLOUD_DELETE.md section 12.2; Kotlin `OneWriterOfDeletionsTest` and the app's
//! `DeleteFromCloudEntryPointsTest`): one file puts a tombstone in the journal and stores it, one file makes the writer and
//! its queue, and nothing that ships calls the way to the writer yet. This reads the sources of the engine and of the ffi
//! crate, comments left out, and fails for a call from anywhere else. A rule that matches nothing in the file it allows
//! fails too, so a rename cannot empty it. `tests/st2_one_eraser.rs` holds the other half: who may erase, who may name the
//! writer, and that the writer's one file is `engine/src/removals/writer.rs`.

use std::collections::{BTreeMap, BTreeSet};
use std::fs;
use std::path::Path;

type Sources = BTreeMap<String, String>;

/// `src` without its `//` comments (a `//` inside a string stays: none of the calls looked for is in one).
fn code(src: &str) -> String {
    src.lines().map(|l| if let Some(at) = l.find("//") { if l[..at].contains('"') { l } else { &l[..at] } } else { l }).collect::<Vec<_>>().join("\n")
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

/// Every source file that ships, the fakes included (a host's debug build may hold them).
fn sources() -> Sources {
    let engine = Path::new(env!("CARGO_MANIFEST_DIR"));
    let mut out = BTreeMap::new();
    read(&engine.join("src"), "engine/src", &mut out);
    read(&engine.join("../ffi/src"), "ffi/src", &mut out);
    out
}

fn squeezed(text: &str) -> String {
    text.chars().filter(|c| !c.is_whitespace()).collect()
}

/// A call of `name` in any form: `x.name(`, or by a path (`Type::name`, handed on as a function too).
fn calls(text: &str, name: &str) -> bool {
    let text = squeezed(text);
    let path = format!("::{name}");
    text.contains(&format!(".{name}(")) || text.match_indices(&path).any(|(at, _)| !text[at + path.len()..].chars().next().is_some_and(|c| c.is_alphanumeric() || c == '_' || c == ':'))
}

const WRITER: &str = "engine/src/removals/writer.rs";
const FILES: &str = "engine/src/removals/files.rs";
const JOURNAL: &str = "engine/src/backup/journal.rs";
const RUN: &str = "engine/src/backup/engine.rs";
const FFI_PORTS: &str = "ffi/src/engine_ports.rs";
const FACADE: &str = "ffi/src/engine_facade.rs";

const LEDGER: &[&str] = &["engine/src/ports.rs", "engine/src/testkit/s3.rs"];

/// What may be called, the files that declare it (a declaring file is not its caller, for that call only), the only files
/// that may call it, and why.
fn rules() -> Vec<(&'static str, &'static [&'static str], Vec<&'static str>, &'static str)> {
    vec![
        ("bury", &[JOURNAL], vec![WRITER], "only the writer puts a tombstone in the journal"),
        ("flush_removal", &[JOURNAL], vec![WRITER], "only the writer stores a tombstone"),
        // The ffi's ledger port passes on the engine's own calls and decides nothing itself.
        ("mark_removed", LEDGER, vec![WRITER, RUN, FFI_PORTS], "a ledger row is called deleted by the writer, or by a run that read it in the list"),
        ("unremove", LEDGER, vec![WRITER, RUN, FFI_PORTS], "a ledger row is called live again by the writer, or by a run that read it in the list"),
    ]
}

fn callers(all: &Sources, name: &str, declared_in: &[&str]) -> BTreeSet<String> {
    all.iter().filter(|(file, text)| !declared_in.contains(&file.as_str()) && calls(text, name)).map(|(file, _)| file.clone()).collect()
}

#[test]
fn every_deletion_goes_through_the_one_writer() {
    let all = sources();
    for must in [WRITER, FILES, JOURNAL, RUN, FACADE, FFI_PORTS, "engine/src/repository.rs", "engine/src/testkit/s3.rs", "engine/src/purge/types.rs"] {
        assert!(all.contains_key(must), "{must} is not read");
    }
    for (call, declared, allowed, why) in rules() {
        let used = callers(&all, call, declared);
        let allowed: BTreeSet<String> = allowed.into_iter().map(str::to_owned).collect();
        assert_eq!(used.difference(&allowed).collect::<Vec<_>>(), Vec::<&String>::new(), "{why} ({call})");
        assert_eq!(used, allowed, "a rule that matches nothing any more: {call}");
    }
    assert!(all[JOURNAL].contains("pub fn bury(&self, t: &Tombstone)") && all[JOURNAL].contains("pub fn flush_removal(&self, put_backs: &[CloudEntry])"));
}

#[test]
fn the_writer_and_its_queue_are_made_in_one_place_each() {
    let all = sources();
    let making = |what: &str| all.iter().filter(|(_, text)| squeezed(text).contains(what)).map(|(f, _)| f.as_str()).collect::<Vec<_>>();
    // The writer: by the repository's one way to it, in the writer's own file.
    assert_eq!(making("Removals::new("), [WRITER]);
    assert_eq!(making("RemovalsParts{"), [WRITER], "and nothing else fills in its parts");
    // The queue: there, and by the read-only `waiting` beside the queue itself. Both stamp it for this key and place.
    assert_eq!(making("RemovalQueue::new("), [FILES, WRITER]);
    for file in [FILES, WRITER] {
        let text = squeezed(&all[file]);
        let at = text.find("RemovalQueue::new(").unwrap();
        let call: String = text[at..].chars().take(140).collect();
        assert!(call.contains("&files::removal_queue(&") && call.contains(",&stamp)"), "{file}: {call}");
    }
    assert_eq!(making("RemovalState::new("), [WRITER]);
    // The purge the repository's writer runs is the purge module's own, asked for in the writer's file and nowhere else.
    assert_eq!(making("purge::step()"), [WRITER]);
}

#[test]
fn no_host_can_reach_the_writer() {
    let all = sources();
    // Nothing that ships calls the entry point: it is declared, and waits for the screens and for the ffi's export.
    assert_eq!(callers(&all, "removals", &[]), BTreeSet::new(), "a call of Repository::removals");
    assert!(all[WRITER].contains("pub fn removals(&self, ledger: Arc<dyn Ledger>, settled: Arc<dyn RemovalSettled>, cancel: Arc<Cancel>) -> Result<Removals, CloudWhy>"));
    // The ffi crate names nothing of the writer: no type of it crosses to a host.
    for (file, text) in all.iter().filter(|(f, _)| f.starts_with("ffi/src/")) {
        for name in ["Removals", "RemovalMode", "RemovalQueue", "RemovalState", "RemovalSettled", "RemovalsParts", "PurgeStep", "removals", "bury", "flush_removal"] {
            let named = text.match_indices(name).any(|(at, _)| !text[..at].chars().next_back().is_some_and(|c| c.is_alphanumeric() || c == '_') && !text[at + name.len()..].chars().next().is_some_and(|c| c.is_alphanumeric() || c == '_'));
            assert!(!named, "{file} names {name}");
        }
    }
    // The fakes ship in a host's debug build: none of them names the writer or its files.
    for (file, text) in all.iter().filter(|(f, _)| f.starts_with("engine/src/testkit/")) {
        for name in ["Removals", "RemovalMode", "RemovalQueue", "RemovalState", "removals", "bury", "flush_removal"] {
            assert!(!text.contains(name), "{file} names {name}");
        }
    }
    // And the writer adds no switch: nothing of it reads a flag or a setting.
    for file in [WRITER, FILES, "engine/src/removals/rules.rs", "engine/src/removals/mod.rs"] {
        for word in ["cfg!(", "#[cfg(", "env::var", "feature"] {
            assert!(!all[file].contains(word), "{file}: {word}");
        }
    }
}

#[test]
fn every_form_of_a_writers_call_is_caught() {
    for call in ["index.bury(&t)", "self.index\n    .bury (&t)", "CloudIndex::bury(&index, &t)", "let f = CloudIndex::bury; f(&index, &t)", "ts.iter().for_each(|t| (CloudIndex::bury)(&index, t))"] {
        assert!(calls(&code(call), "bury"), "{call}");
    }
    for fine in ["// index.bury(&t)", "let buried = 1;", "fn bury(&self) {}", "index.bury_all()", "x.unbury(t)", "journal::bury::Kind"] {
        assert!(!calls(&code(fine), "bury"), "{fine}");
    }
    assert!(calls("repo.removals(ledger, settled, cancel)", "removals") && calls("Repository::removals(&repo, l, s, c)", "removals"));
    assert!(!calls("pub mod removals;", "removals") && !calls("use super::removals::files::Waiting;", "removals") && !calls("fn removals(&self) {}", "removals"));
}
