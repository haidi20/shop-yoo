//! Manual hard test for the read-only database report path.
//!
//! Builds large Room-shaped SQLite fixtures (see
//! `docs/report-rust-db-test-plan.md`) in a temp directory, runs
//! `summarize_from_db`, and prints peak allocator bytes, wall time, and scanned
//! pages. It is an example, not a test, so `cargo test` never pays for it.
//!
//! Run one scenario at a time, e.g.
//! `cargo run --release --example db_hard_test -- --scenario s1 --orders 1000000`

use std::alloc::{GlobalAlloc, Layout, System};
use std::path::Path;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::time::Instant;

use report_engine::{summarize_from_db, ReportPeriod, ReportPreset};
use rusqlite::Connection;

/// Tracks the bytes currently allocated plus the peak, without new crates.
struct CountingAllocator;

static LIVE: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);

unsafe impl GlobalAlloc for CountingAllocator {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let pointer = System.alloc(layout);
        if !pointer.is_null() {
            record(layout.size());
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

fn record(size: usize) {
    let live = LIVE.fetch_add(size, Ordering::Relaxed) + size;
    PEAK.fetch_max(live, Ordering::Relaxed);
}

fn reset_peak() {
    PEAK.store(LIVE.load(Ordering::Relaxed), Ordering::Relaxed);
}

fn peak_bytes() -> usize {
    PEAK.load(Ordering::Relaxed)
}

/// Scenario knobs taken from the command line; the defaults are S1.
struct Options {
    scenario: String,
    orders: i64,
    items_per_order: u32,
    products: i64,
    days: i64,
    keep: bool,
    writer: bool,
}

impl Options {
    fn parse() -> Self {
        let mut options = Self {
            scenario: "s1".to_string(),
            orders: 1_000_000,
            items_per_order: 3,
            products: 200,
            days: 365,
            keep: false,
            writer: false,
        };
        let mut arguments = std::env::args().skip(1);
        while let Some(flag) = arguments.next() {
            let value = arguments.next().unwrap_or_default();
            match flag.as_str() {
                "--scenario" => options.scenario = value,
                "--orders" => options.orders = value.parse().unwrap_or(options.orders),
                "--items" => {
                    options.items_per_order = value.parse().unwrap_or(options.items_per_order)
                }
                "--products" => options.products = value.parse().unwrap_or(options.products),
                "--days" => options.days = value.parse().unwrap_or(options.days),
                "--keep" => options.keep = true,
                "--writer" => options.writer = true,
                _ => {}
            }
        }
        options
    }
}

/// Fixed clock: 19 Dec 2026 12:00 UTC, so bounds stay reproducible.
const NOW: i64 = 1_797_681_600_000;

fn main() {
    let options = Options::parse();
    let path = std::env::temp_dir().join(format!(
        "report-hard-{}-{}.sqlite",
        options.scenario,
        std::process::id()
    ));
    for suffix in ["", "-wal", "-shm"] {
        let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
    }

    let insert_start = Instant::now();
    generate(&path, &options);
    let insert_seconds = insert_start.elapsed().as_secs_f64();
    let file_mb = std::fs::metadata(&path).map(|meta| meta.len()).unwrap_or(0) as f64 / 1_048_576.0;

    // Period covers every seeded day so the hardest path (all rows) is read.
    let period = ReportPeriod {
        preset: ReportPreset::Range,
        start_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2020, 1, 1).expect("date"),
        )),
        end_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2030, 12, 31).expect("date"),
        )),
        zone_id: "Asia/Makassar".to_string(),
        now_millis: NOW,
    };

    // S5: hold a write transaction open while the report reads, like Room
    // saving an order mid-report. WAL must let the reader finish.
    let mut writer = None;
    if options.writer {
        let connection = Connection::open(&path).expect("writer");
        connection
            .execute_batch("PRAGMA busy_timeout = 5000; BEGIN IMMEDIATE;")
            .expect("begin writer");
        connection
            .execute(
                "INSERT INTO orders (customer_name, customer_phone, date_text, mode, \
                 payment_method, instructions, discount_percent, shipping_idr, tax_percent, \
                 custom_charge_amount, custom_charge_desc, grand_total, created_at, updated_at) \
                 VALUES ('Penulis', '0812', '19 Des 2026', 'CatalogOrder', 'Tunai', '', '', '', \
                 '', '', '', 1000, ?1, ?1)",
                rusqlite::params![NOW],
            )
            .expect("writer insert");
        writer = Some(connection);
    }

    reset_peak();
    let run_start = Instant::now();
    let result = summarize_from_db(&path, &period, &[]).expect("summary");
    let run_seconds = run_start.elapsed().as_secs_f64();
    let peak = peak_bytes();
    if let Some(connection) = writer {
        connection.execute_batch("COMMIT").expect("commit writer");
    }

    println!(
        "scenario={} orders={} items={} products={} days={} file_mb={:.1} insert_s={:.1} \
         run_s={:.2} peak_mb={:.2} scanned={} rows_returned={} product_rows={}",
        options.scenario,
        options.orders,
        options.orders * i64::from(options.items_per_order),
        options.products,
        options.days,
        file_mb,
        insert_seconds,
        run_seconds,
        peak as f64 / 1_048_576.0,
        result.scanned_orders,
        result.transactions.rows.len(),
        result.products.rows.len(),
    );

    if !options.keep {
        drop(result);
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
    }
}

/// Creates the Room-shaped tables, indexes, and rows in one transaction.
fn generate(path: &Path, options: &Options) {
    let connection = Connection::open(path).expect("open fixture");
    connection
        .execute_batch(
            "PRAGMA journal_mode = WAL;
             PRAGMA synchronous = OFF;
             CREATE TABLE orders (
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
             CREATE INDEX index_orders_updated_at ON orders (updated_at);
             CREATE INDEX index_orders_created_at_id ON orders (created_at, id);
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
             );
             CREATE INDEX index_order_items_order_id ON order_items (order_id);",
        )
        .expect("schema");
    connection
        .pragma_update(None, "user_version", 17)
        .expect("user_version");

    let day_ms = 86_400_000i64;
    let span = (options.days.max(1)) * day_ms;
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
            let created_at = start + (id * span / options.orders.max(1));
            let total = 10_000 + (id % 7) * 1_000;
            order_statement
                .execute(rusqlite::params![total, created_at])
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
    connection
        .execute_batch("PRAGMA wal_checkpoint(TRUNCATE)")
        .expect("checkpoint");
}
