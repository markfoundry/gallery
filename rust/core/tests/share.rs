//! Share links and manifests (WEB_SHARING.md section 3) with keys made at runtime: what is refused, and what round-trips.

mod common;

use common::random;
use gcb_core::share::{self, Item, Link, Manifest, Tier, Urls};
use gcb_core::{Error, b64, keys::Key};

const HOST: &str = "https://s3.eu-central-003.backblazeb2.com/bucket/phone/";

fn item(id: &str, thumb: bool, tier: Tier) -> Item {
    Item {
        id: id.into(),
        name: "IMG \"1\"\\\u{1}\u{7f}\u{2028}.jpg".into(),
        mime: "image/jpeg".into(),
        size: 1234,
        width: -1,
        height: i32::MAX,
        taken_ms: i64::MIN,
        original: Key::new(random()),
        thumb: thumb.then(|| Key::new(random())),
        urls: (tier == Tier::Presigned).then(|| Urls {
            original: format!("{HOST}o/{id}?X-Amz-Signature=00"),
            thumb: thumb.then(|| format!("{HOST}t/{id}?X-Amz-Signature=00")),
        }),
    }
}

fn manifest(tier: Tier) -> Manifest {
    Manifest {
        created_ms: 1_798_540_200_000,
        end_ms: 0,
        title: Some("Trip \u{e9}t\u{e9}\n".into()),
        items: vec![item(&"a".repeat(64), true, tier), item(&"b".repeat(64), false, tier)],
    }
}

fn text(m: &Manifest) -> String {
    String::from_utf8(m.to_bytes().unwrap().to_vec()).unwrap()
}

#[test]
fn a_manifest_is_written_in_the_apps_order_and_read_back_the_same() {
    for tier in [Tier::Presigned, Tier::Service] {
        let m = manifest(tier);
        let bytes = m.to_bytes().unwrap();
        let back = Manifest::read(&bytes, tier).unwrap();
        assert!(*back.to_bytes().unwrap() == *bytes);
        assert_eq!((back.items[0].name.as_str(), back.items[1].thumb.is_none()), (m.items[0].name.as_str(), true));
    }
    let t = text(&manifest(Tier::Service));
    assert!(t.starts_with("{\"sv\":1,\"c\":1798540200000,\"e\":0,\"title\":\"Trip \u{e9}t\u{e9}\\u000a\",\"i\":[{\"id\":\"aaaa"), "{t}");
    assert!(t.contains("\"n\":\"IMG \\\"1\\\"\\\\\\u0001\u{7f}\u{2028}.jpg\",\"m\":\"image/jpeg\",\"s\":1234,\"w\":-1,\"h\":2147483647,\"dt\":-9223372036854775808,\"k\":\""), "{t}");
    assert!(!t.contains("\"u\""));
}

#[test]
fn a_manifest_that_no_writer_makes_is_damage_and_a_newer_one_says_so() {
    let good = text(&manifest(Tier::Presigned));
    let damaged = |t: &str| assert_eq!(Manifest::read(t.as_bytes(), Tier::Presigned).map(|_| ()), Err(Error::Damaged("not a share manifest")), "{t}");
    damaged(&good.replace("\"title\":\"Trip \u{e9}t\u{e9}\\u000a\"", "\"title\":null"));
    damaged(&good.replacen("\"m\":\"image/jpeg\"", "\"m\":null", 1));
    damaged(&good.replace("\"sv\":1", "\"sv\":0"));
    damaged(&good.replace("\"sv\":1", "\"sv\":1.0"));
    damaged(&good.replace("\"e\":0", "\"e\":-1"));
    damaged(&good.replacen("\"s\":1234", "\"s\":-1", 1));
    damaged(&good.replacen("\"s\":1234", "\"s\":\"1234\"", 1));
    damaged(&good.replacen("\"w\":-1", "\"w\":2147483648", 1));
    damaged(&good.replace(&"b".repeat(64), &"a".repeat(64)));
    damaged(&good.replacen(&"a".repeat(64), &"A".repeat(64), 1));
    damaged(&good.replacen("o/aaaa", "t/aaaa", 1));
    damaged(&good.replacen("https://", "http://", 1));
    damaged(&good.replacen(",\"tk\":", ",\"x\":", 1));
    damaged(&good.replacen("\"u\":{", "\"u\":null,\"v\":{", 1));
    damaged(&format!("{good} x"));
    damaged("{\"sv\":1,\"c\":0,\"e\":0,\"i\":[]}");
    // A key that is not canonical base64url of 32 bytes.
    let k = good.split("\"k\":\"").nth(1).unwrap().split('"').next().unwrap();
    damaged(&good.replacen(k, &format!("{k}="), 1));
    damaged(&good.replacen(k, &k[..42], 1));
    assert_eq!(Manifest::read(good.replace("\"sv\":1", "\"sv\":2").as_bytes(), Tier::Presigned).map(|_| ()), Err(Error::Newer));
    // An unknown field is ignored.
    assert!(Manifest::read(good.replacen("{\"sv\":1", "{\"zz\":[1],\"sv\":1", 1).as_bytes(), Tier::Presigned).is_ok());
    // 500 items are read, 501 are not; no item is not written.
    let many = |n: usize| Manifest { items: (0..n).map(|i| item(&format!("{i:064x}"), false, Tier::Service)).collect(), ..manifest(Tier::Service) };
    assert!(Manifest::read(&many(500).to_bytes().unwrap(), Tier::Service).is_ok());
    assert!(many(501).to_bytes().is_err());
    assert!(many(0).to_bytes().is_err());
    let t501 = text(&many(500)).replacen("\"i\":[", &format!("\"i\":[{{\"id\":\"{}\",\"n\":\"x\",\"s\":1,\"k\":\"{k}\"}},", "f".repeat(64)), 1);
    assert!(Manifest::read(t501.as_bytes(), Tier::Service).is_err());
}

#[test]
fn a_manifest_seals_under_s_and_its_name_and_nothing_else_opens_it() {
    let (s, id) = (random::<32>(), "0123456789abcdef0123456789abcdef");
    let sealed = share::seal_manifest(&s, id, &manifest(Tier::Service)).unwrap();
    let plain = share::open_manifest(&s, id, &sealed).unwrap();
    assert!(Manifest::read(&plain, Tier::Service).is_ok());
    assert_eq!(share::open_manifest(&random(), id, &sealed).map(|_| ()), Err(Error::Tag));
    assert_eq!(share::open_manifest(&s, "1123456789abcdef0123456789abcdef", &sealed).map(|_| ()), Err(Error::Tag));
    assert!(share::open_manifest(&s, "0123456789ABCDEF0123456789abcdef", &sealed).is_err());
    // A sealed object longer than the biggest manifest is refused before anything is opened.
    let huge = vec![0u8; 8 * 1024 * 1024 + 129 * 16 + 25];
    assert_eq!(share::open_manifest(&s, id, &huge).map(|_| ()), Err(Error::Damaged("not a share manifest")));
}

#[test]
fn a_link_is_exactly_one_of_two_forms() {
    let s = random::<32>();
    let id = "0123456789abcdef0123456789abcdef";
    let url = format!("{HOST}s/{id}?X-Amz-Expires=60");
    let one = Link::presigned(&s, id, &url).unwrap();
    let two = Link::service(&s, id).unwrap();
    for link in [&one, &two] {
        let f = link.fragment();
        let back = Link::parse_fragment(&format!("#{}", f.as_str())).unwrap();
        assert_eq!((back.tier, back.s(), &back.share_id, &back.manifest_url), (link.tier, link.s(), &link.share_id, &link.manifest_url));
        assert!(!format!("{link:?}").contains(&b64::encode(&s)));
    }
    let (sb, ub) = (b64::encode(&s), b64::encode(url.as_bytes()));
    let bad = |f: String| assert!(Link::parse_fragment(&f).is_err(), "{f}");
    bad(String::new());
    bad("#".into());
    bad(format!("3.{sb}.{id}"));
    bad(format!("01.{sb}.{id}.{ub}"));
    bad(format!("2.{sb}.{id}.{ub}"));
    bad(format!("1.{sb}.{id}"));
    bad(format!("2.{sb}={id}"));
    bad(format!("2.{sb}=.{id}"));
    bad(format!("2.{}.{id}", &sb[..42]));
    bad(format!("2.{sb}.{}", id.to_uppercase()));
    bad(format!("2.{sb}.{id}0"));
    for u in [
        format!("http://h.example/b/s/{id}"),
        format!("https:///b/s/{id}"),
        format!("https://u@h.example/b/s/{id}"),
        format!("https://h.example/b/s/{id}#x"),
        format!("https://h.example/b s/{id}"),
        format!("https://h.example/b/s/{id}0"),
        format!("https://h.example/b/xs/{id}"),
        format!("https://h.example/b?/s/{id}"),
        format!("https://h.example/{}/s/{id}", "a".repeat(4096)),
    ] {
        bad(format!("1.{sb}.{id}.{}", b64::encode(u.as_bytes())));
    }
    bad(format!("1.{sb}.{id}.{}", b64::encode(&[0xc0, 0x80])));
    bad(format!("1.{sb}.{id}."));
    bad(format!("1.{sb}.{id}.{}", "A".repeat(9000)));
    assert!(Link::presigned(&s, id, &format!("{HOST}s/{}", "f".repeat(32))).is_err(), "the address of another share");
}

#[test]
fn an_items_keys_are_its_objects_own() {
    let (m, id) = (random::<32>(), random::<32>());
    let o = gcb_core::container::seal(&m, 1, &id, b"photo", Some(format!("{{\"id\":\"{}\",\"n\":\"a\",\"s\":5}}", gcb_core::to_hex(&id)).as_bytes())).unwrap();
    let t = gcb_core::container::seal(&m, 2, &id, b"thumb", None).unwrap();
    let (ko, kt) = share::item_keys(&m, &id, &o[..24], Some(&t[..24])).unwrap();
    assert_eq!(gcb_core::container::open_original_with_key(&ko, &id, 5, &o).unwrap(), b"photo");
    assert_eq!(gcb_core::container::open_small_with_key(&kt.unwrap(), 2, &id, &t).unwrap(), b"thumb");
    // K_t never opens the original, nor K_o the thumbnail: one key, one object.
    assert!(gcb_core::container::open_small_with_key(&ko, 2, &id, &t).is_err());
    assert!(share::item_keys(&m, &id, &t[..24], None).is_err(), "a thumbnail's header is not an original's");
}
