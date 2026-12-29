//! What the test files share: the fixture folder made by the app's Kotlin tests, and random material made at runtime.
#![allow(dead_code)]

use gcb_core::json::{self, Value};
use std::path::PathBuf;

fn repo() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../..")
}

/// The shared `vectors/` folder: `GCB_VECTORS`, else the repository's own when it has one.
pub fn vectors() -> Option<PathBuf> {
    std::env::var_os("GCB_VECTORS").map(PathBuf::from).or_else(|| Some(repo().join("vectors")).filter(|d| d.is_dir()))
}

/// The folder of one fixture set (`repo` or `share`, made by WebFixturesTest and WebShareFixturesTest): in `vectors/`, else
/// where the app kept them before (`web/test/fixtures`). A missing set fails the test: a skipped known answer proves nothing.
fn set(name: &str) -> PathBuf {
    let old = repo().join("web/test/fixtures");
    let dir = match vectors() {
        Some(v) => v.join(name),
        None if name == "share" => old.join("share"),
        None => old,
    };
    assert!(dir.join("expected.json").is_file(), "no fixtures at {} (set GCB_VECTORS)", dir.display());
    dir
}

/// A fixture file: `share/...` from the share set, anything else from the repository set.
pub fn read(rel: &str) -> Vec<u8> {
    let path = match rel.strip_prefix("share/") {
        Some(rest) => set("share").join(rest),
        None => set("repo").join(rel),
    };
    std::fs::read(&path).unwrap_or_else(|_| panic!("fixture {rel}"))
}

pub fn expected(rel: &str) -> Value {
    json::parse_bytes(&read(rel)).expect("strict JSON")
}

pub fn s<'a>(v: &'a Value, path: &[&str]) -> &'a str {
    match path.iter().fold(v, |v, k| v.get(k).unwrap_or_else(|| panic!("no {k}"))) {
        Value::Str(x) => x,
        other => panic!("not a string: {other:?}"),
    }
}

pub fn int(v: &Value, path: &[&str]) -> i64 {
    match path.iter().fold(v, |v, k| v.get(k).unwrap_or_else(|| panic!("no {k}"))) {
        Value::Int(x) => *x,
        other => panic!("not an integer: {other:?}"),
    }
}

pub fn random<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    gcb_core::random(&mut b).unwrap();
    b
}

pub fn bytes(n: usize) -> Vec<u8> {
    let mut b = vec![0u8; n];
    gcb_core::random(&mut b).unwrap();
    b
}

/// A small, seeded generator, so a failing case can be run again from its seed.
pub struct Rng(u64);

impl Rng {
    pub fn new(seed: u64) -> Self {
        Rng(seed ^ 0x9E37_79B9_7F4A_7C15)
    }

    pub fn next(&mut self) -> u64 {
        // splitmix64
        self.0 = self.0.wrapping_add(0x9E37_79B9_7F4A_7C15);
        let mut z = self.0;
        z = (z ^ (z >> 30)).wrapping_mul(0xBF58_476D_1CE4_E5B9);
        z = (z ^ (z >> 27)).wrapping_mul(0x94D0_49BB_1331_11EB);
        z ^ (z >> 31)
    }

    pub fn below(&mut self, n: usize) -> usize {
        (self.next() % n.max(1) as u64) as usize
    }
}
