//! The four calls as Kotlin and Swift see them, without UniFFI: bytes in, bytes out, one error type.

use gcb_ffi::{FfiError, Field, HttpRequest, derive_key, open_object, seal_object, sign_request};

fn random<const N: usize>() -> [u8; N] {
    let mut b = [0u8; N];
    gcb_core::random(&mut b).unwrap();
    b
}

#[test]
fn every_kind_seals_and_opens_through_the_calls() {
    let (m, id) = (random::<32>(), random::<32>());
    let meta = format!("{{\"id\":\"{}\",\"n\":\"a.mp4\",\"s\":3}}", gcb_core::to_hex(&id));
    let sealed = seal_object(m.to_vec(), 1, id.to_vec(), b"abc".to_vec(), Some(meta.into_bytes())).unwrap();
    assert_eq!(open_object(m.to_vec(), 1, id.to_vec(), sealed.clone()).unwrap(), b"abc");
    for kind in 2..=6 {
        let s = seal_object(m.to_vec(), kind, id.to_vec(), vec![kind; 70_000], None).unwrap();
        assert_eq!(open_object(m.to_vec(), kind, id.to_vec(), s.clone()).unwrap(), vec![kind; 70_000]);
        // The key from the header opens it too: what a share item's K_t is.
        let k = derive_key(m.to_vec(), kind, id.to_vec(), s[..24].to_vec()).unwrap();
        assert_eq!(gcb_core::container::open_small_with_key(&k.try_into().unwrap(), kind, &id, &s).unwrap(), vec![kind; 70_000]);
    }
    let mut bad = sealed;
    bad[2090] ^= 1;
    assert_eq!(open_object(m.to_vec(), 1, id.to_vec(), bad), Err(FfiError::Tag));
}

#[test]
fn a_bad_argument_is_refused_with_a_reason_and_no_secret() {
    let m = random::<32>();
    assert!(matches!(open_object(m.to_vec(), 2, vec![0; 31], vec![0; 40]), Err(FfiError::Refused { .. })));
    assert!(matches!(open_object(m.to_vec(), 2, vec![0; 32], vec![0; 40]), Err(FfiError::Damaged { .. })));
    assert!(matches!(seal_object(m.to_vec(), 1, vec![0; 32], vec![], None), Err(FfiError::Refused { .. })));
    assert!(matches!(derive_key(m.to_vec(), 9, vec![0; 32], vec![0; 24]), Err(FfiError::Damaged { .. })));
    let e = open_object(m.to_vec(), 2, vec![0; 32], vec![0; 40]).unwrap_err().to_string();
    assert!(!e.contains(&gcb_core::b64::encode(&m)) && !e.contains(&gcb_core::to_hex(&m)), "{e}");
}

#[test]
fn a_request_is_signed_at_the_hosts_time() {
    let r = HttpRequest {
        method: "GET".into(),
        path: "/b/k".into(),
        query: vec![],
        headers: vec![Field { name: "host".into(), value: "h.example".into() }],
        payload_sha256: "UNSIGNED-PAYLOAD".into(),
    };
    let got = sign_request("id".into(), "value".into(), "us-west-004".into(), r.clone(), 1_798_540_200_000).unwrap();
    let names: Vec<&str> = got.iter().map(|f| f.name.as_str()).collect();
    assert_eq!(names, ["x-amz-date", "x-amz-content-sha256", "Authorization"]);
    assert_eq!(got[0].value, "20261229T103000Z");
    assert!(got[2].value.starts_with("AWS4-HMAC-SHA256 Credential=id/20261229/us-west-004/s3/aws4_request, SignedHeaders=host;x-amz-content-sha256;x-amz-date, Signature="));
    let no_host = HttpRequest { headers: vec![], ..r };
    assert!(matches!(sign_request("id".into(), "value".into(), "r".into(), no_host, 0), Err(FfiError::Refused { .. })));
}
