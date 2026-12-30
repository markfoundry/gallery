//! The recovery code's typing rules (CLOUD_BACKUP.md section 2) and the content hash (DEDUP.md sections 3 and 4).

use gcb_core::hash::{ContentHasher, sha256_hex};
use gcb_core::{Error, code};

#[test]
fn a_fresh_code_reads_back_whatever_the_typing() {
    let raw = code::random().unwrap();
    let text = code::format(&raw);
    assert_eq!(text.len(), 39);
    assert_eq!(text.split('-').count(), 8);
    let typed = text.to_lowercase().replace('-', "  \t").replace('0', "o").replace('1', "l");
    assert_eq!(*code::parse(&typed).unwrap(), *raw);
    assert_eq!(*code::parse(&format!("\n{}\r\n", text.replace('-', ""))).unwrap(), *raw);
}

#[test]
fn a_mistyped_code_says_what_is_wrong() {
    let text = code::format(&code::random().unwrap()).replace('-', "");
    assert_eq!(code::parse(&text[..31]), Err(Error::CodeLength(31)));
    assert_eq!(code::parse(&format!("{text}0")), Err(Error::CodeLength(33)));
    assert_eq!(code::parse(&text.replacen(&text[..1], "U", 1)), Err(Error::CodeCharacter('U')));
    // ASCII only: a dotless i is not an I, so not a 1.
    assert_eq!(code::parse(&text.replacen(&text[..1], "\u{131}", 1)), Err(Error::CodeCharacter('\u{131}')));
    // One character changed is caught by the checksum.
    let last = &text[31..];
    let other = if last == "0" { "1" } else { "0" };
    assert_eq!(code::parse(&format!("{}{other}", &text[..31])), Err(Error::CodeChecksum));
}

#[test]
fn the_content_hash_is_of_exactly_the_planned_bytes() {
    assert_eq!(sha256_hex(b"abc"), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
    let data: Vec<u8> = (0..300_000u32).map(|i| (i % 251) as u8).collect();
    let mut h = ContentHasher::new(data.len() as u64);
    for piece in data.chunks(65_521) {
        h.push(piece);
    }
    assert_eq!(h.finish().unwrap(), sha256_hex(&data));
    for n in [data.len() - 1, data.len() + 1] {
        let mut h = ContentHasher::new(data.len() as u64);
        h.push(&data[..n.min(data.len())]);
        if n > data.len() {
            h.push(&[0]);
        }
        assert!(h.finish().is_err(), "{n} bytes for a plan of {}", data.len());
    }
}
