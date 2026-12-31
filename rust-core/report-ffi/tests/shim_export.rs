//! The plain C ABI the Kotlin/Native sender calls.
//!
//! These tests drive `shop_yoo_export` exactly like cinterop will: UTF-8
//! paths, one request struct, one result struct. They are the only place the
//! Kotlin/Native side can be proven without a simulator, because the whole
//! point of the shim is that no `RustBuffer` decoding is involved.

use std::ffi::CString;
use std::path::PathBuf;

use report_ffi::{
    shop_yoo_export, ShopYooExportRequest, ShopYooExportResult, SHOPYOO_DB_UNAVAILABLE,
    SHOPYOO_KIND_PERIOD, SHOPYOO_KIND_SNAPSHOT, SHOPYOO_OK, SHOPYOO_PRESET_RANGE,
    SHOPYOO_PRESET_TODAY,
};
use rusqlite::Connection;
use serde_json::Value;

const NOW: i64 = 1_797_600_000_000;

struct Fixture {
    path: PathBuf,
    out: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let base =
            std::env::temp_dir().join(format!("shim-export-{name}-{}.sqlite", std::process::id()));
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", base.display()));
        }
        let fixture = Self {
            path: base.clone(),
            out: base.with_extension("jsonl"),
        };
        let connection = Connection::open(&fixture.path).expect("open fixture");
        connection.execute_batch(room_ddl()).expect("room schema");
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
                     1_797_600_000_000, 'android-a');",
            )
            .expect("seed order");
        fixture
    }

    fn path(&self) -> String {
        self.path.display().to_string()
    }

    fn export(
        &self,
        request: impl FnOnce(&mut ShopYooExportRequest),
    ) -> (i32, ShopYooExportResult) {
        let db = CString::new(self.path()).expect("db path");
        let out_path = CString::new(self.out.display().to_string()).expect("out path");
        let device = CString::new("ios-phone").expect("device");
        let version = CString::new("0.2.71").expect("version");
        let zone = CString::new("Asia/Makassar").expect("zone");
        let mut built = ShopYooExportRequest {
            db_path: db.as_ptr(),
            out_path: out_path.as_ptr(),
            device_id: device.as_ptr(),
            app_version: version.as_ptr(),
            zone_id: zone.as_ptr(),
            now_millis: NOW,
            since_millis: 0,
            start_epoch_day: 0,
            end_epoch_day: 0,
            kind: SHOPYOO_KIND_SNAPSHOT,
            preset: 0,
            has_start: 0,
            has_end: 0,
            include_logo: 0,
            include_device_settings: 0,
            include_camera_config: 0,
        };
        request(&mut built);
        let mut result = ShopYooExportResult::default();
        let code = unsafe { shop_yoo_export(&built, &mut result) };
        (code, result)
    }

    fn lines(&self) -> Vec<Value> {
        String::from_utf8(std::fs::read(&self.out).expect("read export"))
            .expect("utf8")
            .lines()
            .map(|line| serde_json::from_str(line).expect("json line"))
            .collect()
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = std::fs::remove_file(&self.path);
        let _ = std::fs::remove_file(&self.out);
    }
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

#[test]
fn a_snapshot_writes_a_meta_line_an_order_and_a_footer() {
    let fixture = Fixture::new("snapshot");
    let (code, result) = fixture.export(|_| {});
    assert_eq!(code, SHOPYOO_OK);
    assert_eq!(result.code, SHOPYOO_OK);
    assert!(result.bytes > 0, "bytes must be reported to the sender");
    assert_eq!(result.orders, 1);

    let lines = fixture.lines();
    assert_eq!(lines[0]["type"], "meta");
    assert_eq!(lines[0]["device_id"], "ios-phone");
    assert_eq!(lines[1]["type"], "store");
    assert!(lines.iter().any(|line| line["type"] == "order"));
    assert_eq!(lines.last().unwrap()["type"], "footer");
    assert_eq!(result.lines as usize, lines.len());

    let hex: Vec<u8> = result
        .sha256
        .iter()
        .map(|byte| *byte as u8)
        .take_while(|byte| *byte != 0)
        .collect();
    let sha = std::str::from_utf8(&hex).expect("hex");
    assert_eq!(sha.len(), 64, "the footer hash travels back to Kotlin");
    assert_eq!(lines.last().unwrap()["sha256"], sha);
}

#[test]
fn a_period_export_still_honours_the_report_range_cap() {
    let fixture = Fixture::new("period-cap");
    let (code, result) = fixture.export(|request| {
        request.kind = SHOPYOO_KIND_PERIOD;
        request.preset = SHOPYOO_PRESET_RANGE;
        request.has_start = 1;
        request.has_end = 1;
        request.start_epoch_day = 0;
        request.end_epoch_day = 20_000;
    });
    assert_eq!(code, report_ffi::SHOPYOO_RANGE_TOO_LONG);
    assert_eq!(result.code, report_ffi::SHOPYOO_RANGE_TOO_LONG);
}

#[test]
fn a_period_export_writes_only_its_window() {
    let fixture = Fixture::new("period-window");
    let connection = Connection::open(fixture.path()).expect("open");
    connection
        .execute_batch(
            "INSERT INTO orders (uid, customer_name, customer_phone, date_text,
                 mode, payment_method, instructions, discount_percent, shipping_idr,
                 tax_percent, custom_charge_amount, custom_charge_desc, grand_total,
                 created_at, updated_at, updated_by)
                 VALUES ('uid-old', 'Lama', '', '01/01/2020', 'Dine-in', 'Tunai', '',
                 '0', '0', '0', '0', '', 9000, 1_577_836_800_000,
                 1_577_836_800_000, 'android-a');",
        )
        .expect("seed old order");
    // "Hari ini" around the seeded clock; the 2020 order must stay out.
    let (code, result) = fixture.export(|request| {
        request.kind = SHOPYOO_KIND_PERIOD;
        request.preset = SHOPYOO_PRESET_TODAY;
    });
    assert_eq!(code, SHOPYOO_OK);
    assert_eq!(result.orders, 1);
    let order_uids = fixture
        .lines()
        .iter()
        .filter(|line| line["type"] == "order")
        .map(|line| line["row"]["uid"].as_str().unwrap_or_default().to_string())
        .collect::<Vec<_>>();
    assert_eq!(order_uids, vec!["uid-1".to_string()]);
}

#[test]
fn a_missing_database_reports_the_database_code_instead_of_panicking() {
    let fixture = Fixture::new("missing");
    let (code, result) = fixture.export(|request| {
        request.db_path = std::ptr::null();
    });
    assert_eq!(code, SHOPYOO_DB_UNAVAILABLE);
    assert_eq!(result.code, SHOPYOO_DB_UNAVAILABLE);

    let missing = CString::new("/nonexistent/shop-yoo/none.db").expect("path");
    let (code, _) = fixture.export(|request| {
        request.db_path = missing.as_ptr();
    });
    assert_eq!(code, SHOPYOO_DB_UNAVAILABLE);
}

#[test]
fn an_unwritable_output_reports_output_unavailable() {
    let fixture = Fixture::new("unwritable");
    let bad = CString::new("/nonexistent/shop-yoo/out.jsonl").expect("path");
    let (code, _) = fixture.export(|request| {
        request.out_path = bad.as_ptr();
    });
    assert_eq!(code, report_ffi::SHOPYOO_OUTPUT_UNAVAILABLE);
}
