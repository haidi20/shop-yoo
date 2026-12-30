//! UniFFI facade for the report maths in `report-engine`.
//!
//! Kotlin reads orders from Room, maps them to these records, and calls the
//! functions on a background dispatcher. Nothing here touches a database, a
//! file, or the clock: `now_millis` and the zone travel inside
//! [`ReportPeriod`], so a report can be recomputed and tested deterministically.
//!
//! The records below mirror `report-engine` 1:1 so the engine crate stays free
//! of FFI annotations; conversions live at the bottom of this file.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Arc;

use report_engine as engine;

/// Failure returned to Kotlin when a report cannot be computed.
///
/// Messages are short and safe to show: they name the zone or the range
/// problem, never a path or an endpoint.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum ReportError {
    /// `zone_id` is not a known IANA time zone.
    #[error("unknown time zone: {zone}")]
    InvalidZone {
        /// The zone string that was rejected.
        zone: String,
    },
    /// The picked range is missing, reversed, or out of the calendar.
    #[error("invalid date range: {reason}")]
    InvalidRange {
        /// Short explanation, e.g. `start is after end`.
        reason: String,
    },
    /// The window is longer than the app allows in one report.
    #[error("report range covers {days} days, more than the {max_days} allowed")]
    RangeTooLong {
        /// Length of the rejected window, in days.
        days: i64,
        /// Longest window this build accepts.
        max_days: i64,
    },
    /// The reader was stopped by its cancel token between two pages.
    #[error("report read was cancelled")]
    Cancelled,
    /// A sum no longer fits in `i64`/`u64`.
    #[error("report total overflowed")]
    Overflow,
    /// A native panic was caught at the FFI boundary.
    #[error("internal report error")]
    Internal,
    /// The database file is missing or cannot be opened read-only.
    #[error("report database is not readable")]
    DatabaseUnavailable,
    /// The database was written by a newer app than this build knows.
    #[error("report database schema is not supported")]
    UnsupportedSchema,
    /// Another connection kept the write lock past the busy timeout.
    #[error("report database is busy")]
    DatabaseBusy,
    /// A stored value could not be read as the expected type.
    #[error("report database row is malformed")]
    MalformedRow,
    /// The reader hit its page budget before the period ended.
    #[error("report reader stopped after {pages} pages")]
    PageLimitReached {
        /// Page budget the reader was given.
        pages: u32,
    },
}

impl ReportError {
    /// Message that is safe to show in the app.
    pub fn user_message(&self) -> &'static str {
        match self {
            Self::InvalidZone { .. } => "Zona waktu tidak dikenal",
            Self::InvalidRange { .. } => "Rentang tanggal tidak valid",
            Self::RangeTooLong { .. } => "Rentang terlalu panjang, perkecil rentangnya",
            Self::Cancelled => "Perhitungan dibatalkan",
            Self::Overflow => "Angka terlalu besar",
            Self::Internal => "Terjadi kesalahan internal",
            Self::DatabaseUnavailable => "Data tidak bisa dibaca",
            Self::UnsupportedSchema => "Perbarui aplikasi",
            Self::DatabaseBusy => "Data sedang dipakai, coba lagi",
            Self::MalformedRow => "Data rusak",
            Self::PageLimitReached { .. } => "Terlalu banyak data, perkecil rentangnya",
        }
    }
}

/// Period chosen on the Report screen.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ReportPreset {
    /// The current local day.
    Today,
    /// Monday through Sunday of the current calendar week.
    Week,
    /// The current calendar month.
    Month,
    /// A picked range, inclusive on both ends.
    Range,
    /// Everything from the epoch through the current local day.
    All,
}

/// One period request, including the clock and zone it must be judged in.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReportPeriod {
    /// Which preset the cashier picked.
    pub preset: ReportPreset,
    /// First day of a [`ReportPreset::Range`], as epoch days.
    pub start_epoch_day: Option<i64>,
    /// Last day of a [`ReportPreset::Range`], as epoch days (inclusive).
    pub end_epoch_day: Option<i64>,
    /// IANA zone of the store, e.g. `Asia/Makassar`.
    pub zone_id: String,
    /// Wall clock in UTC millis; passed in so the result is deterministic.
    pub now_millis: i64,
}

/// Half-open UTC window of a period: `[start_millis, end_millis)`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PeriodBounds {
    /// First instant inside the period.
    pub start_millis: i64,
    /// First instant after the period (exclusive).
    pub end_millis: i64,
    /// Zone used to compute the window.
    pub zone_id: String,
}

/// One product line of a saved order.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReportItemInput {
    /// Catalog id; may be stale or empty for old custom items.
    pub product_id: String,
    /// Name snapshot at save time.
    pub name: String,
    /// Badge label snapshot, e.g. `PB`.
    pub badge_label: String,
    /// Unit price at save time, in rupiah.
    pub unit_price: i64,
    /// Quantity sold on this line.
    pub qty: u32,
    /// Whether the product is shown in the Products tab.
    pub visible: bool,
}

/// One saved order, already read from Room by Kotlin.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReportOrderInput {
    /// Room row id.
    pub id: i64,
    /// UTC epoch millis of the order; the period is judged on this instant.
    pub created_at: i64,
    /// Stored total after discount, shipping and tax.
    pub grand_total: i64,
    /// Customer name, may be empty.
    pub customer_name: String,
    /// Payment method, may be empty.
    pub payment_method: String,
    /// Product lines of the order.
    pub items: Vec<ReportItemInput>,
}

/// One day in the daily breakdown.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct DailyTotal {
    /// Local date as `yyyy-MM-dd`.
    pub date: String,
    /// Orders created that day.
    pub order_count: u32,
    /// Sum of `grand_total` that day.
    pub revenue: i64,
}

/// One saved order inside the period, for the Transactions list.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TransactionRow {
    /// Room row id.
    pub id: i64,
    /// UTC epoch millis of the order.
    pub created_at: i64,
    /// Local date as `yyyy-MM-dd` in the store zone.
    pub date: String,
    /// Customer name snapshot, may be empty.
    pub customer_name: String,
    /// Payment method snapshot, may be empty.
    pub payment_method: String,
    /// Stored total after discount, shipping and tax.
    pub grand_total: i64,
    /// Sum of item quantities.
    pub item_count: u32,
}

/// Totals of the Transactions tab.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct TransactionReport {
    /// Orders inside the period.
    pub order_count: u32,
    /// Sum of `grand_total`.
    pub revenue: i64,
    /// `revenue / order_count`, floored; `0` when empty.
    pub average: i64,
    /// Days that had at least one order, oldest first.
    pub daily: Vec<DailyTotal>,
    /// Orders inside the period, newest first.
    pub rows: Vec<TransactionRow>,
    /// Whether `rows` was capped and more orders exist in the period.
    pub rows_truncated: bool,
}

/// One product row of the Products tab.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ProductSales {
    /// Stable grouping key (`id:<product id>` or `name:<normalized name>`).
    pub key: String,
    /// Newest name snapshot inside the period.
    pub name: String,
    /// Newest badge snapshot inside the period.
    pub badge_label: String,
    /// Units sold.
    pub qty: u64,
    /// `unit_price * qty` summed over lines.
    pub revenue: i64,
}

/// Totals of the Products tab.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ProductReport {
    /// Units sold across all rows.
    pub total_qty: u64,
    /// Product revenue across all rows.
    pub revenue: i64,
    /// Number of distinct rows.
    pub unique_products: u32,
    /// Rows sorted by revenue, then qty, then name.
    pub rows: Vec<ProductSales>,
    /// Whether some products were folded away by the display limit.
    pub products_truncated: bool,
}

/// Both tabs for one period, read straight from the database by Rust.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReportResult {
    /// Transactions tab totals and rows.
    pub transactions: TransactionReport,
    /// Products tab totals, with hidden products skipped.
    pub products: ProductReport,
    /// Orders read across all pages.
    pub scanned_orders: u64,
}

/// Run `operation`, converting a panic into [`ReportError::Internal`].
///
/// Panic payloads are never forwarded: they can contain paths or data the UI
/// should not see.
pub(crate) fn guard<T>(
    operation: impl FnOnce() -> Result<T, ReportError>,
) -> Result<T, ReportError> {
    match catch_unwind(AssertUnwindSafe(operation)) {
        Ok(result) => result,
        Err(_) => Err(ReportError::Internal),
    }
}

/// Resolve a period to its half-open UTC window.
///
/// Kotlin calls it to decide the window, then passes the result straight to
/// [`summarize_from_db_bounds`], so the SQL `WHERE` is the window the app
/// chose. The older [`summarize_from_db`] still resolves it on the Rust side
/// for callers that only have a [`ReportPeriod`].
#[uniffi::export]
pub fn report_period_bounds(period: ReportPeriod) -> Result<PeriodBounds, ReportError> {
    guard(|| Ok(engine::period_bounds(&period.into())?.into()))
}

/// Handle that lets Kotlin stop a running report between pages.
///
/// A report call blocks inside SQLite with no suspension point, so a
/// coroutine cancellation cannot reach it. Kotlin keeps this handle for the
/// call in flight and calls [`ReportCancelToken::cancel`] when the user
/// changes the filter or leaves the screen; the read then returns
/// [`ReportError::Cancelled`] after at most one page.
///
/// The handle is only ever cancelled, never reset: a new report creates a new
/// token.
#[derive(Debug, Clone, uniffi::Object)]
pub struct ReportCancelToken {
    pub(crate) inner: engine::CancelToken,
}

#[uniffi::export]
impl ReportCancelToken {
    /// Creates a token that is not cancelled.
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: engine::CancelToken::new(),
        })
    }

    /// Asks the running report to stop at its next page boundary.
    ///
    /// Calling it twice, or calling it when no report runs, changes nothing.
    pub fn cancel(&self) {
        self.inner.cancel();
    }

    /// Whether [`ReportCancelToken::cancel`] has been called.
    pub fn is_cancelled(&self) -> bool {
        self.inner.is_cancelled()
    }
}

/// Totals for the Transactions tab.
#[uniffi::export]
pub fn summarize_transactions(
    period: ReportPeriod,
    orders: Vec<ReportOrderInput>,
) -> Result<TransactionReport, ReportError> {
    guard(|| {
        let inputs: Vec<engine::ReportOrderInput> = orders.into_iter().map(Into::into).collect();
        Ok(engine::summarize_transactions(&period.into(), &inputs)?.into())
    })
}

/// Totals for the Products tab.
#[uniffi::export]
pub fn summarize_products(
    period: ReportPeriod,
    orders: Vec<ReportOrderInput>,
) -> Result<ProductReport, ReportError> {
    guard(|| {
        let inputs: Vec<engine::ReportOrderInput> = orders.into_iter().map(Into::into).collect();
        Ok(engine::summarize_products(&period.into(), &inputs)?.into())
    })
}

/// Both tabs for one period, read from the Room database by Rust.
///
/// Kotlin passes the database path, the period, and the ids of catalog
/// products hidden from the Products tab; it never receives order lists for
/// this path. Rust opens the file read-only, so it can never create, migrate,
/// or write it.
#[uniffi::export]
pub fn summarize_from_db(
    db_path: String,
    period: ReportPeriod,
    hidden_product_ids: Vec<String>,
) -> Result<ReportResult, ReportError> {
    guard(|| {
        let result = engine::summarize_from_db(
            std::path::Path::new(&db_path),
            &period.into(),
            &hidden_product_ids,
        )?;
        Ok(ReportResult {
            transactions: result.transactions.into(),
            products: result.products.into(),
            scanned_orders: result.scanned_orders,
        })
    })
}

/// Both tabs for a window Kotlin already resolved.
///
/// Rust uses `bounds.start_millis`/`end_millis` verbatim as the SQL `WHERE`
/// predicate and never recomputes them, so what the app decided is exactly
/// what gets counted. `bounds.zone_id` only labels the daily breakdown.
#[uniffi::export]
pub fn summarize_from_db_bounds(
    db_path: String,
    bounds: PeriodBounds,
    hidden_product_ids: Vec<String>,
) -> Result<ReportResult, ReportError> {
    guard(|| {
        let result = engine::summarize_from_db_bounds(
            std::path::Path::new(&db_path),
            &bounds.into(),
            &hidden_product_ids,
        )?;
        Ok(ReportResult {
            transactions: result.transactions.into(),
            products: result.products.into(),
            scanned_orders: result.scanned_orders,
        })
    })
}

/// Both tabs for a window Kotlin resolved, stoppable between pages.
///
/// Same result as [`summarize_from_db_bounds`]; `cancel` is only consulted
/// between pages. A cancelled read returns [`ReportError::Cancelled`] instead
/// of a partial report, so the UI never shows half a period.
#[uniffi::export]
pub fn summarize_from_db_bounds_cancellable(
    db_path: String,
    bounds: PeriodBounds,
    hidden_product_ids: Vec<String>,
    cancel: Arc<ReportCancelToken>,
) -> Result<ReportResult, ReportError> {
    guard(|| {
        let result = engine::summarize_from_db_cancellable(
            std::path::Path::new(&db_path),
            &bounds.into(),
            &hidden_product_ids,
            engine::MAX_PAGES,
            &cancel.inner,
        )?;
        Ok(ReportResult {
            transactions: result.transactions.into(),
            products: result.products.into(),
            scanned_orders: result.scanned_orders,
        })
    })
}

impl From<engine::ReportError> for ReportError {
    fn from(error: engine::ReportError) -> Self {
        match error {
            engine::ReportError::InvalidZone { zone } => Self::InvalidZone { zone },
            engine::ReportError::InvalidRange { reason } => Self::InvalidRange { reason },
            engine::ReportError::RangeTooLong { days, max_days } => {
                Self::RangeTooLong { days, max_days }
            }
            engine::ReportError::Cancelled => Self::Cancelled,
            engine::ReportError::Overflow => Self::Overflow,
            engine::ReportError::DatabaseUnavailable => Self::DatabaseUnavailable,
            engine::ReportError::UnsupportedSchema { .. } => Self::UnsupportedSchema,
            engine::ReportError::DatabaseBusy => Self::DatabaseBusy,
            engine::ReportError::MalformedRow { .. } => Self::MalformedRow,
            engine::ReportError::PageLimitReached { pages } => Self::PageLimitReached { pages },
        }
    }
}

impl From<ReportPreset> for engine::ReportPreset {
    fn from(preset: ReportPreset) -> Self {
        match preset {
            ReportPreset::Today => Self::Today,
            ReportPreset::Week => Self::Week,
            ReportPreset::Month => Self::Month,
            ReportPreset::Range => Self::Range,
            ReportPreset::All => Self::All,
        }
    }
}

impl From<ReportPeriod> for engine::ReportPeriod {
    fn from(period: ReportPeriod) -> Self {
        Self {
            preset: period.preset.into(),
            start_epoch_day: period.start_epoch_day,
            end_epoch_day: period.end_epoch_day,
            zone_id: period.zone_id,
            now_millis: period.now_millis,
        }
    }
}

impl From<engine::PeriodBounds> for PeriodBounds {
    fn from(bounds: engine::PeriodBounds) -> Self {
        Self {
            start_millis: bounds.start_millis,
            end_millis: bounds.end_millis,
            zone_id: bounds.zone_id,
        }
    }
}

impl From<PeriodBounds> for engine::PeriodBounds {
    fn from(bounds: PeriodBounds) -> Self {
        Self {
            start_millis: bounds.start_millis,
            end_millis: bounds.end_millis,
            zone_id: bounds.zone_id,
        }
    }
}

impl From<ReportItemInput> for engine::ReportItemInput {
    fn from(item: ReportItemInput) -> Self {
        Self {
            product_id: item.product_id,
            name: item.name,
            badge_label: item.badge_label,
            unit_price: item.unit_price,
            qty: item.qty,
            visible: item.visible,
        }
    }
}

impl From<ReportOrderInput> for engine::ReportOrderInput {
    fn from(order: ReportOrderInput) -> Self {
        Self {
            id: order.id,
            created_at: order.created_at,
            grand_total: order.grand_total,
            customer_name: order.customer_name,
            payment_method: order.payment_method,
            items: order.items.into_iter().map(Into::into).collect(),
        }
    }
}

impl From<engine::DailyTotal> for DailyTotal {
    fn from(total: engine::DailyTotal) -> Self {
        Self {
            date: total.date,
            order_count: total.order_count,
            revenue: total.revenue,
        }
    }
}

impl From<engine::TransactionRow> for TransactionRow {
    fn from(row: engine::TransactionRow) -> Self {
        Self {
            id: row.id,
            created_at: row.created_at,
            date: row.date,
            customer_name: row.customer_name,
            payment_method: row.payment_method,
            grand_total: row.grand_total,
            item_count: row.item_count,
        }
    }
}

impl From<engine::TransactionReport> for TransactionReport {
    fn from(report: engine::TransactionReport) -> Self {
        Self {
            order_count: report.order_count,
            revenue: report.revenue,
            average: report.average,
            daily: report.daily.into_iter().map(Into::into).collect(),
            rows: report.rows.into_iter().map(Into::into).collect(),
            rows_truncated: report.rows_truncated,
        }
    }
}

impl From<engine::ProductSales> for ProductSales {
    fn from(row: engine::ProductSales) -> Self {
        Self {
            key: row.key,
            name: row.name,
            badge_label: row.badge_label,
            qty: row.qty,
            revenue: row.revenue,
        }
    }
}

impl From<engine::ProductReport> for ProductReport {
    fn from(report: engine::ProductReport) -> Self {
        Self {
            total_qty: report.total_qty,
            revenue: report.revenue,
            unique_products: report.unique_products,
            rows: report.rows.into_iter().map(Into::into).collect(),
            products_truncated: report.products_truncated,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn today() -> ReportPeriod {
        ReportPeriod {
            preset: ReportPreset::Today,
            start_epoch_day: None,
            end_epoch_day: None,
            zone_id: "Asia/Makassar".to_string(),
            now_millis: 1_797_681_600_000,
        }
    }

    #[test]
    fn bounds_are_exported_and_zoned() {
        let bounds = report_period_bounds(today()).unwrap();
        assert_eq!(bounds.zone_id, "Asia/Makassar");
        assert_eq!(bounds.end_millis - bounds.start_millis, 86_400_000);
    }

    #[test]
    fn unknown_zone_maps_to_a_readable_error() {
        let mut period = today();
        period.zone_id = "Mars/Olympus".to_string();
        let error = report_period_bounds(period).unwrap_err();
        assert_eq!(error.user_message(), "Zona waktu tidak dikenal");
    }

    #[test]
    fn transactions_and_products_cross_the_boundary() {
        let order = ReportOrderInput {
            id: 1,
            created_at: 1_797_681_600_000,
            grand_total: 160_000,
            customer_name: "Bu Ani".to_string(),
            payment_method: "QRIS".to_string(),
            items: vec![ReportItemInput {
                product_id: "1".to_string(),
                name: "Pempek bulat".to_string(),
                badge_label: "PB".to_string(),
                unit_price: 80_000,
                qty: 2,
                visible: true,
            }],
        };
        let transactions = summarize_transactions(today(), vec![order.clone()]).unwrap();
        assert_eq!(transactions.order_count, 1);
        assert_eq!(transactions.revenue, 160_000);
        let products = summarize_products(today(), vec![order]).unwrap();
        assert_eq!(products.total_qty, 2);
        assert_eq!(products.revenue, 160_000);
    }

    #[test]
    fn a_cancel_token_can_be_cancelled_once_and_stays_cancelled() {
        let token = ReportCancelToken::new();
        assert!(!token.is_cancelled());
        token.cancel();
        assert!(token.is_cancelled());
        // A clone shares the flag, so cancelling through one handle stops the
        // read started through another.
        token.clone().cancel();
        assert!(token.is_cancelled());
    }

    #[test]
    fn the_new_errors_carry_a_message_the_ui_can_show() {
        for (error, expected) in [
            (
                ReportError::RangeTooLong {
                    days: 400,
                    max_days: 366,
                },
                "Rentang terlalu panjang, perkecil rentangnya",
            ),
            (
                ReportError::PageLimitReached { pages: 200_000 },
                "Terlalu banyak data, perkecil rentangnya",
            ),
            (ReportError::Cancelled, "Perhitungan dibatalkan"),
            (ReportError::DatabaseUnavailable, "Data tidak bisa dibaca"),
            (ReportError::MalformedRow, "Data rusak"),
        ] {
            assert_eq!(error.user_message(), expected);
        }
    }
}
