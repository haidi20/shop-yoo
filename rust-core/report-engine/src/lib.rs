//! Sales reports for the order MVP.
//!
//! Kotlin owns the database and the UI; this crate owns the maths: resolving a
//! report period in the store's time zone, filtering orders by `created_at`,
//! grouping them per local day, and aggregating per product from the item
//! snapshots stored with each order.
//!
//! Every function is pure and takes `now` as an argument, so tests are
//! deterministic and the same code runs on host and Android.

mod aggregate;
mod cancel;
mod db;
mod error;
mod model;
mod period;
mod purchase;
pub mod transfer;

pub use aggregate::{
    summarize_products, summarize_transactions, ProductsAccumulator, TransactionsAccumulator,
};
pub use cancel::CancelToken;
pub use db::{
    check_range, items_sql, summarize_from_db, summarize_from_db_bounds,
    summarize_from_db_bounds_with_page_budget, summarize_from_db_cancellable,
    summarize_from_db_with_page_budget, ReportResult, ITEM_COLUMNS, MAX_PAGES, MAX_RANGE_DAYS,
    MAX_SCHEMA, MIN_SCHEMA, ORDERS_PAGE_SQL, ORDER_COLUMNS, PAGE_SIZE, PRODUCT_GROUP_LIMIT,
    TRANSACTION_ROW_LIMIT,
};
pub use error::ReportError;
pub use model::{
    DailyTotal, PeriodBounds, ProductReport, ProductSales, ReportItemInput, ReportOrderInput,
    ReportPeriod, ReportPreset, TransactionReport, TransactionRow,
};
pub use period::{date_to_epoch_day, epoch_day_to_date, parse_zone, period_bounds};
pub use purchase::{
    suggest_purchase_price_from_db, suggest_purchase_prices_from_db, summarize_purchases_from_db,
    summarize_purchases_from_db_with_page_budget, PriceLookupRequest, PriceSuggestion,
    PriceSuggestionMatch, PurchaseDailyTotal, PurchaseReport, PURCHASES_PAGE_SQL,
};
pub use transfer::{
    export_changes, export_data, preview_export, ChangeExportOptions, ConflictPolicy,
    ConflictWinner, ExportOptions, ExportPreview, ExportSummary, ImportSession, TransferAction,
    TransferBatch, TransferConflict, TransferError, TransferPreview, TransferRow, TransferSummary,
};
