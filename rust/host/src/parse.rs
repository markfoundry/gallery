//! `{"op":"parse","in":path,"out":path}`: the format's text readers over a batch, for the parsers differential (cloudcore-oracle tests,
//! package `oracle.parsers`). Each input line is `<what>\t<base64url of the input bytes>[\t<arg>...]`; each output line is that case's
//! verdict in the differential's canonical text (strings as base64url of their UTF-8). Read-only: no key is made, nothing is sealed.

use gcb_core::index::{self, Entry, Line};
use gcb_core::share::{self, Link, Manifest, Tier};
use gcb_core::{b64, container, format, hash, json};

fn t(s: &str) -> String {
    b64::encode(s.as_bytes())
}

fn or_dash(s: Option<&str>) -> String {
    s.map_or_else(|| "-".into(), t)
}

fn entry(e: &Entry) -> String {
    format!(
        "E {} {} {} {} {} {} {} {} {} {} {} {} {} {}",
        e.id,
        t(&e.name),
        t(&e.folder),
        t(&e.mime),
        e.size,
        e.modified_ms,
        e.taken_ms,
        e.width,
        e.height,
        u8::from(e.private_folder),
        or_dash(e.sha256.as_deref()),
        u8::from(e.thumbnail),
        e.at_ms,
        u8::from(e.rebuilt)
    )
}

fn line(text: &str) -> String {
    match index::parse_line(text) {
        Line::Entry(e) => entry(&e),
        Line::Newer => "N".into(),
        Line::Damaged => "D".into(),
    }
}

fn segment(bytes: &[u8]) -> String {
    match index::parse_segment(bytes) {
        Ok(s) => {
            let all: Vec<String> = s.entries.iter().map(entry).collect();
            let r: Vec<String> = s.replaces.iter().map(u32::to_string).collect();
            let r = if r.is_empty() { "-".into() } else { r.join(",") };
            format!("S {} {r} {} {} {}", s.seq, s.damaged, all.len(), hash::sha256_hex(all.join("\n").as_bytes()))
        }
        Err(_) => "U".into(),
    }
}

fn manifest(bytes: &[u8], tier: Tier) -> String {
    match Manifest::read(bytes, tier) {
        Ok(m) => {
            let items: Vec<String> = m
                .items
                .iter()
                .map(|i| {
                    let urls = i.urls.as_ref();
                    format!(
                        "I {} {} {} {} {} {} {} {} {} {} {}",
                        i.id,
                        t(&i.name),
                        t(&i.mime),
                        i.size,
                        i.width,
                        i.height,
                        i.taken_ms,
                        b64::encode(&i.original[..]),
                        i.thumb.as_ref().map_or_else(|| "-".into(), |k| b64::encode(&k[..])),
                        or_dash(urls.map(|u| u.original.as_str())),
                        or_dash(urls.and_then(|u| u.thumb.as_deref()))
                    )
                })
                .collect();
            format!("M {} {} {} {} {}", m.created_ms, m.end_ms, or_dash(m.title.as_deref()), items.len(), hash::sha256_hex(items.join("\n").as_bytes()))
        }
        Err(gcb_core::Error::Newer) => "N".into(),
        Err(_) => "D".into(),
    }
}

fn link(text: &str) -> String {
    match Link::parse_fragment(text) {
        Ok(l) => format!("L {} {} {} {}", l.tier as u8, b64::encode(l.s()), l.share_id, or_dash(l.manifest_url.as_deref())),
        Err(_) => "X".into(),
    }
}

fn flag(b: bool) -> String {
    if b { "T" } else { "F" }.into()
}

fn num(args: &[&str], i: usize) -> Option<u64> {
    args.get(i)?.parse().ok()
}

/// One case. A text reader given bytes that are not UTF-8 answers `!` (the differential sends only text there).
fn case(what: &str, input: &[u8], args: &[&str]) -> String {
    let text = std::str::from_utf8(input);
    match (what, text) {
        ("json", _) => flag(json::parse_bytes(input).is_ok()),
        ("segment", _) => segment(input),
        ("manifest", _) => manifest(input, if args.first() == Some(&"1") { Tier::Presigned } else { Tier::Service }),
        ("header", _) => match args.first().and_then(|k| k.parse::<u8>().ok()) {
            Some(kind) => format::parse_header(input, kind).map_or_else(|_| "X".into(), |salt| format!("H {}", b64::encode(&salt))),
            None => "?".into(),
        },
        (_, Err(_)) => "!".into(),
        ("line", Ok(s)) => line(s),
        ("link", Ok(s)) => link(s),
        ("url", Ok(s)) => flag(share::is_object_url(s, args.first().copied().unwrap_or_default())),
        ("range", Ok(s)) => match (num(args, 0), num(args, 1), num(args, 2)) {
            (Some(a), Some(b), Some(n)) => flag(container::content_range_is(s, a, b, n)),
            _ => "?".into(),
        },
        // `<count>\t<total>`, the total `-` when it is not known.
        ("starts", Ok(s)) => match (num(args, 0), args.get(1).copied()) {
            (Some(count), Some("-")) => flag(container::content_range_starts(Some(s), count, None)),
            (Some(count), Some(_)) => num(args, 1).map_or_else(|| "?".into(), |t| flag(container::content_range_starts(Some(s), count, Some(t)))),
            _ => "?".into(),
        },
        _ => "?".into(),
    }
}

pub fn run(v: &json::Value) -> Result<String, String> {
    let path = |k: &str| match v.get(k) {
        Some(json::Value::Str(p)) => Ok(p.clone()),
        _ => Err(format!("missing string {k}")),
    };
    let input = std::fs::read_to_string(path("in")?).map_err(|_| "cannot read the input")?;
    let mut out = Vec::new();
    for l in input.split('\n').filter(|l| !l.is_empty()) {
        let parts: Vec<&str> = l.split('\t').collect();
        let answer = match (parts.first(), parts.get(1).map(|p| b64::decode(p))) {
            (Some(what), Some(Ok(bytes))) => case(what, &bytes, parts.get(2..).unwrap_or_default()),
            _ => "?".into(),
        };
        out.push(answer);
    }
    std::fs::write(path("out")?, out.join("\n")).map_err(|_| "cannot write the output")?;
    Ok(format!("{{\"ok\":true,\"cases\":{}}}", out.len()))
}
