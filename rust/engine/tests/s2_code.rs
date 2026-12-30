//! Kotlin CloudCodeTest: the recovery code round trips, forgives typing, tells a Vault code apart and never prints itself.

mod common;

use gcb_core::json::{self, Value};
use gcb_engine::setup::code::{self, CloudCode, Parsed};
use gcb_engine::testkit::SeqRng;
use std::path::PathBuf;

fn generate(rng: &SeqRng) -> CloudCode {
    CloudCode::generate(rng).unwrap()
}

fn ok(text: &str) -> CloudCode {
    match CloudCode::parse(text) {
        Parsed::Ok(c) => c,
        other => panic!("{other:?}"),
    }
}

#[test]
fn a_code_round_trips_through_its_text_and_forgives_case_dashes_spaces_and_look_alikes() {
    let rng = SeqRng::default();
    let c = generate(&rng);
    assert_eq!(c.groups().len(), 8);
    assert_eq!(c.text().len(), 39);
    assert_eq!(ok(&c.text()).text(), c.text());
    assert_eq!(ok(&c.text().to_lowercase().replace('-', " ")).text(), c.text());
    let typed = c.text().replace('0', "O").replace('1', "I");
    assert_eq!(ok(&typed).text(), c.text());
}

#[test]
fn a_paste_with_returns_is_the_same_code_and_no_letter_is_upper_cased_by_the_language() {
    let c = generate(&SeqRng::default());
    let groups = c.groups();
    let lines = groups.chunks(2).map(|g| g.join("-")).collect::<Vec<_>>().join("\r\n");
    assert_eq!(ok(&lines).text(), c.text());
    assert_eq!(ok(&format!("\r{}\r", c.text())).text(), c.text());
    assert_eq!(*code::normalize(&format!("{}\r\n", c.last_four())), c.last_four());
    assert!(c.matches_last_four(&format!("\r\n{}\r\n", c.last_four().to_lowercase())));
    for ch in ['\u{131}', '\u{17f}', '\u{fb01}', '\u{fb00}', '\u{df}'] {
        assert_eq!(*code::normalize(&ch.to_string()), ch.to_string(), "{ch} stays itself");
        let first = c.text().chars().next().unwrap();
        let typed = c.text().replacen(first, &ch.to_string(), 1);
        assert_eq!(CloudCode::parse(&typed), Parsed::BadCharacter(ch));
    }
    assert_eq!(*code::normalize("a-b o\tl"), "AB01");
    assert_eq!(code::format_partial("abcd efgh\r\nj"), "ABCD-EFGH-J");
    assert_eq!(code::format_partial("\u{131}"), "\u{131}");
    assert_eq!(code::format_partial(&"a".repeat(40)), vec!["AAAA"; 8].join("-"));
}

#[test]
fn a_wiped_code_opens_nothing_and_a_copy_of_it_is_untouched() {
    let mut c = generate(&SeqRng::default());
    let copy = c.copy();
    let text = c.text();
    c.wipe();
    assert_ne!(c.text(), text);
    assert_eq!(c.text(), CloudCode::of_secret(&[0u8; 16]).text());
    assert_eq!(copy.text(), text);
}

#[test]
fn a_mistyped_code_is_a_bad_checksum_and_a_short_one_is_told_its_length() {
    let c = generate(&SeqRng::default());
    let mut chars: Vec<char> = c.text().replace('-', "").chars().collect();
    chars[3] = if chars[3] == 'A' { 'B' } else { 'A' };
    assert_eq!(CloudCode::parse(&chars.into_iter().collect::<String>()), Parsed::BadChecksum);
    assert_eq!(CloudCode::parse("ABCDE"), Parsed::WrongLength(5));
    assert_eq!(CloudCode::parse(&format!("!{}", c.text())), Parsed::BadCharacter('!'));
}

#[test]
fn the_last_four_are_the_confirmation_and_are_checked_forgivingly() {
    let c = generate(&SeqRng::default());
    assert_eq!(c.last_four().len(), 4);
    assert!(c.matches_last_four(&c.last_four().to_lowercase()));
    let lf = c.last_four();
    assert!(c.matches_last_four(&format!(" {}-{}", &lf[..2], &lf[2..])));
    assert!(!c.matches_last_four(&c.groups()[0]) || c.groups()[0] == lf);
    assert!(!c.matches_last_four(""));
}

#[test]
fn two_codes_are_never_the_same_and_the_code_never_prints_itself() {
    let rng = SeqRng::default();
    let a = generate(&rng);
    assert_ne!(a.text(), generate(&rng).text());
    assert_eq!(format!("{a:?}"), "CloudCode(hidden)");
    assert!(!format!("{a:?}").contains(&a.groups()[0]));
    assert_eq!(a.for_speech().len(), 8);
    assert!(a.for_speech()[0].contains(", "));
    assert_eq!(a.for_speech()[0].replace(", ", ""), a.groups()[0]);
}

fn s(v: &Value, key: &str) -> String {
    match v.get(key) {
        Some(Value::Str(x)) => x.clone(),
        other => panic!("{key}: {other:?}"),
    }
}

fn arr<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    match v.get(key) {
        Some(Value::Arr(a)) => a,
        other => panic!("{key}: {other:?}"),
    }
}

/// The shared vectors (`vectors/code`): every port writes these texts and gives these verdicts.
#[test]
fn the_shared_code_vectors_are_written_and_read_as_the_file_says() {
    let path = PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../vectors/code/codes.json");
    let v = json::parse_bytes(&std::fs::read(path).unwrap()).unwrap();
    for c in arr(&v, "codes") {
        let raw = gcb_core::hex_array::<16>(&s(c, "raw")).unwrap();
        assert_eq!(CloudCode::of_secret(&raw).text(), s(c, "text"));
        assert_eq!(ok(&s(c, "text")).text(), s(c, "text"));
        assert_eq!(CloudCode::parse(&s(c, "vault")), Parsed::VaultCode);
    }
    for t in arr(&v, "typed") {
        let raw = gcb_core::hex_array::<16>(&s(t, "raw")).unwrap();
        assert_eq!(ok(&s(t, "text")).text(), CloudCode::of_secret(&raw).text());
    }
    for r in arr(&v, "refused") {
        let want = match s(r, "why").as_str() {
            "checksum" => Parsed::BadChecksum,
            "length" => match r.get("count") {
                Some(Value::Int(n)) => Parsed::WrongLength(*n as u32),
                _ => panic!("count"),
            },
            "character" => Parsed::BadCharacter(s(r, "char").chars().next().unwrap()),
            "vault" => Parsed::VaultCode,
            other => panic!("{other}"),
        };
        assert_eq!(CloudCode::parse(&s(r, "text")), want, "{}", s(r, "text"));
    }
}
