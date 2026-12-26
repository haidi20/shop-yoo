//! Read-only reader of the Room database for the Report screen.
//!
//! Room stays the only writer and migrator; this module only opens the file
//! with `SQLITE_OPEN_READ_ONLY`, checks `PRAGMA user_version`, and walks orders
//! with a keyset cursor so memory stays bounded by one page instead of the
//! whole history. No statement here creates, alters, or writes anything.

use std::path::Path;
use std::sync::OnceLock;

use rusqlite::{Connection, OpenFlags};

use crate::aggregate::{ProductsAccumulator, TransactionsAccumulator};
use crate::cancel::CancelToken;
use crate::error::ReportError;
use crate::model::{
    PeriodBounds, ProductReport, ReportItemInput, ReportOrderInput, ReportPeriod, TransactionReport,
};

/// First Room schema version whose `orders`/`order_items` layout this reads.
pub const MIN_SCHEMA: i32 = 8;
/// Newest Room schema version this build was written against.
pub const MAX_SCHEMA: i32 = 17;
/// Orders fetched per keyset page; the page is dropped before the next one.
pub const PAGE_SIZE: i64 = 500;
/// Upper bound on pages, so a corrupt cursor can never loop forever.
pub const MAX_PAGES: u32 = 200_000;
/// Longest window one report may scan, in days.
///
/// A year of daily orders is already ~150 pages at 500 rows/page; beyond this
/// the read stops being "a report" and becomes a full-table export. The picker
/// caps the same length, so this is the backstop for a hand-built window.
pub const MAX_RANGE_DAYS: i64 = 366;
/// SQLite page cache cap, so the OS file cache does not hide our own memory.
const CACHE_KIB: i64 = 2_000;
/// How long a reader waits for Room's writer before failing with busy.
const BUSY_TIMEOUT_MS: u32 = 5_000;
/// Transaction rows kept for the list; the rest only feed the totals.
pub const TRANSACTION_ROW_LIMIT: usize = 200;
/// Distinct products tracked exactly; beyond it totals stay exact but the
/// product list is marked truncated.
pub const PRODUCT_GROUP_LIMIT: usize = 5_000;

/// Column list of `orders`, expanded as a literal so `concat!` can use it.
///
/// Ids, the period key, and the three totals the tabs show. Table-wide
/// columns (`discount_percent`, `shipping_idr`, `tax_percent`, `mode`,
/// `instructions`, `customer_phone`, `date_text`, `updated_at`, the custom
/// charge pair) are never read, so a page stays small.
macro_rules! order_columns {
    () => {
        "id, created_at, grand_total, customer_name, payment_method"
    };
}

/// Columns the report reads from `orders`; nothing else is selected.
pub const ORDER_COLUMNS: &str = order_columns!();

/// Columns the report reads from `order_items`; `subtitle` and `id` are not
/// needed because grouping uses `product_id` and the name/badge snapshot.
pub const ITEM_COLUMNS: &str = "order_id, product_id, name, badge_label, price, qty";

/// The keyset page query of [`read_page`], exposed so tests can assert its
/// query plan uses `orders(created_at, id)`.
///
/// The period predicate (`created_at >= ?1 AND created_at < ?2`) is the window
/// Kotlin resolved and passed in; the keyset clause after it is internal
/// pagination, not a second filter.
pub const ORDERS_PAGE_SQL: &str = concat!(
    "SELECT ",
    order_columns!(),
    " FROM orders \
     WHERE created_at >= ?1 AND created_at < ?2 \
       AND (created_at < ?3 OR (created_at = ?3 AND id < ?4)) \
     ORDER BY created_at DESC, id DESC \
     LIMIT ?5"
);

/// Both tabs for one period, read straight from the database.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReportResult {
    /// Transactions tab totals and rows.
    pub transactions: TransactionReport,
    /// Products tab totals, with hidden products skipped.
    pub products: ProductReport,
    /// Orders read across all pages.
    pub scanned_orders: u64,
}

/// Opens `db_path` read-only and summarizes both tabs for `period`.
///
/// `hidden_product_ids` are catalog products the cashier hid from the
/// Products tab; a line with no catalog entry (or an id outside the set) stays
/// visible. The Transactions tab always counts every line.
pub fn summarize_from_db(
    db_path: &Path,
    period: &ReportPeriod,
    hidden_product_ids: &[String],
) -> Result<ReportResult, ReportError> {
    let bounds = crate::period::period_bounds(period)?;
    summarize_from_db_bounds_with_page_budget(db_path, &bounds, hidden_product_ids, MAX_PAGES)
}

/// Both tabs for a window the caller already resolved.
///
/// Kotlin computes `bounds` (start/end UTC millis + store zone) and passes it,
/// so the SQL `WHERE created_at >= ?1 AND created_at < ?2` is exactly the
/// window the app decided on. Rust does not re-derive it on this path.
pub fn summarize_from_db_bounds(
    db_path: &Path,
    bounds: &PeriodBounds,
    hidden_product_ids: &[String],
) -> Result<ReportResult, ReportError> {
    summarize_from_db_bounds_with_page_budget(db_path, bounds, hidden_product_ids, MAX_PAGES)
}

/// Same as [`summarize_from_db`] with a caller-chosen page budget.
///
/// Exists so a test can prove the termination guard without generating
/// hundreds of millions of orders; production always passes [`MAX_PAGES`].
#[doc(hidden)]
pub fn summarize_from_db_with_page_budget(
    db_path: &Path,
    period: &ReportPeriod,
    hidden_product_ids: &[String],
    page_budget: u32,
) -> Result<ReportResult, ReportError> {
    let bounds = crate::period::period_bounds(period)?;
    summarize_from_db_bounds_with_page_budget(db_path, &bounds, hidden_product_ids, page_budget)
}

/// Same as [`summarize_from_db_bounds`] with a caller-chosen page budget.
#[doc(hidden)]
pub fn summarize_from_db_bounds_with_page_budget(
    db_path: &Path,
    bounds: &PeriodBounds,
    hidden_product_ids: &[String],
    page_budget: u32,
) -> Result<ReportResult, ReportError> {
    summarize_from_db_cancellable(
        db_path,
        bounds,
        hidden_product_ids,
        page_budget,
        &CancelToken::new(),
    )
}

/// Same as [`summarize_from_db_bounds`], stopping between pages when
/// `cancel` is set.
///
/// The FFI call is blocking, so a coroutine cancellation cannot reach it;
/// Kotlin cancels the token instead, and the read returns
/// [`ReportError::Cancelled`] after at most one page.
pub fn summarize_from_db_cancellable(
    db_path: &Path,
    bounds: &PeriodBounds,
    hidden_product_ids: &[String],
    page_budget: u32,
    cancel: &CancelToken,
) -> Result<ReportResult, ReportError> {
    let connection = open_read_only(db_path)?;
    read_report(&connection, bounds, hidden_product_ids, page_budget, cancel)
}

/// Opens an existing database without ever creating or migrating it.
pub(crate) fn open_read_only(db_path: &Path) -> Result<Connection, ReportError> {
    if !db_path.is_file() {
        return Err(ReportError::DatabaseUnavailable);
    }
    let connection = Connection::open_with_flags(
        db_path,
        OpenFlags::SQLITE_OPEN_READ_ONLY | OpenFlags::SQLITE_OPEN_NO_MUTEX,
    )
    .map_err(map_open_error)?;
    connection
        .busy_timeout(std::time::Duration::from_millis(u64::from(BUSY_TIMEOUT_MS)))
        .map_err(map_sql_error)?;
    // Negative cache_size means KiB; it only limits SQLite's own cache.
    connection
        .execute_batch(&format!("PRAGMA cache_size = -{CACHE_KIB};"))
        .map_err(map_sql_error)?;
    let version: i32 = connection
        .query_row("PRAGMA user_version", [], |row| row.get(0))
        .map_err(map_sql_error)?;
    if !(MIN_SCHEMA..=MAX_SCHEMA).contains(&version) {
        return Err(ReportError::UnsupportedSchema {
            found: version,
            min: MIN_SCHEMA,
            max: MAX_SCHEMA,
        });
    }
    Ok(connection)
}

/// Walks the period page by page and aggregates as it goes.
///
/// Each page is folded into the accumulators and dropped, so memory is one
/// page plus the bounded accumulators, never the whole period.
///
/// `bounds` is the window the caller put in the SQL `WHERE`; the accumulators
/// are built with it instead of resolving the period a second time.
fn read_report(
    connection: &Connection,
    bounds: &PeriodBounds,
    hidden_product_ids: &[String],
    page_budget: u32,
    cancel: &CancelToken,
) -> Result<ReportResult, ReportError> {
    check_range(bounds)?;
    // One hash set per call: the filter is O(1) per item, not O(hidden).
    let hidden: std::collections::HashSet<&str> =
        hidden_product_ids.iter().map(String::as_str).collect();
    let zone = crate::period::parse_zone(&bounds.zone_id)?;
    let mut transactions =
        TransactionsAccumulator::with_bounds(zone, bounds.clone(), Some(TRANSACTION_ROW_LIMIT));
    let mut products =
        ProductsAccumulator::with_bounds(bounds.clone(), Some(PRODUCT_GROUP_LIMIT), None);
    let mut cursor: Option<(i64, i64)> = None;
    let mut scanned: u64 = 0;
    let mut pages: u32 = 0;
    loop {
        pages += 1;
        if pages > page_budget {
            return Err(ReportError::PageLimitReached { pages: page_budget });
        }
        if cancel.is_cancelled() {
            return Err(ReportError::Cancelled);
        }
        let page = read_page(connection, bounds.start_millis, bounds.end_millis, cursor)?;
        let Some((last, count)) = page
            .last()
            .map(|order| ((order.created_at, order.id), page.len()))
        else {
            break;
        };
        scanned += count as u64;
        // Pages are newest first; the transaction list keeps the first rows.
        for mut order in page {
            for item in &mut order.items {
                item.visible = !hidden.contains(item.product_id.as_str());
            }
            transactions.push(&order)?;
            products.push(&order)?;
        }
        cursor = Some(last);
    }
    Ok(ReportResult {
        transactions: transactions.finish(),
        products: products.finish()?,
        scanned_orders: scanned,
    })
}

/// One keyset page, newest first, with its items loaded by `IN (...)`.
/// Rejects a window longer than [`MAX_RANGE_DAYS`] before any row is read.
///
/// The bound is half-open, so one picked day is `86_400_000` ms of span and a
/// leap-year picker range is `366` such spans. Days are rounded to the nearest
/// whole day so a local day that is 23 or 25 hours long at a DST change still
/// counts as one day instead of being rejected by a rounding edge.
pub fn check_range(bounds: &PeriodBounds) -> Result<(), ReportError> {
    let span = bounds.end_millis.saturating_sub(bounds.start_millis);
    if span <= 0 {
        // Empty or inverted windows read nothing; not a length error.
        return Ok(());
    }
    let days = (span + 43_200_000) / 86_400_000;
    if days > MAX_RANGE_DAYS {
        return Err(ReportError::RangeTooLong {
            days,
            max_days: MAX_RANGE_DAYS,
        });
    }
    Ok(())
}

fn read_page(
    connection: &Connection,
    start_millis: i64,
    end_millis: i64,
    cursor: Option<(i64, i64)>,
) -> Result<Vec<ReportOrderInput>, ReportError> {
    let (cursor_at, cursor_id) = cursor.unwrap_or((i64::MAX, i64::MAX));
    let mut statement = connection
        .prepare_cached(ORDERS_PAGE_SQL)
        .map_err(map_sql_error)?;
    let mut page: Vec<ReportOrderInput> = statement
        .query_map(
            rusqlite::params![start_millis, end_millis, cursor_at, cursor_id, PAGE_SIZE],
            |row| {
                Ok(ReportOrderInput {
                    id: row.get(0)?,
                    created_at: row.get(1)?,
                    grand_total: row.get(2)?,
                    customer_name: row.get(3)?,
                    payment_method: row.get(4)?,
                    items: Vec::new(),
                })
            },
        )
        .map_err(map_sql_error)?
        .collect::<Result<_, _>>()
        .map_err(map_sql_error)?;
    if page.is_empty() {
        return Ok(page);
    }
    let sql = if page.len() as i64 == PAGE_SIZE {
        full_page_items_sql()
    } else {
        items_sql(page.len())
    };
    // A full page always has the same SQL text, so the statement is reused.
    let mut items_statement = connection.prepare_cached(&sql).map_err(map_sql_error)?;
    let ids = page.iter().map(|order| order.id);
    let mut rows = items_statement
        .query(rusqlite::params_from_iter(ids))
        .map_err(map_sql_error)?;
    let mut per_order: std::collections::HashMap<i64, usize> = std::collections::HashMap::new();
    for (index, order) in page.iter().enumerate() {
        per_order.insert(order.id, index);
    }
    while let Some(row) = rows.next().map_err(map_sql_error)? {
        let order_id: i64 = row.get(0).map_err(map_sql_error)?;
        let qty: i64 = row.get(5).map_err(map_sql_error)?;
        let qty = u32::try_from(qty).map_err(|_| ReportError::MalformedRow {
            reason: format!("qty {qty} is outside 0..={}", u32::MAX),
        })?;
        let Some(index) = per_order.get(&order_id) else {
            continue;
        };
        page[*index].items.push(ReportItemInput {
            product_id: row.get(1).map_err(map_sql_error)?,
            name: row.get(2).map_err(map_sql_error)?,
            badge_label: row.get(3).map_err(map_sql_error)?,
            unit_price: row.get(4).map_err(map_sql_error)?,
            qty,
            visible: true,
        });
    }
    Ok(page)
}

/// `SELECT ... WHERE order_id IN (?1..?N)` for `count` ids.
pub fn items_sql(count: usize) -> String {
    let placeholders = (0..count)
        .map(|index| format!("?{}", index + 1))
        .collect::<Vec<_>>()
        .join(", ");
    format!("SELECT {ITEM_COLUMNS} FROM order_items WHERE order_id IN ({placeholders})")
}

/// Cached SQL of a full page, the common case.
fn full_page_items_sql() -> String {
    static SQL: OnceLock<String> = OnceLock::new();
    SQL.get_or_init(|| items_sql(PAGE_SIZE as usize)).clone()
}

/// Maps an open failure: a missing file is a user problem, not a bug.
fn map_open_error(error: rusqlite::Error) -> ReportError {
    match error {
        rusqlite::Error::SqliteFailure(_, _) => ReportError::DatabaseUnavailable,
        _ => ReportError::DatabaseUnavailable,
    }
}

/// Maps SQLite failures to the structured errors the UI knows how to show.
pub(crate) fn map_sql_error(error: rusqlite::Error) -> ReportError {
    match &error {
        rusqlite::Error::SqliteFailure(code, _) => match code.code {
            rusqlite::ErrorCode::DatabaseBusy | rusqlite::ErrorCode::DatabaseLocked => {
                ReportError::DatabaseBusy
            }
            rusqlite::ErrorCode::DatabaseCorrupt | rusqlite::ErrorCode::NotADatabase => {
                ReportError::MalformedRow {
                    reason: "database file is corrupt".to_string(),
                }
            }
            _ => ReportError::DatabaseUnavailable,
        },
        rusqlite::Error::QueryReturnedNoRows => ReportError::MalformedRow {
            reason: "expected one row".to_string(),
        },
        _ => ReportError::DatabaseUnavailable,
    }
}
