//! Reading the hand-written sales CSV of the warung.
//!
//! The owner keeps her sales in a spreadsheet: one block per month, a header
//! row with the product categories, then one row per sale. The product names
//! there are abbreviations (`PEMSOY`, `CUKO 250ml`), while the JSONL backup is
//! the canonical catalog, so every column is mapped to the JSONL product name.
//!
//! Only parsing happens here: this module turns the file into typed sales,
//! ignoring month totals, stock notes and empty rows. Nothing touches a
//! database; the upsert is decided elsewhere.

use chrono::{Datelike, NaiveDate};
use chrono_tz::Tz;

use super::error::TransferError;

/// Product columns of the sales block, in file order.
///
/// Position, not the header label, decides the meaning: the file repeats the
/// headers `THERMAL BAG` and `CUKO` for two different columns each.
pub const SALES_COLUMNS: [SalesColumn; 8] = [
    SalesColumn::new(ProductKind::PempekBulat, 4, 13),
    SalesColumn::new(ProductKind::PempekSiomay, 5, 14),
    SalesColumn::new(ProductKind::PempekKapalSelam, 6, 15),
    SalesColumn::new(ProductKind::PempekLenjer, 7, 16),
    SalesColumn::new(ProductKind::ThermalBagBesar, 8, 17),
    SalesColumn::new(ProductKind::ThermalBagKecil, 9, 18),
    SalesColumn::new(ProductKind::Cuko250, 10, 19),
    SalesColumn::new(ProductKind::Cuko150, 11, 20),
];

/// Quantity column of `No.`.
const COL_NUMBER: usize = 0;
/// Date column.
const COL_DATE: usize = 1;
/// Customer name column.
const COL_CUSTOMER: usize = 2;
/// Total column (text such as `"240,000"`).
const COL_TOTAL: usize = 22;

/// A product family the CSV tracks.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ProductKind {
    /// `BULAT`.
    PempekBulat,
    /// `PEMSOY`.
    PempekSiomay,
    /// `SELAM`.
    PempekKapalSelam,
    /// `LENJER`.
    PempekLenjer,
    /// `THERMAL BAG / BESAR`.
    ThermalBagBesar,
    /// `THERMAL BAG / KECIL`.
    ThermalBagKecil,
    /// `CUKO / 250ml`.
    Cuko250,
    /// `CUKO / 150ml`.
    Cuko150,
}

impl ProductKind {
    /// Canonical catalog name, as stored in the JSONL backup.
    pub const fn jsonl_name(self) -> &'static str {
        match self {
            Self::PempekBulat => "Pempek bulat",
            Self::PempekSiomay => "Pempek siomay",
            Self::PempekKapalSelam => "Pempek kapal selam",
            Self::PempekLenjer => "Pempek lenjer",
            Self::ThermalBagBesar => "Thermal bag besar",
            Self::ThermalBagKecil => "Thermal bag kecil",
            Self::Cuko250 => "Extra cuko ±250 ml",
            Self::Cuko150 => "Extra cuko ±150 ml",
        }
    }

    /// Category word written in the CSV header.
    pub const fn category(self) -> &'static str {
        match self {
            Self::PempekBulat
            | Self::PempekSiomay
            | Self::PempekKapalSelam
            | Self::PempekLenjer => "Pempek",
            Self::ThermalBagBesar | Self::ThermalBagKecil => "Thermal bag",
            Self::Cuko250 | Self::Cuko150 => "Extra cuko",
        }
    }

    /// Size suffix of the product, empty when the product has none.
    pub const fn size(self) -> &'static str {
        match self {
            Self::ThermalBagBesar => "besar",
            Self::ThermalBagKecil => "kecil",
            Self::Cuko250 => "±250 ml",
            Self::Cuko150 => "±150 ml",
            Self::PempekBulat
            | Self::PempekSiomay
            | Self::PempekKapalSelam
            | Self::PempekLenjer => "",
        }
    }

    /// Badge shown on the receipt when a new catalog entry is created.
    pub const fn badge(self) -> &'static str {
        match self {
            Self::PempekBulat
            | Self::PempekSiomay
            | Self::PempekKapalSelam
            | Self::PempekLenjer => "PE",
            Self::ThermalBagBesar | Self::ThermalBagKecil => "TH",
            Self::Cuko250 | Self::Cuko150 => "EX",
        }
    }
}

/// One sales column and where its quantity and price live.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct SalesColumn {
    /// Product the column sells.
    pub kind: ProductKind,
    /// Index of the quantity cell.
    pub qty_index: usize,
    /// Index of the unit price cell.
    pub price_index: usize,
}

impl SalesColumn {
    const fn new(kind: ProductKind, qty_index: usize, price_index: usize) -> Self {
        Self {
            kind,
            qty_index,
            price_index,
        }
    }
}

/// One item sold on a sales row.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CsvSaleItem {
    /// Product family.
    pub kind: ProductKind,
    /// Canonical catalog name.
    pub name: String,
    /// Units sold.
    pub qty: u32,
    /// Unit price taken from the row.
    pub price: i64,
}

/// One sale row of the CSV.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CsvSale {
    /// 1-based line number in the file, for error messages.
    pub line: usize,
    /// `No.` when the spreadsheet filled it, `None` otherwise.
    pub number: Option<u32>,
    /// Calendar day, in the store zone.
    pub date: NaiveDate,
    /// UTC epoch millis at the start of `date` in the store zone.
    pub created_at: i64,
    /// Customer text as written (prefixes such as `R -` kept verbatim).
    pub customer: String,
    /// Total written in the row, `None` when empty.
    pub total: Option<i64>,
    /// Items with a quantity above zero.
    pub items: Vec<CsvSaleItem>,
}

impl CsvSale {
    /// Sum of `price * qty` over the items.
    pub fn computed_total(&self) -> i64 {
        self.items
            .iter()
            .map(|item| item.price.saturating_mul(i64::from(item.qty)))
            .fold(0i64, i64::saturating_add)
    }
}

/// Result of parsing a whole file.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct CsvSalesFile {
    /// Sale rows, in file order.
    pub sales: Vec<CsvSale>,
    /// Rows that were skipped (month totals, stock notes, empty rows).
    pub ignored_rows: u32,
    /// Rows that look like a sale but could not be read.
    pub errors: Vec<CsvRowError>,
}

/// A rejected row.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CsvRowError {
    /// 1-based line number where the record starts.
    pub line: usize,
    /// Short reason, safe to show next to the line.
    pub reason: String,
}

/// Parse the sales CSV.
///
/// `zone` is the store zone used to turn each date into epoch millis. Rows
/// that are not sales (month headers, `TOTAL`, stock notes, empty rows) are
/// counted in `ignored_rows`; sale-looking rows that fail are collected in
/// `errors` so the caller can show them in a preview.
pub fn parse_sales_csv(text: &str, zone: Tz) -> Result<CsvSalesFile, TransferError> {
    let mut file = CsvSalesFile::default();
    for record in records(text) {
        let record = record?;
        match parse_record(&record, zone) {
            Ok(Some(sale)) => file.sales.push(sale),
            Ok(None) => file.ignored_rows += 1,
            Err(reason) => file.errors.push(CsvRowError {
                line: record.line,
                reason,
            }),
        }
    }
    Ok(file)
}

/// Map a catalog name to the product family it belongs to.
///
/// Matching is exact on the canonical name; when the name only differs in
/// spelling (`+-` for `±`, case, extra spaces, `ML` for `ml`) it is matched
/// after normalisation. No fuzzy guessing: an unknown name returns `None`.
pub fn kind_for_catalog_name(name: &str) -> Option<ProductKind> {
    let wanted = normalize_catalog_name(name);
    SALES_COLUMNS
        .iter()
        .map(|column| column.kind)
        .find(|kind| normalize_catalog_name(kind.jsonl_name()) == wanted)
}

/// Lowercase, trim, collapse spaces, unify `±` and the unit case.
pub fn normalize_catalog_name(name: &str) -> String {
    let mut out = String::with_capacity(name.len());
    let mut last_space = true;
    for ch in name.trim().chars() {
        if ch.is_whitespace() {
            if !last_space {
                out.push(' ');
            }
            last_space = true;
        } else {
            out.extend(ch.to_lowercase());
            last_space = false;
        }
    }
    if out.ends_with(' ') {
        out.pop();
    }
    out.replace("+-", "±")
}

/// One CSV record with its starting line.
struct Record {
    line: usize,
    fields: Vec<String>,
}

/// Split the text into records following RFC 4180: quoted fields may hold
/// commas, doubled quotes and newlines.
fn records(text: &str) -> Vec<Result<Record, TransferError>> {
    let text = text.strip_prefix('\u{feff}').unwrap_or(text);
    let mut out = Vec::new();
    let mut fields = Vec::new();
    let mut field = String::new();
    let mut in_quotes = false;
    let mut line = 1usize;
    let mut record_line = 1usize;
    let mut chars = text.chars().peekable();
    while let Some(ch) = chars.next() {
        if in_quotes {
            match ch {
                '"' if chars.peek() == Some(&'"') => {
                    chars.next();
                    field.push('"');
                }
                '"' => in_quotes = false,
                '\n' => {
                    field.push('\n');
                    line += 1;
                }
                '\r' if chars.peek() == Some(&'\n') => {
                    chars.next();
                    field.push('\n');
                    line += 1;
                }
                _ => field.push(ch),
            }
            continue;
        }
        match ch {
            ',' => fields.push(std::mem::take(&mut field)),
            '"' if field.is_empty() => in_quotes = true,
            '\r' if chars.peek() == Some(&'\n') => {}
            '\n' => {
                fields.push(std::mem::take(&mut field));
                out.push(Ok(Record {
                    line: record_line,
                    fields: std::mem::take(&mut fields),
                }));
                line += 1;
                record_line = line;
            }
            _ => field.push(ch),
        }
    }
    if in_quotes {
        return vec![Err(TransferError::FileUnreadable)];
    }
    if !field.is_empty() || !fields.is_empty() {
        fields.push(field);
        out.push(Ok(Record {
            line: record_line,
            fields,
        }));
    }
    out
}

/// Read one record: `Ok(Some)` sale, `Ok(None)` ignored row, `Err` bad row.
fn parse_record(record: &Record, zone: Tz) -> Result<Option<CsvSale>, String> {
    if record.fields.len() <= COL_TOTAL {
        return Ok(None);
    }
    let date_text = record.fields[COL_DATE].trim();
    if date_text.is_empty() {
        return Ok(None);
    }
    // Header rows carry words here; only a row that starts with a day number
    // can be a sale, so `TANGGAL` and friends are skipped instead of erroring.
    if !date_text.starts_with(|ch: char| ch.is_ascii_digit()) {
        return Ok(None);
    }
    let Some(date) = parse_date(date_text) else {
        return Err(format!("tanggal '{date_text}' tidak dikenali"));
    };
    let mut items = Vec::new();
    for column in SALES_COLUMNS {
        let qty = parse_qty(&record.fields[column.qty_index])?;
        if qty == 0 {
            continue;
        }
        let price = parse_money(&record.fields[column.price_index])
            .ok_or_else(|| format!("harga kolom {} kosong atau tidak valid", column.qty_index))?;
        items.push(CsvSaleItem {
            kind: column.kind,
            name: column.kind.jsonl_name().to_string(),
            qty,
            price,
        });
    }
    if items.is_empty() {
        return Ok(None);
    }
    let created_at = date
        .and_hms_opt(0, 0, 0)
        .and_then(|naive| {
            use chrono::TimeZone;
            zone.from_local_datetime(&naive).earliest()
        })
        .map(|instant| instant.timestamp_millis())
        .ok_or_else(|| format!("tanggal {date} tidak bisa dipetakan ke zona waktu toko"))?;
    Ok(Some(CsvSale {
        line: record.line,
        number: parse_u32(&record.fields[COL_NUMBER]),
        date,
        created_at,
        customer: record.fields[COL_CUSTOMER].trim().to_string(),
        total: parse_money(&record.fields[COL_TOTAL]),
        items,
    }))
}

/// `1 October 2026` and friends; the month names are English in the file.
fn parse_date(text: &str) -> Option<NaiveDate> {
    const MONTHS: [&str; 12] = [
        "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec",
    ];
    let parts: Vec<&str> = text.split_whitespace().collect();
    if parts.len() != 3 {
        return None;
    }
    let day: u32 = parts[0].parse().ok()?;
    let month_text = parts[1].to_lowercase();
    let month = MONTHS
        .iter()
        .position(|month| month_text.starts_with(month))? as u32
        + 1;
    let year: i32 = parts[2].parse().ok()?;
    let date = NaiveDate::from_ymd_opt(year, month, day)?;
    // Reject `31 February` style overflow that chrono would have shifted.
    (date.day() == day).then_some(date)
}

/// Money cell such as `"80,000"` or `80000`; empty is `None`.
fn parse_money(cell: &str) -> Option<i64> {
    let digits: String = cell.chars().filter(|ch| ch.is_ascii_digit()).collect();
    if digits.is_empty()
        || cell
            .chars()
            .any(|ch| !matches!(ch, '0'..='9' | '.' | ',' | ' '))
    {
        return None;
    }
    digits.parse().ok()
}

/// Quantity cell; empty means zero.
fn parse_qty(cell: &str) -> Result<u32, String> {
    let text = cell.trim();
    if text.is_empty() {
        return Ok(0);
    }
    text.parse()
        .map_err(|_| format!("qty '{text}' bukan angka"))
}

/// `No.` cell; empty or junk means unknown.
fn parse_u32(cell: &str) -> Option<u32> {
    cell.trim().parse().ok()
}
