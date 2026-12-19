//! Aggregation of saved orders into report totals.

use std::collections::BTreeMap;

use chrono::{NaiveDate, TimeZone, Utc};
use chrono_tz::Tz;

use crate::error::ReportError;
use crate::model::{
    DailyTotal, ProductReport, ProductSales, ReportOrderInput, ReportPeriod, TransactionReport,
    TransactionRow,
};
use crate::period::{parse_zone, period_bounds};

/// Totals for the Transactions tab.
///
/// Revenue is the stored `grand_total` (already net of discount and including
/// shipping and tax). Only orders whose `created_at` falls inside the period
/// are counted.
pub fn summarize_transactions(
    period: &ReportPeriod,
    orders: &[ReportOrderInput],
) -> Result<TransactionReport, ReportError> {
    let zone = parse_zone(&period.zone_id)?;
    let bounds = period_bounds(period)?;
    let mut order_count: u32 = 0;
    let mut revenue: i64 = 0;
    let mut daily: BTreeMap<NaiveDate, (u32, i64)> = BTreeMap::new();
    let mut rows: Vec<TransactionRow> = Vec::new();

    for order in orders {
        if !in_period(order.created_at, &bounds) {
            continue;
        }
        order_count = order_count.checked_add(1).ok_or(ReportError::Overflow)?;
        revenue = revenue
            .checked_add(order.grand_total)
            .ok_or(ReportError::Overflow)?;
        let day = local_date(order.created_at, zone)?;
        let entry = daily.entry(day).or_insert((0, 0));
        entry.0 = entry.0.checked_add(1).ok_or(ReportError::Overflow)?;
        entry.1 = entry
            .1
            .checked_add(order.grand_total)
            .ok_or(ReportError::Overflow)?;
        let item_count = order.items.iter().try_fold(0u32, |sum, item| {
            sum.checked_add(item.qty).ok_or(ReportError::Overflow)
        })?;
        rows.push(TransactionRow {
            id: order.id,
            created_at: order.created_at,
            date: day.format("%Y-%m-%d").to_string(),
            customer_name: order.customer_name.trim().to_string(),
            payment_method: order.payment_method.clone(),
            grand_total: order.grand_total,
            item_count,
        });
    }
    rows.sort_by(|a, b| {
        b.created_at
            .cmp(&a.created_at)
            .then_with(|| b.id.cmp(&a.id))
    });

    let average = if order_count == 0 {
        0
    } else {
        revenue / i64::from(order_count)
    };
    let daily = daily
        .into_iter()
        .map(|(date, (order_count, revenue))| DailyTotal {
            date: date.format("%Y-%m-%d").to_string(),
            order_count,
            revenue,
        })
        .collect();

    Ok(TransactionReport {
        order_count,
        revenue,
        average,
        daily,
        rows,
    })
}

/// Totals for the Products tab.
///
/// Lines are grouped by catalog id; old lines without one fall back to the
/// normalized name. The displayed name and badge are the newest snapshot in
/// the period, so a renamed product stays one row. Lines with
/// [`ReportItemInput::visible`] `false` are skipped here only; the
/// Transactions tab keeps counting them.
pub fn summarize_products(
    period: &ReportPeriod,
    orders: &[ReportOrderInput],
) -> Result<ProductReport, ReportError> {
    let bounds = period_bounds(period)?;
    let mut groups: BTreeMap<String, Accumulator> = BTreeMap::new();

    for order in orders {
        if !in_period(order.created_at, &bounds) {
            continue;
        }
        for item in &order.items {
            if !item.visible {
                continue;
            }
            let key = group_key(item);
            let group = groups.entry(key).or_default();
            group.qty = group
                .qty
                .checked_add(u64::from(item.qty))
                .ok_or(ReportError::Overflow)?;
            let line = item
                .unit_price
                .checked_mul(i64::from(item.qty))
                .ok_or(ReportError::Overflow)?;
            group.revenue = group
                .revenue
                .checked_add(line)
                .ok_or(ReportError::Overflow)?;
            let stamp = (order.created_at, order.id);
            if group.latest.is_none_or(|latest| stamp >= latest) {
                group.latest = Some(stamp);
                group.name = display_name(&item.name);
                group.badge_label = item.badge_label.clone();
            }
        }
    }

    let mut rows: Vec<ProductSales> = groups
        .into_iter()
        .map(|(key, group)| ProductSales {
            key,
            name: group.name,
            badge_label: group.badge_label,
            qty: group.qty,
            revenue: group.revenue,
        })
        .collect();
    rows.sort_by(|a, b| {
        b.revenue
            .cmp(&a.revenue)
            .then_with(|| b.qty.cmp(&a.qty))
            .then_with(|| a.name.cmp(&b.name))
    });

    let mut total_qty: u64 = 0;
    let mut revenue: i64 = 0;
    for row in &rows {
        total_qty = total_qty
            .checked_add(row.qty)
            .ok_or(ReportError::Overflow)?;
        revenue = revenue
            .checked_add(row.revenue)
            .ok_or(ReportError::Overflow)?;
    }
    let unique_products = u32::try_from(rows.len()).map_err(|_| ReportError::Overflow)?;
    Ok(ProductReport {
        total_qty,
        revenue,
        unique_products,
        rows,
    })
}

fn in_period(created_at: i64, bounds: &crate::model::PeriodBounds) -> bool {
    created_at >= bounds.start_millis && created_at < bounds.end_millis
}

fn local_date(millis: i64, zone: Tz) -> Result<NaiveDate, ReportError> {
    Utc.timestamp_millis_opt(millis)
        .single()
        .map(|instant| instant.with_timezone(&zone).date_naive())
        .ok_or_else(|| ReportError::InvalidRange {
            reason: format!("timestamp {millis} is outside the supported calendar"),
        })
}

fn group_key(item: &crate::model::ReportItemInput) -> String {
    let id = item.product_id.trim();
    if id.is_empty() {
        format!("name:{}", normalize_name(&item.name))
    } else {
        format!("id:{id}")
    }
}

fn normalize_name(name: &str) -> String {
    name.split_whitespace()
        .collect::<Vec<_>>()
        .join(" ")
        .to_lowercase()
}

fn display_name(name: &str) -> String {
    let trimmed = name.trim();
    if trimmed.is_empty() {
        "Tanpa nama".to_string()
    } else {
        trimmed.to_string()
    }
}

#[derive(Default)]
struct Accumulator {
    qty: u64,
    revenue: i64,
    name: String,
    badge_label: String,
    latest: Option<(i64, i64)>,
}
