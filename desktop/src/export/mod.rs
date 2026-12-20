//! Report export: CSV, Excel (`.xlsx`), and PDF, written in Rust only.
//!
//! Every format starts from the same [`Table`], so a report looks the same
//! whichever file the user picks. Files are plain bytes: nothing here touches
//! the network or the database.

use std::io::Write;

use crate::model::ProductSales;
use crate::store::SavedOrder;

/// File formats offered in the export menu.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ExportFormat {
    Csv,
    Excel,
    Pdf,
}

impl ExportFormat {
    /// Default file name for `orders` in this format.
    pub fn file_name(self) -> &'static str {
        match self {
            Self::Csv => "laporan-transaksi.csv",
            Self::Excel => "laporan-transaksi.xlsx",
            Self::Pdf => "laporan-transaksi.pdf",
        }
    }
}

/// A report ready to be written in any format.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Table {
    pub title: String,
    pub headers: Vec<&'static str>,
    pub rows: Vec<Vec<String>>,
}

/// Builds the transactions table from the local copy.
pub fn transactions_table(orders: &[SavedOrder]) -> Table {
    let rows = orders
        .iter()
        .map(|order| {
            vec![
                order.id.to_string(),
                order.created_at.to_string(),
                order.customer_name.clone(),
                order.payment_method.clone(),
                rupiah(order.grand_total),
            ]
        })
        .collect();
    Table {
        title: "Laporan Transaksi".to_string(),
        headers: vec![
            "ID",
            "Tanggal (epoch ms)",
            "Pelanggan",
            "Metode Bayar",
            "Total",
        ],
        rows,
    }
}

/// `90000` -> `Rp 90.000` with the Indonesian grouping.
pub fn rupiah(amount: i64) -> String {
    let sign = if amount < 0 { "-" } else { "" };
    let digits = amount.unsigned_abs().to_string();
    let mut grouped = String::with_capacity(digits.len() + digits.len() / 3);
    for (index, digit) in digits.chars().enumerate() {
        if index > 0 && (digits.len() - index).is_multiple_of(3) {
            grouped.push('.');
        }
        grouped.push(digit);
    }
    format!("{sign}Rp {grouped}")
}

/// Builds the products table from a product summary.
pub fn products_table(products: &[ProductSales]) -> Table {
    let rows = products
        .iter()
        .map(|product| {
            vec![
                product.name.clone(),
                product.badge_label.clone(),
                product.qty.to_string(),
                rupiah(product.revenue),
            ]
        })
        .collect();
    Table {
        title: "Laporan Per Produk".to_string(),
        headers: vec!["Produk", "Label", "Qty Terjual", "Omset"],
        rows,
    }
}

/// Renders a table in the chosen format.
pub fn render(table: &Table, format: ExportFormat) -> Vec<u8> {
    match format {
        ExportFormat::Csv => csv(table).into_bytes(),
        ExportFormat::Excel => excel(table),
        ExportFormat::Pdf => pdf(table),
    }
}

/// Quotes a field only when it holds a separator, quote, or line break.
fn csv_field(field: &str) -> String {
    if field.contains([';', '"', '\n', '\r']) {
        format!("\"{}\"", field.replace('"', "\"\""))
    } else {
        field.to_string()
    }
}

/// Semicolon-separated CSV, readable in Excel with an Indonesian locale.
pub fn csv(table: &Table) -> String {
    let mut text = String::new();
    text.push_str(&table.headers.join(";"));
    text.push('\n');
    for row in &table.rows {
        let fields: Vec<String> = row.iter().map(|field| csv_field(field)).collect();
        text.push_str(&fields.join(";"));
        text.push('\n');
    }
    text
}

/// XML-escapes text for the sheet cells.
fn xml(text: &str) -> String {
    let mut escaped = String::with_capacity(text.len());
    for character in text.chars() {
        match character {
            '&' => escaped.push_str("&amp;"),
            '<' => escaped.push_str("&lt;"),
            '>' => escaped.push_str("&gt;"),
            '"' => escaped.push_str("&quot;"),
            // Control characters are not allowed in XML 1.0.
            c if (c as u32) < 0x20 && c != '\t' && c != '\n' => {}
            c => escaped.push(c),
        }
    }
    escaped
}

/// Column name for a 0-based index: 0 -> A, 25 -> Z, 26 -> AA.
fn column_name(mut index: usize) -> String {
    let mut name = String::new();
    loop {
        name.insert(0, (b'A' + (index % 26) as u8) as char);
        if index < 26 {
            return name;
        }
        index = index / 26 - 1;
    }
}

/// Minimal Excel 2007 workbook with one sheet, written inline (`inlineStr`).
pub fn excel(table: &Table) -> Vec<u8> {
    let mut sheet = String::from(
        r#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><sheetData>"#,
    );
    let mut row_number = 1;
    let mut write_row = |cells: &[String], bold: bool| {
        sheet.push_str(&format!(r#"<row r="{row_number}">"#));
        for (index, value) in cells.iter().enumerate() {
            let style = if bold { r#" s="1""# } else { "" };
            let column = column_name(index);
            let row = row_number;
            let text = xml(value);
            sheet.push_str(&format!(
                r#"<c r="{column}{row}"{style} t="inlineStr"><is><t xml:space="preserve">{text}</t></is></c>"#,
            ));
        }
        sheet.push_str("</row>");
        row_number += 1;
    };
    let headers: Vec<String> = table
        .headers
        .iter()
        .map(|header| header.to_string())
        .collect();
    write_row(&headers, true);
    for row in &table.rows {
        write_row(row, false);
    }
    sheet.push_str("</sheetData></worksheet>");

    let content_types = r#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>"#;
    let root_rels = r#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>"#;
    let workbook = r#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Laporan" sheetId="1" r:id="rId1"/></sheets></workbook>"#;
    let workbook_rels = r#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>"#;
    let styles = r#"<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="2"><xf xfId="0"/><xf fontId="1" xfId="0" applyFont="1"/></cellXfs></styleSheet>"#;

    let mut zip = Zip::new();
    zip.add("[Content_Types].xml", content_types.as_bytes());
    zip.add("_rels/.rels", root_rels.as_bytes());
    zip.add("xl/workbook.xml", workbook.as_bytes());
    zip.add("xl/_rels/workbook.xml.rels", workbook_rels.as_bytes());
    zip.add("xl/styles.xml", styles.as_bytes());
    zip.add("xl/worksheets/sheet1.xml", sheet.as_bytes());
    zip.finish()
}

/// Shortest PDF page text, one line per row, Helvetica 10.
pub fn pdf(table: &Table) -> Vec<u8> {
    let mut lines = vec![table.title.clone(), String::new()];
    lines.push(table.headers.join("  |  "));
    for row in &table.rows {
        lines.push(row.join("  |  "));
    }

    let mut content = Vec::from(&b"BT\n/F1 10 Tf\n12 TL\n40 800 Td\n"[..]);
    for line in &lines {
        content.push(b'(');
        content.extend(pdf_escape(line));
        content.extend_from_slice(b") Tj\nT*\n");
    }
    content.extend_from_slice(b"ET\n");

    let mut objects: Vec<Vec<u8>> = Vec::new();
    objects.push(b"<< /Type /Catalog /Pages 2 0 R >>".to_vec());
    objects.push(b"<< /Type /Pages /Kids [3 0 R] /Count 1 >>".to_vec());
    objects.push(
        b"<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Resources << /Font << /F1 5 0 R >> >> /Contents 4 0 R >>"
            .to_vec(),
    );
    let mut stream = format!("<< /Length {} >>\nstream\n", content.len()).into_bytes();
    stream.extend(content);
    stream.extend_from_slice(b"endstream");
    objects.push(stream);
    objects.push(
        b"<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>"
            .to_vec(),
    );

    let mut out = Vec::from(&b"%PDF-1.4\n%"[..]);
    out.extend_from_slice(&[0xe2, 0xe3, 0xcf, 0xd3, b'\n']);
    let mut offsets = Vec::new();
    for (index, body) in objects.iter().enumerate() {
        offsets.push(out.len());
        out.extend_from_slice(format!("{} 0 obj\n", index + 1).as_bytes());
        out.extend_from_slice(body);
        out.extend_from_slice(b"\nendobj\n");
    }
    let xref = out.len();
    out.extend_from_slice(
        format!("xref\n0 {}\n0000000000 65535 f \n", objects.len() + 1).as_bytes(),
    );
    for offset in offsets {
        out.extend_from_slice(format!("{offset:010} 00000 n \n").as_bytes());
    }
    out.extend_from_slice(
        format!(
            "trailer\n<< /Size {} /Root 1 0 R >>\nstartxref\n{xref}\n%%EOF\n",
            objects.len() + 1
        )
        .as_bytes(),
    );
    out
}

/// Escapes `\`, `(`, `)`, and drops characters the WinAnsi font lacks.
fn pdf_escape(text: &str) -> Vec<u8> {
    let mut escaped = Vec::with_capacity(text.len());
    for character in text.chars() {
        match character {
            '\\' => escaped.extend_from_slice(b"\\\\"),
            '(' => escaped.extend_from_slice(b"\\("),
            ')' => escaped.extend_from_slice(b"\\)"),
            c if (c as u32) < 0x20 => escaped.push(b' '),
            // WinAnsi is one byte per character.
            c if (c as u32) <= 0xff => escaped.push(c as u8),
            _ => escaped.push(b'?'),
        }
    }
    escaped
}

/// Tiny stored (uncompressed) ZIP writer, enough for an `.xlsx` package.
struct Zip {
    body: Vec<u8>,
    /// `(name, crc, size, local header offset)`.
    entries: Vec<(String, u32, u32, u32)>,
    crc_table: [u32; 256],
}

impl Zip {
    fn new() -> Self {
        let mut crc_table = [0u32; 256];
        for (index, slot) in crc_table.iter_mut().enumerate() {
            let mut value = index as u32;
            for _ in 0..8 {
                value = if value & 1 == 1 {
                    0xEDB8_8320 ^ (value >> 1)
                } else {
                    value >> 1
                };
            }
            *slot = value;
        }
        Self {
            body: Vec::new(),
            entries: Vec::new(),
            crc_table,
        }
    }

    fn crc32(&self, data: &[u8]) -> u32 {
        let mut crc = 0xFFFF_FFFFu32;
        for byte in data {
            crc = self.crc_table[((crc ^ u32::from(*byte)) & 0xFF) as usize] ^ (crc >> 8);
        }
        crc ^ 0xFFFF_FFFF
    }

    fn add(&mut self, name: &str, data: &[u8]) {
        let offset = self.body.len() as u32;
        let crc = self.crc32(data);
        let size = data.len() as u32;
        self.body.extend_from_slice(&0x0403_4b50u32.to_le_bytes());
        self.body.extend_from_slice(&20u16.to_le_bytes());
        self.body.extend_from_slice(&0u16.to_le_bytes());
        self.body.extend_from_slice(&0u16.to_le_bytes());
        self.body.extend_from_slice(&0u16.to_le_bytes());
        self.body.extend_from_slice(&0u16.to_le_bytes());
        self.body.extend_from_slice(&crc.to_le_bytes());
        self.body.extend_from_slice(&size.to_le_bytes());
        self.body.extend_from_slice(&size.to_le_bytes());
        self.body
            .extend_from_slice(&(name.len() as u16).to_le_bytes());
        self.body.extend_from_slice(&0u16.to_le_bytes());
        self.body.extend_from_slice(name.as_bytes());
        self.body.extend_from_slice(data);
        self.entries.push((name.to_string(), crc, size, offset));
    }

    fn finish(self) -> Vec<u8> {
        let mut out = self.body;
        let directory_start = out.len() as u32;
        for (name, crc, size, offset) in &self.entries {
            out.extend_from_slice(&0x0201_4b50u32.to_le_bytes());
            out.extend_from_slice(&20u16.to_le_bytes());
            out.extend_from_slice(&20u16.to_le_bytes());
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(&crc.to_le_bytes());
            out.extend_from_slice(&size.to_le_bytes());
            out.extend_from_slice(&size.to_le_bytes());
            out.extend_from_slice(&(name.len() as u16).to_le_bytes());
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(&0u16.to_le_bytes());
            out.extend_from_slice(&0u32.to_le_bytes());
            out.extend_from_slice(&offset.to_le_bytes());
            out.extend_from_slice(name.as_bytes());
        }
        let directory_size = out.len() as u32 - directory_start;
        out.extend_from_slice(&0x0605_4b50u32.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out.extend_from_slice(&(self.entries.len() as u16).to_le_bytes());
        out.extend_from_slice(&(self.entries.len() as u16).to_le_bytes());
        out.extend_from_slice(&directory_size.to_le_bytes());
        out.extend_from_slice(&directory_start.to_le_bytes());
        out.extend_from_slice(&0u16.to_le_bytes());
        out
    }
}

/// Writes rendered bytes to `path`.
pub fn write_file(path: &std::path::Path, bytes: &[u8]) -> std::io::Result<()> {
    let mut file = std::fs::File::create(path)?;
    file.write_all(bytes)?;
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sample() -> Table {
        transactions_table(&[
            SavedOrder {
                id: 1,
                created_at: 1_700_000_000_000,
                updated_at: 1_700_000_000_000,
                grand_total: 90_000,
                customer_name: "Ani; \"Spesial\"".to_string(),
                payment_method: "Tunai".to_string(),
            },
            SavedOrder {
                id: 2,
                created_at: 1_700_000_060_000,
                updated_at: 1_700_000_060_000,
                grand_total: 1_234_567,
                customer_name: "Budi".to_string(),
                payment_method: "QRIS".to_string(),
            },
        ])
    }

    fn sample_products() -> Table {
        products_table(&[
            ProductSales {
                key: "pempek-bulat".to_string(),
                name: "Pempek bulat".to_string(),
                badge_label: "Laris".to_string(),
                qty: 12,
                revenue: 216_000,
            },
            ProductSales {
                key: "tekwan".to_string(),
                name: "Tekwan".to_string(),
                badge_label: String::new(),
                qty: 4,
                revenue: 60_000,
            },
        ])
    }

    #[test]
    fn amounts_are_grouped_in_rupiah() {
        assert_eq!(rupiah(0), "Rp 0");
        assert_eq!(rupiah(999), "Rp 999");
        assert_eq!(rupiah(90_000), "Rp 90.000");
        assert_eq!(rupiah(1_234_567), "Rp 1.234.567");
        assert_eq!(rupiah(-1_500), "-Rp 1.500");
    }

    #[test]
    fn csv_quotes_only_unsafe_fields() {
        let text = csv(&sample());
        let lines: Vec<&str> = text.lines().collect();
        assert_eq!(
            lines[0],
            "ID;Tanggal (epoch ms);Pelanggan;Metode Bayar;Total"
        );
        assert!(
            lines[1].contains("\"Ani; \"\"Spesial\"\"\""),
            "{}",
            lines[1]
        );
        assert!(lines[1].ends_with(";Rp 90.000"));
        assert!(lines[2].starts_with("2;1700000060000;Budi;QRIS;"));
    }

    #[test]
    fn excel_file_is_a_zip_with_the_sheet_parts() {
        let bytes = excel(&sample());
        assert_eq!(&bytes[..4], b"PK\x03\x04");
        let text = String::from_utf8_lossy(&bytes);
        for part in [
            "[Content_Types].xml",
            "_rels/.rels",
            "xl/workbook.xml",
            "xl/worksheets/sheet1.xml",
            "xl/styles.xml",
        ] {
            assert!(text.contains(part), "hilang {part}");
        }
        assert!(text.contains("Pelanggan"));
        assert!(text.contains("Rp 90.000"));
        assert!(text.contains("Ani; &quot;Spesial&quot;"));

        // Walk the local headers and check every stored CRC.
        let zip = Zip::new();
        let mut offset = 0;
        let mut found = 0;
        while &bytes[offset..offset + 4] == b"PK\x03\x04" {
            let read = |at: usize| u32::from_le_bytes(bytes[at..at + 4].try_into().unwrap());
            let crc = read(offset + 14);
            let size = read(offset + 18) as usize;
            let name_len =
                u16::from_le_bytes(bytes[offset + 26..offset + 28].try_into().unwrap()) as usize;
            let data_at = offset + 30 + name_len;
            assert_eq!(zip.crc32(&bytes[data_at..data_at + size]), crc);
            offset = data_at + size;
            found += 1;
        }
        assert_eq!(found, 6);
    }

    #[test]
    fn column_names_follow_spreadsheet_rules() {
        assert_eq!(column_name(0), "A");
        assert_eq!(column_name(25), "Z");
        assert_eq!(column_name(26), "AA");
        assert_eq!(column_name(701), "ZZ");
        assert_eq!(column_name(702), "AAA");
    }

    #[test]
    fn pdf_has_a_header_xref_and_escaped_text() {
        let table = Table {
            title: "Laporan (uji)".to_string(),
            headers: vec!["A"],
            rows: vec![vec!["a\\b".to_string()]],
        };
        let bytes = pdf(&table);
        let text = String::from_utf8_lossy(&bytes);
        assert!(bytes.starts_with(b"%PDF-1.4"));
        assert!(text.contains("Laporan \\(uji\\)"));
        assert!(text.contains("a\\\\b"));
        assert!(text.contains("startxref"));
        assert!(text.trim_end().ends_with("%%EOF"));

        // The xref offsets point at each object header.
        let xref_at = text.rfind("xref").unwrap();
        let xref = &text[xref_at..];
        for (index, line) in xref.lines().skip(3).take(5).enumerate() {
            let offset: usize = line.split_whitespace().next().unwrap().parse().unwrap();
            let header = format!("{} 0 obj", index + 1);
            assert!(
                text[offset..].starts_with(&header),
                "objek {index} salah offset"
            );
        }
    }

    #[test]
    fn non_latin_text_does_not_break_the_pdf() {
        let table = Table {
            title: "Laporan".to_string(),
            headers: vec!["Nama"],
            rows: vec![vec!["Pempek 🐟".to_string()]],
        };
        let bytes = pdf(&table);
        assert!(String::from_utf8_lossy(&bytes).contains("Pempek ?"));
    }

    #[test]
    fn every_format_renders_through_one_entry_point() {
        for table in [sample(), sample_products()] {
            for format in [ExportFormat::Csv, ExportFormat::Excel, ExportFormat::Pdf] {
                assert!(!render(&table, format).is_empty(), "{format:?}");
                assert!(format.file_name().contains('.'));
            }
        }
    }

    #[test]
    fn the_product_table_lists_every_column() {
        let table = sample_products();
        assert_eq!(
            table.headers,
            vec!["Produk", "Label", "Qty Terjual", "Omset"]
        );
        assert_eq!(
            table.rows[0],
            vec!["Pempek bulat", "Laris", "12", "Rp 216.000"]
        );
        assert_eq!(table.rows[1], vec!["Tekwan", "", "4", "Rp 60.000"]);
    }

    #[test]
    fn each_format_is_written_to_disk_and_read_back() {
        let table = sample();
        let directory = std::env::temp_dir().join(format!("shopyoo-export-{}", std::process::id()));
        std::fs::create_dir_all(&directory).unwrap();
        for format in [ExportFormat::Csv, ExportFormat::Excel, ExportFormat::Pdf] {
            let path = directory.join(format.file_name());
            let bytes = render(&table, format);
            write_file(&path, &bytes).unwrap();
            assert_eq!(std::fs::read(&path).unwrap(), bytes, "{format:?}");
            std::fs::remove_file(&path).unwrap();
        }
        std::fs::remove_dir(&directory).unwrap();
    }
}
