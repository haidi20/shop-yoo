use report_engine::{
    date_to_epoch_day, epoch_day_to_date, parse_zone, period_bounds, ReportError, ReportPeriod,
    ReportPreset,
};

fn period(
    preset: ReportPreset,
    zone: &str,
    now: &str,
    start: Option<i64>,
    end: Option<i64>,
) -> ReportPeriod {
    let now = chrono::DateTime::parse_from_rfc3339(now)
        .unwrap()
        .timestamp_millis();
    ReportPeriod {
        preset,
        start_epoch_day: start,
        end_epoch_day: end,
        zone_id: zone.to_string(),
        now_millis: now,
    }
}

#[test]
fn today_follows_the_store_zone_not_utc() {
    // 2026-12-18 17:30 UTC is already 2026-12-19 01:30 in WITA.
    let bounds = period_bounds(&period(
        ReportPreset::Today,
        "Asia/Makassar",
        "2026-12-18T17:30:00Z",
        None,
        None,
    ))
    .unwrap();
    // 2026-12-19 00:00 WITA == 2026-12-18 16:00 UTC.
    assert_eq!(bounds.start_millis, 1_797_609_600_000);
    assert_eq!(bounds.end_millis - bounds.start_millis, 86_400_000);
}

#[test]
fn week_starts_on_monday() {
    // 2026-12-19 is a Saturday.
    let bounds = period_bounds(&period(
        ReportPreset::Week,
        "UTC",
        "2026-12-19T12:00:00Z",
        None,
        None,
    ))
    .unwrap();
    let start = chrono::DateTime::from_timestamp_millis(bounds.start_millis).unwrap();
    assert_eq!(start.format("%Y-%m-%d").to_string(), "2026-12-14");
    assert_eq!(bounds.end_millis - bounds.start_millis, 7 * 86_400_000);
}

#[test]
fn month_ends_at_the_next_month() {
    let bounds = period_bounds(&period(
        ReportPreset::Month,
        "UTC",
        "2026-12-19T12:00:00Z",
        None,
        None,
    ))
    .unwrap();
    let start = chrono::DateTime::from_timestamp_millis(bounds.start_millis).unwrap();
    let end = chrono::DateTime::from_timestamp_millis(bounds.end_millis).unwrap();
    assert_eq!(start.format("%Y-%m-%d").to_string(), "2026-12-01");
    assert_eq!(end.format("%Y-%m-%d").to_string(), "2027-01-01");
}

#[test]
fn range_is_inclusive_on_both_ends() {
    let start = date_to_epoch_day(chrono::NaiveDate::from_ymd_opt(2026, 12, 12).unwrap());
    let end = date_to_epoch_day(chrono::NaiveDate::from_ymd_opt(2026, 12, 18).unwrap());
    let bounds = period_bounds(&period(
        ReportPreset::Range,
        "Asia/Makassar",
        "2026-12-19T12:00:00Z",
        Some(start),
        Some(end),
    ))
    .unwrap();
    assert_eq!(bounds.end_millis - bounds.start_millis, 7 * 86_400_000);
    let last = chrono::DateTime::from_timestamp_millis(bounds.end_millis - 1).unwrap();
    assert_eq!(
        last.with_timezone(&chrono_tz::Asia::Makassar)
            .date_naive()
            .to_string(),
        "2026-12-18"
    );
}

#[test]
fn one_day_range_is_one_day() {
    let day = date_to_epoch_day(chrono::NaiveDate::from_ymd_opt(2026, 12, 19).unwrap());
    let bounds = period_bounds(&period(
        ReportPreset::Range,
        "UTC",
        "2026-12-19T12:00:00Z",
        Some(day),
        Some(day),
    ))
    .unwrap();
    assert_eq!(bounds.end_millis - bounds.start_millis, 86_400_000);
}

#[test]
fn reversed_range_is_rejected() {
    let start = date_to_epoch_day(chrono::NaiveDate::from_ymd_opt(2026, 12, 18).unwrap());
    let end = date_to_epoch_day(chrono::NaiveDate::from_ymd_opt(2026, 12, 12).unwrap());
    let error = period_bounds(&period(
        ReportPreset::Range,
        "UTC",
        "2026-12-19T12:00:00Z",
        Some(start),
        Some(end),
    ))
    .unwrap_err();
    assert!(matches!(error, ReportError::InvalidRange { .. }));
}

#[test]
fn missing_range_dates_are_rejected() {
    let error = period_bounds(&period(
        ReportPreset::Range,
        "UTC",
        "2026-12-19T12:00:00Z",
        None,
        None,
    ))
    .unwrap_err();
    assert!(matches!(error, ReportError::InvalidRange { .. }));
}

#[test]
fn unknown_zone_is_rejected() {
    let error = parse_zone("Mars/Olympus").unwrap_err();
    assert_eq!(
        error,
        ReportError::InvalidZone {
            zone: "Mars/Olympus".to_string()
        }
    );
}

#[test]
fn epoch_day_round_trips() {
    for day in [-1, 0, 20_000, 20_817] {
        let date = epoch_day_to_date(day).unwrap();
        assert_eq!(date_to_epoch_day(date), day);
    }
}
