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
//!
//! Two layouts share the parser, told apart by the first non-empty row:
//!
//! - The owner's spreadsheet, read by column position ([`SALES_COLUMNS`]).
//! - The hand-written format, read by column names ([`NAMED_HEADER`]): one
//!   row per product sold, grouped into an order by consecutive rows with the
//!   same date and customer. It is meant to be typed or edited on the phone,
//!   and its example file is [`template_sales_csv`].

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

/// Header of the hand-written format, in the order [`template_sales_csv`]
/// writes it. Column names decide the meaning here, so the order is a
/// convention only; every header of this list must be present.
pub const NAMED_HEADER: [&str; 9] = [
    "tanggal",
    "nama",
    "produk",
    "jumlah",
    "harga",
    "total",
    "diskon",
    "bayar",
    "keterangan",
];

/// Where each column of the hand-written format lives.
struct NamedLayout {
    /// `dd/mm/yyyy`, `dd-mm-yyyy`, or `yyyy-mm-dd`.
    date: usize,
    /// Customer name; `R -`/`J -` prefixes mean reseller/ojek.
    customer: usize,
    /// Product name; matched to the catalog after normalisation.
    product: usize,
    /// Units sold.
    qty: usize,
    /// Unit price.
    price: usize,
    /// Total of the row group; optional, the sum is used when empty.
    total: Option<usize>,
    /// Discount in rupiah; optional.
    discount: Option<usize>,
    /// Payment method name; optional.
    payment: Option<usize>,
    /// Free-text note; optional.
    note: Option<usize>,
}

/// One row of the hand-written format, before grouping.
struct NamedRow {
    line: usize,
    date: NaiveDate,
    customer: String,
    item: CsvSaleItem,
    total: Option<i64>,
    discount: Option<i64>,
    payment: String,
    note: String,
}

/// Rows of the same order being collected.
struct SaleGroup {
    line: usize,
    date: NaiveDate,
    customer: String,
    total: Option<i64>,
    discount: i64,
    payment: String,
    notes: Vec<String>,
    items: Vec<CsvSaleItem>,
}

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

/// Short names the owner writes that mean one of the columns.
///
/// Matched after [`normalize_catalog_name`], like catalog names.
pub const PRODUCT_ALIASES: [(&str, ProductKind); 8] = [
    ("bulat", ProductKind::PempekBulat),
    ("pemsoy", ProductKind::PempekSiomay),
    ("siomay", ProductKind::PempekSiomay),
    ("selam", ProductKind::PempekKapalSelam),
    ("kapal selam", ProductKind::PempekKapalSelam),
    ("lenjer", ProductKind::PempekLenjer),
    ("cuko 250", ProductKind::Cuko250),
    ("cuko 150", ProductKind::Cuko150),
];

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
    /// Product family, `None` for a product the catalog does not know.
    pub kind: Option<ProductKind>,
    /// Canonical catalog name.
    pub name: String,
    /// Units sold.
    pub qty: u32,
    /// Unit price taken from the row.
    pub price: i64,
}

impl CsvSaleItem {
    /// Badge shown on the receipt; unknown products get a generic one.
    pub fn badge(&self) -> &'static str {
        self.kind.map_or("PR", ProductKind::badge)
    }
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
    /// Discount in rupiah taken from the row, 0 if none.
    pub discount: i64,
    /// Free-text note of the row (the `keterangan` column), empty if none.
    pub note: String,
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
    let delimiter = detect_delimiter(text);
    let mut file = CsvSalesFile::default();
    let mut layout: Option<NamedLayout> = None;
    let mut header_checked = false;
    let mut group: Option<SaleGroup> = None;
    for record in records(text, delimiter) {
        let record = record?;
        let empty = record.fields.iter().all(|field| field.trim().is_empty());
        let first = record
            .fields
            .first()
            .map_or("", String::as_str)
            .trim_start();
        // The layout is decided once, by the first row with content: a named
        // header selects the hand-written format, anything else is the
        // position-based spreadsheet.
        if !empty && !first.starts_with('#') && !header_checked {
            header_checked = true;
            layout = named_layout(&record);
            if layout.is_some() {
                continue;
            }
        }
        let Some(found) = &layout else {
            match parse_record(&record, zone) {
                Ok(Some(sale)) => file.sales.push(sale),
                Ok(None) => file.ignored_rows += 1,
                Err(reason) => file.errors.push(CsvRowError {
                    line: record.line,
                    reason,
                }),
            }
            continue;
        };
        // A blank line ends the current order; comment lines are skipped.
        if empty {
            flush_group(&mut group, &mut file, zone);
            continue;
        }
        if first.starts_with('#') {
            continue;
        }
        match parse_named_row(&record, found, zone) {
            Ok(Some(row)) => push_named_row(&mut group, &mut file, row, zone),
            Ok(None) => file.ignored_rows += 1,
            Err(reason) => file.errors.push(CsvRowError {
                line: record.line,
                reason,
            }),
        }
    }
    flush_group(&mut group, &mut file, zone);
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
        .or_else(|| {
            PRODUCT_ALIASES
                .iter()
                .find(|(alias, _)| *alias == wanted)
                .map(|(_, kind)| *kind)
        })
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
/// the delimiter, doubled quotes and newlines.
fn records(text: &str, delimiter: char) -> Vec<Result<Record, TransferError>> {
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
            _ if ch == delimiter => fields.push(std::mem::take(&mut field)),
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
            kind: Some(column.kind),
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
        discount: 0,
        note: String::new(),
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

/// Counts the delimiter candidates outside quotes on the first content row.
fn detect_delimiter(text: &str) -> char {
    let text = text.strip_prefix('\u{feff}').unwrap_or(text);
    let mut best = (',', 0usize);
    for line in text.lines() {
        if line.trim().is_empty() {
            continue;
        }
        for candidate in [',', ';'] {
            let count = line.matches(candidate).count();
            if count > best.1 {
                best = (candidate, count);
            }
        }
        break;
    }
    best.0
}

/// Header indices of the hand-written format, `None` when the row is not its
/// header (the position-based spreadsheet starts with `No.`, empty or not).
fn named_layout(record: &Record) -> Option<NamedLayout> {
    let index = |name: &str| {
        record
            .fields
            .iter()
            .position(|field| normalize_catalog_name(field) == name)
    };
    let date = index("tanggal")?;
    let customer = index("nama")?;
    let product = index("produk")?;
    let qty = index("jumlah")?;
    let price = index("harga")?;
    Some(NamedLayout {
        date,
        customer,
        product,
        qty,
        price,
        total: index("total"),
        discount: index("diskon"),
        payment: index("bayar"),
        note: index("keterangan"),
    })
}

/// Reads one data row of the hand-written format.
fn parse_named_row(
    record: &Record,
    layout: &NamedLayout,
    zone: Tz,
) -> Result<Option<NamedRow>, String> {
    let cell = |index: Option<usize>| {
        index
            .and_then(|index| record.fields.get(index))
            .map_or("", String::as_str)
            .trim()
    };
    let product = cell(Some(layout.product));
    let qty = parse_qty(cell(Some(layout.qty)))?;
    if product.is_empty() && qty == 0 {
        return Ok(None);
    }
    if product.is_empty() {
        return Err("nama produk kosong".to_string());
    }
    if qty == 0 {
        return Err(format!("jumlah produk '{product}' kosong"));
    }
    let price = parse_money(cell(Some(layout.price)))
        .ok_or_else(|| format!("harga produk '{product}' kosong atau tidak valid"))?;
    let date_text = cell(Some(layout.date));
    let date = parse_named_date(date_text)
        .ok_or_else(|| format!("tanggal '{date_text}' tidak dikenali (pakai dd/mm/yyyy)"))?;
    // The epoch is only needed once the group is complete, but a date the zone
    // cannot place is a row error, so check it here.
    let _ = store_midnight(date, zone)
        .ok_or_else(|| format!("tanggal {date} tidak bisa dipetakan ke zona waktu toko"))?;
    let kind = kind_for_catalog_name(product);
    let name = kind.map_or_else(|| product.to_string(), |kind| kind.jsonl_name().to_string());
    let total = parse_money(cell(layout.total));
    let discount = parse_money(cell(layout.discount));
    Ok(Some(NamedRow {
        line: record.line,
        date,
        customer: cell(Some(layout.customer)).to_string(),
        item: CsvSaleItem {
            kind,
            name,
            qty,
            price,
        },
        total,
        discount,
        payment: cell(layout.payment).to_string(),
        note: cell(layout.note).to_string(),
    }))
}

/// Adds a row to the open group, or starts a new order when the date or the
/// customer changes. Consecutive rows of one order are the unit of grouping,
/// so the file never needs an order id.
fn push_named_row(group: &mut Option<SaleGroup>, file: &mut CsvSalesFile, row: NamedRow, zone: Tz) {
    // A row that carries its own total while the open order already has one
    // starts a new order: two orders of one customer on one day stay apart.
    let same_order = group.as_ref().is_some_and(|current| {
        current.date == row.date
            && current.customer == row.customer
            && !(current.total.is_some() && row.total.is_some())
    });
    if !same_order {
        flush_group(group, file, zone);
        *group = Some(SaleGroup {
            line: row.line,
            date: row.date,
            customer: row.customer.clone(),
            total: row.total,
            discount: row.discount.unwrap_or(0),
            payment: row.payment.clone(),
            notes: Vec::new(),
            items: Vec::new(),
        });
    }
    let Some(current) = group.as_mut() else {
        return;
    };
    // A second row of the same order may carry the total, the discount or the
    // payment in its first row only; fill what is still empty.
    if current.total.is_none() {
        current.total = row.total;
    }
    current.discount = current.discount.saturating_add(row.discount.unwrap_or(0));
    if current.payment.is_empty() {
        current.payment = row.payment;
    }
    if !row.note.is_empty() {
        current.notes.push(row.note);
    }
    current.items.push(row.item);
}

/// Turns the open group into one sale.
fn flush_group(group: &mut Option<SaleGroup>, file: &mut CsvSalesFile, zone: Tz) {
    let Some(group) = group.take() else {
        return;
    };
    let Some(created_at) = store_midnight(group.date, zone) else {
        return;
    };
    let computed = group
        .items
        .iter()
        .map(|item| item.price.saturating_mul(i64::from(item.qty)))
        .fold(0i64, i64::saturating_add);
    file.sales.push(CsvSale {
        line: group.line,
        number: None,
        date: group.date,
        created_at,
        customer: group.customer,
        // The written total wins (it may include a discount or rounding the
        // rows do not show); the sum of the rows is the fallback.
        total: Some(group.total.unwrap_or(computed).max(0)),
        discount: group.discount.max(0),
        note: group.notes.join("; "),
        items: group.items,
    });
}

/// Midnight of `date` in the store zone, as UTC epoch millis.
fn store_midnight(date: NaiveDate, zone: Tz) -> Option<i64> {
    use chrono::TimeZone;
    date.and_hms_opt(0, 0, 0)
        .and_then(|naive| zone.from_local_datetime(&naive).earliest())
        .map(|instant| instant.timestamp_millis())
}

/// `dd/mm/yyyy`, `dd-mm-yyyy`, or `yyyy-mm-dd`; a year below 100 is 20xx.
///
/// Shared with the JSONL importer, which reads the same shapes from a stored
/// `date_text` when a row lost its `created_at`.
pub(crate) fn parse_named_date(text: &str) -> Option<NaiveDate> {
    let text = text.trim();
    let parts: Vec<u32> = text
        .split(['/', '-', '.'])
        .map(str::trim)
        .map(str::parse)
        .collect::<Result<_, _>>()
        .ok()?;
    let [first, second, third] = parts[..] else {
        return None;
    };
    let (year, month, day) = if first > 31 || second > 12 {
        // `yyyy-mm-dd`: a first number above 31 can only be a year.
        (first, second, third)
    } else {
        let year = if third < 100 { 2000 + third } else { third };
        (year, second, first)
    };
    NaiveDate::from_ymd_opt(i32::try_from(year).ok()?, month, day)
}

/// Example file of the hand-written format, written by the app so the owner
/// can fill it in a spreadsheet and import it back.
pub fn template_sales_csv() -> String {
    let mut out = NAMED_HEADER.join(",");
    out.push_str("\n# satu baris per produk; baris dengan tanggal dan nama yang sama digabung jadi satu pesanan\n");
    out.push_str(
        "# tanggal: dd/mm/yyyy - diskon dan bayar opsional, isi angka rupiah tanpa titik\n",
    );
    out.push_str("# produk: pakai nama di aplikasi (mis. Pempek bulat) atau singkatan (bulat, pemsoy, selam, lenjer, cuko 250, cuko 150)\n");
    out.push_str("01/10/2026,Contoh pelanggan,Pempek bulat,2,80000,,,,contoh baris - hapus sebelum dipakai\n");
    out.push_str("01/10/2026,Contoh pelanggan,Extra cuko \u{b1}250 ml,1,15000,,5000,Cash,\n");
    out.push_str("02/10/2026,,Pempek siomay,1,50000,50000,,,\n");
    out
}
