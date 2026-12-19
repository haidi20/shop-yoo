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
mod db;
mod error;
mod model;
mod period;

pub use aggregate::{
    summarize_products, summarize_transactions, ProductsAccumulator, TransactionsAccumulator,
};
pub use db::{summarize_from_db, ReportResult, MAX_SCHEMA, MIN_SCHEMA, PAGE_SIZE};
pub use error::ReportError;
pub use model::{
    DailyTotal, PeriodBounds, ProductReport, ProductSales, ReportItemInput, ReportOrderInput,
    ReportPeriod, ReportPreset, TransactionReport, TransactionRow,
};
pub use period::{date_to_epoch_day, epoch_day_to_date, parse_zone, period_bounds};
