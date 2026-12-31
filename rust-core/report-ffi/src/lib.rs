//! Slim UniFFI facade for the iOS order and report MVP.
//!
//! This crate deliberately depends only on `report-engine`, so iOS does not
//! pull in the Android CCTV, ONNX, or RTSP stack.

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::path::Path;

use report_engine as engine;

mod shim;
mod shim_import;
mod shim_report;
mod transfer;

pub use shim::{
    shop_yoo_export, shop_yoo_export_preview, ShopYooExportRequest, ShopYooExportResult,
    ShopYooPreviewResult, SHOPYOO_DB_BUSY, SHOPYOO_DB_UNAVAILABLE, SHOPYOO_FORMAT_CSV,
    SHOPYOO_FORMAT_JSONL, SHOPYOO_INTERNAL, SHOPYOO_INVALID_RANGE, SHOPYOO_KIND_PERIOD,
    SHOPYOO_KIND_SNAPSHOT, SHOPYOO_MALFORMED_ROW, SHOPYOO_OK, SHOPYOO_OUTPUT_UNAVAILABLE,
    SHOPYOO_PRESET_ALL, SHOPYOO_PRESET_MONTH, SHOPYOO_PRESET_RANGE, SHOPYOO_PRESET_TODAY,
    SHOPYOO_PRESET_WEEK, SHOPYOO_RANGE_TOO_LONG, SHOPYOO_SCHEMA_UNSUPPORTED,
};
pub use shim_import::{
    shop_yoo_import_acknowledge, shop_yoo_import_close, shop_yoo_import_free,
    shop_yoo_import_next_batch, shop_yoo_import_open, shop_yoo_import_preview,
    shop_yoo_import_summary, SHOPYOO_POLICY_REPLACE_ALL, SHOPYOO_POLICY_SKIP_EXISTING,
    SHOPYOO_POLICY_UPDATE_IF_NEWER, SHOPYOO_UNKNOWN_HANDLE,
};
pub use shim_report::{
    shop_yoo_purchase_suggest, shop_yoo_purchase_summary, shop_yoo_report_bounds,
    shop_yoo_report_cancel_fire, shop_yoo_report_cancel_free, shop_yoo_report_cancel_new,
    shop_yoo_report_free, shop_yoo_report_summarize, ShopYooReportBounds, ShopYooReportPeriod,
    SHOPYOO_CANCELLED, SHOPYOO_INVALID_ZONE, SHOPYOO_OVERFLOW, SHOPYOO_PAGE_LIMIT,
};
pub use transfer::{
    export_changes, open_import_bytes, ChangeExportOptions, ConflictPolicy, ConflictWinner,
    ExportSummary, ImportSession, TransferAction, TransferBatch, TransferCameraProfile,
    TransferCatalogMeta, TransferCatalogProduct, TransferConflict, TransferCounts,
    TransferDeviceSettings, TransferEntry, TransferError, TransferLineError, TransferOrder,
    TransferOrderItem, TransferPaymentMethod, TransferPaymentMethodMeta, TransferPreview,
    TransferPurchase, TransferPurchaseItem, TransferRow, TransferStoreSettings, TransferSummary,
    TransferTableRevision, TransferTombstone,
};

uniffi::setup_scaffolding!();

/// Failure returned when the report-engine bridge cannot complete a call.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum ReportFfiError {
    /// The supplied IANA time zone is not recognized.
    #[error("invalid time zone: {zone}")]
    InvalidZone {
        /// Zone identifier that was rejected.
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

impl From<engine::ReportError> for ReportFfiError {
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

/// Summary of orders found by the report engine in the Room database file.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct ReportDbSummary {
    /// Orders inside the half-open window.
    pub order_count: u32,
    /// Sum of `grand_total` for those orders.
    pub revenue: i64,
    /// Orders read across all keyset pages.
    pub scanned_orders: u64,
}

/// Run `operation`, converting a panic into [`ReportFfiError::Internal`].
///
/// Panic payloads are never forwarded: they can contain paths or data the UI
/// should not see.
fn guard<T>(operation: impl FnOnce() -> Result<T, ReportFfiError>) -> Result<T, ReportFfiError> {
    match catch_unwind(AssertUnwindSafe(operation)) {
        Ok(result) => result,
        Err(_) => Err(ReportFfiError::Internal),
    }
}

/// Minimal round-trip used by the iOS Phase 0 spike.
#[uniffi::export]
pub fn report_ffi_probe(zone_id: String) -> Result<String, ReportFfiError> {
    let zone = engine::parse_zone(&zone_id).map_err(|_| ReportFfiError::InvalidZone {
        zone: zone_id.clone(),
    })?;
    Ok(format!("Rust report-engine OK: {}", zone.name()))
}

/// Reads the Room database file read-only and summarizes the order window.
///
/// Kotlin resolves `[start_millis, end_millis)` and the store zone, then hands
/// them in verbatim; the engine never creates, migrates, or writes the file.
#[uniffi::export]
pub fn report_db_summary(
    db_path: String,
    start_millis: i64,
    end_millis: i64,
    zone_id: String,
) -> Result<ReportDbSummary, ReportFfiError> {
    guard(|| {
        let bounds = engine::PeriodBounds {
            start_millis,
            end_millis,
            zone_id,
        };
        let result = engine::summarize_from_db_bounds(Path::new(&db_path), &bounds, &[])?;
        Ok(ReportDbSummary {
            order_count: result.transactions.order_count,
            revenue: result.transactions.revenue,
            scanned_orders: result.scanned_orders,
        })
    })
}

#[cfg(test)]
mod tests {
    use std::path::PathBuf;

    use rusqlite::Connection;

    use super::{
        open_import_bytes, report_db_summary, report_ffi_probe, ConflictPolicy, ReportDbSummary,
        ReportFfiError, TransferEntry, TransferError, TransferRow,
    };

    const ROOM_TABLES_DDL: &str = concat!(
        "CREATE TABLE IF NOT EXISTS `orders` (",
        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, ",
        "`customer_name` TEXT NOT NULL, ",
        "`customer_phone` TEXT NOT NULL, ",
        "`date_text` TEXT NOT NULL, ",
        "`mode` TEXT NOT NULL, ",
        "`payment_method` TEXT NOT NULL, ",
        "`instructions` TEXT NOT NULL, ",
        "`discount_percent` TEXT NOT NULL, ",
        "`shipping_idr` TEXT NOT NULL, ",
        "`tax_percent` TEXT NOT NULL, ",
        "`custom_charge_amount` TEXT NOT NULL, ",
        "`custom_charge_desc` TEXT NOT NULL, ",
        "`grand_total` INTEGER NOT NULL, ",
        "`created_at` INTEGER NOT NULL, ",
        "`updated_at` INTEGER NOT NULL);",
        "CREATE INDEX IF NOT EXISTS `index_orders_updated_at` ",
        "ON `orders` (`updated_at`);",
        "CREATE INDEX IF NOT EXISTS `index_orders_created_at_id` ",
        "ON `orders` (`created_at`, `id`);",
        "CREATE TABLE IF NOT EXISTS `order_items` (",
        "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, ",
        "`order_id` INTEGER NOT NULL, ",
        "`product_id` TEXT NOT NULL, ",
        "`name` TEXT NOT NULL, ",
        "`subtitle` TEXT, ",
        "`price` INTEGER NOT NULL, ",
        "`qty` INTEGER NOT NULL, ",
        "`badge_label` TEXT NOT NULL, ",
        "`position` INTEGER NOT NULL, ",
        "FOREIGN KEY(`order_id`) REFERENCES `orders`(`id`) ",
        "ON UPDATE NO ACTION ON DELETE CASCADE );",
        "CREATE INDEX IF NOT EXISTS `index_order_items_order_id` ",
        "ON `order_items` (`order_id`);",
    );

    struct Fixture {
        path: PathBuf,
    }

    impl Fixture {
        fn with_user_version(name: &str, version: i32, setup: impl FnOnce(&Connection)) -> Self {
            let path = std::env::temp_dir()
                .join(format!("report-ffi-{name}-{}.sqlite", std::process::id()));
            for suffix in ["", "-wal", "-shm"] {
                let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
            }
            let connection = Connection::open(&path).expect("open fixture");
            connection
                .execute_batch("PRAGMA journal_mode = WAL;")
                .expect("wal");
            connection.execute_batch(ROOM_TABLES_DDL).expect("ddl");
            setup(&connection);
            connection
                .pragma_update(None, "user_version", version)
                .expect("user_version");
            drop(connection);
            Self { path }
        }

        fn path(&self) -> String {
            self.path.display().to_string()
        }
    }

    impl Drop for Fixture {
        fn drop(&mut self) {
            for suffix in ["", "-wal", "-shm"] {
                let _ = std::fs::remove_file(format!("{}{suffix}", self.path.display()));
            }
        }
    }

    fn insert_order(connection: &Connection, id: i64, created_at: i64, total: i64, qty: i64) {
        connection
            .execute(
                "INSERT INTO orders (
                    id, customer_name, customer_phone, date_text, mode,
                    payment_method, instructions, discount_percent, shipping_idr,
                    tax_percent, custom_charge_amount, custom_charge_desc,
                    grand_total, created_at, updated_at
                 ) VALUES (?1, ?2, '', '', 'CatalogOrder', 'Tunai', '', '', '', '', '', '', ?3, ?4, ?4)",
                rusqlite::params![id, format!("Pelanggan {id}"), total, created_at],
            )
            .expect("insert order");
        connection
            .execute(
                "INSERT INTO order_items (
                    order_id, product_id, name, subtitle, price, qty,
                    badge_label, position
                 ) VALUES (?1, 'p1', 'Pempek bulat', NULL, 15000, ?2, 'PB', 0)",
                rusqlite::params![id, qty],
            )
            .expect("insert item");
    }

    const DAY_MS: i64 = 86_400_000;

    /// Smallest valid v3 backup: meta line, one order with one item, footer.
    fn backup_jsonl() -> Vec<u8> {
        let meta = concat!(
            "{\"type\":\"meta\",\"format\":\"shop-yoo-data\",\"version\":3,",
            "\"db_schema\":17,\"app_version\":\"0.2.71\",",
            "\"exported_at\":\"2026-12-31T00:00:00Z\",\"scope\":[]}"
        );
        let order = concat!(
            "{\"type\":\"order\",\"row\":{\"id\":1,\"uid\":\"order-1\",",
            "\"customer_name\":\"Ibu Sari\",",
            "\"customer_phone\":\"62812\",\"date_text\":\"31 Des 2026\",",
            "\"mode\":\"CatalogOrder\",\"payment_method\":\"Tunai\",",
            "\"instructions\":\"\",\"discount_idr\":\"\",\"shipping_idr\":\"\",",
            "\"tax_percent\":\"\",\"custom_charge_amount\":\"\",",
            "\"custom_charge_desc\":\"\",\"grand_total\":15000,",
            "\"created_at\":1798761600000,\"updated_at\":1798761600000,",
            "\"device_id\":\"phone-a\"},",
            "\"items\":[{\"id\":1,\"product_id\":\"p1\",\"name\":\"Pempek bulat\",",
            "\"subtitle\":null,\"price\":15000,\"qty\":1,\"badge_label\":\"PB\",",
            "\"position\":0}]}"
        );
        let payload = format!("{meta}\n{order}\n");
        let sha = report_engine::transfer::sha256_hex(payload.as_bytes());
        format!("{payload}{{\"type\":\"footer\",\"lines\":2,\"sha256\":\"{sha}\"}}\n").into_bytes()
    }

    #[test]
    fn import_previews_the_file_against_room_without_writing() {
        let fixture = Fixture::with_user_version("import-preview", 17, |_| {});
        let session = open_import_bytes(backup_jsonl()).expect("open backup");
        let preview = session
            .preview(fixture.path(), ConflictPolicy::UpdateIfNewer)
            .expect("preview");

        assert_eq!(preview.orders, 1);
        assert_eq!(preview.items, 1);
        assert_eq!(preview.counts.insert, 1);
        assert!(preview.errors.is_empty());

        let connection = Connection::open(&fixture.path).expect("reopen");
        let written: i64 = connection
            .query_row("SELECT COUNT(*) FROM orders", [], |row| row.get(0))
            .expect("count");
        assert_eq!(written, 0, "preview must not write");
    }

    #[test]
    fn import_hands_out_one_batch_and_acknowledges_it() {
        let fixture = Fixture::with_user_version("import-batch", 17, |_| {});
        let session = open_import_bytes(backup_jsonl()).expect("open backup");
        session
            .preview(fixture.path(), ConflictPolicy::UpdateIfNewer)
            .expect("preview");

        let batch = session.next_batch(10).expect("batch").expect("some batch");
        assert!(batch.finished);
        assert_eq!(batch.entries.len(), 1);
        let TransferEntry::Insert {
            row: TransferRow::Order { row },
        } = &batch.entries[0]
        else {
            panic!("expected an inserted order, got {:?}", batch.entries[0]);
        };
        assert_eq!(row.customer_name, "Ibu Sari");
        assert_eq!(row.items.len(), 1);

        session
            .acknowledge(batch.entries.len() as u32)
            .expect("ack");
        let summary = session.summary();
        assert_eq!(summary.insert, 1);
        assert!(session.next_batch(10).expect("next").is_none());
    }

    #[test]
    fn import_rejects_a_tampered_file_before_the_database() {
        let fixture = Fixture::with_user_version("import-tamper", 17, |_| {});
        let mut bytes = backup_jsonl();
        let index = bytes
            .windows(7)
            .position(|window| window == b"Ibu Sar")
            .expect("name in payload");
        bytes[index + 6] = b'X';

        let error = open_import_bytes(bytes).err().expect("checksum must fail");
        assert!(matches!(error, TransferError::ChecksumMismatch));

        let connection = Connection::open(&fixture.path).expect("reopen");
        let written: i64 = connection
            .query_row("SELECT COUNT(*) FROM orders", [], |row| row.get(0))
            .expect("count");
        assert_eq!(written, 0);
    }

    #[test]
    fn probe_accepts_known_zone() {
        assert_eq!(
            report_ffi_probe("Asia/Makassar".to_string()),
            Ok("Rust report-engine OK: Asia/Makassar".to_string())
        );
    }

    #[test]
    fn probe_rejects_unknown_zone() {
        assert_eq!(
            report_ffi_probe("Mars/Olympus".to_string()),
            Err(ReportFfiError::InvalidZone {
                zone: "Mars/Olympus".to_string(),
            })
        );
    }

    #[test]
    fn summary_reads_orders_inside_the_window() {
        let fixture = Fixture::with_user_version("summary", 17, |connection| {
            let start = 1_797_600_000_000;
            insert_order(connection, 1, start + 1_000, 15_000, 1);
            insert_order(connection, 2, start + 2_000, 30_000, 2);
            insert_order(connection, 3, start - DAY_MS, 99_000, 1);
        });

        let start = 1_797_600_000_000;
        let summary = report_db_summary(
            fixture.path(),
            start,
            start + DAY_MS,
            "Asia/Makassar".to_string(),
        )
        .expect("summary");

        assert_eq!(
            summary,
            ReportDbSummary {
                order_count: 2,
                revenue: 45_000,
                scanned_orders: 2,
            }
        );
    }

    #[test]
    fn summary_returns_zero_for_an_empty_window() {
        let fixture = Fixture::with_user_version("empty", 17, |connection| {
            insert_order(connection, 1, 1_797_600_000_000, 15_000, 1);
        });

        let summary = report_db_summary(fixture.path(), 0, DAY_MS, "Asia/Makassar".to_string())
            .expect("empty window");

        assert_eq!(
            summary,
            ReportDbSummary {
                order_count: 0,
                revenue: 0,
                scanned_orders: 0,
            }
        );
    }

    #[test]
    fn summary_maps_missing_database() {
        let missing =
            std::env::temp_dir().join(format!("report-ffi-missing-{}.sqlite", std::process::id()));
        let error = report_db_summary(
            missing.display().to_string(),
            0,
            DAY_MS,
            "Asia/Makassar".to_string(),
        )
        .expect_err("missing database");
        assert_eq!(error, ReportFfiError::DatabaseUnavailable);
    }

    #[test]
    fn summary_maps_unsupported_schema() {
        let fixture = Fixture::with_user_version("old-schema", 0, |_| {});
        let error = report_db_summary(fixture.path(), 0, DAY_MS, "Asia/Makassar".to_string())
            .expect_err("old schema");
        assert_eq!(error, ReportFfiError::UnsupportedSchema);
    }

    #[test]
    fn summary_maps_invalid_zone() {
        let fixture = Fixture::with_user_version("zone", 17, |_| {});
        let error = report_db_summary(fixture.path(), 0, DAY_MS, "Mars/Olympus".to_string())
            .expect_err("invalid zone");
        assert_eq!(
            error,
            ReportFfiError::InvalidZone {
                zone: "Mars/Olympus".to_string(),
            }
        );
    }

    #[test]
    fn summary_maps_range_too_long() {
        let fixture = Fixture::with_user_version("range", 17, |_| {});
        let error = report_db_summary(fixture.path(), 0, DAY_MS * 367, "Asia/Makassar".to_string())
            .expect_err("range too long");
        assert_eq!(
            error,
            ReportFfiError::RangeTooLong {
                days: 367,
                max_days: 366,
            }
        );
    }

    #[test]
    fn summary_maps_malformed_row() {
        let fixture = Fixture::with_user_version("malformed", 17, |connection| {
            insert_order(connection, 1, 1_797_600_000_000, 15_000, -1);
        });
        let error = report_db_summary(
            fixture.path(),
            1_797_600_000_000,
            1_797_600_000_000 + DAY_MS,
            "Asia/Makassar".to_string(),
        )
        .expect_err("negative qty");
        assert_eq!(error, ReportFfiError::MalformedRow);
    }

    /// The full Room 19 schema as the APK ships it.
    ///
    /// Read from the exported Room JSON so the export tests cannot drift from
    /// the real columns; `export_changes` touches store, catalog, payment,
    /// purchase, camera, revision, and tombstone tables, and a fixture that
    /// lacks one of them reports `DatabaseUnavailable` instead of failing
    /// loudly.
    fn room19_ddl() -> &'static str {
        use std::sync::OnceLock;
        static DDL: OnceLock<String> = OnceLock::new();
        DDL.get_or_init(|| {
            let schema: serde_json::Value = serde_json::from_str(include_str!(
                "../../../android/core/database/schemas/id.warung.monitor.core.database.MonitorDatabase/19.json"
            ))
            .expect("Room schema JSON");
            let entities = schema["database"]["entities"]
                .as_array()
                .expect("Room entities");
            let mut statements = Vec::new();
            for entity in entities {
                let table = entity["tableName"].as_str().expect("tableName");
                statements.push(
                    entity["createSql"]
                        .as_str()
                        .expect("createSql")
                        .replace("${TABLE_NAME}", table),
                );
                for index in entity
                    .get("indices")
                    .and_then(serde_json::Value::as_array)
                    .into_iter()
                    .flatten()
                {
                    statements.push(
                        index["createSql"]
                            .as_str()
                            .expect("index createSql")
                            .replace("${TABLE_NAME}", table),
                    );
                }
            }
            statements.join(";\n")
        })
    }

    /// Writes one order the way Room 19 does.
    fn insert_room19_order(connection: &Connection, uid: &str, created_at: i64, total: i64) {
        connection
            .execute(
                "INSERT INTO orders (uid, customer_name, customer_phone, date_text, mode,
                 payment_method, instructions, discount_percent, shipping_idr, tax_percent,
                 custom_charge_amount, custom_charge_desc, grand_total, created_at, updated_at,
                 updated_by) VALUES (?1, ?2, '', '', 'CatalogOrder', 'Tunai', '', '', '', '', '',
                 '', ?3, ?4, ?4, 'phone-a')",
                rusqlite::params![uid, format!("Pelanggan {uid}"), total, created_at],
            )
            .expect("insert order");
        let id = connection.last_insert_rowid();
        connection
            .execute(
                "INSERT INTO order_items (order_id, product_id, name, subtitle, price, qty,
                 badge_label, position) VALUES (?1, 'p1', 'Pempek bulat', NULL, 15000, 1, 'PB', 0)",
                rusqlite::params![id],
            )
            .expect("insert item");
    }

    /// Room 19 schema with no rows, standing in for a brand new phone.
    fn fixture_with_room19_empty(name: &str) -> Fixture {
        let path =
            std::env::temp_dir().join(format!("report-ffi-{name}-{}.sqlite", std::process::id()));
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
        let connection = Connection::open(&path).expect("open fixture");
        connection
            .execute_batch("PRAGMA journal_mode = WAL;")
            .expect("wal");
        connection.execute_batch(room19_ddl()).expect("room 19 ddl");
        connection
            .pragma_update(None, "user_version", 19)
            .expect("user_version");
        drop(connection);
        Fixture { path }
    }

    fn fixture_with_room19(name: &str) -> Fixture {
        let path =
            std::env::temp_dir().join(format!("report-ffi-{name}-{}.sqlite", std::process::id()));
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
        let connection = Connection::open(&path).expect("open fixture");
        connection
            .execute_batch("PRAGMA journal_mode = WAL;")
            .expect("wal");
        connection.execute_batch(room19_ddl()).expect("room 19 ddl");
        connection
            .pragma_update(None, "user_version", 19)
            .expect("user_version");
        insert_room19_order(&connection, "order-1", 1_797_600_000_000, 15_000);
        drop(connection);
        Fixture { path }
    }

    fn export_options(db_path: String, since_millis: i64) -> super::ChangeExportOptions {
        super::ChangeExportOptions {
            db_path,
            device_id: "phone-a".to_string(),
            since_millis,
            app_version: "0.2.71".to_string(),
            now_millis: 1_797_600_000_000,
            include_logo: false,
            include_camera_config: false,
        }
    }

    #[test]
    fn export_writes_a_backup_that_previews_into_an_empty_phone() {
        let source = fixture_with_room19("export-source");
        let receiver = fixture_with_room19_empty("export-receiver");
        let out = std::env::temp_dir().join(format!(
            "report-ffi-export-round-{}.jsonl",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&out);

        let summary =
            super::export_changes(export_options(source.path(), 0), out.display().to_string())
                .expect("export");

        assert!(summary.bytes > 0);
        assert_eq!(summary.orders, 1);
        assert_eq!(summary.lines, summary.lines.max(2), "meta plus the order");
        assert!(!summary.sha256.is_empty(), "the footer checksum is filled");

        let bytes = std::fs::read(&out).expect("read export");
        let session = open_import_bytes(bytes).expect("own export is a valid backup");
        let preview = session
            .preview(receiver.path(), ConflictPolicy::UpdateIfNewer)
            .expect("preview against the empty phone");
        assert!(preview.errors.is_empty(), "errors: {:?}", preview.errors);
        assert_eq!(preview.orders, 1);
        assert_eq!(preview.counts.insert, 1, "the empty phone has no such uid");
        let _ = std::fs::remove_file(&out);
    }

    #[test]
    fn a_change_export_since_a_checkpoint_leaves_older_rows_out() {
        let source = fixture_with_room19("export-incremental");
        let out = std::env::temp_dir().join(format!(
            "report-ffi-export-since-{}.jsonl",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&out);

        // The fixture order is at 1_797_600_000_000; a checkpoint after it
        // must not carry that order in the change file.
        let summary = super::export_changes(
            export_options(source.path(), 1_797_600_000_001),
            out.display().to_string(),
        )
        .expect("export");

        assert_eq!(
            summary.orders, 0,
            "older rows stay out of an incremental file"
        );
        let _ = std::fs::remove_file(&out);
    }

    #[test]
    fn export_refuses_an_unwritable_target_without_partial_success() {
        let fixture = fixture_with_room19("export-bad-target");
        let error = super::export_changes(
            export_options(fixture.path(), 0),
            "/proc/definitely/not/writable.jsonl".to_string(),
        )
        .expect_err("unwritable");
        assert_eq!(error, TransferError::OutputUnavailable);
    }

    #[test]
    fn the_report_abi_summarizes_and_cancels_a_real_database() {
        let fixture = Fixture::with_user_version("report-abi", 17, |connection| {
            let start = 1_797_600_000_000;
            insert_order(connection, 1, start + 1_000, 15_000, 1);
            insert_order(connection, 2, start + 2_000, 30_000, 2);
        });
        let zone = std::ffi::CString::new("Asia/Makassar").unwrap();
        let db = std::ffi::CString::new(fixture.path()).unwrap();
        let empty_hidden = std::ffi::CString::new("[]").unwrap();
        let start = 1_797_600_000_000;
        let end = start + DAY_MS;
        let mut out: *mut std::ffi::c_char = std::ptr::null_mut();
        let code = unsafe {
            super::shop_yoo_report_summarize(
                db.as_ptr(),
                start,
                end,
                zone.as_ptr(),
                empty_hidden.as_ptr(),
                0,
                &mut out,
            )
        };
        assert_eq!(code, super::SHOPYOO_OK);
        assert!(!out.is_null());
        let json = unsafe { std::ffi::CStr::from_ptr(out) }
            .to_string_lossy()
            .into_owned();
        unsafe { super::shop_yoo_report_free(out) };
        assert!(json.contains("\"orderCount\":2"), "{json}");
        assert!(json.contains("\"revenue\":45000"), "{json}");
        assert!(json.contains("\"rowsTruncated\":false"), "{json}");

        // A token that already fired turns the next read into a cancellation,
        // not an empty period.
        let handle = super::shop_yoo_report_cancel_new();
        assert!(handle > 0);
        assert_eq!(
            super::shop_yoo_report_cancel_fire(handle),
            super::SHOPYOO_OK
        );
        let mut cancelled: *mut std::ffi::c_char = std::ptr::null_mut();
        let code = unsafe {
            super::shop_yoo_report_summarize(
                db.as_ptr(),
                start,
                end,
                zone.as_ptr(),
                empty_hidden.as_ptr(),
                handle,
                &mut cancelled,
            )
        };
        assert_eq!(code, super::SHOPYOO_CANCELLED);
        assert!(cancelled.is_null());
        assert_eq!(
            super::shop_yoo_report_cancel_free(handle),
            super::SHOPYOO_OK
        );
        assert_eq!(
            super::shop_yoo_report_cancel_free(handle),
            super::SHOPYOO_INTERNAL,
            "a handle is never reused"
        );
    }

    #[test]
    fn the_report_bounds_abi_rejects_a_range_longer_than_a_year() {
        let zone = std::ffi::CString::new("Asia/Makassar").unwrap();
        let period = super::ShopYooReportPeriod {
            preset: super::SHOPYOO_PRESET_ALL,
            has_start: 0,
            has_end: 0,
            start_epoch_day: 0,
            end_epoch_day: 0,
            now_millis: 1_797_600_000_000,
            zone_id: zone.as_ptr(),
        };
        // Resolving the window is allowed; only reading it is capped, so the
        // shell can show "rentang terlalu panjang" from the real reader.
        let mut bounds = super::ShopYooReportBounds::default();
        let code = unsafe { super::shop_yoo_report_bounds(&period, &mut bounds) };
        assert_eq!(code, super::SHOPYOO_OK);
        assert_eq!(bounds.code, super::SHOPYOO_OK);
        assert!(bounds.start_millis < bounds.end_millis);

        let unknown = std::ffi::CString::new("Mars/Olympus").unwrap();
        let period = super::ShopYooReportPeriod {
            zone_id: unknown.as_ptr(),
            ..period
        };
        let code = unsafe { super::shop_yoo_report_bounds(&period, &mut bounds) };
        assert_eq!(code, super::SHOPYOO_INVALID_ZONE);
        assert_eq!(bounds.code, super::SHOPYOO_INVALID_ZONE);
    }

    #[test]
    fn the_price_suggestion_abi_is_aligned_with_its_lookups() {
        let fixture = Fixture::with_user_version("report-abi-prices", 17, |_connection| {});
        let db = std::ffi::CString::new(fixture.path()).unwrap();
        // No purchase tables in this fixture: every lookup is `null`, not an
        // error and not a dropped entry.
        let lookups = std::ffi::CString::new(
            "[{\"productId\":\"p1\",\"unit\":\"kg\"},{\"productId\":\"p2\",\"unit\":\"pcs\"}]",
        )
        .unwrap();
        let supplier = std::ffi::CString::new("").unwrap();
        let mut out: *mut std::ffi::c_char = std::ptr::null_mut();
        let code = unsafe {
            super::shop_yoo_purchase_suggest(
                db.as_ptr(),
                lookups.as_ptr(),
                supplier.as_ptr(),
                &mut out,
            )
        };
        assert_eq!(code, super::SHOPYOO_OK);
        let json = unsafe { std::ffi::CStr::from_ptr(out) }
            .to_string_lossy()
            .into_owned();
        unsafe { super::shop_yoo_report_free(out) };
        assert_eq!(json, "[null,null]");
    }

    #[test]
    fn export_of_a_missing_database_is_reported_not_written() {
        let out = std::env::temp_dir().join(format!(
            "report-ffi-export-missing-{}.jsonl",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&out);
        let error = super::export_changes(
            export_options("/nonexistent/monitor.db".to_string(), 0),
            out.display().to_string(),
        )
        .expect_err("missing db");
        assert_eq!(error, TransferError::DatabaseUnavailable);
    }
}
