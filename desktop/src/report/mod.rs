//! Period filter and product aggregation for the report tabs.
//!
//! Mirrors the phone: four presets per tab (`Hari ini`, `Minggu ini`,
//! `Bulan ini`, `Rentang`), days judged in the store zone (WITA by default),
//! the week starting Monday, and the end date inclusive.

use chrono::{Datelike, Days, NaiveDate, TimeZone, Utc};
use chrono_tz::Tz;

use crate::model::ProductSales;
use crate::store::{SavedItem, SavedOrder};

/// Store time zone used by the phone in this project.
pub const DEFAULT_ZONE: &str = "Asia/Makassar";

/// One of the four filter chips.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum Preset {
    #[default]
    Today,
    Week,
    Month,
    Range,
}

impl Preset {
    pub const ALL: [Self; 4] = [Self::Today, Self::Week, Self::Month, Self::Range];

    pub fn label(self) -> &'static str {
        match self {
            Self::Today => "Hari ini",
            Self::Week => "Minggu ini",
            Self::Month => "Bulan ini",
            Self::Range => "Rentang",
        }
    }
}

/// Filter state of one tab. Each tab keeps its own copy.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Period {
    pub preset: Preset,
    /// First day of a range, kept even when another preset is active.
    pub start: Option<NaiveDate>,
    /// Last day of a range, inclusive.
    pub end: Option<NaiveDate>,
}

impl Period {
    /// Half-open UTC millis `[from, to)` for this period.
    ///
    /// `Range` without both dates falls back to today, like the phone's
    /// disabled `Pilih` button.
    pub fn bounds(&self, now_millis: i64, zone: Tz) -> (i64, i64) {
        let now = Utc
            .timestamp_millis_opt(now_millis)
            .single()
            .unwrap_or_default();
        let today = now.with_timezone(&zone).date_naive();
        let (first, last) = match self.preset {
            Preset::Today => (today, today),
            Preset::Week => {
                let monday = today - Days::new(u64::from(today.weekday().num_days_from_monday()));
                (monday, monday + Days::new(6))
            }
            Preset::Month => {
                let first =
                    NaiveDate::from_ymd_opt(today.year(), today.month(), 1).unwrap_or(today);
                let next = if today.month() == 12 {
                    NaiveDate::from_ymd_opt(today.year() + 1, 1, 1)
                } else {
                    NaiveDate::from_ymd_opt(today.year(), today.month() + 1, 1)
                }
                .unwrap_or(first);
                (first, next - Days::new(1))
            }
            Preset::Range => match (self.start, self.end) {
                (Some(start), Some(end)) if start <= end => (start, end),
                _ => (today, today),
            },
        };
        (
            start_of_day(zone, first),
            start_of_day(zone, last + Days::new(1)),
        )
    }

    /// Chip text: `Rentang` shows the picked `12-18 Des` once chosen.
    pub fn chip_label(&self) -> String {
        match (self.preset, self.start, self.end) {
            (Preset::Range, Some(start), Some(end)) if start.month() == end.month() => {
                format!("{}-{}", start.day(), day_label(end))
            }
            (Preset::Range, Some(start), Some(end)) => {
                format!("{}-{}", day_label(start), day_label(end))
            }
            _ => self.preset.label().to_string(),
        }
    }
}

/// Short day label, e.g. `18 Des`.
fn day_label(date: NaiveDate) -> String {
    const MONTHS: [&str; 12] = [
        "Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des",
    ];
    format!("{} {}", date.day(), MONTHS[date.month0() as usize])
}

/// First instant of `date` in `zone`, in UTC millis (DST-safe).
fn start_of_day(zone: Tz, date: NaiveDate) -> i64 {
    for hour in 0..=4 {
        if let Some(instant) = date
            .and_hms_opt(hour, 0, 0)
            .and_then(|naive| zone.from_local_datetime(&naive).earliest())
        {
            return instant.timestamp_millis();
        }
    }
    date.and_hms_opt(0, 0, 0)
        .map(|naive| naive.and_utc().timestamp_millis())
        .unwrap_or_default()
}

/// Totals of one report period.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct Summary {
    pub order_count: i64,
    pub revenue: i64,
    pub item_qty: i64,
    pub unique_products: i64,
    pub products: Vec<ProductSales>,
    /// Revenue per local day, oldest first, empty days included.
    pub daily: Vec<(NaiveDate, i64)>,
}

/// Groups items by product.
///
/// The stored snapshot name is used, so a product removed from the catalog
/// still appears; `product_id` keeps two renamed products apart.
pub fn summarize(orders: &[SavedOrder], items: &[SavedItem]) -> Summary {
    let mut groups: std::collections::BTreeMap<&str, (String, i64, i64)> =
        std::collections::BTreeMap::new();
    for item in items {
        let entry = groups
            .entry(item.product_id.as_str())
            .or_insert_with(|| (item.name.clone(), 0, 0));
        entry.1 += item.qty;
        entry.2 += item.qty * item.price;
    }
    let mut products: Vec<ProductSales> = groups
        .into_iter()
        .map(|(key, (name, qty, revenue))| ProductSales {
            key: key.to_string(),
            name,
            badge_label: String::new(),
            qty,
            revenue,
        })
        .collect();
    products.sort_by(|left, right| {
        right
            .qty
            .cmp(&left.qty)
            .then_with(|| left.name.cmp(&right.name))
    });
    Summary {
        order_count: orders.len() as i64,
        revenue: orders.iter().map(|order| order.grand_total).sum(),
        item_qty: products.iter().map(|product| product.qty).sum(),
        unique_products: products.iter().filter(|product| product.qty > 0).count() as i64,
        products,
        daily: Vec::new(),
    }
}

/// Fills [`Summary::daily`] with every day of `[from, to)`, zero days included.
pub fn fill_daily(summary: &mut Summary, orders: &[SavedOrder], from: i64, to: i64, zone: Tz) {
    let first = Utc
        .timestamp_millis_opt(from)
        .single()
        .map(|instant| instant.with_timezone(&zone).date_naive());
    let Some(first) = first else {
        return;
    };
    let mut totals: std::collections::BTreeMap<NaiveDate, i64> = std::collections::BTreeMap::new();
    let mut day = first;
    while start_of_day(zone, day) < to {
        totals.insert(day, 0);
        day = day + Days::new(1);
    }
    for order in orders {
        if let Some(instant) = Utc.timestamp_millis_opt(order.created_at).single() {
            let day = instant.with_timezone(&zone).date_naive();
            *totals.entry(day).or_default() += order.grand_total;
        }
    }
    summary.daily = totals.into_iter().collect();
}

#[cfg(test)]
mod tests {
    use super::*;

    fn date(year: i32, month: u32, day: u32) -> NaiveDate {
        NaiveDate::from_ymd_opt(year, month, day).unwrap()
    }

    fn millis(date: NaiveDate, zone: Tz) -> i64 {
        start_of_day(zone, date)
    }

    fn order(id: i64, created_at: i64, total: i64) -> SavedOrder {
        SavedOrder {
            id,
            created_at,
            updated_at: created_at,
            grand_total: total,
            customer_name: "Ani".to_string(),
            payment_method: "Tunai".to_string(),
        }
    }

    fn item(order_id: i64, id: i64, product: &str, name: &str, price: i64, qty: i64) -> SavedItem {
        SavedItem {
            order_id,
            id,
            product_id: product.to_string(),
            name: name.to_string(),
            price,
            qty,
        }
    }

    #[test]
    fn today_is_one_local_day_not_a_utc_one() {
        let zone = chrono_tz::Asia::Makassar;
        // 23:30 WITA on 19 December is already 20 December in UTC.
        let now = millis(date(2026, 12, 19), zone) + 23 * 3_600_000 + 30 * 60_000;
        let (from, to) = Period::default().bounds(now, zone);
        assert_eq!(from, millis(date(2026, 12, 19), zone));
        assert_eq!(to, millis(date(2026, 12, 20), zone));
    }

    #[test]
    fn the_week_starts_on_monday() {
        let zone = chrono_tz::Asia::Makassar;
        // 19 December 2026 is a Saturday.
        let now = millis(date(2026, 12, 19), zone) + 3_600_000;
        let period = Period {
            preset: Preset::Week,
            ..Period::default()
        };
        let (from, to) = period.bounds(now, zone);
        assert_eq!(from, millis(date(2026, 12, 14), zone));
        assert_eq!(to, millis(date(2026, 12, 21), zone));
    }

    #[test]
    fn the_month_is_the_calendar_month() {
        let zone = chrono_tz::Asia::Makassar;
        let now = millis(date(2026, 12, 19), zone);
        let period = Period {
            preset: Preset::Month,
            ..Period::default()
        };
        let (from, to) = period.bounds(now, zone);
        assert_eq!(from, millis(date(2026, 12, 1), zone));
        assert_eq!(to, millis(date(2027, 1, 1), zone));
    }

    #[test]
    fn a_range_is_inclusive_on_both_ends_and_kept_across_presets() {
        let zone = chrono_tz::Asia::Makassar;
        let now = millis(date(2026, 12, 19), zone);
        let mut period = Period {
            preset: Preset::Range,
            start: Some(date(2026, 12, 12)),
            end: Some(date(2026, 12, 18)),
        };
        let (from, to) = period.bounds(now, zone);
        assert_eq!(from, millis(date(2026, 12, 12), zone));
        assert_eq!(to, millis(date(2026, 12, 19), zone));
        assert_eq!(period.chip_label(), "12-18 Des");
        period.end = Some(date(2027, 1, 3));
        assert_eq!(period.chip_label(), "12 Des-3 Jan");
        period.end = Some(date(2026, 12, 18));

        period.preset = Preset::Today;
        assert_eq!(
            (period.start, period.end),
            (Some(date(2026, 12, 12)), Some(date(2026, 12, 18)))
        );
    }

    #[test]
    fn an_incomplete_range_falls_back_to_today() {
        let zone = chrono_tz::Asia::Makassar;
        let now = millis(date(2026, 12, 19), zone);
        let period = Period {
            preset: Preset::Range,
            start: Some(date(2026, 12, 12)),
            end: None,
        };
        assert_eq!(
            period.bounds(now, zone),
            (
                millis(date(2026, 12, 19), zone),
                millis(date(2026, 12, 20), zone)
            )
        );
    }

    #[test]
    fn products_are_grouped_and_sorted_by_qty() {
        let orders = vec![order(1, 0, 100_000), order(2, 0, 50_000)];
        let items = vec![
            item(1, 11, "1", "Pempek bulat", 80_000, 1),
            item(2, 12, "1", "Pempek bulat", 80_000, 2),
            item(2, 13, "2", "Pemsoy", 50_000, 1),
        ];
        let summary = summarize(&orders, &items);
        assert_eq!(summary.order_count, 2);
        assert_eq!(summary.revenue, 150_000);
        assert_eq!(summary.item_qty, 4);
        assert_eq!(summary.unique_products, 2);
        assert_eq!(summary.products[0].name, "Pempek bulat");
        assert_eq!(summary.products[0].qty, 3);
        assert_eq!(summary.products[0].revenue, 240_000);
        assert!(summary.daily.is_empty());
    }

    #[test]
    fn a_deleted_product_still_appears_from_the_snapshot() {
        let items = vec![item(1, 11, "99", "Produk lama", 10_000, 2)];
        let summary = summarize(&[], &items);
        assert_eq!(summary.products[0].name, "Produk lama");
        assert_eq!(summary.products[0].qty, 2);
    }

    #[test]
    fn the_daily_chart_has_one_entry_per_day_including_empty_days() {
        let zone = chrono_tz::Asia::Makassar;
        let first = millis(date(2026, 12, 12), zone);
        let orders = vec![
            order(1, first + 3_600_000, 90_000),
            order(2, first + 86_400_000 + 7_200_000, 45_000),
            order(3, first + 3 * 86_400_000, 10_000),
        ];
        let mut summary = Summary::default();
        fill_daily(&mut summary, &orders, first, first + 4 * 86_400_000, zone);
        assert_eq!(summary.daily.len(), 4);
        assert_eq!(summary.daily[0], (date(2026, 12, 12), 90_000));
        assert_eq!(summary.daily[1], (date(2026, 12, 13), 45_000));
        assert_eq!(summary.daily[2], (date(2026, 12, 14), 0));
        assert_eq!(summary.daily[3], (date(2026, 12, 15), 10_000));
    }
}
