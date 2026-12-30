//! Transfer v3 tests for supplier purchases, catalog defaults and LWW sync.

use std::path::PathBuf;

use report_engine::transfer::{
    export_changes, export_data, preview_export, sha256_hex, ChangeExportOptions, ConflictPolicy,
    ConflictWinner, ExportOptions, ImportSession, TransferAction, TransferPurchase,
    TransferPurchaseItem, TransferRow,
};
use report_engine::{CancelToken, ReportPeriod, ReportPreset};
use rusqlite::Connection;
use serde_json::json;

const NOW: i64 = 1_796_816_000_000;
const CREATED: i64 = 1_797_681_600_000;

struct Fixture {
    path: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let path = std::env::temp_dir().join(format!(
            "transfer-purchase-test-{name}-{}.sqlite",
            std::process::id()
        ));
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
        let fixture = Self { path };
        fixture.create();
        fixture
    }

    fn path(&self) -> String {
        self.path.display().to_string()
    }

    fn connect(&self) -> Connection {
        Connection::open(&self.path).expect("open fixture")
    }

    fn create(&self) {
        let connection = self.connect();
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
                     uid TEXT NOT NULL DEFAULT '',
                     customer_name TEXT NOT NULL, customer_phone TEXT NOT NULL,
                     date_text TEXT NOT NULL, mode TEXT NOT NULL,
                     payment_method TEXT NOT NULL, instructions TEXT NOT NULL,
                     discount_percent TEXT NOT NULL, shipping_idr TEXT NOT NULL,
                     tax_percent TEXT NOT NULL, custom_charge_amount TEXT NOT NULL,
                     custom_charge_desc TEXT NOT NULL, grand_total INTEGER NOT NULL,
                     created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                     updated_by TEXT NOT NULL DEFAULT '');
                 CREATE UNIQUE INDEX index_orders_uid ON orders (uid);
                 CREATE INDEX index_orders_created_at_id ON orders (created_at, id);
                 CREATE TABLE order_items (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     order_id INTEGER NOT NULL, product_id TEXT NOT NULL,
                     name TEXT NOT NULL, subtitle TEXT, price INTEGER NOT NULL,
                     qty INTEGER NOT NULL, badge_label TEXT NOT NULL,
                     position INTEGER NOT NULL,
                     FOREIGN KEY(order_id) REFERENCES orders(id) ON DELETE CASCADE);
                 CREATE INDEX index_order_items_order_id ON order_items (order_id);
                 CREATE TABLE purchases (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     uid TEXT NOT NULL DEFAULT '',
                     supplier_name TEXT NOT NULL, supplier_key TEXT NOT NULL,
                     purchased_at INTEGER NOT NULL, items_total INTEGER NOT NULL,
                     shipping_idr INTEGER NOT NULL, discount_idr INTEGER NOT NULL,
                     total_idr INTEGER NOT NULL, paid_idr INTEGER NOT NULL,
                     note TEXT NOT NULL, created_at INTEGER NOT NULL,
                     updated_at INTEGER NOT NULL, updated_by TEXT NOT NULL DEFAULT '');
                 CREATE UNIQUE INDEX index_purchases_uid ON purchases (uid);
                 CREATE INDEX index_purchases_purchased_at_id
                     ON purchases (purchased_at, id);
                 CREATE TABLE purchase_items (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     purchase_id INTEGER NOT NULL, product_id TEXT NOT NULL,
                     name TEXT NOT NULL, unit TEXT NOT NULL, qty_milli INTEGER NOT NULL,
                     unit_price INTEGER NOT NULL, subtotal INTEGER NOT NULL,
                     position INTEGER NOT NULL,
                     FOREIGN KEY(purchase_id) REFERENCES purchases(id) ON DELETE CASCADE);
                 CREATE INDEX index_purchase_items_purchase_id
                     ON purchase_items (purchase_id);
                 CREATE INDEX index_purchase_items_product_unit
                     ON purchase_items (product_id, unit);
                 CREATE TABLE store_settings (
                     id INTEGER PRIMARY KEY NOT NULL, name TEXT NOT NULL,
                     phone TEXT NOT NULL, tiktok TEXT NOT NULL,
                     show_phone INTEGER NOT NULL, show_tiktok INTEGER NOT NULL,
                     time_zone TEXT NOT NULL, logo BLOB,
                     show_logo INTEGER NOT NULL,
                     updated_at INTEGER NOT NULL DEFAULT 0,
                     updated_by TEXT NOT NULL DEFAULT '');
                 CREATE TABLE catalog_products (
                     id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL,
                     subtitle TEXT, price INTEGER NOT NULL,
                     badge_label TEXT NOT NULL, badge_color1 INTEGER NOT NULL,
                     badge_color2 INTEGER NOT NULL, position INTEGER NOT NULL,
                     show_in_report INTEGER NOT NULL,
                     visible_in_order INTEGER NOT NULL DEFAULT 1,
                     purchase_unit TEXT NOT NULL DEFAULT 'pcs',
                     updated_at INTEGER NOT NULL DEFAULT 0,
                     updated_by TEXT NOT NULL DEFAULT '');
                 CREATE TABLE catalog_meta (
                     id INTEGER PRIMARY KEY NOT NULL, seeded INTEGER NOT NULL);
                 CREATE TABLE payment_methods (
                     id TEXT PRIMARY KEY NOT NULL, name TEXT NOT NULL,
                     position INTEGER NOT NULL,
                     updated_at INTEGER NOT NULL DEFAULT 0,
                     updated_by TEXT NOT NULL DEFAULT '');
                 CREATE TABLE payment_method_meta (
                     id INTEGER PRIMARY KEY NOT NULL, seeded INTEGER NOT NULL);
                 CREATE TABLE table_config_revisions (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     camera_id TEXT NOT NULL, revision INTEGER NOT NULL,
                     config_json TEXT NOT NULL, frame_width INTEGER NOT NULL,
                     frame_height INTEGER NOT NULL, aspect_ratio TEXT NOT NULL,
                     created_at INTEGER NOT NULL);
                 CREATE TABLE sync_tombstones (
                     table_name TEXT NOT NULL, row_key TEXT NOT NULL,
                     deleted_at INTEGER NOT NULL,
                     device_id TEXT NOT NULL DEFAULT '',
                     PRIMARY KEY(table_name, row_key));
                 CREATE TABLE sync_checkpoints (
                     device_id TEXT NOT NULL, last_seq INTEGER NOT NULL,
                     last_synced_at INTEGER NOT NULL, last_pulled_at INTEGER NOT NULL,
                     last_uploaded_at INTEGER NOT NULL, PRIMARY KEY(device_id));
                 CREATE TABLE sync_conflicts (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     table_name TEXT NOT NULL, row_key TEXT NOT NULL,
                     local_updated_at INTEGER NOT NULL,
                     remote_updated_at INTEGER NOT NULL,
                     remote_device_id TEXT NOT NULL, winner TEXT NOT NULL,
                     detected_at INTEGER NOT NULL);
                 PRAGMA user_version = 19;",
            )
            .expect("v19 schema");
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", self.path.display()));
        }
    }
}

fn period() -> ReportPeriod {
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

fn export_options(db_path: &str) -> ExportOptions {
    ExportOptions {
        db_path: db_path.to_string(),
        period: period(),
        hidden_product_ids: Vec::new(),
        jsonl: true,
        include_logo: false,
        include_device_settings: false,
        include_camera_config: false,
        app_version: "test".to_string(),
        now_millis: NOW,
        device_id: "android-a".to_string(),
    }
}

fn export(db_path: &str) -> Vec<u8> {
    let mut out = Vec::new();
    export_data(&export_options(db_path), &mut out, &CancelToken::new()).expect("export");
    out
}

fn export_changes_bytes(
    db_path: &str,
    device_id: &str,
    since_millis: i64,
) -> (Vec<u8>, report_engine::transfer::ExportSummary) {
    let mut out = Vec::new();
    let summary = export_changes(
        &ChangeExportOptions {
            db_path: db_path.to_string(),
            device_id: device_id.to_string(),
            since_millis,
            app_version: "test".to_string(),
            now_millis: NOW,
            include_logo: false,
            include_camera_config: false,
        },
        &mut out,
        &CancelToken::new(),
    )
    .expect("export_changes");
    (out, summary)
}

fn meta(version: u32, scope: &[&str]) -> String {
    json!({
        "type": "meta",
        "format": "shop-yoo-data",
        "version": version,
        "db_schema": if version >= 3 { 19 } else { 18 },
        "app_version": "test",
        "exported_at": "2026-12-19T12:00:00Z",
        "device_id": "android-a",
        "scope": scope,
    })
    .to_string()
}

fn purchase_line(purchase: &TransferPurchase) -> String {
    json!({
        "type": "purchase",
        "row": {
            "id": purchase.id,
            "uid": purchase.uid,
            "supplier_name": purchase.supplier_name,
            "purchased_at": purchase.purchased_at,
            "items_total": purchase.items_total,
            "shipping_idr": purchase.shipping_idr,
            "discount_idr": purchase.discount_idr,
            "total_idr": purchase.total_idr,
            "paid_idr": purchase.paid_idr,
            "note": purchase.note,
            "created_at": purchase.created_at,
            "updated_at": purchase.updated_at,
            "device_id": purchase.device_id,
        }
    })
    .to_string()
}

fn purchase_item_line(item: &TransferPurchaseItem) -> String {
    json!({
        "type": "purchase_item",
        "row": {
            "id": item.id,
            "purchase_id": item.purchase_id,
            "purchase_uid": item.purchase_uid,
            "product_id": item.product_id,
            "name": item.name,
            "unit": item.unit,
            "qty_milli": item.qty_milli,
            "unit_price": item.unit_price,
            "subtotal": item.subtotal,
            "position": item.position,
        }
    })
    .to_string()
}

fn purchase(id: i64, uid: &str, updated_at: i64, device_id: &str) -> TransferPurchase {
    TransferPurchase {
        id,
        uid: uid.to_string(),
        supplier_name: "Toko Sinar".to_string(),
        purchased_at: CREATED,
        items_total: 42_500,
        shipping_idr: 1_000,
        discount_idr: 500,
        total_idr: 43_000,
        paid_idr: 20_000,
        note: "gula".to_string(),
        created_at: CREATED,
        updated_at,
        device_id: device_id.to_string(),
    }
}

fn purchase_item(
    id: i64,
    purchase_id: i64,
    purchase_uid: &str,
    position: i64,
) -> TransferPurchaseItem {
    TransferPurchaseItem {
        id,
        purchase_id,
        purchase_uid: purchase_uid.to_string(),
        product_id: "gula".to_string(),
        name: "Gula pasir".to_string(),
        unit: "kg".to_string(),
        qty_milli: 2_500,
        unit_price: 17_000,
        subtotal: 42_500,
        position,
    }
}

fn finish_jsonl(payload: Vec<String>) -> Vec<u8> {
    let joined = payload.join("\n") + "\n";
    let hash = sha256_hex(joined.as_bytes());
    let footer = format!(
        "{{\"type\":\"footer\",\"lines\":{},\"sha256\":\"{hash}\"}}\n",
        payload.len()
    );
    (joined + &footer).into_bytes()
}

fn preview_errors(bytes: Vec<u8>, db_path: &str) -> Vec<String> {
    let mut session = ImportSession::open(bytes).expect("open");
    let preview = session
        .preview(db_path, ConflictPolicy::UpdateIfNewer)
        .expect("preview");
    preview
        .errors
        .into_iter()
        .map(|error| error.reason)
        .collect()
}

fn collect_entries(
    bytes: Vec<u8>,
    db_path: &str,
) -> (
    report_engine::transfer::TransferPreview,
    Vec<(TransferAction, TransferRow)>,
) {
    let mut session = ImportSession::open(bytes).expect("open");
    let preview = session
        .preview(db_path, ConflictPolicy::UpdateIfNewer)
        .expect("preview");
    let mut rows = Vec::new();
    while let Some(batch) = session.next_batch(100).expect("batch") {
        let count = batch.entries.len();
        for entry in batch.entries {
            rows.push((entry.action, entry.row));
        }
        session.acknowledge(count as u32).expect("ack");
    }
    (preview, rows)
}

fn seed_source(fixture: &Fixture) {
    let connection = fixture.connect();
    connection
        .execute_batch(
            "INSERT INTO catalog_products
                 (id, name, subtitle, price, badge_label, badge_color1, badge_color2,
                  position, show_in_report, visible_in_order, purchase_unit, updated_at, updated_by)
             VALUES ('gula', 'Gula pasir', NULL, 0, 'GL', -1, -1, 0, 1, 0, 'kg', 1000, 'android-a');
             INSERT INTO purchases
                 (id, uid, supplier_name, supplier_key, purchased_at, items_total,
                  shipping_idr, discount_idr, total_idr, paid_idr, note, created_at,
                  updated_at, updated_by)
             VALUES (5, 'purchase-a', 'Toko Sinar', 'toko-sinar', 1797681600000, 42500,
                     1000, 500, 43000, 20000, 'gula', 1797681600000, 1797681605000, 'android-a');
             INSERT INTO purchase_items
                 (id, purchase_id, product_id, name, unit, qty_milli, unit_price,
                  subtotal, position)
             VALUES (1, 5, 'gula', 'Gula pasir', 'kg', 2500, 17000, 42500, 0),
                    (2, 5, 'gula', 'Gula pasir', 'kg', 1000, 17000, 17000, 1);",
        )
        .expect("seed source");
}

#[test]
fn export_roundtrip_purchases_and_catalog_fields() {
    let source = Fixture::new("roundtrip-source");
    seed_source(&source);
    let bytes = export(&source.path());
    let text = String::from_utf8(bytes.clone()).expect("utf8");
    assert!(text.contains("\"version\":3"));
    assert!(text.contains("\"purchases\""));
    assert!(!text.contains("supplier_key"));
    let purchase_at = text.find("\"type\":\"purchase\"").expect("purchase");
    let item_at = text
        .find("\"type\":\"purchase_item\"")
        .expect("purchase_item");
    assert!(purchase_at < item_at, "purchases must precede their items");
    assert_eq!(text.matches("\"type\":\"purchase\"").count(), 1);
    assert_eq!(text.matches("\"type\":\"purchase_item\"").count(), 2);

    let preview = preview_export(&export_options(&source.path())).expect("preview");
    assert_eq!(preview.purchases, 1);

    let target = Fixture::new("roundtrip-target");
    let (preview, rows) = collect_entries(bytes, &target.path());
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    assert_eq!(preview.purchases, 1);
    assert_eq!(preview.purchase_items, 2);

    let mut catalog = None;
    let mut purchases = Vec::new();
    let mut items = Vec::new();
    for (action, row) in rows {
        assert_eq!(action, TransferAction::Insert);
        match row {
            TransferRow::CatalogProduct(product) => catalog = Some(product),
            TransferRow::Purchase(purchase) => purchases.push(purchase),
            TransferRow::PurchaseItem(item) => items.push(item),
            _ => {}
        }
    }
    let catalog = catalog.expect("catalog");
    assert!(!catalog.visible_in_order);
    assert_eq!(catalog.purchase_unit, "kg");

    assert_eq!(purchases.len(), 1);
    let imported = &purchases[0];
    assert_eq!(imported.id, 0, "new rows use Room autoincrement");
    assert_eq!(imported.uid, "purchase-a");
    assert_eq!(imported.supplier_name, "Toko Sinar");
    assert_eq!(imported.total_idr, 43_000);

    assert_eq!(items.len(), 2);
    for item in &items {
        assert_eq!(item.purchase_id, 0);
        assert_eq!(item.purchase_uid, "purchase-a");
        assert_eq!(item.product_id, "gula");
        assert_eq!(item.unit, "kg");
        assert_eq!(
            item.qty_milli,
            if item.position == 0 { 2_500 } else { 1_000 }
        );
    }
}

#[test]
fn v2_catalog_defaults_and_v3_scope_counts_are_compatible() {
    let fixture = Fixture::new("v2-defaults");
    let v2 = finish_jsonl(vec![
        meta(2, &["catalog"]),
        json!({
            "type": "catalog",
            "row": {
                "id": "p1",
                "name": "Pempek bulat",
                "subtitle": null,
                "price": 8000,
                "badge_label": "PB",
                "badge_color1": -1,
                "badge_color2": -1,
                "position": 0,
                "show_in_report": true,
                "updated_at": 1000,
                "device_id": "android-old",
            }
        })
        .to_string(),
    ]);
    let (preview, rows) = collect_entries(v2, &fixture.path());
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    let product = rows
        .into_iter()
        .find_map(|(_, row)| match row {
            TransferRow::CatalogProduct(product) => Some(product),
            _ => None,
        })
        .expect("catalog row");
    assert!(product.visible_in_order);
    assert_eq!(product.purchase_unit, "pcs");

    let v3 = finish_jsonl(vec![
        meta(3, &["purchases", "catalog"]),
        purchase_line(&purchase(5, "purchase-a", CREATED + 5000, "android-a")),
        purchase_item_line(&purchase_item(1, 5, "purchase-a", 0)),
    ]);
    let (preview, _) = collect_entries(v3, &fixture.path());
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    assert_eq!(preview.purchases, 1);
    assert_eq!(preview.purchase_items, 1);
    assert!(preview.scope.purchases);
}

#[test]
fn v4_is_rejected_and_v2_file_cannot_carry_purchases() {
    let fixture = Fixture::new("version-guard");
    let v4 = finish_jsonl(vec![meta(4, &["purchases"])]);
    assert_eq!(
        ImportSession::open(v4).err(),
        Some(report_engine::transfer::TransferError::VersionNewer { found: 4, max: 3 })
    );

    let v2 = finish_jsonl(vec![
        meta(2, &["purchases"]),
        purchase_line(&purchase(5, "purchase-a", CREATED + 5000, "android-a")),
    ]);
    let reasons = preview_errors(v2, &fixture.path());
    assert!(
        reasons.iter().any(|reason| reason.contains("versi 3")),
        "reasons: {reasons:?}"
    );
}

#[test]
fn purchase_lww_skips_replaces_and_rewrites_child_ids() {
    let fixture = Fixture::new("lww");
    let connection = fixture.connect();
    connection
        .execute_batch(
            "INSERT INTO purchases
                 (id, uid, supplier_name, supplier_key, purchased_at, items_total,
                  shipping_idr, discount_idr, total_idr, paid_idr, note, created_at,
                  updated_at, updated_by)
             VALUES (10, 'purchase-a', 'Toko Lama', 'toko-lama', 1797681600000, 1000,
                     0, 0, 1000, 1000, '', 1797681600000, 1797681605000, 'android-b');
             INSERT INTO purchase_items
                 (id, purchase_id, product_id, name, unit, qty_milli, unit_price,
                  subtotal, position)
             VALUES (1, 10, 'gula', 'Gula pasir', 'kg', 1000, 1000, 1000, 0);",
        )
        .expect("seed local purchase");

    let older = finish_jsonl(vec![
        meta(3, &["purchases"]),
        purchase_line(&purchase(5, "purchase-a", CREATED - 1000, "android-a")),
        purchase_item_line(&purchase_item(2, 5, "purchase-a", 0)),
    ]);
    let (preview, rows) = collect_entries(older, &fixture.path());
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    assert_eq!(preview.counts.skip, 2);
    assert!(rows.is_empty(), "older purchase and its items are skipped");
    assert_eq!(preview.conflicts.len(), 1);
    assert_eq!(preview.conflicts[0].table, "purchases");
    assert_eq!(preview.conflicts[0].winner, ConflictWinner::Local);

    let newer = finish_jsonl(vec![
        meta(3, &["purchases"]),
        purchase_line(&purchase(5, "purchase-a", CREATED + 6000, "android-a")),
        purchase_item_line(&purchase_item(2, 5, "purchase-a", 0)),
    ]);
    let (preview, rows) = collect_entries(newer, &fixture.path());
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    assert_eq!(rows.len(), 2);
    match &rows[0] {
        (TransferAction::Replace, TransferRow::Purchase(imported)) => {
            assert_eq!(imported.id, 10, "replace keeps the local row id");
        }
        other => panic!("expected replacement purchase, got {other:?}"),
    }
    match &rows[1] {
        (TransferAction::Insert, TransferRow::PurchaseItem(item)) => {
            assert_eq!(item.purchase_id, 10);
            assert_eq!(item.purchase_uid, "purchase-a");
        }
        other => panic!("expected replacement item, got {other:?}"),
    }

    let inserted = finish_jsonl(vec![
        meta(3, &["purchases"]),
        purchase_line(&purchase(9, "purchase-b", CREATED + 6000, "android-a")),
        purchase_item_line(&purchase_item(1, 9, "purchase-b", 0)),
    ]);
    let (_, rows) = collect_entries(inserted, &fixture.path());
    match &rows[0] {
        (TransferAction::Insert, TransferRow::Purchase(imported)) => {
            assert_eq!(imported.id, 0);
        }
        other => panic!("expected insert purchase, got {other:?}"),
    }
    match &rows[1] {
        (TransferAction::Insert, TransferRow::PurchaseItem(item)) => {
            assert_eq!(item.purchase_id, 0);
            assert_eq!(item.purchase_uid, "purchase-b");
        }
        other => panic!("expected insert item, got {other:?}"),
    }
}

#[test]
fn purchase_tombstone_deletes_newer_row_and_skips_stale_one() {
    let fixture = Fixture::new("tombstone");
    let connection = fixture.connect();
    connection
        .execute_batch(
            "INSERT INTO purchases
                 (id, uid, supplier_name, supplier_key, purchased_at, items_total,
                  shipping_idr, discount_idr, total_idr, paid_idr, note, created_at,
                  updated_at, updated_by)
             VALUES (10, 'purchase-a', 'Toko Lama', 'toko-lama', 1797681600000, 1000,
                     0, 0, 1000, 1000, '', 1797681600000, 1797681605000, 'android-b');",
        )
        .expect("seed local purchase");

    let newer = finish_jsonl(vec![
        meta(3, &["purchases"]),
        json!({
            "type": "tombstone",
            "table": "purchases",
            "key": "purchase-a",
            "deleted_at": CREATED + 6000,
            "device_id": "android-a",
        })
        .to_string(),
    ]);
    let (_, rows) = collect_entries(newer, &fixture.path());
    assert_eq!(rows.len(), 1);
    assert!(matches!(rows[0].0, TransferAction::Delete));
    assert!(matches!(rows[0].1, TransferRow::Tombstone(_)));

    let stale = finish_jsonl(vec![
        meta(3, &["purchases"]),
        json!({
            "type": "tombstone",
            "table": "purchases",
            "key": "purchase-a",
            "deleted_at": CREATED - 1000,
            "device_id": "android-a",
        })
        .to_string(),
    ]);
    let (preview, rows) = collect_entries(stale, &fixture.path());
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    assert!(rows.is_empty());
    assert_eq!(preview.counts.skip, 1);
}

#[test]
fn purchase_and_all_its_items_share_one_batch() {
    let fixture = Fixture::new("grouped-batch");
    let bytes = finish_jsonl(vec![
        meta(3, &["purchases"]),
        purchase_line(&purchase(5, "purchase-a", CREATED + 5000, "android-a")),
        purchase_item_line(&purchase_item(1, 5, "purchase-a", 0)),
        purchase_item_line(&purchase_item(2, 5, "purchase-a", 1)),
    ]);
    let mut session = ImportSession::open(bytes).expect("open");
    let preview = session
        .preview(&fixture.path(), ConflictPolicy::UpdateIfNewer)
        .expect("preview");
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);

    let batch = session.next_batch(1).expect("batch").expect("some");
    assert_eq!(batch.entries.len(), 3, "purchase must keep its items");
    assert!(matches!(batch.entries[0].row, TransferRow::Purchase(_)));
    assert!(matches!(batch.entries[1].row, TransferRow::PurchaseItem(_)));
    assert!(matches!(batch.entries[2].row, TransferRow::PurchaseItem(_)));

    session.acknowledge(3).expect("ack");
    assert!(session.next_batch(1).expect("batch").is_none());
}

#[test]
fn replaced_purchase_and_its_items_share_one_batch() {
    let fixture = Fixture::new("grouped-replace");
    fixture
        .connect()
        .execute_batch(
            "INSERT INTO purchases
                 (id, uid, supplier_name, supplier_key, purchased_at, items_total,
                  shipping_idr, discount_idr, total_idr, paid_idr, note, created_at,
                  updated_at, updated_by)
             VALUES (10, 'purchase-a', 'Toko Lama', 'toko-lama', 1797681600000, 1000,
                     0, 0, 1000, 1000, '', 1797681600000, 1797681605000, 'android-b');
             INSERT INTO purchase_items
                 (id, purchase_id, product_id, name, unit, qty_milli, unit_price,
                  subtotal, position)
             VALUES (1, 10, 'gula', 'Gula lama', 'kg', 1000, 1000, 1000, 0);",
        )
        .expect("seed local purchase");

    let bytes = finish_jsonl(vec![
        meta(3, &["purchases"]),
        purchase_line(&purchase(5, "purchase-a", CREATED + 6000, "android-a")),
        purchase_item_line(&purchase_item(2, 5, "purchase-a", 0)),
        purchase_item_line(&purchase_item(3, 5, "purchase-a", 1)),
    ]);
    let mut session = ImportSession::open(bytes).expect("open");
    let preview = session
        .preview(&fixture.path(), ConflictPolicy::UpdateIfNewer)
        .expect("preview");
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);

    let batch = session.next_batch(1).expect("batch").expect("some");
    assert_eq!(batch.entries.len(), 3, "replacement must keep its items");
    assert!(matches!(batch.entries[0].action, TransferAction::Replace));
    assert!(matches!(
        batch.entries[0].row,
        TransferRow::Purchase(TransferPurchase { id: 10, .. })
    ));
    assert!(matches!(batch.entries[1].row, TransferRow::PurchaseItem(_)));
    assert!(matches!(batch.entries[2].row, TransferRow::PurchaseItem(_)));
}

#[test]
fn incremental_export_filters_purchases_by_author_and_includes_items() {
    let fixture = Fixture::new("incremental");
    let connection = fixture.connect();
    connection
        .execute_batch(
            "INSERT INTO purchases
                 (id, uid, supplier_name, supplier_key, purchased_at, items_total,
                  shipping_idr, discount_idr, total_idr, paid_idr, note, created_at,
                  updated_at, updated_by)
             VALUES (1, 'mine', 'Toko A', 'toko-a', 1797681600000, 1000, 0, 0, 1000, 0, '',
                     1797681600000, 1797681605000, 'android-a'),
                    (2, 'other', 'Toko B', 'toko-b', 1797681600000, 2000, 0, 0, 2000, 0, '',
                     1797681600000, 1797681606000, 'android-b');
             INSERT INTO purchase_items
                 (id, purchase_id, product_id, name, unit, qty_milli, unit_price,
                  subtotal, position)
             VALUES (1, 1, 'gula', 'Gula pasir', 'kg', 1000, 1000, 1000, 0),
                    (2, 2, 'gula', 'Gula pasir', 'kg', 2000, 1000, 2000, 0);
             INSERT INTO sync_tombstones
                 (table_name, row_key, deleted_at, device_id)
             VALUES ('purchases', 'gone', 1797681607000, 'android-a');",
        )
        .expect("seed incremental");

    let (bytes, summary) = export_changes_bytes(&fixture.path(), "android-a", CREATED + 5000);
    let text = String::from_utf8(bytes).expect("utf8");
    assert!(text.contains("\"uid\":\"mine\""));
    assert!(!text.contains("\"uid\":\"other\""));
    assert_eq!(text.matches("\"type\":\"purchase_item\"").count(), 1);
    assert!(text.contains("\"key\":\"gone\""));
    assert_eq!(summary.orders, 0);

    let (snapshot, _) = export_changes_bytes(&fixture.path(), "android-a", 0);
    let snapshot = String::from_utf8(snapshot).expect("utf8");
    assert!(snapshot.contains("\"uid\":\"mine\""));
    assert!(snapshot.contains("\"uid\":\"other\""));
    assert_eq!(snapshot.matches("\"type\":\"purchase_item\"").count(), 2);
}

#[test]
fn malformed_purchase_items_are_rejected_without_panic() {
    let fixture = Fixture::new("malformed");

    let orphan = finish_jsonl(vec![
        meta(3, &["purchases"]),
        purchase_item_line(&purchase_item(1, 5, "purchase-a", 0)),
    ]);
    let reasons = preview_errors(orphan, &fixture.path());
    assert!(reasons.iter().any(|reason| reason.contains("tidak ada")));

    let mut bad_unit = purchase_item(1, 5, "purchase-a", 0);
    bad_unit.unit = "literan".to_string();
    let unknown_unit = finish_jsonl(vec![
        meta(3, &["purchases"]),
        purchase_line(&purchase(5, "purchase-a", CREATED + 5000, "android-a")),
        purchase_item_line(&bad_unit),
    ]);
    let reasons = preview_errors(unknown_unit, &fixture.path());
    assert!(reasons.iter().any(|reason| reason.contains("satuan")));

    let mut wrong_parent = purchase_item(1, 5, "purchase-b", 0);
    wrong_parent.purchase_uid = "purchase-b".to_string();
    let mismatch = finish_jsonl(vec![
        meta(3, &["purchases"]),
        purchase_line(&purchase(5, "purchase-a", CREATED + 5000, "android-a")),
        purchase_item_line(&wrong_parent),
    ]);
    let reasons = preview_errors(mismatch, &fixture.path());
    assert!(reasons
        .iter()
        .any(|reason| reason.contains("pembelian lain")));

    let duplicate_position = finish_jsonl(vec![
        meta(3, &["purchases"]),
        purchase_line(&purchase(5, "purchase-a", CREATED + 5000, "android-a")),
        purchase_item_line(&purchase_item(1, 5, "purchase-a", 0)),
        purchase_item_line(&purchase_item(2, 5, "purchase-a", 0)),
    ]);
    let reasons = preview_errors(duplicate_position, &fixture.path());
    assert!(reasons.iter().any(|reason| reason.contains("posisi")));
}
