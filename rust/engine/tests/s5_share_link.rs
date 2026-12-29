//! Kotlin ShareLinkTest and ShareAddressTest: both forms of a link (docs/WEB_SHARING.md section 3) and every refusal of the
//! strict reading, with the viewer's origin in front, plus the two link vectors of `vectors/share`.

use gcb_core::b64::encode as b64;
use gcb_core::share::Tier;
use gcb_engine::share::address;
use gcb_engine::share::link::{ShareId, ShareLink};

const VIEWER: &str = "https://d111111abcdef8.cloudfront.net";

fn s() -> [u8; 32] {
    core::array::from_fn(|i| (i * 3 + 1) as u8)
}

fn id() -> ShareId {
    ShareId::parse("0123456789abcdef0123456789abcdef").unwrap()
}

fn manifest() -> String {
    format!("https://s3.us-west-004.backblazeb2.com/bkt/phone/s/{}?X-Amz-Expires=86400&X-Amz-Signature={}", id().hex(), "ab".repeat(32))
}

#[test]
fn both_forms_are_written_as_the_spec_says_and_read_back() {
    let one = ShareLink::presigned(VIEWER, &s(), &id(), &manifest()).unwrap();
    assert_eq!(one.text().as_str(), format!("{VIEWER}/#1.{}.{}.{}", b64(&s()), id().hex(), b64(manifest().as_bytes())));
    let two = ShareLink::service(VIEWER, &s(), &id()).unwrap();
    assert_eq!(two.text().as_str(), format!("{VIEWER}/#2.{}.{}", b64(&s()), id().hex()));
    for link in [&one, &two] {
        let back = ShareLink::parse(&link.text()).unwrap();
        assert_eq!(back.tier(), link.tier());
        assert_eq!(back.viewer, VIEWER);
        assert_eq!(back.id(), &id());
        assert_eq!(back.s(), &s());
        assert_eq!(back.manifest_url(), link.manifest_url());
        assert_eq!(back.text(), link.text());
    }
    let shown = format!("{one:?} {two:?} {:?}", id());
    assert!(!shown.contains(&b64(&s())) && !shown.contains(id().hex()), "a link never prints its S or its id");
}

#[test]
fn the_viewer_address_is_https_and_a_dns_name_with_no_path() {
    let two = format!("/#2.{}.{}", b64(&s()), id().hex());
    let frag = format!("#2.{}.{}", b64(&s()), id().hex());
    for bad in [
        format!("http://d1.cloudfront.net{two}"),
        format!("HTTPS://d1.cloudfront.net{two}"),
        format!("https://D1.cloudfront.net{two}"),
        format!("https://1.2.3.4{two}"),
        format!("https://localhost{two}"),
        format!("https://viewer{two}"),
        format!("https://d1.cloudfront.net:443{two}"),
        format!("https://u@d1.cloudfront.net{two}"),
        format!("https://d1.cloudfront.net/x{two}"),
        format!("https://d1.cloudfront.net/?a=1{frag}"),
        format!("https://d1.cloudfront.net{frag}"),
        "https://d1.cloudfront.net/#".to_owned(),
        "https://d1.cloudfront.net/".to_owned(),
        format!(" https://d1.cloudfront.net{two}"),
    ] {
        assert!(ShareLink::parse(&bad).is_none(), "{bad}");
    }
    assert!(ShareLink::parse(&format!("https://d1.cloudfront.net{two}")).is_some());
}

#[test]
fn a_wrong_tier_or_count_of_parts_is_refused() {
    let (k, i, url) = (b64(&s()), id().hex().to_owned(), b64(manifest().as_bytes()));
    for fragment in [
        format!("1.{k}.{i}"),
        format!("2.{k}.{i}.{url}"),
        format!("3.{k}.{i}"),
        format!("01.{k}.{i}.{url}"),
        format!("+1.{k}.{i}.{url}"),
        format!("2.{k}.{i}."),
        format!("2.{k}"),
        format!("2..{i}"),
        format!(".2.{k}.{i}"),
        format!("x.{k}.{i}"),
    ] {
        assert!(ShareLink::parse(&format!("{VIEWER}/#{fragment}")).is_none(), "{fragment}");
    }
}

#[test]
fn bad_characters_in_s_or_the_id_are_refused() {
    let good = b64(&s());
    let last = good.chars().last().unwrap();
    let non_canonical = format!("{}{}", &good[..good.len() - 1], char::from(last as u8 + 1));
    let third = good.chars().nth(3).unwrap();
    for bad in [
        format!("{good}="),
        good[..good.len() - 1].to_owned(),
        format!("{good}A"),
        good.replace(third, "+"),
        good.replace(third, "/"),
        non_canonical,
        b64(&[0u8; 31]),
        b64(&[0u8; 33]),
    ] {
        assert!(ShareLink::parse(&format!("{VIEWER}/#2.{bad}.{}", id().hex())).is_none(), "{bad}");
    }
    let hex = id().hex().to_owned();
    for bad in [hex.to_uppercase(), hex[1..].to_owned(), format!("{hex}0"), hex.replace('a', "g")] {
        assert!(ShareLink::parse(&format!("{VIEWER}/#2.{good}.{bad}")).is_none(), "{bad}");
    }
}

#[test]
fn a_manifest_address_that_is_not_https_or_not_this_manifests_is_refused() {
    let link = |url: &str| format!("{VIEWER}/#1.{}.{}.{}", b64(&s()), id().hex(), b64(url.as_bytes()));
    assert!(ShareLink::parse(&link(&manifest())).is_some());
    let hex = id().hex().to_owned();
    for (what, url) in [
        ("http", manifest().replace("https://", "http://")),
        ("another share's", manifest().replace(&hex, &"f".repeat(32))),
        ("a name that only ends the same", manifest().replace(&format!("/s/{hex}"), &format!("/xs/{hex}"))),
        ("an object, not the manifest", manifest().replace("/s/", "/o/")),
        ("the id in the query only", format!("https://h.example/bkt/phone/s/x?n=/s/{hex}")),
        ("no host", format!("https:///bkt/s/{hex}")),
        ("a user", manifest().replace("https://", "https://u@")),
        ("a fragment", format!("{}#x", manifest())),
        ("not an address", format!("s/{hex}")),
    ] {
        assert!(ShareLink::parse(&link(&url)).is_none(), "{what}");
    }
    assert!(ShareLink::parse(&format!("{}=", link(&manifest()))).is_none(), "not base64url");
    let not_utf8 = format!("{VIEWER}/#1.{}.{hex}.{}", b64(&s()), b64(&[0xC0, 0x80]));
    assert!(ShareLink::parse(&not_utf8).is_none(), "not UTF-8");
}

#[test]
fn the_builders_refuse_what_the_reader_would() {
    assert!(ShareLink::service(&format!("{VIEWER}/x"), &s(), &id()).is_err(), "a viewer with a path");
    assert!(ShareLink::service(&VIEWER.replace("https", "http"), &s(), &id()).is_err(), "an http viewer");
    let other = manifest().replace(id().hex(), &"f".repeat(32));
    assert!(ShareLink::presigned(VIEWER, &s(), &id(), &other).is_err(), "another manifest's address");
}

#[test]
fn a_share_id_is_32_lower_case_hex_and_names_its_manifest() {
    let id = id();
    assert_eq!(id.object_name(), "s/0123456789abcdef0123456789abcdef");
    for bad in ["0123456789ABCDEF0123456789abcdef", "0123456789abcdef0123456789abcde", "0123456789abcdef0123456789abcdef0", "g123456789abcdef0123456789abcdef"] {
        assert!(ShareId::parse(bad).is_none(), "{bad}");
    }
    let rng = gcb_engine::testkit::SeqRng::default();
    let a = ShareId::random(&rng).unwrap();
    let b = ShareId::random(&rng).unwrap();
    assert_ne!(a, b, "drawn from the Rng each time");
    assert_eq!(a.hex().len(), 32);
}

#[test]
fn the_link_vectors_read_back_to_the_same_text() {
    let dir = concat!(env!("CARGO_MANIFEST_DIR"), "/../../vectors/share/");
    for (file, tier, id) in [("link-tier1.txt", Tier::Presigned, "a0a1a2a3a4a5a6a7a8a9aaabacadaeaf"), ("link-tier2.txt", Tier::Service, "b0b1b2b3b4b5b6b7b8b9babbbcbdbebf")] {
        let text = std::fs::read_to_string(format!("{dir}{file}")).unwrap();
        let text = text.trim();
        let link = ShareLink::parse(text).unwrap();
        assert_eq!(link.tier(), tier);
        assert_eq!(link.viewer, "https://viewer.invalid");
        assert_eq!(link.id().hex(), id);
        assert_eq!(link.text().as_str(), text);
    }
}

#[test]
fn the_viewers_origin_is_typed_forgivingly_and_kept_strictly() {
    for typed in ["d1.cloudfront.net", "https://d1.cloudfront.net", "https://d1.cloudfront.net/", "  D1.CloudFront.NET "] {
        assert_eq!(address::viewer(typed).as_deref(), Some("https://d1.cloudfront.net"), "{typed}");
    }
    for bad in ["", "http://d1.cloudfront.net", "ftp://d1.cloudfront.net", "https://d1.cloudfront.net:8443", "https://d1.cloudfront.net/viewer", "https://u@d1.cloudfront.net", "1.2.3.4", "localhost", "viewer", "https://d1.cloudfront.net/#x"] {
        assert_eq!(address::viewer(bad), None, "{bad}");
    }
    let name = "s/0123456789abcdef0123456789abcdef";
    assert!(address::is_object_url(&format!("https://h.example/b/p/{name}?X-Amz-Expires=1"), name));
    assert!(address::is_object_url(&format!("https://127.0.0.1:4000/b/{name}"), name), "a host with a port");
    for bad in [
        format!("http://h.example/b/{name}"),
        format!("https://h.example/b/x{name}"),
        format!("https://h.example/b/{name}/"),
        format!("https://h.example/b/{name}#f"),
        format!("https://u@h.example/b/{name}"),
        format!("https:///b/{name}"),
        format!("https://h.example/b/{name}x"),
        format!("h.example/b/{name}"),
    ] {
        assert!(!address::is_object_url(&bad, name), "{bad}");
    }
}
