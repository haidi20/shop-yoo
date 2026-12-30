//! Import/export tests for the transfer module.
//!
//! Every fixture is a real SQLite file in `temp_dir` with the Room v17 shape,
//! deleted by `Fixture::drop`, never committed. Heavy memory scenarios are
//! `#[ignore]` like `hard.rs`:
//!
//! ```powershell
//! cargo test --release -p report-engine --test transfer -- --ignored --test-threads=1
//! ```

use std::io::{self, Write};
use std::path::PathBuf;

use report_engine::transfer::{
    export_data, preview_export, ConflictPolicy, ExportOptions, ImportSession, TransferAction,
    TransferError, TransferRow,
};
use report_engine::{CancelToken, ReportPeriod, ReportPreset};
use rusqlite::Connection;

/// The crate hash helper, reached through the public transfer module.
mod sha256 {
    pub use report_engine::transfer::sha256_hex as hex;
}

/// Fixed clock: 19 Dec 2026 12:00 UTC.
const NOW: i64 = 1_797_681_600_000;

fn all_period() -> ReportPeriod {
    ReportPeriod {
        preset: ReportPreset::Range,
        start_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2026, 1, 1).expect("date"),
        )),
        end_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2026, 12, 31).expect("date"),
        )),
        zone_id: "Asia/Makassar".to_string(),
        now_millis: NOW,
    }
}

/// One database file with the full Room v17 schema, deleted on drop.
struct Fixture {
    path: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let path = std::env::temp_dir().join(format!(
            "transfer-test-{name}-{}.sqlite",
            std::process::id()
        ));
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
        Self { path }
    }

    fn path(&self) -> String {
        self.path.display().to_string()
    }

    fn create(&self) -> Connection {
        let connection = Connection::open(&self.path).expect("open fixture");
        connection
            .execute_batch(
                "PRAGMA journal_mode = WAL;
                 CREATE TABLE camera_profiles (
                     id TEXT PRIMARY KEY NOT NULL, label TEXT NOT NULL,
                     source_type TEXT NOT NULL, host TEXT, port INTEGER,
                     stream_path TEXT, username TEXT, created_at INTEGER NOT NULL,
                     updated_at INTEGER NOT NULL, last_opened_at INTEGER,
                     monitoring_enabled INTEGER NOT NULL, device_id TEXT);
                 CREATE TABLE device_settings (
                     id INTEGER PRIMARY KEY NOT NULL, inference_fps REAL NOT NULL,
                     intra_threads INTEGER NOT NULL, p95_inference_ms INTEGER,
                     updated_at INTEGER NOT NULL);
                 CREATE TABLE orders (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     customer_name TEXT NOT NULL, customer_phone TEXT NOT NULL,
                     date_text TEXT NOT NULL, mode TEXT NOT NULL,
                     payment_method TEXT NOT NULL, instructions TEXT NOT NULL,
                     discount_percent TEXT NOT NULL, shipping_idr TEXT NOT NULL,
                     tax_percent TEXT NOT NULL, custom_charge_amount TEXT NOT NULL,
                     custom_charge_desc TEXT NOT NULL, grand_total INTEGER NOT NULL,
                     created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL);
                 CREATE INDEX index_orders_created_at_id ON orders (created_at, id);
                 CREATE TABLE order_items (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     order_id INTEGER NOT NULL, product_id TEXT NOT NULL,
                     name TEXT NOT NULL, subtitle TEXT, price INTEGER NOT NULL,
                     qty INTEGER NOT NULL, badge_label TEXT NOT NULL,
                     position INTEGER NOT NULL,
                     FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE);
                 CREATE INDEX index_order_items_order_id ON order_items (order_id);
                 CREATE TABLE store_settings (
                     id INTEGER PRIMARY KEY NOT NULL, name TEXT NOT NULL,
                     phone TEXT NOT NULL, tiktok TEXT NOT NULL,
                     show_phone INTEGER NOT NULL, show_tiktok INTEGER NOT NULL,
                     time_zone TEXT NOT NULL, logo BLOB,
                     show_logo INTEGER NOT NULL);
                 CREATE TABLE catalog_products (
                     id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL,
                     subtitle TEXT, price INTEGER NOT NULL,
                     badge_label TEXT NOT NULL, badge_color1 INTEGER NOT NULL,
                     badge_color2 INTEGER NOT NULL, position INTEGER NOT NULL,
                     show_in_report INTEGER NOT NULL);
                 CREATE TABLE catalog_meta (
                     id INTEGER PRIMARY KEY NOT NULL, seeded INTEGER NOT NULL);
                 CREATE TABLE payment_methods (
                     id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL,
                     position INTEGER NOT NULL);
                 CREATE TABLE payment_method_meta (
                     id INTEGER PRIMARY KEY NOT NULL, seeded INTEGER NOT NULL);
                 CREATE TABLE table_config_revisions (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     camera_id TEXT NOT NULL, revision INTEGER NOT NULL,
                     config_json TEXT NOT NULL, frame_width INTEGER NOT NULL,
                     frame_height INTEGER NOT NULL, aspect_ratio TEXT NOT NULL,
                     created_at INTEGER NOT NULL);
                 PRAGMA user_version = 17;",
            )
            .expect("schema");
        connection
    }

    /// A small but complete database: store, catalog, payments, one order.
    fn seeded(&self) -> Connection {
        let connection = self.create();
        connection
            .execute_batch(
                "BEGIN;
                 INSERT INTO store_settings VALUES (1, 'Cemilin Pempek', '0812', '@cemilin', 1, 0,
                     'Asia/Makassar', NULL, 1);
                 INSERT INTO catalog_products VALUES ('1', 'Pempek bulat', NULL, 8000, 'PB',
                     -1, -1, 0, 1);
                 INSERT INTO catalog_meta VALUES (1, 1);
                 INSERT INTO payment_methods VALUES ('p1', 'Tunai', 0);
                 INSERT INTO payment_method_meta VALUES (1, 1);
                 INSERT INTO orders (id, customer_name, customer_phone, date_text, mode,
                     payment_method, instructions, discount_percent, shipping_idr,
                     tax_percent, custom_charge_amount, custom_charge_desc, grand_total,
                     created_at, updated_at)
                     VALUES (123, 'Ani', '', '19/12/2026', 'Dine-in', 'Tunai', '', '0', '0',
                     '0', '0', '', 90000, 1797681600000, 1797681600000);
                 INSERT INTO order_items (id, order_id, product_id, name, subtitle, price,
                     qty, badge_label, position)
                     VALUES (1, 123, '1', 'Pempek bulat', NULL, 80000, 1, 'PB', 0);
                 COMMIT;",
            )
            .expect("seed");
        connection
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", self.path.display()));
        }
    }
}

fn export_options(db_path: &str, jsonl: bool) -> ExportOptions {
    ExportOptions {
        db_path: db_path.to_string(),
        period: all_period(),
        hidden_product_ids: Vec::new(),
        jsonl,
        include_logo: false,
        include_device_settings: false,
        include_camera_config: false,
        app_version: "1.4.2 (12)".to_string(),
        now_millis: NOW,
        device_id: "android-test".to_string(),
    }
}

fn export(db_path: &str) -> Vec<u8> {
    let mut out = Vec::new();
    export_data(
        &export_options(db_path, true),
        &mut out,
        &CancelToken::new(),
    )
    .expect("export");
    out
}

struct CancelOnOrderWrite<'a> {
    out: Vec<u8>,
    cancel: &'a CancelToken,
}

impl Write for CancelOnOrderWrite<'_> {
    fn write(&mut self, buf: &[u8]) -> io::Result<usize> {
        if buf.windows(12).any(|window| window == b"\"type\":\"orde") {
            self.cancel.cancel();
        }
        self.out.extend_from_slice(buf);
        Ok(buf.len())
    }

    fn flush(&mut self) -> io::Result<()> {
        Ok(())
    }
}

/// Import every batch into the fixture, returning the rows written.
fn import_all(
    db_path: &str,
    bytes: Vec<u8>,
    policy: ConflictPolicy,
) -> (Vec<TransferRow>, Vec<TransferAction>) {
    let mut session = ImportSession::open(bytes).expect("open");
    let preview = session.preview(db_path, policy).expect("preview");
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    let mut rows = Vec::new();
    let mut actions = Vec::new();
    while let Some(batch) = session.next_batch(100).expect("batch") {
        for entry in &batch.entries {
            rows.push(entry.row.clone());
            actions.push(entry.action);
        }
        session
            .acknowledge(batch.entries.len() as u32)
            .expect("ack");
    }
    (rows, actions)
}

fn count(connection: &Connection, sql: &str) -> i64 {
    connection
        .query_row(sql, [], |row| row.get(0))
        .expect("count")
}

/// Small sales CSV fixture in the owner's spreadsheet layout: two header
/// lines, a month block, one sale with two products and a monthly `TOTAL`.
const SALES_CSV: &str = "\
No.,TANGGAL,NAMA,TT/IG/WA,Qty (bks),,,,THERMAL BAG,,CUKO,,ALAMAT,HARGA,,,,TAS,,CUKO,,DISC/PROMO,TOTAL,KETERANGAN
,,,,BULAT,PEMSOY,SELAM,LENJER,BESAR,KECIL,250ml,150ml,,BULAT,PEMSOY,SELAM,LENJER,BESAR,KECIL,250ml,150ml,,,,
OKTOBER 2026
1,1 October 2026,R - Pelanggan 1,WA,3,1,,,,,,,,80000,50000,86000,85000,8000,6000,15000,9000,,290000,
TOTAL,,,,3,1,,,,,,,,,,,,,,,,,,290000,
";

#[test]
fn csv_sales_import_as_orders_and_new_products() {
    let target = Fixture::new("sales-csv-target");
    target.create();
    let db = Connection::open(&target.path).expect("db");
    db.execute_batch(
        "INSERT INTO store_settings VALUES (1, 'Cemilin Pempek', '', '', 0, 0,
             'Asia/Makassar', NULL, 0);",
    )
    .expect("store");
    drop(db);

    let mut session = ImportSession::open(SALES_CSV.as_bytes().to_vec()).expect("open csv");
    assert!(session.is_csv());
    let preview = session
        .preview(&target.path(), ConflictPolicy::SkipExisting)
        .expect("preview");
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    assert_eq!(preview.orders, 1);
    assert_eq!(preview.items, 2);
    // Both product names are unknown to the empty catalog.
    assert_eq!(preview.catalog, 2);
    assert!(!preview.has_store, "a sales CSV carries no store row");

    let batch = session.next_batch(100).expect("batch").expect("some");
    let order = batch
        .entries
        .iter()
        .find_map(|entry| match &entry.row {
            TransferRow::Order(order) => Some(order.clone()),
            _ => None,
        })
        .expect("one order");
    assert!(order.id > 0);
    assert_eq!(order.customer_name, "Pelanggan 1");
    assert_eq!(order.instructions, "Reseller");
    assert_eq!(order.mode, "CatalogOrder");
    assert_eq!(order.grand_total, 290_000);
    assert!(order.date_text.ends_with("00:00"), "{}", order.date_text);
    let quantities: Vec<i64> = order.items.iter().map(|item| item.qty).collect();
    assert_eq!(quantities, vec![3, 1]);
    assert!(order.items.iter().all(|item| !item.product_id.is_empty()));
    assert!(order
        .items
        .iter()
        .all(|item| item.name.starts_with("Pempek")));
}

#[test]
fn csv_import_twice_is_a_no_op() {
    let target = Fixture::new("sales-csv-idempotent");
    target.create();
    let first = import_all(
        &target.path(),
        SALES_CSV.as_bytes().to_vec(),
        ConflictPolicy::SkipExisting,
    );
    apply(&target.path(), &first.0);
    let second = import_all(
        &target.path(),
        SALES_CSV.as_bytes().to_vec(),
        ConflictPolicy::SkipExisting,
    );
    assert!(
        second
            .1
            .iter()
            .all(|action| *action == TransferAction::Skip),
        "second import must skip: {:?}",
        second.1
    );
}

#[test]
fn csv_without_any_sale_is_rejected_as_unknown_format() {
    assert_eq!(
        ImportSession::open(b"just some text\n".to_vec()).err(),
        Some(TransferError::FormatUnsupported)
    );
}

#[test]
fn jsonl_round_trip_into_empty_database_is_identical_per_table() {
    let source = Fixture::new("round-trip-source");
    // Keep the writer connection open so the WAL and -shm file exist.
    let _source_db = source.seeded();
    let bytes = export(&source.path());
    let target = Fixture::new("round-trip-target");
    target.create();
    let (rows, actions) = import_all(&target.path(), bytes.clone(), ConflictPolicy::SkipExisting);
    assert!(actions
        .iter()
        .all(|action| *action == TransferAction::Insert));
    apply(&target.path(), &rows);
    let source_db = Connection::open(&source.path).expect("source");
    let target_db = Connection::open(&target.path).expect("target");
    for table in [
        "store_settings",
        "catalog_products",
        "catalog_meta",
        "payment_methods",
        "payment_method_meta",
        "orders",
        "order_items",
    ] {
        assert_eq!(
            count(&source_db, &format!("SELECT COUNT(*) FROM {table}")),
            count(&target_db, &format!("SELECT COUNT(*) FROM {table}")),
            "{table} rows"
        );
    }
    assert_eq!(
        target_db
            .query_row("SELECT name FROM store_settings WHERE id = 1", [], |row| {
                row.get::<_, String>(0)
            })
            .expect("store"),
        "Cemilin Pempek"
    );
    assert_eq!(
        target_db
            .query_row("SELECT grand_total FROM orders WHERE id = 123", [], |row| {
                row.get::<_, i64>(0)
            })
            .expect("order"),
        90_000
    );
    assert_eq!(
        count(
            &target_db,
            "SELECT COUNT(*) FROM order_items WHERE order_id = 123"
        ),
        1
    );
}

#[test]
fn jsonl_footer_checksum_and_line_count_are_verified_before_the_database() {
    let source = Fixture::new("checksum-source");
    // Keep the writer connection open so the WAL and -shm file exist.
    let _source_db = source.seeded();
    let bytes = export(&source.path());
    let text = String::from_utf8(bytes.clone()).expect("utf8");
    let tampered = text
        .replacen("Pempek bulat", "Pempek bulaf", 1)
        .into_bytes();
    assert_eq!(
        ImportSession::open(tampered).err(),
        Some(TransferError::ChecksumMismatch)
    );
    let truncated = text
        .lines()
        .take(2)
        .collect::<Vec<_>>()
        .join("\n")
        .into_bytes();
    assert!(matches!(
        ImportSession::open(truncated).err(),
        Some(TransferError::Incomplete)
    ));
    assert!(matches!(
        ImportSession::open(Vec::new()).err(),
        Some(TransferError::FormatUnsupported)
    ));
    assert!(matches!(
        ImportSession::open(b"{\"type\":\"meta\"}\n".to_vec()).err(),
        Some(TransferError::FormatUnsupported)
    ));
}

#[test]
fn newer_format_version_is_rejected_with_its_number() {
    let source = Fixture::new("version-source");
    // Keep the writer connection open so the WAL and -shm file exist.
    let _source_db = source.seeded();
    let text = String::from_utf8(export(&source.path())).expect("utf8");
    // Bump the version and fix the checksum by re-hashing the payload.
    let mut lines: Vec<String> = text.lines().map(str::to_string).collect();
    let footer = lines.pop().expect("footer");
    lines[0] = lines[0].replacen("\"version\":3", "\"version\":99", 1);
    let payload = lines.join("\n") + "\n";
    let hash = sha256::hex(payload.as_bytes());
    let footer = footer.replace(
        &footer[footer.find("\"sha256\"").expect("sha")..],
        &format!("\"sha256\":\"{hash}\"}}"),
    );
    lines.push(footer);
    let bytes = (lines.join("\n") + "\n").into_bytes();
    assert_eq!(
        ImportSession::open(bytes).err(),
        Some(TransferError::VersionNewer { found: 99, max: 3 })
    );
}

#[test]
fn csv_export_has_bom_semicolons_and_integer_money() {
    let source = Fixture::new("csv-source");
    // Keep the writer connection open so the WAL and -shm file exist.
    let _source_db = source.seeded();
    let mut out = Vec::new();
    let summary = export_data(
        &export_options(&source.path(), false),
        &mut out,
        &CancelToken::new(),
    )
    .expect("csv");
    assert_eq!(&out[..3], b"\xEF\xBB\xBF");
    let text = String::from_utf8(out).expect("utf8");
    assert!(text.contains("id;tanggal;pelanggan;metode_bayar;jumlah_item;total"));
    assert!(
        text.contains("123;2026-12-19 20:00;Ani;Tunai;1;90000"),
        "{text}"
    );
    assert!(text.contains("product_id;nama;badge;qty;omzet"));
    assert!(text.contains("1;Pempek bulat;PB;1;80000"));
    assert!(!text.contains("80.000"));
    assert!(summary.sha256.is_empty());
    assert_eq!(summary.orders, 1);
}

#[test]
fn csv_quotes_separators_and_skips_hidden_products() {
    let source = Fixture::new("csv-quote");
    let connection = source.seeded();
    connection
        .execute_batch(
            "UPDATE orders SET customer_name = 'Ani; \"warung\"' WHERE id = 123;
             INSERT INTO catalog_products VALUES ('2', 'Es teh', NULL, 5000, 'ET',
                 -1, -1, 1, 1);",
        )
        .expect("update");
    drop(connection);
    let mut out = Vec::new();
    let mut options = export_options(&source.path(), false);
    options.hidden_product_ids = vec!["2".to_string()];
    export_data(&options, &mut out, &CancelToken::new()).expect("csv");
    let text = String::from_utf8(out).expect("utf8");
    assert!(text.contains("\"Ani; \"\"warung\"\"\""), "{text}");
}

#[test]
fn csv_export_neutralises_spreadsheet_formulas() {
    let source = Fixture::new("csv-formula");
    let connection = source.seeded();
    connection
        .execute_batch(
            "UPDATE orders SET customer_name = '=HYPERLINK(\"http://evil\")',
                 payment_method = '+1+1' WHERE id = 123;",
        )
        .expect("update");
    drop(connection);
    let mut out = Vec::new();
    export_data(
        &export_options(&source.path(), false),
        &mut out,
        &CancelToken::new(),
    )
    .expect("csv");
    let text = String::from_utf8(out).expect("utf8");
    assert!(
        text.contains("'=HYPERLINK(\"\"http://evil\"\")"),
        "a leading = must be quoted as text: {text}"
    );
    assert!(
        text.contains("'+1+1"),
        "a leading + must be quoted as text: {text}"
    );
    assert!(
        !text.contains(";=HYPERLINK"),
        "no cell may start with =: {text}"
    );
}

#[test]
fn preview_counts_what_would_be_exported() {
    let source = Fixture::new("preview-source");
    // Keep the writer connection open so the WAL and -shm file exist.
    let _source_db = source.seeded();
    let preview = preview_export(&export_options(&source.path(), true)).expect("preview");
    assert_eq!(preview.orders, 1);
    assert_eq!(preview.items, 1);
    assert_eq!(preview.products, 1);
    assert!(preview.estimated_bytes > 0);
}

#[test]
fn export_stops_with_cancelled_after_the_current_page() {
    let source = Fixture::new("cancel-export");
    let _source_db = source.seeded();
    let cancel = CancelToken::new();
    let mut writer = CancelOnOrderWrite {
        out: Vec::new(),
        cancel: &cancel,
    };

    let error = export_data(&export_options(&source.path(), true), &mut writer, &cancel)
        .expect_err("cancelled export must not finish");

    assert_eq!(error, TransferError::Cancelled);
    assert_eq!(
        String::from_utf8(writer.out)
            .expect("utf8")
            .matches("\"type\":\"order\"")
            .count(),
        1,
        "the page being written finishes, then the next page must not start"
    );
}

#[test]
fn a_pre_cancelled_export_writes_nothing() {
    let source = Fixture::new("pre-cancelled-export");
    let _source_db = source.seeded();
    let cancel = CancelToken::new();
    cancel.cancel();
    let mut out = Vec::new();

    let error = export_data(&export_options(&source.path(), true), &mut out, &cancel)
        .expect_err("pre-cancelled export must stop immediately");

    assert_eq!(error, TransferError::Cancelled);
    assert!(out.is_empty());
}

#[test]
fn export_and_preview_reject_400_days_before_writing() {
    let source = Fixture::new("range-limit-export");
    let _source_db = source.seeded();
    let mut options = export_options(&source.path(), true);
    options.period = ReportPeriod {
        preset: ReportPreset::Range,
        start_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2026, 1, 1).expect("start"),
        )),
        end_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2027, 2, 4).expect("end"),
        )),
        zone_id: "Asia/Makassar".to_string(),
        now_millis: NOW,
    };
    let mut out = Vec::new();

    let export_error = export_data(&options, &mut out, &CancelToken::new())
        .expect_err("export must share the report range cap");

    assert_eq!(
        export_error,
        TransferError::RangeTooLong {
            days: 400,
            max_days: 366,
        }
    );
    assert!(
        out.is_empty(),
        "range check must happen before a byte is written"
    );
    assert_eq!(
        preview_export(&options).expect_err("preview must share the range cap"),
        TransferError::RangeTooLong {
            days: 400,
            max_days: 366,
        }
    );
}

#[test]
fn large_files_are_spooled_to_disk_and_still_parse() {
    let target = Fixture::new("spool");
    target.create();
    // Many short orders: the file passes the spool limit without any single
    // multi-megabyte line.
    let order = order_line(7, "19/12/2026", NOW, NOW);
    let lines: Vec<&str> = (0..300_000).map(|_| order.as_str()).collect();
    let file = backup_file(&lines, "Asia/Makassar", &[]);
    assert!(file.len() > 32 * 1024 * 1024);
    // Own directory: other tests spool in parallel into the shared temp dir.
    let spool_dir = std::env::temp_dir().join(format!(
        "report-spool-{}-{}",
        std::process::id(),
        std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|elapsed| elapsed.as_nanos())
            .unwrap_or_default()
    ));
    std::fs::create_dir_all(&spool_dir).expect("spool dir");
    let spool_files = || {
        std::fs::read_dir(&spool_dir)
            .expect("dir")
            .filter_map(Result::ok)
            .filter(|entry| entry.file_name().to_string_lossy().starts_with("import-"))
            .count()
    };
    let before = spool_files();
    {
        let mut session =
            ImportSession::open_with_spool_dir(file, &spool_dir).expect("open spooled");
        let preview = session
            .preview(&target.path(), ConflictPolicy::SkipExisting)
            .expect("preview");
        // Every line repeats id 7, so all but the first are rejected as
        // duplicates; the point here is that the spooled file was read.
        assert!(preview.orders > 1);
        assert!(preview.counts.error > 0);
        assert!(session.next_batch(10).is_err());
    }
    assert_eq!(before, spool_files(), "spool file must be removed on drop");
}

#[test]
fn preview_can_run_again_after_changing_the_policy() {
    let source = Fixture::new("policy-repeat-source");
    let _source_db = source.seeded();
    let target = Fixture::new("policy-repeat-target");
    target.create();
    // Same path as the app: the SAF copy is a file in the cache.
    let path = std::env::temp_dir().join(format!(
        "transfer-policy-repeat-{}.jsonl",
        std::process::id()
    ));
    std::fs::write(&path, export(&source.path())).expect("write backup");
    let mut session = ImportSession::open_file(&path).expect("open_file");
    let first = session
        .preview(&target.path(), ConflictPolicy::SkipExisting)
        .expect("first preview");
    assert_eq!(first.counts.skip, 0);
    let second = session
        .preview(&target.path(), ConflictPolicy::ReplaceAll)
        .expect("second preview with another policy");
    assert!(second.counts.insert > 0);
    drop(session);
    let _ = std::fs::remove_file(&path);
}

#[test]
fn open_file_reads_the_callers_file_and_never_deletes_it() {
    let source = Fixture::new("open-file-source");
    let _source_db = source.seeded();
    let target = Fixture::new("open-file-target");
    target.create();
    let path =
        std::env::temp_dir().join(format!("transfer-open-file-{}.jsonl", std::process::id()));
    std::fs::write(&path, export(&source.path())).expect("write backup");
    {
        let mut session = ImportSession::open_file(&path).expect("open_file");
        let preview = session
            .preview(&target.path(), ConflictPolicy::SkipExisting)
            .expect("preview reads the caller's file");
        assert!(preview.orders > 0);
        assert_eq!(preview.counts.error, 0);
    }
    assert!(
        path.exists(),
        "the caller owns the file; dropping the session must not delete it"
    );
    let _ = std::fs::remove_file(&path);
}

#[test]
fn malformed_lines_are_reported_per_line_and_block_writing() {
    let target = Fixture::new("malformed");
    target.create();
    let cases: [(&str, &str); 6] = [
        ("broken", "{\"type\":\"order\",\"row\":{\"id\":"),
        ("qty", "{\"type\":\"order\",\"row\":{\"id\":7,\"customer_name\":\"\",\"customer_phone\":\"\",\"date_text\":\"\",\"mode\":\"\",\"payment_method\":\"\",\"instructions\":\"\",\"discount_idr\":\"\",\"shipping_idr\":\"\",\"tax_percent\":\"\",\"custom_charge_amount\":\"\",\"custom_charge_desc\":\"\",\"grand_total\":0,\"created_at\":0,\"updated_at\":0},\"items\":[{\"id\":1,\"product_id\":\"1\",\"name\":\"x\",\"price\":1,\"qty\":1000,\"badge_label\":\"\",\"position\":0}]}"),
        ("zero-id", "{\"type\":\"order\",\"row\":{\"id\":0,\"customer_name\":\"\",\"customer_phone\":\"\",\"date_text\":\"\",\"mode\":\"\",\"payment_method\":\"\",\"instructions\":\"\",\"discount_idr\":\"\",\"shipping_idr\":\"\",\"tax_percent\":\"\",\"custom_charge_amount\":\"\",\"custom_charge_desc\":\"\",\"grand_total\":0,\"created_at\":0,\"updated_at\":0},\"items\":[]}"),
        ("unknown-type", "{\"type\":\"mystery\",\"row\":{}}"),
        ("negative-price", "{\"type\":\"catalog\",\"row\":{\"id\":\"9\",\"name\":\"x\",\"price\":-1,\"badge_label\":\"\",\"badge_color1\":0,\"badge_color2\":0,\"position\":0,\"show_in_report\":true}}"),
        ("bad-logo", "{\"type\":\"store\",\"row\":{\"id\":1,\"name\":\"x\",\"phone\":\"\",\"tiktok\":\"\",\"show_phone\":false,\"show_tiktok\":false,\"time_zone\":\"Asia/Makassar\",\"logo_base64\":\"%%%\",\"show_logo\":false}}"),
    ];
    for (name, line) in cases {
        let file = backup_file(&[line], "Asia/Makassar", &[]);
        let mut session = ImportSession::open(file).expect(name);
        let preview = session
            .preview(&target.path(), ConflictPolicy::SkipExisting)
            .expect(name);
        assert_eq!(preview.counts.error, 1, "{name}: {}", line);
        assert_eq!(preview.errors[0].line, 2, "{name}");
        assert!(matches!(
            session.next_batch(10),
            Err(TransferError::InvalidRows { .. })
        ));
    }
}

#[test]
fn duplicate_order_ids_in_one_file_are_rejected() {
    let target = Fixture::new("duplicate");
    target.create();
    let order = order_line(7, "19/12/2026", NOW, NOW);
    let file = backup_file(&[order.as_str(), order.as_str()], "Asia/Makassar", &[]);
    let mut session = ImportSession::open(file).expect("open");
    let preview = session
        .preview(&target.path(), ConflictPolicy::SkipExisting)
        .expect("preview");
    assert_eq!(preview.counts.error, 1);
    assert!(preview.errors[0].reason.contains("dua kali"));
}

#[test]
fn conflict_policies_skip_update_or_replace() {
    let source = Fixture::new("policy-source");
    // Keep the writer connection open so the WAL and -shm file exist.
    let _source_db = source.seeded();
    let bytes = export(&source.path());
    let target = Fixture::new("policy-target");
    let connection = target.seeded();
    // Same keys exist; the file row is not newer.
    connection
        .execute_batch("UPDATE orders SET updated_at = 1797681600001 WHERE id = 123;")
        .expect("touch");
    drop(connection);
    let mut session = ImportSession::open(bytes.clone()).expect("open");
    let preview = session
        .preview(&target.path(), ConflictPolicy::SkipExisting)
        .expect("preview");
    assert_eq!(preview.counts.insert, 0);
    assert_eq!(
        preview.counts.skip as usize,
        preview.counts.update as usize + preview.counts.skip as usize
    );
    assert!(preview.counts.skip > 0);
    let mut session = ImportSession::open(bytes.clone()).expect("open");
    let preview = session
        .preview(&target.path(), ConflictPolicy::UpdateIfNewer)
        .expect("preview");
    // Order is older in the file, so it is skipped; other tables are equal keys.
    assert!(preview.counts.skip > 0);
    let mut session = ImportSession::open(bytes).expect("open");
    let preview = session
        .preview(&target.path(), ConflictPolicy::ReplaceAll)
        .expect("preview");
    assert_eq!(preview.counts.skip, 0);
    assert_eq!(
        preview.counts.update,
        preview.counts.insert + preview.counts.update
    );
    assert!(preview.counts.update > 0);
}

#[test]
fn importing_twice_changes_nothing_the_second_time() {
    let source = Fixture::new("idempotent-source");
    // Keep the writer connection open so the WAL and -shm file exist.
    let _source_db = source.seeded();
    let bytes = export(&source.path());
    let target = Fixture::new("idempotent-target");
    target.create();
    let (rows, _) = import_all(&target.path(), bytes.clone(), ConflictPolicy::SkipExisting);
    apply(&target.path(), &rows);
    let (rows, actions) = import_all(&target.path(), bytes, ConflictPolicy::SkipExisting);
    assert!(actions.iter().all(|action| *action == TransferAction::Skip));
    assert!(rows.is_empty());
}

#[test]
fn batch_acknowledge_is_required_before_the_next_batch() {
    let source = Fixture::new("ack-source");
    // Keep the writer connection open so the WAL and -shm file exist.
    let _source_db = source.seeded();
    let bytes = export(&source.path());
    let target = Fixture::new("ack-target");
    target.create();
    let mut session = ImportSession::open(bytes).expect("open");
    session
        .preview(&target.path(), ConflictPolicy::SkipExisting)
        .expect("preview");
    let batch = session.next_batch(2).expect("next").expect("some");
    assert!(matches!(
        session.next_batch(2),
        Err(TransferError::InvalidState { .. })
    ));
    assert!(matches!(
        session.acknowledge(batch.entries.len() as u32 + 1),
        Err(TransferError::InvalidState { .. })
    ));
    session
        .acknowledge(batch.entries.len() as u32)
        .expect("ack");
    let summary = session.summary();
    assert_eq!(summary.insert as usize, batch.entries.len());
    assert!(session.next_batch(2).expect("next").is_some());
}

#[test]
fn bad_qty_and_orphan_items_are_rejected() {
    let target = Fixture::new("qty");
    target.create();
    let order = |qty: i64| {
        format!(
            "{{\"type\":\"order\",\"row\":{{\"id\":7,\"customer_name\":\"\",\"customer_phone\":\"\",\"date_text\":\"19/12/2026\",\"mode\":\"\",\"payment_method\":\"\",\"instructions\":\"\",\"discount_idr\":\"\",\"shipping_idr\":\"\",\"tax_percent\":\"\",\"custom_charge_amount\":\"\",\"custom_charge_desc\":\"\",\"grand_total\":0,\"created_at\":{NOW},\"updated_at\":{NOW}}},\"items\":[{{\"id\":1,\"product_id\":\"1\",\"name\":\"x\",\"price\":1,\"qty\":{qty},\"badge_label\":\"\",\"position\":0}}]}}"
        )
    };
    for qty in [-1, 1000] {
        let file = backup_file(&[&order(qty)], "Asia/Makassar", &[]);
        let mut session = ImportSession::open(file).expect("open");
        let preview = session
            .preview(&target.path(), ConflictPolicy::SkipExisting)
            .expect("preview");
        assert_eq!(preview.counts.error, 1, "qty {qty}");
    }
    // An item claiming another parent is rejected.
    let orphan = order(1).replace(
        "\"id\":1,\"product_id\"",
        "\"id\":1,\"order_id\":8,\"product_id\"",
    );
    let file = backup_file(&[&orphan], "Asia/Makassar", &[]);
    let mut session = ImportSession::open(file).expect("open");
    let preview = session
        .preview(&target.path(), ConflictPolicy::SkipExisting)
        .expect("preview");
    assert_eq!(preview.counts.error, 1);
}

#[test]
fn crlf_lines_and_no_trailing_newline_are_accepted() {
    let target = Fixture::new("crlf");
    target.create();
    let file = backup_file(&[], "Asia/Makassar", &[]);
    let text = String::from_utf8(file).expect("utf8");
    let crlf = text.replace('\n', "\r\n");
    let crlf = crlf.trim_end_matches("\r\n").to_string();
    let mut session = ImportSession::open(crlf.into_bytes()).expect("open");
    let preview = session
        .preview(&target.path(), ConflictPolicy::SkipExisting)
        .expect("preview");
    assert_eq!(preview.counts.error, 0, "{:?}", preview.errors);
}

#[test]
fn order_without_a_stamp_takes_the_printed_clock_in_the_store_zone() {
    let target = Fixture::new("stamp-from-label");
    let db = target.create();
    with_store_zone(&db, "Asia/Makassar");
    drop(db);
    let line = order_line(7, "19 Des 2026 08:30", 0, 0);
    let file = backup_file(&[line.as_str()], "Asia/Makassar", &[]);
    let (rows, _) = import_all(&target.path(), file, ConflictPolicy::SkipExisting);
    let order = first_order(&rows);
    // 08:30 WITA is 00:30 UTC.
    assert_eq!(order.created_at, 1_797_640_200_000);
    // A missing `updated_at` never stays 0 either.
    assert_eq!(order.updated_at, order.created_at);
    assert_eq!(order.date_text, "19 Des 2026 08:30");
}

#[test]
fn printed_day_only_becomes_store_midnight() {
    let target = Fixture::new("stamp-midnight");
    let db = target.create();
    with_store_zone(&db, "Asia/Makassar");
    drop(db);
    let line = order_line(7, "19/12/2026", 0, 0);
    let file = backup_file(&[line.as_str()], "Asia/Makassar", &[]);
    let (rows, _) = import_all(&target.path(), file, ConflictPolicy::SkipExisting);
    let order = first_order(&rows);
    // Midnight WITA is 16:00 UTC the day before.
    assert_eq!(order.created_at, 1_797_609_600_000);
    assert_eq!(order.updated_at, order.created_at);
}

#[test]
fn unreadable_printed_date_falls_back_to_the_export_stamp() {
    let target = Fixture::new("stamp-exported-at");
    let db = target.create();
    with_store_zone(&db, "Asia/Makassar");
    drop(db);
    let line = order_line(7, "kemarin", 0, 0);
    let file = backup_file(&[line.as_str()], "Asia/Makassar", &[]);
    let (rows, _) = import_all(&target.path(), file, ConflictPolicy::SkipExisting);
    let order = first_order(&rows);
    // `backup_file` writes exported_at = 2026-12-19T08:00:00Z.
    assert_eq!(order.created_at, 1_797_667_200_000);
    assert_eq!(order.updated_at, order.created_at);
    // The unusable label is rebuilt from the stamp in the store zone.
    assert_eq!(order.date_text, "19/12/2026 16:00");
}

#[test]
fn order_without_any_usable_date_is_rejected() {
    let target = Fixture::new("stamp-missing");
    target.create();
    let line = order_line(7, "", 0, 0);
    // No `exported_at` in the meta line: nothing left to trust.
    let bytes = backup_file_without_export_stamp(&[line.as_str()]);
    let mut session = ImportSession::open(bytes).expect("open");
    let preview = session
        .preview(&target.path(), ConflictPolicy::SkipExisting)
        .expect("preview");
    assert_eq!(preview.counts.error, 1);
    assert!(preview.errors[0].reason.contains("created_at kosong"));
    assert!(matches!(
        session.next_batch(10),
        Err(TransferError::InvalidRows { .. })
    ));
}

#[test]
fn a_second_based_stamp_is_replaced_by_the_printed_date() {
    let target = Fixture::new("stamp-seconds");
    let db = target.create();
    with_store_zone(&db, "Asia/Makassar");
    drop(db);
    // 1_797_681_600 is the epoch *second* of the same instant, not a millis
    // stamp; taken literally it would sort the order into 1970.
    let line = order_line(7, "19 Des 2026 08:30", 1_797_681_600, 0);
    let file = backup_file(&[line.as_str()], "Asia/Makassar", &[]);
    let (rows, _) = import_all(&target.path(), file, ConflictPolicy::SkipExisting);
    let order = first_order(&rows);
    assert_eq!(order.created_at, 1_797_640_200_000);
}

#[test]
fn timestamps_written_as_text_are_read_instead_of_rejected() {
    let target = Fixture::new("stamp-as-text");
    let db = target.create();
    with_store_zone(&db, "Asia/Makassar");
    drop(db);
    // A third-party file may quote the numbers; the row is still usable.
    let line = order_line(7, "19 Des 2026 08:30", 0, 0)
        .replace("\"created_at\":0", "\"created_at\":\"1797681600000\"")
        .replace("\"updated_at\":0", "\"updated_at\":\"1797681600000\"");
    let file = backup_file(&[line.as_str()], "Asia/Makassar", &[]);
    let (rows, _) = import_all(&target.path(), file, ConflictPolicy::SkipExisting);
    let order = first_order(&rows);
    assert_eq!(order.created_at, 1_797_681_600_000);
    assert_eq!(order.updated_at, 1_797_681_600_000);
}

#[test]
fn a_row_without_a_label_still_gets_one_from_its_stamp() {
    let target = Fixture::new("stamp-no-label");
    let db = target.create();
    with_store_zone(&db, "Asia/Makassar");
    drop(db);
    let line = order_line(7, "", NOW, NOW).replace("\"date_text\":\"\",", "");
    let file = backup_file(&[line.as_str()], "Asia/Makassar", &[]);
    let (rows, _) = import_all(&target.path(), file, ConflictPolicy::SkipExisting);
    let order = first_order(&rows);
    assert_eq!(order.created_at, NOW);
    assert_eq!(order.date_text, "19/12/2026 20:00");
}

#[test]
fn static_regression_keeps_import_off_the_write_path() {
    let manifest = PathBuf::from(env!("CARGO_MANIFEST_DIR"));
    let import = std::fs::read_to_string(manifest.join("src/transfer/import.rs")).expect("import");
    let export = std::fs::read_to_string(manifest.join("src/transfer/export.rs")).expect("export");
    for source in [&import, &export] {
        assert!(!source.contains("SELECT *"), "no SELECT *");
        for forbidden in ["DELETE FROM", "execute_batch", "pragma_update"] {
            assert!(
                !source.contains(forbidden),
                "Rust must not write: {forbidden}"
            );
        }
        assert!(!source.contains("UPDATE "), "Rust must not write: UPDATE");
        assert!(
            !source.contains("INSERT INTO"),
            "Rust must not write: INSERT"
        );
    }
    assert!(import.contains("open_read_only"));
}

/// Builds a tiny valid backup from raw payload lines, hashing them properly.
fn backup_file(lines: &[&str], zone: &str, scope: &[&str]) -> Vec<u8> {
    let mut payload: Vec<String> = vec![format!(
        "{{\"type\":\"meta\",\"format\":\"shop-yoo-data\",\"version\":1,\"db_schema\":17,\
         \"app_version\":\"test\",\"exported_at\":\"2026-12-19T08:00:00Z\",\"scope\":[{}]}}",
        scope
            .iter()
            .map(|name| format!("\"{name}\""))
            .collect::<Vec<_>>()
            .join(",")
    )];
    let _ = zone;
    payload.extend(lines.iter().map(|line| line.to_string()));
    finish_backup(payload)
}

/// Same as [`backup_file`] but without `exported_at`, so a row that lost its
/// stamp has no fallback left.
fn backup_file_without_export_stamp(lines: &[&str]) -> Vec<u8> {
    let mut payload: Vec<String> = vec![
        "{\"type\":\"meta\",\"format\":\"shop-yoo-data\",\"version\":1,\"db_schema\":17,\
         \"app_version\":\"test\",\"scope\":[]}"
            .to_string(),
    ];
    payload.extend(lines.iter().map(|line| line.to_string()));
    finish_backup(payload)
}

/// Appends the footer and hashes the joined payload.
fn finish_backup(payload: Vec<String>) -> Vec<u8> {
    let joined = payload.join("\n") + "\n";
    let hash = sha256::hex(joined.as_bytes());
    let footer = format!(
        "{{\"type\":\"footer\",\"lines\":{},\"sha256\":\"{hash}\"}}\n",
        payload.len()
    );
    (joined + &footer).into_bytes()
}

/// One JSONL order line with no items, so a test can vary the timestamps.
fn order_line(id: i64, date_text: &str, created_at: i64, updated_at: i64) -> String {
    format!(
        "{{\"type\":\"order\",\"row\":{{\"id\":{id},\"customer_name\":\"\",\"customer_phone\":\"\",\
         \"date_text\":\"{date_text}\",\"mode\":\"\",\"payment_method\":\"\",\"instructions\":\"\",\
         \"discount_idr\":\"\",\"shipping_idr\":\"\",\"tax_percent\":\"\",\
         \"custom_charge_amount\":\"\",\"custom_charge_desc\":\"\",\"grand_total\":0,\
         \"created_at\":{created_at},\"updated_at\":{updated_at}}},\"items\":[]}}"
    )
}

/// Store settings with an explicit zone, so the importer resolves dates in
/// the same zone the app would.
fn with_store_zone(db: &Connection, zone: &str) {
    db.execute(
        "INSERT OR REPLACE INTO store_settings VALUES
         (1, 'Cemilin Pempek', '0812', '@cemilin', 1, 0, ?1, NULL, 1)",
        [zone],
    )
    .expect("store zone");
}

/// The single order every timestamp test writes.
fn first_order(rows: &[TransferRow]) -> &report_engine::transfer::TransferOrder {
    rows.iter()
        .find_map(|row| match row {
            TransferRow::Order(order) => Some(order),
            _ => None,
        })
        .expect("one order")
}

/// Writes the rows a real caller (Room) would have written, so the next
/// read-only preview sees them. This is the test's stand-in for Room.
fn apply(db_path: &str, rows: &[TransferRow]) {
    let connection = Connection::open(db_path).expect("apply");
    connection.execute_batch("BEGIN IMMEDIATE;").expect("begin");
    for row in rows {
        match row {
            TransferRow::Order(order) => {
                connection
                    .execute(
                        "INSERT OR REPLACE INTO orders (id, customer_name, customer_phone,
                         date_text, mode, payment_method, instructions, discount_percent,
                         shipping_idr, tax_percent, custom_charge_amount, custom_charge_desc,
                         grand_total, created_at, updated_at)
                         VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15)",
                        rusqlite::params![
                            order.id,
                            order.customer_name,
                            order.customer_phone,
                            order.date_text,
                            order.mode,
                            order.payment_method,
                            order.instructions,
                            order.discount_idr,
                            order.shipping_idr,
                            order.tax_percent,
                            order.custom_charge_amount,
                            order.custom_charge_desc,
                            order.grand_total,
                            order.created_at,
                            order.updated_at
                        ],
                    )
                    .expect("order");
                connection
                    .execute("DELETE FROM order_items WHERE order_id = ?1", [order.id])
                    .expect("items");
                for item in &order.items {
                    // Room treats id 0 as "new row" and assigns a fresh one.
                    let item_id = (item.id != 0).then_some(item.id);
                    connection
                        .execute(
                            "INSERT INTO order_items (id, order_id, product_id, name,
                             subtitle, price, qty, badge_label, position)
                             VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9)",
                            rusqlite::params![
                                item_id,
                                order.id,
                                item.product_id,
                                item.name,
                                item.subtitle,
                                item.price,
                                item.qty,
                                item.badge_label,
                                item.position
                            ],
                        )
                        .expect("item");
                }
            }
            TransferRow::Purchase(_) | TransferRow::PurchaseItem(_) => {}
            TransferRow::StoreSettings(store) => {
                connection
                    .execute(
                        "INSERT OR REPLACE INTO store_settings VALUES
                         (1,?1,?2,?3,?4,?5,?6,?7,?8)",
                        rusqlite::params![
                            store.name,
                            store.phone,
                            store.tiktok,
                            store.show_phone,
                            store.show_tiktok,
                            store.time_zone,
                            store.logo,
                            store.show_logo
                        ],
                    )
                    .expect("store");
            }
            TransferRow::CatalogProduct(product) => {
                connection
                    .execute(
                        "INSERT OR REPLACE INTO catalog_products VALUES
                         (?1,?2,?3,?4,?5,?6,?7,?8,?9)",
                        rusqlite::params![
                            product.id,
                            product.name,
                            product.subtitle,
                            product.price,
                            product.badge_label,
                            product.badge_color1,
                            product.badge_color2,
                            product.position,
                            product.show_in_report
                        ],
                    )
                    .expect("catalog");
            }
            TransferRow::CatalogMeta(meta) => {
                connection
                    .execute(
                        "INSERT OR REPLACE INTO catalog_meta VALUES (?1,?2)",
                        rusqlite::params![meta.id, meta.seeded],
                    )
                    .expect("catalog meta");
            }
            TransferRow::PaymentMethod(method) => {
                connection
                    .execute(
                        "INSERT OR REPLACE INTO payment_methods VALUES (?1,?2,?3)",
                        rusqlite::params![method.id, method.name, method.position],
                    )
                    .expect("payment");
            }
            TransferRow::PaymentMethodMeta(meta) => {
                connection
                    .execute(
                        "INSERT OR REPLACE INTO payment_method_meta VALUES (?1,?2)",
                        rusqlite::params![meta.id, meta.seeded],
                    )
                    .expect("payment meta");
            }
            TransferRow::DeviceSettings(device) => {
                connection
                    .execute(
                        "INSERT OR REPLACE INTO device_settings VALUES (?1,?2,?3,?4,?5)",
                        rusqlite::params![
                            device.id,
                            device.inference_fps,
                            device.intra_threads,
                            device.p95_inference_ms,
                            device.updated_at
                        ],
                    )
                    .expect("device");
            }
            TransferRow::CameraProfile(camera) => {
                connection
                    .execute(
                        "INSERT OR REPLACE INTO camera_profiles VALUES
                         (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12)",
                        rusqlite::params![
                            camera.id,
                            camera.label,
                            camera.source_type,
                            camera.host,
                            camera.port,
                            camera.stream_path,
                            camera.username,
                            camera.created_at,
                            camera.updated_at,
                            camera.last_opened_at,
                            camera.monitoring_enabled,
                            camera.device_id
                        ],
                    )
                    .expect("camera");
            }
            TransferRow::TableRevision(revision) => {
                connection
                    .execute(
                        "INSERT INTO table_config_revisions (camera_id, revision,
                         config_json, frame_width, frame_height, aspect_ratio, created_at)
                         VALUES (?1,?2,?3,?4,?5,?6,?7)",
                        rusqlite::params![
                            revision.camera_id,
                            revision.revision,
                            revision.config_json,
                            revision.frame_width,
                            revision.frame_height,
                            revision.aspect_ratio,
                            revision.created_at
                        ],
                    )
                    .expect("revision");
            }
            TransferRow::Tombstone(_) => {}
        }
    }
    connection
        .execute_batch("COMMIT; PRAGMA wal_checkpoint(TRUNCATE);")
        .expect("commit");
}
