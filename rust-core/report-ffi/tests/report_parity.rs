//! Android-path versus iOS-path parity on one fixture.
//!
//! Android reaches `report-engine` through UniFFI records (`core-ffi`), iOS
//! through the C ABI plus JSON (`report-ffi`). Both build on the same crate, so
//! the parity that can actually break is the bridge: a mis-wired request field,
//! a record the JSON forgets, or an export whose options differ. These tests
//! seed the shared fixture in `testdata/parity/room19_parity.sql`, summarize it
//! through the engine and through the C ABI, and compare both with the same
//! goldens — the numbers the Kotlin `IosReportParityTest` asserts as well.

use std::ffi::{c_char, CStr, CString};
use std::path::{Path, PathBuf};

use report_engine as engine;
use report_ffi::{
    shop_yoo_export, shop_yoo_purchase_suggest, shop_yoo_purchase_summary, shop_yoo_report_free,
    shop_yoo_report_summarize, ShopYooExportRequest, ShopYooExportResult, ShopYooReportPeriod,
    SHOPYOO_FORMAT_CSV, SHOPYOO_FORMAT_JSONL, SHOPYOO_KIND_PERIOD, SHOPYOO_KIND_SNAPSHOT,
    SHOPYOO_OK, SHOPYOO_PRESET_RANGE,
};
use rusqlite::Connection;
use serde_json::{json, Value};

const ZONE: &str = "Asia/Makassar";
/// Whole of 2026-12-19 in WITA: `[1797609600000, 1797696000000)`.
const START: i64 = 1_797_609_600_000;
const END: i64 = 1_797_696_000_000;
const EPOCH_DAY: i64 = 20_806;
const NOW: i64 = 1_797_630_000_000;

/// Rows the shared fixture seeds; kept here so the file and the tests cannot
/// drift apart without a failure.
const FIXTURE_SQL: &str = include_str!("../../../testdata/parity/room19_parity.sql");

struct Fixture {
    root: PathBuf,
    db: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let root = std::env::temp_dir().join(format!("parity-{name}-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&root);
        std::fs::create_dir_all(&root).expect("work dir");
        let db = root.join("monitor.db");
        let connection = Connection::open(&db).expect("open fixture");
        connection.execute_batch(room_ddl()).expect("room schema");
        connection.execute_batch(FIXTURE_SQL).expect("seed fixture");
        fixture_check(&connection);
        drop(connection);
        Self { root, db }
    }

    fn db(&self) -> String {
        self.db.display().to_string()
    }

    fn out(&self, name: &str) -> PathBuf {
        self.root.join(name)
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.root);
    }
}

/// Guards the fixture itself: a silently edited seed would otherwise change
/// every golden below without pointing at the cause.
fn fixture_check(connection: &Connection) {
    let orders: i64 = connection
        .query_row("SELECT COUNT(*) FROM orders", [], |row| row.get(0))
        .expect("orders");
    let items: i64 = connection
        .query_row("SELECT COUNT(*) FROM order_items", [], |row| row.get(0))
        .expect("items");
    let purchases: i64 = connection
        .query_row("SELECT COUNT(*) FROM purchases", [], |row| row.get(0))
        .expect("purchases");
    assert_eq!((orders, items, purchases), (6, 8, 3), "fixture row counts");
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

fn bounds() -> engine::PeriodBounds {
    engine::PeriodBounds {
        start_millis: START,
        end_millis: END,
        zone_id: ZONE.to_string(),
    }
}

fn take_json(pointer: *mut c_char) -> Value {
    assert!(!pointer.is_null(), "a successful call fills the pointer");
    // SAFETY: the pointer came from `write_json` and is freed once below.
    let text = unsafe { CStr::from_ptr(pointer) }
        .to_string_lossy()
        .into_owned();
    unsafe { shop_yoo_report_free(pointer) };
    serde_json::from_str(&text).expect("valid JSON")
}

fn call_summarize(db: &str, hidden: &[&str]) -> Value {
    let db = CString::new(db).expect("db");
    let zone = CString::new(ZONE).expect("zone");
    let hidden = CString::new(serde_json::to_string(hidden).expect("hidden")).expect("hidden");
    let mut out = std::ptr::null_mut();
    let code = unsafe {
        shop_yoo_report_summarize(
            db.as_ptr(),
            START,
            END,
            zone.as_ptr(),
            hidden.as_ptr(),
            0,
            &mut out,
        )
    };
    assert_eq!(code, SHOPYOO_OK, "summarize status");
    take_json(out)
}

fn call_purchases(db: &str) -> Value {
    let db = CString::new(db).expect("db");
    let zone = CString::new(ZONE).expect("zone");
    let period = ShopYooReportPeriod {
        preset: SHOPYOO_PRESET_RANGE,
        has_start: 1,
        has_end: 1,
        start_epoch_day: EPOCH_DAY,
        end_epoch_day: EPOCH_DAY,
        now_millis: NOW,
        zone_id: zone.as_ptr(),
    };
    let mut out = std::ptr::null_mut();
    let code = unsafe { shop_yoo_purchase_summary(db.as_ptr(), &period, &mut out) };
    assert_eq!(code, SHOPYOO_OK, "purchase status");
    take_json(out)
}

fn call_suggest(db: &str, lookups: &str, supplier: &str) -> Value {
    let db = CString::new(db).expect("db");
    let lookups = CString::new(lookups).expect("lookups");
    let supplier = CString::new(supplier).expect("supplier");
    let mut out = std::ptr::null_mut();
    let code = unsafe {
        shop_yoo_purchase_suggest(db.as_ptr(), lookups.as_ptr(), supplier.as_ptr(), &mut out)
    };
    assert_eq!(code, SHOPYOO_OK, "suggest status");
    take_json(out)
}

/// Dates and names use explicit literals; a value read from the engine would
/// make the assertion self-fulfilling.
fn expected_report(hidden: bool) -> Value {
    let products = if hidden {
        json!({
            "totalQty": 7,
            "revenue": 39_000,
            "uniqueProducts": 2,
            "rows": [
                {"key": "id:pempek", "name": "Pempek bulat", "badgeLabel": "PB",
                 "qty": 6, "revenue": 35_000},
                {"key": "id:es-teh", "name": "Es teh", "badgeLabel": "ET",
                 "qty": 1, "revenue": 4_000},
            ],
            "productsTruncated": false,
        })
    } else {
        json!({
            "totalQty": 9,
            "revenue": 57_000,
            "uniqueProducts": 3,
            "rows": [
                {"key": "id:pempek", "name": "Pempek bulat", "badgeLabel": "PB",
                 "qty": 6, "revenue": 35_000},
                {"key": "id:sembunyi", "name": "Rahasia", "badgeLabel": "XX",
                 "qty": 2, "revenue": 18_000},
                {"key": "id:es-teh", "name": "Es teh", "badgeLabel": "ET",
                 "qty": 1, "revenue": 4_000},
            ],
            "productsTruncated": false,
        })
    };
    json!({
        "transactions": {
            "orderCount": 3,
            "revenue": 65_000,
            "average": 21_666,
            "daily": [{"date": "2026-12-19", "orderCount": 3, "revenue": 65_000}],
            "rows": [
                {"id": 3, "createdAt": 1_797_627_600_000_i64, "date": "2026-12-19",
                 "customerName": "Budi", "paymentMethod": "Tunai",
                 "grandTotal": 20_000, "itemCount": 3},
                {"id": 2, "createdAt": 1_797_616_800_000_i64, "date": "2026-12-19",
                 "customerName": "", "paymentMethod": "QRIS",
                 "grandTotal": 30_000, "itemCount": 3},
                {"id": 1, "createdAt": 1_797_613_200_000_i64, "date": "2026-12-19",
                 "customerName": "Ani", "paymentMethod": "Tunai",
                 "grandTotal": 15_000, "itemCount": 3},
            ],
            "rowsTruncated": false,
        },
        "products": products,
        "scannedOrders": 3,
    })
}

#[test]
fn the_ios_json_bridge_matches_the_android_engine_on_one_fixture() {
    let fixture = Fixture::new("report");
    let direct = engine::summarize_from_db_bounds(Path::new(&fixture.db()), &bounds(), &[])
        .expect("engine summary");
    // The Android bridge forwards Rust records one-to-one, so its numbers are
    // this struct's numbers.
    assert_eq!(u64::from(direct.transactions.order_count), 3);
    assert_eq!(direct.transactions.revenue, 65_000);
    assert_eq!(direct.transactions.average, 21_666);
    assert_eq!(direct.transactions.daily.len(), 1);
    assert_eq!(direct.transactions.daily[0].date, "2026-12-19");
    assert_eq!(direct.products.total_qty, 9);
    assert_eq!(direct.products.revenue, 57_000);
    assert_eq!(direct.products.unique_products, 3);
    assert_eq!(direct.scanned_orders, 3);

    let visible = call_summarize(&fixture.db(), &[]);
    assert_eq!(visible, expected_report(false), "iOS JSON, nothing hidden");

    let hidden = call_summarize(&fixture.db(), &["sembunyi"]);
    assert_eq!(hidden, expected_report(true), "iOS JSON, hidden product");
    // Hiding a product must not change the Transactions tab.
    assert_eq!(hidden["transactions"], visible["transactions"]);
}

#[test]
fn the_ios_purchase_bridge_matches_the_android_engine() {
    let fixture = Fixture::new("purchases");
    let period = engine::ReportPeriod {
        preset: engine::ReportPreset::Range,
        start_epoch_day: Some(EPOCH_DAY),
        end_epoch_day: Some(EPOCH_DAY),
        zone_id: ZONE.to_string(),
        now_millis: NOW,
    };
    let direct = engine::summarize_purchases_from_db(Path::new(&fixture.db()), &period)
        .expect("purchase summary");
    assert_eq!(direct.purchase_count, 2);
    assert_eq!(direct.total_spend, 80_000);
    assert_eq!(direct.total_paid, 50_000);
    assert_eq!(direct.outstanding, 33_000, "all-time unpaid balance");
    assert_eq!(direct.daily.len(), 1);
    assert_eq!(direct.daily[0].date, "2026-12-19");
    assert_eq!(direct.daily[0].purchase_count, 2);
    assert_eq!(direct.daily[0].spend, 80_000);

    let bridged = call_purchases(&fixture.db());
    assert_eq!(
        bridged,
        json!({
            "purchaseCount": 2,
            "totalSpend": 80_000,
            "totalPaid": 50_000,
            "outstanding": 33_000,
            "daily": [{"date": "2026-12-19", "purchaseCount": 2, "spend": 80_000}],
        })
    );
}

#[test]
fn the_ios_price_lookup_uses_the_same_supplier_rule() {
    let fixture = Fixture::new("prices");
    let lookups = [
        engine::PriceLookupRequest {
            product_id: "pempek".to_string(),
            unit: "kg".to_string(),
        },
        engine::PriceLookupRequest {
            product_id: "pempek".to_string(),
            unit: "pcs".to_string(),
        },
        engine::PriceLookupRequest {
            product_id: "tidak-ada".to_string(),
            unit: "kg".to_string(),
        },
    ];
    let direct =
        engine::suggest_purchase_prices_from_db(Path::new(&fixture.db()), &lookups, "toko a")
            .expect("suggestions");
    assert_eq!(direct[0].as_ref().expect("kg").price_idr, 25_000);
    assert_eq!(
        direct[0].as_ref().expect("kg").match_kind,
        engine::PriceSuggestionMatch::SameSupplier
    );
    assert_eq!(
        direct[1].as_ref().expect("pcs").match_kind,
        engine::PriceSuggestionMatch::OtherSupplier
    );
    assert_eq!(direct[1].as_ref().expect("pcs").price_idr, 15_000);
    assert!(direct[2].is_none());

    let bridged = call_suggest(
        &fixture.db(),
        "[{\"productId\":\"pempek\",\"unit\":\"kg\"},\
          {\"productId\":\"pempek\",\"unit\":\"pcs\"},\
          {\"productId\":\"tidak-ada\",\"unit\":\"kg\"}]",
        "toko a",
    );
    assert_eq!(
        bridged,
        json!([
            {"priceIdr": 25_000, "supplierName": "Toko A",
             "purchasedAt": 1_797_613_200_000_i64, "matchKind": "sameSupplier"},
            {"priceIdr": 15_000, "supplierName": "Toko B",
             "purchasedAt": 1_797_627_600_000_i64, "matchKind": "otherSupplier"},
            null,
        ])
    );
}

fn export_via_abi(
    fixture: &Fixture,
    name: &str,
    configure: impl FnOnce(&mut ShopYooExportRequest),
) -> (PathBuf, ShopYooExportResult) {
    let out = fixture.out(name);
    let db = CString::new(fixture.db()).expect("db");
    let out_c = CString::new(out.display().to_string()).expect("out");
    let device = CString::new("parity-device").expect("device");
    let version = CString::new("0.0.0-parity").expect("version");
    let zone = CString::new(ZONE).expect("zone");
    let mut request = ShopYooExportRequest {
        db_path: db.as_ptr(),
        out_path: out_c.as_ptr(),
        device_id: device.as_ptr(),
        app_version: version.as_ptr(),
        zone_id: zone.as_ptr(),
        now_millis: NOW,
        since_millis: 0,
        start_epoch_day: EPOCH_DAY,
        end_epoch_day: EPOCH_DAY,
        kind: SHOPYOO_KIND_PERIOD,
        preset: SHOPYOO_PRESET_RANGE,
        format: SHOPYOO_FORMAT_JSONL,
        has_start: 1,
        has_end: 1,
        include_logo: 0,
        include_device_settings: 0,
        include_camera_config: 0,
    };
    configure(&mut request);
    let mut result = ShopYooExportResult::default();
    let code = unsafe { shop_yoo_export(&request, &mut result) };
    assert_eq!(code, SHOPYOO_OK, "export status");
    (out, result)
}

fn export_via_engine(fixture: &Fixture, name: &str, jsonl: bool) -> PathBuf {
    let out = fixture.out(name);
    let period = engine::ReportPeriod {
        preset: engine::ReportPreset::Range,
        start_epoch_day: Some(EPOCH_DAY),
        end_epoch_day: Some(EPOCH_DAY),
        zone_id: ZONE.to_string(),
        now_millis: NOW,
    };
    let options = engine::ExportOptions {
        db_path: fixture.db(),
        period,
        hidden_product_ids: Vec::new(),
        jsonl,
        include_logo: false,
        include_device_settings: false,
        include_camera_config: false,
        app_version: "0.0.0-parity".to_string(),
        now_millis: NOW,
        device_id: "parity-device".to_string(),
    };
    let file = std::fs::File::create(&out).expect("create");
    let mut writer = std::io::BufWriter::new(file);
    engine::export_data(&options, &mut writer, &engine::CancelToken::new()).expect("export");
    std::io::Write::flush(&mut writer).expect("flush");
    out
}

/// The C ABI re-packs request fields into engine options; a swapped field (say
/// `format`) would still succeed and only show up as different bytes.
#[test]
fn the_ios_export_writes_the_same_bytes_as_the_android_path() {
    let fixture = Fixture::new("export-jsonl");
    let (abi, result) = export_via_abi(&fixture, "ios.jsonl", |_| {});
    let engine_path = export_via_engine(&fixture, "android.jsonl", true);
    let abi_bytes = std::fs::read(&abi).expect("abi export");
    let engine_bytes = std::fs::read(&engine_path).expect("engine export");
    assert_eq!(abi_bytes, engine_bytes, "JSONL bytes must match");
    assert_eq!(result.orders, 3, "only the window travels");
    assert_eq!(result.bytes, abi_bytes.len() as u64);

    let (abi_csv, csv_result) = export_via_abi(&fixture, "ios.csv", |request| {
        request.format = SHOPYOO_FORMAT_CSV;
    });
    let engine_csv = export_via_engine(&fixture, "android.csv", false);
    assert_eq!(
        std::fs::read(&abi_csv).expect("abi csv"),
        std::fs::read(&engine_csv).expect("engine csv"),
        "CSV bytes must match"
    );
    assert_eq!(csv_result.orders, 3);
    let text = std::fs::read_to_string(&abi_csv).expect("csv text");
    assert!(text.starts_with('\u{feff}'), "spreadsheet BOM is kept");
}

/// A full snapshot feeds the "kirim ke HP lain" path: what one phone exports
/// must be what the other phone imports, without a period window. The C ABI
/// and the engine path are compared byte for byte, then the file is opened by
/// an import session exactly like the receiver does.
#[test]
fn a_snapshot_export_survives_the_ios_import_bridge() {
    let fixture = Fixture::new("snapshot");
    let (path, result) = export_via_abi(&fixture, "snapshot.jsonl", |request| {
        request.kind = SHOPYOO_KIND_SNAPSHOT;
        request.preset = 0;
        request.has_start = 0;
        request.has_end = 0;
        request.since_millis = 0;
        request.format = SHOPYOO_FORMAT_CSV;
    });
    assert_eq!(result.orders, 6, "a snapshot carries every order");
    let abi_bytes = std::fs::read(&path).expect("snapshot");
    assert!(
        abi_bytes.starts_with(b"{\"type\":\"meta\""),
        "snapshot stays JSONL"
    );

    let engine_out = fixture.out("snapshot-engine.jsonl");
    let file = std::fs::File::create(&engine_out).expect("create");
    let mut writer = std::io::BufWriter::new(file);
    engine::export_changes(
        &engine::ChangeExportOptions {
            db_path: fixture.db(),
            device_id: "parity-device".to_string(),
            since_millis: 0,
            app_version: "0.0.0-parity".to_string(),
            now_millis: NOW,
            include_logo: false,
            include_camera_config: false,
        },
        &mut writer,
        &engine::CancelToken::new(),
    )
    .expect("engine snapshot");
    std::io::Write::flush(&mut writer).expect("flush");
    assert_eq!(
        abi_bytes,
        std::fs::read(&engine_out).expect("engine snapshot"),
        "snapshot bytes must match"
    );

    let empty = Fixture::new("snapshot-target");
    let mut session = engine::ImportSession::open_file(&path).expect("open import");
    let preview = session
        .preview(&empty.db(), engine::ConflictPolicy::UpdateIfNewer)
        .expect("preview");
    assert_eq!(preview.orders, 6, "every snapshot order is a candidate");
    assert_eq!(preview.items, 8, "order lines travel with the orders");
    assert_eq!(preview.purchases, 3, "purchases travel too");
}
