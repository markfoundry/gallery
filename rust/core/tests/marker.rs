//! repo.json for a reader of format 2 (CLOUD_DELETE.md section 4): `gcb` 1 and 2 are taken, 3 and above refused in any spelling,
//! and a marker that says neither is damaged, a warning and never a refusal.

use gcb_core::Error;
use gcb_core::repo::{self, MARKER_MAX, Marker, Repo};

#[test]
fn a_strict_marker_says_its_version_and_its_check_when_it_is_a_string() {
    let r = |t: &str| repo::parse_repo(t.as_bytes());
    assert_eq!(r("{\"gcb\":1,\"check\":\"abc\",\"other\":[1]}"), Some(Repo { version: 1, check: Some("abc".into()) }));
    assert_eq!(r("{\"gcb\":2}"), Some(Repo { version: 2, check: None }));
    assert_eq!(r("{\"gcb\":2,\"check\":5}"), Some(Repo { version: 2, check: None }));
    assert_eq!(r("{\"gcb\":2147483648}").map(|x| x.version), Some(i32::MAX));
    assert_eq!(r("{\"gcb\":99999999999999999999}").map(|x| x.version), Some(i32::MAX));
    for bad in ["{\"gcb\":\"1\"}", "{\"gcb\":1.0}", "{\"gcb\":null}", "{}", "[1]", "{\"gcb\":1,\"gcb\":1}", "\u{feff}{\"gcb\":1}", "{\"gcb\":-99999999999}", ""] {
        assert_eq!(r(bad), None, "{bad}");
    }
    assert_eq!(repo::parse_repo(&[0x7b, 0xff, 0x7d]), None);
}

#[test]
fn gcb_1_and_2_are_taken() {
    assert_eq!(MARKER_MAX, 2);
    for (text, v) in [("{\"gcb\":1,\"check\":\"x\"}", 1), ("{\"gcb\":2,\"check\":\"x\"}", 2), ("{\"gcb\":2}", 2), (" {\"check\":\"x\", \"gcb\" : 2} ", 2)] {
        assert_eq!(repo::read_marker(text.as_bytes()), Ok(Marker::Version(v)), "{text}");
        assert!(!repo::is_newer(text.as_bytes()), "{text}");
    }
}

#[test]
fn gcb_3_and_above_are_refused_in_any_spelling() {
    let newer = [
        "{\"gcb\":3}",
        "{\"gcb\":3,\"check\":\"x\"}",
        "\u{feff}{\"gcb\":3}",
        "{\"gcb\":3,\"gcb\":3}",
        "{'gcb':3}",
        "{\"gcb\"=3}",
        "{\"gcb\"=>3}",
        "{\"gcb\":\"3\"}",
        "{\"gcb\":+3}",
        "{\"gcb\":03}",
        "{\"gcb\":3.0}",
        "{\"gcb\" : 3}",
        "{\"gcb\":\t\n7",
        "{\"gcb\":2147483647}",
        "{\"gcb\":9223372036854775807}",
        "{\"gcb\":99999999999999999999999}",
        "{\"gcb\":00000000000000000000003}",
    ];
    for t in newer {
        assert_eq!(repo::read_marker(t.as_bytes()), Err(Error::Newer), "{t}");
        assert!(repo::is_newer(t.as_bytes()), "{t}");
    }
    // Bytes that are not UTF-8 still say their version.
    assert_eq!(repo::read_marker(b"\xff{\"gcb\":3}"), Err(Error::Newer));
    assert_eq!(repo::marker_version("{\"gcb\": 7".as_bytes()), Some(7));
    assert_eq!(repo::marker_version("{\"gcb\":4294967296}".as_bytes()), Some(i32::MAX));
}

#[test]
fn a_marker_that_says_no_version_taken_and_none_newer_is_damaged_not_refused() {
    let damaged = [
        "garbage",
        "",
        "{\"check\":\"x\"}",
        "{\"gcb\":0}",
        "{\"gcb\":-3}",
        "{\"gcb\":null}",
        "{\"gcb\":true}",
        "{\"gcb\":1.5}",
        "{\"gcb\":01}",
        "{'gcb':1}",
        // A 2 the strict reader refuses says 2, which is not newer: damaged, and a repair writes 2 (section 4).
        "{\"gcb\":02}",
        "{'gcb':2}",
        "{\"gcb\":\"2\"}",
        "{\"gcb\":2.5}",
        "\u{feff}{\"gcb\":2}",
        "{\"gcb\":2,\"gcb\":2}",
        "{\"gcb\":-99999999999}",
    ];
    for t in damaged {
        assert_eq!(repo::read_marker(t.as_bytes()), Ok(Marker::Damaged), "{t}");
        assert!(!repo::is_newer(t.as_bytes()), "{t}");
    }
    assert_eq!(repo::marker_version(b"nothing"), None);
    assert_eq!(repo::marker_version("{\"gcb\":02}".as_bytes()), Some(2));
    assert_eq!(repo::marker_version("{\"gcb\":\"\"}".as_bytes()), None);
    assert_eq!(repo::marker_version("{\"gcb\":-5}".as_bytes()), Some(-5), "strict, and not a version this reader takes");
    assert_eq!(repo::read_marker(b"\xff{\"gcb\":2}"), Ok(Marker::Damaged));
}
