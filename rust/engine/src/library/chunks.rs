//! Kotlin `CloudChunks`, `ChunkedObject`, `ChunkRefused` and `ChunkSource`: the one windowed reader of originals, for opening
//! and for restore (design section 3.3, docs/CLOUD_BACKUP.md sections 4 and 13.9). The 2088-byte head once per item, then
//! **windows of whole chunks**, every chunk opened with **its own counter** and the **last flag on the last chunk only**. Every
//! answer must be a `206` whose `Content-Range` says **exactly** the range asked and the object's length, with **exactly** that
//! many bytes: a `200`, another range or a short body is `BadAnswers` and is never read; another length than the list's is
//! `Damaged`. Memory: one window and one chunk. (Kotlin's read through a `SealedStore` is not ported yet: S2's store.)

use crate::error::{CloudError, CloudWhy, OpenWhy};
use crate::library::reader::{reason_of, CloudReader, RangedAnswer};
use crate::ports::NetError;
use gcb_core::format::{self, HEADER, ID, KIND_ORIGINAL, SALT, TAG};
use gcb_core::index::{parse_line, Entry, Line};
use zeroize::Zeroizing;

pub const CHUNK: u64 = 1 << 20;

/// The header and the metadata block: 2088 bytes.
pub const HEAD: u64 = (HEADER + format::META_BLOCK) as u64;

/// Chunks per window for a photo or a restore (8 MiB) and for a video (4 MiB).
pub const PHOTO_WINDOW: u32 = 8;
pub const VIDEO_WINDOW: u32 = 4;

/// Why a range of an original cannot be had (Kotlin `ChunkRefused` and `ChunkSourceException`): one variant per `OpenWhy`,
/// flat, so UniFFI carries it as an error enum.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ChunkError {
    Damaged,
    Missing,
    /// The phone could not keep it: `need_bytes` more free space would do.
    NoRoom { need_bytes: u64 },
    Offline,
    NeedsMetered,
    Unreachable,
    BadAnswers,
    /// The bucket or the consent refuses, for this reason.
    Refused(CloudWhy),
    Closed,
}

impl ChunkError {
    pub fn of(why: OpenWhy, refused: Option<CloudWhy>) -> ChunkError {
        match why {
            OpenWhy::Damaged => ChunkError::Damaged,
            OpenWhy::Missing => ChunkError::Missing,
            OpenWhy::NoRoom => ChunkError::NoRoom { need_bytes: 0 },
            OpenWhy::Offline => ChunkError::Offline,
            OpenWhy::NeedsMetered => ChunkError::NeedsMetered,
            OpenWhy::Unreachable => ChunkError::Unreachable,
            OpenWhy::BadAnswers => ChunkError::BadAnswers,
            OpenWhy::Refused => ChunkError::Refused(refused.unwrap_or(CloudWhy::NotAllowed)),
            OpenWhy::Closed => ChunkError::Closed,
        }
    }

    pub fn why(&self) -> OpenWhy {
        match self {
            ChunkError::Damaged => OpenWhy::Damaged,
            ChunkError::Missing => OpenWhy::Missing,
            ChunkError::NoRoom { .. } => OpenWhy::NoRoom,
            ChunkError::Offline => OpenWhy::Offline,
            ChunkError::NeedsMetered => OpenWhy::NeedsMetered,
            ChunkError::Unreachable => OpenWhy::Unreachable,
            ChunkError::BadAnswers => OpenWhy::BadAnswers,
            ChunkError::Refused(_) => OpenWhy::Refused,
            ChunkError::Closed => OpenWhy::Closed,
        }
    }

    pub fn refused(&self) -> Option<CloudWhy> {
        match self {
            ChunkError::Refused(why) => Some(*why),
            _ => None,
        }
    }

    pub fn need_bytes(&self) -> u64 {
        match self {
            ChunkError::NoRoom { need_bytes } => *need_bytes,
            _ => 0,
        }
    }

    /// A failed bucket call, as an open words it: a body longer than asked is refused unread, a 416 (nothing of the range is
    /// there) is an object shorter than the list says, the rest as a screen words it (closed beats everything).
    pub fn of_cloud(e: &CloudError, closed: bool) -> ChunkError {
        match e {
            _ if closed => ChunkError::Closed,
            CloudError::TooLarge => ChunkError::BadAnswers,
            CloudError::Refused { status: 416, .. } | CloudError::Transient(NetError::HttpStatus { code: 416 }) => ChunkError::Damaged,
            _ => {
                let (why, refused) = reason_of(e, false);
                ChunkError::of(why, refused)
            }
        }
    }
}

impl core::fmt::Display for ChunkError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "the cloud original cannot be read: {self:?}")
    }
}

impl std::error::Error for ChunkError {}

/// Bytes `[from, to_inclusive]` of one object as one ranged GET answered them (Kotlin `RangeFetch`); a failure is already
/// worded (`ChunkError::of_cloud`).
pub type RangeFetch<'a> = dyn Fn(u64, u64) -> Result<RangedAnswer, ChunkError> + Send + Sync + 'a;

/// An original as its own authenticated block describes it: what `window` needs to open its chunks.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChunkedObject {
    pub id_hex: String,
    id: [u8; ID],
    header: [u8; HEADER],
    salt: [u8; SALT],
    /// The content length, from the block (authenticated, and equal to the list's).
    pub size: u64,
    /// The block's own entry (a cut name and folder, no hash).
    pub block: Entry,
}

impl ChunkedObject {
    pub fn object_length(&self) -> u64 {
        format::object_length(KIND_ORIGINAL, self.size).unwrap_or(u64::MAX)
    }

    pub fn chunk_count(&self) -> u64 {
        format::chunk_count(self.size, CHUNK)
    }

    /// The content bytes chunk `index` holds.
    pub fn plain_of(&self, index: u64) -> u64 {
        if self.size == 0 { 0 } else { CHUNK.min(self.size.saturating_sub(index.saturating_mul(CHUNK))) }
    }
}

/// Where chunk `index` starts in an original.
fn chunk_start(index: u64) -> u64 {
    format::chunk_start(KIND_ORIGINAL, index).unwrap_or(u64::MAX)
}

/// The one ranged read for chunks `first..=last` of an object of `object_length` bytes: from the first chunk's start to the
/// last byte of the last chunk (a whole chunk and its tag, or what the object holds of it).
pub fn window_range(object_length: u64, first: u64, last: u64) -> (u64, u64) {
    let from = chunk_start(first);
    let to = object_length.min(chunk_start(last).saturating_add(CHUNK + TAG as u64)) - 1;
    (from, to)
}

/// Where chunk `j` lies in the answer to a window that starts at `from`, and how many sealed bytes it has.
fn chunk_in(object_length: u64, from: u64, j: u64) -> (usize, usize) {
    let start = chunk_start(j);
    let size = object_length.min(start.saturating_add(CHUNK + TAG as u64)) - start;
    ((start - from) as usize, size as usize)
}

/// The head of `o/<id_hex>`, whose list entry says `listed_size`: one ranged read of the first 2088 bytes, whose total must
/// be the length that size makes. The block must open under this phone's key, name this id and say this size.
pub fn head(reader: &CloudReader, id_hex: &str, listed_size: u64, fetch: &RangeFetch<'_>) -> Result<ChunkedObject, ChunkError> {
    let id = crate::library::rows::parse_id(id_hex).ok_or(ChunkError::Damaged)?;
    let total = format::object_length(KIND_ORIGINAL, listed_size).map_err(|_| ChunkError::Damaged)?;
    let answer = ask(fetch, 0, HEAD - 1)?;
    check(&answer, 0, HEAD - 1, total)?;
    parse(reader, id_hex, id, &answer.bytes, listed_size)
}

/// The head's checks: the header's kind, the block opened under this phone's key, this id, this size.
fn parse(reader: &CloudReader, id_hex: &str, id: [u8; ID], bytes: &[u8], listed_size: u64) -> Result<ChunkedObject, ChunkError> {
    let header = format::header_of(bytes).map_err(|_| ChunkError::Damaged)?;
    let salt = format::parse_header(&header, KIND_ORIGINAL).map_err(|_| ChunkError::Damaged)?;
    let json = reader.with_master(|m| gcb_core::container::open_meta(m, &id, bytes)).map_err(|_| ChunkError::Closed)?.map_err(|_| ChunkError::Damaged)?;
    let line = std::str::from_utf8(&json).map_err(|_| ChunkError::Damaged)?;
    let Line::Entry(block) = parse_line(line) else { return Err(ChunkError::Damaged) };
    if block.id != id_hex || block.size != listed_size {
        return Err(ChunkError::Damaged);
    }
    Ok(ChunkedObject { id_hex: id_hex.to_owned(), id, header, salt, size: block.size, block: *block })
}

/// Chunks `first` to `first + count - 1` (cut at the last chunk) of `obj`, in one ranged GET; each is opened and handed to
/// `sink` in order as (index, its plain bytes). A chunk that does not open ends the window there (`Damaged`); the chunks
/// before it were handed over.
pub fn window(reader: &CloudReader, obj: &ChunkedObject, first: u64, count: u32, fetch: &RangeFetch<'_>, sink: &mut dyn FnMut(u64, &[u8])) -> Result<(), ChunkError> {
    let chunks = obj.chunk_count();
    if first >= chunks || count == 0 {
        return Err(ChunkError::Damaged);
    }
    let last = (chunks - 1).min(first + u64::from(count) - 1);
    let key = reader.with_master(|m| gcb_core::keys::object_key(m, KIND_ORIGINAL, &obj.id, &obj.salt)).map_err(|_| ChunkError::Closed)?;
    let length = obj.object_length();
    let (from, to) = window_range(length, first, last);
    let answer = ask(fetch, from, to)?;
    check(&answer, from, to, length)?;
    for j in first..=last {
        let (at, size) = chunk_in(length, from, j);
        let sealed = answer.bytes.get(at..at + size).ok_or(ChunkError::BadAnswers)?;
        let plain = open_chunk(&key, obj, j, sealed)?;
        sink(j, &plain);
    }
    Ok(())
}

/// The one way a chunk is opened: its own counter `i`, the last flag only on the object's last chunk, the head's header and
/// id as associated data.
fn open_chunk(key: &[u8; 32], obj: &ChunkedObject, i: u64, sealed: &[u8]) -> Result<Zeroizing<Vec<u8>>, ChunkError> {
    let damaged = |_| ChunkError::Damaged;
    if obj.size == 0 {
        // The empty file is one empty chunk, the last.
        let mut out = Zeroizing::new(Vec::new());
        let mut o = gcb_core::container::Opener::new(key, KIND_ORIGINAL, &obj.header, &obj.id, 0).map_err(damaged)?;
        o.push(sealed, &mut out).map_err(damaged)?;
        o.finish().map_err(damaged)?;
        return Ok(out);
    }
    let a = i * CHUNK;
    let plan = gcb_core::container::plan_range(obj.size, a, (obj.size - 1).min(a + CHUNK - 1)).map_err(damaged)?;
    Ok(Zeroizing::new(gcb_core::container::decrypt_range(key, &obj.header, &obj.id, &plan, sealed).map_err(damaged)?))
}

/// An answer that may be read: a `206`, a `Content-Range` of exactly `[from, to]` of `total`, and exactly that many bytes. The
/// same range of another total is an object of another length than the list says (damage); anything else cannot be used.
pub fn check(answer: &RangedAnswer, from: u64, to: u64, total: u64) -> Result<(), ChunkError> {
    if answer.status != 206 {
        return Err(ChunkError::BadAnswers);
    }
    let range = answer.content_range.as_deref().unwrap_or("");
    if !gcb_core::container::content_range_is(range, from, to, total) {
        // A server answers a range of an object of another length clamped to what it holds, so the range differs too: that is
        // this object's damage, not a bucket that misreads ranges.
        return Err(match said_total(range) {
            Some(said) if said != total => ChunkError::Damaged,
            _ => ChunkError::BadAnswers,
        });
    }
    if answer.bytes.len() as u64 != to - from + 1 {
        return Err(ChunkError::BadAnswers);
    }
    Ok(())
}

/// The total of a `Content-Range` (`(?i)bytes +[0-9]+-[0-9]+/([0-9]+)`, the whole value), only to tell another length from
/// another range.
fn said_total(range: &str) -> Option<u64> {
    let v = range.trim_matches(' ');
    let unit = v.get(..5).filter(|u| u.eq_ignore_ascii_case("bytes"))?;
    let rest = v.get(unit.len()..)?;
    let nums = rest.trim_start_matches(' ');
    if nums.len() == rest.len() {
        return None;
    }
    let digits = |s: &str| !s.is_empty() && s.bytes().all(|c| c.is_ascii_digit());
    let (span, total) = nums.split_once('/')?;
    let (a, b) = span.split_once('-')?;
    if !digits(a) || !digits(b) || !digits(total) {
        return None;
    }
    total.parse().ok()
}

/// One ranged read: a 416 (nothing of the range is there) is an object shorter than the list says.
pub fn ask(fetch: &RangeFetch<'_>, from: u64, to: u64) -> Result<RangedAnswer, ChunkError> {
    let answer = fetch(from, to)?;
    if answer.status == 416 {
        return Err(ChunkError::Damaged);
    }
    Ok(answer)
}

/// A video's plain bytes by range (Kotlin `ChunkSource`), handed to the host's player as an object. Blocking: called on the
/// player's loading thread. One reading thread at a time: a read far from the window in flight abandons it.
pub trait ChunkSource: Send + Sync {
    /// The file's authenticated length (read from the object's own block once; later calls answer at once).
    fn open(&self) -> Result<u64, ChunkError>;
    /// Up to `len` bytes at `position`, never across a chunk's end; empty for `len` 0, `None` at the end of the file.
    fn read(&self, position: u64, len: u32) -> Result<Option<Vec<u8>>, ChunkError>;
    /// The viewer moved on: the connection closes and the decrypted chunks are let go. Never waits for the network.
    fn close(&self);
}

#[cfg(test)]
#[path = "chunks_tests.rs"]
mod tests;
