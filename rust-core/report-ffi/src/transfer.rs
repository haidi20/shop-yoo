//! UniFFI facade for importing a warung backup on iOS.
//!
//! Mirrors the import half of `core-ffi::transfer` so the iOS app can verify a
//! file, preview it against Room, and pull ready-to-write batches without
//! linking the ONNX/RTSP stack `core-ffi` normally carries. Only the shared
//! `report-engine` parser runs here; Room still performs every write.
//!
//! Keep the record shapes in sync with `core-ffi/src/transfer.rs`: the
//! exhaustive `From<engine::...>` conversions below stop compiling if a field
//! is added on either side.

//! UniFFI facade for import/export of the warung data.
//!
//! Rust does all of the work: it reads the Room database read-only for an
//! export, streams the file to the caller's file descriptor, parses and
//! validates an import, decides the action of every row, and hands out
//! ready-to-write batches. Kotlin only picks files with SAF, copies the
//! import file to the cache (a plain stream copy, no parsing), writes the
//! batches to Room in a transaction, and renders the preview.

use std::panic::{catch_unwind, AssertUnwindSafe};

use report_engine::transfer as engine;

/// Failure of an import or export, already grouped for the UI.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum TransferError {
    /// The file could not be read.
    #[error("transfer file is not readable")]
    FileUnreadable,
    /// The first line is not a `shop-yoo-data` meta line.
    #[error("transfer file is not a shop-yoo backup")]
    FormatUnsupported,
    /// The file was written by a newer format version.
    #[error("transfer format {found} is newer than {max}")]
    VersionNewer {
        /// Version found in the file.
        found: u32,
        /// Newest version this build reads.
        max: u32,
    },
    /// The footer checksum does not match the payload.
    #[error("transfer checksum does not match")]
    ChecksumMismatch,
    /// The file is missing its footer or is cut short.
    #[error("transfer file is incomplete")]
    Incomplete,
    /// Lines were rejected and nothing was written.
    #[error("transfer file has invalid rows")]
    InvalidRows {
        /// First rejected lines.
        errors: Vec<TransferLineError>,
        /// Total rejected lines.
        total: u32,
    },
    /// The database could not be read.
    #[error("transfer database is not readable")]
    DatabaseUnavailable,
    /// Another connection held the lock past the busy timeout.
    #[error("transfer database is busy")]
    DatabaseBusy,
    /// The database schema is outside the supported range.
    #[error("transfer database schema {found} is not supported")]
    UnsupportedSchema {
        /// `PRAGMA user_version` of the file.
        found: i32,
    },
    /// A database row could not be read as its expected type.
    #[error("transfer database row is malformed: {reason}")]
    MalformedRow {
        /// Short reason.
        reason: String,
    },
    /// The caller used the session out of order.
    #[error("transfer session is not in the right state: {reason}")]
    InvalidState {
        /// Short reason.
        reason: String,
    },
    /// A write target could not be opened.
    #[error("transfer output is not writable")]
    OutputUnavailable,
    /// The requested window is longer than one transfer may carry.
    #[error("transfer range covers {days} days, more than the {max_days} allowed")]
    RangeTooLong {
        /// Length of the rejected window, in days.
        days: i64,
        /// Longest window this build accepts.
        max_days: i64,
    },
    /// The reader hit its page budget before the window ended.
    #[error("transfer reader stopped after {pages} pages")]
    PageLimitReached {
        /// Page budget the reader was given.
        pages: u32,
    },
    /// The read was stopped by its cancel token.
    #[error("transfer read was cancelled")]
    Cancelled,
    /// A native panic was caught at the FFI boundary.
    #[error("internal transfer error")]
    Internal,
}

impl TransferError {
    /// Message that is safe to show in the app.
    pub fn user_message(&self) -> &'static str {
        match self {
            Self::FileUnreadable => "File tidak bisa dibaca",
            Self::FormatUnsupported => "Bukan file cadangan aplikasi ini",
            Self::VersionNewer { .. } => "File dari versi aplikasi lebih baru, perbarui aplikasi",
            Self::ChecksumMismatch => "File rusak atau tidak lengkap",
            Self::Incomplete => "File cadangan tidak lengkap",
            Self::InvalidRows { .. } => "Ada baris yang tidak valid",
            Self::DatabaseUnavailable => "Data warung tidak bisa dibaca",
            Self::DatabaseBusy => "Data sedang dipakai, coba lagi",
            Self::UnsupportedSchema { .. } => "Perbarui aplikasi",
            Self::MalformedRow { .. } => "Data warung rusak",
            Self::InvalidState { .. } => "Urutan proses import salah",
            Self::OutputUnavailable => "Lokasi simpan tidak bisa dibuka",
            Self::RangeTooLong { .. } => "Rentang terlalu panjang, perkecil rentangnya",
            Self::PageLimitReached { .. } => "Terlalu banyak pesanan, perkecil rentangnya",
            Self::Cancelled => "Proses dibatalkan",
            Self::Internal => "Terjadi kesalahan internal",
        }
    }
}

/// Policy for a row whose key already exists.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ConflictPolicy {
    /// Keep the database row.
    SkipExisting,
    /// Replace it only when the file row is newer.
    UpdateIfNewer,
    /// Replace everything; the caller must confirm first.
    ReplaceAll,
}

/// One row of `orders` plus its items.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferOrder {
    /// Room row id.
    pub id: i64,
    /// Global UUID shared between devices.
    pub uid: String,
    /// Customer name snapshot.
    pub customer_name: String,
    /// Customer phone snapshot.
    pub customer_phone: String,
    /// Receipt date text.
    pub date_text: String,
    /// Order mode.
    pub mode: String,
    /// Payment method snapshot.
    pub payment_method: String,
    /// Free-text instructions.
    pub instructions: String,
    /// Discount in rupiah as text.
    pub discount_idr: String,
    /// Shipping as text.
    pub shipping_idr: String,
    /// Tax as text.
    pub tax_percent: String,
    /// Extra charge as text.
    pub custom_charge_amount: String,
    /// Label of the extra charge.
    pub custom_charge_desc: String,
    /// Stored total.
    pub grand_total: i64,
    /// UTC epoch millis.
    pub created_at: i64,
    /// UTC epoch millis of the last edit.
    pub updated_at: i64,
    /// Device that wrote the last edit.
    pub device_id: String,
    /// Product lines.
    pub items: Vec<TransferOrderItem>,
}

/// One row of `order_items`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferOrderItem {
    /// Room row id.
    pub id: i64,
    /// Parent order id.
    pub order_id: i64,
    /// Catalog id snapshot.
    pub product_id: String,
    /// Name snapshot.
    pub name: String,
    /// Optional subtitle.
    pub subtitle: Option<String>,
    /// Unit price.
    pub price: i64,
    /// Quantity.
    pub qty: i64,
    /// Badge label.
    pub badge_label: String,
    /// Position inside the order.
    pub position: i64,
}

/// One row of `catalog_products`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferCatalogProduct {
    /// Primary key.
    pub id: String,
    /// Display name.
    pub name: String,
    /// Optional subtitle.
    pub subtitle: Option<String>,
    /// Price in rupiah.
    pub price: i64,
    /// Badge label.
    pub badge_label: String,
    /// First badge color.
    pub badge_color1: i64,
    /// Second badge color.
    pub badge_color2: i64,
    /// Sort position.
    pub position: i64,
    /// Whether it appears in the Products report tab.
    pub show_in_report: bool,
    /// Whether it appears on the order form.
    pub visible_in_order: bool,
    /// Default unit when added to a purchase.
    pub purchase_unit: String,
    /// UTC epoch millis of the last edit.
    pub updated_at: i64,
    /// Device that wrote the last edit.
    pub device_id: String,
}

/// One row of `purchases` without its child lines.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferPurchase {
    /// Room row id.
    pub id: i64,
    /// Global UUID shared between devices.
    pub uid: String,
    /// Supplier name snapshot.
    pub supplier_name: String,
    /// UTC epoch millis of the purchase.
    pub purchased_at: i64,
    /// Sum of line subtotals.
    pub items_total: i64,
    /// Shipping cost in rupiah.
    pub shipping_idr: i64,
    /// Discount in rupiah.
    pub discount_idr: i64,
    /// Stored total after shipping and discount.
    pub total_idr: i64,
    /// Amount already paid.
    pub paid_idr: i64,
    /// Optional note.
    pub note: String,
    /// UTC epoch millis of creation.
    pub created_at: i64,
    /// UTC epoch millis of the last edit.
    pub updated_at: i64,
    /// Device that wrote the last edit.
    pub device_id: String,
}

/// One row of `purchase_items`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferPurchaseItem {
    /// Room row id.
    pub id: i64,
    /// Parent purchase id in the file.
    pub purchase_id: i64,
    /// Parent purchase uid, used to resolve local ids across devices.
    pub purchase_uid: String,
    /// Catalog id snapshot.
    pub product_id: String,
    /// Name snapshot.
    pub name: String,
    /// Canonical unit.
    pub unit: String,
    /// Quantity in thousandths.
    pub qty_milli: i64,
    /// Unit price in rupiah.
    pub unit_price: i64,
    /// Rounded line subtotal.
    pub subtotal: i64,
    /// Position inside the purchase.
    pub position: i64,
}

/// The one-row `catalog_meta` marker.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferCatalogMeta {
    /// Singleton id.
    pub id: i64,
    /// Whether the default catalog was seeded.
    pub seeded: bool,
}

/// One row of `payment_methods`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferPaymentMethod {
    /// Primary key.
    pub id: String,
    /// Display name.
    pub name: String,
    /// Sort position.
    pub position: i64,
    /// UTC epoch millis of the last edit.
    pub updated_at: i64,
    /// Device that wrote the last edit.
    pub device_id: String,
}

/// The one-row `payment_method_meta` marker.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferPaymentMethodMeta {
    /// Singleton id.
    pub id: i64,
    /// Whether the default methods were seeded.
    pub seeded: bool,
}

/// The one-row `store_settings`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferStoreSettings {
    /// Singleton id.
    pub id: i64,
    /// Store name.
    pub name: String,
    /// Phone.
    pub phone: String,
    /// TikTok handle.
    pub tiktok: String,
    /// Whether the phone is printed.
    pub show_phone: bool,
    /// Whether the TikTok handle is printed.
    pub show_tiktok: bool,
    /// IANA zone.
    pub time_zone: String,
    /// PNG logo bytes, only when exported, base64 in JSON.
    #[serde(serialize_with = "encode_logo")]
    pub logo: Option<Vec<u8>>,
    /// Whether the logo is printed.
    pub show_logo: bool,
    /// UTC epoch millis of the last edit.
    pub updated_at: i64,
    /// Device that wrote the last edit.
    pub device_id: String,
}

/// One deletion record shared between devices.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferTombstone {
    /// Sync table name: `orders`, `catalog`, `payment_methods`, or `store`.
    pub table: String,
    /// Row key: order uid, catalog/payment id, or `1` for the store row.
    pub key: String,
    /// UTC epoch millis of the deletion.
    pub deleted_at: i64,
    /// Device that deleted the row.
    pub device_id: String,
}

/// The one-row `device_settings`.
#[derive(Debug, Clone, PartialEq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferDeviceSettings {
    /// Singleton id.
    pub id: i64,
    /// Requested inference rate.
    pub inference_fps: f64,
    /// ONNX threads.
    pub intra_threads: i64,
    /// Measured p95 latency.
    pub p95_inference_ms: Option<i64>,
    /// UTC epoch millis.
    pub updated_at: i64,
}

/// One row of `camera_profiles`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferCameraProfile {
    /// Primary key.
    pub id: String,
    /// Label.
    pub label: String,
    /// `demo`, `video`, or `rtsp`.
    pub source_type: String,
    /// Host, never a full URL.
    pub host: Option<String>,
    /// Port.
    pub port: Option<i64>,
    /// Stream path.
    pub stream_path: Option<String>,
    /// Username, never the password.
    pub username: Option<String>,
    /// UTC epoch millis.
    pub created_at: i64,
    /// UTC epoch millis.
    pub updated_at: i64,
    /// UTC epoch millis.
    pub last_opened_at: Option<i64>,
    /// Whether monitoring is on.
    pub monitoring_enabled: bool,
    /// ONVIF device id.
    pub device_id: Option<String>,
}

/// One row of `table_config_revisions`.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferTableRevision {
    /// Auto-generated id.
    pub id: i64,
    /// Owning camera.
    pub camera_id: String,
    /// Monotonic revision.
    pub revision: i64,
    /// Table map JSON.
    pub config_json: String,
    /// Frame width.
    pub frame_width: i64,
    /// Frame height.
    pub frame_height: i64,
    /// Aspect ratio as text.
    pub aspect_ratio: String,
    /// UTC epoch millis.
    pub created_at: i64,
}

/// One row to write, with the action Rust already decided.
#[derive(Debug, Clone, PartialEq, uniffi::Enum, serde::Serialize)]
#[serde(tag = "type", rename_all = "camelCase")]
pub enum TransferRow {
    /// An order and its items, written in one transaction.
    Order {
        /// The order with its items.
        row: TransferOrder,
    },
    /// One supplier purchase.
    Purchase {
        /// The purchase.
        row: TransferPurchase,
    },
    /// One purchase line.
    PurchaseItem {
        /// The purchase line.
        row: TransferPurchaseItem,
    },
    /// One catalog product.
    CatalogProduct {
        /// The product.
        row: TransferCatalogProduct,
    },
    /// The catalog marker.
    CatalogMeta {
        /// The marker.
        row: TransferCatalogMeta,
    },
    /// One payment method.
    PaymentMethod {
        /// The method.
        row: TransferPaymentMethod,
    },
    /// The payment marker.
    PaymentMethodMeta {
        /// The marker.
        row: TransferPaymentMethodMeta,
    },
    /// The store row.
    StoreSettings {
        /// The store.
        row: TransferStoreSettings,
    },
    /// The device row.
    DeviceSettings {
        /// The device tuning.
        row: TransferDeviceSettings,
    },
    /// One camera profile.
    CameraProfile {
        /// The camera.
        row: TransferCameraProfile,
    },
    /// One table revision.
    TableRevision {
        /// The revision.
        row: TransferTableRevision,
    },
    /// A deletion that must remove the older row and record a tombstone.
    Tombstone {
        /// The tombstone.
        row: TransferTombstone,
    },
}

/// What happens to one row.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub enum TransferAction {
    /// The key does not exist.
    Insert,
    /// The key exists and the file row replaces it.
    Replace,
    /// The key exists and stays as it is.
    Skip,
    /// The tombstone is newer than the local row.
    Delete,
}

/// One row of a batch with its decided action.
#[derive(Debug, Clone, PartialEq, uniffi::Enum, serde::Serialize)]
#[serde(tag = "action", rename_all = "camelCase")]
pub enum TransferEntry {
    /// A row to insert.
    Insert {
        /// The row.
        row: TransferRow,
    },
    /// A row to replace.
    Replace {
        /// The row.
        row: TransferRow,
    },
    /// A newer tombstone deletes the row and records the deletion.
    Delete {
        /// The tombstone.
        row: TransferRow,
    },
}

/// Which side won an LWW decision.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub enum ConflictWinner {
    /// The local row is newer.
    Local,
    /// The incoming row/tombstone is newer.
    Remote,
}

/// One LWW conflict detected during preview.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferConflict {
    /// Sync table name.
    pub table: String,
    /// Row key.
    pub row_key: String,
    /// Local timestamp.
    pub local_updated_at: i64,
    /// Incoming timestamp.
    pub remote_updated_at: i64,
    /// Device that wrote the incoming row/tombstone.
    pub remote_device_id: String,
    /// Which side won.
    pub winner: ConflictWinner,
}

/// Error of a single line.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferLineError {
    /// 1-based line in the file.
    pub line: u32,
    /// Short reason, safe to show.
    pub reason: String,
}

/// Counts of one preview.
#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferCounts {
    /// Rows that will be inserted.
    pub insert: u32,
    /// Rows that will be replaced.
    pub update: u32,
    /// Rows that exist and stay.
    pub skip: u32,
    /// Lines rejected.
    pub error: u32,
}

/// Result of validating a file, before any write.
#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferPreview {
    /// Per-row outcome counts.
    pub counts: TransferCounts,
    /// Orders in the file.
    pub orders: u32,
    /// Order lines in the file.
    pub items: u32,
    /// Supplier purchases in the file.
    pub purchases: u32,
    /// Purchase lines in the file.
    pub purchase_items: u32,
    /// Catalog products in the file.
    pub catalog: u32,
    /// Payment methods in the file.
    pub payment_methods: u32,
    /// Whether the file carries the store row.
    pub has_store: bool,
    /// First rejected lines.
    pub errors: Vec<TransferLineError>,
    /// Whether more errors exist than were returned.
    pub errors_truncated: bool,
    /// Format version of the file.
    pub version: u32,
    /// Room schema the file was exported from.
    pub db_schema: i32,
    /// App that wrote the file.
    pub app_version: String,
    /// Export time of the file.
    pub exported_at: String,
    /// Earliest order date in the file as UTC epoch millis.
    pub first_order_at: Option<i64>,
    /// Latest order date in the file as UTC epoch millis.
    pub last_order_at: Option<i64>,
    /// LWW conflicts detected against the local database.
    pub conflicts: Vec<TransferConflict>,
}

/// One batch the caller must write, then acknowledge.
#[derive(Debug, Clone, Default, PartialEq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferBatch {
    /// Rows to write, in the order Rust decided.
    pub entries: Vec<TransferEntry>,
    /// Rows skipped; nothing to write for them.
    pub skipped: u32,
    /// 1-based last line covered.
    pub last_line: u32,
    /// Whether this is the last batch.
    pub finished: bool,
}

/// Final tally of one run.
#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record, serde::Serialize)]
#[serde(rename_all = "camelCase")]
pub struct TransferSummary {
    /// Rows inserted (acknowledged).
    pub insert: u32,
    /// Rows replaced (acknowledged).
    pub update: u32,
    /// Rows skipped.
    pub skip: u32,
    /// Lines rejected.
    pub error: u32,
}

/// Run `operation`, converting a panic into [`TransferError::Internal`].
fn guard<T>(operation: impl FnOnce() -> Result<T, TransferError>) -> Result<T, TransferError> {
    match catch_unwind(AssertUnwindSafe(operation)) {
        Ok(result) => result,
        Err(_) => Err(TransferError::Internal),
    }
}

/// One import run, opened from a file already copied to the app cache.
#[derive(uniffi::Object)]
pub struct ImportSession {
    inner: std::sync::Mutex<engine::ImportSession>,
}

#[uniffi::export]
impl ImportSession {
    /// Opens and verifies a backup file; the database is not touched yet.
    #[uniffi::constructor]
    pub fn open(path: String) -> Result<std::sync::Arc<Self>, TransferError> {
        guard(|| {
            let session = engine::ImportSession::open_file(std::path::Path::new(&path))?;
            Ok(std::sync::Arc::new(Self {
                inner: std::sync::Mutex::new(session),
            }))
        })
    }

    /// Validates every line against the database without writing anything.
    pub fn preview(
        &self,
        db_path: String,
        policy: ConflictPolicy,
    ) -> Result<TransferPreview, TransferError> {
        guard(|| {
            let mut session = self.session();
            Ok(session.preview(&db_path, policy.into())?.into())
        })
    }

    /// Next batch to write, or `None` when the file is done.
    pub fn next_batch(&self, max_rows: u32) -> Result<Option<TransferBatch>, TransferError> {
        guard(|| Ok(self.session().next_batch(max_rows)?.map(Into::into)))
    }

    /// Confirms that the caller committed the last batch of `rows`.
    pub fn acknowledge(&self, rows: u32) -> Result<(), TransferError> {
        guard(|| Ok(self.session().acknowledge(rows)?))
    }

    /// Tally so far.
    pub fn summary(&self) -> TransferSummary {
        self.session().summary().into()
    }
}

/// Result of writing an export.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ExportSummary {
    /// Bytes written.
    pub bytes: u64,
    /// Lines written.
    pub lines: u32,
    /// Orders written.
    pub orders: u32,
    /// SHA-256 hex of the payload before the footer.
    pub sha256: String,
}

/// Options for writing a change file or whole-database snapshot.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ChangeExportOptions {
    /// Room database file, opened read-only.
    pub db_path: String,
    /// Device writing the file.
    pub device_id: String,
    /// Include rows at or after this UTC epoch millis; `0` means everything.
    pub since_millis: i64,
    /// App version written in the meta line.
    pub app_version: String,
    /// Clock of the meta line, UTC epoch millis.
    pub now_millis: i64,
    /// Include the store logo bytes.
    pub include_logo: bool,
    /// Include camera profiles and table revisions.
    pub include_camera_config: bool,
}

impl From<engine::ExportSummary> for ExportSummary {
    fn from(summary: engine::ExportSummary) -> Self {
        Self {
            bytes: summary.bytes,
            lines: summary.lines,
            orders: summary.orders,
            sha256: summary.sha256,
        }
    }
}

/// Writes a change file (or a full snapshot when `since_millis == 0`) into
/// `out_path`, creating or truncating it.
///
/// iOS has no file-descriptor plumbing into UniFFI, so the path is handed to
/// Rust and the file is written here. The database is only ever read.
#[uniffi::export]
pub fn export_changes(
    options: ChangeExportOptions,
    out_path: String,
) -> Result<ExportSummary, TransferError> {
    guard(|| {
        let file =
            std::fs::File::create(&out_path).map_err(|_| TransferError::OutputUnavailable)?;
        let mut writer = std::io::BufWriter::new(file);
        let summary = engine::export_changes(
            &engine::ChangeExportOptions {
                db_path: options.db_path,
                device_id: options.device_id,
                since_millis: options.since_millis.max(0),
                app_version: options.app_version,
                now_millis: options.now_millis,
                include_logo: options.include_logo,
                include_camera_config: options.include_camera_config,
            },
            &mut writer,
            &report_engine::CancelToken::new(),
        )?;
        std::io::Write::flush(&mut writer).map_err(|_| TransferError::OutputUnavailable)?;
        Ok(summary.into())
    })
}

/// Opens and verifies an in-memory backup or change file.
#[uniffi::export]
pub fn open_import_bytes(bytes: Vec<u8>) -> Result<std::sync::Arc<ImportSession>, TransferError> {
    guard(|| {
        let session = engine::ImportSession::open(bytes)?;
        Ok(std::sync::Arc::new(ImportSession {
            inner: std::sync::Mutex::new(session),
        }))
    })
}

impl ImportSession {
    fn session(&self) -> std::sync::MutexGuard<'_, engine::ImportSession> {
        self.inner
            .lock()
            .unwrap_or_else(|poison| poison.into_inner())
    }
}

impl From<engine::TransferPreview> for TransferPreview {
    fn from(preview: engine::TransferPreview) -> Self {
        Self {
            counts: preview.counts.into(),
            orders: preview.orders,
            items: preview.items,
            purchases: preview.purchases,
            purchase_items: preview.purchase_items,
            catalog: preview.catalog,
            payment_methods: preview.payment_methods,
            has_store: preview.has_store,
            errors: preview.errors.into_iter().map(Into::into).collect(),
            errors_truncated: preview.errors_truncated,
            version: preview.version,
            db_schema: preview.db_schema,
            app_version: preview.app_version,
            exported_at: preview.exported_at,
            first_order_at: preview.first_order_at,
            last_order_at: preview.last_order_at,
            conflicts: preview.conflicts.into_iter().map(Into::into).collect(),
        }
    }
}

impl From<engine::TransferConflict> for TransferConflict {
    fn from(conflict: engine::TransferConflict) -> Self {
        Self {
            table: conflict.table,
            row_key: conflict.row_key,
            local_updated_at: conflict.local_updated_at,
            remote_updated_at: conflict.remote_updated_at,
            remote_device_id: conflict.remote_device_id,
            winner: match conflict.winner {
                engine::ConflictWinner::Local => ConflictWinner::Local,
                engine::ConflictWinner::Remote => ConflictWinner::Remote,
            },
        }
    }
}

impl From<engine::TransferCounts> for TransferCounts {
    fn from(counts: engine::TransferCounts) -> Self {
        Self {
            insert: counts.insert,
            update: counts.update,
            skip: counts.skip,
            error: counts.error,
        }
    }
}

impl From<engine::TransferLineError> for TransferLineError {
    fn from(error: engine::TransferLineError) -> Self {
        Self {
            line: error.line,
            reason: error.reason,
        }
    }
}

impl From<engine::TransferSummary> for TransferSummary {
    fn from(summary: engine::TransferSummary) -> Self {
        Self {
            insert: summary.insert,
            update: summary.update,
            skip: summary.skip,
            error: summary.error,
        }
    }
}

impl From<engine::TransferBatch> for TransferBatch {
    fn from(batch: engine::TransferBatch) -> Self {
        Self {
            entries: batch
                .entries
                .into_iter()
                .map(|entry| match entry.action {
                    engine::TransferAction::Insert => TransferEntry::Insert {
                        row: entry.row.into(),
                    },
                    engine::TransferAction::Replace => TransferEntry::Replace {
                        row: entry.row.into(),
                    },
                    engine::TransferAction::Delete => TransferEntry::Delete {
                        row: entry.row.into(),
                    },
                    engine::TransferAction::Skip => TransferEntry::Insert {
                        row: entry.row.into(),
                    },
                })
                .collect(),
            skipped: batch.skipped,
            last_line: batch.last_line,
            finished: batch.finished,
        }
    }
}

impl From<engine::TransferRow> for TransferRow {
    fn from(row: engine::TransferRow) -> Self {
        match row {
            engine::TransferRow::Order(order) => Self::Order { row: order.into() },
            engine::TransferRow::Purchase(purchase) => Self::Purchase {
                row: purchase.into(),
            },
            engine::TransferRow::PurchaseItem(item) => Self::PurchaseItem { row: item.into() },
            engine::TransferRow::CatalogProduct(product) => Self::CatalogProduct {
                row: product.into(),
            },
            engine::TransferRow::CatalogMeta(meta) => Self::CatalogMeta { row: meta.into() },
            engine::TransferRow::PaymentMethod(method) => {
                Self::PaymentMethod { row: method.into() }
            }
            engine::TransferRow::PaymentMethodMeta(meta) => {
                Self::PaymentMethodMeta { row: meta.into() }
            }
            engine::TransferRow::StoreSettings(store) => Self::StoreSettings { row: store.into() },
            engine::TransferRow::DeviceSettings(device) => {
                Self::DeviceSettings { row: device.into() }
            }
            engine::TransferRow::CameraProfile(camera) => {
                Self::CameraProfile { row: camera.into() }
            }
            engine::TransferRow::TableRevision(revision) => Self::TableRevision {
                row: revision.into(),
            },
            engine::TransferRow::Tombstone(tombstone) => Self::Tombstone {
                row: tombstone.into(),
            },
        }
    }
}

impl From<engine::TransferOrder> for TransferOrder {
    fn from(order: engine::TransferOrder) -> Self {
        Self {
            id: order.id,
            uid: order.uid,
            customer_name: order.customer_name,
            customer_phone: order.customer_phone,
            date_text: order.date_text,
            mode: order.mode,
            payment_method: order.payment_method,
            instructions: order.instructions,
            discount_idr: order.discount_idr,
            shipping_idr: order.shipping_idr,
            tax_percent: order.tax_percent,
            custom_charge_amount: order.custom_charge_amount,
            custom_charge_desc: order.custom_charge_desc,
            grand_total: order.grand_total,
            created_at: order.created_at,
            updated_at: order.updated_at,
            device_id: order.device_id,
            items: order.items.into_iter().map(Into::into).collect(),
        }
    }
}

impl From<engine::TransferOrderItem> for TransferOrderItem {
    fn from(item: engine::TransferOrderItem) -> Self {
        Self {
            id: item.id,
            order_id: item.order_id,
            product_id: item.product_id,
            name: item.name,
            subtitle: item.subtitle,
            price: item.price,
            qty: item.qty,
            badge_label: item.badge_label,
            position: item.position,
        }
    }
}

impl From<engine::TransferCatalogProduct> for TransferCatalogProduct {
    fn from(product: engine::TransferCatalogProduct) -> Self {
        Self {
            id: product.id,
            name: product.name,
            subtitle: product.subtitle,
            price: product.price,
            badge_label: product.badge_label,
            badge_color1: product.badge_color1,
            badge_color2: product.badge_color2,
            position: product.position,
            show_in_report: product.show_in_report,
            visible_in_order: product.visible_in_order,
            purchase_unit: product.purchase_unit,
            updated_at: product.updated_at,
            device_id: product.device_id,
        }
    }
}

impl From<engine::TransferPurchase> for TransferPurchase {
    fn from(purchase: engine::TransferPurchase) -> Self {
        Self {
            id: purchase.id,
            uid: purchase.uid,
            supplier_name: purchase.supplier_name,
            purchased_at: purchase.purchased_at,
            items_total: purchase.items_total,
            shipping_idr: purchase.shipping_idr,
            discount_idr: purchase.discount_idr,
            total_idr: purchase.total_idr,
            paid_idr: purchase.paid_idr,
            note: purchase.note,
            created_at: purchase.created_at,
            updated_at: purchase.updated_at,
            device_id: purchase.device_id,
        }
    }
}

impl From<engine::TransferPurchaseItem> for TransferPurchaseItem {
    fn from(item: engine::TransferPurchaseItem) -> Self {
        Self {
            id: item.id,
            purchase_id: item.purchase_id,
            purchase_uid: item.purchase_uid,
            product_id: item.product_id,
            name: item.name,
            unit: item.unit,
            qty_milli: item.qty_milli,
            unit_price: item.unit_price,
            subtotal: item.subtotal,
            position: item.position,
        }
    }
}

impl From<engine::TransferCatalogMeta> for TransferCatalogMeta {
    fn from(meta: engine::TransferCatalogMeta) -> Self {
        Self {
            id: meta.id,
            seeded: meta.seeded,
        }
    }
}

impl From<engine::TransferPaymentMethod> for TransferPaymentMethod {
    fn from(method: engine::TransferPaymentMethod) -> Self {
        Self {
            id: method.id,
            name: method.name,
            position: method.position,
            updated_at: method.updated_at,
            device_id: method.device_id,
        }
    }
}

impl From<engine::TransferPaymentMethodMeta> for TransferPaymentMethodMeta {
    fn from(meta: engine::TransferPaymentMethodMeta) -> Self {
        Self {
            id: meta.id,
            seeded: meta.seeded,
        }
    }
}

impl From<engine::TransferStoreSettings> for TransferStoreSettings {
    fn from(store: engine::TransferStoreSettings) -> Self {
        Self {
            id: store.id,
            name: store.name,
            phone: store.phone,
            tiktok: store.tiktok,
            show_phone: store.show_phone,
            show_tiktok: store.show_tiktok,
            time_zone: store.time_zone,
            logo: store.logo,
            show_logo: store.show_logo,
            updated_at: store.updated_at,
            device_id: store.device_id,
        }
    }
}

impl From<engine::TransferTombstone> for TransferTombstone {
    fn from(tombstone: engine::TransferTombstone) -> Self {
        Self {
            table: tombstone.table,
            key: tombstone.key,
            deleted_at: tombstone.deleted_at,
            device_id: tombstone.device_id,
        }
    }
}

impl From<engine::TransferDeviceSettings> for TransferDeviceSettings {
    fn from(device: engine::TransferDeviceSettings) -> Self {
        Self {
            id: device.id,
            inference_fps: device.inference_fps,
            intra_threads: device.intra_threads,
            p95_inference_ms: device.p95_inference_ms,
            updated_at: device.updated_at,
        }
    }
}

impl From<engine::TransferCameraProfile> for TransferCameraProfile {
    fn from(camera: engine::TransferCameraProfile) -> Self {
        Self {
            id: camera.id,
            label: camera.label,
            source_type: camera.source_type,
            host: camera.host,
            port: camera.port,
            stream_path: camera.stream_path,
            username: camera.username,
            created_at: camera.created_at,
            updated_at: camera.updated_at,
            last_opened_at: camera.last_opened_at,
            monitoring_enabled: camera.monitoring_enabled,
            device_id: camera.device_id,
        }
    }
}

impl From<engine::TransferTableRevision> for TransferTableRevision {
    fn from(revision: engine::TransferTableRevision) -> Self {
        Self {
            id: revision.id,
            camera_id: revision.camera_id,
            revision: revision.revision,
            config_json: revision.config_json,
            frame_width: revision.frame_width,
            frame_height: revision.frame_height,
            aspect_ratio: revision.aspect_ratio,
            created_at: revision.created_at,
        }
    }
}

impl From<ConflictPolicy> for engine::ConflictPolicy {
    fn from(policy: ConflictPolicy) -> Self {
        match policy {
            ConflictPolicy::SkipExisting => Self::SkipExisting,
            ConflictPolicy::UpdateIfNewer => Self::UpdateIfNewer,
            ConflictPolicy::ReplaceAll => Self::ReplaceAll,
        }
    }
}

impl From<engine::TransferError> for TransferError {
    fn from(error: engine::TransferError) -> Self {
        match error {
            engine::TransferError::FileUnreadable => Self::FileUnreadable,
            engine::TransferError::FormatUnsupported => Self::FormatUnsupported,
            engine::TransferError::VersionNewer { found, max } => Self::VersionNewer { found, max },
            engine::TransferError::ChecksumMismatch => Self::ChecksumMismatch,
            engine::TransferError::Incomplete => Self::Incomplete,
            engine::TransferError::InvalidRows { errors, total } => Self::InvalidRows {
                errors: errors.into_iter().map(Into::into).collect(),
                total,
            },
            engine::TransferError::DatabaseUnavailable => Self::DatabaseUnavailable,
            engine::TransferError::DatabaseBusy => Self::DatabaseBusy,
            engine::TransferError::UnsupportedSchema { found } => Self::UnsupportedSchema { found },
            engine::TransferError::MalformedRow { reason } => Self::MalformedRow { reason },
            engine::TransferError::InvalidState { reason } => Self::InvalidState { reason },
            engine::TransferError::OutputUnavailable => Self::OutputUnavailable,
            engine::TransferError::RangeTooLong { days, max_days } => {
                Self::RangeTooLong { days, max_days }
            }
            engine::TransferError::PageLimitReached { pages } => Self::PageLimitReached { pages },
            engine::TransferError::Cancelled => Self::Cancelled,
        }
    }
}

/// Base64 for the logo bytes, the only binary value the Kotlin side parses.
fn encode_logo<S>(logo: &Option<Vec<u8>>, serializer: S) -> Result<S::Ok, S::Error>
where
    S: serde::Serializer,
{
    match logo {
        Some(bytes) => serializer.serialize_str(&report_engine::transfer::base64::encode(bytes)),
        None => serializer.serialize_none(),
    }
}
