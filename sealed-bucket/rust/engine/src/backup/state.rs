//! Kotlin `CloudState`: what a cloud destination keeps on the phone between runs besides the ledger (`cloud-state.json` in
//! `Host.keep`, nothing in it a secret): the multipart uploads this phone began and has not finished, when the index was last
//! checked against the bucket, the number the next index segment gets, what the last check found lost or damaged, and how many
//! runs in a row could not reach the bucket. Written as Android's `org.json` writes it (the same keys in the same order, `/`
//! escaped), so a phone that moves from the Kotlin core keeps its file and the Kotlin core reads this one. `format` is the
//! highest marker version this device saw (Kotlin `sawFormat`): a repair of the marker never writes a lower one.

use crate::ports::{PortError, Store};
use gcb_core::json::{self, Value};
use gcb_core::repo::MARKER_MAX;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

pub const FILE: &str = "cloud-state.json";

static LOSS_CHANGES: AtomicU64 = AtomicU64::new(0);

/// Counts every change of the list of lost files (`lost_ids`) written in this process, whichever instance wrote it (Kotlin
/// `CloudState.lossChanges`): what shows which files are backed up reads the list again when it moves. A count only.
pub fn loss_changes() -> u64 {
    LOSS_CHANGES.load(Ordering::SeqCst)
}

fn loss_changed() {
    LOSS_CHANGES.fetch_add(1, Ordering::SeqCst);
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Inner {
    /// `name uploadId` and, after failed aborts, `name uploadId tries`, in the order added.
    uploads: Vec<String>,
    reconciled: i64,
    seq: i32,
    seq_known: bool,
    lost: Vec<String>,
    damaged: i32,
    unreachable: i32,
    /// The highest version this device saw the repository's marker say (0: none yet).
    format: i32,
    adopt_from: String,
}

impl Default for Inner {
    fn default() -> Inner {
        Inner { uploads: Vec::new(), reconciled: 0, seq: 1, seq_known: false, lost: Vec::new(), damaged: 0, unreachable: 0, format: 0, adopt_from: String::new() }
    }
}

/// The state file of one destination. `keep` `None`: nothing is kept (a test that needs no file). Safe from several threads.
pub struct CloudState {
    keep: Option<Arc<dyn Store>>,
    stamp: Option<String>,
    inner: Mutex<Option<Inner>>,
}

/// A long as `optLong` reads it: a whole number, or a number written as a fraction or a string (cut toward zero); else `dflt`.
fn opt_long(o: &Value, key: &str, dflt: i64) -> i64 {
    match o.get(key) {
        Some(Value::Int(n)) => *n,
        Some(Value::Num(s)) | Some(Value::Str(s)) => s.trim().parse::<f64>().ok().filter(|f| f.is_finite()).map_or(dflt, |f| f as i64),
        _ => dflt,
    }
}

/// `optInt`: an int, a long cut to 32 bits as Java does.
fn opt_int(o: &Value, key: &str, dflt: i32) -> i32 {
    opt_long(o, key, i64::from(dflt)) as i32
}

fn opt_string(o: &Value, key: &str) -> String {
    match o.get(key) {
        Some(Value::Str(s)) => s.clone(),
        Some(Value::Int(n)) => n.to_string(),
        Some(Value::Bool(b)) => b.to_string(),
        _ => String::new(),
    }
}

/// `getString` of each element: a string array, or the file is damaged (Kotlin's JSONException).
fn strings(o: &Value, key: &str) -> Option<Vec<String>> {
    match o.get(key) {
        None | Some(Value::Null) => Some(Vec::new()),
        Some(Value::Arr(a)) => a.iter().map(|v| if let Value::Str(s) = v { Some(s.clone()) } else { None }).collect(),
        Some(_) => Some(Vec::new()),
    }
}

/// A JSON string as Android's `JSONStringer` writes it (`entry::quote`, shared with the entry codec).
pub(crate) fn push_json_string(out: &mut String, s: &str) {
    out.push_str(&crate::entry::quote(s));
}

fn push_strings(out: &mut String, items: &[String]) {
    out.push('[');
    for (i, s) in items.iter().enumerate() {
        if i > 0 {
            out.push(',');
        }
        push_json_string(out, s);
    }
    out.push(']');
}

fn is_upload(entry: &str, name: &str, upload_id: &str) -> bool {
    let p: Vec<&str> = entry.split(' ').collect();
    p.len() >= 2 && p[0] == name && p[1] == upload_id
}

impl CloudState {
    pub fn new(keep: Option<Arc<dyn Store>>, stamp: Option<String>) -> CloudState {
        CloudState { keep, stamp, inner: Mutex::new(None) }
    }

    /// A state that keeps nothing (Kotlin `CloudState(null)`).
    pub fn memory() -> CloudState {
        CloudState::new(None, None)
    }

    fn read(&self) -> Inner {
        let mut s = Inner::default();
        let Some(keep) = &self.keep else { return s };
        let Ok(Some(bytes)) = keep.read(FILE.to_owned()) else { return s };
        // A damaged file is a new one: the upload list is a convenience (the next run lists the bucket's own), the index is checked again.
        let Ok(o @ Value::Obj(_)) = json::parse_bytes(&bytes) else { return s };
        // A file written for another repository or place (the destination changed under a run still writing) is not this one's.
        if let Some(stamp) = &self.stamp {
            if &opt_string(&o, "stamp") != stamp {
                return s;
            }
        }
        let (Some(uploads), Some(lost)) = (strings(&o, "uploads"), strings(&o, "lost")) else { return Inner::default() };
        for u in uploads {
            if !s.uploads.contains(&u) {
                s.uploads.push(u);
            }
        }
        for l in lost {
            if !s.lost.contains(&l) {
                s.lost.push(l);
            }
        }
        s.reconciled = opt_long(&o, "reconciledAt", 0);
        s.seq = opt_int(&o, "nextSeq", 1).max(1);
        s.seq_known = o.get("nextSeq").is_some();
        s.damaged = opt_int(&o, "damaged", 0);
        s.unreachable = opt_int(&o, "unreachable", 0).max(0);
        s.format = opt_int(&o, "format", 0).clamp(0, MARKER_MAX);
        s.adopt_from = opt_string(&o, "adoptFrom");
        s
    }

    /// The file's bytes, keys in the order Kotlin puts them (Android's `JSONObject` keeps that order).
    fn encode(&self, s: &Inner) -> Vec<u8> {
        let mut out = String::from("{\"uploads\":");
        push_strings(&mut out, &s.uploads);
        out.push_str(&format!(",\"reconciledAt\":{}", s.reconciled));
        // The number is written only once it is known: a file that says 1 for a number nobody worked out would be believed after a restart.
        if s.seq_known {
            out.push_str(&format!(",\"nextSeq\":{}", s.seq));
        }
        out.push_str(",\"lost\":");
        push_strings(&mut out, &s.lost);
        out.push_str(&format!(",\"damaged\":{},\"unreachable\":{},\"format\":{},\"adoptFrom\":", s.damaged, s.unreachable, s.format));
        push_json_string(&mut out, &s.adopt_from);
        if let Some(stamp) = &self.stamp {
            out.push_str(",\"stamp\":");
            push_json_string(&mut out, stamp);
        }
        out.push('}');
        out.into_bytes()
    }

    fn save(&self, s: &Inner) -> Result<(), PortError> {
        match &self.keep {
            Some(keep) => keep.replace(FILE.to_owned(), self.encode(s)),
            None => Ok(()),
        }
    }

    fn lock(&self) -> MutexGuard<'_, Option<Inner>> {
        let mut g = self.inner.lock().unwrap_or_else(PoisonError::into_inner);
        if g.is_none() {
            *g = Some(self.read());
        }
        g
    }

    fn with<T>(&self, f: impl FnOnce(&mut Inner) -> T) -> T {
        let mut g = self.lock();
        let s = g.get_or_insert_with(Inner::default);
        f(s)
    }

    /// Changes the state and saves it when `f` says it changed.
    fn change(&self, f: impl FnOnce(&mut Inner) -> bool) -> Result<(), PortError> {
        let mut g = self.lock();
        let s = g.get_or_insert_with(Inner::default);
        if f(s) { self.save(s) } else { Ok(()) }
    }

    pub fn add(&self, name: &str, upload_id: &str) -> Result<(), PortError> {
        self.change(|s| {
            let e = format!("{name} {upload_id}");
            if !s.uploads.contains(&e) {
                s.uploads.push(e);
            }
            true
        })
    }

    pub fn remove(&self, name: &str, upload_id: &str) -> Result<(), PortError> {
        self.change(|s| {
            let before = s.uploads.len();
            s.uploads.retain(|e| !is_upload(e, name, upload_id));
            s.uploads.len() != before
        })
    }

    /// The uploads this phone began and has not finished: object name and upload id.
    pub fn all(&self) -> Vec<(String, String)> {
        self.with(|s| {
            s.uploads
                .iter()
                .map(|e| {
                    let mut p = e.split(' ');
                    (p.next().unwrap_or_default().to_owned(), p.next().unwrap_or_default().to_owned())
                })
                .collect()
        })
    }

    /// An abort of this upload failed in a way that may pass: counts it with the entry and answers the tries so far (0: not ours).
    pub fn abort_failed(&self, name: &str, upload_id: &str) -> Result<u32, PortError> {
        let mut tries = 0;
        self.change(|s| {
            let Some(at) = s.uploads.iter().position(|e| is_upload(e, name, upload_id)) else { return false };
            let old = s.uploads.remove(at);
            tries = old.split(' ').nth(2).and_then(|t| t.parse::<u32>().ok()).unwrap_or(0) + 1;
            s.uploads.push(format!("{name} {upload_id} {tries}"));
            true
        })?;
        Ok(tries)
    }

    /// When the index was last checked against the bucket's objects (0: never).
    pub fn reconciled_at_ms(&self) -> i64 {
        self.with(|s| s.reconciled)
    }

    /// Records a check. One that left objects to adopt is not marked done and keeps `adopted_up_to`, where the next one goes on.
    pub fn set_reconciled(&self, at_ms: i64, next_seq: i32, new_lost: &[String], new_damaged: i32, done: bool, adopted_up_to: &str) -> Result<(), PortError> {
        let mut moved = false;
        self.change(|s| {
            if done {
                s.reconciled = at_ms;
            }
            s.adopt_from = if done { String::new() } else { adopted_up_to.to_owned() };
            s.seq = s.seq.max(next_seq);
            s.seq_known = true;
            let next = dedup(new_lost);
            // The same files in another order are the same list (Kotlin compares sets).
            moved = next.len() != s.lost.len() || next.iter().any(|i| !s.lost.contains(i));
            s.lost = next;
            s.damaged = new_damaged;
            true
        })?;
        // Only once it is written, as Kotlin: a list that could not be saved did not move.
        if moved {
            loss_changed();
        }
        Ok(())
    }

    /// The object id the last unfinished check stopped at; empty: from the start.
    pub fn adopted_up_to(&self) -> String {
        self.with(|s| s.adopt_from.clone())
    }

    /// The bucket was found wiped or replaced: segments are numbered again from what it holds now.
    pub fn restart_sequence(&self) -> Result<(), PortError> {
        self.change(|s| {
            s.seq = 1;
            s.seq_known = false;
            s.damaged = 0;
            s.adopt_from.clear();
            true
        })
    }

    /// The index is checked against the bucket at the next chance.
    pub fn clear_reconciled(&self) -> Result<(), PortError> {
        self.change(|s| {
            if s.reconciled == 0 {
                return false;
            }
            s.reconciled = 0;
            true
        })
    }

    /// Ids the last check found missing and not put right since.
    pub fn lost_ids(&self) -> Vec<String> {
        self.with(|s| s.lost.clone())
    }

    pub fn damaged_segments(&self) -> i32 {
        self.with(|s| s.damaged)
    }

    pub fn set_loss(&self, ids: &[String], damaged_segments: i32) -> Result<(), PortError> {
        let mut same = true;
        self.change(|s| {
            // Kotlin's own test, as it is written: the counts as given, then every id held.
            same = s.lost.len() == ids.len() && ids.iter().all(|i| s.lost.contains(i));
            if same && s.damaged == damaged_segments {
                return false;
            }
            s.lost = dedup(ids);
            s.damaged = damaged_segments;
            true
        })?;
        // The same files, or only another count of damaged parts, is no change of the list.
        if !same {
            loss_changed();
        }
        Ok(())
    }

    /// The sequence number the next index segment gets.
    pub fn next_seq(&self) -> i32 {
        self.with(|s| s.seq)
    }

    /// Whether the number is worth using (the bucket's own segments were looked at).
    pub fn seq_known(&self) -> bool {
        self.with(|s| s.seq_known)
    }

    pub fn set_next_seq(&self, n: i32) -> Result<(), PortError> {
        self.change(|s| {
            s.seq = s.seq.max(n);
            s.seq_known = true;
            true
        })
    }

    /// The highest version this device saw the repository's marker say (0: none yet). A repair never writes a lower one
    /// (spec/CLOUD_DELETE.md section 4).
    pub fn format(&self) -> i32 {
        self.with(|s| s.format)
    }

    /// Kotlin `sawFormat`: kept only when it is higher than what is kept and a version this build knows.
    pub fn saw_format(&self, version: i32) -> Result<(), PortError> {
        self.change(|s| {
            if version <= s.format || version > MARKER_MAX {
                return false;
            }
            s.format = version;
            true
        })
    }

    /// What was read is given up: the next question reads the file again. For a holder that outlives other work on the
    /// same file, called with that work shut out, so that it never saves what it read before over what was saved since.
    pub fn reopen(&self) {
        self.inner.lock().unwrap_or_else(PoisonError::into_inner).take();
    }

    /// Runs in a row that ended without reaching the bucket and without copying a file.
    pub fn unreachable_runs(&self) -> i32 {
        self.with(|s| s.unreachable)
    }

    /// Keeps `runs` and answers it, even when it could not be saved (held in memory for this process).
    pub fn set_unreachable_runs(&self, runs: i32) -> i32 {
        let _ = self.change(|s| {
            if s.unreachable == runs {
                return false;
            }
            s.unreachable = runs;
            true
        });
        runs
    }
}

fn dedup(ids: &[String]) -> Vec<String> {
    let mut out: Vec<String> = Vec::with_capacity(ids.len());
    for i in ids {
        if !out.contains(i) {
            out.push(i.clone());
        }
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit::MemStore;

    fn keep() -> Arc<MemStore> {
        Arc::new(MemStore::new())
    }

    fn state(k: &Arc<MemStore>, stamp: Option<&str>) -> CloudState {
        CloudState::new(Some(k.clone() as Arc<dyn Store>), stamp.map(str::to_owned))
    }

    #[test]
    fn writes_what_android_org_json_writes() {
        let k = keep();
        let s = state(&k, Some("ab12"));
        s.add("o/aa", "u1").unwrap();
        assert_eq!(String::from_utf8(k.get(FILE).unwrap()).unwrap(), r#"{"uploads":["o\/aa u1"],"reconciledAt":0,"lost":[],"damaged":0,"unreachable":0,"format":0,"adoptFrom":"","stamp":"ab12"}"#);
        s.set_reconciled(5, 3, &["x1".to_owned()], 2, false, "o9").unwrap();
        assert_eq!(
            String::from_utf8(k.get(FILE).unwrap()).unwrap(),
            r#"{"uploads":["o\/aa u1"],"reconciledAt":0,"nextSeq":3,"lost":["x1"],"damaged":2,"unreachable":0,"format":0,"adoptFrom":"o9","stamp":"ab12"}"#
        );
    }

    #[test]
    fn reads_a_file_the_kotlin_core_wrote() {
        let k = keep();
        let kotlin = r#"{"uploads":["o\/aa u1","o\/bb u2 3"],"reconciledAt":1700000000000,"nextSeq":7,"lost":["id1"],"damaged":1,"unreachable":2,"format":2,"adoptFrom":"cc","stamp":"s1"}"#;
        k.replace(FILE.to_owned(), kotlin.as_bytes().to_vec()).unwrap();
        let s = state(&k, Some("s1"));
        assert_eq!(s.all(), vec![("o/aa".to_owned(), "u1".to_owned()), ("o/bb".to_owned(), "u2".to_owned())]);
        assert_eq!((s.reconciled_at_ms(), s.next_seq(), s.seq_known(), s.damaged_segments(), s.unreachable_runs()), (1_700_000_000_000, 7, true, 1, 2));
        assert_eq!((s.lost_ids(), s.adopted_up_to(), s.format()), (vec!["id1".to_owned()], "cc".to_owned(), 2));
        // Written back unchanged, byte for byte.
        s.set_next_seq(7).unwrap();
        assert_eq!(k.get(FILE).unwrap(), kotlin.as_bytes());
    }

    #[test]
    fn the_highest_format_seen_is_kept_and_never_goes_down() {
        let k = keep();
        let s = state(&k, None);
        assert_eq!(s.format(), 0, "none yet");
        s.saw_format(1).unwrap();
        s.saw_format(2).unwrap();
        s.saw_format(1).unwrap();
        s.saw_format(3).unwrap();
        assert_eq!(s.format(), 2, "never lower, and never a version this build does not know");
        assert_eq!(state(&k, None).format(), 2, "kept in the file");
        // A file of a build before the field reads as none; one that says more than this build knows is held to it.
        for (text, want) in [(r#"{"uploads":[],"reconciledAt":0,"lost":[],"damaged":0,"unreachable":0,"adoptFrom":""}"#, 0), (r#"{"format":9}"#, 2), (r#"{"format":-4}"#, 0)] {
            k.replace(FILE.to_owned(), text.as_bytes().to_vec()).unwrap();
            assert_eq!(state(&k, None).format(), want, "{text}");
        }
    }

    #[test]
    fn a_reopened_state_reads_what_was_saved_since() {
        let k = keep();
        let held = state(&k, None);
        assert_eq!(held.next_seq(), 1);
        let other = state(&k, None);
        other.set_next_seq(9).unwrap();
        other.saw_format(2).unwrap();
        assert_eq!((held.next_seq(), held.format()), (1, 0), "what it read before");
        held.reopen();
        assert_eq!((held.next_seq(), held.format()), (9, 2));
        held.add("o/aa", "u1").unwrap();
        assert_eq!((state(&k, None).next_seq(), state(&k, None).format()), (9, 2), "its next save does not undo the other's");
    }

    #[test]
    fn a_file_of_another_stamp_or_damaged_is_a_new_one() {
        let k = keep();
        state(&k, Some("s1")).add("o/aa", "u1").unwrap();
        assert!(state(&k, Some("s2")).all().is_empty());
        assert_eq!(state(&k, Some("s1")).all().len(), 1);
        k.replace(FILE.to_owned(), b"{not json".to_vec()).unwrap();
        let s = state(&k, Some("s1"));
        assert!(s.all().is_empty());
        assert!(!s.seq_known());
        assert_eq!(s.next_seq(), 1);
    }

    #[test]
    fn the_number_is_unknown_until_set_and_never_goes_down() {
        let k = keep();
        let s = state(&k, None);
        assert!(!s.seq_known());
        s.set_next_seq(5).unwrap();
        s.set_next_seq(3).unwrap();
        assert_eq!(state(&k, None).next_seq(), 5);
        assert!(state(&k, None).seq_known());
        s.restart_sequence().unwrap();
        let again = state(&k, None);
        assert_eq!((again.next_seq(), again.seq_known()), (1, false));
    }

    #[test]
    fn abort_failures_are_counted_with_the_entry() {
        let k = keep();
        let s = state(&k, None);
        s.add("o/aa", "u1").unwrap();
        assert_eq!(s.abort_failed("o/aa", "u1").unwrap(), 1);
        assert_eq!(state(&k, None).abort_failed("o/aa", "u1").unwrap(), 2);
        assert_eq!(s.abort_failed("o/zz", "u9").unwrap(), 0);
        let s = state(&k, None);
        assert_eq!(s.all(), vec![("o/aa".to_owned(), "u1".to_owned())]);
        s.remove("o/aa", "u1").unwrap();
        assert!(state(&k, None).all().is_empty());
    }

    #[test]
    fn an_unfinished_check_keeps_where_it_stopped_and_is_not_done() {
        let k = keep();
        let s = state(&k, None);
        s.set_reconciled(100, 2, &[], 0, false, "abc").unwrap();
        assert_eq!((s.reconciled_at_ms(), s.adopted_up_to()), (0, "abc".to_owned()));
        s.set_reconciled(200, 2, &[], 0, true, "zzz").unwrap();
        assert_eq!((s.reconciled_at_ms(), s.adopted_up_to()), (200, String::new()));
        s.clear_reconciled().unwrap();
        assert_eq!(state(&k, None).reconciled_at_ms(), 0);
    }

    #[test]
    fn unreachable_runs_are_answered_even_when_not_saved() {
        let k = keep();
        let s = state(&k, None);
        k.broken.store(true, std::sync::atomic::Ordering::SeqCst);
        assert_eq!(s.set_unreachable_runs(3), 3);
        assert_eq!(s.unreachable_runs(), 3);
        k.broken.store(false, std::sync::atomic::Ordering::SeqCst);
        assert_eq!(state(&k, None).unreachable_runs(), 0);
    }

    #[test]
    fn loss_is_saved_only_when_it_changed() {
        let k = keep();
        let s = state(&k, None);
        s.set_loss(&["a".to_owned()], 1).unwrap();
        let before = k.list(String::new()).unwrap()[0].modified_ms;
        s.set_loss(&["a".to_owned()], 1).unwrap();
        assert_eq!(k.list(String::new()).unwrap()[0].modified_ms, before);
        assert_eq!(state(&k, None).lost_ids(), vec!["a".to_owned()]);
    }

    #[test]
    fn controls_are_escaped_as_android_does() {
        let mut out = String::new();
        push_json_string(&mut out, "a\"b\\c/d\te\u{1}");
        assert_eq!(out, r#""a\"b\\c\/d\te\u0001""#);
    }
}
