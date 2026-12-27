//! Host-side end-to-end check of the database-to-Rust leg.
//!
//! The fixture is created from the actual exported Room schema, written like
//! the app does (WAL + `user_version = 17`), then read through the public Rust
//! report API. The dataset crosses `PAGE_SIZE`, includes half-open boundary
//! rows, and hides one product from the Products tab.

use std::path::PathBuf;
use std::sync::OnceLock;

use chrono::NaiveDate;
use report_engine::{
    date_to_epoch_day, period_bounds, summarize_from_db, summarize_from_db_bounds, ReportPeriod,
    ReportPreset, ORDERS_PAGE_SQL, PAGE_SIZE, TRANSACTION_ROW_LIMIT,
};
use rusqlite::Connection;
use serde_json::Value;

const DAY_MS: i64 = 86_400_000;
const ROOM_SCHEMA_VERSION: i32 = 17;

struct RoomDdl {
    tables: Vec<String>,
    indexes: Vec<String>,
}

struct Fixture {
    path: PathBuf,
}

impl Fixture {
    fn new() -> Self {
        let path = std::env::temp_dir().join(format!(
            "report-room-schema-e2e-{}.sqlite",
            std::process::id()
        ));
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
        Self { path }
    }

    fn create(&self) -> Connection {
        let connection = Connection::open(&self.path).expect("open Room fixture");
        connection
            .execute_batch("PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON;")
            .expect("pragmas");
        for statement in &room_ddl().tables {
            connection.execute_batch(statement).expect("create table");
        }
        for statement in &room_ddl().indexes {
            connection.execute_batch(statement).expect("create index");
        }
        connection
            .pragma_update(None, "user_version", ROOM_SCHEMA_VERSION)
            .expect("user_version");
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

fn room_ddl() -> &'static RoomDdl {
    static DDL: OnceLock<RoomDdl> = OnceLock::new();
    DDL.get_or_init(|| {
        let schema: Value = serde_json::from_str(include_str!(
            "../../../android/core/database/schemas/id.warung.monitor.core.database.MonitorDatabase/17.json"
        ))
        .expect("Room schema JSON");
        let entities = schema["database"]["entities"]
            .as_array()
            .expect("Room entities");
        let mut tables = Vec::new();
        let mut indexes = Vec::new();
        for table in ["orders", "order_items"] {
            let entity = entities
                .iter()
                .find(|entity| entity["tableName"].as_str() == Some(table))
                .expect("Room table in schema");
            tables.push(
                entity["createSql"]
                    .as_str()
                    .expect("createSql")
                    .replace("${TABLE_NAME}", table),
            );
            for index in entity["indices"].as_array().expect("indices") {
                indexes.push(
                    index["createSql"]
                        .as_str()
                        .expect("index createSql")
                        .replace("${TABLE_NAME}", table),
                );
            }
        }
        RoomDdl { tables, indexes }
    })
}

fn insert_order(connection: &Connection, id: i64, created_at: i64, total: i64) {
    connection
        .execute(
            "INSERT INTO orders (
                id, customer_name, customer_phone, date_text, mode,
                payment_method, instructions, discount_percent, shipping_idr,
                tax_percent, custom_charge_amount, custom_charge_desc,
                grand_total, created_at, updated_at
             ) VALUES (?1, ?2, '628111', '', 'CatalogOrder', 'Tunai', '', '', '', '', '', '', ?3, ?4, ?4)",
            rusqlite::params![id, format!("Pelanggan {id}"), total, created_at],
        )
        .expect("insert order");
    for (position, (product_id, name, price, qty)) in [
        ("p1", "Pempek bulat", 10_000, 1),
        ("p2", "Pemsoy", 5_000, 2),
    ]
    .into_iter()
    .enumerate()
    {
        connection
            .execute(
                "INSERT INTO order_items (
                    order_id, product_id, name, subtitle, price, qty,
                    badge_label, position
                 ) VALUES (?1, ?2, ?3, NULL, ?4, ?5, ?6, ?7)",
                rusqlite::params![
                    id,
                    product_id,
                    name,
                    price,
                    qty,
                    if product_id == "p1" { "PB" } else { "PS" },
                    position as i64,
                ],
            )
            .expect("insert item");
    }
}

#[test]
fn room_schema_database_reaches_rust_with_paging_and_hidden_product() {
    let period = ReportPeriod {
        preset: ReportPreset::Range,
        start_epoch_day: Some(date_to_epoch_day(
            NaiveDate::from_ymd_opt(2026, 12, 1).expect("start date"),
        )),
        end_epoch_day: Some(date_to_epoch_day(
            NaiveDate::from_ymd_opt(2026, 12, 31).expect("end date"),
        )),
        zone_id: "Asia/Makassar".to_string(),
        now_millis: 1_797_681_600_000,
    };
    let bounds = period_bounds(&period).expect("period bounds");
    let fixture = Fixture::new();
    let connection = fixture.create();

    connection
        .execute_batch("BEGIN IMMEDIATE")
        .expect("begin fixture transaction");
    insert_order(&connection, 1, bounds.start_millis - 1, 999_000);
    for id in 2..=502 {
        let created_at = if id == 2 {
            bounds.start_millis
        } else if id == 502 {
            bounds.end_millis - 1
        } else {
            bounds.start_millis + (id - 2) * 3_600_000
        };
        insert_order(&connection, id, created_at, 30_000);
    }
    insert_order(&connection, 503, bounds.end_millis, 999_000);
    connection
        .execute_batch("COMMIT")
        .expect("commit fixture transaction");

    let plan: Vec<String> = connection
        .prepare(&format!("EXPLAIN QUERY PLAN {ORDERS_PAGE_SQL}"))
        .expect("explain page SQL")
        .query_map(
            rusqlite::params![
                bounds.start_millis,
                bounds.end_millis,
                i64::MAX,
                i64::MAX,
                PAGE_SIZE,
            ],
            |row| row.get::<_, String>(3),
        )
        .expect("query plan")
        .collect::<Result<_, _>>()
        .expect("plan rows");
    assert!(
        plan.iter()
            .any(|detail| detail.contains("index_orders_created_at_id")),
        "Room index must be used: {plan:?}"
    );
    drop(connection);

    let hidden = vec!["p2".to_string()];
    let by_bounds = summarize_from_db_bounds(&fixture.path, &bounds, &hidden)
        .expect("summary from caller bounds");
    let by_period =
        summarize_from_db(&fixture.path, &period, &hidden).expect("summary from period");

    assert_eq!(by_bounds, by_period, "both public paths must agree");
    assert_eq!(by_bounds.scanned_orders, 501);
    assert_eq!(by_bounds.transactions.order_count, 501);
    assert_eq!(by_bounds.transactions.revenue, 15_030_000);
    assert_eq!(by_bounds.transactions.average, 30_000);
    assert_eq!(by_bounds.transactions.rows.len(), TRANSACTION_ROW_LIMIT);
    assert!(by_bounds.transactions.rows_truncated);
    assert_eq!(by_bounds.transactions.rows[0].id, 502);
    assert_eq!(by_bounds.transactions.rows[0].item_count, 3);
    assert_eq!(
        by_bounds.transactions.rows.last().expect("last row").id,
        303
    );
    assert_eq!(
        by_bounds
            .transactions
            .daily
            .iter()
            .map(|day| day.order_count)
            .sum::<u32>(),
        501
    );
    assert!(by_bounds
        .transactions
        .daily
        .iter()
        .any(|day| day.date == "2026-12-01"));
    assert!(by_bounds
        .transactions
        .daily
        .iter()
        .any(|day| day.date == "2026-12-31"));

    assert_eq!(by_bounds.products.total_qty, 501);
    assert_eq!(by_bounds.products.revenue, 5_010_000);
    assert_eq!(by_bounds.products.unique_products, 1);
    assert!(!by_bounds.products.products_truncated);
    let product = by_bounds.products.rows.first().expect("one product");
    assert_eq!(product.key, "id:p1");
    assert_eq!(product.name, "Pempek bulat");
    assert_eq!(product.qty, 501);
    assert_eq!(product.revenue, 5_010_000);

    let span = bounds.end_millis - bounds.start_millis;
    assert_eq!(span, 31 * DAY_MS);
}
