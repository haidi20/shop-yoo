//! Import and export of the warung data.
//!
//! Export reads the Room database read-only and streams CSV or JSONL to the
//! caller's writer. Import parses a JSONL backup, validates it, previews the
//! action of every row against the database, and hands out batches that the
//! caller writes. Nothing here ever writes or migrates the database: Room
//! stays the only writer.

pub mod base64;
pub mod csv;
mod error;
mod export;
mod import;
mod json;
mod model;
mod sha256;

pub use error::TransferError;
pub use export::{export_changes, export_data, preview_export};
pub use import::{
    ImportSession, MAX_IMPORT_BYTES, MAX_IMPORT_LINES, MAX_REPORTED_ERRORS, SPOOL_THRESHOLD,
};
pub use model::{
    ChangeExportOptions, ConflictPolicy, ConflictWinner, ExportOptions, ExportPreview,
    ExportSummary, TransferAction, TransferBatch, TransferCameraProfile, TransferCatalogMeta,
    TransferCatalogProduct, TransferConflict, TransferCounts, TransferDeviceSettings,
    TransferEntry, TransferLineError, TransferOrder, TransferOrderItem, TransferPaymentMethod,
    TransferPaymentMethodMeta, TransferPreview, TransferPurchase, TransferPurchaseItem,
    TransferRow, TransferScope, TransferStoreSettings, TransferSummary, TransferTableRevision,
    TransferTombstone,
};

/// Name written in the meta line; import rejects anything else.
pub const FORMAT_NAME: &str = "shop-yoo-data";
/// Version of the JSONL format this build reads and writes.
pub const FORMAT_VERSION: u32 = 3;

/// SHA-256 as lowercase hex; public so integration tests can build backups.
#[doc(hidden)]
pub use sha256::hex as sha256_hex;
