//! The two objects and the chunk calls as a host drives them: the bridge mistakes plan section 1.1 names (argument order, kind
//! and id lengths, the last flag, the promised length, Long against u64) and the ends of a stream.

use gcb_core::format::{chunk_size, object_length};
use gcb_core::keys::CloudKeys;
use gcb_ffi::*;

fn random(n: usize) -> Vec<u8> {
    let mut b = vec![0u8; n];
    gcb_core::random(&mut b).unwrap();
    b
}

fn refused<T: core::fmt::Debug>(r: Result<T, FfiError>) -> bool {
    matches!(r, Err(FfiError::Refused { .. }))
}

fn meta(id: &[u8], size: usize) -> Vec<u8> {
    format!("{{\"id\":\"{}\",\"n\":\"a.mp4\",\"s\":{size}}}", gcb_core::to_hex(id)).into_bytes()
}

/// `plain` pushed in pieces of 1 byte to 1 MiB, the pieces' outputs and the finish joined.
fn stream(sealer: &Sealer, plain: &[u8], seed: u64) -> Vec<u8> {
    let (mut out, mut at, mut x) = (Vec::new(), 0, seed);
    while at < plain.len() {
        x = x.wrapping_mul(6_364_136_223_846_793_005).wrapping_add(1_442_695_040_888_963_407);
        let n = ((x >> 33) as usize % MAX_PUSH + 1).min(plain.len() - at);
        out.extend(sealer.push(plain[at..at + n].to_vec()).unwrap());
        at += n;
    }
    out.extend(sealer.finish().unwrap());
    out
}

#[test]
fn a_streamed_seal_of_every_edge_length_opens_as_the_object_it_promised() {
    let (m, id) = (random(32), random(32));
    let keys = Keys::new(m.clone()).unwrap();
    let c = chunk_size(1).unwrap() as usize;
    for (seed, size) in [0, 1, c - 1, c, c + 1, 3 * c + 7].into_iter().enumerate() {
        let plain = random(size);
        let sl = keys.sealer(1, id.clone(), Some(meta(&id, size)), Some(size as i64)).unwrap();
        let sealed = stream(&sl, &plain, seed as u64);
        assert_eq!(sealed.len() as u64, object_length(1, size as u64).unwrap(), "{size}");
        assert_eq!(sl.plain_bytes().unwrap(), size as i64);
        assert!(open_object(m.clone(), 1, id.clone(), sealed).unwrap() == plain, "{size}");
    }
    let c = chunk_size(2).unwrap() as usize;
    for size in [0, c - 1, c, c + 1, 3 * c + 7] {
        let plain = random(size);
        let sealed = stream(&Sealer::new(m.clone(), 2, id.clone(), None, None).unwrap(), &plain, size as u64);
        assert_eq!(keys.open(2, id.clone(), sealed).unwrap(), plain, "{size}");
    }
}

#[test]
fn a_full_chunk_is_held_until_more_follows_so_rust_alone_sets_the_last_flag() {
    let (m, id) = (random(32), random(32));
    let c = chunk_size(1).unwrap() as usize;
    let sl = Sealer::new(m.clone(), 1, id.clone(), Some(meta(&id, c + 1)), Some(c as i64 + 1)).unwrap();
    assert_eq!(sl.push(random(c)).unwrap().len(), 24 + 2064, "the header and the block only");
    assert_eq!(sl.push(random(1)).unwrap().len(), c + 16, "the first chunk, not the last");
    assert_eq!(sl.finish().unwrap().len(), 1 + 16);
}

#[test]
fn a_push_over_1_mib_is_refused_and_ends_the_sealer() {
    let (m, id) = (random(32), random(32));
    let sl = Sealer::new(m.clone(), 1, id.clone(), Some(meta(&id, 0)), None).unwrap();
    assert!(sl.push(vec![0; MAX_PUSH]).is_ok());
    assert!(refused(sl.push(vec![0; MAX_PUSH + 1])));
    assert!(refused(sl.push(vec![0; 1])), "a refused push ends the stream");
    assert!(refused(sl.finish()), "a refused stream is never sealed short");
}

#[test]
fn finish_refuses_another_length_than_promised_and_nothing_works_after_it() {
    let (m, id) = (random(32), random(32));
    let sl = Sealer::new(m.clone(), 2, id.clone(), None, Some(10)).unwrap();
    sl.push(vec![1; 9]).unwrap();
    assert!(refused(sl.finish()));
    assert!(refused(sl.finish()));
    let done = Sealer::new(m.clone(), 2, id.clone(), None, Some(3)).unwrap();
    done.push(vec![1; 3]).unwrap();
    done.finish().unwrap();
    assert!(refused(done.finish()));
    assert!(refused(done.push(vec![1])));
    assert!(refused(Sealer::new(m.clone(), 2, id.clone(), None, Some(-1))));
    assert!(refused(Sealer::new(m.clone(), 2, id.clone(), Some(b"{}".to_vec()), None)), "a block is for originals only");
    assert!(refused(Sealer::new(m, 1, id, None, None)), "every original has a block");
}

#[test]
fn two_seals_of_the_same_content_never_share_a_salt() {
    let (m, id) = (random(32), random(32));
    let a = seal_object(m.clone(), 2, id.clone(), vec![7; 100], None).unwrap();
    let b = Keys::new(m).unwrap().seal(2, id, vec![7; 100]).unwrap();
    assert_ne!(a[8..24], b[8..24]);
}

#[test]
fn ids_tags_and_stamps_hash_the_bytes_and_the_bits_the_host_gives() {
    let m = random(32);
    let keys = Keys::new(m.clone()).unwrap();
    let core = CloudKeys::new(&m.clone().try_into().unwrap());
    // Kotlin's UTF-8 of "a\uD800b" is "a?b": the bytes cross, so the id is the one Kotlin made.
    assert_eq!(keys.id(b"a?b".to_vec(), 5, 6).unwrap(), core.id("a?b", 5, 6).unwrap());
    // A Long is read as its 64 bits: -1 is u64::MAX, as Kotlin's u64() writes it, and a time before 1970 stays negative.
    assert_eq!(keys.id(b"k".to_vec(), -1, -5).unwrap(), core.id("k", u64::MAX, -5).unwrap());
    assert_ne!(keys.id(b"k".to_vec(), 5, 6).unwrap(), keys.id(b"k".to_vec(), 6, 5).unwrap(), "size and time are not interchangeable");
    let id: [u8; 32] = random(32).try_into().unwrap();
    assert_eq!(keys.tag(id.to_vec(), -1, 7).unwrap(), core.tag(&id, u64::MAX, 7));
    assert_ne!(keys.tag(id.to_vec(), 1, 7).unwrap(), keys.tag(id.to_vec(), 7, 1).unwrap());
    assert_eq!(keys.stamp("cloud:h/b/Ph\u{f6}tos".as_bytes().to_vec()).unwrap(), core.stamp("cloud:h/b/Ph\u{f6}tos"));
    assert_eq!((keys.journal_key().unwrap(), keys.shares_key().unwrap()), (core.journal_key().to_vec(), core.shares_key().to_vec()));
    assert!(refused(keys.id(vec![b'k'; 65_536], 0, 0)), "a source key over 65,535 bytes");
    assert!(keys.id(vec![b'k'; 65_535], 0, 0).is_ok());
    assert!(refused(keys.tag(vec![0; 31], 0, 0)));
    assert!(refused(Keys::new(vec![0; 31])));
}

#[test]
fn wiped_keys_refuse_every_call() {
    let (m, id) = (random(32), random(32));
    let keys = Keys::new(m).unwrap();
    let sealed = keys.seal(2, id.clone(), vec![1; 10]).unwrap();
    keys.wipe();
    assert!(refused(keys.id(b"k".to_vec(), 1, 1)));
    assert!(refused(keys.tag(id.clone(), 1, 1)));
    assert!(refused(keys.stamp(b"t".to_vec())));
    assert!(refused(keys.journal_key()));
    assert!(refused(keys.open(2, id.clone(), sealed.clone())));
    assert!(refused(keys.object_key(2, id.clone(), sealed[..24].to_vec())));
    assert!(refused(keys.sealer(2, id, None, None)));
}

#[test]
fn a_chunk_is_opened_only_at_its_own_place_with_the_flag_its_length_implies() {
    let (m, id) = (random(32), random(32));
    let keys = Keys::new(m).unwrap();
    let c = chunk_size(2).unwrap() as usize;
    let plain = random(c + 5);
    let sealed = keys.seal(2, id.clone(), plain.clone()).unwrap();
    let (header, first, last) = (sealed[..24].to_vec(), sealed[24..24 + c + 16].to_vec(), sealed[24 + c + 16..].to_vec());
    let size = plain.len() as i64;
    let open = |p: i64, i: i64, b: &[u8]| keys.open_chunk(2, id.clone(), header.clone(), p, i, b.to_vec());
    assert_eq!(open(size, 0, &first).unwrap(), plain[..c]);
    assert_eq!(open(size, 1, &last).unwrap(), plain[c..]);
    assert_eq!(open(size, 1, &first), Err(FfiError::Damaged { why: "a chunk of another length".into() }));
    assert_eq!(open(size, 0, &first[..c + 15]), Err(FfiError::Damaged { why: "a chunk of another length".into() }));
    // Chunk 0's bytes said to be chunk 1 of a longer object (so not its last): the counter differs and the tag fails.
    assert_eq!(open(2 * c as i64 + 5, 1, &first), Err(FfiError::Tag));
    // The last chunk said to be the first of a one-chunk object: its length fits, the counter and flag do not.
    assert_eq!(open(5, 0, &last), Err(FfiError::Tag));
    assert!(refused(open(size, 2, &last)), "no third chunk");
    assert!(refused(open(size, -1, &last)));
    assert!(refused(open(-1, 0, &first)));
    assert!(matches!(keys.open_chunk(3, id.clone(), header.clone(), size, 0, first.clone()), Err(FfiError::Damaged { .. })), "another kind");
    let mut other = id.clone();
    other[0] ^= 1;
    assert_eq!(keys.open_chunk(2, other, header, size, 0, first), Err(FfiError::Tag), "another id");
}

#[test]
fn whole_object_calls_on_keys_refuse_an_original_and_a_range_is_at_most_8_mib() {
    let (m, id) = (random(32), random(32));
    let keys = Keys::new(m).unwrap();
    assert!(refused(keys.seal(1, id.clone(), vec![1; 3])));
    assert!(refused(keys.open(1, id, vec![0; 3000])));
    let size = 100 << 20;
    assert!(plan_range(size, 5, 5 + (8 << 20) - 1).is_ok());
    assert!(refused(plan_range(size, 5, 5 + (8 << 20))));
    assert!(refused(plan_range(size, -1, 5)));
    assert!(refused(plan_range(size, 5, size)));
    let p = plan_range(size, (1 << 20) + 3, (1 << 20) + 4).unwrap();
    assert_eq!((p.from, p.to_inclusive), (24 + 2064 + (1 << 20) + 16, 24 + 2064 + 2 * ((1 << 20) + 16) - 1));
}

#[test]
fn no_random_bytes_is_its_own_verdict_and_never_a_callers_mistake() {
    assert_eq!(FfiError::from(gcb_core::Error::NoRandom), FfiError::NoRandom);
    assert_eq!(FfiError::from(gcb_core::Error::Tag), FfiError::Tag);
    assert!(matches!(FfiError::from(gcb_core::Error::CodeChecksum), FfiError::Refused { .. }));
}
