//! The read-only database path must match the in-memory aggregation.

use std::path::PathBuf;

use report_engine::{
    summarize_from_db, summarize_from_db_bounds, summarize_from_db_cancellable, summarize_products,
    summarize_transactions, CancelToken, PeriodBounds, ReportError, ReportItemInput,
    ReportOrderInput, ReportPeriod, ReportPreset, MAX_PAGES, MAX_RANGE_DAYS,
};
use rusqlite::Connection;

const NOW: i64 = 1_797_681_600_000;
const VERSION: i32 = 17;

fn period() -> ReportPeriod {
    ReportPeriod {
        preset: ReportPreset::Month,
        start_epoch_day: None,
        end_epoch_day: None,
        zone_id: "UTC".to_string(),
        now_millis: NOW,
    }
}

/// Fresh file per test, deleted by `Fixture::drop`.
struct Fixture {
    path: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let path =
            std::env::temp_dir().join(format!("report-db-{name}-{}.sqlite", std::process::id()));
        let _ = std::fs::remove_file(&path);
        Self { path }
    }

    fn create(&self, version: i32) -> Connection {
        let connection = Connection::open(&self.path).expect("open fixture");
        connection
            .execute_batch(
                "PRAGMA journal_mode = WAL;
                 CREATE TABLE orders (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     customer_name TEXT NOT NULL,
                     payment_method TEXT NOT NULL,
                     grand_total INTEGER NOT NULL,
                     created_at INTEGER NOT NULL,
                     updated_at INTEGER NOT NULL
                 );
                 CREATE TABLE order_items (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     order_id INTEGER NOT NULL,
                     product_id TEXT NOT NULL,
                     name TEXT NOT NULL,
                     badge_label TEXT NOT NULL,
                     price INTEGER NOT NULL,
                     qty INTEGER NOT NULL
                 );",
            )
            .expect("schema");
        connection
            .pragma_update(None, "user_version", version)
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

/// Inserts orders around the current month so the period filter has work.
fn seed(connection: &Connection) {
    let inside = NOW - 3_600_000;
    let outside = NOW - 100 * 86_400_000;
    for (id, created_at, total) in [
        (1, inside, 90_000),
        (2, inside, 10_000),
        (3, outside, 5_000),
    ] {
        connection
            .execute(
                "INSERT INTO orders (id, customer_name, payment_method, grand_total, created_at, updated_at) \
                 VALUES (?1, ?2, 'Tunai', ?3, ?4, ?4)",
                rusqlite::params![id, format!("Pelanggan {id}"), total, created_at],
            )
            .expect("order");
    }
    for (order_id, product_id, name, price, qty) in [
        (1, "1", "Pempek bulat", 80_000, 1),
        (1, "9", "Kantong plastik", 10_000, 1),
        (2, "1", "Pempek bulat", 80_000, 1),
        (3, "2", "Pemsoy", 5_000, 1),
    ] {
        connection
            .execute(
                "INSERT INTO order_items (order_id, product_id, name, badge_label, price, qty) \
                 VALUES (?1, ?2, ?3, 'PB', ?4, ?5)",
                rusqlite::params![order_id, product_id, name, price, qty],
            )
            .expect("item");
    }
}

#[test]
fn database_summary_matches_the_in_memory_api() {
    let fixture = Fixture::new("parity");
    let connection = fixture.create(VERSION);
    seed(&connection);
    drop(connection);

    let result = summarize_from_db(&fixture.path, &period(), &[]).expect("summary");

    let orders = vec![
        order(
            1,
            NOW - 3_600_000,
            90_000,
            vec![
                item("1", "Pempek bulat", 80_000, 1),
                item("9", "Kantong plastik", 10_000, 1),
            ],
        ),
        order(
            2,
            NOW - 3_600_000,
            10_000,
            vec![item("1", "Pempek bulat", 80_000, 1)],
        ),
    ];
    assert_eq!(result.scanned_orders, 2);
    assert_eq!(
        result.transactions,
        summarize_transactions(&period(), &orders).unwrap()
    );
    assert_eq!(
        result.products,
        summarize_products(&period(), &orders).unwrap()
    );
}

#[test]
fn hidden_products_leave_only_the_products_tab() {
    let fixture = Fixture::new("hidden");
    let connection = fixture.create(VERSION);
    seed(&connection);
    drop(connection);

    let result = summarize_from_db(&fixture.path, &period(), &["9".to_string()]).expect("summary");

    assert_eq!(result.transactions.revenue, 100_000);
    assert_eq!(result.products.revenue, 160_000);
    assert!(result
        .products
        .rows
        .iter()
        .all(|row| row.name != "Kantong plastik"));
}

#[test]
fn a_missing_file_and_a_newer_schema_are_structured_errors() {
    let missing = std::env::temp_dir().join("report-db-missing-never-created.sqlite");
    let _ = std::fs::remove_file(&missing);
    assert_eq!(
        summarize_from_db(&missing, &period(), &[]).unwrap_err(),
        ReportError::DatabaseUnavailable
    );
    assert!(!missing.exists(), "the reader must never create the file");

    let fixture = Fixture::new("future");
    let connection = fixture.create(99);
    drop(connection);
    assert!(matches!(
        summarize_from_db(&fixture.path, &period(), &[]).unwrap_err(),
        ReportError::UnsupportedSchema { found: 99, .. }
    ));
}

#[test]
fn keyset_pages_do_not_drop_or_duplicate_orders_with_equal_timestamps() {
    let fixture = Fixture::new("ties");
    let connection = fixture.create(VERSION);
    let same = NOW - 3_600_000;
    for id in 1..=1_200 {
        connection
            .execute(
                "INSERT INTO orders (id, customer_name, payment_method, grand_total, created_at, updated_at) \
                 VALUES (?1, 'Sama', 'Tunai', 1, ?2, ?2)",
                rusqlite::params![id, same],
            )
            .unwrap();
    }
    drop(connection);

    let result = summarize_from_db(&fixture.path, &period(), &[]).expect("summary");

    assert_eq!(result.scanned_orders, 1_200);
    assert_eq!(result.transactions.order_count, 1_200);
    assert_eq!(result.transactions.revenue, 1_200);
}

#[test]
fn the_sql_window_is_the_window_kotlin_passed_not_a_rederived_one() {
    let fixture = Fixture::new("caller-window");
    let connection = fixture.create(VERSION);
    for (id, created_at, total) in [
        (1, 1_000, 1_000),
        (2, 2_000, 2_000),
        (3, 3_000, 3_000),
        (4, 4_000, 4_000),
    ] {
        connection
            .execute(
                "INSERT INTO orders (id, customer_name, payment_method, grand_total, created_at, updated_at) \
                 VALUES (?1, 'Sama', 'Tunai', ?2, ?3, ?3)",
                rusqlite::params![id, total, created_at],
            )
            .expect("order");
    }
    drop(connection);

    // A two-hour slice that no `ReportPreset` can produce: if Rust re-derived
    // the period from `period()` it would count every order of the month.
    let bounds = PeriodBounds {
        start_millis: 2_000,
        end_millis: 4_000,
        zone_id: "UTC".to_string(),
    };
    let sliced = summarize_from_db_bounds(&fixture.path, &bounds, &[]).expect("sliced");

    assert_eq!(sliced.scanned_orders, 2);
    assert_eq!(sliced.transactions.order_count, 2);
    assert_eq!(sliced.transactions.revenue, 5_000);

    // The same file through the preset path still sees the whole month.
    let whole_month = summarize_from_db(&fixture.path, &period(), &[]).expect("month");
    assert_eq!(
        whole_month.scanned_orders, 0,
        "1970 orders are outside the month"
    );
}

#[test]
fn an_empty_or_inverted_caller_window_reads_nothing_instead_of_everything() {
    let fixture = Fixture::new("empty-window");
    let connection = fixture.create(VERSION);
    seed(&connection);
    drop(connection);

    for (start, end) in [(100, 100), (500, 100)] {
        let bounds = PeriodBounds {
            start_millis: start,
            end_millis: end,
            zone_id: "UTC".to_string(),
        };
        let result = summarize_from_db_bounds(&fixture.path, &bounds, &[]).expect("empty window");
        assert_eq!(result.scanned_orders, 0);
        assert_eq!(result.transactions.order_count, 0);
        assert_eq!(result.products.total_qty, 0);
    }
}

const DAY_MS: i64 = 86_400_000;

/// A window of `days` whole UTC days covering `NOW`: it starts at the midnight
/// before `NOW - days` and ends at the midnight after `NOW`.
fn window_of_days(days: i64) -> PeriodBounds {
    let today = NOW - NOW.rem_euclid(DAY_MS);
    PeriodBounds {
        start_millis: today + DAY_MS - days * DAY_MS,
        end_millis: today + DAY_MS,
        zone_id: "UTC".to_string(),
    }
}

#[test]
fn a_window_longer_than_the_cap_is_rejected_before_any_row_is_read() {
    let fixture = Fixture::new("range-cap");
    let connection = fixture.create(VERSION);
    seed(&connection);
    drop(connection);

    let too_long = summarize_from_db_bounds(&fixture.path, &window_of_days(400), &[])
        .expect_err("400 days must be rejected");
    assert_eq!(
        too_long,
        ReportError::RangeTooLong {
            days: 400,
            max_days: MAX_RANGE_DAYS,
        }
    );
    assert_eq!(
        too_long.user_message(),
        "Rentang terlalu panjang, perkecil rentangnya"
    );

    // A leap-year picker range (366 inclusive days) is exactly the limit.
    assert_eq!(MAX_RANGE_DAYS, 366);
    let at_limit = summarize_from_db_bounds(&fixture.path, &window_of_days(366), &[])
        .expect("366 days must still be readable");
    assert_eq!(
        at_limit.scanned_orders, 3,
        "seed has 2 recent and 1 old order"
    );

    assert!(matches!(
        summarize_from_db_bounds(&fixture.path, &window_of_days(367), &[]).unwrap_err(),
        ReportError::RangeTooLong { days: 367, .. }
    ));
}

#[test]
fn a_cancelled_token_stops_the_read_without_returning_a_partial_report() {
    let fixture = Fixture::new("cancel");
    let connection = fixture.create(VERSION);
    seed(&connection);
    drop(connection);
    let bounds = window_of_days(30);

    let token = CancelToken::new();
    token.cancel();
    assert_eq!(
        summarize_from_db_cancellable(&fixture.path, &bounds, &[], MAX_PAGES, &token).unwrap_err(),
        ReportError::Cancelled
    );

    let fresh = CancelToken::new();
    let result = summarize_from_db_cancellable(&fixture.path, &bounds, &[], MAX_PAGES, &fresh)
        .expect("an uncancelled token reads normally");
    assert_eq!(result.transactions.order_count, 2);
    assert!(!fresh.is_cancelled(), "the reader never cancels on its own");
}

fn item(product_id: &str, name: &str, price: i64, qty: u32) -> ReportItemInput {
    ReportItemInput {
        product_id: product_id.to_string(),
        name: name.to_string(),
        badge_label: "PB".to_string(),
        unit_price: price,
        qty,
        visible: true,
    }
}

fn order(id: i64, created_at: i64, total: i64, items: Vec<ReportItemInput>) -> ReportOrderInput {
    ReportOrderInput {
        id,
        created_at,
        grand_total: total,
        customer_name: format!("Pelanggan {id}"),
        payment_method: "Tunai".to_string(),
        items,
    }
}
