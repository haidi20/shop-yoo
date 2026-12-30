//! Calendar maths for report periods.
//!
//! Days are judged in the store's IANA zone: an order typed at 23:30 WITA is
//! still "today" even though it is stored as UTC. The week starts Monday and
//! the month is the calendar month, both in that same zone.

use std::str::FromStr;

use chrono::{Datelike, Days, NaiveDate, TimeZone, Utc};
use chrono_tz::Tz;

use crate::error::ReportError;
use crate::model::{PeriodBounds, ReportPeriod, ReportPreset};

/// CE days of 1970-01-01, used to convert epoch days.
const EPOCH_DAY_OFFSET: i64 = 719_163;

/// Parse an IANA zone name, rejecting unknown ones instead of guessing.
pub fn parse_zone(zone_id: &str) -> Result<Tz, ReportError> {
    Tz::from_str(zone_id).map_err(|_| ReportError::InvalidZone {
        zone: zone_id.to_string(),
    })
}

/// Convert an epoch day (days since 1970-01-01) to a calendar date.
pub fn epoch_day_to_date(day: i64) -> Option<NaiveDate> {
    let ce = day.checked_add(EPOCH_DAY_OFFSET)?;
    NaiveDate::from_num_days_from_ce_opt(i32::try_from(ce).ok()?)
}

/// Convert a calendar date to an epoch day.
pub fn date_to_epoch_day(date: NaiveDate) -> i64 {
    i64::from(date.num_days_from_ce()) - EPOCH_DAY_OFFSET
}

/// Resolve a period to the half-open UTC window `[start, end)`.
///
/// `Range` is inclusive on both ends: the end boundary is the start of the
/// day after the last picked date.
pub fn period_bounds(period: &ReportPeriod) -> Result<PeriodBounds, ReportError> {
    let zone = parse_zone(&period.zone_id)?;
    let now = Utc
        .timestamp_millis_opt(period.now_millis)
        .single()
        .ok_or_else(|| ReportError::InvalidRange {
            reason: "now is outside the supported calendar".to_string(),
        })?;
    let today = now.with_timezone(&zone).date_naive();

    let (first, last) = match period.preset {
        ReportPreset::Today => (today, today),
        ReportPreset::Week => {
            let monday = today - Days::new(u64::from(today.weekday().num_days_from_monday()));
            (monday, monday + Days::new(6))
        }
        ReportPreset::Month => {
            let first =
                NaiveDate::from_ymd_opt(today.year(), today.month(), 1).ok_or_else(|| {
                    ReportError::InvalidRange {
                        reason: format!("month of {today} is outside the calendar"),
                    }
                })?;
            let next = if today.month() == 12 {
                NaiveDate::from_ymd_opt(today.year() + 1, 1, 1)
            } else {
                NaiveDate::from_ymd_opt(today.year(), today.month() + 1, 1)
            }
            .ok_or_else(|| ReportError::InvalidRange {
                reason: format!("month of {today} is outside the calendar"),
            })?;
            (first, next - Days::new(1))
        }
        ReportPreset::Range => {
            let start = period
                .start_epoch_day
                .ok_or_else(|| ReportError::InvalidRange {
                    reason: "start date is missing".to_string(),
                })?;
            let end = period
                .end_epoch_day
                .ok_or_else(|| ReportError::InvalidRange {
                    reason: "end date is missing".to_string(),
                })?;
            if start > end {
                return Err(ReportError::InvalidRange {
                    reason: "start is after end".to_string(),
                });
            }
            let start = epoch_day_to_date(start).ok_or_else(|| ReportError::InvalidRange {
                reason: "start date is outside the calendar".to_string(),
            })?;
            let end = epoch_day_to_date(end).ok_or_else(|| ReportError::InvalidRange {
                reason: "end date is outside the calendar".to_string(),
            })?;
            (start, end)
        }
        ReportPreset::All => {
            let first =
                NaiveDate::from_ymd_opt(1970, 1, 1).ok_or_else(|| ReportError::InvalidRange {
                    reason: "epoch is outside the calendar".to_string(),
                })?;
            (first, today)
        }
    };

    let after_last = last + Days::new(1);
    Ok(PeriodBounds {
        start_millis: start_of_day(zone, first)?,
        end_millis: start_of_day(zone, after_last)?,
        zone_id: period.zone_id.clone(),
    })
}

/// First instant of `date` in `zone`, in UTC millis.
///
/// Midnight can be skipped by a DST jump in some zones, so the first existing
/// hour of the day is used instead of failing.
fn start_of_day(zone: Tz, date: NaiveDate) -> Result<i64, ReportError> {
    for hour in 0..=4 {
        if let Some(instant) = date
            .and_hms_opt(hour, 0, 0)
            .and_then(|naive| zone.from_local_datetime(&naive).earliest())
        {
            return Ok(instant.timestamp_millis());
        }
    }
    Err(ReportError::InvalidRange {
        reason: format!("day {date} cannot be mapped to zone {}", zone.name()),
    })
}
