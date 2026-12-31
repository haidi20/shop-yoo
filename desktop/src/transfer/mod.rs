//! Parser for the JSONL exchange format shared with the phone.
//!
//! The desktop only *reads* files: the phone stays the single database
//! writer, and every line is validated before anything reaches the local
//! copy. Unknown line types are ignored so a newer phone can add rows
//! without breaking an older desktop.

use serde::Deserialize;
use sha2::{Digest, Sha256};

/// Newest exchange format this build understands.
///
/// v2 added `uid`/`updated_by`, v3 added purchases, tombstones, and the
/// catalog/payment seeded markers. The desktop only reads orders, so every
/// version up to this number is accepted; line types it does not know
/// (`tombstone`, `purchase`, `camera_profile`, ...) are counted in
/// [`ParsedExport::ignored`] instead of failing the file.
pub const FORMAT_VERSION: u32 = 3;

/// One `{"type":"tombstone",...}` line: a row the phone deleted.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct TombstoneRow {
    pub table: String,
    pub key: String,
    pub deleted_at: i64,
    #[serde(default)]
    pub device_id: String,
}

/// One failure while reading an exchange file, safe to show in the UI.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum TransferError {
    /// The file is not a shop-yoo exchange file.
    FormatUnsupported,
    /// Written by a newer app version.
    VersionNewer { found: u32, max: u32 },
    /// The footer hash does not match the content.
    ChecksumMismatch,
    /// A line could not be parsed.
    MalformedRow { line: usize, reason: String },
}

impl std::fmt::Display for TransferError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::FormatUnsupported => write!(formatter, "Bukan file cadangan aplikasi ini."),
            Self::VersionNewer { found, max } => write!(
                formatter,
                "File dari versi lebih baru (v{found}, maks v{max}). Perbarui aplikasi."
            ),
            Self::ChecksumMismatch => write!(formatter, "File rusak atau tidak lengkap."),
            Self::MalformedRow { line, reason } => write!(formatter, "Baris {line}: {reason}"),
        }
    }
}

impl std::error::Error for TransferError {}

/// Header of an exchange file.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct MetaLine {
    pub format: String,
    pub version: u32,
    pub db_schema: u32,
    pub exported_at: String,
}

/// One saved order and its lines.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct OrderRow {
    pub id: i64,
    /// Phone-wide identity; empty in v1 files.
    #[serde(default)]
    pub uid: String,
    pub created_at: i64,
    pub updated_at: i64,
    pub grand_total: i64,
    pub customer_name: String,
    pub payment_method: String,
}

/// One product line of an order, as snapshotted when the order was saved.
#[derive(Debug, Clone, PartialEq, Eq, Deserialize)]
pub struct OrderItemRow {
    pub id: i64,
    pub product_id: String,
    pub name: String,
    #[serde(default)]
    pub price: i64,
    pub qty: i64,
}

/// An item together with the order line it came from.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ParsedItem {
    pub order_id: i64,
    pub item: OrderItemRow,
}

#[derive(Debug, Deserialize)]
struct LineType {
    #[serde(rename = "type")]
    kind: String,
}

#[derive(Debug, Deserialize)]
struct HoldsRow {
    row: serde_json::Value,
}

/// One `{"type":"order","row":{...}}` line, read straight into [`OrderRow`]
/// so the row is not built twice through `serde_json::Value`.
#[derive(Debug, Deserialize)]
struct OrderLine {
    row: OrderRow,
    #[serde(default)]
    items: Vec<OrderItemRow>,
}

#[derive(Debug, Deserialize)]
struct HoldsFooter {
    sha256: String,
}

/// Everything valid read from one file.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ParsedExport {
    pub meta: Option<MetaLine>,
    pub orders: Vec<OrderRow>,
    /// Items of every order, in file order.
    pub items: Vec<ParsedItem>,
    pub store: Option<serde_json::Value>,
    pub catalog: Vec<serde_json::Value>,
    pub payment_methods: Vec<serde_json::Value>,
    /// Orders the phone deleted; applied after the upserts.
    pub tombstones: Vec<TombstoneRow>,
    /// Lines of a type this build does not know.
    pub ignored: usize,
}

/// Parses an exchange file held in memory.
///
/// The checksum covers every byte before the footer line, exactly as they
/// appear in the file (line endings included).
pub fn parse_export(text: &str) -> Result<ParsedExport, TransferError> {
    let mut hasher = Sha256::new();
    let mut parsed = ParsedExport::default();
    let mut footer: Option<String> = None;
    let mut seen_meta = false;
    let mut bom = true;

    for (index, raw) in text.split_inclusive('\n').enumerate() {
        let line_number = index + 1;
        let mut line = raw.trim_end_matches(['\r', '\n']);
        let mut hashed = raw;
        if bom {
            bom = false;
            if let Some(rest) = line.strip_prefix('\u{feff}') {
                // The BOM is an encoding marker, not content.
                line = rest;
                hashed = &raw[3..];
            }
        }
        if footer.is_some() {
            if line.trim().is_empty() {
                continue;
            }
            return Err(TransferError::MalformedRow {
                line: line_number,
                reason: "baris setelah footer".to_string(),
            });
        }
        if line.trim().is_empty() {
            hasher.update(hashed.as_bytes());
            continue;
        }
        let kind: LineType =
            serde_json::from_str(line).map_err(|error| TransferError::MalformedRow {
                line: line_number,
                reason: error.to_string(),
            })?;
        if kind.kind == "footer" {
            footer = Some(
                serde_json::from_str::<HoldsFooter>(line)
                    .map_err(|error| TransferError::MalformedRow {
                        line: line_number,
                        reason: error.to_string(),
                    })?
                    .sha256,
            );
            continue;
        }
        hasher.update(hashed.as_bytes());
        match kind.kind.as_str() {
            "meta" => {
                let meta = serde_json::from_str::<MetaLine>(line).map_err(|error| {
                    TransferError::MalformedRow {
                        line: line_number,
                        reason: error.to_string(),
                    }
                })?;
                if meta.format != "shop-yoo-data" {
                    return Err(TransferError::FormatUnsupported);
                }
                if meta.version == 0 || meta.version > FORMAT_VERSION {
                    return Err(TransferError::VersionNewer {
                        found: meta.version,
                        max: FORMAT_VERSION,
                    });
                }
                parsed.meta = Some(meta);
                seen_meta = true;
            }
            "order" => {
                let parsed_line = serde_json::from_str::<OrderLine>(line).map_err(|error| {
                    TransferError::MalformedRow {
                        line: line_number,
                        reason: error.to_string(),
                    }
                })?;
                let order = parsed_line.row;
                if order.grand_total < 0 {
                    return Err(TransferError::MalformedRow {
                        line: line_number,
                        reason: "total tidak boleh negatif".to_string(),
                    });
                }
                if let Some(item) = parsed_line.items.iter().find(|item| item.qty < 0) {
                    return Err(TransferError::MalformedRow {
                        line: line_number,
                        reason: format!("qty item {} tidak boleh negatif", item.id),
                    });
                }
                parsed.orders.push(order);
                let order_id = parsed
                    .orders
                    .last()
                    .map(|order| order.id)
                    .unwrap_or_default();
                parsed.items.extend(
                    parsed_line
                        .items
                        .into_iter()
                        .map(|item| ParsedItem { order_id, item }),
                );
            }
            "store" => {
                parsed.store = Some(
                    serde_json::from_str::<HoldsRow>(line)
                        .map_err(|error| TransferError::MalformedRow {
                            line: line_number,
                            reason: error.to_string(),
                        })?
                        .row,
                );
            }
            "catalog" => parsed.catalog.push(
                serde_json::from_str::<HoldsRow>(line)
                    .map_err(|error| TransferError::MalformedRow {
                        line: line_number,
                        reason: error.to_string(),
                    })?
                    .row,
            ),
            "tombstone" => {
                let tombstone = serde_json::from_str::<TombstoneRow>(line).map_err(|error| {
                    TransferError::MalformedRow {
                        line: line_number,
                        reason: error.to_string(),
                    }
                })?;
                // Same closed set as `report-engine`: a typo in the table name
                // must fail the file instead of silently deleting nothing.
                if !matches!(
                    tombstone.table.as_str(),
                    "orders" | "purchases" | "catalog" | "payment_methods" | "store"
                ) {
                    return Err(TransferError::MalformedRow {
                        line: line_number,
                        reason: format!("tabel tombstone tidak dikenal: {}", tombstone.table),
                    });
                }
                if tombstone.key.trim().is_empty() {
                    return Err(TransferError::MalformedRow {
                        line: line_number,
                        reason: "kunci tombstone kosong".to_string(),
                    });
                }
                if tombstone.deleted_at <= 0 {
                    return Err(TransferError::MalformedRow {
                        line: line_number,
                        reason: "deleted_at tombstone tidak valid".to_string(),
                    });
                }
                parsed.tombstones.push(tombstone);
            }
            "payment_method" => parsed.payment_methods.push(
                serde_json::from_str::<HoldsRow>(line)
                    .map_err(|error| TransferError::MalformedRow {
                        line: line_number,
                        reason: error.to_string(),
                    })?
                    .row,
            ),
            _ => parsed.ignored += 1,
        }
    }

    if !seen_meta {
        return Err(TransferError::FormatUnsupported);
    }
    let Some(expected) = footer else {
        return Err(TransferError::ChecksumMismatch);
    };
    let actual = hex(&hasher.finalize());
    if !actual.eq_ignore_ascii_case(&expected) {
        return Err(TransferError::ChecksumMismatch);
    }
    Ok(parsed)
}

/// Lowercase hex of a digest.
fn hex(bytes: &[u8]) -> String {
    bytes.iter().map(|byte| format!("{byte:02x}")).collect()
}

/// Builds the footer hash for `content` (all lines before the footer).
pub fn checksum(content: &str) -> String {
    hex(&Sha256::digest(content.as_bytes()))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn export(body: &str) -> String {
        let meta = r#"{"type":"meta","format":"shop-yoo-data","version":1,"db_schema":17,"exported_at":"2026-12-19T08:00:00Z"}"#;
        let content = format!("{meta}\n{body}\n");
        format!(
            "{content}{{\"type\":\"footer\",\"sha256\":\"{}\"}}\n",
            checksum(&content)
        )
    }

    #[test]
    fn a_valid_file_is_parsed() {
        let order = r#"{"type":"order","row":{"id":1,"created_at":100,"updated_at":100,"grand_total":90000,"customer_name":"Ani","payment_method":"Tunai"}}"#;
        let parsed = parse_export(&export(&format!("{order}\n"))).unwrap();
        assert_eq!(parsed.meta.as_ref().unwrap().version, 1);
        assert_eq!(parsed.orders.len(), 1);
        assert_eq!(parsed.orders[0].customer_name, "Ani");
    }

    #[test]
    fn a_tampered_line_breaks_the_checksum() {
        let order = r#"{"type":"order","row":{"id":1,"created_at":100,"updated_at":100,"grand_total":90000,"customer_name":"Ani","payment_method":"Tunai"}}"#;
        let text = export(&format!("{order}\n")).replace("90000", "1");
        assert_eq!(parse_export(&text), Err(TransferError::ChecksumMismatch));
    }

    #[test]
    fn a_newer_format_is_refused() {
        let meta = r#"{"type":"meta","format":"shop-yoo-data","version":9,"db_schema":17,"exported_at":"x"}"#;
        let content = format!("{meta}\n");
        let text = format!(
            "{content}{{\"type\":\"footer\",\"sha256\":\"{}\"}}\n",
            checksum(&content)
        );
        assert_eq!(
            parse_export(&text),
            Err(TransferError::VersionNewer {
                found: 9,
                max: FORMAT_VERSION
            })
        );
    }

    #[test]
    fn a_version_zero_meta_is_refused() {
        let meta = r#"{"type":"meta","format":"shop-yoo-data","version":0,"db_schema":17,"exported_at":"x"}"#;
        let content = format!("{meta}\n");
        let text = format!(
            "{content}{{\"type\":\"footer\",\"sha256\":\"{}\"}}\n",
            checksum(&content)
        );
        assert_eq!(
            parse_export(&text),
            Err(TransferError::VersionNewer {
                found: 0,
                max: FORMAT_VERSION
            })
        );
    }

    /// A v3 file is what every current phone writes; the desktop must read it.
    #[test]
    fn a_v3_file_from_the_phone_is_read() {
        let text = export_v3(&format!("{V3_ORDER}\n{V3_UNKNOWN_LINES}"));
        let parsed = parse_export(&text).expect("v3 file");

        assert_eq!(parsed.meta.as_ref().unwrap().version, 3);
        assert_eq!(parsed.orders.len(), 1);
        assert_eq!(parsed.orders[0].id, 41);
        assert_eq!(parsed.orders[0].customer_name, "Ani");
        assert_eq!(parsed.items.len(), 2);
        assert_eq!(parsed.items[1].order_id, 41);
        assert_eq!(parsed.items[1].item.qty, 2);
        // Store and catalog rows are kept as raw JSON for the report views.
        assert!(parsed.store.is_some());
        assert_eq!(parsed.catalog.len(), 1);
        // Purchases and camera rows are counted, not rejected; the tombstone
        // is kept so a delete can reach the local copy.
        assert_eq!(parsed.ignored, 2, "ignored lines: {}", parsed.ignored);
        assert_eq!(parsed.tombstones.len(), 1);
        assert_eq!(parsed.tombstones[0].table, "catalog");
        assert_eq!(parsed.tombstones[0].key, "p9");
        assert_eq!(parsed.tombstones[0].deleted_at, 950);
    }

    /// v2 files (uid/updated_by, no purchases) must keep working.
    #[test]
    fn a_v2_file_is_still_read() {
        let meta = r#"{"type":"meta","format":"shop-yoo-data","version":2,"db_schema":18,"exported_at":"x"}"#;
        let content = format!("{meta}\n{V2_ORDER}\n");
        let text = format!(
            "{content}{{\"type\":\"footer\",\"sha256\":\"{}\"}}\n",
            checksum(&content)
        );
        let parsed = parse_export(&text).expect("v2 file");
        assert_eq!(parsed.orders.len(), 1);
        assert_eq!(parsed.orders[0].updated_at, 200);
    }

    const V2_ORDER: &str = r#"{"type":"order","row":{"id":7,"uid":"uid-7","customer_name":"Budi","customer_phone":"","date_text":"1 Des 2026","mode":"Bayar di tempat","payment_method":"QRIS","instructions":"","discount_idr":"0","shipping_idr":"0","tax_percent":"0","custom_charge_amount":"0","custom_charge_desc":"","grand_total":45000,"created_at":150,"updated_at":200,"device_id":"android-a"},"items":[]}"#;

    const V3_ORDER: &str = r#"{"type":"order","row":{"id":41,"uid":"0f1e2d3c","customer_name":"Ani","customer_phone":"","date_text":"31 Des 2026","mode":"Bayar di tempat","payment_method":"Tunai","instructions":"","discount_idr":"0","shipping_idr":"0","tax_percent":"0","custom_charge_amount":"0","custom_charge_desc":"","grand_total":90000,"created_at":1000,"updated_at":2000,"device_id":"android-b"},"items":[{"id":101,"product_id":"p1","name":"Pempek bulat","subtitle":null,"price":80000,"qty":1,"badge_label":"","position":0},{"id":102,"product_id":"p2","name":"Pemsoy","subtitle":null,"price":5000,"qty":2,"badge_label":"","position":1}]}"#;

    /// Rows a v3 file carries that the desktop deliberately does not model.
    const V3_UNKNOWN_LINES: &str = concat!(
        r#"{"type":"store","row":{"id":1,"name":"Cemilin Pempek","phone":"","show_phone":true,"show_tiktok":false,"time_zone":"Asia/Makassar","logo":null,"show_logo":false,"updated_at":900,"device_id":"android-b"}}"#,
        "\n",
        r#"{"type":"catalog","row":{"id":"p1","name":"Pempek bulat","price":80000,"updated_at":900,"device_id":"android-b"}}"#,
        "\n",
        r#"{"type":"purchase","row":{"id":1,"uid":"pu-1","supplier":"Pasar","total":50000,"created_at":900,"updated_at":900,"device_id":"android-b"},"items":[]}"#,
        "\n",
        r#"{"type":"tombstone","table":"catalog","key":"p9","deleted_at":950,"device_id":"android-b"}"#,
        "\n",
        r#"{"type":"camera_profile","row":{"id":"cam1","label":"CCTV"}}"#,
    );

    /// Builds a v3 file: the real meta shape plus a footer.
    fn export_v3(body: &str) -> String {
        let meta = r#"{"type":"meta","format":"shop-yoo-data","version":3,"db_schema":19,"app_version":"0.2.71","exported_at":"2026-12-31T02:00:00Z","device_id":"android-b","scope":["orders","purchases","catalog","payment_methods","store_settings","logo","camera_profiles","table_config"]}"#;
        let content = format!("{meta}\n{body}\n");
        format!(
            "{content}{{\"type\":\"footer\",\"lines\":6,\"sha256\":\"{}\"}}\n",
            checksum(&content)
        )
    }

    #[test]
    fn a_foreign_file_is_refused() {
        assert_eq!(
            parse_export("hello world\n"),
            Err(TransferError::MalformedRow {
                line: 1,
                reason: "expected value at line 1 column 1".to_string()
            })
        );
        assert_eq!(
            parse_export(
                r#"{"type":"meta","format":"other","version":1,"db_schema":1,"exported_at":"x"}"#
            ),
            Err(TransferError::FormatUnsupported)
        );
    }

    #[test]
    fn a_missing_footer_is_refused() {
        let meta = r#"{"type":"meta","format":"shop-yoo-data","version":1,"db_schema":17,"exported_at":"x"}"#;
        assert_eq!(parse_export(meta), Err(TransferError::ChecksumMismatch));
    }

    #[test]
    fn unknown_types_are_counted_not_rejected() {
        let extra = r#"{"type":"future_row","row":{}}"#;
        let parsed = parse_export(&export(&format!("{extra}\n"))).unwrap();
        assert_eq!(parsed.ignored, 1);
    }

    #[test]
    fn a_bom_and_crlf_line_endings_are_accepted() {
        let meta = r#"{"type":"meta","format":"shop-yoo-data","version":1,"db_schema":17,"exported_at":"x"}"#;
        let content = format!("{meta}\r\n");
        let text = format!(
            "\u{feff}{content}{{\"type\":\"footer\",\"sha256\":\"{}\"}}\r\n",
            checksum(&content)
        );
        let result = parse_export(&text);
        assert!(result.is_ok(), "{result:?}");
    }

    #[test]
    fn a_truncated_file_is_refused() {
        let full = export("");
        let cut = &full[..full.len() / 2];
        assert!(parse_export(cut).is_err());
    }

    #[test]
    fn a_line_after_the_footer_is_refused() {
        let text = format!("{}{}", export(""), r#"{"type":"order","row":{}}"#);
        let result = parse_export(&text);
        let is_after_footer = match &result {
            Err(TransferError::MalformedRow { reason, .. }) => reason.contains("setelah footer"),
            _ => false,
        };
        assert!(is_after_footer, "{result:?}");
    }

    #[test]
    fn a_negative_total_is_refused() {
        let order = r#"{"type":"order","row":{"id":1,"created_at":100,"updated_at":100,"grand_total":-1,"customer_name":"Ani","payment_method":"Tunai"}}"#;
        assert!(matches!(
            parse_export(&export(&format!("{order}\n"))),
            Err(TransferError::MalformedRow { reason, .. }) if reason.contains("negatif")
        ));
    }

    #[test]
    fn a_trailing_blank_line_is_ignored() {
        let text = format!("{}\n\n", export(""));
        assert!(parse_export(&text).is_ok());
    }

    #[test]
    fn order_items_are_read_with_the_order() {
        let order = r#"{"type":"order","row":{"id":1,"created_at":100,"updated_at":100,"grand_total":90000,"customer_name":"Ani","payment_method":"Tunai"},"items":[{"id":11,"product_id":"1","name":"Pempek bulat","price":80000,"qty":1},{"id":12,"product_id":"2","name":"Pemsoy","price":50000,"qty":2}]}"#;
        let parsed = parse_export(&export(&format!("{order}\n"))).unwrap();
        assert_eq!(parsed.orders.len(), 1);
        assert_eq!(parsed.items.len(), 2);
        assert_eq!(parsed.items[1].order_id, 1);
        assert_eq!(parsed.items[1].item.name, "Pemsoy");
        assert_eq!(parsed.items[1].item.qty, 2);
        assert_eq!(parsed.items[1].item.price, 50_000);
    }

    #[test]
    fn an_order_without_items_is_still_valid() {
        let parsed = parse_export(&export(&format!("{ORDER_WITHOUT_ITEMS}\n"))).unwrap();
        assert!(parsed.items.is_empty());
    }

    #[test]
    fn a_negative_item_qty_is_refused() {
        let order = r#"{"type":"order","row":{"id":1,"created_at":100,"updated_at":100,"grand_total":1,"customer_name":"Ani","payment_method":"Tunai"},"items":[{"id":11,"product_id":"1","name":"Pempek bulat","price":1,"qty":-2}]}"#;
        assert!(matches!(
            parse_export(&export(&format!("{order}\n"))),
            Err(TransferError::MalformedRow { reason, .. }) if reason.contains("qty item")
        ));
    }

    const ORDER_WITHOUT_ITEMS: &str = r#"{"type":"order","row":{"id":1,"created_at":100,"updated_at":100,"grand_total":90000,"customer_name":"Ani","payment_method":"Tunai"}}"#;
}
