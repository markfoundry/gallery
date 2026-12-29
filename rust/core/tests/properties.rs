//! Properties of the parsers: no input makes one panic, and what a writer makes reads back the same.

use gcb_core::format::{self, KIND_INDEX, KIND_KEY, KIND_ORIGINAL, KIND_SHARE, KIND_THUMB};
use gcb_core::share::{Link, Manifest, Tier};
use gcb_core::{b64, code, container, from_hex, index, json, sigv4, to_hex};
use proptest::prelude::*;

/// Text made mostly of the characters these parsers care about, so the interesting branches are reached.
fn jsonish() -> impl Strategy<Value = String> {
    proptest::collection::vec(
        prop_oneof![
            Just("{".to_string()),
            Just("}".to_string()),
            Just("[".to_string()),
            Just("]".to_string()),
            Just("\"".to_string()),
            Just(":".to_string()),
            Just(",".to_string()),
            Just("\\u".to_string()),
            Just("\\".to_string()),
            Just("-0".to_string()),
            Just("1e9".to_string()),
            Just("null".to_string()),
            "[a-z0-9 .\\t\\n]{0,4}",
            any::<char>().prop_map(String::from),
        ],
        0..40,
    )
    .prop_map(|v| v.concat())
}

proptest! {
    #![proptest_config(ProptestConfig { cases: 2000, ..ProptestConfig::default() })]

    #[test]
    fn json_never_panics_and_reads_what_it_writes(t in jsonish(), raw in proptest::collection::vec(any::<u8>(), 0..64), s in any::<String>()) {
        let _ = json::parse(&t);
        let _ = json::parse_bytes(&raw);
        let mut out = String::new();
        json::write_string(&mut out, &s);
        prop_assert_eq!(json::parse(&out), Ok(json::Value::Str(s)));
    }

    #[test]
    fn base64url_has_one_text_per_value(bytes in proptest::collection::vec(any::<u8>(), 0..70), t in "[A-Za-z0-9_=+/-]{0,12}") {
        prop_assert_eq!(b64::decode(&b64::encode(&bytes)), Ok(bytes));
        if let Ok(b) = b64::decode(&t) {
            prop_assert_eq!(b64::encode(&b), t);
        }
    }

    #[test]
    fn hex_round_trips_and_refuses_upper_case(bytes in proptest::collection::vec(any::<u8>(), 0..40), t in "[0-9a-fA-F]{0,9}") {
        prop_assert_eq!(from_hex(&to_hex(&bytes)), Ok(bytes));
        if let Ok(b) = from_hex(&t) {
            prop_assert_eq!(to_hex(&b), t);
        }
    }

    #[test]
    fn a_recovery_code_reads_back_and_typing_never_panics(secret in any::<[u8; 16]>(), t in "[0-9A-Za-z\u{131}\u{130} -]{0,40}") {
        prop_assert_eq!(code::parse(&code::format(&secret)).map(|s| *s), Ok(secret));
        let _ = code::parse(&t);
    }

    #[test]
    fn lengths_and_their_inverse_agree(kind in prop_oneof![Just(KIND_THUMB), Just(KIND_INDEX), Just(KIND_KEY), Just(KIND_SHARE)], plain in 0u64..1 << 40, length in any::<u64>()) {
        let l = format::object_length(kind, plain).unwrap();
        prop_assert_eq!(format::plain_length(kind, l), Ok(plain));
        if let Ok(p) = format::plain_length(kind, length) {
            prop_assert_eq!(format::object_length(kind, p), Ok(length));
        }
        let _ = format::object_length(kind, length);
        let _ = format::chunk_start(KIND_ORIGINAL, length);
        let _ = container::plan_range(length, length / 3, length / 2);
    }

    #[test]
    fn a_range_plan_covers_the_bytes_asked(size in 1u64..1 << 34, a in any::<u64>(), b in any::<u64>()) {
        let (a, b) = (a % size, b % size);
        let (a, b) = (a.min(b), a.max(b));
        let p = container::plan_range(size, a, b).unwrap();
        let start = format::data_start(KIND_ORIGINAL);
        prop_assert!(p.from() <= start + a + 16 * (a >> 20));
        prop_assert!(p.to_inclusive() >= start + b + 16 * (b >> 20));
        prop_assert!(p.to_inclusive() < format::object_length(KIND_ORIGINAL, size).unwrap());
        prop_assert!(container::plan_range(size, a, size).is_err());
    }

    #[test]
    fn content_range_reads_its_own_spelling_and_never_panics(from in any::<u64>(), to in any::<u64>(), total in any::<u64>(), t in "[bytesBYTES 0-9/*\t-]{0,24}") {
        let spelled = format!("bytes {from}-{to}/{total}");
        prop_assert!(container::content_range_is(&spelled, from, to, total));
        let _ = container::content_range_is(&t, from, to, total);
    }

    #[test]
    fn lines_and_segments_never_panic(t in jsonish(), raw in proptest::collection::vec(any::<u8>(), 0..80)) {
        let _ = index::parse_line(&t);
        let _ = index::parse_segment(t.as_bytes());
        let _ = index::parse_segment(&raw);
    }

    #[test]
    fn links_read_what_they_write_and_never_panic(s in any::<[u8; 32]>(), id in "[0-9a-f]{32}", path in "[a-z0-9/]{0,20}", t in "[12.A-Za-z0-9_-]{0,90}") {
        let link = Link::presigned(&s, &id, &format!("https://h.example/{path}/s/{id}")).unwrap();
        let back = Link::parse_fragment(&link.fragment()).unwrap();
        prop_assert_eq!((back.tier, *back.s(), &back.share_id, &back.manifest_url), (Tier::Presigned, s, &id, &link.manifest_url));
        let _ = Link::parse_fragment(&t);
    }

    #[test]
    fn manifests_never_panic(t in jsonish(), raw in proptest::collection::vec(any::<u8>(), 0..80)) {
        let _ = Manifest::read(t.as_bytes(), Tier::Presigned);
        let _ = Manifest::read(&raw, Tier::Service);
    }

    #[test]
    fn dates_never_panic(ms in any::<i64>(), d in "[0-9TZ]{14,18}") {
        let date = sigv4::amz_date(ms);
        let c = sigv4::Credentials::new("id", "v");
        if (0..253_402_300_800_000).contains(&ms) {
            prop_assert!(sigv4::presign(&c, "r", "h.example", "/b/k", &date, 60).is_ok(), "{}", date);
        }
        let _ = sigv4::presign(&c, "r", "h.example", "/b/k", &d, 60);
    }
}
