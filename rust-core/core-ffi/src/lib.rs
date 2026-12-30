//! UniFFI bridge between the Kotlin app and the Rust occupancy engine.
//!
//! The bridge exposes a small, synchronous API. Expensive work (ONNX
//! inference) runs on the thread that calls [Engine::push_frame], so Kotlin
//! must invoke it from a background dispatcher. The FFI boundary never lets a
//! panic escape and never forwards raw endpoints or model paths.

mod api;
/// Raw C ABI for decoder output (R-P1-2 scaffolding; used by JNI before UniFFI surface grows).
pub mod decoder_bridge;
mod error;
pub mod observability;
mod panic_guard;
mod purchase;
mod report;
mod runtime;
mod state;
mod tracking;
mod transfer;
mod types;

pub use api::{frame_stale_after_ms, Engine, EngineListener};
pub use error::EngineError;
pub use purchase::{
    suggest_purchase_price_from_db, summarize_purchases_from_db, PriceSuggestion,
    PriceSuggestionMatch, PurchaseDailyTotal, PurchaseReport,
};
pub use report::{report_period_bounds, summarize_products, summarize_transactions, ReportError};
pub use transfer::{
    export_changes, export_data, open_import_bytes, preview_export, ConflictPolicy, ConflictWinner,
    ExportFormat, ImportSession, TransferAction, TransferBatch, TransferCameraProfile,
    TransferCatalogMeta, TransferCatalogProduct, TransferChangeExportOptions, TransferConflict,
    TransferCounts, TransferDeviceSettings, TransferEntry, TransferError, TransferExportOptions,
    TransferExportPreview, TransferExportSummary, TransferLineError, TransferOrder,
    TransferOrderItem, TransferPaymentMethod, TransferPaymentMethodMeta, TransferPreview,
    TransferRow, TransferStoreSettings, TransferSummary, TransferTableRevision, TransferTombstone,
};
pub use types::{
    DetectionBox, EngineConfig, EngineEvent, EngineHealth, StreamStatus, TableEvent, TableSnapshot,
    TableStatus,
};

uniffi::setup_scaffolding!();
