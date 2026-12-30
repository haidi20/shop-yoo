//! UniFFI facade for supplier purchase summaries and price suggestions.

use std::path::Path;

use report_engine as engine;

use crate::report::{guard, ReportError, ReportPeriod};

/// One day of a purchase summary.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PurchaseDailyTotal {
    /// Local date as `yyyy-MM-dd`.
    pub date: String,
    /// Purchases recorded that day.
    pub purchase_count: u32,
    /// Money spent that day.
    pub spend: i64,
}

/// Totals for the purchase screen.
#[derive(Debug, Clone, Default, PartialEq, Eq, uniffi::Record)]
pub struct PurchaseReport {
    /// Purchases inside the selected period.
    pub purchase_count: u32,
    /// Money spent inside the selected period.
    pub total_spend: i64,
    /// Money paid inside the selected period.
    pub total_paid: i64,
    /// All-time unpaid balance; never filtered by the selected period.
    pub outstanding: i64,
    /// Daily totals inside the selected period, oldest first.
    pub daily: Vec<PurchaseDailyTotal>,
}

/// Where a suggested price came from.
#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum PriceSuggestionMatch {
    /// The newest matching line came from the selected supplier.
    SameSupplier,
    /// No line in the eight newest came from the selected supplier.
    OtherSupplier,
}

/// Most recent paid price for one catalog product and unit.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PriceSuggestion {
    /// Last paid unit price in rupiah.
    pub price_idr: i64,
    /// Raw supplier name stored on that purchase; empty for legacy rows.
    pub supplier_name: String,
    /// Purchase timestamp, UTC epoch millis.
    pub purchased_at: i64,
    /// Whether the price came from the selected supplier or another one.
    pub match_kind: PriceSuggestionMatch,
}

/// One product/unit pair whose last paid price is wanted.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PriceLookupRequest {
    /// Catalog product id stored on the purchase line.
    pub product_id: String,
    /// Purchase unit, e.g. `kg`.
    pub unit: String,
}

/// Reads supplier purchases from the Room database for one period.
#[uniffi::export]
pub fn summarize_purchases_from_db(
    db_path: String,
    period: ReportPeriod,
) -> Result<PurchaseReport, ReportError> {
    guard(|| {
        let report = engine::summarize_purchases_from_db(Path::new(&db_path), &period.into())?;
        Ok(report.into())
    })
}

/// Returns the newest paid price for one product and unit.
#[uniffi::export]
pub fn suggest_purchase_price_from_db(
    db_path: String,
    product_id: String,
    unit: String,
    supplier_key: String,
) -> Result<Option<PriceSuggestion>, ReportError> {
    guard(|| {
        let suggestion = engine::suggest_purchase_price_from_db(
            Path::new(&db_path),
            &product_id,
            &unit,
            &supplier_key,
        )?;
        Ok(suggestion.map(Into::into))
    })
}

/// Returns the newest paid price for each requested product and unit.
///
/// One connection serves the whole batch, so a picker that paints twelve rows
/// opens the read-only database once instead of once per row. The result is
/// aligned with `requests`; `null` means that pair has no paid history.
#[uniffi::export]
pub fn suggest_purchase_prices_from_db(
    db_path: String,
    requests: Vec<PriceLookupRequest>,
    supplier_key: String,
) -> Result<Vec<Option<PriceSuggestion>>, ReportError> {
    guard(|| {
        let requests: Vec<engine::PriceLookupRequest> = requests
            .into_iter()
            .map(|request| engine::PriceLookupRequest {
                product_id: request.product_id,
                unit: request.unit,
            })
            .collect();
        let suggestions =
            engine::suggest_purchase_prices_from_db(Path::new(&db_path), &requests, &supplier_key)?;
        Ok(suggestions
            .into_iter()
            .map(|suggestion| suggestion.map(Into::into))
            .collect())
    })
}

impl From<engine::PurchaseDailyTotal> for PurchaseDailyTotal {
    fn from(total: engine::PurchaseDailyTotal) -> Self {
        Self {
            date: total.date,
            purchase_count: total.purchase_count,
            spend: total.spend,
        }
    }
}

impl From<engine::PurchaseReport> for PurchaseReport {
    fn from(report: engine::PurchaseReport) -> Self {
        Self {
            purchase_count: report.purchase_count,
            total_spend: report.total_spend,
            total_paid: report.total_paid,
            outstanding: report.outstanding,
            daily: report.daily.into_iter().map(Into::into).collect(),
        }
    }
}

impl From<engine::PriceSuggestionMatch> for PriceSuggestionMatch {
    fn from(value: engine::PriceSuggestionMatch) -> Self {
        match value {
            engine::PriceSuggestionMatch::SameSupplier => Self::SameSupplier,
            engine::PriceSuggestionMatch::OtherSupplier => Self::OtherSupplier,
        }
    }
}

impl From<engine::PriceSuggestion> for PriceSuggestion {
    fn from(suggestion: engine::PriceSuggestion) -> Self {
        Self {
            price_idr: suggestion.price_idr,
            supplier_name: suggestion.supplier_name,
            purchased_at: suggestion.purchased_at,
            match_kind: suggestion.match_kind.into(),
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn period() -> ReportPeriod {
        ReportPeriod {
            preset: crate::report::ReportPreset::Month,
            start_epoch_day: None,
            end_epoch_day: None,
            zone_id: "UTC".to_string(),
            now_millis: 1_797_681_600_000,
        }
    }

    #[test]
    fn a_missing_database_returns_a_safe_error() {
        let missing = std::env::temp_dir().join(format!(
            "purchase-ffi-missing-{}.sqlite",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&missing);
        let error = summarize_purchases_from_db(missing.to_string_lossy().into_owned(), period())
            .unwrap_err();
        assert_eq!(error, ReportError::DatabaseUnavailable);
        assert_eq!(error.user_message(), "Data tidak bisa dibaca");
    }

    #[test]
    fn price_suggestion_for_a_missing_database_is_structured() {
        let missing = std::env::temp_dir().join(format!(
            "purchase-ffi-price-missing-{}.sqlite",
            std::process::id()
        ));
        let _ = std::fs::remove_file(&missing);
        let error = suggest_purchase_price_from_db(
            missing.to_string_lossy().into_owned(),
            "p1".to_string(),
            "kg".to_string(),
            "toko-sinar".to_string(),
        )
        .unwrap_err();
        assert_eq!(error, ReportError::DatabaseUnavailable);
    }
}
