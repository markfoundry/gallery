//! Kotlin `ShareExpiry` (docs/WEB_SHARING.md sections 7 and 10): how long a link works. 1 hour, 8 hours, 1 day (the default), 7
//! days or a custom time for both tiers; with the share service also 30 days, 90 days, 1 year or no end. A custom time is 1 minute
//! to 7 days in tier 1 (the presigned limit) and 2 minutes to 365 days in tier 2 (the service takes an end at least a minute ahead
//! of its own clock, and the end is counted from the second the link is made).

use gcb_core::share::Tier;

const MINUTE: i64 = 60_000;
const HOUR: i64 = 60 * MINUTE;
const DAY: i64 = 24 * HOUR;

/// The sheet's fixed choices, in its order.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Fixed {
    Hour1,
    Hours8,
    Day1,
    Days7,
    Days30,
    Days90,
    Year1,
    Never,
}

impl Fixed {
    pub const ALL: [Fixed; 8] = [Fixed::Hour1, Fixed::Hours8, Fixed::Day1, Fixed::Days7, Fixed::Days30, Fixed::Days90, Fixed::Year1, Fixed::Never];

    pub fn duration_ms(self) -> Option<i64> {
        match self {
            Fixed::Hour1 => Some(HOUR),
            Fixed::Hours8 => Some(8 * HOUR),
            Fixed::Day1 => Some(DAY),
            Fixed::Days7 => Some(7 * DAY),
            Fixed::Days30 => Some(30 * DAY),
            Fixed::Days90 => Some(90 * DAY),
            Fixed::Year1 => Some(365 * DAY),
            Fixed::Never => None,
        }
    }

    fn service_only(self) -> bool {
        matches!(self, Fixed::Days30 | Fixed::Days90 | Fixed::Year1 | Fixed::Never)
    }
}

/// Minutes of the owner's choosing: only [`custom`] makes one, so it always fits a tier.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct Custom {
    minutes: i64,
}

impl Custom {
    pub fn minutes(self) -> i64 {
        self.minutes
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ShareExpiry {
    Fixed(Fixed),
    Custom(Custom),
}

/// One day.
pub const DEFAULT: ShareExpiry = ShareExpiry::Fixed(Fixed::Day1);

impl ShareExpiry {
    /// How long, or `None` for no end.
    pub fn duration_ms(self) -> Option<i64> {
        match self {
            ShareExpiry::Fixed(f) => f.duration_ms(),
            ShareExpiry::Custom(c) => Some(c.minutes * MINUTE),
        }
    }

    /// Whether a link of `tier` may last this long.
    pub fn allows(self, tier: Tier) -> bool {
        match self {
            ShareExpiry::Fixed(f) => !f.service_only() || tier == Tier::Service,
            ShareExpiry::Custom(c) => (min_minutes(tier)..=max_minutes(tier)).contains(&c.minutes),
        }
    }

    /// When a link made at `now_ms` ends: that second (milliseconds dropped, as a signature's date has none) plus the duration;
    /// 0 for no end.
    pub fn end_ms(self, now_ms: i64) -> i64 {
        self.duration_ms().map_or(0, |d| second(now_ms) + d)
    }
}

/// The sheet's fixed choices for `tier`, in its order (Custom comes after them).
pub fn choices(tier: Tier) -> Vec<Fixed> {
    Fixed::ALL.into_iter().filter(|f| ShareExpiry::Fixed(*f).allows(tier)).collect()
}

/// The shortest custom time of `tier`, in minutes.
pub fn min_minutes(tier: Tier) -> i64 {
    if tier == Tier::Presigned { 1 } else { 2 }
}

/// The longest custom time of `tier`, in minutes.
pub fn max_minutes(tier: Tier) -> i64 {
    if tier == Tier::Presigned { 7 * DAY / MINUTE } else { 365 * DAY / MINUTE }
}

/// `minutes` for a link of `tier`, or `None` when it is outside `min_minutes` to `max_minutes` of that tier.
pub fn custom(minutes: i64, tier: Tier) -> Option<ShareExpiry> {
    Some(ShareExpiry::Custom(Custom { minutes })).filter(|e| e.allows(tier))
}

/// `ms` to the second below it (a floor, so a time before 1970 goes down too).
pub fn second(ms: i64) -> i64 {
    ms - ms.rem_euclid(1000)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn each_tier_offers_its_own_choices_and_one_day_is_the_default() {
        assert_eq!(choices(Tier::Presigned), vec![Fixed::Hour1, Fixed::Hours8, Fixed::Day1, Fixed::Days7]);
        assert_eq!(choices(Tier::Service), Fixed::ALL.to_vec());
        assert_eq!(DEFAULT, ShareExpiry::Fixed(Fixed::Day1));
        let durations: Vec<Option<i64>> = Fixed::ALL.iter().map(|f| f.duration_ms()).collect();
        assert_eq!(durations, vec![Some(HOUR), Some(8 * HOUR), Some(DAY), Some(7 * DAY), Some(30 * DAY), Some(90 * DAY), Some(365 * DAY), None]);
        for f in [Fixed::Days30, Fixed::Days90, Fixed::Year1, Fixed::Never] {
            assert!(!ShareExpiry::Fixed(f).allows(Tier::Presigned), "{f:?} is not for tier 1");
        }
    }

    #[test]
    fn a_custom_time_is_one_minute_to_seven_days_in_tier_one_and_two_minutes_to_a_year_in_tier_two() {
        assert!(custom(1, Tier::Presigned).is_some());
        assert!(custom(1, Tier::Service).is_none(), "a minute ends before the service's now + 60 s");
        assert!(custom(2, Tier::Service).is_some());
        assert!(custom(7 * 24 * 60, Tier::Presigned).is_some());
        assert!(custom(7 * 24 * 60 + 1, Tier::Presigned).is_none());
        assert!(custom(0, Tier::Presigned).is_none());
        assert!(custom(-5, Tier::Service).is_none());
        assert!(custom(365 * 24 * 60, Tier::Service).is_some());
        assert!(custom(365 * 24 * 60 + 1, Tier::Service).is_none());
        let ten_days = custom(10 * 24 * 60, Tier::Service).unwrap();
        assert!(ten_days.allows(Tier::Service));
        assert!(!ten_days.allows(Tier::Presigned), "a tier 2 custom time is not taken by tier 1");
        assert_eq!(ten_days.duration_ms(), Some(10 * DAY));
        assert_eq!(max_minutes(Tier::Presigned) * 60, 604_800, "the tier 1 limit is the presigned limit");
    }

    #[test]
    fn the_end_is_the_second_it_was_made_plus_its_time_and_none_for_never() {
        let now = 1_767_004_200_789;
        assert_eq!(ShareExpiry::Fixed(Fixed::Day1).end_ms(now), 1_767_004_200_000 + DAY);
        assert_eq!(custom(90, Tier::Presigned).unwrap().end_ms(now), 1_767_004_200_000 + 90 * 60_000);
        assert_eq!(ShareExpiry::Fixed(Fixed::Never).end_ms(now), 0);
        assert_eq!(second(-1), -1000);
    }
}
