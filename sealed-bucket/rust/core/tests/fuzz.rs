//! A seeded fuzz loop: real objects of every kind, cut, flipped, grown and spliced, fed to every opener in random pieces.
//! Nothing may panic and nothing changed may open. `GCB_FUZZ_ROUNDS` and `GCB_FUZZ_SEED` widen or replay a run.

mod common;

use common::Rng;
use gcb_core::container::{self, Opener};
use gcb_core::format::{self, KIND_INDEX, KIND_KEY, KIND_ORIGINAL, KIND_SHARE, KIND_THUMB, KIND_USER_DATA, NO_ID};
use gcb_core::share::{self, Manifest, Tier};
use gcb_core::{index, keys};

struct Case {
    kind: u8,
    ikm: Vec<u8>,
    id: [u8; 32],
    sealed: Vec<u8>,
}

fn env(name: &str, default: u64) -> u64 {
    std::env::var(name).ok().and_then(|v| v.parse().ok()).unwrap_or(default)
}

fn cases(r: &mut Rng) -> Vec<Case> {
    let mut fill = |n: usize| (0..n).map(|_| r.next() as u8).collect::<Vec<u8>>();
    let (m, id, code): ([u8; 32], [u8; 32], [u8; 16]) = (fill(32).try_into().unwrap(), fill(32).try_into().unwrap(), fill(16).try_into().unwrap());
    let seg = format::name_id("00112233445566778899aabbccddeeff").unwrap();
    let meta = format!("{{\"v\":1,\"id\":\"{}\",\"n\":\"V.mp4\",\"s\":{}}}", gcb_core::to_hex(&id), (1 << 20) + 7);
    let original = fill((1 << 20) + 7);
    let thumb = fill(70_001);
    let segment = format!("{{\"seg\":1,\"seq\":3}}\n{{\"id\":\"{}\",\"n\":\"x\",\"s\":5}}", "c".repeat(64));
    let s = fill(32);
    let manifest = format!("{{\"sv\":1,\"c\":0,\"e\":0,\"i\":[{{\"id\":\"{}\",\"n\":\"x\",\"s\":5,\"k\":\"{}\"}}]}}", "d".repeat(64), gcb_core::b64::encode(&m));
    vec![
        Case { kind: KIND_ORIGINAL, ikm: m.to_vec(), id, sealed: container::seal(&m, KIND_ORIGINAL, &id, &original, Some(meta.as_bytes())).unwrap() },
        Case { kind: KIND_THUMB, ikm: m.to_vec(), id, sealed: container::seal(&m, KIND_THUMB, &id, &thumb, None).unwrap() },
        Case { kind: KIND_THUMB, ikm: m.to_vec(), id, sealed: container::seal(&m, KIND_THUMB, &id, &[], None).unwrap() },
        Case { kind: KIND_INDEX, ikm: m.to_vec(), id: seg, sealed: container::seal(&m, KIND_INDEX, &seg, segment.as_bytes(), None).unwrap() },
        Case { kind: KIND_KEY, ikm: code.to_vec(), id: NO_ID, sealed: container::seal_key_object(&code, &m).unwrap() },
        Case { kind: KIND_SHARE, ikm: s.clone(), id: seg, sealed: container::seal(&s, KIND_SHARE, &seg, manifest.as_bytes(), None).unwrap() },
        Case { kind: KIND_USER_DATA, ikm: m.to_vec(), id: seg, sealed: container::seal(&m, KIND_USER_DATA, &seg, &fill(70_001), None).unwrap() },
    ]
}

/// One change that a writer never makes: the result always differs from `b`.
fn mutate(r: &mut Rng, b: &[u8]) -> Vec<u8> {
    let mut x = b.to_vec();
    match r.below(6) {
        0 => x.truncate(r.below(b.len())),
        1 => {
            let at = r.below(b.len());
            x[at] ^= 1 << r.below(8);
        }
        2 => x.extend((0..1 + r.below(40)).map(|_| r.next() as u8)),
        3 => {
            let at = r.below(b.len() + 1);
            x.insert(at, r.next() as u8);
        }
        4 => {
            let at = r.below(b.len());
            let n = 1 + r.below((b.len() - at).min(4096));
            x.drain(at..at + n);
        }
        _ => {
            // A chunk-sized stretch moved elsewhere (a swap of whole chunks when the sizes line up).
            let (a, c) = (r.below(b.len()), r.below(b.len()));
            let n = 1 + r.below((b.len() - a.max(c)).min(65_552));
            let piece = x[a..a + n].to_vec();
            x[c..c + n].copy_from_slice(&piece);
            if x == b {
                x.push(0);
            }
        }
    }
    x
}

/// Every way this crate opens `bytes` as the case's kind. Ok(true) when any of them accepted it.
fn opens(r: &mut Rng, c: &Case, bytes: &[u8]) -> bool {
    let mut any = false;
    match c.kind {
        KIND_ORIGINAL => {
            any |= container::open_original(&c.ikm, &c.id, bytes).is_ok();
            if let Ok(meta) = container::open_meta(&c.ikm, &c.id, bytes) {
                let size = match std::str::from_utf8(&meta).map(index::parse_line) {
                    Ok(index::Line::Entry(e)) => e.size,
                    _ => 0,
                };
                // The streaming opener, in random pieces, with the size the block says.
                if let Ok(key) = keys::object_key_of(&c.ikm, KIND_ORIGINAL, &c.id, bytes) {
                    if let Ok(mut o) = Opener::new(&key, KIND_ORIGINAL, &format::header_of(bytes).unwrap(), &c.id, size) {
                        let mut rest = bytes.get(format::data_start(KIND_ORIGINAL) as usize..).unwrap_or_default();
                        let mut out = Vec::new();
                        let mut ok = true;
                        while !rest.is_empty() && ok {
                            let n = (1 + r.below(300_000)).min(rest.len());
                            ok = o.push(&rest[..n], &mut out).is_ok();
                            rest = &rest[n..];
                        }
                        any |= ok && o.finish().is_ok();
                    }
                    // A ranged read of a random stretch: it authenticates only the chunks it reads, so it must not panic, but
                    // it may open a stretch the change did not touch.
                    if size > 0 {
                        let (a, b) = (r.next() % size, r.next() % size);
                        if let Ok(p) = container::plan_range(size, a.min(b), a.max(b)) {
                            if let Some(got) = bytes.get(p.from() as usize..=p.to_inclusive() as usize) {
                                if let Ok(h) = format::header_of(bytes) {
                                    let _ = container::decrypt_range(&key, &h, &c.id, &p, got);
                                }
                            }
                        }
                    }
                }
            }
        }
        KIND_KEY => {
            any |= container::open_key_object(c.ikm.as_slice().try_into().unwrap(), bytes).is_ok();
            any |= container::open_small(&c.ikm, KIND_KEY, &c.id, bytes).is_ok();
        }
        KIND_SHARE => {
            let s: [u8; 32] = c.ikm.as_slice().try_into().unwrap();
            if let Ok(plain) = share::open_manifest(&s, "00112233445566778899aabbccddeeff", bytes) {
                any = true;
                let _ = Manifest::read(&plain, Tier::Service);
            }
        }
        kind => {
            if let Ok(plain) = container::open_small(&c.ikm, kind, &c.id, bytes) {
                any = true;
                let _ = index::parse_segment(&plain);
            }
        }
    }
    any
}

#[test]
fn changed_objects_never_panic_and_never_open() {
    let seed = env("GCB_FUZZ_SEED", 0x6763_6231);
    let rounds = env("GCB_FUZZ_ROUNDS", 300);
    let mut r = Rng::new(seed);
    let all = cases(&mut r);
    for c in &all {
        assert!(opens(&mut r, c, &c.sealed), "kind {}: the unchanged object must open", c.kind);
    }
    let mut tried = 0;
    for round in 0..rounds {
        for c in &all {
            let x = mutate(&mut r, &c.sealed);
            assert!(!opens(&mut r, c, &x), "seed {seed} round {round} kind {}: a changed object opened", c.kind);
            // The same bytes read as every other kind (a kind or exponent never taken from the object).
            for other in &all {
                if other.kind != c.kind {
                    let _ = opens(&mut r, other, &x);
                }
            }
            tried += 1;
        }
    }
    // Garbage of every length up to a few chunks, from every opener.
    for _ in 0..rounds {
        let n = r.below(3 * 65_552 + 2100);
        let junk: Vec<u8> = (0..n).map(|_| r.next() as u8).collect();
        for c in &all {
            assert!(!opens(&mut r, c, &junk));
        }
    }
    assert!(tried >= rounds as usize * all.len());
}
