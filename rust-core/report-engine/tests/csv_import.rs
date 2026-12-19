//! Reading the warung sales CSV and mapping its columns to the JSONL catalog.
//!
//! The fixture mirrors the owner's spreadsheet layout (three header lines,
//! month blocks, a monthly `TOTAL`, multi-line stock notes) with fake
//! customers and no phone numbers.

use chrono::NaiveDate;
use chrono_tz::Tz;
use report_engine::transfer::csv::{
    kind_for_catalog_name, parse_sales_csv, template_sales_csv, ProductKind, SALES_COLUMNS,
};

const ZONE: &str = "Asia/Makassar";

const FIXTURE: &str = "\
,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,
No.,TANGGAL,NAMA,TT/IG/WA,Qty (bks),,,,THERMAL BAG,,CUKO,,ALAMAT,HARGA,,,,TAS,,CUKO,,DISC/PROMO,TOTAL,KETERANGAN,KEUNTUNGAN,,,,THERMAL BAG,,CUKO,,
,,,,BULAT,PEMSOY,SELAM,LENJER,BESAR,KECIL,250ml,150ml,,BULAT,PEMSOY,SELAM,LENJER,BESAR,KECIL,250ml,150ml,,,,BULAT,PEMSOY,SELAM,LENJER,BESAR,KECIL,250ml,150ml,
OKTOBER 2026,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,
\"UPDATE STOK
- bulat : sisa 45bks + BARU 75 bks = 120 bks
- pemsoy : sisa 9 bks + BARU 75 bks = 84 bks\",,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,
1,1 October 2026,Pelanggan 1,WA,3,,,,,,,,,\"80,000\",\"50,000\",\"87,000\",\"85,000\",\"8,000\",\"6,000\",\"15,000\",\"9,000\",,\"240,000\",,\"75,000\",0,0,0,0,0,0,0,
2,1 October 2026,Pelanggan 2,WA,,1,,,,,,,,\"75,000\",\"45,000\",\"77,000\",\"75,000\",\"8,000\",\"6,000\",\"15,000\",\"9,000\",,\"45,000\",,0,\"11,500\",0,0,0,0,0,0,
3,2 October 2026,R - Pelanggan 3,WA,25,30,,,,,2,,,\"70,000\",\"45,000\",\"77,000\",\"75,000\",\"8,000\",\"6,000\",\"13,000\",\"9,000\",,\"3,126,000\",,\"375,000\",\"345,000\",0,0,0,0,0,\"6,000\",0,
4,2 October 2026,Pelanggan 4,WA,3,,,,,,,,,\"70,000\",\"45,000\",\"77,000\",\"75,000\",\"8,000\",\"6,000\",\"15,000\",\"9,000\",,\"210,000\",,\"45,000\",0,0,0,0,0,0,0,
TOTAL,,,,110,76,19,6,7,0,7,0,,,,,,,,,,,,,\"2,240,000\",\"1,074,000\",\"465,500\",\"150,000\",\"28,000\",0,\"31,000\",0,\"3,988,500\"
,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,
NOVEMBER 2026,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,
1,1 November 2026,Pelanggan 5,WA,8,6,4,,,,,,,\"80,000\",\"50,000\",\"87,000\",\"85,000\",\"8,000\",\"6,000\",\"15,000\",\"9,000\",,\"1,288,000\",,\"200,000\",\"99,000\",\"98,000\",0,0,0,0,0,
,7 November 2026,Pelanggan 6,WA,,1,,,,,,,,\"80,000\",\"50,000\",\"87,000\",\"85,000\",\"8,000\",\"6,000\",\"15,000\",\"9,000\",,\"50,000\",,0,\"16,500\",0,0,0,0,0,0,
2,10 November 2026,Pelanggan 7,WA,5,4,1,,4,,4,,,\"80,000\",\"50,000\",\"87,000\",\"85,000\",\"8,000\",\"6,000\",\"15,000\",\"9,000\",,\"755,000\",,\"125,000\",\"66,000\",\"24,500\",0,\"16,000\",0,0,\"26,000\",
,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,
DESEMBER 2026,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,,
,,,WA,,,,,,,,,,\"80,000\",\"50,000\",\"87,000\",\"85,000\",\"8,000\",\"6,000\",\"15,000\",\"9,000\",,0,,0,0,0,0,0,0,0,0,
,,,WA,,,,,,,,,,,,,,,,,,,,,0,0,0,0,0,0,0,0,
";

fn zone() -> Tz {
    ZONE.parse().expect("zone fixture is valid")
}

#[test]
fn reads_every_sale_row_and_ignores_non_sales() {
    let file = parse_sales_csv(FIXTURE, zone()).expect("fixture parses");

    assert!(file.errors.is_empty(), "errors: {:?}", file.errors);
    let numbers: Vec<Option<u32>> = file.sales.iter().map(|sale| sale.number).collect();
    assert_eq!(
        numbers,
        vec![Some(1), Some(2), Some(3), Some(4), Some(1), None, Some(2)],
        "sales keep file order; a blank No. stays unknown"
    );
    // 2 header lines, 1 blank, 1 month header, 1 stock note, 1 TOTAL, 1 blank,
    // 1 month header, 1 blank, 1 month header, 2 placeholder rows.
    assert_eq!(file.ignored_rows, 12);
}

#[test]
fn names_follow_the_jsonl_catalog_not_the_csv_abbreviations() {
    let file = parse_sales_csv(FIXTURE, zone()).expect("fixture parses");
    let third = &file.sales[2];

    let names: Vec<&str> = third.items.iter().map(|item| item.name.as_str()).collect();
    assert_eq!(
        names,
        vec!["Pempek bulat", "Pempek siomay", "Extra cuko ±250 ml"]
    );
    assert_eq!(third.items[0].qty, 25);
    assert_eq!(third.items[1].qty, 30);
    assert_eq!(third.items[2].qty, 2);
    assert_eq!(third.items[2].price, 13_000);
}

#[test]
fn repeated_headers_are_resolved_by_position() {
    let file = parse_sales_csv(FIXTURE, zone()).expect("fixture parses");
    let row = &file.sales[6];

    // THERMAL BAG besar=4, CUKO 250ml=4 on the same row.
    let by_kind = |kind: ProductKind| row.items.iter().find(|item| item.kind == Some(kind));
    assert_eq!(
        by_kind(ProductKind::ThermalBagBesar).map(|i| i.qty),
        Some(4)
    );
    assert_eq!(by_kind(ProductKind::Cuko250).map(|i| i.qty), Some(4));
    assert_eq!(by_kind(ProductKind::Cuko150), None);
    assert_eq!(
        by_kind(ProductKind::ThermalBagBesar).map(|i| i.price),
        Some(8_000)
    );
    assert_eq!(by_kind(ProductKind::Cuko250).map(|i| i.price), Some(15_000));
}

#[test]
fn dates_are_english_text_and_convert_to_store_zone_midnight() {
    let file = parse_sales_csv(FIXTURE, zone()).expect("fixture parses");
    let first = &file.sales[0];

    assert_eq!(first.date, NaiveDate::from_ymd_opt(2026, 10, 1).unwrap());
    // 2026-10-01 00:00 WITA (UTC+8) is 2026-09-30 16:00 UTC.
    let expected = NaiveDate::from_ymd_opt(2026, 10, 1)
        .unwrap()
        .and_hms_opt(0, 0, 0)
        .unwrap()
        .and_utc()
        .timestamp_millis()
        - 8 * 3_600_000;
    assert_eq!(first.created_at, expected);
}

#[test]
fn totals_are_parsed_and_can_be_checked_against_items() {
    let file = parse_sales_csv(FIXTURE, zone()).expect("fixture parses");
    let row = &file.sales[2];

    assert_eq!(row.total, Some(3_126_000));
    assert_eq!(row.computed_total(), 25 * 70_000 + 30 * 45_000 + 2 * 13_000);
    assert_eq!(
        row.total,
        Some(row.computed_total()),
        "fixture is consistent"
    );
}

#[test]
fn customer_text_is_kept_verbatim() {
    let file = parse_sales_csv(FIXTURE, zone()).expect("fixture parses");
    assert_eq!(file.sales[2].customer, "R - Pelanggan 3");
}

#[test]
fn bad_row_is_reported_with_its_line_without_stopping_the_file() {
    let broken = FIXTURE.replace(
        "1,1 October 2026,Pelanggan 1",
        "1,31 Februari 2026,Pelanggan 1",
    );
    let file = parse_sales_csv(&broken, zone()).expect("file still parses");

    assert_eq!(file.errors.len(), 1);
    let error = &file.errors[0];
    // Header lines 1-3, month header 4, the three-line stock note 5-7, so the
    // first sale row starts at line 8.
    assert_eq!(error.line, 8, "line of the row in the fixture");
    assert!(
        error.reason.contains("31 Februari 2026"),
        "{}",
        error.reason
    );
    assert_eq!(file.sales.len(), 6);
}

#[test]
fn unclosed_quote_is_rejected_as_unreadable() {
    let broken = format!("{FIXTURE}1,1 Desember 2026,\"Pelanggan 8");
    let error = parse_sales_csv(&broken, zone()).expect_err("open quote");
    assert!(matches!(
        error,
        report_engine::transfer::TransferError::FileUnreadable
    ));
}

#[test]
fn crlf_input_parses_the_same_as_lf() {
    let crlf = FIXTURE.replace('\n', "\r\n");
    let lf = parse_sales_csv(FIXTURE, zone()).expect("lf");
    let windows = parse_sales_csv(&crlf, zone()).expect("crlf");
    assert_eq!(lf, windows);
}

#[test]
fn utf8_bom_is_stripped() {
    let with_bom = format!("\u{feff}{FIXTURE}");
    let file = parse_sales_csv(&with_bom, zone()).expect("bom");
    assert_eq!(file.sales.len(), 7);
}

#[test]
fn catalog_names_map_back_to_their_column() {
    for column in SALES_COLUMNS {
        assert_eq!(
            kind_for_catalog_name(column.kind.jsonl_name()),
            Some(column.kind)
        );
    }
    // Spelling variants are normalised, not guessed.
    assert_eq!(
        kind_for_catalog_name("extra cuko +-250 ML"),
        Some(ProductKind::Cuko250)
    );
    assert_eq!(
        kind_for_catalog_name("  Thermal   Bag BESAR "),
        Some(ProductKind::ThermalBagBesar)
    );
    // Unknown names stay unknown, including a known name with extra words.
    assert_eq!(kind_for_catalog_name("Kentang mustofa"), None);
    assert_eq!(
        kind_for_catalog_name("Extra cuko (bulat, selam, lenjer)"),
        None
    );
}

#[test]
fn jsonl_names_of_the_columns_are_the_catalog_names() {
    let names: Vec<&str> = SALES_COLUMNS
        .iter()
        .map(|column| column.kind.jsonl_name())
        .collect();
    assert_eq!(
        names,
        vec![
            "Pempek bulat",
            "Pempek siomay",
            "Pempek kapal selam",
            "Pempek lenjer",
            "Thermal bag besar",
            "Thermal bag kecil",
            "Extra cuko ±250 ml",
            "Extra cuko ±150 ml",
        ]
    );
}

#[test]
fn empty_file_yields_nothing() {
    let file = parse_sales_csv("", zone()).expect("empty");
    assert_eq!(file, Default::default());
}

/// Hand-written format: one row per product, grouped by date and customer.
const NAMED: &str = "\
tanggal,nama,produk,jumlah,harga,total,diskon,bayar,keterangan
01/10/2026,Ani,Pempek bulat,2,80000,,,,catatan satu
01/10/2026,Ani,Extra cuko \u{b1}250 ml,1,15000,175000,5000,Cash,
02/10/2026,,pemsoy,1,50000,50000,,,
";

#[test]
fn named_format_groups_rows_of_one_order() {
    let file = parse_sales_csv(NAMED, zone()).expect("named parses");

    assert!(file.errors.is_empty(), "errors: {:?}", file.errors);
    assert_eq!(file.sales.len(), 2, "two orders");
    let first = &file.sales[0];
    assert_eq!(first.customer, "Ani");
    assert_eq!(first.items.len(), 2);
    assert_eq!(first.items[0].name, "Pempek bulat");
    assert_eq!(first.items[1].name, "Extra cuko \u{b1}250 ml");
    assert_eq!(first.total, Some(175_000));
    assert_eq!(first.discount, 5_000);
    assert_eq!(first.note, "catatan satu");
    // 01/10/2026 00:00 WITA.
    let expected = NaiveDate::from_ymd_opt(2026, 10, 1)
        .unwrap()
        .and_hms_opt(0, 0, 0)
        .unwrap()
        .and_utc()
        .timestamp_millis()
        - 8 * 3_600_000;
    assert_eq!(first.created_at, expected);
    // No total written: the sum of the rows is used.
    assert_eq!(file.sales[1].total, Some(50_000));
}

#[test]
fn named_format_accepts_dates_years_short_and_semicolons() {
    let text = NAMED
        .replace("01/10/2026", "2026-10-01")
        .replace("02/10/2026", "2-10-26")
        .replace(',', ";");
    let file = parse_sales_csv(&text, zone()).expect("named parses");

    assert!(file.errors.is_empty(), "errors: {:?}", file.errors);
    assert_eq!(file.sales.len(), 2);
    assert_eq!(
        file.sales[0].date,
        NaiveDate::from_ymd_opt(2026, 10, 1).unwrap()
    );
    assert_eq!(
        file.sales[1].date,
        NaiveDate::from_ymd_opt(2026, 10, 2).unwrap()
    );
    assert_eq!(file.sales[0].items.len(), 2);
}

#[test]
fn named_format_keeps_unknown_products_and_reports_bad_rows() {
    let text = NAMED.replace(
        "02/10/2026,,pemsoy,1,50000,50000,,,",
        "02/10/2026,,Kentang mustofa 400 gram,1,87000,87000,,,\n\
         03/10/2026,,Pempek bulat,,80000,,,,\n\
         04/10/2026,,Pempek bulat,1,abc,,,,",
    );
    let file = parse_sales_csv(&text, zone()).expect("named parses");

    let kentang = &file.sales[1].items[0];
    assert_eq!(kentang.kind, None);
    assert_eq!(kentang.name, "Kentang mustofa 400 gram");
    assert_eq!(kentang.badge(), "PR");
    assert_eq!(file.errors.len(), 2);
    assert!(file.errors[0].reason.contains("jumlah"));
    assert!(file.errors[1].reason.contains("harga"));
}

#[test]
fn template_is_the_named_header_and_parses_cleanly() {
    let template = template_sales_csv();
    let file = parse_sales_csv(&template, zone()).expect("template parses");

    assert!(file.errors.is_empty(), "errors: {:?}", file.errors);
    assert_eq!(file.sales.len(), 2);
    assert_eq!(file.sales[0].items.len(), 2);
}
