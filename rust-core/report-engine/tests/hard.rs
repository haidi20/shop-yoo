//! Hard tests for the read-only database report path.
//!
//! Follows `docs/report-rust-db-test-plan.md` section 11. Heavy scenarios are
//! `#[ignore]` so the daily gate stays light; run them by name, one at a time,
//! with `--test-threads=1` because they measure a process-wide allocator:
//!
//! ```powershell
//! cargo test --release -p report-engine --test hard -- --ignored --test-threads=1
//! ```
//!
//! Fixtures live in `temp_dir`, are deleted by `Fixture::drop`, and are never
//! committed.

use std::alloc::{GlobalAlloc, Layout, System};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::Mutex;
use std::time::{Duration, Instant};

use report_engine::{
    items_sql, summarize_from_db, summarize_from_db_with_page_budget, summarize_products,
    summarize_transactions, ReportError, ReportItemInput, ReportOrderInput, ReportPeriod,
    ReportPreset, MAX_PAGES, MAX_SCHEMA, ORDERS_PAGE_SQL, PAGE_SIZE, PRODUCT_GROUP_LIMIT,
    TRANSACTION_ROW_LIMIT,
};
use rusqlite::Connection;

/// Fixed clock: 19 Dec 2026 12:00 UTC, so bounds stay reproducible.
const NOW: i64 = 1_797_681_600_000;
const VERSION: i32 = 17;
const DAY_MS: i64 = 86_400_000;
/// Budget from the test plan section 5.
const MEMORY_BUDGET: usize = 20 * 1_048_576;

struct CountingAllocator;

static LIVE: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);

unsafe impl GlobalAlloc for CountingAllocator {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let pointer = System.alloc(layout);
        if !pointer.is_null() {
            let live = LIVE.fetch_add(layout.size(), Ordering::Relaxed) + layout.size();
            PEAK.fetch_max(live, Ordering::Relaxed);
        }
        pointer
    }

    unsafe fn dealloc(&self, pointer: *mut u8, layout: Layout) {
        System.dealloc(pointer, layout);
        LIVE.fetch_sub(layout.size(), Ordering::Relaxed);
    }
}

#[global_allocator]
static ALLOCATOR: CountingAllocator = CountingAllocator;

/// Measured tests share the allocator, so only one runs at a time.
static MEASURE: Mutex<()> = Mutex::new(());

fn measured<T>(operation: impl FnOnce() -> T) -> (T, usize, Duration) {
    let _guard = MEASURE.lock().unwrap_or_else(|poison| poison.into_inner());
    PEAK.store(LIVE.load(Ordering::Relaxed), Ordering::Relaxed);
    let start = Instant::now();
    let value = operation();
    let elapsed = start.elapsed();
    (value, PEAK.load(Ordering::Relaxed), elapsed)
}

fn megabyte(bytes: usize) -> f64 {
    bytes as f64 / 1_048_576.0
}

fn all_period(zone: &str) -> ReportPeriod {
    ReportPeriod {
        preset: ReportPreset::Range,
        start_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2026, 1, 1).expect("date"),
        )),
        end_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2026, 12, 31).expect("date"),
        )),
        zone_id: zone.to_string(),
        now_millis: NOW,
    }
}

/// One generated database file, deleted on drop.
struct Fixture {
    path: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let path = std::env::temp_dir().join(format!(
            "report-hard-test-{name}-{}.sqlite",
            std::process::id()
        ));
        Self::at(path)
    }

    fn at(path: PathBuf) -> Self {
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
        Self { path }
    }

    fn open(&self) -> Connection {
        Connection::open(&self.path).expect("open fixture")
    }

    fn create(&self, options: &Generate) -> Connection {
        let connection = self.open();
        create_schema(&connection, options);
        seed(&connection, options);
        connection
            .pragma_update(None, "user_version", VERSION)
            .expect("user_version");
        connection
    }

    fn wal_size(&self) -> u64 {
        std::fs::metadata(format!("{}-wal", self.path.display()))
            .map(|meta| meta.len())
            .unwrap_or(0)
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", self.path.display()));
        }
    }
}

/// Knobs of a generated fixture.
struct Generate {
    orders: i64,
    items_per_order: u32,
    products: i64,
    days: i64,
    with_index: bool,
    wal: bool,
    same_millis: bool,
}

impl Default for Generate {
    fn default() -> Self {
        Self {
            orders: 1_000,
            items_per_order: 2,
            products: 20,
            days: 30,
            with_index: true,
            wal: true,
            same_millis: false,
        }
    }
}

fn create_schema(connection: &Connection, options: &Generate) {
    if options.wal {
        connection
            .execute_batch("PRAGMA journal_mode = WAL; PRAGMA synchronous = OFF;")
            .expect("wal");
    }
    connection
        .execute_batch(
            "CREATE TABLE orders (
                 id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                 customer_name TEXT NOT NULL,
                 customer_phone TEXT NOT NULL,
                 date_text TEXT NOT NULL,
                 mode TEXT NOT NULL,
                 payment_method TEXT NOT NULL,
                 instructions TEXT NOT NULL,
                 discount_percent TEXT NOT NULL,
                 shipping_idr TEXT NOT NULL,
                 tax_percent TEXT NOT NULL,
                 custom_charge_amount TEXT NOT NULL,
                 custom_charge_desc TEXT NOT NULL,
                 grand_total INTEGER NOT NULL,
                 created_at INTEGER NOT NULL,
                 updated_at INTEGER NOT NULL
             );
             CREATE TABLE order_items (
                 id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                 order_id INTEGER NOT NULL,
                 product_id TEXT NOT NULL,
                 name TEXT NOT NULL,
                 subtitle TEXT,
                 price INTEGER NOT NULL,
                 qty INTEGER NOT NULL,
                 badge_label TEXT NOT NULL,
                 position INTEGER NOT NULL,
                 FOREIGN KEY(order_id) REFERENCES orders(id)
                     ON UPDATE NO ACTION ON DELETE CASCADE
             );",
        )
        .expect("schema");
    if options.with_index {
        connection
            .execute_batch(
                "CREATE INDEX index_orders_updated_at ON orders (updated_at);
                 CREATE INDEX index_orders_created_at_id ON orders (created_at, id);
                 CREATE INDEX index_order_items_order_id ON order_items (order_id);",
            )
            .expect("indexes");
    }
}

fn seed(connection: &Connection, options: &Generate) {
    let span = options.days.max(1) * DAY_MS;
    let start = NOW - span;
    connection.execute_batch("BEGIN IMMEDIATE").expect("begin");
    {
        let mut order_statement = connection
            .prepare(
                "INSERT INTO orders (customer_name, customer_phone, date_text, mode, \
                 payment_method, instructions, discount_percent, shipping_idr, tax_percent, \
                 custom_charge_amount, custom_charge_desc, grand_total, created_at, updated_at) \
                 VALUES ('Pelanggan', '0812', '19 Des 2026', 'CatalogOrder', 'Tunai', '', '', '', \
                 '', '', '', ?1, ?2, ?2)",
            )
            .expect("order statement");
        let mut item_statement = connection
            .prepare(
                "INSERT INTO order_items (order_id, product_id, name, subtitle, price, qty, \
                 badge_label, position) VALUES (?1, ?2, ?3, NULL, ?4, ?5, 'PB', ?6)",
            )
            .expect("item statement");
        for id in 1..=options.orders {
            let created_at = if options.same_millis {
                start
            } else {
                start + (id * span / options.orders.max(1))
            };
            order_statement
                .execute(rusqlite::params![10_000 + (id % 7) * 1_000, created_at])
                .expect("order");
            for position in 0..options.items_per_order {
                let product = (id + i64::from(position)) % options.products.max(1) + 1;
                item_statement
                    .execute(rusqlite::params![
                        id,
                        product.to_string(),
                        format!("Produk {product}"),
                        5_000 + product * 100,
                        1 + (position as i64 % 3),
                        position
                    ])
                    .expect("item");
            }
        }
    }
    connection.execute_batch("COMMIT").expect("commit");
}

fn insert_order(connection: &Connection, id: i64, created_at: i64, total: i64) {
    connection
        .execute(
            "INSERT INTO orders (id, customer_name, customer_phone, date_text, mode, \
             payment_method, instructions, discount_percent, shipping_idr, tax_percent, \
             custom_charge_amount, custom_charge_desc, grand_total, created_at, updated_at) \
             VALUES (?1, 'Uji', '0812', '19 Des 2026', 'CatalogOrder', 'Tunai', '', '', '', \
             '', '', '', ?2, ?3, ?3)",
            rusqlite::params![id, total, created_at],
        )
        .expect("order");
}

fn insert_item(connection: &Connection, order_id: i64, product_id: &str, price: i64, qty: i64) {
    connection
        .execute(
            "INSERT INTO order_items (order_id, product_id, name, subtitle, price, qty, \
             badge_label, position) VALUES (?1, ?2, ?3, NULL, ?4, ?5, 'PB', 0)",
            rusqlite::params![
                order_id,
                product_id,
                format!("Produk {product_id}"),
                price,
                qty
            ],
        )
        .expect("item");
}

fn legacy_orders(connection: &Connection) -> Vec<ReportOrderInput> {
    let mut order_statement = connection
        .prepare("SELECT id, created_at, grand_total, customer_name, payment_method FROM orders")
        .expect("orders");
    let orders = order_statement
        .query_map([], |row| {
            Ok(ReportOrderInput {
                id: row.get(0)?,
                created_at: row.get(1)?,
                grand_total: row.get(2)?,
                customer_name: row.get(3)?,
                payment_method: row.get(4)?,
                items: Vec::new(),
            })
        })
        .expect("map")
        .collect::<Result<Vec<_>, _>>()
        .expect("rows");
    let mut item_statement = connection
        .prepare("SELECT order_id, product_id, name, badge_label, price, qty FROM order_items")
        .expect("items");
    let mut rows = item_statement.query([]).expect("query");
    let mut by_id: std::collections::HashMap<i64, usize> = std::collections::HashMap::new();
    for (index, order) in orders.iter().enumerate() {
        by_id.insert(order.id, index);
    }
    let mut orders = orders;
    while let Some(row) = rows.next().expect("next") {
        let order_id: i64 = row.get(0).expect("order_id");
        if let Some(index) = by_id.get(&order_id) {
            orders[*index].items.push(ReportItemInput {
                product_id: row.get(1).expect("product_id"),
                name: row.get(2).expect("name"),
                badge_label: row.get(3).expect("badge"),
                unit_price: row.get(4).expect("price"),
                qty: u32::try_from(row.get::<_, i64>(5).expect("qty")).unwrap_or(0),
                visible: true,
            });
        }
    }
    orders
}

fn explain(connection: &Connection, sql: &str, params: &[i64]) -> Vec<String> {
    let mut statement = connection
        .prepare(&format!("EXPLAIN QUERY PLAN {sql}"))
        .expect("explain");
    let details = statement
        .query_map(rusqlite::params_from_iter(params.iter()), |row| {
            row.get::<_, String>(3)
        })
        .expect("plan")
        .collect::<Result<Vec<_>, _>>()
        .expect("details");
    details
}

#[test]
fn query_plan_uses_the_keyset_and_item_indexes() {
    let fixture = Fixture::new("plan");
    let connection = fixture.create(&Generate::default());
    let plan = explain(
        &connection,
        ORDERS_PAGE_SQL,
        &[0, NOW, i64::MAX, i64::MAX, PAGE_SIZE],
    );
    assert!(
        plan.iter()
            .any(|detail| detail.contains("index_orders_created_at_id")),
        "orders page must use the keyset index: {plan:?}"
    );
    assert!(
        !plan.iter().any(|detail| detail.starts_with("SCAN orders")),
        "orders page must not scan the table: {plan:?}"
    );
    let item_plan = explain(&connection, &items_sql(3), &[1, 2, 3]);
    assert!(
        item_plan
            .iter()
            .any(|detail| detail.contains("index_order_items_order_id")),
        "items must use order_id index: {item_plan:?}"
    );
}

#[test]
#[ignore = "200k orders; run manually to compare indexed vs unindexed"]
fn without_index_it_still_works_and_is_slower() {
    let orders = 200_000;
    let indexed = Fixture::new("indexed");
    let connection = indexed.create(&Generate {
        orders,
        ..Generate::default()
    });
    drop(connection);
    let unindexed = Fixture::new("unindexed");
    let connection = unindexed.create(&Generate {
        orders,
        with_index: false,
        ..Generate::default()
    });
    let plan = explain(
        &connection,
        ORDERS_PAGE_SQL,
        &[0, NOW, i64::MAX, i64::MAX, PAGE_SIZE],
    );
    drop(connection);

    let (with_index, peak_index, time_index) =
        measured(|| summarize_from_db(&indexed.path, &all_period("UTC"), &[]).expect("indexed"));
    let (without_index, peak_plain, time_plain) =
        measured(|| summarize_from_db(&unindexed.path, &all_period("UTC"), &[]).expect("plain"));

    println!(
        "S7 indexed: {:.2}s peak {:.2} MB; unindexed: {:.2}s peak {:.2} MB; plan {plan:?}",
        time_index.as_secs_f64(),
        megabyte(peak_index),
        time_plain.as_secs_f64(),
        megabyte(peak_plain)
    );
    assert_eq!(with_index.transactions, without_index.transactions);
    assert_eq!(with_index.products, without_index.products);
    assert!(plan.iter().any(|detail| detail.starts_with("SCAN orders")));
    assert!(time_plain > time_index, "missing index should be slower");
}

#[test]
#[ignore = "1M orders by default; set REPORT_HARD_ORDERS to shrink"]
fn summary_stays_under_the_memory_budget_across_pages() {
    let orders = std::env::var("REPORT_HARD_ORDERS")
        .ok()
        .and_then(|value| value.parse().ok())
        .unwrap_or(1_000_000);
    let fixture = Fixture::new("budget");
    let connection = fixture.create(&Generate {
        orders,
        ..Generate::default()
    });
    drop(connection);

    let (guard_error, peak_small, time_small) = measured(|| {
        summarize_from_db_with_page_budget(&fixture.path, &all_period("UTC"), &[], 1)
            .expect_err("one page must trip the guard")
    });
    assert!(matches!(
        guard_error,
        ReportError::PageLimitReached { pages: 1 }
    ));

    let (summary, peak, elapsed) =
        measured(|| summarize_from_db(&fixture.path, &all_period("UTC"), &[]).expect("summary"));
    let pages = (orders as u64).div_ceil(PAGE_SIZE as u64);
    println!(
        "S1 orders={orders} pages={pages} time={:.2}s peak={:.2} MB (guard test {:.2}s)",
        elapsed.as_secs_f64(),
        megabyte(peak),
        time_small.as_secs_f64()
    );
    assert!(peak < MEMORY_BUDGET, "peak {} MB", megabyte(peak));
    assert!(megabyte(peak_small) < 20.0);
    assert_eq!(summary.scanned_orders, orders as u64);
    assert!(summary.transactions.rows.len() <= TRANSACTION_ROW_LIMIT);
    assert!(summary.products.rows.len() <= PRODUCT_GROUP_LIMIT);
}

#[test]
#[ignore = "1M orders with 50k hidden ids; S6"]
fn many_hidden_products_only_affect_the_products_tab() {
    let orders = 1_000_000;
    let fixture = Fixture::new("hidden");
    let connection = fixture.create(&Generate {
        orders,
        products: 100_000,
        ..Generate::default()
    });
    drop(connection);
    let hidden: Vec<String> = (1..=50_000).map(|id| id.to_string()).collect();

    let (visible, peak_visible, time_visible) =
        measured(|| summarize_from_db(&fixture.path, &all_period("UTC"), &[]).expect("all"));
    let (filtered, peak_hidden, time_hidden) =
        measured(|| summarize_from_db(&fixture.path, &all_period("UTC"), &hidden).expect("hidden"));

    println!(
        "S6 visible {:.2}s peak {:.2} MB; hidden 50k {:.2}s peak {:.2} MB",
        time_visible.as_secs_f64(),
        megabyte(peak_visible),
        time_hidden.as_secs_f64(),
        megabyte(peak_hidden)
    );
    assert_eq!(visible.transactions, filtered.transactions);
    assert!(filtered.products.revenue < visible.products.revenue);
    assert!(peak_hidden < MEMORY_BUDGET);
}

#[test]
fn corrupt_and_truncated_databases_are_structured_errors() {
    let fixture = Fixture::new("corrupt");
    let connection = fixture.create(&Generate::default());
    drop(connection);

    let truncated = Fixture::at(fixture.path.with_extension("truncated.sqlite"));
    let bytes = std::fs::read(&fixture.path).expect("read");
    std::fs::write(&truncated.path, &bytes[..bytes.len() / 3]).expect("truncate");

    let garbage = Fixture::at(fixture.path.with_extension("garbage.sqlite"));
    std::fs::write(&garbage.path, b"bukan database sqlite sama sekali").expect("garbage");

    for path in [&truncated.path, &garbage.path] {
        let error = summarize_from_db(path, &all_period("UTC"), &[]).expect_err("must fail");
        assert!(
            matches!(error, ReportError::MalformedRow { .. })
                || matches!(error, ReportError::DatabaseUnavailable),
            "unexpected error {error:?}"
        );
    }
}

#[test]
fn overflowing_totals_are_reported_not_wrapped() {
    let fixture = Fixture::new("overflow");
    let connection = fixture.create(&Generate {
        orders: 0,
        ..Generate::default()
    });
    insert_order(&connection, 1, NOW - 1_000, i64::MAX);
    insert_order(&connection, 2, NOW - 2_000, i64::MAX);
    drop(connection);

    let error = summarize_from_db(&fixture.path, &all_period("UTC"), &[]).expect_err("overflow");
    assert_eq!(error, ReportError::Overflow);
}

#[test]
fn malformed_rows_and_orphan_items_are_handled() {
    let fixture = Fixture::new("malformed");
    let connection = fixture.create(&Generate {
        orders: 0,
        ..Generate::default()
    });
    insert_order(&connection, 1, NOW - 1_000, 10_000);
    insert_item(&connection, 1, "1", 10_000, -1);
    drop(connection);
    assert!(matches!(
        summarize_from_db(&fixture.path, &all_period("UTC"), &[]).expect_err("negative qty"),
        ReportError::MalformedRow { .. }
    ));

    let orphan = Fixture::new("orphan");
    let connection = orphan.create(&Generate {
        orders: 0,
        ..Generate::default()
    });
    // A crashed writer can leave lines whose order is gone; simulate that.
    connection
        .execute_batch("PRAGMA foreign_keys = OFF;")
        .expect("foreign keys off");
    insert_order(&connection, 1, NOW - 1_000, 10_000);
    insert_item(&connection, 1, "1", 10_000, 2);
    insert_item(&connection, 999, "9", 9_000, 5);
    drop(connection);
    let result = summarize_from_db(&orphan.path, &all_period("UTC"), &[]).expect("orphan ignored");
    assert_eq!(result.products.total_qty, 2);
    assert_eq!(result.transactions.revenue, 10_000);

    let huge = Fixture::new("huge-order");
    let connection = huge.create(&Generate {
        orders: 0,
        ..Generate::default()
    });
    insert_order(&connection, 1, NOW - 1_000, 10_000);
    for position in 0..10_000 {
        insert_item(&connection, 1, &format!("p{position}"), 1_000, 1);
    }
    drop(connection);
    let result = summarize_from_db(&huge.path, &all_period("UTC"), &[]).expect("many items");
    assert_eq!(result.products.total_qty, 10_000);
    assert_eq!(result.transactions.order_count, 1);
}

#[test]
fn the_page_guard_terminates_instead_of_looping() {
    let fixture = Fixture::new("guard");
    let connection = fixture.create(&Generate {
        orders: 1_200,
        ..Generate::default()
    });
    drop(connection);

    let error = summarize_from_db_with_page_budget(&fixture.path, &all_period("UTC"), &[], 1)
        .expect_err("one page budget must stop");
    assert!(matches!(error, ReportError::PageLimitReached { pages: 1 }));
    assert_eq!(MAX_PAGES, 200_000);
}

#[test]
fn period_parity_at_day_month_and_dst_boundaries() {
    let zone = "America/New_York";
    let fixture = Fixture::new("parity");
    let connection = fixture.create(&Generate {
        orders: 0,
        ..Generate::default()
    });
    let period = ReportPeriod {
        preset: ReportPreset::Range,
        start_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2026, 3, 1).expect("date"),
        )),
        end_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2026, 3, 31).expect("date"),
        )),
        zone_id: zone.to_string(),
        now_millis: NOW,
    };
    let bounds = report_engine::period_bounds(&period).expect("bounds");
    for (id, created_at) in [
        (1, bounds.start_millis - 1),
        (2, bounds.start_millis),
        (3, bounds.end_millis - 1),
        (4, bounds.end_millis),
    ] {
        insert_order(&connection, id, created_at, 1_000);
        insert_item(&connection, id, "1", 1_000, 1);
    }
    drop(connection);

    let orders = legacy_orders(&fixture.open());
    let result = summarize_from_db(&fixture.path, &period, &[]).expect("summary");
    assert_eq!(
        result.transactions,
        summarize_transactions(&period, &orders).expect("legacy")
    );
    assert_eq!(
        result.products,
        summarize_products(&period, &orders).expect("legacy")
    );
    assert_eq!(result.transactions.order_count, 2);

    let mut invalid = period;
    invalid.zone_id = "Mars/Olympus".to_string();
    assert!(matches!(
        summarize_from_db(&fixture.path, &invalid, &[]).expect_err("zone"),
        ReportError::InvalidZone { .. }
    ));
}

#[test]
fn two_readers_in_parallel_agree() {
    let fixture = Fixture::new("parallel");
    let connection = fixture.create(&Generate {
        orders: 10_000,
        ..Generate::default()
    });
    drop(connection);
    let path = fixture.path.clone();
    let (first, second) = std::thread::scope(|scope| {
        let path = &path;
        let a = scope.spawn(move || summarize_from_db(path, &all_period("UTC"), &[]).expect("a"));
        let b = scope.spawn(move || summarize_from_db(path, &all_period("UTC"), &[]).expect("b"));
        (a.join().expect("a"), b.join().expect("b"))
    });
    assert_eq!(first, second);
}

#[test]
#[ignore = "waits for the 5s busy timeout"]
fn busy_timeout_returns_database_busy_after_waiting() {
    let fixture = Fixture::new("busy");
    let connection = fixture.create(&Generate {
        orders: 1_000,
        wal: false,
        ..Generate::default()
    });
    connection
        .execute_batch("BEGIN EXCLUSIVE")
        .expect("exclusive writer");
    let start = Instant::now();
    let error = summarize_from_db(&fixture.path, &all_period("UTC"), &[]).expect_err("busy");
    let elapsed = start.elapsed();
    connection.execute_batch("ROLLBACK").expect("rollback");
    assert_eq!(error, ReportError::DatabaseBusy);
    assert!(
        elapsed >= Duration::from_secs(4),
        "busy timeout returned too early: {elapsed:?}"
    );
}

#[test]
#[ignore = "writer activity while reading; measures WAL growth"]
fn wal_grows_during_reads_and_checkpoints_afterwards() {
    let fixture = Fixture::new("wal");
    let connection = fixture.create(&Generate {
        orders: 50_000,
        ..Generate::default()
    });
    drop(connection);

    let path = fixture.path.clone();
    let reader = std::thread::spawn(move || {
        let mut scanned = 0;
        for _ in 0..3 {
            scanned += summarize_from_db(&path, &all_period("UTC"), &[])
                .expect("reader")
                .scanned_orders;
        }
        scanned
    });
    let writer = fixture.open();
    writer
        .execute_batch(
            "BEGIN IMMEDIATE;
             INSERT INTO orders (customer_name, customer_phone, date_text, mode, \
             payment_method, instructions, discount_percent, shipping_idr, tax_percent, \
             custom_charge_amount, custom_charge_desc, grand_total, created_at, updated_at) \
             SELECT 'Penulis', '0812', '19 Des 2026', 'CatalogOrder', 'Tunai', '', '', '', \
             '', '', '', 1000, created_at, updated_at FROM orders LIMIT 20000;",
        )
        .expect("writer");
    let wal_during = fixture.wal_size();
    // The writer has not committed yet, so every reader pass sees the 50 000 seeded orders.
    assert_eq!(reader.join().expect("reader"), 150_000);
    writer.execute_batch("COMMIT;").expect("commit");
    writer
        .execute_batch("PRAGMA wal_checkpoint(TRUNCATE);")
        .expect("checkpoint");
    let wal_after = fixture.wal_size();
    println!("WAL during writes {wal_during} bytes, after checkpoint {wal_after} bytes");
    assert!(wal_after < wal_during.max(1));
}

#[test]
fn max_schema_matches_the_room_version() {
    let manifest = Path::new(env!("CARGO_MANIFEST_DIR"));
    let database = manifest.join(
        "../../android/core/database/src/commonMain/kotlin/id/warung/monitor/core/database/MonitorDatabase.kt",
    );
    let text = std::fs::read_to_string(&database).expect("MonitorDatabase.kt");
    let marker = "const val VERSION: Int = ";
    let start = text.find(marker).expect("VERSION constant") + marker.len();
    let digits: String = text[start..]
        .chars()
        .take_while(|character| character.is_ascii_digit())
        .collect();
    assert_eq!(
        digits.parse::<i32>().expect("version"),
        MAX_SCHEMA,
        "bump MAX_SCHEMA in db.rs with Room"
    );
}

#[test]
fn static_regression_refuses_select_all_and_unbounded_buffers() {
    let manifest = Path::new(env!("CARGO_MANIFEST_DIR"));
    let source = std::fs::read_to_string(manifest.join("src/db.rs")).expect("db.rs");
    assert!(
        !source.contains("SELECT *"),
        "no SELECT * in the report reader"
    );
    // The page SQL must reuse the single column literal, never a second copy
    // that can drift from `ORDER_COLUMNS`.
    assert_eq!(
        source.matches("order_columns!()").count(),
        2,
        "order_columns!() defines the list once and the page SQL reuses it"
    );
    assert!(
        source
            .matches("created_at, grand_total, customer_name")
            .count()
            == 1,
        "no duplicated orders column list"
    );
    assert!(!source.contains("orders.extend("), "pages must not pile up");
    assert!(source.contains("ORDER BY created_at DESC, id DESC"));
}

#[test]
fn every_selected_column_is_read_and_every_read_column_is_selected() {
    let orders = report_engine::ORDER_COLUMNS;
    for column in [
        "id",
        "created_at",
        "grand_total",
        "customer_name",
        "payment_method",
    ] {
        assert!(
            orders.split(',').map(str::trim).any(|part| part == column),
            "orders must select {column}"
        );
    }
    assert!(
        !orders.contains("discount_percent") && !orders.contains("instructions"),
        "table-wide columns stay unread"
    );
    let items = report_engine::ITEM_COLUMNS;
    for column in [
        "order_id",
        "product_id",
        "name",
        "badge_label",
        "price",
        "qty",
    ] {
        assert!(
            items.split(',').map(str::trim).any(|part| part == column),
            "items must select {column}"
        );
    }
    assert!(!items.contains("subtitle"), "subtitle is never read");
    assert!(
        report_engine::ORDERS_PAGE_SQL.contains(orders),
        "the page SQL uses ORDER_COLUMNS"
    );
    assert!(
        report_engine::items_sql(2).contains(items),
        "the item SQL uses ITEM_COLUMNS"
    );
}
