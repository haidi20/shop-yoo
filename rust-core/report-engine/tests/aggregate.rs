use report_engine::{
    date_to_epoch_day, summarize_products, summarize_transactions, ReportItemInput,
    ReportOrderInput, ReportPeriod, ReportPreset,
};

const NOW: i64 = 1_797_681_600_000; // 2026-12-19 12:00 UTC

fn utc_day(day: u32) -> i64 {
    chrono::NaiveDate::from_ymd_opt(2026, 12, day)
        .unwrap()
        .and_hms_opt(12, 0, 0)
        .unwrap()
        .and_utc()
        .timestamp_millis()
}

fn period(preset: ReportPreset) -> ReportPeriod {
    ReportPeriod {
        preset,
        start_epoch_day: None,
        end_epoch_day: None,
        zone_id: "UTC".to_string(),
        now_millis: NOW,
    }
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
        customer_name: "Bu Ani".to_string(),
        payment_method: "QRIS".to_string(),
        items,
    }
}

#[test]
fn transaction_revenue_uses_grand_total_and_skips_outside_period() {
    let orders = vec![
        order(
            1,
            utc_day(18),
            100_000,
            vec![item("1", "Pempek bulat", 80_000, 1)],
        ),
        order(2, utc_day(19), 55_000, vec![item("2", "Pemsoy", 50_000, 1)]),
        order(3, utc_day(19), 30_000, vec![]),
    ];
    let report = summarize_transactions(&period(ReportPreset::Today), &orders).unwrap();
    assert_eq!(report.order_count, 2);
    assert_eq!(report.revenue, 85_000);
    assert_eq!(report.average, 42_500);
    assert_eq!(report.daily.len(), 1);
    assert_eq!(report.daily[0].date, "2026-12-19");
    assert_eq!(report.daily[0].order_count, 2);
    assert_eq!(report.daily[0].revenue, 85_000);
}

#[test]
fn average_floors_and_empty_is_zero() {
    let orders = vec![
        order(1, utc_day(19), 10_000, vec![]),
        order(2, utc_day(19), 10_001, vec![]),
    ];
    let report = summarize_transactions(&period(ReportPreset::Today), &orders).unwrap();
    assert_eq!(report.average, 10_000);

    let empty = summarize_transactions(&period(ReportPreset::Today), &[]).unwrap();
    assert_eq!(empty.order_count, 0);
    assert_eq!(empty.revenue, 0);
    assert_eq!(empty.average, 0);
    assert!(empty.daily.is_empty());
}

#[test]
fn products_group_by_id_and_keep_the_newest_name() {
    let orders = vec![
        order(
            1,
            utc_day(19),
            0,
            vec![item("1", "Pempek bulat", 80_000, 2)],
        ),
        order(
            2,
            utc_day(19) + 1,
            0,
            vec![item("1", "Pempek bulat besar", 80_000, 1)],
        ),
    ];
    let report = summarize_products(&period(ReportPreset::Today), &orders).unwrap();
    assert_eq!(report.rows.len(), 1);
    assert_eq!(report.total_qty, 3);
    assert_eq!(report.revenue, 240_000);
    assert_eq!(report.rows[0].name, "Pempek bulat besar");
}

#[test]
fn products_without_id_fall_back_to_normalized_name() {
    let orders = vec![
        order(
            1,
            utc_day(19),
            0,
            vec![item("", "  Cuko   ekstra ", 15_000, 1)],
        ),
        order(2, utc_day(19), 0, vec![item("", "cuko ekstra", 15_000, 1)]),
    ];
    let report = summarize_products(&period(ReportPreset::Today), &orders).unwrap();
    assert_eq!(report.rows.len(), 1);
    assert_eq!(report.rows[0].qty, 2);
}

#[test]
fn products_are_ordered_deterministically() {
    let orders = vec![order(
        1,
        utc_day(19),
        0,
        vec![
            item("b", "B", 10_000, 1),
            item("a", "A", 10_000, 1),
            item("c", "C", 20_000, 1),
        ],
    )];
    let report = summarize_products(&period(ReportPreset::Today), &orders).unwrap();
    let names: Vec<_> = report.rows.iter().map(|row| row.name.as_str()).collect();
    assert_eq!(names, vec!["C", "A", "B"]);
}

#[test]
fn catalog_less_orders_stay_in_transactions_but_not_products() {
    let orders = vec![order(1, utc_day(19), 25_000, vec![])];
    let transactions = summarize_transactions(&period(ReportPreset::Today), &orders).unwrap();
    let products = summarize_products(&period(ReportPreset::Today), &orders).unwrap();
    assert_eq!(transactions.order_count, 1);
    assert!(products.rows.is_empty());
}

#[test]
fn transaction_rows_are_newest_first_with_item_counts() {
    let orders = vec![
        order(
            1,
            utc_day(19),
            40_000,
            vec![item("1", "Pempek bulat", 20_000, 2)],
        ),
        order(2, utc_day(19) + 3_600_000, 25_000, vec![]),
        order(
            3,
            utc_day(19) + 1_800_000,
            10_000,
            vec![item("2", "Pemsoy", 10_000, 1)],
        ),
    ];
    let report = summarize_transactions(&period(ReportPreset::Today), &orders).unwrap();
    let ids: Vec<i64> = report.rows.iter().map(|row| row.id).collect();
    assert_eq!(ids, vec![2, 3, 1]);
    assert_eq!(report.rows[0].item_count, 0);
    assert_eq!(report.rows[2].item_count, 2);
    assert_eq!(report.rows[0].date, "2026-12-19");
    assert_eq!(report.rows[0].customer_name, "Bu Ani");
}

#[test]
fn range_filters_items_inclusively() {
    let start = date_to_epoch_day(chrono::NaiveDate::from_ymd_opt(2026, 12, 18).unwrap());
    let end = date_to_epoch_day(chrono::NaiveDate::from_ymd_opt(2026, 12, 19).unwrap());
    let mut range = period(ReportPreset::Range);
    range.start_epoch_day = Some(start);
    range.end_epoch_day = Some(end);
    let orders = vec![
        order(1, utc_day(17), 10_000, vec![]),
        order(2, utc_day(18), 20_000, vec![]),
        order(3, utc_day(19), 30_000, vec![]),
    ];
    let report = summarize_transactions(&range, &orders).unwrap();
    assert_eq!(report.order_count, 2);
    assert_eq!(report.revenue, 50_000);
}

#[test]
fn hidden_products_leave_the_products_tab_but_stay_in_transactions() {
    let mut hidden = item("9", "Kantong plastik", 500, 3);
    hidden.visible = false;
    let orders = vec![order(
        1,
        utc_day(19) + 3_600_000,
        81_500,
        vec![item("1", "Pempek bulat", 80_000, 1), hidden],
    )];
    let products = summarize_products(&period(ReportPreset::Today), &orders).unwrap();
    assert_eq!(products.rows.len(), 1);
    assert_eq!(products.rows[0].name, "Pempek bulat");
    assert_eq!(products.total_qty, 1);
    assert_eq!(products.revenue, 80_000);
    let transactions = summarize_transactions(&period(ReportPreset::Today), &orders).unwrap();
    assert_eq!(transactions.order_count, 1);
    assert_eq!(transactions.revenue, 81_500);
}
