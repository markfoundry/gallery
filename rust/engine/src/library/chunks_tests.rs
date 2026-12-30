//! The window arithmetic on its own, at offsets past 2^31 and 2^32 (Kotlin's 4 GiB `SyntheticOriginal` case, without the
//! object: chunks of it cannot be sealed out of order here).

use super::*;

const STEP: u64 = CHUNK + TAG as u64;

#[test]
fn a_window_asks_for_whole_chunks_from_the_first_chunks_start_to_the_last_chunks_end() {
    let size = 4u64 * 1024 * 1024 * 1024 + 123;
    let length = format::object_length(KIND_ORIGINAL, size).unwrap();
    assert!(length > 1u64 << 32);
    assert_eq!(4097, format::chunk_count(size, CHUNK));
    for first in [0u64, 2047, 2048, 4095, 4096] {
        let last = 4096u64.min(first + u64::from(VIDEO_WINDOW) - 1);
        let (from, to) = window_range(length, first, last);
        assert_eq!(HEAD + first * STEP, from, "window at {first}");
        assert_eq!((HEAD - 1 + (last + 1) * STEP).min(length - 1), to, "window at {first}");
        assert_eq!(0, (from - HEAD) % STEP, "whole chunks only");
    }
    // The last chunk holds what is left: 123 bytes and its tag.
    let (from, to) = window_range(length, 4096, 4096);
    assert_eq!(123 + TAG as u64, to - from + 1);
    assert_eq!(length - 1, to);
}

#[test]
fn each_chunk_of_a_window_is_found_at_its_own_place_in_the_answer() {
    let size = 3 * CHUNK + 11;
    let length = format::object_length(KIND_ORIGINAL, size).unwrap();
    let (from, _) = window_range(length, 1, 3);
    assert_eq!((0, STEP as usize), chunk_in(length, from, 1));
    assert_eq!((STEP as usize, STEP as usize), chunk_in(length, from, 2));
    assert_eq!((2 * STEP as usize, 11 + TAG), chunk_in(length, from, 3), "the short last chunk");
}

#[test]
fn a_range_with_a_numeric_total_says_it_and_nothing_else_does() {
    assert_eq!(Some(100), said_total("bytes 0-99/100"));
    assert_eq!(Some(7), said_total(" BYTES  1-2/7 "));
    assert_eq!(None, said_total("bytes 0-99/*"));
    assert_eq!(None, said_total("bytes0-99/100"));
    assert_eq!(None, said_total("bytes 0-99"));
    assert_eq!(None, said_total(""));
}
