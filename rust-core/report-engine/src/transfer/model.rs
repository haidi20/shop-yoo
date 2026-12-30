//! Records of the import/export feature.
//!
//! Every row is the plain database shape of a Room table, so Kotlin can map
//! it to its entity with a `copy` and no business logic of its own. Rust owns
//! the decisions: what to export, what is valid, and what happens to a row
//! that already exists.

/// One row of `orders` plus its `order_items`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferOrder {
    /// Room row id. `0` means "new row" on import.
    pub id: i64,
    /// Global UUID shared between devices; empty for a legacy v1 file.
    pub uid: String,
    /// Customer name snapshot.
    pub customer_name: String,
    /// Customer phone snapshot.
    pub customer_phone: String,
    /// Receipt date text as saved by the cashier.
    pub date_text: String,
    /// Order mode, e.g. `CatalogOrder`.
    pub mode: String,
    /// Payment method name snapshot.
    pub payment_method: String,
    /// Free-text instructions.
    pub instructions: String,
    /// Historical `discount_percent` column, now a rupiah nominal as text.
    pub discount_idr: String,
    /// Shipping as typed text.
    pub shipping_idr: String,
    /// Tax as typed text.
    pub tax_percent: String,
    /// Extra charge as typed text.
    pub custom_charge_amount: String,
    /// Label of the extra charge.
    pub custom_charge_desc: String,
    /// Stored total, already net of discount.
    pub grand_total: i64,
    /// UTC epoch millis.
    pub created_at: i64,
    /// UTC epoch millis of the last edit.
    pub updated_at: i64,
    /// Device that wrote the last edit (`updated_by` in Room, or meta fallback).
    pub device_id: String,
    /// Product lines, in display order.
    pub items: Vec<TransferOrderItem>,
}

/// One row of `order_items`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferOrderItem {
    /// Room row id. `0` means "new row" on import.
    pub id: i64,
    /// Id of the parent order (the exported id, not a local one).
    pub order_id: i64,
    /// Catalog id snapshot, may be stale.
    pub product_id: String,
    /// Name snapshot.
    pub name: String,
    /// Optional subtitle snapshot.
    pub subtitle: Option<String>,
    /// Unit price in rupiah.
    pub price: i64,
    /// Quantity sold.
    pub qty: i64,
    /// Badge label snapshot.
    pub badge_label: String,
    /// Position inside the order.
    pub position: i64,
}

/// One row of `catalog_products`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferCatalogProduct {
    /// Primary key, a string in Room.
    pub id: String,
    /// Display name.
    pub name: String,
    /// Optional subtitle.
    pub subtitle: Option<String>,
    /// Price in rupiah.
    pub price: i64,
    /// Badge label.
    pub badge_label: String,
    /// First badge color (ARGB).
    pub badge_color1: i64,
    /// Second badge color (ARGB).
    pub badge_color2: i64,
    /// Sort position.
    pub position: i64,
    /// Whether it appears in the Products report tab.
    pub show_in_report: bool,
    /// Whether it appears on the order form.
    pub visible_in_order: bool,
    /// Default unit when the product is added to a purchase.
    pub purchase_unit: String,
    /// UTC epoch millis of the last edit.
    pub updated_at: i64,
    /// Device that wrote the last edit.
    pub device_id: String,
}

/// One row of `purchases` without its child lines.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferPurchase {
    /// Room row id. `0` means "new row" on import.
    pub id: i64,
    /// Global UUID shared between devices.
    pub uid: String,
    /// Supplier name snapshot; empty only for legacy rows.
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
    /// Amount already paid, clamped to total.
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
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferPurchaseItem {
    /// Room row id. `0` means "new row" on import.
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
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferCatalogMeta {
    /// Singleton id, always `1`.
    pub id: i64,
    /// Whether the default catalog was already copied.
    pub seeded: bool,
}

/// One row of `payment_methods`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferPaymentMethod {
    /// Primary key, a string in Room.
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
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferPaymentMethodMeta {
    /// Singleton id, always `1`.
    pub id: i64,
    /// Whether the default methods were already copied.
    pub seeded: bool,
}

/// The one-row `store_settings`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferStoreSettings {
    /// Singleton id, always `1`.
    pub id: i64,
    /// Store name printed on the receipt.
    pub name: String,
    /// Phone shown on the receipt when enabled.
    pub phone: String,
    /// TikTok handle shown when enabled.
    pub tiktok: String,
    /// Whether the phone is printed.
    pub show_phone: bool,
    /// Whether the TikTok handle is printed.
    pub show_tiktok: bool,
    /// IANA zone, e.g. `Asia/Makassar`.
    pub time_zone: String,
    /// PNG logo bytes, only when the export asked for it.
    pub logo: Option<Vec<u8>>,
    /// Whether the logo is printed.
    pub show_logo: bool,
    /// UTC epoch millis of the last edit.
    pub updated_at: i64,
    /// Device that wrote the last edit.
    pub device_id: String,
}

/// One deletion record shared between devices.
#[derive(Debug, Clone, PartialEq, Eq)]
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

/// The one-row `device_settings` (optional export).
#[derive(Debug, Clone, PartialEq)]
pub struct TransferDeviceSettings {
    /// Singleton id, always `1`.
    pub id: i64,
    /// Requested inference rate.
    pub inference_fps: f64,
    /// ONNX threads.
    pub intra_threads: i64,
    /// Measured p95 latency, `None` when never measured.
    pub p95_inference_ms: Option<i64>,
    /// UTC epoch millis of the measurement.
    pub updated_at: i64,
}

/// One row of `camera_profiles` (optional export).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferCameraProfile {
    /// Primary key.
    pub id: String,
    /// User-facing label.
    pub label: String,
    /// `demo`, `video`, or `rtsp`.
    pub source_type: String,
    /// Camera host, never a full URL.
    pub host: Option<String>,
    /// RTSP port.
    pub port: Option<i64>,
    /// Stream path.
    pub stream_path: Option<String>,
    /// Username, never the password.
    pub username: Option<String>,
    /// UTC epoch millis.
    pub created_at: i64,
    /// UTC epoch millis.
    pub updated_at: i64,
    /// UTC epoch millis of the last open.
    pub last_opened_at: Option<i64>,
    /// Whether monitoring is on.
    pub monitoring_enabled: bool,
    /// ONVIF device id.
    pub device_id: Option<String>,
}

/// One row of `table_config_revisions` (optional export).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferTableRevision {
    /// Auto-generated id; ignored on import, the unique key is rebuilt.
    pub id: i64,
    /// Owning camera.
    pub camera_id: String,
    /// Monotonic revision of that camera.
    pub revision: i64,
    /// Source of truth of the table map.
    pub config_json: String,
    /// Frame width the map was drawn on.
    pub frame_width: i64,
    /// Frame height the map was drawn on.
    pub frame_height: i64,
    /// Aspect ratio as text.
    pub aspect_ratio: String,
    /// UTC epoch millis.
    pub created_at: i64,
}

/// One row to write, with the action Rust already decided.
///
/// Items of an order are not a variant: they travel inside
/// [`TransferOrder::items`], so a batch always writes one order with its
/// lines in the same Room transaction.
#[derive(Debug, Clone, PartialEq)]
pub enum TransferRow {
    /// Insert or replace the order and its lines.
    Order(TransferOrder),
    /// Insert or replace one supplier purchase.
    Purchase(TransferPurchase),
    /// Insert or replace one purchase line.
    PurchaseItem(TransferPurchaseItem),
    /// Insert or replace one catalog product.
    CatalogProduct(TransferCatalogProduct),
    /// Insert or replace the catalog seed marker.
    CatalogMeta(TransferCatalogMeta),
    /// Insert or replace one payment method.
    PaymentMethod(TransferPaymentMethod),
    /// Insert or replace the payment seed marker.
    PaymentMethodMeta(TransferPaymentMethodMeta),
    /// Insert or replace the store row.
    StoreSettings(TransferStoreSettings),
    /// Insert or replace the device row.
    DeviceSettings(TransferDeviceSettings),
    /// Insert or replace one camera profile.
    CameraProfile(TransferCameraProfile),
    /// Insert one table revision.
    TableRevision(TransferTableRevision),
    /// Record a tombstone and remove the row if it is older.
    Tombstone(TransferTombstone),
}

/// What happens to one row.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum TransferAction {
    /// The key does not exist in the database.
    Insert,
    /// The key exists and the file row replaces it.
    Replace,
    /// The key exists and the file row is older (or the policy says skip).
    Skip,
    /// The tombstone is newer than the local row; delete it.
    Delete,
}

/// Which side won an LWW decision.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConflictWinner {
    /// The local row has the newer `(updated_at, device_id)`.
    Local,
    /// The incoming file row has the newer `(updated_at, device_id)`.
    Remote,
}

/// One conflict detected while comparing a file with the local database.
#[derive(Debug, Clone, PartialEq, Eq)]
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
    /// Which side won after the `(updated_at, device_id)` comparison.
    pub winner: ConflictWinner,
}

/// One row of a batch with its decided action.
#[derive(Debug, Clone, PartialEq)]
pub struct TransferEntry {
    /// What to do with [`Self::row`].
    pub action: TransferAction,
    /// The database-shaped row.
    pub row: TransferRow,
}

/// Error of a single line of the file, reported instead of aborting.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransferLineError {
    /// 1-based line in the file.
    pub line: u32,
    /// Short reason, already safe to show.
    pub reason: String,
}

/// Counts of one preview.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct TransferCounts {
    /// Rows that will be inserted.
    pub insert: u32,
    /// Rows that will be updated.
    pub update: u32,
    /// Rows that already exist and stay as they are.
    pub skip: u32,
    /// Lines rejected by validation.
    pub error: u32,
}

/// Scopes present in the file, filled by the meta line.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct TransferScope {
    /// Orders and their items.
    pub orders: bool,
    /// Supplier purchases and their items.
    pub purchases: bool,
    /// Catalog products and their marker.
    pub catalog: bool,
    /// Payment methods and their marker.
    pub payment_methods: bool,
    /// Store identity row.
    pub store_settings: bool,
    /// Logo bytes inside the store row.
    pub logo: bool,
    /// Device tuning row.
    pub device_settings: bool,
    /// Camera profiles.
    pub camera_profiles: bool,
    /// Table map revisions.
    pub table_config: bool,
}

/// Result of validating a file against the database, before any write.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct TransferPreview {
    /// Per-row outcome counts.
    pub counts: TransferCounts,
    /// What the file carries.
    pub scope: TransferScope,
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
    /// First rejected lines, capped at [`crate::transfer::MAX_REPORTED_ERRORS`].
    pub errors: Vec<TransferLineError>,
    /// Whether more errors exist than were returned.
    pub errors_truncated: bool,
    /// Format version read from the meta line.
    pub version: u32,
    /// Room schema the file was exported from (diagnostic only).
    pub db_schema: i32,
    /// App version that wrote the file.
    pub app_version: String,
    /// `exported_at` of the meta line.
    pub exported_at: String,
    /// Earliest order date in the file as UTC epoch millis, `None` when the
    /// file carries no dated order. The app uses it to show the period that
    /// actually contains the imported rows.
    pub first_order_at: Option<i64>,
    /// Latest order date in the file as UTC epoch millis.
    pub last_order_at: Option<i64>,
    /// LWW conflicts detected against the local database (for the 60-day log).
    pub conflicts: Vec<TransferConflict>,
}

/// One batch the caller must write, then acknowledge.
#[derive(Debug, Clone, Default, PartialEq)]
pub struct TransferBatch {
    /// Rows to write, in the order Rust decided.
    pub entries: Vec<TransferEntry>,
    /// Rows already counted but skipped; nothing to write for them.
    pub skipped: u32,
    /// 1-based last line covered by this batch.
    pub last_line: u32,
    /// Whether this is the last batch of the file.
    pub finished: bool,
}

/// Final tally of one run.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct TransferSummary {
    /// Rows written (acknowledged by the caller).
    pub insert: u32,
    /// Rows updated (acknowledged by the caller).
    pub update: u32,
    /// Rows skipped.
    pub skip: u32,
    /// Lines rejected.
    pub error: u32,
}

/// Short description of an export before it is written.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ExportPreview {
    /// Orders in the period.
    pub orders: u32,
    /// Order lines in the period.
    pub items: u32,
    /// Distinct catalog products sold.
    pub products: u32,
    /// Supplier purchases in the backup.
    pub purchases: u32,
    /// Estimated file size in bytes.
    pub estimated_bytes: u64,
}

/// Result of a finished export.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ExportSummary {
    /// Bytes written.
    pub bytes: u64,
    /// Lines written (JSONL) or rows plus section headers (CSV).
    pub lines: u32,
    /// Orders written.
    pub orders: u32,
    /// SHA-256 hex of the payload before the footer, empty for CSV.
    pub sha256: String,
}

/// Policy for a row whose key already exists.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ConflictPolicy {
    /// Keep the database row.
    SkipExisting,
    /// Replace it only when the file row has a newer `updated_at`.
    UpdateIfNewer,
    /// Replace everything; the caller must confirm first.
    ReplaceAll,
}

/// What to export.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ExportOptions {
    /// Room database file, opened read-only.
    pub db_path: String,
    /// Period of the orders to export.
    pub period: crate::model::ReportPeriod,
    /// Catalog products hidden from the Products tab.
    pub hidden_product_ids: Vec<String>,
    /// `true` for JSONL, `false` for CSV.
    pub jsonl: bool,
    /// Include the store logo bytes.
    pub include_logo: bool,
    /// Include the device tuning row.
    pub include_device_settings: bool,
    /// Include camera profiles and table revisions.
    pub include_camera_config: bool,
    /// App version written in the meta line.
    pub app_version: String,
    /// Clock of the meta line, UTC epoch millis.
    pub now_millis: i64,
    /// Device id written in the meta line.
    pub device_id: String,
}

/// What to export for incremental sync or a backup snapshot.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ChangeExportOptions {
    /// Room database file, opened read-only.
    pub db_path: String,
    /// Device writing the file.
    pub device_id: String,
    /// Include rows/tombstones at or after this UTC epoch millis (0 = all).
    pub since_millis: i64,
    /// App version written in the meta line.
    pub app_version: String,
    /// Clock of the meta line, UTC epoch millis.
    pub now_millis: i64,
    /// Include the store logo bytes.
    pub include_logo: bool,
    /// Include camera profiles and table revisions (backup snapshot).
    pub include_camera_config: bool,
}
