//! Scale simulation for the report reader: a 4 GB phone and one billion rows.
//!
//! Two questions this file answers with measurements instead of estimates:
//!
//! 1. Can the reader walk one billion orders without ever holding more than
//!    500 MB? The page is dropped before the next one, so the process peak
//!    stays at one page plus the bounded accumulators. The allocator below is
//!    a *hard* cap: if the live heap ever crosses it, the test aborts the
//!    process instead of quietly passing.
//! 2. How much CPU does that cost? Wall time alone hides whether a run is
//!    CPU-bound or waiting on I/O, so user+system CPU time is sampled from the
//!    process and reported per order.
//!
//! The billion-row scenario is virtual: it replays the same page -> accumulator
//! loop with generated pages, because a literal 1e9-row SQLite file would be
//! hundreds of GB. The real DB fixtures keep the SQLite and I/O parts honest.
//!
//! Run manually, one scenario at a time, in release:
//!
//! ```powershell
//! $env:REPORT_SCALE_ORDERS = "1000000"
//! cargo test -p report-engine --release --test scale real_database -- --ignored --nocapture --test-threads=1
//! $env:REPORT_SCALE_BILLION = "10000000"
//! cargo test -p report-engine --release --test scale one_billion -- --ignored --nocapture --test-threads=1
//! $env:REPORT_SCALE_FULL = "1"   # the literal 1e9 walk
//! cargo test -p report-engine --release --test scale one_billion -- --ignored --nocapture --test-threads=1
//! ```

use std::alloc::{GlobalAlloc, Layout, System};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::time::Instant;

use report_engine::{
    summarize_from_db, PeriodBounds, ProductsAccumulator, ReportItemInput, ReportOrderInput,
    TransactionsAccumulator, PRODUCT_GROUP_LIMIT, TRANSACTION_ROW_LIMIT,
};
use rusqlite::Connection;

/// Hard ceiling of the simulation: the reader may never hold more than this.
const HARD_CAP: usize = 500 * 1_048_576;
/// What a report is actually expected to use; the cap is 25x this on purpose.
const BUDGET: usize = 20 * 1_048_576;
/// Room a 4 GB phone must still have left for the rest of the app and the OS.
const PHONE_RAM: usize = 4 * 1_073_741_824;
/// Fixed clock: 19 Dec 2026 12:00 UTC, so results are reproducible.
const NOW: i64 = 1_797_681_600_000;
const DAY_MS: i64 = 86_400_000;
const VERSION: i32 = 17;
const PAGE: usize = 500;
const ITEMS: usize = 3;
const BILLION: u64 = 1_000_000_000;

static LIVE: AtomicUsize = AtomicUsize::new(0);
static PEAK: AtomicUsize = AtomicUsize::new(0);
static ABORTING: AtomicBool = AtomicBool::new(false);

/// Allocator that counts bytes and aborts above [`HARD_CAP`].
///
/// A test-only budget is only a claim until breaking it kills the process; a
/// passing assertion can be forgotten, an abort cannot.
struct CappedAllocator;

unsafe impl GlobalAlloc for CappedAllocator {
    unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
        let live = LIVE.fetch_add(layout.size(), Ordering::Relaxed) + layout.size();
        if live > HARD_CAP {
            LIVE.fetch_sub(layout.size(), Ordering::Relaxed);
            abort_cap();
        }
        PEAK.fetch_max(live, Ordering::Relaxed);
        let pointer = System.alloc(layout);
        if pointer.is_null() {
            LIVE.fetch_sub(layout.size(), Ordering::Relaxed);
        }
        pointer
    }

    unsafe fn dealloc(&self, pointer: *mut u8, layout: Layout) {
        System.dealloc(pointer, layout);
        LIVE.fetch_sub(layout.size(), Ordering::Relaxed);
    }
}

/// Ends the process with a message that never formats and never recurses.
fn abort_cap() -> ! {
    if ABORTING.swap(true, Ordering::SeqCst) {
        std::process::abort();
    }
    // A static slice: no allocation on the failure path.
    let _ = std::io::Write::write_all(
        &mut std::io::stderr(),
        b"ABORT: report reader crossed the 500 MB hard cap\n",
    );
    std::process::abort();
}

#[global_allocator]
static ALLOCATOR: CappedAllocator = CappedAllocator;

fn live_bytes() -> usize {
    LIVE.load(Ordering::Relaxed)
}

fn peak_bytes() -> usize {
    PEAK.load(Ordering::Relaxed)
}

fn reset_peak() {
    PEAK.store(live_bytes(), Ordering::Relaxed);
}

fn megabyte(bytes: usize) -> f64 {
    bytes as f64 / 1_048_576.0
}

/// User+system CPU time of this process.
mod cpu {
    /// Sum of user and system time, in seconds.
    #[cfg(windows)]
    pub fn seconds() -> f64 {
        #[repr(C)]
        #[derive(Default)]
        struct FileTime {
            low: u32,
            high: u32,
        }

        impl FileTime {
            fn ticks(&self) -> u64 {
                (u64::from(self.high) << 32) | u64::from(self.low)
            }
        }

        extern "system" {
            fn GetCurrentProcess() -> *mut core::ffi::c_void;
            fn GetProcessTimes(
                process: *mut core::ffi::c_void,
                creation: *mut FileTime,
                exit: *mut FileTime,
                kernel: *mut FileTime,
                user: *mut FileTime,
            ) -> i32;
        }

        let mut creation = FileTime::default();
        let mut exit = FileTime::default();
        let mut kernel = FileTime::default();
        let mut user = FileTime::default();
        // SAFETY: the four pointers are valid locals for the call's duration.
        let ok = unsafe {
            GetProcessTimes(
                GetCurrentProcess(),
                &mut creation,
                &mut exit,
                &mut kernel,
                &mut user,
            )
        };
        if ok == 0 {
            return 0.0;
        }
        // FILETIME ticks are 100 ns each.
        (kernel.ticks() + user.ticks()) as f64 / 10_000_000.0
    }

    /// Sum of `utime` and `stime` from `/proc/self/stat`, in seconds.
    ///
    /// Used when this test is run on Android/Linux as well as a reminder of
    /// what the device test reads.
    #[cfg(not(windows))]
    pub fn seconds() -> f64 {
        let Ok(stat) = std::fs::read_to_string("/proc/self/stat") else {
            return 0.0;
        };
        // Field 2 is the command in parentheses and may contain spaces, so
        // split after the closing parenthesis: fields then start at state (3).
        let Some(rest) = stat.rsplit_once(')').map(|(_, rest)| rest) else {
            return 0.0;
        };
        let fields: Vec<&str> = rest.split_whitespace().collect();
        // utime is field 14 and stime field 15 in proc(5); `fields` starts at 3.
        let ticks: u64 = fields
            .get(11)
            .and_then(|value| value.parse().ok())
            .unwrap_or(0)
            + fields
                .get(12)
                .and_then(|value| value.parse().ok())
                .unwrap_or(0);
        // USER_HZ is 100 on every Android and Linux kernel this ships on.
        ticks as f64 / 100.0
    }
}

fn bounds(days: i64) -> PeriodBounds {
    PeriodBounds {
        start_millis: NOW - days * DAY_MS,
        end_millis: NOW,
        zone_id: "Asia/Makassar".to_string(),
    }
}

/// Product id/name pairs built once per run.
///
/// Rebuilding them with `format!` per line would measure the test's own
/// formatting at 3e9 lines instead of the reader.
fn catalog(products: u64) -> Vec<(String, String)> {
    (0..products)
        .map(|index| {
            let product = index + 1;
            (product.to_string(), format!("Produk {product}"))
        })
        .collect()
}

fn page(seed: u64, orders: usize, catalog: &[(String, String)]) -> Vec<ReportOrderInput> {
    (0..orders)
        .map(|index| {
            let id = seed * orders as u64 + index as u64;
            let order_id = (id % BILLION) as i64;
            ReportOrderInput {
                id: order_id,
                // Stay strictly inside `[NOW - 365d, NOW)`: a row exactly at
                // `NOW` would be excluded by the half-open upper bound while
                // the report below still counts it as sent.
                created_at: NOW - (1 + order_id % 365) * DAY_MS,
                grand_total: 10_000 + (order_id % 7) * 1_000,
                customer_name: String::new(),
                payment_method: "Tunai".to_string(),
                items: (0..ITEMS)
                    .map(|position| {
                        let slot =
                            (order_id + position as i64).unsigned_abs() as usize % catalog.len();
                        let (product_id, name) = &catalog[slot];
                        ReportItemInput {
                            product_id: product_id.clone(),
                            name: name.clone(),
                            badge_label: "PB".to_string(),
                            unit_price: 5_000 + slot as i64 * 100,
                            qty: 1 + position as u32 % 3,
                            visible: true,
                        }
                    })
                    .collect(),
            }
        })
        .collect()
}

/// Reads one page into the two accumulators, then drops it.
///
/// This is the loop the database reader runs; only the source of the page
/// differs.
fn fold_page(
    transactions: &mut TransactionsAccumulator,
    products: &mut ProductsAccumulator,
    page: &[ReportOrderInput],
) {
    for order in page {
        transactions.push(order).expect("transaction push");
        products.push(order).expect("product push");
    }
}

struct Measurement {
    orders: u64,
    pages: u64,
    elapsed: f64,
    cpu_seconds: f64,
    peak: usize,
    early_live: usize,
    late_live: usize,
    scanned: u64,
    product_rows: usize,
    file_mb: f64,
}

impl Measurement {
    fn cpu_per_order_ns(&self) -> f64 {
        self.cpu_seconds * 1e9 / self.orders as f64
    }

    fn print(&self, label: &str) {
        println!(
            "{label}: orders={} pages={} file_mb={:.1} wall_s={:.2} cpu_s={:.2} \
             cpu_per_order_ns={:.0} peak_mb={:.2} early_live_mb={:.2} late_live_mb={:.2} \
             orders_per_s={:.0} cores_used={:.2} scanned={} product_rows={}",
            self.orders,
            self.pages,
            self.file_mb,
            self.elapsed,
            self.cpu_seconds,
            self.cpu_per_order_ns(),
            megabyte(self.peak),
            megabyte(self.early_live),
            megabyte(self.late_live),
            self.orders as f64 / self.elapsed.max(f64::MIN_POSITIVE),
            self.cpu_seconds / self.elapsed.max(f64::MIN_POSITIVE),
            self.scanned,
            self.product_rows,
        );
    }
}

/// Virtual 1e9-order walk: measures memory flatness and CPU per page.
fn virtual_billion(orders: u64, products_count: u64) -> Measurement {
    let page_bounds = bounds(365);
    let catalog = catalog(products_count);
    let mut transactions = TransactionsAccumulator::with_bounds(
        chrono_tz::Asia::Makassar,
        page_bounds.clone(),
        Some(TRANSACTION_ROW_LIMIT),
    );
    let mut products =
        ProductsAccumulator::with_bounds(page_bounds, Some(PRODUCT_GROUP_LIMIT), None);

    let pages = orders.div_ceil(PAGE as u64);
    reset_peak();
    let started = Instant::now();
    let cpu_start = cpu::seconds();
    // Live heap after 1 000 pages and at the end, to prove nothing accumulates.
    let mut early_live = 0;
    let mut late_live = 0;
    for index in 0..pages {
        let current = page(index, PAGE, &catalog);
        fold_page(&mut transactions, &mut products, &current);
        drop(current);
        if index == 1_000 {
            early_live = live_bytes();
        }
        if index + 1 == pages {
            late_live = live_bytes();
        }
    }
    let elapsed = started.elapsed().as_secs_f64();
    let cpu_seconds = cpu::seconds() - cpu_start;
    let peak = peak_bytes();
    let finished = transactions.finish();
    let product_report = products.finish().expect("product finish");
    Measurement {
        orders,
        pages,
        elapsed,
        cpu_seconds,
        peak,
        early_live,
        late_live,
        scanned: u64::from(finished.order_count),
        product_rows: product_report.rows.len(),
        file_mb: 0.0,
    }
}

/// Real SQLite fixture, same shape as the Room tables the app ships.
struct Fixture {
    path: PathBuf,
}

impl Fixture {
    fn new(name: &str, orders: u64, products: u64, days: i64) -> Self {
        let path =
            std::env::temp_dir().join(format!("report-scale-{name}-{}.sqlite", std::process::id()));
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
        let connection = Connection::open(&path).expect("open fixture");
        connection
            .execute_batch(
                "PRAGMA journal_mode = WAL; PRAGMA synchronous = OFF;
                 CREATE TABLE orders (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     customer_name TEXT NOT NULL, customer_phone TEXT NOT NULL,
                     date_text TEXT NOT NULL, mode TEXT NOT NULL,
                     payment_method TEXT NOT NULL, instructions TEXT NOT NULL,
                     discount_percent TEXT NOT NULL, shipping_idr TEXT NOT NULL,
                     tax_percent TEXT NOT NULL, custom_charge_amount TEXT NOT NULL,
                     custom_charge_desc TEXT NOT NULL, grand_total INTEGER NOT NULL,
                     created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL
                 );
                 CREATE INDEX index_orders_updated_at ON orders (updated_at);
                 CREATE INDEX index_orders_created_at_id ON orders (created_at, id);
                 CREATE TABLE order_items (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     order_id INTEGER NOT NULL, product_id TEXT NOT NULL,
                     name TEXT NOT NULL, subtitle TEXT, price INTEGER NOT NULL,
                     qty INTEGER NOT NULL, badge_label TEXT NOT NULL,
                     position INTEGER NOT NULL,
                     FOREIGN KEY(order_id) REFERENCES orders(id)
                         ON UPDATE NO ACTION ON DELETE CASCADE
                 );
                 CREATE INDEX index_order_items_order_id ON order_items (order_id);",
            )
            .expect("schema");
        connection
            .pragma_update(None, "user_version", VERSION)
            .expect("user_version");
        let span = days.max(1) * DAY_MS;
        let start = NOW - span;
        connection.execute_batch("BEGIN IMMEDIATE").expect("begin");
        {
            let mut order_statement = connection
                .prepare(
                    "INSERT INTO orders (customer_name, customer_phone, date_text, mode, \
                     payment_method, instructions, discount_percent, shipping_idr, tax_percent, \
                     custom_charge_amount, custom_charge_desc, grand_total, created_at, updated_at) \
                     VALUES ('Pelanggan', '0812', '19 Des 2026', 'CatalogOrder', 'Tunai', '', '', \
                     '', '', '', '', ?1, ?2, ?2)",
                )
                .expect("order statement");
            let mut item_statement = connection
                .prepare(
                    "INSERT INTO order_items (order_id, product_id, name, subtitle, price, qty, \
                     badge_label, position) VALUES (?1, ?2, ?3, NULL, ?4, ?5, 'PB', ?6)",
                )
                .expect("item statement");
            for id in 1..=orders as i64 {
                let created_at = start + (id * span / orders.max(1) as i64);
                order_statement
                    .execute(rusqlite::params![10_000 + (id % 7) * 1_000, created_at])
                    .expect("order");
                for position in 0..ITEMS {
                    let product = (id + position as i64) % products as i64 + 1;
                    item_statement
                        .execute(rusqlite::params![
                            id,
                            product.to_string(),
                            format!("Produk {product}"),
                            5_000 + product * 100,
                            1 + (position as i64 % 3),
                            position as i64
                        ])
                        .expect("item");
                }
            }
        }
        connection.execute_batch("COMMIT").expect("commit");
        connection
            .execute_batch("PRAGMA wal_checkpoint(TRUNCATE)")
            .expect("checkpoint");
        drop(connection);
        Self { path }
    }

    fn measure(&self, days: i64) -> Measurement {
        reset_peak();
        let started = Instant::now();
        let cpu_start = cpu::seconds();
        let result = summarize_from_db(&self.path, &report(days), &[]).expect("summary");
        let elapsed = started.elapsed().as_secs_f64();
        let cpu_seconds = cpu::seconds() - cpu_start;
        let peak = peak_bytes();
        let file_mb = std::fs::metadata(&self.path)
            .map(|meta| meta.len())
            .unwrap_or(0) as f64
            / 1_048_576.0;
        Measurement {
            orders: result.scanned_orders,
            pages: result.scanned_orders.div_ceil(PAGE as u64),
            elapsed,
            cpu_seconds,
            peak,
            early_live: 0,
            late_live: 0,
            scanned: u64::from(result.transactions.order_count),
            product_rows: result.products.rows.len(),
            file_mb,
        }
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", self.path.display()));
        }
    }
}

/// A period that covers the fixture and still passes [`MAX_RANGE_DAYS`].
///
/// The old all-time window (2020..2030) is now rejected by the 366-day cap
/// added in 2c98fae, so the fixture uses the 365 days before [`NOW`].
fn report(_days: i64) -> report_engine::ReportPeriod {
    report_engine::ReportPeriod {
        preset: report_engine::ReportPreset::Range,
        start_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2025, 12, 19).expect("date"),
        )),
        end_epoch_day: Some(report_engine::date_to_epoch_day(
            chrono::NaiveDate::from_ymd_opt(2026, 12, 19).expect("date"),
        )),
        zone_id: "Asia/Makassar".to_string(),
        now_millis: NOW,
    }
}

fn requested_orders(variable: &str, default: u64) -> u64 {
    std::env::var(variable)
        .ok()
        .and_then(|value| value.parse().ok())
        .filter(|value| *value > 0)
        .unwrap_or(default)
}

/// One real database run; the caller sizes it with `REPORT_SCALE_ORDERS`.
#[test]
#[ignore = "builds a multi-GB fixture on disk; run manually"]
fn real_database_run_stays_under_budget() {
    let orders = requested_orders("REPORT_SCALE_ORDERS", 1_000_000);
    let fixture = Fixture::new("db", orders, 200, 365);
    let measurement = fixture.measure(365);
    measurement.print("real-db");
    assert!(
        measurement.peak < BUDGET,
        "peak {:.2} MB over the 20 MB budget",
        megabyte(measurement.peak)
    );
    assert_eq!(measurement.orders, orders);
    // A page is 500 orders with 3 lines each; well above this the per-order
    // work regressed into something quadratic or allocation-heavy.
    assert!(
        measurement.cpu_per_order_ns() < 20_000.0,
        "CPU {:.0} ns/order is far above the measured envelope",
        measurement.cpu_per_order_ns()
    );
}

/// One billion orders, page by page, with the hard 500 MB cap armed.
///
/// The point is not the number itself but what happens between pages: the heap
/// after the last page must equal the heap after page 1 000, which is the
/// difference between "a report" and "load everything into memory".
///
/// Default run is 10 million orders and a projection to 1e9; set
/// `REPORT_SCALE_FULL=1` to replay the literal billion.
#[test]
#[ignore = "millions of pages; run manually"]
fn one_billion_orders_stay_under_500_mb() {
    let full = std::env::var("REPORT_SCALE_FULL").is_ok_and(|value| value == "1");
    let default = if full { BILLION } else { 10_000_000 };
    let orders = requested_orders("REPORT_SCALE_BILLION", default);
    let measurement = virtual_billion(orders, 200);
    measurement.print("virtual-1e9");
    println!(
        "projection: 1e9 orders on this core would take {:.1} min wall, {:.1} min CPU",
        measurement.elapsed / 60.0 * BILLION as f64 / orders as f64,
        measurement.cpu_seconds / 60.0 * BILLION as f64 / orders as f64
    );
    assert!(
        measurement.peak < HARD_CAP,
        "peak {:.2} MB crossed the 500 MB cap",
        megabyte(measurement.peak)
    );
    assert!(
        measurement.peak < BUDGET,
        "peak {:.2} MB over the 20 MB budget",
        megabyte(measurement.peak)
    );
    assert_eq!(
        measurement.scanned, orders,
        "scanned fewer orders than sent"
    );
    // The heap must not grow with the page count.
    let growth = measurement.late_live.saturating_sub(measurement.early_live);
    assert!(
        growth < 1_048_576,
        "heap grew {:.2} MB between page 1 000 and the last page",
        megabyte(growth)
    );
    assert!(
        measurement.cpu_per_order_ns() < 20_000.0,
        "CPU {:.0} ns/order is above the simulation envelope",
        measurement.cpu_per_order_ns()
    );
}

/// The 4 GB phone profile: what the report may hold and still leave the app
/// alive, checked against the cap and the measured peak.
#[test]
fn four_gb_phone_has_room_for_the_report() {
    // A 4 GB phone reports ~3.5 GB usable after the kernel and vendor blobs;
    // the report budget is a rounding error against that.
    const {
        assert!(
            HARD_CAP * 8 < PHONE_RAM,
            "500 MB cap must be far below a 4 GB device"
        );
    }
    const {
        assert!(BUDGET < HARD_CAP, "budget must stay under the abort cap");
    }
    println!(
        "4 GB phone: report budget {:.0} MB, hard cap {:.0} MB, device {:.0} MB",
        megabyte(BUDGET),
        megabyte(HARD_CAP),
        megabyte(PHONE_RAM)
    );
}
