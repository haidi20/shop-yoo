//! Two-device merge check on the real Room 19 schema.
//!
//! The fixture is built from the exported Room schema, so the columns and
//! indexes are exactly what the app ships. One `Fixture` plays the Android
//! phone, another plays the iOS phone; each exports a full snapshot with
//! `export_changes(since = 0)`, the other imports it, and the rows are counted
//! afterwards. This is the host-side proof that a day missing from the file is
//! never deleted locally and that the same `uid` merges instead of duplicating.

use std::path::PathBuf;
use std::sync::OnceLock;

use report_engine::transfer::{
    export_changes, export_data, ChangeExportOptions, ConflictPolicy, ExportOptions, ImportSession,
    TransferAction, TransferRow,
};
use report_engine::{CancelToken, ReportPeriod, ReportPreset};
use rusqlite::Connection;
use serde_json::Value;

const NOW: i64 = 1_796_816_000_000;
const DAY_MS: i64 = 86_400_000;

struct Fixture {
    path: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let path = std::env::temp_dir().join(format!(
            "transfer-merge-{name}-{}.sqlite",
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

    /// Creates the schema Room 19 exports, plus `user_version = 19`.
    fn create(&self) {
        let connection = self.connect();
        connection
            .execute_batch("PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON;")
            .expect("pragmas");
        connection.execute_batch(room_ddl()).expect("room schema");
        connection
            .pragma_update(None, "user_version", 19)
            .expect("user_version");
    }

    /// One order with [line_count] lines, written the way Room writes it.
    fn insert_order(
        &self,
        uid: &str,
        created_at: i64,
        updated_at: i64,
        device: &str,
        total: i64,
        line_count: i64,
    ) -> i64 {
        let connection = self.connect();
        connection
            .execute(
                "INSERT INTO orders (uid, customer_name, customer_phone, date_text, mode,
                 payment_method, instructions, discount_percent, shipping_idr, tax_percent,
                 custom_charge_amount, custom_charge_desc, grand_total, created_at, updated_at,
                 updated_by) VALUES (?1, ?2, '', '', 'CatalogOrder', 'Tunai', '', '', '', '', '',
                 '', ?3, ?4, ?5, ?6)",
                rusqlite::params![
                    uid,
                    format!("Pelanggan {uid}"),
                    total,
                    created_at,
                    updated_at,
                    device
                ],
            )
            .expect("insert order");
        let order_id = connection.last_insert_rowid();
        for position in 0..line_count {
            connection
                .execute(
                    "INSERT INTO order_items (order_id, product_id, name, subtitle, price, qty,
                     badge_label, position) VALUES (?1, 'p1', 'Pempek bulat', NULL, 10000, 1, 'PB', ?2)",
                    rusqlite::params![order_id, position],
                )
                .expect("insert item");
        }
        order_id
    }

    fn orders(&self) -> Vec<(i64, String, i64, i64, i64)> {
        let connection = self.connect();
        let mut statement = connection
            .prepare("SELECT id, customer_name, grand_total, created_at, updated_at FROM orders ORDER BY created_at, id")
            .expect("prepare orders");
        statement
            .query_map([], |row| {
                Ok((
                    row.get(0)?,
                    row.get(1)?,
                    row.get(2)?,
                    row.get(3)?,
                    row.get(4)?,
                ))
            })
            .expect("query orders")
            .collect::<Result<Vec<_>, _>>()
            .expect("collect orders")
    }

    fn order_count(&self) -> i64 {
        self.connect()
            .query_row("SELECT COUNT(*) FROM orders", [], |row| row.get(0))
            .expect("count orders")
    }

    fn item_count(&self) -> i64 {
        self.connect()
            .query_row("SELECT COUNT(*) FROM order_items", [], |row| row.get(0))
            .expect("count items")
    }

    fn exists(&self, table: &str, column: &str, key: &str) -> bool {
        self.connect()
            .query_row(
                &format!("SELECT 1 FROM {table} WHERE {column} = ?1"),
                [key],
                |_| Ok(()),
            )
            .is_ok()
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", self.path.display()));
        }
    }
}

fn room_ddl() -> &'static str {
    static DDL: OnceLock<String> = OnceLock::new();
    DDL.get_or_init(|| {
        let schema: Value = serde_json::from_str(include_str!(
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
            for index in entity.get("indices").and_then(Value::as_array).into_iter().flatten() {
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

fn snapshot(db_path: &str, device: &str) -> Vec<u8> {
    let mut out = Vec::new();
    export_changes(
        &ChangeExportOptions {
            db_path: db_path.to_string(),
            device_id: device.to_string(),
            since_millis: 0,
            app_version: "test".to_string(),
            now_millis: NOW,
            include_logo: false,
            include_camera_config: false,
        },
        &mut out,
        &CancelToken::new(),
    )
    .expect("export_changes snapshot");
    out
}

fn import(db_path: &str, bytes: Vec<u8>, policy: ConflictPolicy) -> (u32, u32, u32) {
    let mut session = ImportSession::open(bytes).expect("open import");
    let preview = session.preview(db_path, policy).expect("preview");
    assert_eq!(preview.counts.error, 0, "errors: {:?}", preview.errors);
    let mut written = 0;
    while let Some(batch) = session.next_batch(100).expect("batch") {
        for entry in &batch.entries {
            apply(db_path, entry.action, &entry.row);
        }
        let rows = batch.entries.len() as u32;
        session.acknowledge(rows).expect("ack");
        written += rows;
    }
    let summary = session.summary();
    (written, summary.insert, summary.update)
}

/// Stands in for Room's `TransferWriter`: the only writer of the database.
fn apply(db_path: &str, action: TransferAction, row: &TransferRow) {
    let connection = Connection::open(db_path).expect("apply db");
    connection.execute_batch("BEGIN IMMEDIATE").expect("begin");
    match row {
        TransferRow::Order(order) => {
            match action {
                TransferAction::Delete => {}
                _ => {
                    let id = write_order(&connection, order);
                    connection
                        .execute("DELETE FROM order_items WHERE order_id = ?1", [id])
                        .expect("clear items");
                    for item in &order.items {
                        connection
                        .execute(
                            "INSERT INTO order_items (order_id, product_id, name, subtitle, price,
                             qty, badge_label, position) VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)",
                            rusqlite::params![
                                id,
                                item.product_id,
                                item.name,
                                item.subtitle,
                                item.price,
                                item.qty,
                                item.badge_label,
                                item.position
                            ],
                        )
                        .expect("insert item");
                    }
                    connection
                    .execute("DELETE FROM sync_tombstones WHERE table_name = 'orders' AND row_key = ?1", [&order.uid])
                    .expect("clear tombstone");
                }
            }
        }
        TransferRow::Tombstone(tombstone) => {
            if action == TransferAction::Delete {
                match tombstone.table.as_str() {
                    "orders" => {
                        connection
                            .execute("DELETE FROM orders WHERE uid = ?1", [&tombstone.key])
                            .expect("delete order");
                    }
                    "catalog" => {
                        connection
                            .execute(
                                "DELETE FROM catalog_products WHERE id = ?1",
                                [&tombstone.key],
                            )
                            .expect("delete product");
                    }
                    _ => {}
                }
            }
            connection
                .execute(
                    "INSERT OR REPLACE INTO sync_tombstones (table_name, row_key, deleted_at, device_id) VALUES (?1, ?2, ?3, ?4)",
                    rusqlite::params![tombstone.table, tombstone.key, tombstone.deleted_at, tombstone.device_id],
                )
                .expect("save tombstone");
        }
        TransferRow::CatalogProduct(product) => {
            connection
                .execute(
                    "INSERT OR REPLACE INTO catalog_products (id, name, subtitle, price, badge_label,
                     badge_color1, badge_color2, position, show_in_report, visible_in_order,
                     purchase_unit, updated_at, updated_by) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13)",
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
                        product.visible_in_order,
                        product.purchase_unit,
                        product.updated_at,
                        product.device_id
                    ],
                )
                .expect("upsert product");
        }
        _ => {}
    }
    connection.execute_batch("COMMIT").expect("commit");
}

fn write_order(connection: &Connection, order: &report_engine::transfer::TransferOrder) -> i64 {
    if order.id == 0 {
        connection
            .execute(
                "INSERT INTO orders (uid, customer_name, customer_phone, date_text, mode,
                 payment_method, instructions, discount_percent, shipping_idr, tax_percent,
                 custom_charge_amount, custom_charge_desc, grand_total, created_at, updated_at,
                 updated_by) VALUES (?1,?2,?3,?4,?5,?6,?7,?8,?9,?10,?11,?12,?13,?14,?15,?16)",
                rusqlite::params![
                    order.uid,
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
                    order.updated_at,
                    order.device_id
                ],
            )
            .expect("insert order");
        connection.last_insert_rowid()
    } else {
        connection
            .execute(
                "UPDATE orders SET customer_name = ?2, customer_phone = ?3, date_text = ?4,
                 mode = ?5, payment_method = ?6, instructions = ?7, discount_percent = ?8,
                 shipping_idr = ?9, tax_percent = ?10, custom_charge_amount = ?11,
                 custom_charge_desc = ?12, grand_total = ?13, created_at = ?14, updated_at = ?15,
                 updated_by = ?16 WHERE id = ?1",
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
                    order.updated_at,
                    order.device_id
                ],
            )
            .expect("update order");
        order.id
    }
}

#[test]
fn a_day_missing_from_the_file_survives_the_import() {
    // Android: day 1, 2, 3. iOS: day 2, 3 only.
    let android = Fixture::new("android-keeps-day1");
    let ios = Fixture::new("ios-sends-day2-3");
    android.insert_order("a-day1", NOW, NOW, "android-a", 10_000, 1);
    android.insert_order("a-day2", NOW + DAY_MS, NOW + DAY_MS, "android-a", 20_000, 1);
    android.insert_order(
        "a-day3",
        NOW + 2 * DAY_MS,
        NOW + 2 * DAY_MS,
        "android-a",
        30_000,
        1,
    );
    ios.insert_order(
        "i-day2",
        NOW + DAY_MS + 3_600_000,
        NOW + DAY_MS + 3_600_000,
        "ios-b",
        21_000,
        2,
    );
    ios.insert_order(
        "i-day3",
        NOW + 2 * DAY_MS + 3_600_000,
        NOW + 2 * DAY_MS + 3_600_000,
        "ios-b",
        31_000,
        2,
    );

    let (written, insert, update) = import(
        &android.path(),
        snapshot(&ios.path(), "ios-b"),
        ConflictPolicy::UpdateIfNewer,
    );

    assert!(written > 0, "the file carried rows to write");
    assert_eq!(update, 0, "no local row is replaced by a brand new uid");
    assert!(insert > 0);
    assert_eq!(
        android.order_count(),
        5,
        "day 1 must survive: {:?}",
        android.orders()
    );
    assert!(android.exists("orders", "uid", "a-day1"));
    assert!(android.exists("orders", "uid", "i-day2"));
    assert!(android.exists("orders", "uid", "i-day3"));
    let dates: Vec<i64> = android.orders().iter().map(|row| row.3).collect();
    assert_eq!(
        dates,
        vec![
            NOW,
            NOW + DAY_MS,
            NOW + DAY_MS + 3_600_000,
            NOW + 2 * DAY_MS,
            NOW + 2 * DAY_MS + 3_600_000
        ],
        "imported orders keep their own date, not the receiver's"
    );
    assert_eq!(
        android.item_count(),
        7,
        "one line for day 1-3 plus two each for iOS orders"
    );
}

#[test]
fn the_same_uid_merges_instead_of_duplicating() {
    let android = Fixture::new("android-uid");
    let ios = Fixture::new("ios-uid");
    let android_id = android.insert_order("shared-uid", NOW, NOW, "android-a", 10_000, 1);
    ios.insert_order("shared-uid", NOW, NOW + 1_000, "ios-b", 15_000, 2);

    let (_, insert, update) = import(
        &android.path(),
        snapshot(&ios.path(), "ios-b"),
        ConflictPolicy::UpdateIfNewer,
    );

    assert_eq!(insert, 0, "the uid already exists");
    assert_eq!(update, 1, "the newer iOS row replaces the local one");
    assert_eq!(
        android.order_count(),
        1,
        "no duplicate row for the same uid"
    );
    let (_, _, total, _, updated_at) = android.orders()[0].clone();
    assert_eq!(total, 15_000, "the newer total wins");
    assert_eq!(updated_at, NOW + 1_000);
    assert_eq!(android_id, android.orders()[0].0, "the local id is kept");
    assert_eq!(android.item_count(), 2, "lines follow the replaced order");
}

#[test]
fn an_older_file_row_does_not_overwrite_a_newer_local_edit() {
    let android = Fixture::new("android-newer");
    let ios = Fixture::new("ios-older");
    let android_id = android.insert_order("shared-uid", NOW, NOW + 5_000, "android-a", 50_000, 1);
    ios.insert_order("shared-uid", NOW, NOW, "ios-b", 10_000, 1);

    let (written, insert, update) = import(
        &android.path(),
        snapshot(&ios.path(), "ios-b"),
        ConflictPolicy::UpdateIfNewer,
    );

    assert_eq!(insert, 0);
    assert_eq!(update, 0, "nothing is written when the local row is newer");
    assert_eq!(written, 0);
    let (id, _, total, _, updated_at) = android.orders()[0].clone();
    assert_eq!(id, android_id);
    assert_eq!(total, 50_000, "the local edit is kept");
    assert_eq!(updated_at, NOW + 5_000);
}

/// A fresh install has every table empty: sending it a snapshot must rebuild
/// the sender's rows exactly, with the same dates and the same line counts.
#[test]
fn a_snapshot_rebuilds_a_brand_new_phone() {
    let sender = Fixture::new("ios-sender-new");
    let fresh = Fixture::new("android-fresh");
    sender.insert_order("i1", NOW, NOW, "ios-b", 11_000, 2);
    sender.insert_order("i2", NOW + DAY_MS, NOW + DAY_MS, "ios-b", 22_000, 3);
    assert_eq!(fresh.order_count(), 0, "the target starts empty");

    let file = snapshot(&sender.path(), "ios-b");
    let (written, insert, update) = import(&fresh.path(), file, ConflictPolicy::UpdateIfNewer);

    assert_eq!(update, 0, "nothing existed to replace");
    assert_eq!(insert, 2);
    assert_eq!(written, 2);
    assert_eq!(fresh.order_count(), 2);
    assert_eq!(fresh.item_count(), 5, "every line travels with its order");
    // Ids are local to each phone; compare everything else.
    let without_ids = |rows: Vec<(i64, String, i64, i64, i64)>| {
        rows.into_iter()
            .map(|(_, name, total, created_at, updated_at)| (name, total, created_at, updated_at))
            .collect::<Vec<_>>()
    };
    assert_eq!(
        without_ids(fresh.orders()),
        without_ids(sender.orders()),
        "dates and totals match the sender"
    );
}

/// Sending the same snapshot twice must not grow the copy: a re-import of an
/// unchanged file is a no-op, which is what a retried upload relies on.
///
/// Both phones hold "Es teh" under a different id, so the second run also
/// proves the name remap is stable: it resolves to the same local id every
/// time instead of inserting a third row.
#[test]
fn importing_the_same_snapshot_twice_changes_nothing() {
    let sender = Fixture::new("ios-sender-repeat");
    let target = Fixture::new("android-repeat");
    target
        .connect()
        .execute(
            "INSERT INTO catalog_products (id, name, subtitle, price, badge_label,
             badge_color1, badge_color2, position, show_in_report, visible_in_order,
             purchase_unit, updated_at, updated_by)
             VALUES ('cat_a', 'Es teh', NULL, 5_000, 'ET', 0, 0, 1, 1, 1, 'pcs', ?1, 'android-a')",
            [NOW - 10 * DAY_MS],
        )
        .expect("target product");
    sender
        .connect()
        .execute(
            "INSERT INTO catalog_products (id, name, subtitle, price, badge_label,
             badge_color1, badge_color2, position, show_in_report, visible_in_order,
             purchase_unit, updated_at, updated_by)
             VALUES ('cat_b', 'Es teh', NULL, 6_000, 'ET', 0, 0, 1, 1, 1, 'pcs', ?1, 'ios-b')",
            [NOW],
        )
        .expect("sender product");
    sender.insert_order("i1", NOW, NOW, "ios-b", 11_000, 2);

    import(
        &target.path(),
        snapshot(&sender.path(), "ios-b"),
        ConflictPolicy::UpdateIfNewer,
    );
    let first = target.orders();

    let (written, _, _) = import(
        &target.path(),
        snapshot(&sender.path(), "ios-b"),
        ConflictPolicy::UpdateIfNewer,
    );

    assert_eq!(written, 0, "identical rows are skipped");
    assert_eq!(target.orders(), first);
    assert_eq!(target.item_count(), 2);
    let products: Vec<(String, i64)> = target
        .connect()
        .prepare("SELECT id, price FROM catalog_products ORDER BY id")
        .expect("prepare")
        .query_map([], |row| Ok((row.get(0)?, row.get(1)?)))
        .expect("query")
        .collect::<Result<_, _>>()
        .expect("collect");
    assert_eq!(
        products,
        vec![("cat_a".to_string(), 6_000)],
        "one merged product, resolved to the same local id twice"
    );
}

/// A snapshot rewrites a file product id to the local id of the same name.
#[test]
fn a_product_added_on_both_phones_does_not_duplicate() {
    let android = Fixture::new("android-catalog-dup");
    let ios = Fixture::new("ios-catalog-dup");
    let connection = android.connect();
    connection
        .execute(
            "INSERT INTO catalog_products (id, name, subtitle, price, badge_label,
             badge_color1, badge_color2, position, show_in_report, visible_in_order,
             purchase_unit, updated_at, updated_by)
             VALUES ('cat_a', 'Es teh', NULL, 5_000, 'ET', 0, 0, 1, 1, 1, 'pcs', ?1, 'android-a')",
            [NOW - 10 * DAY_MS],
        )
        .expect("android product");
    let ios_connection = ios.connect();
    ios_connection
        .execute(
            "INSERT INTO catalog_products (id, name, subtitle, price, badge_label,
             badge_color1, badge_color2, position, show_in_report, visible_in_order,
             purchase_unit, updated_at, updated_by)
             VALUES ('cat_b', '  ES   TEH ', NULL, 6_000, 'ET', 0, 0, 1, 1, 1, 'pcs', ?1, 'ios-b')",
            [NOW],
        )
        .expect("ios product");
    ios.insert_order("o1", NOW, NOW, "ios-b", 6_000, 1);
    ios_connection
        .execute(
            "UPDATE order_items SET product_id = 'cat_b' WHERE order_id IN (SELECT id FROM orders)",
            [],
        )
        .expect("point the line at the ios product");

    let (_, insert, _) = import(
        &android.path(),
        snapshot(&ios.path(), "ios-b"),
        ConflictPolicy::UpdateIfNewer,
    );

    assert_eq!(
        insert, 1,
        "the catalogue row is a match, only the order is new"
    );
    let products: Vec<(String, String, i64)> = android
        .connect()
        .prepare("SELECT id, name, price FROM catalog_products ORDER BY position, id")
        .expect("prepare")
        .query_map([], |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)))
        .expect("query")
        .collect::<Result<_, _>>()
        .expect("collect");
    assert_eq!(products.len(), 1, "one shelf item, not two: {products:?}");
    assert_eq!(products[0].0, "cat_a", "the local id is kept");
    assert_eq!(products[0].2, 6_000, "the newer price wins");
    let product_id: String = android
        .connect()
        .query_row("SELECT product_id FROM order_items LIMIT 1", [], |row| {
            row.get(0)
        })
        .expect("item product");
    assert_eq!(product_id, "cat_a", "the receipt line follows the local id");
}

/// A payment method added on two phones merges the same way as a product.
#[test]
fn a_payment_method_added_on_both_phones_does_not_duplicate() {
    let android = Fixture::new("android-pay-dup");
    let ios = Fixture::new("ios-pay-dup");
    android
        .connect()
        .execute(
            "INSERT INTO payment_methods (id, name, position, updated_at, updated_by)
             VALUES ('pay_a', 'QRIS', 1, ?1, 'android-a')",
            [NOW - 10 * DAY_MS],
        )
        .expect("android method");
    ios.connect()
        .execute(
            "INSERT INTO payment_methods (id, name, position, updated_at, updated_by)
             VALUES ('pay_b', 'qris ', 1, ?1, 'ios-b')",
            [NOW],
        )
        .expect("ios method");

    let (_, insert, _) = import(
        &android.path(),
        snapshot(&ios.path(), "ios-b"),
        ConflictPolicy::UpdateIfNewer,
    );

    assert_eq!(insert, 0, "the method matched, nothing new is written");
    let ids: Vec<String> = android
        .connect()
        .prepare("SELECT id FROM payment_methods")
        .expect("prepare")
        .query_map([], |row| row.get(0))
        .expect("query")
        .collect::<Result<_, _>>()
        .expect("collect");
    assert_eq!(ids, vec!["pay_a".to_string()], "one method, not two");
}

/// A period export is a share of one window, so it must not delete rows from
/// another window; a deletion inside the window still travels with it.
#[test]
fn a_period_export_carries_only_the_deletions_of_its_own_window() {
    let source = Fixture::new("period-no-tombstone");
    source.insert_order("a1", NOW, NOW, "android-a", 10_000, 1);
    let connection = source.connect();
    connection
        .execute(
            "INSERT INTO sync_tombstones (table_name, row_key, deleted_at, device_id)
             VALUES ('orders', 'old-uid', 1_600_000_000_000, 'android-a')",
            [],
        )
        .expect("tombstone outside the window");
    connection
        .execute(
            "INSERT INTO sync_tombstones (table_name, row_key, deleted_at, device_id)
             VALUES ('orders', 'today-uid', ?1, 'android-a')",
            [NOW + 1_000],
        )
        .expect("tombstone inside the window");
    drop(connection);

    let mut out = Vec::new();
    export_data(
        &ExportOptions {
            db_path: source.path(),
            period: ReportPeriod {
                preset: ReportPreset::Today,
                start_epoch_day: None,
                end_epoch_day: None,
                zone_id: "Asia/Makassar".to_string(),
                now_millis: NOW,
            },
            hidden_product_ids: Vec::new(),
            jsonl: true,
            include_logo: false,
            include_device_settings: false,
            include_camera_config: false,
            app_version: "test".to_string(),
            now_millis: NOW,
            device_id: "android-a".to_string(),
        },
        &mut out,
        &CancelToken::new(),
    )
    .expect("period export");

    let text = String::from_utf8(out).expect("utf8");
    assert!(
        !text.contains("old-uid"),
        "a \"today only\" file must not delete older rows on the receiver"
    );
    assert!(
        text.contains("today-uid"),
        "a deletion inside the window travels with the file"
    );
    assert!(
        text.contains("\"type\":\"order\""),
        "the row itself still travels"
    );
}

#[test]
fn a_round_trip_keeps_both_devices_identical() {
    let android = Fixture::new("android-round");
    let ios = Fixture::new("ios-round");
    android.insert_order("a1", NOW, NOW, "android-a", 10_000, 1);
    android.insert_order("a2", NOW + DAY_MS, NOW + DAY_MS, "android-a", 20_000, 1);
    ios.insert_order(
        "i1",
        NOW + DAY_MS + 60_000,
        NOW + DAY_MS + 60_000,
        "ios-b",
        21_000,
        1,
    );
    ios.insert_order("i2", NOW + 2 * DAY_MS, NOW + 2 * DAY_MS, "ios-b", 30_000, 1);

    import(
        &android.path(),
        snapshot(&ios.path(), "ios-b"),
        ConflictPolicy::UpdateIfNewer,
    );
    import(
        &ios.path(),
        snapshot(&android.path(), "android-a"),
        ConflictPolicy::UpdateIfNewer,
    );

    let android_rows: Vec<(String, i64, i64)> = android
        .orders()
        .into_iter()
        .map(|(_, name, total, created_at, _)| (name, total, created_at))
        .collect();
    let ios_rows: Vec<(String, i64, i64)> = ios
        .orders()
        .into_iter()
        .map(|(_, name, total, created_at, _)| (name, total, created_at))
        .collect();

    assert_eq!(android_rows.len(), 4);
    assert_eq!(
        android_rows, ios_rows,
        "after both directions both phones hold the same orders"
    );
}

#[test]
fn the_all_preset_still_hits_the_report_range_cap() {
    // Why the LAN sender must use `export_changes(0)` for a full backup: the
    // period-based export keeps the 366-day report cap, and `All` starts in 1970.
    let source = Fixture::new("all-preset-cap");
    source.insert_order("a1", NOW, NOW, "android-a", 10_000, 1);
    let mut out = Vec::new();
    let error = export_data(
        &ExportOptions {
            db_path: source.path(),
            period: ReportPeriod {
                preset: ReportPreset::All,
                start_epoch_day: None,
                end_epoch_day: None,
                zone_id: "Asia/Makassar".to_string(),
                now_millis: NOW,
            },
            hidden_product_ids: Vec::new(),
            jsonl: true,
            include_logo: false,
            include_device_settings: false,
            include_camera_config: false,
            app_version: "test".to_string(),
            now_millis: NOW,
            device_id: "android-a".to_string(),
        },
        &mut out,
        &CancelToken::new(),
    )
    .expect_err("All is outside the report cap");

    assert!(
        matches!(
            error,
            report_engine::transfer::TransferError::RangeTooLong { .. }
        ),
        "unexpected error: {error:?}"
    );
    assert!(out.is_empty(), "nothing is written before the range check");
}
