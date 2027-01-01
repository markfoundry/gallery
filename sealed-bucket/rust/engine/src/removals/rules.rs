//! Kotlin `RemovalRules`, `SkipWhy` and `Written` (spec/CLOUD_DELETE.md section 3.7; `vectors/lines2/writes.json` and
//! `putback.json`): what a writer writes for one id, decided from the lines of that id in a view read fresh and the
//! **writer clock**, which is the bucket's own (section 2.1), never the phone's. Pure: nothing here reaches a bucket or a
//! file. A tombstone is always later than every entry its writer saw, and an undo later than the tombstone, whatever any
//! phone's clock says.

use crate::entry::CloudEntry;
use crate::index_view::{IdView, Tombstone};

pub use crate::index_view::DAY_MS;

/// Why a writer wrote nothing for an id. Each is an end state, not a failure to try again.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum SkipWhy {
    /// The tombstone this row recorded is in the index and the id is still deleted: a row applied again after a kill.
    Written,
    /// The id is live again by an entry later than the tombstone: it was put back on another device.
    PutBackElsewhere,
    /// A delete of an id that is held or due already.
    AlreadyDeleted,
    /// The line's time would be at the end of the 64-bit range, where nothing could ever be written after it.
    AtMax,
    /// Another tombstone wins than the one the user saw (an "Erase now" or a delete on another device).
    Changed,
    /// "Erase now" of an id that is due and that this phone's purge did not keep: a new tombstone would only move its erase later.
    AlreadyDue,
    /// A put back of an id that is live.
    AlreadyLive,
    /// A put back of an id due for a day or more that this phone's purge did not keep.
    NotHeld,
    /// A put back of an id no entry names.
    NoEntry,
}

impl SkipWhy {
    /// The name the vectors spell it by (`putBackElsewhere`).
    pub fn name(self) -> &'static str {
        match self {
            SkipWhy::Written => "written",
            SkipWhy::PutBackElsewhere => "putBackElsewhere",
            SkipWhy::AlreadyDeleted => "alreadyDeleted",
            SkipWhy::AtMax => "atMax",
            SkipWhy::Changed => "changed",
            SkipWhy::AlreadyDue => "alreadyDue",
            SkipWhy::AlreadyLive => "alreadyLive",
            SkipWhy::NotHeld => "notHeld",
            SkipWhy::NoEntry => "noEntry",
        }
    }
}

/// An id is 64 characters of `0-9a-f` (Kotlin `Purge.isId`): nothing else is ever queued, recorded or made into a name.
pub fn is_id(id: &str) -> bool {
    id.len() == 64 && id.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
}

/// The phone's writer begins no put back in the last hour of the day the purge waits: a purge on another device may start
/// when that day ends, and a put back's thumbnail that lands between that purge's last look and its erase of the original
/// would not save it.
pub const PUT_BACK_MARGIN_MS: i64 = 3_600_000;

/// A tombstone stops two below the largest time, so that a put back after it still fits.
fn tombstone_at(at: i64) -> Option<i64> {
    (at < i64::MAX - 1).then_some(at)
}

/// An entry stops one below it: a line at the end could never be beaten, so never undone.
fn entry_at(at: i64) -> Option<i64> {
    (at < i64::MAX).then_some(at)
}

/// `a + b`, stopping at the largest time (both are 0 or more).
fn plus(a: i64, b: i64) -> i64 {
    if a > i64::MAX - b { i64::MAX } else { a + b }
}

fn after(at: i64) -> i64 {
    plus(at, 1)
}

fn same(t: &Tombstone, seen: Option<&Tombstone>) -> bool {
    seen.is_some_and(|s| t.at_ms == s.at_ms && t.purge_after_ms == s.purge_after_ms)
}

/// A delete of `id` with a hold of `hold_days` (0: "Erase those within a day", due as soon as it is written). `wrote`: the
/// tombstone this request recorded before an earlier try, when there was one. A delete writes a tombstone or nothing.
pub fn delete(x: &IdView, id: &str, clock_ms: i64, hold_days: u32, wrote: Option<&Tombstone>) -> Result<Tombstone, SkipWhy> {
    if let Some(w) = wrote {
        if x.tombstones.iter().any(|t| t.at_ms == w.at_ms && t.purge_after_ms == w.purge_after_ms) {
            return Err(if x.deleted() { SkipWhy::Written } else { SkipWhy::PutBackElsewhere });
        }
    }
    if x.deleted() {
        return Err(SkipWhy::AlreadyDeleted);
    }
    let at = tombstone_at(x.latest_entry_at.map_or(clock_ms, |g| clock_ms.max(after(g)))).ok_or(SkipWhy::AtMax)?;
    let mut pa = at;
    for _ in 0..hold_days {
        pa = plus(pa, DAY_MS);
    }
    Ok(Tombstone { id: id.to_owned(), at_ms: at, purge_after_ms: pa })
}

/// "Erase now" over the tombstone the user `seen`; `kept`: this phone's purge kept the id under that tombstone.
pub fn erase_now(x: &IdView, id: &str, clock_ms: i64, seen: Option<&Tombstone>, kept: bool) -> Result<Tombstone, SkipWhy> {
    let Some(t) = x.tombstone.as_ref().filter(|_| x.deleted()) else { return Err(SkipWhy::PutBackElsewhere) };
    if !same(t, seen) {
        return Err(SkipWhy::Changed);
    }
    if t.purge_after_ms <= clock_ms && !kept {
        return Err(SkipWhy::AlreadyDue);
    }
    let at = tombstone_at(clock_ms.max(after(t.at_ms))).ok_or(SkipWhy::AtMax)?;
    Ok(Tombstone { id: id.to_owned(), at_ms: at, purge_after_ms: at })
}

/// A put back of an id under `t` can still be begun at `clock_ms`: the id is held, or due for less than a day less
/// `margin_ms` (the day the purge waits, so no purge can have started on it). `clock - pa` is taken only after
/// `clock >= pa`, so it cannot overflow.
pub fn in_time(t: &Tombstone, clock_ms: i64, margin_ms: i64) -> bool {
    t.purge_after_ms > clock_ms || clock_ms - t.purge_after_ms < DAY_MS - margin_ms
}

/// A put back over the tombstone the user `seen`: of a held id, of one due for less than a day (`in_time`; `margin_ms` is
/// what a writer stops short of that day by), or of a due one this phone `kept` (its purge left it alone, or it has held it
/// back for this very put back). The entry to write: the entry shown, every field as it was except its time.
pub fn put_back(x: &IdView, clock_ms: i64, seen: Option<&Tombstone>, kept: bool, margin_ms: i64) -> Result<CloudEntry, SkipWhy> {
    let Some(t) = x.tombstone.as_ref().filter(|_| x.deleted()) else { return Err(SkipWhy::AlreadyLive) };
    if !same(t, seen) {
        return Err(SkipWhy::Changed);
    }
    if !in_time(t, clock_ms, margin_ms) && !kept {
        return Err(SkipWhy::NotHeld);
    }
    let entry = x.entry.as_ref().ok_or(SkipWhy::NoEntry)?;
    let at = entry_at(clock_ms.max(after(t.at_ms))).ok_or(SkipWhy::AtMax)?;
    Ok(CloudEntry { at_ms: at, ..entry.clone() })
}

/// The time of any other entry written for an id (an upload): the phone's own, as in version 1, when no tombstone names the
/// id; later than the greatest tombstone when one does. `None`: no bucket time, or it would be at the end of the range,
/// and nothing is written.
pub fn upload_at(x: &IdView, phone_ms: i64, clock_ms: Option<i64>) -> Option<i64> {
    let Some(last) = x.tombstones.iter().map(|t| t.at_ms).max() else { return Some(phone_ms) };
    entry_at(clock_ms?.max(after(last)))
}

/// What a put back's look at its two objects says (section 5.2, step 4; `vectors/lines2/putback.json`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Check {
    Go,
    Done,
    Retry,
    CopyBack,
    Erased,
    Hide,
    EmptyThumb,
}

impl Check {
    pub fn name(self) -> &'static str {
        match self {
            Check::Go => "go",
            Check::Done => "done",
            Check::Retry => "retry",
            Check::CopyBack => "copyBack",
            Check::Erased => "erased",
            Check::Hide => "hide",
            Check::EmptyThumb => "emptyThumb",
        }
    }
}

/// `original` and `thumb`: the status a look at `o/<id>` and `t/<id>` answered (200, 404, or anything else, which decides
/// nothing). `before`: before anything is written, or after the entry was. `version_left`: the bucket keeps a data version
/// of the original that can be copied back.
pub fn check(before: bool, original: u16, thumb: u16, version_left: bool) -> Check {
    let known = |status: u16| status == 200 || status == 404;
    if !known(original) {
        return Check::Retry;
    }
    if original == 404 {
        return if version_left {
            Check::CopyBack
        } else if before {
            Check::Erased
        } else {
            Check::Hide
        };
    }
    if !known(thumb) {
        return Check::Retry;
    }
    if thumb == 404 {
        return Check::EmptyThumb;
    }
    if before { Check::Go } else { Check::Done }
}
