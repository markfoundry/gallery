//! Kotlin `RestoreQueueLog`: the steps of a going restore queue, `cloud-restore.json.log`. A first line that names the log's
//! version and the generation of the queue file it follows, then one line a step (its number, the item's place and the item
//! as it is now; ids, a hidden row's address and byte counts, no name, folder or key). Each line is added whole and synced
//! before the step after it begins.
//!
//! Read with the file, never guessed at: a last line a kill cut short (no line end) did not happen, nor did a last line that
//! is no JSON object at all (a sector torn at power loss: the step after it never began); a log of another generation is one
//! the file has taken in already and is not read; and anything else that is not exactly a step of this queue (a newer log
//! version, a line before the last that does not parse, a name this build does not know, a number out of turn, another item
//! at that place) makes the whole queue unreadable.
//!
//! The bytes are Android's org.json's (keys in the order put). Lines are read with the strict `gcb_core::json`, as the queue
//! file is: what org.json's lenient reader would also take (unquoted names, a number in quotes) is no JSON here.

use crate::ports::Rng;
use crate::restore::queue::{item_json, item_of, QueueData, QueuedItem};
use crate::share::org_json::string as put_str;
use gcb_core::json::{self, Value};
use std::fmt::Write as _;

pub const SUFFIX: &str = ".log";
const VERSION: i64 = 1;
const HEAD: [&str; 2] = ["jv", "g"];
const STEP: [&str; 3] = ["n", "i", "item"];

/// A new generation: 8 random bytes as 16 hex digits. `None` when the host gave none (the queue is then saved whole).
pub fn new_generation(rng: &dyn Rng) -> Option<String> {
    let raw = rng.bytes(8).ok()?;
    (raw.len() == 8).then(|| gcb_core::to_hex(&raw))
}

/// Step `seq` (from 1) of generation `generation`: the item at `index` is now `item`. With the log's first line before it
/// when it is the `first`.
pub fn line(generation: &str, seq: u32, index: usize, item: &QueuedItem, first: bool) -> Vec<u8> {
    let mut o = String::with_capacity(320);
    if first {
        let _ = write!(o, "{{\"jv\":{VERSION},\"g\":");
        put_str(&mut o, generation);
        o.push_str("}\n");
    }
    let _ = write!(o, "{{\"n\":{seq},\"i\":{index},\"item\":");
    item_json(&mut o, item);
    o.push_str("}\n");
    o.into_bytes()
}

/// Line `n` as a JSON object. `Ok(None)` when it is the last line and is none: that save did not happen. Any other such
/// line is `Err`.
fn object(lines: &[&[u8]], n: usize) -> Result<Option<Value>, ()> {
    match json::parse_bytes(lines[n]) {
        Ok(v @ Value::Obj(_)) => Ok(Some(v)),
        _ if n + 1 == lines.len() => Ok(None),
        _ => Err(()),
    }
}

/// `o` has exactly the fields `names`.
fn fields(o: &Value, names: &[&str]) -> bool {
    matches!(o, Value::Obj(f) if f.len() == names.len()) && names.iter().all(|n| o.get(n).is_some())
}

fn int(o: &Value, key: &str) -> Option<i64> {
    match o.get(key)? {
        Value::Int(n) => Some(*n),
        _ => None,
    }
}

/// `whole` (the queue file, of generation `generation`) with the steps in `log` taken in order. `None` when the log is this
/// generation's and cannot be read as exactly that.
pub fn replay(whole: QueueData, generation: &str, log: &[u8]) -> Option<QueueData> {
    if generation.is_empty() {
        return Some(whole);
    }
    // Whole lines only: what follows the last line end is a step a kill cut short.
    let Some(end) = log.iter().rposition(|b| *b == b'\n') else { return Some(whole) };
    let lines: Vec<&[u8]> = log[..end].split(|b| *b == b'\n').collect();
    if lines[0].is_empty() {
        return Some(whole);
    }
    let Some(head) = object(&lines, 0).ok()? else { return Some(whole) };
    if !fields(&head, &HEAD) {
        return None;
    }
    let Some(Value::Str(g)) = head.get("g") else { return None };
    if g != generation {
        return Some(whole);
    }
    if int(&head, "jv") != Some(VERSION) {
        return None;
    }
    let mut items = whole.items;
    for n in 1..lines.len() {
        let Some(o) = object(&lines, n).ok()? else { break };
        if !fields(&o, &STEP) || int(&o, "n") != i64::try_from(n).ok() {
            return None;
        }
        let index = usize::try_from(int(&o, "i")?).ok()?;
        let item = item_of(o.get("item").filter(|v| matches!(v, Value::Obj(_)))?)?;
        let at = items.get_mut(index).filter(|i| i.id == item.id && i.size == item.size)?;
        *at = item;
    }
    Some(QueueData { items, ..whole })
}
