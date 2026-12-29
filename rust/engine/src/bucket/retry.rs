//! The waits of a bucket call (Kotlin `S3Client`'s back-off and `ThrottleGate`): how long a retryable answer waits before it
//! goes again, and the one "not before" time a 429 or 503 sets for every request of a client (docs/CLOUD_BACKUP.md 13.11).

use crate::ports::Response;
use std::sync::atomic::{AtomicI64, Ordering};

/// The longest wait between two tries, and the longest `Retry-After` believed.
pub const MAX_WAIT_S: u64 = 64;

/// The wait before try `attempt + 1`: 1, 2, 4 ... seconds, at most 64.
pub fn backoff_ms(attempt: u32) -> u64 {
    (1u64 << (attempt.saturating_sub(1)).min(6)).min(MAX_WAIT_S) * 1000
}

/// The bucket's own `Retry-After` in whole seconds (0 to 64), as ms.
pub fn retry_after_ms(r: &Response) -> Option<u64> {
    r.header("Retry-After")?.trim().parse::<u64>().ok().filter(|s| *s <= MAX_WAIT_S).map(|s| s * 1000)
}

/// The one "not before" time of a client's requests: a bucket that asks for less (a 429, a 503) is asking it of the phone,
/// not of one request, so every upload of the run waits. Times are the caller's clock; the caller does the waiting.
#[derive(Default)]
pub struct ThrottleGate {
    not_before: AtomicI64,
}

impl ThrottleGate {
    /// Holds every request back for `ms` from `now` (never shortens a longer hold); answers how long from `now` it lasts.
    pub fn hold(&self, now: i64, ms: i64) -> i64 {
        let until = now.saturating_add(ms);
        self.not_before.fetch_max(until, Ordering::SeqCst).max(until) - now
    }

    /// How long a request must still wait at `now`; 0 or less: none.
    pub fn left_ms(&self, now: i64) -> i64 {
        self.not_before.load(Ordering::SeqCst) - now
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn nothing_waits_until_a_bucket_asks_for_less() {
        assert!(ThrottleGate::default().left_ms(5_000_000) <= 0);
    }

    #[test]
    fn a_hold_is_waited_out_by_everyone_and_counts_down_with_the_clock() {
        let gate = ThrottleGate::default();
        let mut clock = 5_000_000;
        assert_eq!(gate.hold(clock, 3_000), 3_000);
        assert_eq!(gate.left_ms(clock), 3_000);
        clock += 1_200;
        assert_eq!(gate.left_ms(clock), 1_800);
        clock += 1_800;
        assert_eq!(gate.left_ms(clock), 0);
    }

    #[test]
    fn a_shorter_hold_never_shortens_a_longer_one_and_a_longer_one_stretches_it() {
        let gate = ThrottleGate::default();
        let mut clock = 5_000_000;
        gate.hold(clock, 8_000);
        clock += 1_000;
        assert_eq!(gate.hold(clock, 2_000), 7_000, "the earlier answer asked for longer");
        assert_eq!(gate.left_ms(clock), 7_000);
        assert_eq!(gate.hold(clock, 16_000), 16_000);
        assert_eq!(gate.left_ms(clock), 16_000);
    }

    #[test]
    fn the_back_off_doubles_to_a_minute_and_a_retry_after_past_it_is_not_believed() {
        assert_eq!((1..=9).map(backoff_ms).collect::<Vec<_>>(), [1000, 2000, 4000, 8000, 16000, 32000, 64000, 64000, 64000]);
        let with = |v: &str| Response { headers: vec![crate::ports::Header::new("Retry-After", v)], ..Response::default() };
        assert_eq!(retry_after_ms(&with(" 30 ")), Some(30_000));
        assert_eq!(retry_after_ms(&with("0")), Some(0));
        assert_eq!(retry_after_ms(&with("65")), None);
        assert_eq!(retry_after_ms(&with("Wed, 21 Oct 2015 07:28:00 GMT")), None);
        assert_eq!(retry_after_ms(&Response::default()), None);
    }
}
