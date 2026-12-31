//! Sync/backup v2 tests: incremental export filtering, LWW decisions,
//! tombstones, snapshots, v1 compatibility and a deterministic property loop.

use std::path::PathBuf;

use report_engine::transfer::{
    export_changes, sha256_hex, ChangeExportOptions, ConflictPolicy, ConflictWinner, ExportSummary,
    ImportSession, TransferAction, TransferRow,
};
use report_engine::CancelToken;
use rusqlite::Connection;

const NOW: i64 = 1_796_816_000_000;

struct Fixture {
    path: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let path = std::env::temp_dir().join(format!(
            "transfer-sync-test-{name}-{}.sqlite",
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
                 PRAGMA user_version = 18;",
            )
            .expect("v18 schema");
    }

    fn seed(&self) {
        let connection = self.connect();
        connection
            .execute_batch(
                "INSERT INTO store_settings VALUES
                     (1, 'Cemilin Pempek', '0812', '@cemilin', 1, 0, 'Asia/Makassar',
                      X'89504E47', 1, 1000, 'android-a');
                 INSERT INTO catalog_products VALUES
                     ('p1', 'Pempek bulat', NULL, 8000, 'PB', -1, -1, 0, 1, 1000, 'android-a');
                 INSERT INTO catalog_meta VALUES (1, 1);
                 INSERT INTO payment_methods VALUES ('pm1', 'Tunai', 0, 1000, 'android-a');
                 INSERT INTO payment_method_meta VALUES (1, 1);
                 INSERT INTO orders (id, uid, customer_name, customer_phone, date_text,
                     mode, payment_method, instructions, discount_percent, shipping_idr,
                     tax_percent, custom_charge_amount, custom_charge_desc, grand_total,
                     created_at, updated_at, updated_by)
                     VALUES (9, 'uid-a', 'Ani', '', '19/12/2026', 'Dine-in', 'Tunai', '',
                     '0', '0', '0', '0', '', 90000, 1000, 1000, 'android-a');
                 INSERT INTO order_items (id, order_id, product_id, name, subtitle, price,
                     qty, badge_label, position)
                     VALUES (1, 9, 'p1', 'Pempek bulat', NULL, 80000, 1, 'PB', 0);
                 INSERT INTO camera_profiles VALUES
                     ('cam-1', 'Kamera 1', 'rtsp', '192.168.1.10', 554, '/live', 'admin',
                      1000, 1000, NULL, 1, NULL);
                 INSERT INTO table_config_revisions (camera_id, revision, config_json,
                     frame_width, frame_height, aspect_ratio, created_at)
                     VALUES ('cam-1', 1, '{}', 640, 360, '16:9', 1000);
                 INSERT INTO sync_tombstones VALUES ('catalog', 'gone', 1500, 'android-a');",
            )
            .expect("seed v18");
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", self.path.display()));
        }
    }
}

fn export_changes_bytes(
    db_path: &str,
    device_id: &str,
    since_millis: i64,
    include_logo: bool,
    include_camera_config: bool,
) -> (Vec<u8>, ExportSummary) {
    let mut out = Vec::new();
    let summary = export_changes(
        &ChangeExportOptions {
            db_path: db_path.to_string(),
            device_id: device_id.to_string(),
            since_millis,
            app_version: "test".to_string(),
            now_millis: NOW,
            include_logo,
            include_camera_config,
        },
        &mut out,
        &CancelToken::new(),
    )
    .expect("export_changes");
    (out, summary)
}

fn catalog_v2_file(id: &str, name: &str, updated_at: i64, device_id: &str) -> Vec<u8> {
    let payload = vec![
        format!(
            "{{\"type\":\"meta\",\"format\":\"shop-yoo-data\",\"version\":2,\
             \"db_schema\":18,\"app_version\":\"test\",\
             \"exported_at\":\"2026-12-19T12:00:00Z\",\"device_id\":\"{device_id}\",\
             \"scope\":[\"catalog\"]}}"
        ),
        format!(
            "{{\"type\":\"catalog\",\"row\":{{\"id\":\"{id}\",\"name\":\"{name}\",\
             \"subtitle\":null,\"price\":1000,\"badge_label\":\"B\",\
             \"badge_color1\":-1,\"badge_color2\":-1,\"position\":0,\
             \"show_in_report\":true,\"updated_at\":{updated_at},\
             \"device_id\":\"{device_id}\"}}}}"
        ),
    ];
    finish_jsonl(payload)
}

fn tombstone_v2_file(table: &str, key: &str, deleted_at: i64, device_id: &str) -> Vec<u8> {
    let payload = vec![
        format!(
            "{{\"type\":\"meta\",\"format\":\"shop-yoo-data\",\"version\":2,\
             \"db_schema\":18,\"app_version\":\"test\",\
             \"exported_at\":\"2026-12-19T12:00:00Z\",\"device_id\":\"{device_id}\",\
             \"scope\":[\"catalog\"]}}"
        ),
        format!(
            "{{\"type\":\"tombstone\",\"table\":\"{table}\",\"key\":\"{key}\",\
             \"deleted_at\":{deleted_at},\"device_id\":\"{device_id}\"}}"
        ),
    ];
    finish_jsonl(payload)
}

fn order_v2_file(
    uid: &str,
    row_id: i64,
    grand_total: i64,
    updated_at: i64,
    device_id: &str,
) -> Vec<u8> {
    let payload = vec![
        format!(
            "{{\"type\":\"meta\",\"format\":\"shop-yoo-data\",\"version\":2,\
             \"db_schema\":18,\"app_version\":\"test\",\
             \"exported_at\":\"2026-12-19T12:00:00Z\",\"device_id\":\"{device_id}\",\
             \"scope\":[\"orders\"]}}"
        ),
        format!(
            "{{\"type\":\"order\",\"row\":{{\"id\":{row_id},\"uid\":\"{uid}\",\
             \"customer_name\":\"Ani\",\"customer_phone\":\"\",\"date_text\":\"19/12/2026\",\
             \"mode\":\"Dine-in\",\"payment_method\":\"Tunai\",\"instructions\":\"\",\
             \"discount_idr\":\"0\",\"shipping_idr\":\"0\",\"tax_percent\":\"0\",\
             \"custom_charge_amount\":\"0\",\"custom_charge_desc\":\"\",\
             \"grand_total\":{grand_total},\"created_at\":{NOW},\
             \"updated_at\":{updated_at},\"device_id\":\"{device_id}\"}},\"items\":[]}}"
        ),
    ];
    finish_jsonl(payload)
}

fn device_settings_v2_file(updated_at: i64) -> Vec<u8> {
    let payload = vec![
        format!(
            "{{\"type\":\"meta\",\"format\":\"shop-yoo-data\",\"version\":2,\
             \"db_schema\":19,\"app_version\":\"test\",\
             \"exported_at\":\"2026-12-19T12:00:00Z\",\"device_id\":\"android-b\",\
             \"scope\":[\"device_settings\"]}}"
        ),
        format!(
            "{{\"type\":\"device_settings\",\"row\":{{\"id\":1,\
             \"inference_fps\":12.0,\"intra_threads\":4,\
             \"p95_inference_ms\":80,\"updated_at\":{updated_at}}}}}"
        ),
    ];
    finish_jsonl(payload)
}

fn camera_v2_file(updated_at: i64, device_id: &str) -> Vec<u8> {
    let payload = vec![
        format!(
            "{{\"type\":\"meta\",\"format\":\"shop-yoo-data\",\"version\":2,\
             \"db_schema\":19,\"app_version\":\"test\",\
             \"exported_at\":\"2026-12-19T12:00:00Z\",\"device_id\":\"{device_id}\",\
             \"scope\":[\"camera_profiles\"]}}"
        ),
        format!(
            "{{\"type\":\"camera_profile\",\"row\":{{\"id\":\"cam-1\",\
             \"label\":\"Kamera 1\",\"source_type\":\"rtsp\",\
             \"host\":\"192.168.1.10\",\"port\":554,\"stream_path\":\"/live\",\
             \"username\":\"admin\",\"created_at\":1000,\"updated_at\":{updated_at},\
             \"last_opened_at\":null,\"monitoring_enabled\":true,\
             \"device_id\":\"{device_id}\"}}}}"
        ),
    ];
    finish_jsonl(payload)
}

fn v1_order_file() -> Vec<u8> {
    let payload = vec![
        "{\"type\":\"meta\",\"format\":\"shop-yoo-data\",\"version\":1,\
         \"db_schema\":17,\"app_version\":\"old\",\
         \"exported_at\":\"2026-12-19T12:00:00Z\",\"scope\":[\"orders\"]}"
            .to_string(),
        "{\"type\":\"order\",\"row\":{\"id\":7,\"customer_name\":\"Lama\",\
         \"customer_phone\":\"\",\"date_text\":\"19/12/2026\",\"mode\":\"Dine-in\",\
         \"payment_method\":\"Tunai\",\"instructions\":\"\",\"discount_idr\":\"0\",\
         \"shipping_idr\":\"0\",\"tax_percent\":\"0\",\"custom_charge_amount\":\"0\",\
         \"custom_charge_desc\":\"\",\"grand_total\":42000,\"created_at\":1000,\
         \"updated_at\":1000},\"items\":[]}"
            .to_string(),
    ];
    finish_jsonl(payload)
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

fn preview_and_apply_catalog(
    db_path: &str,
    bytes: Vec<u8>,
    policy: ConflictPolicy,
) -> (
    report_engine::transfer::TransferPreview,
    Vec<TransferAction>,
) {
    let mut session = ImportSession::open(bytes).expect("open");
    let preview = session.preview(db_path, policy).expect("preview");
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    let mut actions = Vec::new();
    while let Some(batch) = session.next_batch(100).expect("batch") {
        for entry in &batch.entries {
            if let TransferRow::CatalogProduct(product) = &entry.row {
                let connection = Connection::open(db_path).expect("apply db");
                connection
                    .execute(
                        "INSERT OR REPLACE INTO catalog_products
                         (id, name, subtitle, price, badge_label, badge_color1,
                          badge_color2, position, show_in_report, updated_at, updated_by)
                         VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11)",
                        rusqlite::params![
                            product.id,
                            product.name,
                            product.subtitle,
                            product.price,
                            product.badge_label,
                            product.badge_color1,
                            product.badge_color2,
                            product.position,
                            product.show_in_report,
                            product.updated_at,
                            product.device_id,
                        ],
                    )
                    .expect("upsert catalog");
                actions.push(entry.action);
            } else if let TransferRow::Tombstone(tombstone) = &entry.row {
                let connection = Connection::open(db_path).expect("apply db");
                if tombstone.table == "catalog" {
                    connection
                        .execute(
                            "DELETE FROM catalog_products WHERE id = ?1",
                            [&tombstone.key],
                        )
                        .expect("delete catalog");
                }
                connection
                    .execute(
                        "INSERT OR REPLACE INTO sync_tombstones
                         (table_name, row_key, deleted_at, device_id) VALUES (?1,?2,?3,?4)",
                        rusqlite::params![
                            tombstone.table,
                            tombstone.key,
                            tombstone.deleted_at,
                            tombstone.device_id,
                        ],
                    )
                    .expect("save tombstone");
                actions.push(entry.action);
            }
        }
        session
            .acknowledge(batch.entries.len() as u32)
            .expect("ack");
    }
    (preview, actions)
}

#[test]
fn export_changes_is_empty_when_no_own_row_changed() {
    let source = Fixture::new("empty-change");
    source.seed();
    let (_, empty) = export_changes_bytes(&source.path(), "android-a", 5000, false, false);
    assert_eq!(empty.lines, 2, "meta + footer only");
    let (bytes, _) = export_changes_bytes(&source.path(), "android-b", 500, false, false);
    let text = String::from_utf8(bytes).expect("utf8");
    assert!(!text.contains("\"type\":\"order\""));
    assert!(!text.contains("\"type\":\"catalog\""));
    assert!(text.contains("\"type\":\"footer\""));
}

#[test]
fn export_changes_filters_by_author_and_includes_tombstones() {
    let source = Fixture::new("filter-own");
    source.seed();
    let connection = source.connect();
    connection
        .execute(
            "INSERT INTO catalog_products VALUES
             ('p2', 'Dari B', NULL, 5000, 'DB', -1, -1, 1, 1, 3000, 'android-b')",
            [],
        )
        .expect("insert b");
    drop(connection);
    let (bytes, _) = export_changes_bytes(&source.path(), "android-a", 500, false, false);
    let text = String::from_utf8(bytes).expect("utf8");
    assert!(text.contains("\"id\":\"p1\""));
    assert!(
        !text.contains("\"id\":\"p2\""),
        "another device's row must not be re-uploaded"
    );
    assert!(text.contains("\"type\":\"tombstone\""));
    assert!(text.contains("\"key\":\"gone\""));

    let (snapshot, _) = export_changes_bytes(&source.path(), "android-a", 0, false, false);
    let snapshot_text = String::from_utf8(snapshot).expect("utf8");
    assert!(
        snapshot_text.contains("\"id\":\"p2\""),
        "snapshot includes every device"
    );
}

#[test]
fn snapshot_includes_logo_camera_and_table_revision() {
    let source = Fixture::new("snapshot-scope");
    source.seed();
    let (bytes, _) = export_changes_bytes(&source.path(), "android-a", 0, true, true);
    let text = String::from_utf8(bytes).expect("utf8");
    assert!(text.contains("\"logo_base64\""));
    assert!(text.contains("\"cam-1\""));
    assert!(text.contains("\"table_config_revision\""));
    assert!(text.contains("\"type\":\"tombstone\""));
}

#[test]
fn lww_catalog_newer_replaces_older_skips_and_tie_breaks_by_device() {
    let target = Fixture::new("lww-target");
    let (preview, actions) = preview_and_apply_catalog(
        &target.path(),
        catalog_v2_file("p1", "pertama", 1000, "android-a"),
        ConflictPolicy::UpdateIfNewer,
    );
    assert_eq!(preview.counts.insert, 1);
    assert_eq!(actions, vec![TransferAction::Insert]);

    let (preview, actions) = preview_and_apply_catalog(
        &target.path(),
        catalog_v2_file("p1", "kedua-b", 2000, "android-b"),
        ConflictPolicy::UpdateIfNewer,
    );
    assert_eq!(preview.counts.update, 1);
    assert_eq!(preview.conflicts.len(), 1);
    assert_eq!(preview.conflicts[0].winner, ConflictWinner::Remote);
    assert_eq!(actions, vec![TransferAction::Replace]);

    let (preview, actions) = preview_and_apply_catalog(
        &target.path(),
        catalog_v2_file("p1", "lebih-lama", 1500, "android-c"),
        ConflictPolicy::UpdateIfNewer,
    );
    assert_eq!(preview.counts.skip, 1);
    assert_eq!(preview.conflicts[0].winner, ConflictWinner::Local);
    assert!(
        actions.is_empty(),
        "skipped rows are not handed to the writer"
    );

    // Same millisecond: the lexicographically newer device id wins.
    let (preview, actions) = preview_and_apply_catalog(
        &target.path(),
        catalog_v2_file("p1", "tie-b", 2000, "android-c"),
        ConflictPolicy::UpdateIfNewer,
    );
    assert_eq!(preview.conflicts[0].winner, ConflictWinner::Remote);
    assert_eq!(actions, vec![TransferAction::Replace]);

    let connection = target.connect();
    let (name, updated_by): (String, String) = connection
        .query_row(
            "SELECT name, updated_by FROM catalog_products WHERE id = 'p1'",
            [],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .expect("row");
    assert_eq!(name, "tie-b");
    assert_eq!(updated_by, "android-c");
}

#[test]
fn tombstone_newer_deletes_and_stale_tombstone_is_skipped() {
    let target = Fixture::new("tombstone-target");
    preview_and_apply_catalog(
        &target.path(),
        catalog_v2_file("p1", "hidup", 2000, "android-a"),
        ConflictPolicy::UpdateIfNewer,
    );

    let (preview, actions) = preview_and_apply_catalog(
        &target.path(),
        tombstone_v2_file("catalog", "p1", 1500, "android-b"),
        ConflictPolicy::UpdateIfNewer,
    );
    assert!(
        actions.is_empty(),
        "skipped tombstone is not handed to the writer"
    );
    assert_eq!(preview.counts.skip, 1);
    assert_eq!(preview.conflicts[0].winner, ConflictWinner::Local);
    assert_eq!(
        target
            .connect()
            .query_row(
                "SELECT COUNT(*) FROM catalog_products WHERE id = 'p1'",
                [],
                |row| { row.get::<_, i64>(0) }
            )
            .expect("count"),
        1
    );

    let (preview, actions) = preview_and_apply_catalog(
        &target.path(),
        tombstone_v2_file("catalog", "p1", 2500, "android-b"),
        ConflictPolicy::UpdateIfNewer,
    );
    assert_eq!(actions, vec![TransferAction::Delete]);
    assert_eq!(preview.conflicts[0].winner, ConflictWinner::Remote);
    let connection = target.connect();
    assert_eq!(
        connection
            .query_row(
                "SELECT COUNT(*) FROM catalog_products WHERE id = 'p1'",
                [],
                |row| { row.get::<_, i64>(0) }
            )
            .expect("count"),
        0
    );
    assert_eq!(
        connection
            .query_row(
                "SELECT COUNT(*) FROM sync_tombstones WHERE table_name = 'catalog' AND row_key = 'p1'",
                [],
                |row| row.get::<_, i64>(0),
            )
            .expect("tombstone"),
        1
    );
}

#[test]
fn order_v2_uses_uid_and_rewrites_local_id() {
    let target = Fixture::new("order-uid");
    let mut first =
        ImportSession::open(order_v2_file("uid-1", 55, 10000, NOW, "android-a")).expect("open");
    let first_preview = first
        .preview(&target.path(), ConflictPolicy::UpdateIfNewer)
        .expect("preview");
    assert_eq!(first_preview.counts.insert, 1);
    let first_batch = first.next_batch(10).expect("batch").expect("some");
    assert_eq!(first_batch.entries[0].action, TransferAction::Insert);
    let connection = target.connect();
    connection
        .execute(
            "INSERT INTO orders (id, uid, customer_name, customer_phone, date_text,
             mode, payment_method, instructions, discount_percent, shipping_idr,
             tax_percent, custom_charge_amount, custom_charge_desc, grand_total,
             created_at, updated_at, updated_by)
             VALUES (9, 'uid-1', 'Ani', '', '19/12/2026', 'Dine-in', 'Tunai', '',
             '0', '0', '0', '0', '', 10000, ?1, ?1, 'android-a')",
            [NOW],
        )
        .expect("simulate Room insert");
    drop(connection);

    let mut session =
        ImportSession::open(order_v2_file("uid-1", 88, 20000, NOW + 2_000, "android-b"))
            .expect("open");
    let preview = session
        .preview(&target.path(), ConflictPolicy::UpdateIfNewer)
        .expect("preview");
    assert_eq!(preview.counts.update, 1);
    let batch = session.next_batch(10).expect("batch").expect("some");
    match &batch.entries[0].row {
        TransferRow::Order(order) => {
            assert_eq!(batch.entries[0].action, TransferAction::Replace);
            assert_eq!(order.id, 9, "replace keeps the local id");
            assert_eq!(order.uid, "uid-1");
            assert_eq!(order.updated_at, NOW + 2_000);
        }
        other => panic!("unexpected row {other:?}"),
    }
}

#[test]
fn device_settings_only_replace_when_the_file_is_newer() {
    let target = Fixture::new("device-settings-lww");
    target.seed();
    target
        .connect()
        .execute(
            "INSERT INTO device_settings VALUES (1, 8.0, 2, 50, 5000)",
            [],
        )
        .expect("seed device settings");

    // `Skip` rows never reach a batch, so the outcome is read from the preview
    // counts: one Update means the file row replaces the local measurement.
    let apply = |bytes: Vec<u8>| {
        let mut session = ImportSession::open(bytes).expect("open");
        let preview = session
            .preview(&target.path(), ConflictPolicy::UpdateIfNewer)
            .expect("preview");
        assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
        while let Some(batch) = session.next_batch(100).expect("batch") {
            for entry in &batch.entries {
                if let TransferRow::DeviceSettings(device) = &entry.row {
                    Connection::open(target.path())
                        .expect("apply db")
                        .execute(
                            "INSERT OR REPLACE INTO device_settings VALUES (?1,?2,?3,?4,?5)",
                            rusqlite::params![
                                device.id,
                                device.inference_fps,
                                device.intra_threads,
                                device.p95_inference_ms,
                                device.updated_at,
                            ],
                        )
                        .expect("upsert device settings");
                }
            }
            session
                .acknowledge(batch.entries.len() as u32)
                .expect("ack");
        }
        preview.counts
    };

    let older = apply(device_settings_v2_file(4000));
    assert_eq!(
        (older.insert, older.update),
        (0, 0),
        "an older tuning row from another phone must not replace what this phone measured"
    );
    let equal = apply(device_settings_v2_file(5000));
    assert_eq!(
        (equal.insert, equal.update),
        (0, 0),
        "equal millis keep the local measurement"
    );
    let newer = apply(device_settings_v2_file(6000));
    assert_eq!((newer.insert, newer.update), (0, 1));
    let (fps, updated_at): (f64, i64) = Connection::open(target.path())
        .expect("read db")
        .query_row(
            "SELECT inference_fps, updated_at FROM device_settings WHERE id = 1",
            [],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .expect("select device settings");
    assert_eq!(fps, 12.0);
    assert_eq!(updated_at, 6000);
}

#[test]
fn camera_profiles_tie_break_by_device_at_equal_millis() {
    let target = Fixture::new("camera-lww");
    target.seed();
    target
        .connect()
        .execute(
            "UPDATE camera_profiles SET device_id = 'android-a' WHERE id = 'cam-1'",
            [],
        )
        .expect("stamp camera author");
    let counts = |bytes: Vec<u8>, policy| {
        let mut session = ImportSession::open(bytes).expect("open");
        session
            .preview(&target.path(), policy)
            .expect("preview")
            .counts
    };

    // The fixture camera is `updated_at = 1000`, written by `android-a`.
    let older = counts(
        camera_v2_file(900, "android-z"),
        ConflictPolicy::UpdateIfNewer,
    );
    assert_eq!(
        (older.insert, older.update),
        (0, 0),
        "older camera wins nothing"
    );

    let tied_but_lower = counts(
        camera_v2_file(1000, "android-0"),
        ConflictPolicy::UpdateIfNewer,
    );
    assert_eq!(
        (tied_but_lower.insert, tied_but_lower.update),
        (0, 0),
        "equal millis: a lower device id loses the tie-break"
    );

    let tied_and_higher = counts(
        camera_v2_file(1000, "android-z"),
        ConflictPolicy::UpdateIfNewer,
    );
    assert_eq!(
        (tied_and_higher.insert, tied_and_higher.update),
        (0, 1),
        "equal millis: a lexicographically larger device id replaces the row"
    );

    let newer = counts(
        camera_v2_file(1001, "android-0"),
        ConflictPolicy::UpdateIfNewer,
    );
    assert_eq!(
        (newer.insert, newer.update),
        (0, 1),
        "a newer clock always wins"
    );
}

#[test]
fn v1_file_still_imports_into_v18_database() {
    let target = Fixture::new("v1-into-v18");
    let mut session = ImportSession::open(v1_order_file()).expect("open v1");
    let preview = session
        .preview(&target.path(), ConflictPolicy::SkipExisting)
        .expect("preview");
    assert_eq!(preview.version, 1);
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    assert_eq!(preview.counts.insert, 1);
    let batch = session.next_batch(10).expect("batch").expect("some");
    assert_eq!(batch.entries[0].action, TransferAction::Insert);
    match &batch.entries[0].row {
        TransferRow::Order(order) => assert_eq!(order.id, 7),
        other => panic!("unexpected row {other:?}"),
    }
}

#[test]
fn random_lww_history_matches_reference_rule() {
    let target = Fixture::new("property-lww");
    let devices = ["android-a", "android-b", "android-c"];
    let mut state: u64 = 0x5EED_2026_1228;
    let mut next = || {
        state = state
            .wrapping_mul(6_364_136_223_846_793_005)
            .wrapping_add(1_442_695_040_888_963_407);
        (state >> 24) as u32
    };
    let mut best: Option<(i64, String, String)> = None;

    for step in 0..300 {
        let updated_at = 1_000 + i64::from(next() % 200);
        let device = devices[(next() as usize) % devices.len()];
        let name = format!("value-{step}");
        let remote = (updated_at, device.to_string(), name.clone());
        let (preview, actions) = preview_and_apply_catalog(
            &target.path(),
            catalog_v2_file("p1", &name, updated_at, device),
            ConflictPolicy::UpdateIfNewer,
        );
        match &best {
            None => {
                assert_eq!(actions, vec![TransferAction::Insert], "step {step}");
                assert!(preview.conflicts.is_empty());
                best = Some(remote);
            }
            Some(local) => {
                let remote_wins = (updated_at, device) > (local.0, local.1.as_str());
                if remote_wins {
                    assert_eq!(actions, vec![TransferAction::Replace], "step {step}");
                } else {
                    assert!(actions.is_empty(), "step {step}");
                    assert_eq!(preview.counts.skip, 1, "step {step}");
                }
                assert_eq!(preview.conflicts.len(), 1, "step {step}");
                let expected_winner = if remote_wins {
                    ConflictWinner::Remote
                } else {
                    ConflictWinner::Local
                };
                assert_eq!(preview.conflicts[0].winner, expected_winner, "step {step}");
                if remote_wins {
                    best = Some(remote);
                }
            }
        }
        let best = best.as_ref().expect("state");
        let row: (String, i64, String) = target
            .connect()
            .query_row(
                "SELECT name, updated_at, updated_by FROM catalog_products WHERE id = 'p1'",
                [],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .expect("row");
        assert_eq!(row, (best.2.clone(), best.0, best.1.clone()), "step {step}");
    }
}
