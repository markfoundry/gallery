//! Kotlin `BackupOutcome.kt`: `BackupFinish` and its codec (how a run's end is kept in the ledger, byte for byte as Kotlin
//! writes it on Android), and `BackupEndings` (what is shown, retried and counted).

use crate::backup::engine::BackupResult;
use crate::error::{BackupEnd, CloudWhy};
use gcb_core::json::{self, Value};

/// The minutes between the tries of a run that could not reach the bucket.
pub const CLOUD_RETRY_MINUTES: [u64; 6] = [2, 4, 8, 15, 15, 15];
/// How many times a run that lost its connection is run again before it says so.
pub const CLOUD_RETRIES: u32 = CLOUD_RETRY_MINUTES.len() as u32;

/// What the ledger keeps of a run's end. `free_at_end`: the room the destination had when it ended. `target`: not encoded.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupFinish {
    pub result: BackupResult,
    pub at_ms: i64,
    pub free_at_end: Option<i64>,
    pub shown: bool,
    pub target: String,
}

impl BackupFinish {
    pub fn new(result: BackupResult, at_ms: i64) -> BackupFinish {
        BackupFinish { result, at_ms, free_at_end: None, shown: false, target: String::new() }
    }

    /// Kotlin `shownIfWrittenAt`: this ending marked shown when it is the one written at `at_ms` and not shown yet.
    pub fn shown_if_written_at(&self, at_ms: i64) -> Option<BackupFinish> {
        (self.at_ms == at_ms && !self.shown).then(|| BackupFinish { shown: true, ..self.clone() })
    }
}

const CLOUD: [(CloudWhy, &str); 13] = [
    (CloudWhy::WrongKey, "wrong_key"),
    (CloudWhy::NoBucket, "no_bucket"),
    (CloudWhy::NoConnection, "no_connection"),
    (CloudWhy::NotAllowed, "not_allowed"),
    (CloudWhy::Full, "full"),
    (CloudWhy::WrongEndpoint, "wrong_endpoint"),
    (CloudWhy::WrongCode, "wrong_code"),
    (CloudWhy::NewerFormat, "newer_format"),
    (CloudWhy::NoSecrets, "no_secrets"),
    (CloudWhy::BadFolder, "bad_folder"),
    (CloudWhy::Clock, "clock"),
    (CloudWhy::BadRepository, "bad_repository"),
    (CloudWhy::UnverifiableEtag, "unverifiable_etag"),
];

/// The saved name of an end: renaming an end in the code must not change it, or an ending saved before reads as none.
pub fn kind_of(end: &BackupEnd) -> String {
    match end {
        BackupEnd::Complete => "complete".into(),
        BackupEnd::Stopped => "stopped".into(),
        BackupEnd::Refused { .. } => "refused".into(),
        BackupEnd::DriveFull => "drive_full".into(),
        BackupEnd::Unavailable => "unavailable".into(),
        BackupEnd::NoAccess => "no_access".into(),
        BackupEnd::Held => "vault".into(),
        BackupEnd::PhoneFull => "phone_full".into(),
        BackupEnd::ReadOnly => "read_only".into(),
        BackupEnd::NoLibraryAccess => "no_library".into(),
        BackupEnd::Cloud(why) => format!("cloud_{}", CLOUD.iter().find(|(w, _)| w == why).map_or("", |(_, n)| n)),
    }
}

fn end_of(kind: &str, needed: u64, free: u64) -> Option<BackupEnd> {
    Some(match kind {
        "complete" => BackupEnd::Complete,
        "stopped" => BackupEnd::Stopped,
        "refused" => BackupEnd::Refused { needed, free },
        "drive_full" => BackupEnd::DriveFull,
        "unavailable" => BackupEnd::Unavailable,
        "no_access" => BackupEnd::NoAccess,
        "vault" => BackupEnd::Held,
        "phone_full" => BackupEnd::PhoneFull,
        "read_only" => BackupEnd::ReadOnly,
        "no_library" => BackupEnd::NoLibraryAccess,
        _ => {
            let name = kind.strip_prefix("cloud_")?;
            BackupEnd::Cloud(CLOUD.iter().find(|(_, n)| *n == name)?.0)
        }
    })
}

/// Kotlin `BackupFinishCodec.encode`: the keys in the order Android's `JSONObject` keeps them.
pub fn encode(f: &BackupFinish) -> Vec<u8> {
    let r = &f.result;
    let mut o = String::from("{\"end\":");
    crate::backup::state::push_json_string(&mut o, &kind_of(&r.end));
    o.push_str(&format!(
        ",\"copied\":{},\"already\":{},\"failed\":{},\"bytes\":{},\"remaining\":{},\"skipped\":{},\"lost\":{},\"damaged\":{},\"dups\":{},\"dupBytes\":{},\"at\":{},\"seen\":{}",
        r.copied, r.already_there, r.failed, r.bytes, r.remaining, r.skipped, r.lost, r.damaged, r.duplicates, r.duplicate_bytes, f.at_ms, f.shown
    ));
    if let BackupEnd::Refused { needed, free } = r.end {
        o.push_str(&format!(",\"needed\":{needed},\"free\":{free}"));
    }
    if let Some(free) = f.free_at_end {
        o.push_str(&format!(",\"freeAtEnd\":{free}"));
    }
    o.push('}');
    o.into_bytes()
}

fn int(o: &Value, key: &str) -> Option<i64> {
    match o.get(key)? {
        Value::Int(n) => Some(*n),
        Value::Num(s) | Value::Str(s) => s.trim().parse::<f64>().ok().filter(|f| f.is_finite()).map(|f| f as i64),
        _ => None,
    }
}

/// Kotlin `getInt`: required; `optInt`: 0 when missing.
fn req(o: &Value, key: &str) -> Option<i64> {
    int(o, key)
}

fn opt(o: &Value, key: &str) -> i64 {
    int(o, key).unwrap_or(0)
}

fn count(n: i64) -> u32 {
    n.clamp(0, i64::from(u32::MAX)) as u32
}

/// Kotlin `BackupFinishCodec.decode`; `None` for anything that is not a finish (an end this build does not know included).
pub fn decode(bytes: &[u8], target: &str) -> Option<BackupFinish> {
    let o = json::parse_bytes(bytes).ok()?;
    let Some(Value::Str(kind)) = o.get("end") else { return None };
    let end = end_of(kind, opt(&o, "needed").max(0) as u64, opt(&o, "free").max(0) as u64)?;
    let result = BackupResult {
        end,
        copied: count(req(&o, "copied")?),
        already_there: count(req(&o, "already")?),
        failed: count(req(&o, "failed")?),
        bytes: req(&o, "bytes")?.max(0) as u64,
        remaining: count(req(&o, "remaining")?),
        skipped: count(opt(&o, "skipped")),
        lost: count(opt(&o, "lost")),
        damaged: count(opt(&o, "damaged")),
        duplicates: count(opt(&o, "dups")),
        duplicate_bytes: opt(&o, "dupBytes").max(0) as u64,
        // Kotlin's finish keeps no count of the files left out as deleted (`BackupFinishCodec` names none): a saved ending reads 0.
        removed: 0,
    };
    let at_ms = req(&o, "at")?;
    let free_at_end = match o.get("freeAtEnd") {
        None => None,
        Some(_) => Some(req(&o, "freeAtEnd")?),
    };
    let shown = matches!(o.get("seen"), Some(Value::Bool(true)));
    Some(BackupFinish { result, at_ms, free_at_end, shown, target: target.to_owned() })
}

/// Kotlin `BackupEndings.toShow`: a run the system stopped is run again, so it says nothing.
pub fn to_show(result: &BackupResult, cancelled_by_user: bool) -> Option<BackupResult> {
    (result.end != BackupEnd::Stopped || cancelled_by_user).then(|| result.clone())
}

fn no_connection(r: &BackupResult) -> bool {
    r.end == BackupEnd::Cloud(CloudWhy::NoConnection)
}

/// Kotlin `BackupEndings.unreachableAfter`: runs in a row that ended without reaching the bucket, this one included.
pub fn unreachable_after(before: u32, result: &BackupResult) -> u32 {
    if no_connection(result) {
        if result.copied > 0 { 1 } else { before + 1 }
    } else if result.end == BackupEnd::Stopped && result.copied == 0 {
        before
    } else {
        0
    }
}

/// Kotlin `cloudRetryMinutes`: minutes until the run is tried again, `None` when it is not (or the tries are used up).
pub fn cloud_retry_minutes(result: &BackupResult, unreachable: u32) -> Option<u64> {
    if !no_connection(result) {
        return None;
    }
    unreachable.checked_sub(1).and_then(|i| CLOUD_RETRY_MINUTES.get(i as usize).copied())
}

/// Kotlin `unreachableToKeep`: zero once the series is over, so the next press starts a new one.
pub fn unreachable_to_keep(result: &BackupResult, count: u32) -> u32 {
    if no_connection(result) && cloud_retry_minutes(result, count).is_none() { 0 } else { count }
}

/// What a worker does when its run has ended (Kotlin `BackupEndings.RunAfter`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RunAfter {
    Stopped,
    RetryQueued,
    RetryRefused,
    Show,
}

/// Kotlin `BackupEndings.afterRun`: a stopped worker queues nothing and shows no error.
pub fn after_run(result: &BackupResult, retry_in: Option<u64>, changed: bool, stopped: bool, queue: impl FnOnce(u64) -> bool) -> RunAfter {
    if result.end == BackupEnd::Stopped || (stopped && no_connection(result)) {
        return RunAfter::Stopped;
    }
    match retry_in {
        Some(m) if !changed => {
            if queue(m) { RunAfter::RetryQueued } else { RunAfter::RetryRefused }
        }
        _ => RunAfter::Show,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn result(end: BackupEnd, copied: u32, already: u32, failed: u32, bytes: u64, remaining: u32) -> BackupResult {
        BackupResult { end, copied, already_there: already, failed, bytes, remaining, ..BackupResult::default() }
    }

    fn ends() -> Vec<BackupEnd> {
        vec![
            BackupEnd::Complete,
            BackupEnd::Stopped,
            BackupEnd::Refused { needed: 12_000_000_000, free: 3_000_000_000 },
            BackupEnd::DriveFull,
            BackupEnd::Unavailable,
            BackupEnd::NoAccess,
            BackupEnd::Held,
            BackupEnd::PhoneFull,
            BackupEnd::ReadOnly,
            BackupEnd::NoLibraryAccess,
        ]
    }

    #[test]
    fn every_end_survives_being_saved_and_read() {
        for end in ends() {
            let f = BackupFinish { free_at_end: Some(77), shown: true, ..BackupFinish::new(BackupResult { skipped: 6, ..result(end, 4, 1, 2, 5_000, 3) }, 1_800_000_000_000) };
            assert_eq!(decode(&encode(&f), "saf:x"), Some(BackupFinish { target: "saf:x".into(), ..f }));
        }
    }

    #[test]
    fn the_saved_names_of_the_ends_stay_as_they_are() {
        let names: Vec<String> = ends().iter().map(kind_of).collect();
        assert_eq!(names, ["complete", "stopped", "refused", "drive_full", "unavailable", "no_access", "vault", "phone_full", "read_only", "no_library"]);
        let cloud: Vec<String> = CLOUD.iter().map(|(w, _)| kind_of(&BackupEnd::Cloud(*w))).collect();
        assert_eq!(
            cloud,
            [
                "cloud_wrong_key", "cloud_no_bucket", "cloud_no_connection", "cloud_not_allowed", "cloud_full", "cloud_wrong_endpoint", "cloud_wrong_code", "cloud_newer_format",
                "cloud_no_secrets", "cloud_bad_folder", "cloud_clock", "cloud_bad_repository", "cloud_unverifiable_etag",
            ]
        );
    }

    #[test]
    fn the_bytes_are_what_kotlin_writes() {
        let f = BackupFinish::new(BackupResult { duplicates: 2, duplicate_bytes: 9, ..result(BackupEnd::Refused { needed: 5, free: 1 }, 1, 0, 0, 3, 4) }, 77);
        assert_eq!(
            String::from_utf8(encode(&f)).unwrap(),
            r#"{"end":"refused","copied":1,"already":0,"failed":0,"bytes":3,"remaining":4,"skipped":0,"lost":0,"damaged":0,"dups":2,"dupBytes":9,"at":77,"seen":false,"needed":5,"free":1}"#
        );
    }

    #[test]
    fn the_cloud_ends_and_what_is_missing_survive_and_old_endings_read_as_none_lost() {
        for (why, _) in CLOUD {
            let f = BackupFinish::new(BackupResult { lost: 7, damaged: 3, ..result(BackupEnd::Cloud(why), 4, 1, 2, 5_000, 3) }, 1_800_000_000_000);
            assert_eq!(decode(&encode(&f), "cloud:h/b/"), Some(BackupFinish { target: "cloud:h/b/".into(), ..f }));
        }
        let old = String::from_utf8(encode(&BackupFinish::new(result(BackupEnd::Complete, 1, 0, 0, 1, 0), 1))).unwrap();
        let cut = old.replace(",\"lost\":0", "").replace(",\"damaged\":0", "");
        assert_eq!(decode(cut.as_bytes(), "x").unwrap().result.lost, 0);
        let cut = old.replace(",\"dups\":0", "").replace(",\"dupBytes\":0", "");
        assert_eq!(decode(cut.as_bytes(), "x").unwrap().result.duplicates, 0);
    }

    #[test]
    fn an_ending_is_shown_only_once_and_only_at_its_own_time() {
        let f = BackupFinish::new(result(BackupEnd::Complete, 1, 0, 0, 1, 0), 100);
        assert_eq!(f.shown_if_written_at(100), Some(BackupFinish { shown: true, ..f.clone() }));
        assert_eq!(f.shown_if_written_at(101), None);
        assert_eq!(BackupFinish { shown: true, ..f }.shown_if_written_at(100), None);
    }

    #[test]
    fn something_that_is_not_a_finish_reads_as_none() {
        assert_eq!(decode(b"not json", ""), None);
        assert_eq!(decode(br#"{"end":"something new","copied":1,"already":0,"failed":0,"bytes":0,"remaining":0,"at":1}"#, ""), None);
        assert_eq!(decode(br#"{"end":"complete"}"#, ""), None);
        assert_eq!(decode(&encode(&BackupFinish::new(result(BackupEnd::Complete, 1, 0, 0, 10, 0), 5)), "").unwrap().free_at_end, None);
    }

    #[test]
    fn a_run_the_system_stopped_says_nothing() {
        let stopped = result(BackupEnd::Stopped, 4, 0, 0, 100, 9);
        assert_eq!(to_show(&stopped, false), None);
        assert_eq!(to_show(&stopped, true), Some(stopped));
        let done = result(BackupEnd::Complete, 4, 0, 0, 100, 0);
        assert_eq!(to_show(&done, false), Some(done));
    }

    fn cloud_end(why: CloudWhy) -> BackupResult {
        result(BackupEnd::Cloud(why), 40, 0, 0, 5_000, 900)
    }

    #[test]
    fn a_run_that_could_not_reach_the_bucket_waits_short_bounded_waits_then_says_so() {
        let lost = BackupResult { copied: 0, ..cloud_end(CloudWhy::NoConnection) };
        let waits: Vec<Option<u64>> = (1..=CLOUD_RETRIES).map(|i| cloud_retry_minutes(&lost, i)).collect();
        assert_eq!(waits, [Some(2), Some(4), Some(8), Some(15), Some(15), Some(15)]);
        assert_eq!(cloud_retry_minutes(&lost, CLOUD_RETRIES + 1), None);
        assert_eq!(cloud_retry_minutes(&lost, 0), None);
        for (why, _) in CLOUD.iter().filter(|(w, _)| *w != CloudWhy::NoConnection) {
            assert_eq!(cloud_retry_minutes(&cloud_end(*why), 1), None);
        }
        for end in ends() {
            assert_eq!(cloud_retry_minutes(&result(end, 1, 0, 0, 1, 0), 1), None);
        }
    }

    #[test]
    fn the_count_grows_without_progress_and_starts_again_when_a_file_was_copied() {
        let none = BackupResult { copied: 0, ..cloud_end(CloudWhy::NoConnection) };
        let some = BackupResult { copied: 3, ..none.clone() };
        assert_eq!(unreachable_after(0, &none), 1);
        assert_eq!(unreachable_after(3, &none), 4);
        assert_eq!(unreachable_after(5, &some), 1);
        assert_eq!(unreachable_after(5, &result(BackupEnd::Complete, 2, 0, 0, 1, 0)), 0);
        assert_eq!(unreachable_after(5, &cloud_end(CloudWhy::WrongKey)), 0);
        assert_eq!(unreachable_after(5, &result(BackupEnd::Stopped, 0, 0, 0, 1, 9)), 5);
        assert_eq!(unreachable_after(5, &result(BackupEnd::Stopped, 4, 0, 0, 1, 9)), 0);
    }

    #[test]
    fn the_count_is_kept_while_tries_remain_and_starts_again_once_the_series_ended() {
        let none = BackupResult { copied: 0, ..cloud_end(CloudWhy::NoConnection) };
        for c in 1..=CLOUD_RETRIES {
            assert_eq!(unreachable_to_keep(&none, c), c);
        }
        assert_eq!(unreachable_to_keep(&none, CLOUD_RETRIES + 1), 0);
        assert_eq!(unreachable_to_keep(&cloud_end(CloudWhy::WrongKey), 3), 3);
    }

    #[test]
    fn a_stopped_worker_queues_nothing() {
        let off = BackupResult { copied: 0, ..cloud_end(CloudWhy::NoConnection) };
        assert_eq!(after_run(&result(BackupEnd::Stopped, 0, 0, 0, 0, 0), Some(2), false, false, |_| panic!("queued")), RunAfter::Stopped);
        assert_eq!(after_run(&off, Some(2), false, true, |_| panic!("queued")), RunAfter::Stopped);
        assert_eq!(after_run(&off, Some(2), false, false, |m| m == 2), RunAfter::RetryQueued);
        assert_eq!(after_run(&off, Some(2), false, false, |_| false), RunAfter::RetryRefused);
        assert_eq!(after_run(&off, Some(2), true, false, |_| true), RunAfter::Show);
        assert_eq!(after_run(&off, None, false, false, |_| true), RunAfter::Show);
    }
}
