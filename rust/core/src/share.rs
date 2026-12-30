//! WEB_SHARING.md section 3: a share's link (which carries `S`), its manifest (kind 5, sealed with `S`, never with M) and the
//! per-item keys `K_o` and `K_t` a manifest hands out.

use crate::format::{self, ID, KIND_ORIGINAL, KIND_SHARE, KIND_THUMB};
use crate::json::{self, Value};
use crate::keys::{self, Key};
use crate::{Error, Result, b64};
use zeroize::Zeroizing;

pub const VERSION: i64 = 1;
/// The most items a link holds.
pub const MAX_ITEMS: usize = 500;
/// The most a manifest's plaintext is.
pub const MAX_PLAIN: usize = 8 * 1024 * 1024;
/// The JS viewer's caps on a link: an 8,192-byte fragment and a 4,096-byte manifest address (the Kotlin reader had none; the
/// app's addresses are under about 1.5 KB).
const MAX_FRAGMENT: usize = 8192;
const MAX_ADDRESS: usize = 4096;

const LINK: Error = Error::Damaged("not a share link");
const MANIFEST: Error = Error::Damaged("not a share manifest");

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Tier {
    /// Tier 1: the manifest's presigned address is in the link, the items' addresses in the manifest.
    Presigned = 1,
    /// Tier 2: the viewer asks the share service for addresses.
    Service = 2,
}

fn is_share_id(text: &str) -> bool {
    text.len() == 32 && text.bytes().all(|c| matches!(c, b'0'..=b'9' | b'a'..=b'f'))
}

/// Whether `url` is an https address of a server, with no user and no fragment, whose path (before any `?`) ends with `/` and
/// `name`, the object's name relative to the folder prefix (`o/<id>`, `t/<id>`, `s/<id>`). Every character after `https://` is
/// one RFC 3986 allows outside a host literal (letters, digits, `-._~!$&'()*+,;=:@/?`, and `%` with two hex digits), and the
/// authority is `host[:port]` as java.net.URI reads a server: a DNS name or a dotted IPv4 address, an optional port. The
/// presigner writes DNS names and percent-encodes its path and query, so its own addresses always pass. Refused although
/// java.net.URI takes them: a bracketed IPv6 host, a character outside ASCII and `[` or `]` in the query (none is written).
pub fn is_object_url(url: &str, name: &str) -> bool {
    let Some(rest) = url.strip_prefix("https://") else { return false };
    if !is_rfc3986(rest) {
        return false;
    }
    let (authority, tail) = rest.split_at(rest.find(['/', '?']).unwrap_or(rest.len()));
    let path = tail.split('?').next().unwrap_or_default();
    is_server(authority) && path.strip_suffix(name).is_some_and(|p| p.ends_with('/'))
}

/// RFC 3986's unreserved and reserved characters but `#`, `[` and `]`, and every `%` followed by two hex digits.
fn is_rfc3986(text: &str) -> bool {
    let b = text.as_bytes();
    let mut i = 0;
    while let Some(&c) = b.get(i) {
        if c == b'%' {
            if !b.get(i + 1..i + 3).is_some_and(|h| h.iter().all(u8::is_ascii_hexdigit)) {
                return false;
            }
            i += 3;
        } else if c.is_ascii_alphanumeric() || b"-._~!$&'()*+,;=:@/?".contains(&c) {
            i += 1;
        } else {
            return false;
        }
    }
    true
}

/// `host[:port]` as java.net.URI reads a server-based authority without a user: the host a dotted IPv4 address (four numbers
/// of at most 255, leading zeros allowed) or a DNS name (labels of letters, digits and inner dashes, one `.` at the end
/// allowed, the last label starting with a letter when there are two or more); the port digits, possibly none, at most
/// 2,147,483,647.
fn is_server(authority: &str) -> bool {
    let (host, port) = authority.split_once(':').unwrap_or((authority, ""));
    let port_ok = port.bytes().all(|c| c.is_ascii_digit()) && (port.is_empty() || port.parse::<i32>().is_ok());
    port_ok && (is_ipv4(host) || is_dns_name(host))
}

fn is_ipv4(host: &str) -> bool {
    let parts: Vec<&str> = host.split('.').collect();
    parts.len() == 4 && parts.iter().all(|p| !p.is_empty() && p.bytes().all(|c| c.is_ascii_digit()) && p.parse::<u32>().is_ok_and(|n| n <= 255))
}

fn is_dns_name(host: &str) -> bool {
    let labels: Vec<&[u8]> = host.strip_suffix('.').unwrap_or(host).split('.').map(str::as_bytes).collect();
    let label = |l: &[u8]| {
        l.first().is_some_and(u8::is_ascii_alphanumeric) && l.last().is_some_and(u8::is_ascii_alphanumeric) && l.iter().all(|c| c.is_ascii_alphanumeric() || *c == b'-')
    };
    let last_ok = labels.len() == 1 || labels.last().and_then(|l| l.first()).is_some_and(u8::is_ascii_alphabetic);
    labels.iter().all(|l| label(l)) && last_ok
}

/// A share link's fragment: `1.<S>.<shareId>.<base64url of the manifest's presigned address>` or `2.<S>.<shareId>`.
/// `Debug` hides `S`. The viewer's own origin (`https://<host>/#`) is the host's.
pub struct Link {
    pub tier: Tier,
    s: Key,
    /// 32 lower-case hex.
    pub share_id: String,
    pub manifest_url: Option<String>,
}

impl core::fmt::Debug for Link {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "Link(tier {}, hidden)", self.tier as u8)
    }
}

impl Link {
    /// A tier 1 link: `manifest_url` must be the https address of `s/<share_id>`.
    pub fn presigned(s: &[u8; 32], share_id: &str, manifest_url: &str) -> Result<Link> {
        if !is_share_id(share_id) || !is_object_url(manifest_url, &format!("s/{share_id}")) || manifest_url.len() > MAX_ADDRESS {
            return Err(Error::Refused("not the address of this manifest"));
        }
        Ok(Link { tier: Tier::Presigned, s: Key::new(*s), share_id: share_id.into(), manifest_url: Some(manifest_url.into()) })
    }

    /// A tier 2 link: the viewer asks the share service for the addresses.
    pub fn service(s: &[u8; 32], share_id: &str) -> Result<Link> {
        if !is_share_id(share_id) {
            return Err(Error::Refused("not a share id"));
        }
        Ok(Link { tier: Tier::Service, s: Key::new(*s), share_id: share_id.into(), manifest_url: None })
    }

    pub fn s(&self) -> &[u8; 32] {
        &self.s
    }

    /// The text after `#`. It holds `S`, so it is wiped when dropped.
    pub fn fragment(&self) -> Zeroizing<String> {
        let mut f = Zeroizing::new(format!("{}.{}.{}", self.tier as u8, b64::encode(&self.s[..]), self.share_id));
        if let Some(url) = &self.manifest_url {
            f.push('.');
            f.push_str(&b64::encode(url.as_bytes()));
        }
        f
    }

    /// Exactly one of the two forms, read as the app and the viewer read it (a leading `#` is dropped): the tier (`1` with four
    /// parts, `2` with three), `S` as canonical base64url of 32 bytes, the id as 32 lower-case hex, and for tier 1 an address
    /// in canonical base64url of strict UTF-8, at most 4,096 bytes, that is the https address of `s/<id>`.
    pub fn parse_fragment(text: &str) -> Result<Link> {
        let text = text.strip_prefix('#').unwrap_or(text);
        if text.is_empty() || text.len() > MAX_FRAGMENT {
            return Err(LINK);
        }
        let parts: Vec<&str> = text.split('.').collect();
        if !matches!((parts.first().copied(), parts.len()), (Some("1"), 4) | (Some("2"), 3)) {
            return Err(LINK);
        }
        let s = b64::decode32(parts.get(1).ok_or(LINK)?).map_err(|_| LINK)?;
        let share_id = parts.get(2).filter(|p| is_share_id(p)).ok_or(LINK)?;
        let Some(address) = parts.get(3) else {
            return Link::service(&s, share_id).map_err(|_| LINK);
        };
        let raw = b64::decode(address).map_err(|_| LINK)?;
        let url = String::from_utf8(raw).map_err(|_| LINK)?;
        if url.is_empty() {
            return Err(LINK);
        }
        Link::presigned(&s, share_id, &url).map_err(|_| LINK)
    }
}

/// The presigned addresses of `o/<id>` and, with a thumbnail, `t/<id>` (tier 1 only).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Urls {
    pub original: String,
    pub thumb: Option<String>,
}

/// One shared file: what the viewer shows and the two keys it opens it with. `Debug` hides the keys.
pub struct Item {
    /// 64 lower-case hex.
    pub id: String,
    pub name: String,
    pub mime: String,
    pub size: u64,
    pub width: i32,
    pub height: i32,
    pub taken_ms: i64,
    /// `K_o`.
    pub original: Key,
    /// `K_t`, none without a thumbnail.
    pub thumb: Option<Key>,
    pub urls: Option<Urls>,
}

impl core::fmt::Debug for Item {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("Item(hidden)")
    }
}

/// The plaintext of a share manifest: one strict JSON object, at most 500 items and 8 MiB. `end_ms` 0 is "no end".
#[derive(Debug)]
pub struct Manifest {
    pub created_ms: i64,
    pub end_ms: i64,
    pub title: Option<String>,
    pub items: Vec<Item>,
}

fn text<'a>(o: &'a Value, key: &str) -> Result<Option<&'a str>> {
    match o.get(key) {
        None => Ok(None),
        Some(Value::Str(s)) => Ok(Some(s)),
        Some(_) => Err(MANIFEST),
    }
}

fn whole(o: &Value, key: &str) -> Result<Option<i64>> {
    match o.get(key) {
        None => Ok(None),
        Some(Value::Int(n)) => Ok(Some(*n)),
        Some(_) => Err(MANIFEST),
    }
}

fn small(o: &Value, key: &str) -> Result<i32> {
    whole(o, key)?.map_or(Ok(0), |n| i32::try_from(n).map_err(|_| MANIFEST))
}

fn key_of(text: &str) -> Result<Key> {
    b64::decode32(text).map_err(|_| MANIFEST)
}

fn item_of(o: &Value, tier: Tier) -> Result<Item> {
    if !matches!(o, Value::Obj(_)) {
        return Err(MANIFEST);
    }
    let id = text(o, "id")?.filter(|t| crate::index::is_id(t)).ok_or(MANIFEST)?;
    let thumb = text(o, "tk")?.map(key_of).transpose()?;
    let urls = match o.get("u") {
        None => None,
        Some(u @ Value::Obj(_)) => {
            let original = text(u, "o")?.filter(|x| is_object_url(x, &format!("o/{id}"))).ok_or(MANIFEST)?;
            let th = text(u, "th")?;
            if th.is_some_and(|x| !is_object_url(x, &format!("t/{id}"))) {
                return Err(MANIFEST);
            }
            Some(Urls { original: original.into(), thumb: th.map(Into::into) })
        }
        Some(_) => return Err(MANIFEST),
    };
    if urls.is_some() != (tier == Tier::Presigned) || urls.as_ref().is_some_and(|u| u.thumb.is_some() != thumb.is_some()) {
        return Err(MANIFEST);
    }
    Ok(Item {
        id: id.into(),
        name: text(o, "n")?.ok_or(MANIFEST)?.into(),
        mime: text(o, "m")?.unwrap_or_default().into(),
        size: whole(o, "s")?.and_then(|n| u64::try_from(n).ok()).ok_or(MANIFEST)?,
        width: small(o, "w")?,
        height: small(o, "h")?,
        taken_ms: whole(o, "dt")?.unwrap_or(0),
        original: key_of(text(o, "k")?.ok_or(MANIFEST)?)?,
        thumb,
        urls,
    })
}

impl Manifest {
    /// The manifest in `plain` for a link of `tier`: tier 1 needs the addresses on every item, tier 2 on none. Types are
    /// checked and never coerced, a JSON `null` is damage, unknown fields are ignored, and `sv` above 1 is [`Error::Newer`].
    pub fn read(plain: &[u8], tier: Tier) -> Result<Manifest> {
        if plain.len() > MAX_PLAIN {
            return Err(MANIFEST);
        }
        let o = json::parse_bytes(plain).map_err(|_| MANIFEST)?;
        let sv = whole(&o, "sv")?.ok_or(MANIFEST)?;
        if sv > VERSION {
            return Err(Error::Newer);
        }
        if sv < VERSION {
            return Err(MANIFEST);
        }
        let Some(Value::Arr(list)) = o.get("i") else { return Err(MANIFEST) };
        if !(1..=MAX_ITEMS).contains(&list.len()) {
            return Err(MANIFEST);
        }
        let items = list.iter().map(|x| item_of(x, tier)).collect::<Result<Vec<_>>>()?;
        let mut ids: Vec<&str> = items.iter().map(|i| i.id.as_str()).collect();
        ids.sort_unstable();
        ids.dedup();
        if ids.len() != items.len() {
            return Err(MANIFEST);
        }
        Ok(Manifest {
            created_ms: whole(&o, "c")?.ok_or(MANIFEST)?,
            end_ms: whole(&o, "e")?.filter(|e| *e >= 0).ok_or(MANIFEST)?,
            title: text(&o, "title")?.map(Into::into),
            items,
        })
    }

    /// The JSON as UTF-8, written by hand in the app's fixed order of fields so the bytes are the same on every platform.
    /// Refuses what a reader would refuse: no items, more than 500, a negative end, more than 8 MiB. It holds the keys, so it
    /// is wiped when dropped.
    pub fn to_bytes(&self) -> Result<Zeroizing<Vec<u8>>> {
        if !(1..=MAX_ITEMS).contains(&self.items.len()) || self.end_ms < 0 {
            return Err(Error::Refused("a manifest has 1 to 500 items and an end of 0 or more"));
        }
        let mut out = Zeroizing::new(String::new());
        out.push_str(&format!("{{\"sv\":{VERSION},\"c\":{},\"e\":{}", self.created_ms, self.end_ms));
        if let Some(t) = &self.title {
            out.push_str(",\"title\":");
            json::write_string(&mut out, t);
        }
        out.push_str(",\"i\":[");
        for (n, i) in self.items.iter().enumerate() {
            if n > 0 {
                out.push(',');
            }
            for (k, v) in [("{\"id\":", &i.id), (",\"n\":", &i.name), (",\"m\":", &i.mime)] {
                out.push_str(k);
                json::write_string(&mut out, v);
            }
            out.push_str(&format!(",\"s\":{},\"w\":{},\"h\":{},\"dt\":{}", i.size, i.width, i.height, i.taken_ms));
            out.push_str(",\"k\":");
            json::write_string(&mut out, &b64::encode(&i.original[..]));
            if let Some(t) = &i.thumb {
                out.push_str(",\"tk\":");
                json::write_string(&mut out, &b64::encode(&t[..]));
            }
            if let Some(u) = &i.urls {
                out.push_str(",\"u\":{\"o\":");
                json::write_string(&mut out, &u.original);
                if let Some(th) = &u.thumb {
                    out.push_str(",\"th\":");
                    json::write_string(&mut out, th);
                }
                out.push('}');
            }
            out.push('}');
        }
        out.push_str("]}");
        if out.len() > MAX_PLAIN {
            return Err(Error::Refused("too long for a manifest"));
        }
        Ok(Zeroizing::new(out.as_bytes().to_vec()))
    }
}

/// The manifest sealed as kind 5 for `share_id` with the link's `S` (a fresh salt).
#[cfg(feature = "os-random")]
pub fn seal_manifest(s: &[u8; 32], share_id: &str, manifest: &Manifest) -> Result<Vec<u8>> {
    let plain = manifest.to_bytes()?;
    crate::container::seal(s, KIND_SHARE, &format::name_id(share_id)?, &plain, None)
}

/// The plaintext of the manifest `share_id` opened with `S`. An object longer than the biggest manifest is refused before
/// anything is opened.
pub fn open_manifest(s: &[u8; 32], share_id: &str, sealed: &[u8]) -> Result<Zeroizing<Vec<u8>>> {
    if !is_share_id(share_id) {
        return Err(Error::Refused("not a share id"));
    }
    if sealed.len() as u64 > format::object_length(KIND_SHARE, MAX_PLAIN as u64)? {
        return Err(MANIFEST);
    }
    Ok(Zeroizing::new(crate::container::open_small(s, KIND_SHARE, &format::name_id(share_id)?, sealed)?))
}

/// `K_o` and `K_t` of one item, from the headers of `o/<id>` and `t/<id>` (the salts are read from them).
pub fn item_keys(master: &[u8; 32], id: &[u8; ID], original_header: &[u8], thumb_header: Option<&[u8]>) -> Result<(Key, Option<Key>)> {
    let ko = keys::object_key_of(master, KIND_ORIGINAL, id, original_header)?;
    let kt = thumb_header.map(|h| keys::object_key_of(master, KIND_THUMB, id, h)).transpose()?;
    Ok((ko, kt))
}
