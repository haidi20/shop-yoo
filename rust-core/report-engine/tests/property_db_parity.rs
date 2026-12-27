//! Property/differential test: the read-only Room path must match the exact
//! in-memory accumulators for every generated window and dirty dataset.
//!
//! `proptest` uses shrinking, so a failure is reduced to the smallest useful
//! order/item set before the test reports it. The SQLite fixture is built from
//! the exported Room schema rather than a hand-written approximation.

use std::collections::BTreeSet;
use std::path::PathBuf;
use std::sync::atomic::{AtomicU64, Ordering};
use std::sync::OnceLock;

use proptest::prelude::*;
use report_engine::{
    parse_zone, summarize_from_db_bounds, PeriodBounds, ProductsAccumulator, ReportItemInput,
    ReportOrderInput, TransactionsAccumulator,
};
use rusqlite::Connection;
use serde_json::Value;

const NOW: i64 = 1_797_681_600_000;
const HOUR_MS: i64 = 3_600_000;
const DAY_MS: i64 = 86_400_000;
const ROOM_SCHEMA_VERSION: i32 = 17;
const ZONES: [&str; 5] = [
    "UTC",
    "Asia/Makassar",
    "America/New_York",
    "Europe/London",
    "Australia/Lord_Howe",
];
const PRODUCT_IDS: [&str; 4] = ["", "p1", "p2", "p3"];

static NEXT_FIXTURE: AtomicU64 = AtomicU64::new(1);

#[derive(Debug, Clone)]
struct ItemSpec {
    product_index: usize,
    name: String,
    badge: String,
    price: i64,
    qty: u32,
}

#[derive(Debug, Clone)]
struct OrderSpec {
    timestamp_slot: usize,
    total: i64,
    customer: String,
    items: Vec<ItemSpec>,
}

#[derive(Debug, Clone)]
struct Case {
    zone_index: usize,
    start_offset_days: i64,
    start_hour: i64,
    span_millis: i64,
    orders: Vec<OrderSpec>,
    hidden_mask: u8,
}

struct Fixture {
    path: PathBuf,
}

impl Fixture {
    fn new(label: &str) -> Self {
        let sequence = NEXT_FIXTURE.fetch_add(1, Ordering::Relaxed);
        let path = std::env::temp_dir().join(format!(
            "report-property-{label}-{}-{sequence}.sqlite",
            std::process::id()
        ));
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
        Self { path }
    }

    fn create(&self) -> Connection {
        let connection = Connection::open(&self.path).expect("open property fixture");
        connection
            .execute_batch("PRAGMA journal_mode = WAL; PRAGMA foreign_keys = ON;")
            .expect("pragmas");
        for statement in room_table_ddl() {
            connection
                .execute_batch(statement)
                .expect("create Room table");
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

fn room_table_ddl() -> &'static [String] {
    static DDL: OnceLock<Vec<String>> = OnceLock::new();
    DDL.get_or_init(|| {
        let schema: Value = serde_json::from_str(include_str!(
            "../../../android/core/database/schemas/id.warung.monitor.core.database.MonitorDatabase/17.json"
        ))
        .expect("Room schema JSON");
        let entities = schema["database"]["entities"]
            .as_array()
            .expect("Room entities");
        ["orders", "order_items"]
            .into_iter()
            .map(|table| {
                let entity = entities
                    .iter()
                    .find(|entity| entity["tableName"].as_str() == Some(table))
                    .expect("Room table in schema");
                entity["createSql"]
                    .as_str()
                    .expect("createSql")
                    .replace("${TABLE_NAME}", table)
            })
            .collect()
    })
    .as_slice()
}

fn insert_orders(connection: &Connection, orders: &[ReportOrderInput]) {
    connection
        .execute_batch("BEGIN IMMEDIATE")
        .expect("begin insert");
    for order in orders {
        connection
            .execute(
                "INSERT INTO orders (
                    id, customer_name, customer_phone, date_text, mode,
                    payment_method, instructions, discount_percent, shipping_idr,
                    tax_percent, custom_charge_amount, custom_charge_desc,
                    grand_total, created_at, updated_at
                 ) VALUES (?1, ?2, '', '', 'CatalogOrder', ?3, '', '', '', '', '', '', ?4, ?5, ?5)",
                rusqlite::params![
                    order.id,
                    order.customer_name,
                    order.payment_method,
                    order.grand_total,
                    order.created_at,
                ],
            )
            .expect("insert order");
        for (position, item) in order.items.iter().enumerate() {
            connection
                .execute(
                    "INSERT INTO order_items (
                        order_id, product_id, name, subtitle, price, qty,
                        badge_label, position
                     ) VALUES (?1, ?2, ?3, NULL, ?4, ?5, ?6, ?7)",
                    rusqlite::params![
                        order.id,
                        item.product_id,
                        item.name,
                        item.unit_price,
                        i64::from(item.qty),
                        item.badge_label,
                        position as i64,
                    ],
                )
                .expect("insert item");
        }
    }
    connection.execute_batch("COMMIT").expect("commit insert");
}

fn item_strategy() -> impl Strategy<Value = ItemSpec> {
    (
        0usize..PRODUCT_IDS.len(),
        prop_oneof![Just("Pempek"), Just("  Pempek  "), Just("Pemsoy"), Just(""),],
        prop_oneof![Just("PB"), Just("PS"), Just("")],
        0i64..=50_000,
        0u32..=5,
    )
        .prop_map(|(product_index, name, badge, price, qty)| ItemSpec {
            product_index,
            name: name.to_string(),
            badge: badge.to_string(),
            price,
            qty,
        })
}

fn order_strategy() -> impl Strategy<Value = OrderSpec> {
    (
        0usize..8,
        0i64..=500_000,
        prop_oneof![Just("Pelanggan"), Just("  Ani  "), Just("")],
        prop::collection::vec(item_strategy(), 0..=3),
    )
        .prop_map(|(timestamp_slot, total, customer, items)| OrderSpec {
            timestamp_slot,
            total,
            customer: customer.to_string(),
            items,
        })
}

fn case_strategy() -> impl Strategy<Value = Case> {
    (
        0usize..ZONES.len(),
        -365i64..=365,
        0i64..24,
        0i64..=366 * DAY_MS,
        prop::collection::vec(order_strategy(), 0..=20),
        0u8..16,
    )
        .prop_map(
            |(zone_index, start_offset_days, start_hour, span_millis, orders, hidden_mask)| Case {
                zone_index,
                start_offset_days,
                start_hour,
                span_millis,
                orders,
                hidden_mask,
            },
        )
}

proptest! {
    #![proptest_config(ProptestConfig {
        cases: 512,
        max_shrink_iters: 4_096,
        .. ProptestConfig::default()
    })]

    #[test]
    fn sqlite_summary_matches_exact_in_memory_aggregation(case in case_strategy()) {
        let zone_id = ZONES[case.zone_index].to_string();
        let start = NOW
            + case.start_offset_days * DAY_MS
            + case.start_hour * HOUR_MS;
        let end = start.saturating_add(case.span_millis);
        let bounds = PeriodBounds {
            start_millis: start,
            end_millis: end,
            zone_id: zone_id.clone(),
        };

        let hidden: BTreeSet<String> = PRODUCT_IDS
            .iter()
            .enumerate()
            .filter(|(index, _)| case.hidden_mask & (1 << index) != 0)
            .map(|(_, product_id)| (*product_id).to_string())
            .collect();
        let timestamps = [
            start.saturating_sub(1),
            start,
            start.saturating_add(1),
            start + (end.saturating_sub(start) / 2),
            end.saturating_sub(1),
            end,
            end.saturating_add(1),
            end.saturating_add(DAY_MS),
        ];

        let orders: Vec<ReportOrderInput> = case
            .orders
            .into_iter()
            .enumerate()
            .map(|(index, spec)| {
                let id = index as i64 + 1;
                let items = spec
                    .items
                    .into_iter()
                    .map(|item| {
                        let product_id = PRODUCT_IDS[item.product_index].to_string();
                        ReportItemInput {
                            visible: !hidden.contains(&product_id),
                            product_id,
                            name: item.name,
                            badge_label: item.badge,
                            unit_price: item.price,
                            qty: item.qty,
                        }
                    })
                    .collect();
                ReportOrderInput {
                    id,
                    created_at: timestamps[spec.timestamp_slot],
                    grand_total: spec.total,
                    customer_name: spec.customer,
                    payment_method: "Tunai".to_string(),
                    items,
                }
            })
            .collect();

        let zone = parse_zone(&zone_id).expect("generated zone");
        let mut transactions =
            TransactionsAccumulator::with_bounds(zone, bounds.clone(), None);
        let mut products = ProductsAccumulator::with_bounds(bounds.clone(), None, None);
        for order in &orders {
            transactions.push(order).expect("oracle transaction");
            products.push(order).expect("oracle product");
        }
        let expected_transactions = transactions.finish();
        let expected_products = products.finish().expect("oracle products");
        let expected_scanned = orders
            .iter()
            .filter(|order| {
                order.created_at >= bounds.start_millis
                    && order.created_at < bounds.end_millis
            })
            .count() as u64;

        let fixture = Fixture::new("parity");
        let connection = fixture.create();
        insert_orders(&connection, &orders);
        drop(connection);
        let hidden_ids: Vec<String> = hidden.into_iter().collect();
        let actual = summarize_from_db_bounds(&fixture.path, &bounds, &hidden_ids)
            .expect("database summary");

        prop_assert_eq!(actual.scanned_orders, expected_scanned);
        prop_assert_eq!(
            actual.transactions.order_count as u64,
            actual.scanned_orders,
            "every scanned order must be counted once"
        );
        prop_assert_eq!(actual.transactions, expected_transactions);
        prop_assert_eq!(actual.products, expected_products);
    }
}
