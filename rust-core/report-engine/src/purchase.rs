//! Supplier purchase summaries and per-supplier price suggestions.
//!
//! Like the report reader, this module only opens Room's file read-only. Room
//! remains the sole writer and migrator; every query here is a bounded keyset
//! walk or a small read using the purchase indexes.

use std::collections::BTreeMap;
use std::path::Path;

use chrono::{NaiveDate, TimeZone, Utc};
use rusqlite::{Connection, OptionalExtension};

use crate::db::{map_sql_error, open_read_only, MAX_PAGES, PAGE_SIZE};
use crate::error::ReportError;
use crate::model::{PeriodBounds, ReportPeriod};
use crate::period::{parse_zone, period_bounds};

/// Keyset page for the purchases in one period.
pub const PURCHASES_PAGE_SQL: &str = "SELECT id, purchased_at, total_idr, paid_idr \
     FROM purchases \
     WHERE purchased_at >= ?1 AND purchased_at < ?2 \
       AND (purchased_at < ?3 OR (purchased_at = ?3 AND id < ?4)) \
     ORDER BY purchased_at DESC, id DESC \
     LIMIT ?5";

/// The eight newest paid lines for one product and unit.
const PRICE_HISTORY_SQL: &str =
    "SELECT pi.unit_price, p.supplier_name, p.supplier_key, p.purchased_at \
     FROM purchase_items pi \
     JOIN purchases p ON p.id = pi.purchase_id \
     WHERE pi.product_id = ?1 AND pi.unit = ?2 AND pi.unit_price > 0 \
     ORDER BY p.purchased_at DESC, pi.id DESC \
     LIMIT 8";

/// One day of the purchase summary.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PurchaseDailyTotal {
    /// Local date as `yyyy-MM-dd`.
    pub date: String,
    /// Purchases recorded that day.
    pub purchase_count: u32,
    /// Sum of `total_idr` that day.
    pub spend: i64,
}

/// Totals for the purchase screen.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct PurchaseReport {
    /// Purchases inside the selected period.
    pub purchase_count: u32,
    /// Money spent inside the selected period.
    pub total_spend: i64,
    /// Money paid inside the selected period.
    pub total_paid: i64,
    /// All-time unpaid balance; never filtered by the selected period.
    pub outstanding: i64,
    /// Daily breakdown inside the selected period, oldest first.
    pub daily: Vec<PurchaseDailyTotal>,
}

/// Which supplier the suggested price came from.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum PriceSuggestionMatch {
    /// The most recent matching line was bought from the selected supplier.
    SameSupplier,
    /// No line in the eight newest came from the selected supplier.
    OtherSupplier,
}

/// Most recent paid price for one catalog product and unit.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PriceSuggestion {
    /// Last paid unit price in rupiah.
    pub price_idr: i64,
    /// Raw supplier name stored on that purchase; empty for legacy rows.
    pub supplier_name: String,
    /// Purchase timestamp, UTC epoch millis.
    pub purchased_at: i64,
    /// Whether the price came from the selected supplier or another one.
    pub match_kind: PriceSuggestionMatch,
}

/// One product/unit pair whose last paid price is wanted.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PriceLookupRequest {
    /// Catalog product id stored on the purchase line.
    pub product_id: String,
    /// Purchase unit, e.g. `kg`.
    pub unit: String,
}

/// Summarizes supplier purchases for `period`.
pub fn summarize_purchases_from_db(
    db_path: &Path,
    period: &ReportPeriod,
) -> Result<PurchaseReport, ReportError> {
    summarize_purchases_from_db_with_page_budget(db_path, period, MAX_PAGES)
}

/// Same as [`summarize_purchases_from_db`] with a caller-chosen page budget.
#[doc(hidden)]
pub fn summarize_purchases_from_db_with_page_budget(
    db_path: &Path,
    period: &ReportPeriod,
    page_budget: u32,
) -> Result<PurchaseReport, ReportError> {
    let bounds = purchase_bounds(period)?;
    let zone = parse_zone(&bounds.zone_id)?;
    let connection = open_read_only(db_path)?;
    if !has_table(&connection, "purchases")? {
        return Ok(PurchaseReport::default());
    }

    let mut accumulator = PurchaseAccumulator::new(zone);
    let mut cursor: Option<(i64, i64)> = None;
    let mut pages = 0u32;
    loop {
        pages += 1;
        if pages > page_budget {
            return Err(ReportError::PageLimitReached { pages: page_budget });
        }
        let page = read_purchase_page(&connection, &bounds, cursor)?;
        let is_last_page = page.len() < PAGE_SIZE as usize;
        let Some(last) = page.last().map(|row| (row.purchased_at, row.id)) else {
            break;
        };
        for row in page {
            accumulator.push(row)?;
        }
        if is_last_page {
            break;
        }
        cursor = Some(last);
    }
    let outstanding = read_outstanding(&connection)?;
    Ok(accumulator.finish(outstanding))
}

/// Returns the newest paid price for one product and unit.
pub fn suggest_purchase_price_from_db(
    db_path: &Path,
    product_id: &str,
    unit: &str,
    supplier_key: &str,
) -> Result<Option<PriceSuggestion>, ReportError> {
    let requests = vec![PriceLookupRequest {
        product_id: product_id.to_string(),
        unit: unit.to_string(),
    }];
    Ok(
        suggest_purchase_prices_from_db(db_path, &requests, supplier_key)?
            .pop()
            .flatten(),
    )
}

/// Returns the newest paid price for each requested product and unit.
///
/// One read-only connection and one cached statement serve every request, so a
/// picker that shows twelve rows pays the open/has-table cost once instead of
/// twelve times. Results are aligned with `requests`; `None` means no paid
/// history for that pair.
pub fn suggest_purchase_prices_from_db(
    db_path: &Path,
    requests: &[PriceLookupRequest],
    supplier_key: &str,
) -> Result<Vec<Option<PriceSuggestion>>, ReportError> {
    if requests.is_empty() {
        return Ok(Vec::new());
    }
    let connection = open_read_only(db_path)?;
    if !has_table(&connection, "purchases")? || !has_table(&connection, "purchase_items")? {
        return Ok(vec![None; requests.len()]);
    }
    let mut statement = connection
        .prepare_cached(PRICE_HISTORY_SQL)
        .map_err(map_sql_error)?;
    let mut results = Vec::with_capacity(requests.len());
    for request in requests {
        results.push(read_price_suggestion(
            &mut statement,
            &request.product_id,
            &request.unit,
            supplier_key,
        )?);
    }
    Ok(results)
}

fn read_price_suggestion(
    statement: &mut rusqlite::CachedStatement<'_>,
    product_id: &str,
    unit: &str,
    supplier_key: &str,
) -> Result<Option<PriceSuggestion>, ReportError> {
    let rows = statement
        .query_map(rusqlite::params![product_id, unit], |row| {
            Ok(PriceRow {
                price_idr: row.get(0)?,
                supplier_name: row.get(1)?,
                supplier_key: row.get(2)?,
                purchased_at: row.get(3)?,
            })
        })
        .map_err(map_sql_error)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(map_sql_error)?;
    let Some(first) = rows.first() else {
        return Ok(None);
    };
    let supplier_key = supplier_key.trim();
    let selected = if supplier_key.is_empty() {
        None
    } else {
        rows.iter().find(|row| row.supplier_key == supplier_key)
    };
    let (row, match_kind) = match selected {
        Some(row) => (row, PriceSuggestionMatch::SameSupplier),
        None => (first, PriceSuggestionMatch::OtherSupplier),
    };
    Ok(Some(PriceSuggestion {
        price_idr: row.price_idr,
        supplier_name: row.supplier_name.clone(),
        purchased_at: row.purchased_at,
        match_kind,
    }))
}

fn purchase_bounds(period: &ReportPeriod) -> Result<PeriodBounds, ReportError> {
    period_bounds(period)
}

fn has_table(connection: &Connection, table: &str) -> Result<bool, ReportError> {
    let found: Option<i64> = connection
        .query_row(
            "SELECT 1 FROM sqlite_master WHERE type = 'table' AND name = ?1",
            [table],
            |row| row.get(0),
        )
        .optional()
        .map_err(map_sql_error)?;
    Ok(found.is_some())
}

fn read_purchase_page(
    connection: &Connection,
    bounds: &PeriodBounds,
    cursor: Option<(i64, i64)>,
) -> Result<Vec<PurchaseRow>, ReportError> {
    let (cursor_at, cursor_id) = cursor.unwrap_or((i64::MAX, i64::MAX));
    let mut statement = connection
        .prepare_cached(PURCHASES_PAGE_SQL)
        .map_err(map_sql_error)?;
    let page = statement
        .query_map(
            rusqlite::params![
                bounds.start_millis,
                bounds.end_millis,
                cursor_at,
                cursor_id,
                PAGE_SIZE
            ],
            |row| {
                Ok(PurchaseRow {
                    id: row.get(0)?,
                    purchased_at: row.get(1)?,
                    total_idr: row.get(2)?,
                    paid_idr: row.get(3)?,
                })
            },
        )
        .map_err(map_sql_error)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(map_sql_error)?;
    for row in &page {
        if row.total_idr < 0 || row.paid_idr < 0 {
            return Err(ReportError::MalformedRow {
                reason: format!("purchase {} has a negative amount", row.id),
            });
        }
    }
    Ok(page)
}

fn read_outstanding(connection: &Connection) -> Result<i64, ReportError> {
    let mut statement = connection
        .prepare("SELECT total_idr, paid_idr FROM purchases WHERE paid_idr < total_idr")
        .map_err(map_sql_error)?;
    let mut rows = statement.query([]).map_err(map_sql_error)?;
    let mut outstanding = 0i64;
    while let Some(row) = rows.next().map_err(map_sql_error)? {
        let total: i64 = row.get(0).map_err(map_sql_error)?;
        let paid: i64 = row.get(1).map_err(map_sql_error)?;
        if total < 0 || paid < 0 {
            return Err(ReportError::MalformedRow {
                reason: "purchase has a negative amount".to_string(),
            });
        }
        outstanding = outstanding
            .checked_add(total - paid)
            .ok_or(ReportError::Overflow)?;
    }
    Ok(outstanding)
}

struct PurchaseAccumulator {
    zone: chrono_tz::Tz,
    purchase_count: u32,
    total_spend: i64,
    total_paid: i64,
    daily: BTreeMap<NaiveDate, (u32, i64)>,
}

impl PurchaseAccumulator {
    fn new(zone: chrono_tz::Tz) -> Self {
        Self {
            zone,
            purchase_count: 0,
            total_spend: 0,
            total_paid: 0,
            daily: BTreeMap::new(),
        }
    }

    fn push(&mut self, row: PurchaseRow) -> Result<(), ReportError> {
        self.purchase_count = self
            .purchase_count
            .checked_add(1)
            .ok_or(ReportError::Overflow)?;
        self.total_spend = self
            .total_spend
            .checked_add(row.total_idr)
            .ok_or(ReportError::Overflow)?;
        self.total_paid = self
            .total_paid
            .checked_add(row.paid_idr)
            .ok_or(ReportError::Overflow)?;
        let day = Utc
            .timestamp_millis_opt(row.purchased_at)
            .single()
            .map(|instant| instant.with_timezone(&self.zone).date_naive())
            .ok_or_else(|| ReportError::InvalidRange {
                reason: format!("timestamp {} is outside the calendar", row.purchased_at),
            })?;
        let entry = self.daily.entry(day).or_insert((0, 0));
        entry.0 = entry.0.checked_add(1).ok_or(ReportError::Overflow)?;
        entry.1 = entry
            .1
            .checked_add(row.total_idr)
            .ok_or(ReportError::Overflow)?;
        Ok(())
    }

    fn finish(self, outstanding: i64) -> PurchaseReport {
        PurchaseReport {
            purchase_count: self.purchase_count,
            total_spend: self.total_spend,
            total_paid: self.total_paid,
            outstanding,
            daily: self
                .daily
                .into_iter()
                .map(|(date, (purchase_count, spend))| PurchaseDailyTotal {
                    date: date.format("%Y-%m-%d").to_string(),
                    purchase_count,
                    spend,
                })
                .collect(),
        }
    }
}

struct PurchaseRow {
    id: i64,
    purchased_at: i64,
    total_idr: i64,
    paid_idr: i64,
}

struct PriceRow {
    price_idr: i64,
    supplier_name: String,
    supplier_key: String,
    purchased_at: i64,
}
