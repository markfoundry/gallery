//! CLOUD_BACKUP.md section 4: sealing and opening, chunk by chunk, without holding a file. Bytes in, bytes out: the host
//! reads and writes.

use crate::crypto::Gcm;
use crate::format::{self, HEADER, ID, KIND_KEY, KIND_ORIGINAL, META_BLOCK, META_PLAIN, NO_ID, SALT, TAG};
use crate::keys::{self, Key};
use crate::{Error, Result};
use zeroize::Zeroizing;

fn meta_aad(header: &[u8; HEADER], id: &[u8; ID]) -> Vec<u8> {
    [&b"gcb1/meta"[..], &format::aad(header, id)].concat()
}

fn salt_of(header: &[u8; HEADER]) -> [u8; SALT] {
    header.last_chunk::<SALT>().copied().unwrap_or_default()
}

/// The metadata block: `u16 length || JSON || zero padding` to 2048 bytes, sealed under its own key with a zero nonce.
fn seal_meta(ikm: &[u8], id: &[u8; ID], header: &[u8; HEADER], json: &[u8]) -> Result<Vec<u8>> {
    let len = u16::try_from(json.len()).ok().filter(|n| usize::from(*n) <= META_PLAIN - 2).ok_or(Error::Refused("metadata too long"))?;
    let mut out = Vec::with_capacity(META_BLOCK);
    out.extend_from_slice(&len.to_be_bytes());
    out.extend_from_slice(json);
    out.resize(META_PLAIN, 0);
    let key = keys::meta_key(ikm, KIND_ORIGINAL, id, &salt_of(header));
    Gcm::new(&key).seal_tail(&[0; 12], &meta_aad(header, id), &mut out, 0)?;
    Ok(out)
}

/// The JSON of an original's metadata block, from its first 2088 bytes. A length past 2046 or padding that is not zero is refused.
pub fn open_meta(ikm: &[u8], id: &[u8; ID], head_and_meta: &[u8]) -> Result<Vec<u8>> {
    let header = format::header_of(head_and_meta)?;
    let salt = format::parse_header(&header, KIND_ORIGINAL)?;
    let block = head_and_meta.get(HEADER..HEADER + META_BLOCK).ok_or(Error::Damaged("metadata block cut short"))?;
    let mut plain = Zeroizing::new(Vec::with_capacity(META_BLOCK));
    Gcm::new(&keys::meta_key(ikm, KIND_ORIGINAL, id, &salt)).open_append(&[0; 12], &meta_aad(&header, id), block, &mut plain)?;
    let damaged = Error::Damaged("metadata block damaged");
    let (len, rest) = plain.split_first_chunk::<2>().ok_or(damaged)?;
    let n = usize::from(u16::from_be_bytes(*len));
    let (json, padding) = rest.split_at_checked(n).filter(|_| n <= META_PLAIN - 2).ok_or(damaged)?;
    if padding.iter().any(|b| *b != 0) {
        return Err(damaged);
    }
    Ok(json.to_vec())
}

/// Encrypts a stream as it is pushed. One chunk is held back so the last can carry the flag. Dropping a sealer without
/// [`Sealer::finish`] can never produce a last chunk, so a cut stream never comes out valid (Kotlin's "poisoned" stream, by ownership).
pub struct Sealer {
    gcm: Gcm,
    aad: Vec<u8>,
    prefix: Option<Vec<u8>>,
    chunk: usize,
    hold: Zeroizing<Vec<u8>>,
    counter: u64,
    expected: Option<u64>,
    plain_bytes: u64,
}

impl Sealer {
    /// The way in for a writer: a fresh random salt every time, so a key and a counter are never used twice.
    /// `meta_json` is the metadata line, required for kind 1 and refused for the others; `expected` the promised length.
    #[cfg(feature = "os-random")]
    pub fn fresh(ikm: &[u8], kind: u8, id: &[u8; ID], meta_json: Option<&[u8]>, expected: Option<u64>) -> Result<Self> {
        let mut salt = [0u8; SALT];
        crate::crypto::random(&mut salt)?;
        Self::with_salt(ikm, kind, id, &salt, meta_json, expected)
    }

    /// A given salt, for known-answer tests and the interop host only (a feature the shipped library is built without).
    #[cfg(feature = "fixed-salt")]
    pub fn with_fixed_salt(ikm: &[u8], kind: u8, id: &[u8; ID], salt: &[u8; SALT], meta_json: Option<&[u8]>, expected: Option<u64>) -> Result<Self> {
        Self::with_salt(ikm, kind, id, salt, meta_json, expected)
    }

    #[cfg_attr(not(any(feature = "os-random", feature = "fixed-salt")), allow(dead_code))]
    fn with_salt(ikm: &[u8], kind: u8, id: &[u8; ID], salt: &[u8; SALT], meta_json: Option<&[u8]>, expected: Option<u64>) -> Result<Self> {
        if (kind == KIND_ORIGINAL) != meta_json.is_some() {
            return Err(Error::Refused("a metadata block is for originals only, and every original has one"));
        }
        let header = format::header(kind, salt)?;
        let mut prefix = header.to_vec();
        if let Some(json) = meta_json {
            prefix.extend_from_slice(&seal_meta(ikm, id, &header, json)?);
        }
        let chunk = usize::try_from(format::chunk_size(kind)?).map_err(|_| Error::Refused("no such kind"))?;
        Ok(Sealer {
            gcm: Gcm::new(&keys::object_key(ikm, kind, id, salt)),
            aad: format::aad(&header, id),
            prefix: Some(prefix),
            chunk,
            hold: Zeroizing::new(Vec::with_capacity(chunk)),
            counter: 0,
            expected,
            plain_bytes: 0,
        })
    }

    fn start(&mut self, out: &mut Vec<u8>) {
        if let Some(p) = self.prefix.take() {
            out.extend_from_slice(&p);
        }
    }

    fn emit(&mut self, last: bool, out: &mut Vec<u8>) -> Result<()> {
        let at = out.len();
        out.extend_from_slice(&self.hold);
        self.gcm.seal_tail(&format::nonce(self.counter, last), &self.aad, out, at)?;
        self.counter += 1;
        self.hold.clear();
        Ok(())
    }

    /// Appends to `out` whatever can be sealed so far (the header first).
    pub fn push(&mut self, mut data: &[u8], out: &mut Vec<u8>) -> Result<()> {
        self.start(out);
        while !data.is_empty() {
            // A full chunk is sealed only once more data follows: the last chunk must be able to say it is the last.
            if self.hold.len() == self.chunk {
                self.emit(false, out)?;
            }
            let take = data.len().min(self.chunk - self.hold.len());
            let (part, rest) = data.split_at(take);
            self.hold.extend_from_slice(part);
            data = rest;
            self.plain_bytes += take as u64;
        }
        Ok(())
    }

    /// Seals the held chunk as the last one and says how many content bytes went in. A stream of another length than
    /// promised is refused and nothing more is written.
    pub fn finish(mut self, out: &mut Vec<u8>) -> Result<u64> {
        if self.expected.is_some_and(|e| e != self.plain_bytes) {
            return Err(Error::Refused("the content is not the length it was said to be"));
        }
        self.start(out);
        self.emit(true, out)?;
        Ok(self.plain_bytes)
    }
}

/// Decrypts a stream of chunks as they are pushed, for content of a known, authenticated length `plain` (an original's
/// block or a share manifest says it; a small object's own length does).
pub struct Opener {
    gcm: Gcm,
    aad: Vec<u8>,
    step: usize,
    chunks: u64,
    last_sealed: usize,
    counter: u64,
    buf: Vec<u8>,
    failed: bool,
}

impl Opener {
    pub fn new(key: &[u8; 32], kind: u8, header: &[u8; HEADER], id: &[u8; ID], plain: u64) -> Result<Self> {
        format::parse_header(header, kind)?;
        let chunk = format::chunk_size(kind)?;
        let chunks = format::chunk_count(plain, chunk);
        let too_long = Error::Refused("too long");
        let last_plain = plain.checked_sub((chunks - 1).checked_mul(chunk).ok_or(too_long)?).ok_or(too_long)?;
        Ok(Opener {
            gcm: Gcm::new(key),
            aad: format::aad(header, id),
            step: usize::try_from(chunk).map_err(|_| too_long)? + TAG,
            chunks,
            last_sealed: usize::try_from(last_plain).map_err(|_| too_long)? + TAG,
            counter: 0,
            buf: Vec::new(),
            failed: false,
        })
    }

    fn need(&self) -> usize {
        if self.counter + 1 == self.chunks { self.last_sealed } else { self.step }
    }

    fn open_chunk(&mut self, sealed: &[u8], out: &mut Vec<u8>) -> Result<()> {
        let last = self.counter + 1 == self.chunks;
        self.gcm.open_append(&format::nonce(self.counter, last), &self.aad, sealed, out)?;
        self.counter += 1;
        Ok(())
    }

    /// Appends to `out` the plaintext of every chunk that is now complete. Bytes past the last chunk are refused, and so is
    /// anything after a failure.
    pub fn push(&mut self, data: &[u8], out: &mut Vec<u8>) -> Result<()> {
        if self.failed {
            return Err(Error::Refused("the stream already failed"));
        }
        let r = self.feed(data, out);
        self.failed = r.is_err();
        r
    }

    fn feed(&mut self, mut data: &[u8], out: &mut Vec<u8>) -> Result<()> {
        while !data.is_empty() {
            if self.counter == self.chunks {
                return Err(Error::Damaged("bytes after the last chunk"));
            }
            let need = self.need();
            if self.buf.is_empty() && data.len() >= need {
                let (chunk, rest) = data.split_at(need);
                self.open_chunk(chunk, out)?;
                data = rest;
                continue;
            }
            let take = (need - self.buf.len()).min(data.len());
            let (part, rest) = data.split_at(take);
            self.buf.extend_from_slice(part);
            data = rest;
            if self.buf.len() == need {
                let chunk = core::mem::take(&mut self.buf);
                self.open_chunk(&chunk, out)?;
                self.buf = chunk;
                self.buf.clear();
            }
        }
        Ok(())
    }

    /// Every chunk was opened: a stream cut anywhere fails here or at its last chunk's tag.
    pub fn finish(self) -> Result<()> {
        if !self.failed && self.counter == self.chunks && self.buf.is_empty() { Ok(()) } else { Err(Error::Damaged("the object is cut short")) }
    }
}

/// A whole object of any kind in memory, with a fresh salt. `meta_json` is required for kind 1 and refused for the others.
#[cfg(feature = "os-random")]
pub fn seal(ikm: &[u8], kind: u8, id: &[u8; ID], plain: &[u8], meta_json: Option<&[u8]>) -> Result<Vec<u8>> {
    let mut s = Sealer::fresh(ikm, kind, id, meta_json, Some(plain.len() as u64))?;
    let length = usize::try_from(format::object_length(kind, plain.len() as u64)?).map_err(|_| Error::Refused("too long"))?;
    let mut out = Vec::with_capacity(length);
    s.push(plain, &mut out)?;
    s.finish(&mut out)?;
    Ok(out)
}

/// A whole small object (kinds 2 to 5), opened with the key made from `ikm`.
pub fn open_small(ikm: &[u8], kind: u8, id: &[u8; ID], bytes: &[u8]) -> Result<Vec<u8>> {
    if kind == KIND_ORIGINAL {
        return Err(Error::Refused("an original is opened through its block"));
    }
    open_small_with_key(&*keys::object_key_of(ikm, kind, id, bytes)?, kind, id, bytes)
}

/// As [`open_small`] with the object's own key given (a share's `tk`). The length must be one a writer makes.
pub fn open_small_with_key(key: &[u8; 32], kind: u8, id: &[u8; ID], bytes: &[u8]) -> Result<Vec<u8>> {
    if kind == KIND_ORIGINAL {
        return Err(Error::Refused("an original is opened through its block"));
    }
    let header = format::header_of(bytes)?;
    let plain = format::plain_length(kind, bytes.len() as u64)?;
    let mut o = Opener::new(key, kind, &header, id, plain)?;
    let mut out = Vec::with_capacity(bytes.len());
    o.push(bytes.get(HEADER..).unwrap_or_default(), &mut out)?;
    o.finish()?;
    Ok(out)
}

/// An original opened whole with M: its metadata line and its content. The block must be an entry for this id, and the
/// object exactly the length its size implies (checked before anything is allocated for the content).
pub fn open_original(master: &[u8], id: &[u8; ID], bytes: &[u8]) -> Result<(Vec<u8>, Vec<u8>)> {
    let meta = open_meta(master, id, bytes)?;
    let line = std::str::from_utf8(&meta).map_err(|_| Error::Damaged("metadata block damaged"))?;
    let crate::index::Line::Entry(entry) = crate::index::parse_line(line) else {
        return Err(Error::Damaged("the block is not an entry"));
    };
    if entry.id != crate::to_hex(id) {
        return Err(Error::Damaged("the block is for another object"));
    }
    let key = keys::object_key_of(master, KIND_ORIGINAL, id, bytes)?;
    Ok((meta, open_original_with_key(&key, id, entry.size, bytes)?))
}

/// An original's content with its own key `K_o` and the size a share manifest gives (the block is skipped).
pub fn open_original_with_key(key: &[u8; 32], id: &[u8; ID], size: u64, bytes: &[u8]) -> Result<Vec<u8>> {
    if format::object_length(KIND_ORIGINAL, size)? != bytes.len() as u64 {
        return Err(Error::Damaged("not the length its size says"));
    }
    let header = format::header_of(bytes)?;
    let mut o = Opener::new(key, KIND_ORIGINAL, &header, id, size)?;
    let mut out = Vec::with_capacity(bytes.len());
    o.push(bytes.get(HEADER + META_BLOCK..).unwrap_or_default(), &mut out)?;
    o.finish()?;
    Ok(out)
}

/// Chunk `index` of an object of `kind` whose content is `plain` bytes, on its own (a window of an original from the bucket,
/// a chunk kept on the phone). The counter and the last flag come from `index` and `plain`, never from the caller, and the
/// sealed bytes must be the length that chunk has.
pub fn open_chunk(key: &[u8; 32], kind: u8, header: &[u8; HEADER], id: &[u8; ID], plain: u64, index: u64, sealed: &[u8]) -> Result<Vec<u8>> {
    format::parse_header(header, kind)?;
    let chunk = format::chunk_size(kind)?;
    let chunks = format::chunk_count(plain, chunk);
    if index >= chunks {
        return Err(Error::Refused("no such chunk"));
    }
    let last = index + 1 == chunks;
    let length = if last { plain - (chunks - 1) * chunk } else { chunk } + TAG as u64;
    if sealed.len() as u64 != length {
        return Err(Error::Damaged("a chunk of another length"));
    }
    let mut out = Vec::with_capacity(sealed.len());
    Gcm::new(key).open_append(&format::nonce(index, last), &format::aad(header, id), sealed, &mut out)?;
    Ok(out)
}

/// `k`: `0x01 || M` sealed under a key from the recovery code's secret, id 32 zero bytes.
#[cfg(feature = "os-random")]
pub fn seal_key_object(code_secret: &[u8; 16], master: &[u8; 32]) -> Result<Vec<u8>> {
    let plain = Zeroizing::new([&[1u8][..], master].concat());
    seal(code_secret, KIND_KEY, &NO_ID, &plain, None)
}

/// M from `k` as the app's CloudRepo.unwrapMaster reads it: a plaintext that is not 33 bytes starting 0x01 is refused, a key of zeros is
/// returned as it is (the app's callers refuse it as an empty key: a setup an older build cut short).
pub fn unwrap_master(code_secret: &[u8; 16], bytes: &[u8]) -> Result<Key> {
    let plain = Zeroizing::new(open_small(code_secret, KIND_KEY, &NO_ID, bytes)?);
    let damaged = Error::Damaged("not a key object of this version");
    let (version, m) = plain.split_first().ok_or(damaged)?;
    let mut key = Key::default();
    if *version != 1 || m.len() != key.len() {
        return Err(damaged);
    }
    key.copy_from_slice(m);
    Ok(key)
}

/// M from `k`. A plaintext that is not 33 bytes starting 0x01 is refused, and so is a key of zeros (section 7).
pub fn open_key_object(code_secret: &[u8; 16], bytes: &[u8]) -> Result<Key> {
    let key = unwrap_master(code_secret, bytes)?;
    if key.iter().all(|b| *b == 0) {
        return Err(Error::Damaged("a key of zeros"));
    }
    Ok(key)
}

/// The one ranged request for content bytes `a..=b` of an original of `size` bytes: whole chunks only.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct RangePlan {
    from: u64,
    to_inclusive: u64,
    size: u64,
    a: u64,
    b: u64,
}

impl RangePlan {
    /// The first byte of the object to ask for.
    pub fn from(&self) -> u64 {
        self.from
    }

    /// The last byte of the object to ask for (the `Range: bytes=from-to` header's `to`).
    pub fn to_inclusive(&self) -> u64 {
        self.to_inclusive
    }
}

pub fn plan_range(size: u64, a: u64, b: u64) -> Result<RangePlan> {
    if b < a || b >= size {
        return Err(Error::Refused("the range is outside the file"));
    }
    let c = format::chunk_size(KIND_ORIGINAL)?;
    let length = format::object_length(KIND_ORIGINAL, size)?;
    let from = format::chunk_start(KIND_ORIGINAL, a / c)?;
    let to_inclusive = length.min(format::chunk_start(KIND_ORIGINAL, b / c)?.saturating_add(c + TAG as u64)) - 1;
    Ok(RangePlan { from, to_inclusive, size, a, b })
}

/// Bytes `a..=b` of the plan from the answer to it (the host checked the 206 and its Content-Range with [`content_range_is`]).
pub fn decrypt_range(key: &[u8; 32], header: &[u8; HEADER], id: &[u8; ID], plan: &RangePlan, sealed: &[u8]) -> Result<Vec<u8>> {
    if sealed.len() as u64 != plan.to_inclusive - plan.from + 1 {
        return Err(Error::Damaged("the range came back another length"));
    }
    format::parse_header(header, KIND_ORIGINAL)?;
    let c = format::chunk_size(KIND_ORIGINAL)?;
    let total = format::chunk_count(plan.size, c);
    let gcm = Gcm::new(key);
    let aad = format::aad(header, id);
    let mut out = Vec::with_capacity(usize::try_from(plan.b - plan.a + 1).map_err(|_| Error::Refused("too long"))?);
    let mut plain = Zeroizing::new(Vec::new());
    let damaged = Error::Damaged("the range came back another length");
    for i in plan.a / c..=plan.b / c {
        let at = usize::try_from(format::chunk_start(KIND_ORIGINAL, i)? - plan.from).map_err(|_| damaged)?;
        let end = at.saturating_add(usize::try_from(c).map_err(|_| damaged)? + TAG).min(sealed.len());
        plain.clear();
        gcm.open_append(&format::nonce(i, i + 1 == total), &aad, sealed.get(at..end).ok_or(damaged)?, &mut plain)?;
        let base = i * c;
        let lo = usize::try_from(plan.a.max(base) - base).map_err(|_| damaged)?;
        let hi = usize::try_from(plan.b.min(base + c - 1) - base).map_err(|_| damaged)?;
        out.extend_from_slice(plain.get(lo..=hi).ok_or(damaged)?);
    }
    Ok(out)
}

/// The three numerals of `bytes a-b/N` as written: the unit in any case, one or more spaces after it, ASCII spaces around the
/// value (not tabs), ASCII digits without leading zeros, of any length. `None` for any other spelling (an unknown total `*`).
fn content_range_numerals(value: &str) -> Option<(&str, &str, &str)> {
    let v = value.trim_matches(' ');
    let rest = v.get(..5).filter(|u| u.eq_ignore_ascii_case("bytes")).and_then(|_| v.get(5..))?;
    let nums = rest.trim_start_matches(' ');
    if nums.len() == rest.len() {
        return None;
    }
    let numeral = |s: &str| !s.is_empty() && s.bytes().all(|c| c.is_ascii_digit()) && (s == "0" || !s.starts_with('0'));
    let (range, n) = nums.split_once('/')?;
    let (a, b) = range.split_once('-')?;
    (numeral(a) && numeral(b) && numeral(n)).then_some((a, b, n))
}

/// `bytes a-b/N`: the unit in any case, one or more spaces after it, ASCII spaces around the value (not tabs), no leading zeros.
pub fn content_range_is(value: &str, from: u64, to: u64, total: u64) -> bool {
    content_range_numerals(value).is_some_and(|(a, b, n)| a.parse() == Ok(from) && b.parse() == Ok(to) && n.parse() == Ok(total))
}

/// Whether a `Content-Range` says bytes 0 to `count - 1` of `total`, in the spellings [`content_range_is`] accepts: a head read
/// of an object whose length is known says that length; `total` `None` is a read of an object of unknown length, where any
/// total is accepted as long as it is written as a number (of any size). A missing header and a `count` of 0 are never a start.
pub fn content_range_starts(header: Option<&str>, count: u64, total: Option<u64>) -> bool {
    let Some((a, b, n)) = header.and_then(content_range_numerals) else { return false };
    count > 0 && a == "0" && b.parse() == Ok(count - 1) && total.is_none_or(|t| n.parse() == Ok(t))
}
