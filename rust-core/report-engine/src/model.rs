//! Records crossing the Rust/Kotlin boundary.
//!
//! Timestamps are UTC epoch milliseconds; dates in inputs are epoch days
//! (days since 1970-01-01) so Kotlin never has to convert a calendar itself.

/// Period chosen on the Report screen.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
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
#[derive(Debug, Clone, PartialEq, Eq)]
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
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PeriodBounds {
    /// First instant inside the period.
    pub start_millis: i64,
    /// First instant after the period (exclusive).
    pub end_millis: i64,
    /// Zone used to compute the window.
    pub zone_id: String,
}

/// One product line of a saved order.
#[derive(Debug, Clone, PartialEq, Eq)]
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
    /// Whether the product is shown in the Products tab. Transactions always
    /// count the line; `false` only skips it in [`crate::model::ProductReport`].
    pub visible: bool,
}

/// One saved order, already read from Room by Kotlin.
#[derive(Debug, Clone, PartialEq, Eq)]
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
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DailyTotal {
    /// Local date as `yyyy-MM-dd`.
    pub date: String,
    /// Orders created that day.
    pub order_count: u32,
    /// Sum of `grand_total` that day.
    pub revenue: i64,
}

/// One saved order inside the period, for the Transactions list.
#[derive(Debug, Clone, PartialEq, Eq)]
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
#[derive(Debug, Clone, Default, PartialEq, Eq)]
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
    /// Whether [`Self::rows`] was capped and more orders exist in the period.
    pub rows_truncated: bool,
}

/// One product row of the Products tab.
#[derive(Debug, Clone, PartialEq, Eq)]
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
#[derive(Debug, Clone, Default, PartialEq, Eq)]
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
