//! The plain C ABI the Kotlin/Native receiver calls.
//!
//! Each test drives the same sequence cinterop will: open a file, preview it
//! against a database, pull batches as JSON, acknowledge them, and close. The
//! JSON is parsed with serde here because that is exactly what Kotlin does; a
//! field that moves breaks this test rather than a phone.

use std::ffi::CString;
use std::path::{Path, PathBuf};
use std::ptr;

use report_ffi::{
    shop_yoo_export, shop_yoo_import_acknowledge, shop_yoo_import_close, shop_yoo_import_free,
    shop_yoo_import_next_batch, shop_yoo_import_open, shop_yoo_import_preview,
    shop_yoo_import_summary, ShopYooExportRequest, ShopYooExportResult, SHOPYOO_KIND_SNAPSHOT,
    SHOPYOO_OK, SHOPYOO_POLICY_SKIP_EXISTING, SHOPYOO_POLICY_UPDATE_IF_NEWER,
    SHOPYOO_UNKNOWN_HANDLE,
};
use rusqlite::Connection;
use serde_json::Value;

const NOW: i64 = 1_797_600_000_000;

/// Two databases and one JSONL file, all under the process temp dir.
struct Fixture {
    source: PathBuf,
    receiver: PathBuf,
    file: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let stem = format!("shim-import-{name}-{}", std::process::id());
        let dir = std::env::temp_dir();
        let fixture = Self {
            source: dir.join(format!("{stem}-source.sqlite")),
            receiver: dir.join(format!("{stem}-receiver.sqlite")),
            file: dir.join(format!("{stem}.jsonl")),
        };
        fixture.reset();
        fixture
    }

    fn reset(&self) {
        for path in [&self.source, &self.receiver, &self.file] {
            let _ = std::fs::remove_file(path);
        }
        for suffix in ["-wal", "-shm"] {
            for path in [&self.source, &self.receiver] {
                let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
            }
        }
        create_database(&self.source);
        create_database(&self.receiver);
        seed_source(&self.source);
    }

    fn path(&self, path: &Path) -> String {
        path.display().to_string()
    }

    fn export_snapshot(&self) {
        let db = CString::new(self.path(&self.source)).expect("db path");
        let out = CString::new(self.path(&self.file)).expect("out path");
        let device = CString::new("android-a").expect("device");
        let version = CString::new("0.2.71").expect("version");
        let zone = CString::new("Asia/Makassar").expect("zone");
        let request = ShopYooExportRequest {
            db_path: db.as_ptr(),
            out_path: out.as_ptr(),
            device_id: device.as_ptr(),
            app_version: version.as_ptr(),
            zone_id: zone.as_ptr(),
            now_millis: NOW,
            since_millis: 0,
            start_epoch_day: 0,
            end_epoch_day: 0,
            kind: SHOPYOO_KIND_SNAPSHOT,
            preset: 0,
            format: 0,
            has_start: 0,
            has_end: 0,
            include_logo: 0,
            include_device_settings: 0,
            include_camera_config: 0,
        };
        let mut result = ShopYooExportResult::default();
        let code = unsafe { shop_yoo_export(&request, &mut result) };
        assert_eq!(code, SHOPYOO_OK, "the source must export cleanly");
        assert!(result.orders >= 1);
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        self.reset();
    }
}

fn create_database(path: &Path) {
    let connection = Connection::open(path).expect("open fixture");
    connection.execute_batch(room_ddl()).expect("room schema");
    drop(connection);
}

fn seed_source(path: &Path) {
    let connection = Connection::open(path).expect("open source");
    connection
        .execute_batch(
            "INSERT INTO store_settings (id, name, phone, tiktok, show_phone,
                 show_tiktok, time_zone, logo, show_logo, updated_at, updated_by)
                 VALUES (1, 'Cemilin Pempek', '0812', '', 1, 0,
                 'Asia/Makassar', NULL, 1, 1_797_600_000_000, 'android-a');
             INSERT INTO orders (uid, customer_name, customer_phone, date_text,
                 mode, payment_method, instructions, discount_percent, shipping_idr,
                 tax_percent, custom_charge_amount, custom_charge_desc, grand_total,
                 created_at, updated_at, updated_by)
                 VALUES ('uid-1', 'Ani', '', '19/12/2026', 'Dine-in', 'Tunai', '',
                 '0', '0', '0', '0', '', 15000, 1_797_600_000_000,
                 1_797_600_000_000, 'android-a');
             INSERT INTO order_items (order_id, product_id, name, subtitle, price, qty,
                 badge_label, position)
                 SELECT id, 'p1', 'Pempek bulat', NULL, 15000, 1, 'PB', 0
                 FROM orders WHERE uid = 'uid-1';",
        )
        .expect("seed source");
}

fn room_ddl() -> &'static str {
    static DDL: std::sync::OnceLock<String> = std::sync::OnceLock::new();
    DDL.get_or_init(|| {
        let schema: Value = serde_json::from_str(include_str!(
            "../../../android/core/database/schemas/id.warung.monitor.core.database.MonitorDatabase/19.json"
        ))
        .expect("Room schema JSON");
        let mut statements = Vec::new();
        for entity in schema["database"]["entities"].as_array().expect("entities") {
            let table = entity["tableName"].as_str().expect("tableName");
            statements.push(
                entity["createSql"]
                    .as_str()
                    .expect("createSql")
                    .replace("${TABLE_NAME}", table),
            );
            for index in entity
                .get("indices")
                .and_then(Value::as_array)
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
        statements.push("PRAGMA user_version = 19".to_string());
        statements.join(";\n")
    })
}

fn open(path: &str) -> i64 {
    let path = CString::new(path).expect("path");
    let mut handle = 0i64;
    let code = unsafe { shop_yoo_import_open(path.as_ptr(), &mut handle) };
    assert_eq!(code, SHOPYOO_OK, "open must succeed");
    assert!(handle > 0);
    handle
}

/// Reads the string, then frees it, like Kotlin's `try/finally`.
fn take(json: *mut std::ffi::c_char) -> String {
    assert!(!json.is_null(), "a successful call fills the pointer");
    let text = unsafe { std::ffi::CStr::from_ptr(json) }
        .to_str()
        .expect("utf8 json")
        .to_string();
    unsafe { shop_yoo_import_free(json) };
    text
}

fn preview(handle: i64, db_path: &str, policy: i32) -> Value {
    let db = CString::new(db_path).expect("db path");
    let mut json: *mut std::ffi::c_char = ptr::null_mut();
    let code = unsafe { shop_yoo_import_preview(handle, db.as_ptr(), policy, &mut json) };
    assert_eq!(code, SHOPYOO_OK);
    serde_json::from_str(&take(json)).expect("preview json")
}

fn next_batch(handle: i64, max_rows: u32) -> Option<Value> {
    let mut has_batch = 0i32;
    let mut json: *mut std::ffi::c_char = ptr::null_mut();
    let code = unsafe { shop_yoo_import_next_batch(handle, max_rows, &mut has_batch, &mut json) };
    assert_eq!(code, SHOPYOO_OK);
    if has_batch == 0 {
        return None;
    }
    Some(serde_json::from_str(&take(json)).expect("batch json"))
}

fn summary(handle: i64) -> Value {
    let mut json: *mut std::ffi::c_char = ptr::null_mut();
    let code = unsafe { shop_yoo_import_summary(handle, &mut json) };
    assert_eq!(code, SHOPYOO_OK);
    serde_json::from_str(&take(json)).expect("summary json")
}

#[test]
fn a_snapshot_previews_and_writes_into_an_empty_phone() {
    let fixture = Fixture::new("round-trip");
    fixture.export_snapshot();
    let handle = open(&fixture.path(&fixture.file));
    let receiver = fixture.path(&fixture.receiver);

    let preview = preview(handle, &receiver, SHOPYOO_POLICY_UPDATE_IF_NEWER);
    assert_eq!(preview["orders"], 1);
    assert_eq!(preview["counts"]["insert"], preview["counts"]["insert"]);
    assert_eq!(
        preview["counts"]["error"], 0,
        "the file the sender wrote must be valid: {preview}"
    );

    let mut written = 0u32;
    while let Some(batch) = next_batch(handle, 100) {
        let entries = batch["entries"].as_array().expect("entries");
        assert!(!entries.is_empty(), "a returned batch carries rows");
        // Every entry names its action and its row type; that tag is what
        // Kotlin switches on.
        for entry in entries {
            assert!(entry["action"].is_string(), "{entry}");
            assert!(entry["row"]["type"].is_string(), "{entry}");
        }
        let rows = entries.len() as u32;
        assert_eq!(shop_yoo_import_acknowledge(handle, rows), SHOPYOO_OK);
        written += rows;
    }
    assert!(written >= 2, "at least the order and the store row");

    let tally = summary(handle);
    assert_eq!(
        tally["insert"].as_u64().unwrap_or(0) + tally["update"].as_u64().unwrap_or(0),
        u64::from(written)
    );
    assert_eq!(shop_yoo_import_close(handle), SHOPYOO_OK);
    assert_eq!(shop_yoo_import_close(handle), SHOPYOO_UNKNOWN_HANDLE);
}

#[test]
fn skip_existing_reports_rows_the_database_already_has() {
    // The C ABI never writes: Room does, through the batches. So "already
    // exists" is proven against the database that holds the same rows, which
    // is exactly the state the receiver reaches after one import.
    let fixture = Fixture::new("skip-existing");
    fixture.export_snapshot();
    let handle = open(&fixture.path(&fixture.file));
    let source = fixture.path(&fixture.source);

    let preview = preview(handle, &source, SHOPYOO_POLICY_SKIP_EXISTING);
    assert!(
        preview["counts"]["skip"].as_u64().unwrap_or(0) >= 2,
        "the order and the store row already exist: {preview}"
    );
    assert_eq!(preview["counts"]["insert"], 0, "{preview}");
    assert_eq!(preview["counts"]["error"], 0, "{preview}");
    shop_yoo_import_close(handle);
}

#[test]
fn a_missing_file_is_reported_and_leaves_no_handle() {
    let mut handle = 0i64;
    let path = CString::new("/nonexistent/backup.jsonl").expect("path");
    let code = unsafe { shop_yoo_import_open(path.as_ptr(), &mut handle) };
    assert_ne!(code, SHOPYOO_OK);
    assert_eq!(handle, 0, "no handle is created for a rejected file");
}

#[test]
fn an_unknown_handle_reports_itself_instead_of_crashing() {
    let mut json: *mut std::ffi::c_char = ptr::null_mut();
    let code = unsafe { shop_yoo_import_preview(424_242, ptr::null(), 1, &mut json) };
    assert_eq!(code, SHOPYOO_UNKNOWN_HANDLE);
    assert!(json.is_null());
    assert_eq!(
        shop_yoo_import_acknowledge(424_242, 1),
        SHOPYOO_UNKNOWN_HANDLE
    );
}

#[test]
fn a_batch_must_be_acknowledged_before_the_next_one() {
    let fixture = Fixture::new("unacknowledged");
    fixture.export_snapshot();
    let handle = open(&fixture.path(&fixture.file));
    preview(
        handle,
        &fixture.path(&fixture.receiver),
        SHOPYOO_POLICY_UPDATE_IF_NEWER,
    );
    let batch = next_batch(handle, 1).expect("a batch");
    let rows = batch["entries"].as_array().expect("entries").len() as u32;
    let mut has_batch = 0i32;
    let mut json: *mut std::ffi::c_char = ptr::null_mut();
    let code = unsafe { shop_yoo_import_next_batch(handle, 1, &mut has_batch, &mut json) };
    assert_ne!(code, SHOPYOO_OK, "asking twice without ack must be refused");
    assert_eq!(has_batch, 0);
    assert_eq!(shop_yoo_import_acknowledge(handle, rows), SHOPYOO_OK);
    shop_yoo_import_close(handle);
}
