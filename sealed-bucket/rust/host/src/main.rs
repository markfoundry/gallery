//! `gcb`: a host for the format crate, for the cross-port interop runs. It reads one JSON request on stdin (keys travel there,
//! never in argv), does the file reads and writes the core does not do, and prints one JSON line. Keys are made by the caller.
//!
//! `{"op":"seal","kind":1-6,"ikm":b64,"id":hex64 | "name":hex32,"in":path,"out":path,"meta":text?,"salt":b64?}` (`salt`: feature `fixed-salt`)
//! `{"op":"open","kind":1-6,"ikm":b64 | "key":b64,"size":n?,"id"|"name","in":path,"out":path?}`
//! `{"op":"sign","cases":[...]}` (header form, or presigned with `expires`), `{"op":"bench","mib":n}`
//! `{"op":"parse","in":path,"out":path}`: the text readers over a batch (parse.rs)
//! A refusal is `{"ok":false,"error":"<Variant>(...)"}`; the exit code is always 0.
//! Built for tools/vectors/check.sh with `cargo build --release --features fixed-salt --bin gcb` in rust/.

use gcb_core::container::{self, Opener, Sealer};
use gcb_core::format::{self, KIND_INDEX, KIND_ORIGINAL};
use gcb_core::json::{self, Value};
use gcb_core::sigv4::{self, Credentials, Request};
use gcb_core::{b64, index, keys};
use std::io::{Read, Write};
use std::time::Instant;

mod parse;

const PIECE: usize = 1 << 20;

type Answer = Result<String, String>;

fn s<'a>(v: &'a Value, k: &str) -> Result<&'a str, String> {
    match v.get(k) {
        Some(Value::Str(x)) => Ok(x),
        _ => Err(format!("missing string {k}")),
    }
}

fn opt<'a>(v: &'a Value, k: &str) -> Option<&'a str> {
    s(v, k).ok()
}

fn n(v: &Value, k: &str) -> Result<i64, String> {
    match v.get(k) {
        Some(Value::Int(x)) => Ok(*x),
        _ => Err(format!("missing integer {k}")),
    }
}

fn esc(t: &str) -> String {
    let mut out = String::new();
    json::write_string(&mut out, t);
    out
}

fn err(e: gcb_core::Error) -> String {
    format!("{e:?}")
}

/// The id field: a 64-hex id, or the 32-hex name of a segment or share manifest, or none (the key object).
fn id_of(v: &Value) -> Result<[u8; 32], String> {
    match (opt(v, "id"), opt(v, "name")) {
        (Some(id), _) => gcb_core::hex_array(id).map_err(err),
        (None, Some(name)) => format::name_id(name).map_err(err),
        _ => Ok(format::NO_ID),
    }
}

fn read(path: &str) -> Result<Vec<u8>, String> {
    std::fs::read(path).map_err(|_| "cannot read the input".to_string())
}

fn seal(v: &Value) -> Answer {
    let kind = u8::try_from(n(v, "kind")?).map_err(|_| "kind")?;
    let ikm = b64::decode(s(v, "ikm")?).map_err(err)?;
    let id = id_of(v)?;
    let input = read(s(v, "in")?)?;
    let meta = opt(v, "meta").map(str::as_bytes);
    let mut sealer = match opt(v, "salt") {
        #[cfg(feature = "fixed-salt")]
        Some(salt) => {
            let salt: [u8; 16] = b64::decode(salt).map_err(err)?.try_into().map_err(|_| "a salt is 16 bytes")?;
            Sealer::with_fixed_salt(&ikm, kind, &id, &salt, meta, Some(input.len() as u64))
        }
        #[cfg(not(feature = "fixed-salt"))]
        Some(_) => return Err("built without fixed-salt".into()),
        None => Sealer::fresh(&ikm, kind, &id, meta, Some(input.len() as u64)),
    }
    .map_err(err)?;
    let mut out = Vec::with_capacity(input.len() + 4096);
    for piece in input.chunks(PIECE) {
        sealer.push(piece, &mut out).map_err(err)?;
    }
    sealer.finish(&mut out).map_err(err)?;
    std::fs::write(s(v, "out")?, &out).map_err(|_| "cannot write the output")?;
    Ok(format!("{{\"ok\":true,\"length\":{}}}", out.len()))
}

fn open(v: &Value) -> Answer {
    let kind = u8::try_from(n(v, "kind")?).map_err(|_| "kind")?;
    let id = id_of(v)?;
    let bytes = read(s(v, "in")?)?;
    let key = opt(v, "key").map(b64::decode32).transpose().map_err(err)?;
    let ikm = opt(v, "ikm").map(b64::decode).transpose().map_err(err)?;
    let opened = match (kind, &ikm, &key) {
        (KIND_ORIGINAL, Some(ikm), _) => container::open_original(ikm, &id, &bytes),
        // With a share's own key the block is skipped and the size given.
        (KIND_ORIGINAL, None, Some(k)) => container::open_original_with_key(k, &id, n(v, "size")? as u64, &bytes).map(|c| (Vec::new(), c)),
        (_, _, Some(k)) => container::open_small_with_key(k, kind, &id, &bytes).map(|c| (Vec::new(), c)),
        (_, Some(ikm), None) => container::open_small(ikm, kind, &id, &bytes).map(|c| (Vec::new(), c)),
        _ => return Err("key or ikm".into()),
    };
    let (meta, out) = match opened {
        Ok(x) => x,
        Err(e) => return Ok(format!("{{\"ok\":false,\"error\":{}}}", esc(&err(e)))),
    };
    if let Some(path) = opt(v, "out") {
        std::fs::write(path, &out).map_err(|_| "cannot write the output")?;
    }
    let segment = if kind == KIND_INDEX {
        match index::parse_segment2(&out) {
            Ok(sg) => format!(",\"segment\":{{\"seq\":{},\"entries\":{},\"damaged\":{}}}", sg.seq, sg.entries.len(), sg.damaged),
            Err(_) => ",\"segment\":null".into(),
        }
    } else {
        String::new()
    };
    let meta = String::from_utf8(meta).map_err(|_| "metadata not UTF-8")?;
    Ok(format!("{{\"ok\":true,\"size\":{},\"sha256\":\"{}\",\"meta\":{}{segment}}}", out.len(), gcb_core::hash::sha256_hex(&out), esc(&meta)))
}

fn pairs(c: &Value, k: &str) -> Result<Vec<(String, String)>, String> {
    let Some(Value::Arr(a)) = c.get(k) else { return Ok(Vec::new()) };
    a.iter()
        .map(|p| match p {
            Value::Arr(kv) => match kv.as_slice() {
                [Value::Str(a), Value::Str(b)] => Ok((a.clone(), b.clone())),
                _ => Err("pair".to_string()),
            },
            _ => Err("pair".to_string()),
        })
        .collect()
}

/// Each case: credentials, region, and either a header-form request or a presign. Prints the signatures in order.
fn sign(v: &Value) -> Answer {
    let Some(Value::Arr(cases)) = v.get("cases") else { return Err("cases".into()) };
    let mut outs = Vec::new();
    for c in cases {
        let creds = Credentials::new(s(c, "keyId")?, s(c, "secret")?);
        let line = if c.get("expires").is_some() {
            match sigv4::presign(&creds, s(c, "region")?, s(c, "host")?, s(c, "path")?, s(c, "date")?, n(c, "expires")? as u64) {
                Ok((url, sig)) => format!("{{\"signature\":\"{sig}\",\"url\":{}}}", esc(&url)),
                Err(e) => format!("{{\"error\":{}}}", esc(&err(e))),
            }
        } else {
            let (q, h) = (pairs(c, "query")?, pairs(c, "headers")?);
            let q: Vec<(&str, &str)> = q.iter().map(|(a, b)| (a.as_str(), b.as_str())).collect();
            let h: Vec<(&str, &str)> = h.iter().map(|(a, b)| (a.as_str(), b.as_str())).collect();
            let r = Request { method: s(c, "method")?, path: s(c, "path")?, query: &q, headers: &h, payload_sha256: s(c, "payload")? };
            match sigv4::sign(&creds, s(c, "region")?, &r, s(c, "date")?) {
                Ok(sg) => {
                    let auth = sg.headers.iter().find(|(k, _)| k == "Authorization").map(|(_, v)| v.as_str()).unwrap_or_default();
                    format!("{{\"signature\":\"{}\",\"authorization\":{}}}", sg.signature, esc(auth))
                }
                Err(e) => format!("{{\"error\":{}}}", esc(&err(e))),
            }
        };
        outs.push(line);
    }
    Ok(format!("[{}]", outs.join(",")))
}

/// Seals and opens `mib` MiB in memory, 1 MiB at a time, as an original (kind 1), and says how long each took.
fn bench(v: &Value) -> Answer {
    let size = usize::try_from(n(v, "mib")?).map_err(|_| "mib")? << 20;
    let mut master = [0u8; 32];
    let mut plain = vec![0u8; size];
    gcb_core::random(&mut master).map_err(err)?;
    gcb_core::random(&mut plain).map_err(err)?;
    let id = [7u8; 32];
    let meta = format!("{{\"v\":1,\"id\":\"{}\",\"n\":\"B.mp4\",\"s\":{size}}}", gcb_core::to_hex(&id));
    let t0 = Instant::now();
    let mut sealer = Sealer::fresh(&master, KIND_ORIGINAL, &id, Some(meta.as_bytes()), Some(size as u64)).map_err(err)?;
    let mut sealed = Vec::with_capacity(size + size / 1000 + 4096);
    for p in plain.chunks(PIECE) {
        sealer.push(p, &mut sealed).map_err(err)?;
    }
    sealer.finish(&mut sealed).map_err(err)?;
    let seal_ms = t0.elapsed().as_secs_f64() * 1e3;
    let t1 = Instant::now();
    let start = format::data_start(KIND_ORIGINAL) as usize;
    container::open_meta(&master, &id, &sealed).map_err(err)?;
    let header = format::header_of(&sealed).map_err(err)?;
    let key = keys::object_key_of(&master, KIND_ORIGINAL, &id, &header).map_err(err)?;
    let mut o = Opener::new(&key, KIND_ORIGINAL, &header, &id, size as u64).map_err(err)?;
    let mut out = Vec::with_capacity(size);
    for p in sealed.get(start..).unwrap_or_default().chunks(PIECE) {
        o.push(p, &mut out).map_err(err)?;
    }
    o.finish().map_err(err)?;
    let open_ms = t1.elapsed().as_secs_f64() * 1e3;
    if out != plain {
        return Err("the bench did not round-trip".into());
    }
    Ok(format!("{{\"mib\":{},\"seal_ms\":{seal_ms:.1},\"open_ms\":{open_ms:.1}}}", size >> 20))
}

fn main() {
    let mut input = String::new();
    let answer = std::io::stdin()
        .read_to_string(&mut input)
        .map_err(|_| "stdin is not UTF-8".to_string())
        .and_then(|_| json::parse(&input).map_err(err))
        .and_then(|v| match s(&v, "op")? {
            "seal" => seal(&v),
            "open" => open(&v),
            "sign" => sign(&v),
            "bench" => bench(&v),
            "parse" => parse::run(&v),
            other => Err(format!("no op {other}")),
        });
    let line = answer.unwrap_or_else(|e| format!("{{\"ok\":false,\"error\":{}}}", esc(&e)));
    let _ = writeln!(std::io::stdout(), "{line}");
}
