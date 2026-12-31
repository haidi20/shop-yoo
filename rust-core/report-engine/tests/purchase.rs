//! Supplier purchase summary and price-suggestion parity tests.

use std::path::PathBuf;

use report_engine::{
    suggest_purchase_price_from_db, suggest_purchase_prices_from_db, summarize_purchases_from_db,
    summarize_purchases_from_db_with_page_budget, PriceLookupRequest, PriceSuggestionMatch,
    ReportError, ReportPeriod, ReportPreset,
};
use rusqlite::Connection;

const NOW: i64 = 1_797_681_600_000;
const DAY_MS: i64 = 86_400_000;
const SCHEMA: i32 = 19;

fn period(preset: ReportPreset, zone_id: &str) -> ReportPeriod {
    ReportPeriod {
        preset,
        start_epoch_day: None,
        end_epoch_day: None,
        zone_id: zone_id.to_string(),
        now_millis: NOW,
    }
}

struct Fixture {
    path: PathBuf,
}

impl Fixture {
    fn new(name: &str) -> Self {
        let path = std::env::temp_dir().join(format!(
            "report-purchase-{name}-{}.sqlite",
            std::process::id()
        ));
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", path.display()));
        }
        Self { path }
    }

    fn create(&self, version: i32) -> Connection {
        let connection = Connection::open(&self.path).expect("open fixture");
        connection
            .execute_batch(
                "PRAGMA journal_mode = WAL;
                 PRAGMA foreign_keys = ON;
                 CREATE TABLE purchases (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     uid TEXT NOT NULL DEFAULT '',
                     supplier_name TEXT NOT NULL,
                     supplier_key TEXT NOT NULL,
                     purchased_at INTEGER NOT NULL,
                     items_total INTEGER NOT NULL,
                     shipping_idr INTEGER NOT NULL,
                     discount_idr INTEGER NOT NULL,
                     total_idr INTEGER NOT NULL,
                     paid_idr INTEGER NOT NULL,
                     note TEXT NOT NULL,
                     created_at INTEGER NOT NULL,
                     updated_at INTEGER NOT NULL,
                     updated_by TEXT NOT NULL DEFAULT ''
                 );
                 CREATE INDEX index_purchases_purchased_at_id
                     ON purchases(purchased_at, id);
                 CREATE INDEX index_purchases_supplier_key
                     ON purchases(supplier_key, purchased_at);
                 CREATE TABLE purchase_items (
                     id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                     purchase_id INTEGER NOT NULL,
                     product_id TEXT NOT NULL,
                     name TEXT NOT NULL,
                     unit TEXT NOT NULL,
                     qty_milli INTEGER NOT NULL,
                     unit_price INTEGER NOT NULL,
                     subtotal INTEGER NOT NULL,
                     position INTEGER NOT NULL,
                     FOREIGN KEY(purchase_id) REFERENCES purchases(id) ON DELETE CASCADE
                 );
                 CREATE INDEX index_purchase_items_purchase_id
                     ON purchase_items(purchase_id);
                 CREATE INDEX index_purchase_items_product_unit
                     ON purchase_items(product_id, unit);",
            )
            .expect("schema");
        connection
            .pragma_update(None, "user_version", version)
            .expect("user_version");
        connection
    }

    fn create_empty_file(&self) {
        let connection = Connection::open(&self.path).expect("open empty fixture");
        connection
            .pragma_update(None, "user_version", SCHEMA)
            .expect("user_version");
    }
}

impl Drop for Fixture {
    fn drop(&mut self) {
        for suffix in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{suffix}", self.path.display()));
        }
    }
}

fn insert_purchase(
    connection: &Connection,
    id: i64,
    supplier: &str,
    supplier_key: &str,
    purchased_at: i64,
    total: i64,
    paid: i64,
) {
    connection
        .execute(
            "INSERT INTO purchases (
                id, uid, supplier_name, supplier_key, purchased_at, items_total,
                shipping_idr, discount_idr, total_idr, paid_idr, note,
                created_at, updated_at, updated_by
             ) VALUES (?1, ?2, ?3, ?4, ?5, ?6, 0, 0, ?6, ?7, '', ?5, ?5, 'test')",
            rusqlite::params![
                id,
                format!("purchase-{id}"),
                supplier,
                supplier_key,
                purchased_at,
                total,
                paid
            ],
        )
        .expect("purchase");
}

fn insert_item(
    connection: &Connection,
    id: i64,
    purchase_id: i64,
    product_id: &str,
    unit: &str,
    price: i64,
) {
    connection
        .execute(
            "INSERT INTO purchase_items (
                id, purchase_id, product_id, name, unit, qty_milli,
                unit_price, subtotal, position
             ) VALUES (?1, ?2, ?3, 'Barang', ?4, 1000, ?5, ?5, 0)",
            rusqlite::params![id, purchase_id, product_id, unit, price],
        )
        .expect("purchase item");
}

#[test]
fn summarize_purchases_empty_period_is_zero_not_an_error() {
    let fixture = Fixture::new("empty");
    let connection = fixture.create(SCHEMA);
    drop(connection);

    let report = summarize_purchases_from_db(&fixture.path, &period(ReportPreset::Month, "UTC"))
        .expect("summary");
    assert_eq!(report.purchase_count, 0);
    assert_eq!(report.total_spend, 0);
    assert_eq!(report.total_paid, 0);
    assert_eq!(report.outstanding, 0);
    assert!(report.daily.is_empty());
}

#[test]
fn summarize_purchases_missing_table_is_empty_not_corrupt() {
    let fixture = Fixture::new("missing-table");
    fixture.create_empty_file();

    let report = summarize_purchases_from_db(&fixture.path, &period(ReportPreset::Month, "UTC"))
        .expect("summary");
    assert_eq!(report, Default::default());
}

#[test]
fn summarize_purchases_totals_and_all_time_outstanding() {
    let fixture = Fixture::new("totals");
    let connection = fixture.create(SCHEMA);
    let inside = NOW - 3_600_000;
    insert_purchase(
        &connection,
        1,
        "Toko Sinar",
        "toko-sinar",
        inside,
        100_000,
        60_000,
    );
    insert_purchase(
        &connection,
        2,
        "Pasar Pagi",
        "pasar-pagi",
        inside - DAY_MS,
        50_000,
        50_000,
    );
    insert_purchase(
        &connection,
        3,
        "Toko Lama",
        "toko-lama",
        NOW - 100 * DAY_MS,
        80_000,
        20_000,
    );
    drop(connection);

    let report = summarize_purchases_from_db(&fixture.path, &period(ReportPreset::Month, "UTC"))
        .expect("summary");
    assert_eq!(report.purchase_count, 2);
    assert_eq!(report.total_spend, 150_000);
    assert_eq!(report.total_paid, 110_000);
    assert_eq!(report.outstanding, 100_000);
    assert_eq!(report.daily.len(), 2);
    assert!(report
        .daily
        .windows(2)
        .all(|pair| pair[0].date < pair[1].date));
}

#[test]
fn summarize_purchases_matches_direct_sql_sums() {
    let fixture = Fixture::new("sql-parity");
    let connection = fixture.create(SCHEMA);
    let inside = NOW - 3_600_000;
    for id in 1..=25 {
        insert_purchase(
            &connection,
            id,
            if id % 2 == 0 {
                "Toko Sinar"
            } else {
                "Pasar Pagi"
            },
            if id % 2 == 0 {
                "toko-sinar"
            } else {
                "pasar-pagi"
            },
            inside - id * 1_000,
            id * 1_000,
            id * 300,
        );
    }
    let sql = connection
        .query_row(
            "SELECT COUNT(*), COALESCE(SUM(total_idr), 0), COALESCE(SUM(paid_idr), 0) \
             FROM purchases WHERE purchased_at >= ?1 AND purchased_at < ?2",
            rusqlite::params![NOW - DAY_MS, NOW + DAY_MS],
            |row| {
                Ok((
                    row.get::<_, i64>(0)?,
                    row.get::<_, i64>(1)?,
                    row.get::<_, i64>(2)?,
                ))
            },
        )
        .expect("direct sql");
    drop(connection);

    let report = summarize_purchases_from_db(&fixture.path, &period(ReportPreset::Month, "UTC"))
        .expect("summary");
    assert_eq!(i64::from(report.purchase_count), sql.0);
    assert_eq!(report.total_spend, sql.1);
    assert_eq!(report.total_paid, sql.2);
}

#[test]
fn summarize_purchases_keyset_reads_1200_rows_in_three_pages() {
    let fixture = Fixture::new("keyset");
    let connection = fixture.create(SCHEMA);
    let same_instant = NOW - 3_600_000;
    for id in 1..=1_200 {
        insert_purchase(
            &connection,
            id,
            "Toko Sinar",
            "toko-sinar",
            same_instant,
            1_000,
            400,
        );
    }
    drop(connection);

    let report = summarize_purchases_from_db_with_page_budget(
        &fixture.path,
        &period(ReportPreset::Month, "UTC"),
        3,
    )
    .expect("three pages are enough");
    assert_eq!(report.purchase_count, 1_200);
    assert_eq!(report.total_spend, 1_200_000);
    assert_eq!(report.total_paid, 480_000);
}

#[test]
fn summarize_purchases_accepts_schema_19_and_rejects_20() {
    let fixture = Fixture::new("schema");
    let connection = fixture.create(SCHEMA);
    drop(connection);
    assert!(
        summarize_purchases_from_db(&fixture.path, &period(ReportPreset::Month, "UTC")).is_ok()
    );

    let future = Connection::open(&fixture.path).expect("reopen");
    future
        .pragma_update(None, "user_version", 20)
        .expect("version");
    drop(future);
    assert!(matches!(
        summarize_purchases_from_db(&fixture.path, &period(ReportPreset::Month, "UTC")),
        Err(ReportError::UnsupportedSchema {
            found: 20,
            max: 19,
            ..
        })
    ));
}

#[test]
fn summarize_purchases_rejects_negative_amounts_as_malformed() {
    for (total, paid, name) in [(-1, 0, "total"), (0, -1, "paid")] {
        let fixture = Fixture::new(name);
        let connection = fixture.create(SCHEMA);
        insert_purchase(&connection, 1, "Toko", "toko", NOW - 1000, total, paid);
        drop(connection);

        assert!(matches!(
            summarize_purchases_from_db(&fixture.path, &period(ReportPreset::Month, "UTC")),
            Err(ReportError::MalformedRow { .. })
        ));
    }
}

#[test]
fn summarize_purchases_overflow_is_structured() {
    let fixture = Fixture::new("overflow");
    let connection = fixture.create(SCHEMA);
    insert_purchase(&connection, 1, "Toko", "toko", NOW - 1000, i64::MAX, 0);
    insert_purchase(&connection, 2, "Toko", "toko", NOW - 2000, i64::MAX, 0);
    drop(connection);

    assert_eq!(
        summarize_purchases_from_db(&fixture.path, &period(ReportPreset::Month, "UTC"))
            .unwrap_err(),
        ReportError::Overflow
    );
}

#[test]
fn suggest_price_prefers_same_supplier_over_a_newer_other_supplier() {
    let fixture = Fixture::new("same-supplier");
    let connection = fixture.create(SCHEMA);
    insert_purchase(
        &connection,
        1,
        "Toko Sinar",
        "toko-sinar",
        NOW - 2 * DAY_MS,
        16_000,
        16_000,
    );
    insert_item(&connection, 1, 1, "p1", "kg", 16_000);
    insert_purchase(
        &connection,
        2,
        "Pasar Pagi",
        "pasar-pagi",
        NOW - DAY_MS,
        20_000,
        20_000,
    );
    insert_item(&connection, 2, 2, "p1", "kg", 20_000);
    drop(connection);

    let suggestion = suggest_purchase_price_from_db(&fixture.path, "p1", "kg", "toko-sinar")
        .expect("suggestion")
        .expect("history");
    assert_eq!(suggestion.price_idr, 16_000);
    assert_eq!(suggestion.supplier_name, "Toko Sinar");
    assert_eq!(suggestion.match_kind, PriceSuggestionMatch::SameSupplier);
}

#[test]
fn suggest_price_falls_back_to_the_most_recent_other_supplier() {
    let fixture = Fixture::new("other-supplier");
    let connection = fixture.create(SCHEMA);
    insert_purchase(
        &connection,
        1,
        "Toko Sinar",
        "toko-sinar",
        NOW - 2 * DAY_MS,
        16_000,
        16_000,
    );
    insert_item(&connection, 1, 1, "p1", "kg", 16_000);
    insert_purchase(
        &connection,
        2,
        "Pasar Pagi",
        "pasar-pagi",
        NOW - DAY_MS,
        20_000,
        20_000,
    );
    insert_item(&connection, 2, 2, "p1", "kg", 20_000);
    drop(connection);

    let suggestion = suggest_purchase_price_from_db(&fixture.path, "p1", "kg", "toko-baru")
        .expect("suggestion")
        .expect("history");
    assert_eq!(suggestion.price_idr, 20_000);
    assert_eq!(suggestion.supplier_name, "Pasar Pagi");
    assert_eq!(suggestion.match_kind, PriceSuggestionMatch::OtherSupplier);
}

#[test]
fn suggest_price_returns_none_without_paid_history() {
    let fixture = Fixture::new("no-history");
    let connection = fixture.create(SCHEMA);
    insert_purchase(
        &connection,
        1,
        "Toko Sinar",
        "toko-sinar",
        NOW - DAY_MS,
        0,
        0,
    );
    insert_item(&connection, 1, 1, "p1", "kg", 0);
    drop(connection);

    assert_eq!(
        suggest_purchase_price_from_db(&fixture.path, "p1", "kg", "toko-sinar").expect("query"),
        None
    );
}

#[test]
fn suggest_price_skips_zero_price_bonus_rows() {
    let fixture = Fixture::new("skip-zero");
    let connection = fixture.create(SCHEMA);
    insert_purchase(
        &connection,
        1,
        "Toko Sinar",
        "toko-sinar",
        NOW - 2 * DAY_MS,
        15_000,
        15_000,
    );
    insert_item(&connection, 1, 1, "p1", "kg", 15_000);
    insert_purchase(
        &connection,
        2,
        "Toko Sinar",
        "toko-sinar",
        NOW - DAY_MS,
        0,
        0,
    );
    insert_item(&connection, 2, 2, "p1", "kg", 0);
    drop(connection);

    let suggestion = suggest_purchase_price_from_db(&fixture.path, "p1", "kg", "toko-sinar")
        .expect("suggestion")
        .expect("history");
    assert_eq!(suggestion.price_idr, 15_000);
}

#[test]
fn suggest_price_never_mixes_units_or_products() {
    let fixture = Fixture::new("unit-mismatch");
    let connection = fixture.create(SCHEMA);
    insert_purchase(
        &connection,
        1,
        "Toko Sinar",
        "toko-sinar",
        NOW - DAY_MS,
        16_000,
        16_000,
    );
    insert_item(&connection, 1, 1, "p1", "kg", 16_000);
    drop(connection);

    assert_eq!(
        suggest_purchase_price_from_db(&fixture.path, "p1", "gram", "toko-sinar").expect("unit"),
        None
    );
    assert_eq!(
        suggest_purchase_price_from_db(&fixture.path, "p2", "kg", "toko-sinar").expect("product"),
        None
    );
}

#[test]
fn suggest_price_accepts_empty_supplier_key_and_legacy_blank_supplier() {
    let fixture = Fixture::new("legacy-supplier");
    let connection = fixture.create(SCHEMA);
    insert_purchase(&connection, 1, "", "", NOW - DAY_MS, 12_000, 12_000);
    insert_item(&connection, 1, 1, "p1", "kg", 12_000);
    drop(connection);

    for key in ["", "toko-baru"] {
        let suggestion = suggest_purchase_price_from_db(&fixture.path, "p1", "kg", key)
            .expect("suggestion")
            .expect("history");
        assert_eq!(suggestion.price_idr, 12_000);
        assert_eq!(suggestion.supplier_name, "");
        assert_eq!(suggestion.match_kind, PriceSuggestionMatch::OtherSupplier);
    }
}

#[test]
fn suggest_price_only_reads_the_eight_newest_rows() {
    let fixture = Fixture::new("limit-eight");
    let connection = fixture.create(SCHEMA);
    for index in 0..8 {
        let id = i64::from(index) + 1;
        insert_purchase(
            &connection,
            id,
            "Pasar Pagi",
            "pasar-pagi",
            NOW - (9 - id) * DAY_MS,
            20_000 + id,
            20_000 + id,
        );
        insert_item(&connection, id, id, "p1", "kg", 20_000 + id);
    }
    insert_purchase(
        &connection,
        9,
        "Toko Sinar",
        "toko-sinar",
        NOW - 20 * DAY_MS,
        16_000,
        16_000,
    );
    insert_item(&connection, 9, 9, "p1", "kg", 16_000);
    drop(connection);

    let suggestion = suggest_purchase_price_from_db(&fixture.path, "p1", "kg", "toko-sinar")
        .expect("suggestion")
        .expect("history");
    assert_eq!(suggestion.price_idr, 20_008);
    assert_eq!(suggestion.match_kind, PriceSuggestionMatch::OtherSupplier);
}

#[test]
fn suggest_price_still_reads_history_of_a_deleted_catalog_product() {
    let fixture = Fixture::new("deleted-product");
    let connection = fixture.create(SCHEMA);
    insert_purchase(
        &connection,
        1,
        "Toko Sinar",
        "toko-sinar",
        NOW - DAY_MS,
        16_000,
        16_000,
    );
    insert_item(&connection, 1, 1, "deleted-product", "kg", 16_000);
    drop(connection);

    let suggestion =
        suggest_purchase_price_from_db(&fixture.path, "deleted-product", "kg", "toko-sinar")
            .expect("suggestion")
            .expect("history");
    assert_eq!(suggestion.price_idr, 16_000);
}

fn lookup(product_id: &str, unit: &str) -> PriceLookupRequest {
    PriceLookupRequest {
        product_id: product_id.to_string(),
        unit: unit.to_string(),
    }
}

#[test]
fn batch_price_lookup_matches_the_single_lookup_for_every_pair() {
    let fixture = Fixture::new("batch-parity");
    let connection = fixture.create(SCHEMA);
    for (index, (product, unit, price)) in [
        ("p1", "kg", 16_000),
        ("p1", "pcs", 2_000),
        ("p2", "kg", 9_500),
    ]
    .into_iter()
    .enumerate()
    {
        let id = index as i64 + 1;
        insert_purchase(
            &connection,
            id,
            "Toko Sinar",
            "toko-sinar",
            NOW - id * DAY_MS,
            price,
            price,
        );
        insert_item(&connection, id, id, product, unit, price);
    }
    insert_item(&connection, 99, 1, "p1", "kg", 15_000);
    drop(connection);

    let requests = vec![
        lookup("p1", "kg"),
        lookup("p1", "pcs"),
        lookup("p2", "kg"),
        lookup("missing", "kg"),
    ];
    let batch = suggest_purchase_prices_from_db(&fixture.path, &requests, "toko-sinar")
        .expect("batch lookup");
    assert_eq!(batch.len(), requests.len());
    for (request, batched) in requests.iter().zip(batch.iter()) {
        let single = suggest_purchase_price_from_db(
            &fixture.path,
            &request.product_id,
            &request.unit,
            "toko-sinar",
        )
        .expect("single lookup");
        assert_eq!(&single, batched, "{request:?}");
    }
    assert!(batch[3].is_none(), "unknown pair has no suggestion");
}

#[test]
fn summarize_purchases_all_preset_covers_every_purchase() {
    // The purchase summary has no 366-day cap: `All` starts at 1970 so the
    // Pembelian screen can show the whole history instead of failing with
    // `RangeTooLong` like the report and period export do.
    let fixture = Fixture::new("all-preset");
    let connection = fixture.create(SCHEMA);
    insert_purchase(
        &connection,
        1,
        "Toko Lama",
        "toko-lama",
        NOW - 900 * DAY_MS,
        50_000,
        50_000,
    );
    insert_purchase(
        &connection,
        2,
        "Toko Sinar",
        "toko-sinar",
        NOW - 3_600_000,
        100_000,
        100_000,
    );
    drop(connection);

    let report = summarize_purchases_from_db(&fixture.path, &period(ReportPreset::All, "UTC"))
        .expect("all-time summary must not hit the report range cap");
    assert_eq!(report.purchase_count, 2);
    assert_eq!(report.total_spend, 150_000);
    assert_eq!(report.outstanding, 0);
}

#[test]
fn batch_price_lookup_returns_an_empty_vector_without_requests() {
    let fixture = Fixture::new("batch-empty");
    fixture.create(SCHEMA);

    let batch =
        suggest_purchase_prices_from_db(&fixture.path, &[], "toko-sinar").expect("empty lookup");
    assert!(batch.is_empty());
}

#[test]
fn batch_price_lookup_returns_all_none_when_purchase_tables_are_absent() {
    let fixture = Fixture::new("batch-old-schema");
    let connection = fixture.create(SCHEMA);
    connection
        .execute_batch("DROP TABLE purchase_items; DROP TABLE purchases;")
        .expect("drop purchase tables");
    drop(connection);

    let batch = suggest_purchase_prices_from_db(
        &fixture.path,
        &[lookup("p1", "kg"), lookup("p2", "pcs")],
        "toko-sinar",
    )
    .expect("missing tables are not an error");
    assert_eq!(batch, vec![None, None]);
}
