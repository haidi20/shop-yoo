//! Types shared by the network, storage, and UI layers.

/// A phone found on the local network.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DeviceInfo {
    /// Stable id of the phone, kept across reconnects.
    pub id: String,
    /// Display name, e.g. `Cemilin Pempek - SM-A176B`.
    pub name: String,
    /// Host address announced by mDNS.
    pub host: String,
    /// HTTP port of the report server.
    pub port: u16,
}

/// One period request, mirrored from the phone's report API.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ReportPreset {
    Today,
    Week,
    Month,
    Range,
}

impl ReportPreset {
    /// Query value used by the phone's `/v1/report` endpoint.
    pub fn as_query(self) -> &'static str {
        match self {
            Self::Today => "today",
            Self::Week => "week",
            Self::Month => "month",
            Self::Range => "range",
        }
    }
}

/// One period request sent to the phone.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ReportRequest {
    pub preset: ReportPreset,
    /// First epoch day for [`ReportPreset::Range`].
    pub start_epoch_day: Option<i64>,
    /// Last epoch day for [`ReportPreset::Range`].
    pub end_epoch_day: Option<i64>,
}

impl ReportRequest {
    /// Query string (without `?`) for `/v1/report`.
    pub fn query(&self) -> String {
        let mut query = format!("preset={}", self.preset.as_query());
        if let Some(start) = self.start_epoch_day {
            query.push_str(&format!("&start={start}"));
        }
        if let Some(end) = self.end_epoch_day {
            query.push_str(&format!("&end={end}"));
        }
        query
    }
}

/// One day of the daily breakdown.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct DailyTotal {
    pub date: String,
    pub order_count: i64,
    pub revenue: i64,
}

/// One saved order inside the period.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct TransactionRow {
    pub id: i64,
    pub created_at: i64,
    pub date: String,
    pub customer_name: String,
    pub payment_method: String,
    pub grand_total: i64,
    pub item_count: i64,
}

/// Totals of the Transactions tab.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct TransactionReport {
    pub order_count: i64,
    pub revenue: i64,
    pub average: i64,
    pub daily: Vec<DailyTotal>,
    pub rows: Vec<TransactionRow>,
    pub rows_truncated: bool,
}

/// One product row of the Products tab.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ProductSales {
    pub key: String,
    pub name: String,
    pub badge_label: String,
    pub qty: i64,
    pub revenue: i64,
}

/// Totals of the Products tab.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct ProductReport {
    pub total_qty: i64,
    pub revenue: i64,
    pub unique_products: i64,
    pub rows: Vec<ProductSales>,
    pub products_truncated: bool,
}

/// Both tabs for one period.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct ReportResult {
    pub transactions: TransactionReport,
    pub products: ProductReport,
    pub scanned_orders: i64,
}
