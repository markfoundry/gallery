//! Kotlin `BucketClock` (spec/CLOUD_DELETE.md section 2.1): the bucket's own time. It is the `Date` of the latest answer from
//! the bucket plus the time since on the host's elapsed clock (`Clock::elapsed_ms`, which keeps counting while the device
//! sleeps). `None` until an answer gave a `Date` that can be read: what needs this clock (a tombstone, a put back, a marker's
//! raise time, the purge) waits, and never takes the phone's in its place.

use crate::bucket::errors::days_from_civil;
use crate::ports::Clock;
use std::sync::{Arc, Mutex, PoisonError};

pub struct BucketClock {
    host: Arc<dyn Clock>,
    /// The `Date` last seen and the elapsed clock at that moment.
    seen: Mutex<Option<(i64, i64)>>,
}

impl BucketClock {
    pub fn new(host: Arc<dyn Clock>) -> BucketClock {
        BucketClock { host, seen: Mutex::new(None) }
    }

    /// An answer's `Date`, in Unix ms: the clock is that from now on.
    pub fn saw(&self, date_ms: i64) {
        let at = self.host.elapsed_ms();
        *self.seen.lock().unwrap_or_else(PoisonError::into_inner) = Some((date_ms, at));
    }

    /// The bucket's time now, or `None` when no answer has given one yet. An elapsed clock that went back adds nothing.
    pub fn now_ms(&self) -> Option<i64> {
        let seen = *self.seen.lock().unwrap_or_else(PoisonError::into_inner);
        seen.map(|(date, at)| date.saturating_add((self.host.elapsed_ms() - at).max(0)))
    }

    /// What a `Date` header says, read against the phone's year (only the two digit form needs it).
    pub(crate) fn date_of(&self, header: &str) -> Option<i64> {
        http_date(header, self.host.now_ms())
    }
}

const MONTHS: [&str; 12] = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"];

/// The rest of a text being read, from the left.
struct Cursor<'a>(&'a str);

impl<'a> Cursor<'a> {
    /// `min` to `max` characters that `is` accepts, as many as there are (what follows each run is a character it refuses).
    fn run(&mut self, min: usize, max: usize, is: fn(u8) -> bool) -> Option<&'a str> {
        let n = self.0.bytes().take(max).take_while(|b| is(*b)).count();
        if n < min {
            return None;
        }
        let (taken, rest) = self.0.split_at(n);
        self.0 = rest;
        Some(taken)
    }

    fn letters(&mut self, min: usize, max: usize) -> Option<&'a str> {
        self.run(min, max, |b| b.is_ascii_alphabetic())
    }

    fn number(&mut self, min: usize, max: usize) -> Option<i64> {
        self.run(min, max, |b| b.is_ascii_digit())?.parse().ok()
    }

    fn lit(&mut self, text: &str) -> Option<()> {
        self.0 = self.0.strip_prefix(text)?;
        Some(())
    }

    /// `hh:mm:ss`.
    fn time(&mut self) -> Option<(i64, i64, i64)> {
        let h = self.number(2, 2)?;
        self.lit(":")?;
        let m = self.number(2, 2)?;
        self.lit(":")?;
        Some((h, m, self.number(2, 2)?))
    }

    fn end(&self) -> Option<()> {
        self.0.is_empty().then_some(())
    }
}

pub(crate) fn days_in(year: i64, month: u32) -> i64 {
    match month {
        4 | 6 | 9 | 11 => 30,
        2 if year % 4 == 0 && (year % 100 != 0 || year % 400 == 0) => 29,
        2 => 28,
        _ => 31,
    }
}

/// Kotlin `BucketClock.at`: a date that exists (`LocalDateTime.of` refuses the 30th of February, hour 24, second 60) in UTC.
fn at(year: i64, month: &str, day: i64, (h, m, s): (i64, i64, i64)) -> Option<i64> {
    let mon = MONTHS.iter().position(|x| *x == month)? as u32 + 1;
    if day < 1 || day > days_in(year, mon) || h > 23 || m > 59 || s > 59 {
        return None;
    }
    Some((days_from_civil(year, mon, day as u32) * 86_400 + h * 3600 + m * 60 + s) * 1000)
}

/// `Sun, 06 Nov 1994 08:49:37 GMT` (the day in one or two digits).
fn fixdate(t: &str) -> Option<i64> {
    let mut c = Cursor(t);
    c.letters(3, 3)?;
    c.lit(", ")?;
    let day = c.number(1, 2)?;
    c.lit(" ")?;
    let mon = c.letters(3, 3)?;
    c.lit(" ")?;
    let year = c.number(4, 4)?;
    c.lit(" ")?;
    let time = c.time()?;
    c.lit(" GMT")?;
    c.end()?;
    at(year, mon, day, time)
}

/// `Sunday, 06-Nov-94 08:49:37 GMT`: the year of the last hundred that is not more than fifty ahead of `now_year` (RFC 9110).
fn rfc850(t: &str, now_year: i64) -> Option<i64> {
    let mut c = Cursor(t);
    c.letters(6, 9)?;
    c.lit(", ")?;
    let day = c.number(2, 2)?;
    c.lit("-")?;
    let mon = c.letters(3, 3)?;
    c.lit("-")?;
    let yy = c.number(2, 2)?;
    c.lit(" ")?;
    let time = c.time()?;
    c.lit(" GMT")?;
    c.end()?;
    let mut year = now_year - now_year % 100 + yy;
    if year > now_year + 50 {
        year -= 100;
    }
    at(year, mon, day, time)
}

/// `Sun Nov  6 08:49:37 1994`: the day in two places, the first a space or a digit.
fn asctime(t: &str) -> Option<i64> {
    let mut c = Cursor(t);
    c.letters(3, 3)?;
    c.lit(" ")?;
    let mon = c.letters(3, 3)?;
    c.lit(" ")?;
    let tens = c.run(1, 1, |b| b == b' ' || b.is_ascii_digit())?;
    let ones = c.number(1, 1)?;
    c.lit(" ")?;
    let time = c.time()?;
    c.lit(" ")?;
    let year = c.number(4, 4)?;
    c.end()?;
    at(year, mon, tens.trim().parse::<i64>().unwrap_or(0) * 10 + ones, time)
}

/// The year of a Unix time in ms, UTC.
fn year_of(ms: i64) -> i64 {
    // 400 years are 146,097 days: step whole years from an estimate.
    let days = ms.div_euclid(86_400_000);
    let mut y = 1970 + days.div_euclid(366);
    while days_from_civil(y + 1, 1, 1) <= days {
        y += 1;
    }
    y
}

/// Kotlin `BucketClock.httpDate`: an HTTP-date (RFC 9110 section 5.6.7: the IMF-fixdate form, and the obsolete RFC 850 and
/// asctime forms) in Unix ms, or `None`. `wall_ms`: the phone's time, whose year places a two digit year.
pub fn http_date(text: &str, wall_ms: i64) -> Option<i64> {
    // Kotlin's `trim`: what `Char.isWhitespace` says, which counts the four ASCII separators too.
    let t = text.trim_matches(|c: char| c.is_whitespace() || ('\u{1c}'..='\u{1f}').contains(&c));
    fixdate(t).or_else(|| rfc850(t, year_of(wall_ms))).or_else(|| asctime(t))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::testkit::{ELAPSED_START_MS, ManualClock};

    /// 1 Jan 2027, the phone's time for the two digit years below.
    const WALL: i64 = 1_798_761_600_000;

    #[test]
    fn an_http_date_is_read_in_its_three_forms_and_nothing_else_is() {
        // Kotlin `BucketVersionsTest.anHttpDateIsReadInItsThreeFormsAndNothingElseIs`.
        let at = 784_111_777_000;
        assert_eq!(http_date("Sun, 06 Nov 1994 08:49:37 GMT", WALL), Some(at));
        assert_eq!(http_date("Sun, 6 Nov 1994 08:49:37 GMT", WALL), Some(at), "a day in one digit, as some servers write it");
        assert_eq!(http_date("Sunday, 06-Nov-94 08:49:37 GMT", WALL), Some(at));
        assert_eq!(http_date("Sun Nov  6 08:49:37 1994", WALL), Some(at));
        assert_eq!(http_date("  Sun Nov 16 08:49:37 1994\n", WALL), Some(at + 10 * 86_400_000));
        for bad in ["", "yesterday", "1994-11-06T08:49:37Z", "784111777"] {
            assert_eq!(http_date(bad, WALL), None, "{bad}");
        }
    }

    #[test]
    fn a_date_that_kotlin_refuses_is_refused_here_too() {
        for bad in [
            "Sun, 06 Nov 1994 08:49:37",
            "Sun, 06 Nov 1994 08:49:37 UTC",
            "Sun, 06 Nov 1994 08:49:37 +0000",
            "06 Nov 1994 08:49:37 GMT",
            "Sun, 06 nov 1994 08:49:37 GMT",
            "Sun, 06 Foo 1994 08:49:37 GMT",
            "Sun, 006 Nov 1994 08:49:37 GMT",
            "Sun, 06 Nov 94 08:49:37 GMT",
            "Sun, 06 Nov 1994 8:49:37 GMT",
            "Sun, 06 Nov 1994 08:49 GMT",
            "Sun, 06 Nov 1994 24:00:00 GMT",
            "Sun, 06 Nov 1994 08:60:00 GMT",
            "Sun, 06 Nov 1994 08:49:60 GMT",
            "Sun, 00 Nov 1994 08:49:37 GMT",
            "Sun, 31 Nov 1994 08:49:37 GMT",
            "Tue, 29 Feb 2023 00:00:00 GMT",
            "Sun, 06 Nov 1994 08:49:37 GMT tail",
            "Sun,06 Nov 1994 08:49:37 GMT",
            "Su, 06 Nov 1994 08:49:37 GMT",
            "Sund, 06-Nov-94 08:49:37 GMT",
            "Sunday, 6-Nov-94 08:49:37 GMT",
            "Sunday, 06-Nov-1994 08:49:37 GMT",
            "Sun Nov 6 08:49:37 1994",
            "Sun Nov  6 08:49:37 94",
            "Sun Nov  6 08:49:37 1994 GMT",
            "Sun, \u{661}6 Nov 1994 08:49:37 GMT",
        ] {
            assert_eq!(http_date(bad, WALL), None, "{bad}");
        }
        assert_eq!(http_date("Thu, 29 Feb 2024 00:00:00 GMT", WALL), Some(1_709_164_800_000), "a leap day is a day");
        assert_eq!(http_date("Xyz, 01 Jan 1970 00:00:00 GMT", WALL), Some(0), "the day's name is not read");
    }

    #[test]
    fn a_two_digit_year_is_the_last_hundred_not_more_than_fifty_ahead_of_the_phones_year() {
        let year = |text: &str, wall: i64| http_date(text, wall).map(year_of);
        assert_eq!(year("Friday, 01-Jan-27 00:00:00 GMT", WALL), Some(2027));
        assert_eq!(year("Friday, 01-Jan-77 00:00:00 GMT", WALL), Some(2077), "fifty ahead is still ahead");
        assert_eq!(year("Friday, 01-Jan-78 00:00:00 GMT", WALL), Some(1978));
        assert_eq!(year("Friday, 01-Jan-99 00:00:00 GMT", 946_684_800_000), Some(1999), "read in 2000");
        assert_eq!((year_of(0), year_of(-1), year_of(WALL - 1), year_of(WALL)), (1970, 1969, 2026, 2027));
    }

    #[test]
    fn the_clock_is_the_last_date_plus_the_time_since_and_nothing_before_one() {
        let host = Arc::new(ManualClock::new(1_000));
        let clock = BucketClock::new(host.clone());
        assert_eq!(clock.now_ms(), None, "no answer yet: no clock, never the phone's");
        clock.saw(1_900_000_000_000);
        assert_eq!(clock.now_ms(), Some(1_900_000_000_000));
        host.advance(90_000);
        assert_eq!(clock.now_ms(), Some(1_900_000_090_000), "the time since counts, asleep or not");
        host.set(5);
        assert_eq!(clock.now_ms(), Some(1_900_000_090_000), "the phone's own time set back or forward changes nothing");
        clock.saw(1_900_000_500_000);
        host.advance(1_000);
        assert_eq!(clock.now_ms(), Some(1_900_000_501_000));
        assert!(ELAPSED_START_MS > 0);
    }

    /// An elapsed clock a test can turn back (a host whose counter started again).
    struct Backwards(std::sync::atomic::AtomicI64);

    impl Clock for Backwards {
        fn now_ms(&self) -> i64 {
            0
        }
        fn elapsed_ms(&self) -> i64 {
            self.0.load(std::sync::atomic::Ordering::SeqCst)
        }
        fn sleep_ms(&self, _: u64, _: Arc<crate::cancel::Cancel>) -> bool {
            true
        }
    }

    #[test]
    fn an_elapsed_clock_that_went_back_never_makes_the_buckets_time_earlier_than_its_date() {
        let host = Arc::new(Backwards(std::sync::atomic::AtomicI64::new(50_000)));
        let clock = BucketClock::new(host.clone());
        clock.saw(1_900_000_000_000);
        host.0.store(10, std::sync::atomic::Ordering::SeqCst);
        assert_eq!(clock.now_ms(), Some(1_900_000_000_000));
    }
}
