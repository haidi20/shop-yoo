//! Aggregation of saved orders into report totals.
//!
//! The same accumulators serve two callers: the in-memory API
//! ([`summarize_transactions`], [`summarize_products`]) which keeps every row,
//! and the database reader, which feeds them page by page with a row and group
//! limit so memory stays bounded no matter how much history exists.

use std::collections::BTreeMap;

use chrono::{NaiveDate, TimeZone, Utc};
use chrono_tz::Tz;

use crate::error::ReportError;
use crate::model::{
    DailyTotal, PeriodBounds, ProductReport, ProductSales, ReportOrderInput, ReportPeriod,
    TransactionReport, TransactionRow,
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
    let mut accumulator = TransactionsAccumulator::new(period, None)?;
    for order in orders {
        accumulator.push(order)?;
    }
    Ok(accumulator.finish())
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
    let mut accumulator = ProductsAccumulator::new(period, None, None)?;
    for order in orders {
        accumulator.push(order)?;
    }
    accumulator.finish()
}

/// Streaming totals of the Transactions tab.
///
/// `row_limit` caps the stored [`TransactionRow`]s (the first ones pushed win,
/// so feed newest first); totals and the daily breakdown always cover every
/// order in the period. [`TransactionsAccumulator::finish`] reports whether
/// rows were dropped through [`TransactionReport::rows_truncated`].
pub struct TransactionsAccumulator {
    zone: Tz,
    bounds: PeriodBounds,
    order_count: u32,
    revenue: i64,
    daily: BTreeMap<NaiveDate, (u32, i64)>,
    rows: Vec<TransactionRow>,
    row_limit: Option<usize>,
    rows_truncated: bool,
}

impl TransactionsAccumulator {
    /// Resolves the period once, so every pushed order is judged cheaply.
    pub fn new(period: &ReportPeriod, row_limit: Option<usize>) -> Result<Self, ReportError> {
        let bounds = period_bounds(period)?;
        let zone = parse_zone(&period.zone_id)?;
        Ok(Self::with_bounds(zone, bounds, row_limit))
    }

    /// Same as [`TransactionsAccumulator::new`], but judged against a window
    /// and zone the caller already resolved.
    ///
    /// The database reader passes the very bounds it puts in the SQL `WHERE`,
    /// so a row can never be counted here but missed there (or the reverse).
    pub fn with_bounds(zone: Tz, bounds: PeriodBounds, row_limit: Option<usize>) -> Self {
        Self {
            zone,
            bounds,
            order_count: 0,
            revenue: 0,
            daily: BTreeMap::new(),
            rows: Vec::new(),
            row_limit,
            rows_truncated: false,
        }
    }

    /// Adds one order; orders outside the period are ignored.
    pub fn push(&mut self, order: &ReportOrderInput) -> Result<(), ReportError> {
        if !in_period(order.created_at, &self.bounds) {
            return Ok(());
        }
        self.order_count = self
            .order_count
            .checked_add(1)
            .ok_or(ReportError::Overflow)?;
        self.revenue = self
            .revenue
            .checked_add(order.grand_total)
            .ok_or(ReportError::Overflow)?;
        let day = local_date(order.created_at, self.zone)?;
        let entry = self.daily.entry(day).or_insert((0, 0));
        entry.0 = entry.0.checked_add(1).ok_or(ReportError::Overflow)?;
        entry.1 = entry
            .1
            .checked_add(order.grand_total)
            .ok_or(ReportError::Overflow)?;
        if self.row_limit.is_some_and(|limit| self.rows.len() >= limit) {
            self.rows_truncated = true;
        } else {
            let item_count = order.items.iter().try_fold(0u32, |sum, item| {
                sum.checked_add(item.qty).ok_or(ReportError::Overflow)
            })?;
            self.rows.push(TransactionRow {
                id: order.id,
                created_at: order.created_at,
                date: day.format("%Y-%m-%d").to_string(),
                customer_name: order.customer_name.trim().to_string(),
                payment_method: order.payment_method.clone(),
                grand_total: order.grand_total,
                item_count,
            });
        }
        Ok(())
    }

    /// Final report; rows are newest first.
    pub fn finish(mut self) -> TransactionReport {
        self.rows.sort_by(|a, b| {
            b.created_at
                .cmp(&a.created_at)
                .then_with(|| b.id.cmp(&a.id))
        });
        let average = if self.order_count == 0 {
            0
        } else {
            self.revenue / i64::from(self.order_count)
        };
        let daily = self
            .daily
            .into_iter()
            .map(|(date, (order_count, revenue))| DailyTotal {
                date: date.format("%Y-%m-%d").to_string(),
                order_count,
                revenue,
            })
            .collect();
        TransactionReport {
            order_count: self.order_count,
            revenue: self.revenue,
            average,
            daily,
            rows: self.rows,
            rows_truncated: self.rows_truncated,
        }
    }
}

/// Streaming totals of the Products tab.
///
/// `group_limit` caps how many distinct products are tracked exactly; lines
/// beyond it are folded into one overflow bucket so totals stay exact while
/// memory stays bounded. `row_limit` caps the displayed rows after sorting by
/// revenue. Both are `None` for the in-memory API, which is exact by design.
pub struct ProductsAccumulator {
    bounds: PeriodBounds,
    groups: BTreeMap<String, Accumulator>,
    total_qty: u64,
    revenue: i64,
    group_limit: Option<usize>,
    row_limit: Option<usize>,
    unique_products: u32,
    products_truncated: bool,
}

impl ProductsAccumulator {
    /// Resolves the period once, so every pushed order is judged cheaply.
    pub fn new(
        period: &ReportPeriod,
        group_limit: Option<usize>,
        row_limit: Option<usize>,
    ) -> Result<Self, ReportError> {
        let bounds = period_bounds(period)?;
        Ok(Self::with_bounds(bounds, group_limit, row_limit))
    }

    /// Same as [`ProductsAccumulator::new`], but without resolving the period.
    ///
    /// The database reader already resolved it (and put it in the SQL
    /// `WHERE`), so resolving it again would only risk a second answer.
    pub fn with_bounds(
        bounds: PeriodBounds,
        group_limit: Option<usize>,
        row_limit: Option<usize>,
    ) -> Self {
        Self {
            bounds,
            groups: BTreeMap::new(),
            total_qty: 0,
            revenue: 0,
            group_limit,
            row_limit,
            unique_products: 0,
            products_truncated: false,
        }
    }

    /// Adds the visible lines of one order; orders outside the period are ignored.
    pub fn push(&mut self, order: &ReportOrderInput) -> Result<(), ReportError> {
        if !in_period(order.created_at, &self.bounds) {
            return Ok(());
        }
        for item in &order.items {
            if !item.visible {
                continue;
            }
            let line_qty = u64::from(item.qty);
            let line_revenue = item
                .unit_price
                .checked_mul(i64::from(item.qty))
                .ok_or(ReportError::Overflow)?;
            self.total_qty = self
                .total_qty
                .checked_add(line_qty)
                .ok_or(ReportError::Overflow)?;
            self.revenue = self
                .revenue
                .checked_add(line_revenue)
                .ok_or(ReportError::Overflow)?;
            let key = group_key(item);
            if !self.groups.contains_key(&key)
                && self
                    .group_limit
                    .is_some_and(|limit| self.groups.len() >= limit)
            {
                self.products_truncated = true;
                continue;
            }
            let group = self.groups.entry(key).or_default();
            group.qty = group
                .qty
                .checked_add(line_qty)
                .ok_or(ReportError::Overflow)?;
            group.revenue = group
                .revenue
                .checked_add(line_revenue)
                .ok_or(ReportError::Overflow)?;
            let stamp = (order.created_at, order.id);
            if group.latest.is_none_or(|latest| stamp >= latest) {
                group.latest = Some(stamp);
                group.name = display_name(&item.name);
                group.badge_label = item.badge_label.clone();
            }
        }
        Ok(())
    }

    /// Final report; rows are sorted by revenue and capped by `row_limit`.
    pub fn finish(mut self) -> Result<ProductReport, ReportError> {
        let mut rows: Vec<ProductSales> = self
            .groups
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
        // With a group limit the count is a lower bound; the truncated flag
        // tells the UI that more distinct products exist.
        self.unique_products = u32::try_from(rows.len()).map_err(|_| ReportError::Overflow)?;
        if let Some(limit) = self.row_limit {
            if rows.len() > limit {
                rows.truncate(limit);
                self.products_truncated = true;
            }
        }
        Ok(ProductReport {
            total_qty: self.total_qty,
            revenue: self.revenue,
            unique_products: self.unique_products,
            rows,
            products_truncated: self.products_truncated,
        })
    }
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
