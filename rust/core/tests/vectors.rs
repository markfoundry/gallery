//! The shared SigV4 and recovery code vectors (`vectors/sigv4/sigv4.json`, `vectors/code/codes.json`, made by the app's
//! VectorsTest).

mod common;

use common::s;
use gcb_core::json::{self, Value};
use gcb_core::sigv4::{self, Credentials, Request};
use gcb_core::{Error, b64, code, hex_array};

fn load(rel: &str) -> Value {
    json::parse_bytes(&std::fs::read(common::vectors().join(rel)).unwrap_or_else(|_| panic!("{rel} is missing from vectors/"))).unwrap()
}

fn list<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    match v.get(key) {
        Some(Value::Arr(a)) => a,
        _ => panic!("no list {key}"),
    }
}

fn joined(v: &Value) -> String {
    match v {
        Value::Arr(parts) => parts.iter().map(|p| if let Value::Str(x) = p { x.as_str() } else { panic!() }).collect(),
        _ => panic!("parts"),
    }
}

fn pairs(v: &Value, key: &str) -> Vec<(String, String)> {
    list(v, key)
        .iter()
        .map(|p| match p {
            Value::Arr(kv) => match kv.as_slice() {
                [Value::Str(a), Value::Str(b)] => (a.clone(), b.clone()),
                _ => panic!("pair"),
            },
            _ => panic!("pair"),
        })
        .collect()
}

#[test]
fn every_sigv4_vector_signs_to_its_expected_answer() {
    let v = load("sigv4/sigv4.json");
    let signers = v.get("signers").unwrap();
    let creds = |c: &Value| {
        let who = signers.get(s(c, &["signer"])).unwrap();
        Credentials::new(&joined(who.get("id").unwrap()), &joined(who.get("value").unwrap()))
    };
    let header = list(&v, "header");
    for c in header {
        let (q, h) = (pairs(c, "query"), pairs(c, "headers"));
        let q: Vec<(&str, &str)> = q.iter().map(|(a, b)| (a.as_str(), b.as_str())).collect();
        let h: Vec<(&str, &str)> = h.iter().map(|(a, b)| (a.as_str(), b.as_str())).collect();
        let r = Request { method: s(c, &["method"]), path: s(c, &["path"]), query: &q, headers: &h, payload_sha256: s(c, &["payload"]) };
        let signed = sigv4::sign(&creds(c), s(c, &["region"]), &r, s(c, &["date"])).unwrap();
        assert_eq!((signed.signed_headers.as_str(), signed.signature.as_str()), (s(c, &["signedHeaders"]), s(c, &["signature"])), "{}", s(c, &["name"]));
    }
    let presigned = list(&v, "presigned");
    for c in presigned {
        let expires = match c.get("expires") {
            Some(Value::Int(n)) => *n as u64,
            _ => panic!("expires"),
        };
        let (url, sig) = sigv4::presign(&creds(c), s(c, &["region"]), s(c, &["host"]), s(c, &["path"]), s(c, &["date"]), expires).unwrap();
        assert_eq!(sig, s(c, &["signature"]), "{}", s(c, &["name"]));
        assert_eq!(url.as_bytes(), b64::decode(s(c, &["url"])).unwrap(), "{}", s(c, &["name"]));
    }
    assert_eq!((header.len(), presigned.len()), (9, 5));
}

#[test]
fn every_recovery_code_vector_reads_as_the_app_reads_it() {
    let v = load("code/codes.json");
    for c in list(&v, "codes") {
        let raw: [u8; 16] = hex_array(s(c, &["raw"])).unwrap();
        assert_eq!(code::format(&raw).as_str(), s(c, &["text"]));
        assert_eq!(*code::parse(s(c, &["text"])).unwrap(), raw);
        assert_eq!(code::parse(s(c, &["vault"])), Err(Error::VaultCode));
        // As the app reads it (the oracle's C1): the Vault's reading keeps a `\r`, so with Windows line ends it is a wrong checksum.
        let bare = s(c, &["vault"]).to_lowercase().replace('-', "");
        assert_eq!(code::parse(&format!(" \n{bare}\n")), Err(Error::VaultCode));
        assert_eq!(code::parse(&format!(" \r\n{bare}\r\n")), Err(Error::CodeChecksum));
    }
    for c in list(&v, "typed") {
        assert_eq!(*code::parse(s(c, &["text"])).unwrap(), hex_array::<16>(s(c, &["raw"])).unwrap(), "{}", s(c, &["text"]));
    }
    for c in list(&v, "refused") {
        let text = s(c, &["text"]);
        let want = match s(c, &["why"]) {
            "checksum" => Error::CodeChecksum,
            "vault" => Error::VaultCode,
            "length" => Error::CodeLength(common::int(c, &["count"]) as usize),
            "character" => Error::CodeCharacter(s(c, &["char"]).chars().next().unwrap()),
            other => panic!("verdict {other}"),
        };
        assert_eq!(code::parse(text).map(|_| ()), Err(want), "{text:?}");
    }
}
