//! Parser for the JSONL exchange format shared with the phone.
//!
//! The desktop only *reads* files: the phone stays the single database
//! writer, and every line is validated before anything reaches the local
//! copy. Unknown line types are ignored so a newer phone can add rows
//! without breaking an older desktop.

use serde::Deserialize;
use sha2::{Digest, Sha256};

/// Format version this build understands.
pub const FORMAT_VERSION: u32 = 1;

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
    pub created_at: i64,
    pub updated_at: i64,
    pub grand_total: i64,
    pub customer_name: String,
    pub payment_method: String,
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

#[derive(Debug, Deserialize)]
struct HoldsFooter {
    sha256: String,
}

/// Everything valid read from one file.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ParsedExport {
    pub meta: Option<MetaLine>,
    pub orders: Vec<OrderRow>,
    pub store: Option<serde_json::Value>,
    pub catalog: Vec<serde_json::Value>,
    pub payment_methods: Vec<serde_json::Value>,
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

    for (index, raw) in text.split_inclusive('\n').enumerate() {
        let line_number = index + 1;
        let line = raw.trim_end_matches(['\r', '\n']);
        if line.trim().is_empty() {
            hasher.update(raw.as_bytes());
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
            break;
        }
        hasher.update(raw.as_bytes());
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
                if meta.version > FORMAT_VERSION {
                    return Err(TransferError::VersionNewer {
                        found: meta.version,
                        max: FORMAT_VERSION,
                    });
                }
                parsed.meta = Some(meta);
                seen_meta = true;
            }
            "order" => {
                let row = serde_json::from_str::<HoldsRow>(line)
                    .map_err(|error| TransferError::MalformedRow {
                        line: line_number,
                        reason: error.to_string(),
                    })?
                    .row;
                let order = serde_json::from_value::<OrderRow>(row).map_err(|error| {
                    TransferError::MalformedRow {
                        line: line_number,
                        reason: error.to_string(),
                    }
                })?;
                if order.grand_total < 0 {
                    return Err(TransferError::MalformedRow {
                        line: line_number,
                        reason: "total tidak boleh negatif".to_string(),
                    });
                }
                parsed.orders.push(order);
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
        let content = format!("{meta}\n{body}");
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
            Err(TransferError::VersionNewer { found: 9, max: 1 })
        );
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
}
