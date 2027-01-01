// Copyright (c) 2026 Macrofocus GmbH
// Author: Luc Girardin <luc.girardin@macrofocus.com>
// SPDX-License-Identifier: Apache-2.0

//! Dates and date-times as MOLAP's C library holds them, without a dependency: [`Date`], a day counted from
//! 1970-01-01, and [`DateTime`], a microsecond counted from 1970-01-01T00:00 of no time zone. Both convert from and to
//! years, months and days (the proleptic Gregorian calendar), print and parse as ISO 8601 text, and [`DateTime`]
//! converts from and to [`SystemTime`] read in UTC.

use std::fmt;
use std::str::FromStr;
use std::time::{Duration, SystemTime, UNIX_EPOCH};

const MICROS_PER_SECOND: i64 = 1_000_000;
const MICROS_PER_DAY: i64 = 86_400 * MICROS_PER_SECOND;

/// The days since 1970-01-01 of a date of the proleptic Gregorian calendar (H. Hinnant's days_from_civil).
fn days_from_civil(year: i64, month: u32, day: u32) -> i64 {
    let y = if month <= 2 { year - 1 } else { year };
    let era = y.div_euclid(400);
    let yoe = y - era * 400;
    let m = month as i64;
    let doy = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + day as i64 - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + doe - 719_468
}

/// The year, month and day of the date `days` after 1970-01-01 (H. Hinnant's civil_from_days).
fn civil_from_days(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let day = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let month = if mp < 10 { mp + 3 } else { mp - 9 } as u32;
    (if month <= 2 { yoe + era * 400 + 1 } else { yoe + era * 400 }, month, day)
}

fn days_in_month(year: i64, month: u32) -> u32 {
    match month {
        1 | 3 | 5 | 7 | 8 | 10 | 12 => 31,
        4 | 6 | 9 | 11 => 30,
        _ if (year % 4 == 0 && year % 100 != 0) || year % 400 == 0 => 29,
        _ => 28,
    }
}

/// A date of no time zone, as MOLAP's columns of type `date` hold it: the number of days since 1970-01-01.
///
/// ```
/// use molap::Date;
///
/// let day = Date::from_ymd(2026, 3, 1).unwrap();
/// assert_eq!(day.days(), 20_513);
/// assert_eq!(day.to_string(), "2026-03-01");
/// assert_eq!("2026-03-01".parse::<Date>().unwrap(), day);
/// ```
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Default)]
pub struct Date(i32);

impl Date {
    /// The date `days` after 1970-01-01 (before it if negative).
    pub const fn from_days(days: i32) -> Date {
        Date(days)
    }

    /// The date of the `year`, `month` (1 to 12) and `day` (1 to 31), `None` if there is no such day or it is out of
    /// range (about ±5.8 million years).
    pub fn from_ymd(year: i32, month: u32, day: u32) -> Option<Date> {
        if !(1..=12).contains(&month) || day == 0 || day > days_in_month(year as i64, month) {
            return None;
        }
        i32::try_from(days_from_civil(year as i64, month, day)).ok().map(Date)
    }

    /// The number of days since 1970-01-01.
    pub const fn days(self) -> i32 {
        self.0
    }

    /// (year, month, day)
    pub fn ymd(self) -> (i32, u32, u32) {
        let (y, m, d) = civil_from_days(self.0 as i64);
        (y as i32, m, d)
    }

    pub fn year(self) -> i32 {
        self.ymd().0
    }

    /// 1 to 12
    pub fn month(self) -> u32 {
        self.ymd().1
    }

    /// 1 to 31
    pub fn day(self) -> u32 {
        self.ymd().2
    }

    /// The start of the day (the first or the last [`DateTime`] there is for a day beyond their range, about ±292,000
    /// years).
    pub fn at_midnight(self) -> DateTime {
        DateTime((self.0 as i64).saturating_mul(MICROS_PER_DAY))
    }

    /// The date-time of this day at `hour`:`minute`:`second`, `None` if out of range.
    pub fn and_hms(self, hour: u32, minute: u32, second: u32) -> Option<DateTime> {
        if hour > 23 || minute > 59 || second > 59 {
            return None;
        }
        let of_day = (hour * 3600 + minute * 60 + second) as i64 * MICROS_PER_SECOND;
        (self.0 as i64).checked_mul(MICROS_PER_DAY)?.checked_add(of_day).map(DateTime)
    }
}

/// `YYYY-MM-DD`, the year with its sign before 0 and after 9999 (`-0044-03-15`, `+12345-01-01`)
impl fmt::Display for Date {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let (y, m, d) = self.ymd();
        let sign = match y {
            ..0 => "-",
            0..=9999 => "",
            _ => "+",
        };
        write!(f, "{sign}{:04}-{m:02}-{d:02}", y.unsigned_abs())
    }
}

/// The text a [`Date`] or a [`DateTime`] could not be read from.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParseDateError(String);

impl fmt::Display for ParseDateError {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        write!(f, "not an ISO date or date-time: {:?}", self.0)
    }
}

impl std::error::Error for ParseDateError {}

fn number<T: FromStr>(s: &str, digits: std::ops::RangeInclusive<usize>) -> Option<T> {
    (digits.contains(&s.len()) && s.bytes().all(|b| b.is_ascii_digit())).then(|| s.parse().ok()).flatten()
}

fn parse_date(s: &str) -> Option<Date> {
    let (sign, rest) = match s.strip_prefix('-') {
        Some(rest) => (-1, rest),
        None => (1, s.strip_prefix('+').unwrap_or(s)),
    };
    let mut parts = rest.splitn(3, '-');
    let year: i32 = number(parts.next()?, 4..=7)?;
    let month = number(parts.next()?, 2..=2)?;
    let day = number(parts.next()?, 2..=2)?;
    Date::from_ymd(sign * year, month, day)
}

/// `YYYY-MM-DD`
impl FromStr for Date {
    type Err = ParseDateError;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        parse_date(s).ok_or_else(|| ParseDateError(s.to_string()))
    }
}

/// A date and time of day of no time zone, as MOLAP's columns of type `datetime` hold it: the number of microseconds
/// since 1970-01-01T00:00.
///
/// ```
/// use molap::DateTime;
///
/// let t = DateTime::from_ymd_hms(2026, 3, 1, 8, 30, 0).unwrap();
/// assert_eq!(t.to_string(), "2026-03-01T08:30:00");
/// assert_eq!(t.date().to_string(), "2026-03-01");
/// assert_eq!("2026-03-01T08:30".parse::<DateTime>().unwrap(), t);
/// ```
#[derive(Debug, Clone, Copy, PartialEq, Eq, PartialOrd, Ord, Hash, Default)]
pub struct DateTime(i64);

impl DateTime {
    /// The date-time `micros` microseconds after 1970-01-01T00:00 (before it if negative).
    pub const fn from_micros(micros: i64) -> DateTime {
        DateTime(micros)
    }

    /// The date-time of the date and time of day given, `None` if there is no such date or time.
    pub fn from_ymd_hms(year: i32, month: u32, day: u32, hour: u32, minute: u32, second: u32) -> Option<DateTime> {
        Date::from_ymd(year, month, day)?.and_hms(hour, minute, second)
    }

    /// The number of microseconds since 1970-01-01T00:00.
    pub const fn micros(self) -> i64 {
        self.0
    }

    /// The day.
    pub fn date(self) -> Date {
        Date(self.0.div_euclid(MICROS_PER_DAY) as i32)
    }

    /// (hour, minute, second, microsecond) of the time of day
    pub fn hms_micro(self) -> (u32, u32, u32, u32) {
        let of_day = self.0.rem_euclid(MICROS_PER_DAY);
        let seconds = of_day / MICROS_PER_SECOND;
        (
            (seconds / 3600) as u32,
            (seconds / 60 % 60) as u32,
            (seconds % 60) as u32,
            (of_day % MICROS_PER_SECOND) as u32,
        )
    }

    /// This date-time plus `micros` microseconds (the first or the last there is if beyond their range).
    pub const fn plus_micros(self, micros: i64) -> DateTime {
        DateTime(self.0.saturating_add(micros))
    }

    /// The instant of this date-time read in UTC, `None` if the system cannot hold it (before 1601 on Windows).
    pub fn to_system_time(self) -> Option<SystemTime> {
        let micros = Duration::from_micros(self.0.unsigned_abs());
        if self.0 >= 0 { UNIX_EPOCH.checked_add(micros) } else { UNIX_EPOCH.checked_sub(micros) }
    }

    /// The date-time in UTC of an instant, to the microsecond (truncated).
    pub fn from_system_time(time: SystemTime) -> DateTime {
        let micros = |d: Duration| i64::try_from(d.as_micros()).unwrap_or(i64::MAX);
        match time.duration_since(UNIX_EPOCH) {
            Ok(after) => DateTime(micros(after)),
            Err(before) => DateTime(-micros(before.duration())),
        }
    }
}

impl From<Date> for DateTime {
    fn from(date: Date) -> Self {
        date.at_midnight()
    }
}

impl From<SystemTime> for DateTime {
    fn from(time: SystemTime) -> Self {
        DateTime::from_system_time(time)
    }
}

/// `YYYY-MM-DDTHH:MM:SS`, with `.ffffff` if there are microseconds
impl fmt::Display for DateTime {
    fn fmt(&self, f: &mut fmt::Formatter<'_>) -> fmt::Result {
        let (h, m, s, us) = self.hms_micro();
        write!(f, "{}T{h:02}:{m:02}:{s:02}", self.date())?;
        if us != 0 { write!(f, ".{us:06}") } else { Ok(()) }
    }
}

fn parse_date_time(s: &str) -> Option<DateTime> {
    let (date, time) = s.split_once(['T', ' '])?;
    let date = parse_date(date)?;
    let (hms, fraction) = match time.split_once('.') {
        Some((hms, fraction)) => (hms, Some(fraction)),
        None => (time, None),
    };
    let mut parts = hms.split(':');
    let hour = number(parts.next()?, 2..=2)?;
    let minute = number(parts.next()?, 2..=2)?;
    let second = match parts.next() {
        Some(s) => number(s, 2..=2)?,
        None if fraction.is_none() => 0,
        None => return None,
    };
    if parts.next().is_some() {
        return None;
    }
    let micros = match fraction {
        Some(f) => {
            let digits: u32 = number(f, 1..=6)?;
            digits * 10u32.pow(6 - f.len() as u32)
        }
        None => 0,
    };
    date.and_hms(hour, minute, second)?.0.checked_add(micros as i64).map(DateTime)
}

/// `YYYY-MM-DDTHH:MM[:SS[.ffffff]]` (or a space for the `T`)
impl FromStr for DateTime {
    type Err = ParseDateError;

    fn from_str(s: &str) -> Result<Self, Self::Err> {
        parse_date_time(s).ok_or_else(|| ParseDateError(s.to_string()))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn days_round_trip() {
        for days in (-800_000..800_000).step_by(17) {
            let d = Date::from_days(days);
            let (y, m, dd) = d.ymd();
            assert_eq!(Date::from_ymd(y, m, dd), Some(d), "{days}");
        }
        assert_eq!(Date::from_ymd(1970, 1, 1).unwrap().days(), 0);
        assert_eq!(Date::from_ymd(2000, 2, 29).unwrap().days(), 11_016);
        assert_eq!(Date::from_ymd(1969, 12, 31).unwrap().days(), -1);
        assert_eq!(Date::from_ymd(2026, 2, 29), None);
        assert_eq!(Date::from_ymd(2026, 13, 1), None);
    }

    #[test]
    fn text() {
        assert_eq!(Date::from_days(-1).to_string(), "1969-12-31");
        assert_eq!("2024-02-29".parse::<Date>().unwrap().ymd(), (2024, 2, 29));
        assert!("2024-2-29".parse::<Date>().is_err());
        let t: DateTime = "1969-12-31T23:59:59.5".parse().unwrap();
        assert_eq!(t.micros(), -500_000);
        assert_eq!(t.to_string(), "1969-12-31T23:59:59.500000");
        assert_eq!(t.date(), Date::from_days(-1));
        assert!("2026-03-01T24:00".parse::<DateTime>().is_err());
    }

    #[test]
    fn system_time() {
        let t = DateTime::from_ymd_hms(2026, 3, 1, 8, 30, 0).unwrap().plus_micros(7);
        assert_eq!(DateTime::from(t.to_system_time().unwrap()), t);
        let before = DateTime::from_micros(-1_234_567);
        assert_eq!(DateTime::from(before.to_system_time().unwrap()), before);
    }

    #[test]
    fn far_years() {
        for (y, text) in [(-44, "-0044-03-15"), (0, "0000-03-15"), (9999, "9999-03-15"), (12345, "+12345-03-15")] {
            let d = Date::from_ymd(y, 3, 15).unwrap();
            assert_eq!(d.to_string(), text);
            assert_eq!(text.parse(), Ok(d));
        }
        assert!("1000000-01-01T00:00".parse::<DateTime>().is_err());
        assert_eq!(Date::from_days(i32::MAX).and_hms(1, 1, 1), None);
        assert_eq!(Date::from_days(i32::MAX).at_midnight().micros(), i64::MAX);
        assert_eq!(Date::from_days(i32::MIN).at_midnight().plus_micros(-1).micros(), i64::MIN);
    }
}
