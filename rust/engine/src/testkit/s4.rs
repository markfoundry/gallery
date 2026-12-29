//! Stream S4's own fakes and helpers (only S4 edits this file): entries and segments made as a backup run makes them
//! (Kotlin `LibraryKit`), sealed with `gcb_core` and put in a `MemBucket` (Kotlin `LibraryBucket`), and `MemReads`, the
//! library's bucket reads over a `MemDoor` until S1's client lands.

use gcb_core::index::Entry;
use std::fmt::Write as _;

/// The SHA-256 of `text` as 64 lower-case hex.
pub fn sha(text: &str) -> String {
    gcb_core::hash::sha256_hex(text.as_bytes())
}

/// The id of the file number `n`.
pub fn id(n: u32) -> String {
    sha(&format!("id{n}"))
}

/// A segment's name: 32 lower-case hex, in the order of `n`.
pub fn name(n: u32) -> String {
    format!("{n:032x}")
}

/// The entry of file `n` with Kotlin `LibraryKit.entry`'s defaults; tests change the fields they need.
pub fn entry(n: u32) -> Entry {
    Entry {
        id: id(n),
        name: format!("IMG_{n}.jpg"),
        folder: "DCIM/Camera/".to_owned(),
        mime: "image/jpeg".to_owned(),
        size: 1000 + u64::from(n),
        modified_ms: 1_700_000_000_000 + i64::from(n),
        taken_ms: 1_700_000_000_000 + i64::from(n) * 1000,
        width: 4000,
        height: 3000,
        private_folder: false,
        sha256: Some(sha(&format!("h{n}"))),
        thumbnail: true,
        at_ms: i64::from(n),
        rebuilt: false,
    }
}

fn text(out: &mut String, key: &str, value: &str) {
    let _ = write!(out, "\"{key}\":");
    gcb_core::json::write_string(out, value);
    out.push(',');
}

/// The entry's index line as Kotlin `CloudEntry.toJson` writes it (`h256` only when there is one, `rb` only when true).
pub fn line(e: &Entry) -> String {
    let mut o = String::from("{\"v\":1,");
    text(&mut o, "id", &e.id);
    text(&mut o, "n", &e.name);
    text(&mut o, "d", &e.folder);
    text(&mut o, "m", &e.mime);
    let _ = write!(o, "\"s\":{},\"mod\":{},\"t\":{},\"w\":{},\"h\":{},\"p\":{},", e.size, e.modified_ms, e.taken_ms, e.width, e.height, e.private_folder);
    if let Some(h) = &e.sha256 {
        text(&mut o, "h256", h);
    }
    let _ = write!(o, "\"th\":{},\"at\":{}", e.thumbnail, e.at_ms);
    if e.rebuilt {
        o.push_str(",\"rb\":true");
    }
    o.push('}');
    o
}

/// A segment's plaintext: its first line, then `entries` and any `extra` lines as they are (damaged or not).
pub fn plain(seq: u32, entries: &[Entry], replaces: &[u32], extra: &[&str]) -> Vec<u8> {
    let list = replaces.iter().map(u32::to_string).collect::<Vec<_>>().join(",");
    let mut s = format!("{{\"seg\":1,\"seq\":{seq},\"replaces\":[{list}]}}");
    for e in entries {
        s.push('\n');
        s.push_str(&line(e));
    }
    for l in extra {
        s.push('\n');
        s.push_str(l);
    }
    s.into_bytes()
}
