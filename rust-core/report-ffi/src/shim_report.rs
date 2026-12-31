//! Plain C ABI for the Kotlin/Native report and purchase readers.
//!
//! The export and import shims already cross this boundary; the report screens
//! need the same treatment. UniFFI's records travel as `RustBuffer`s that only
//! its generated Swift/Kotlin-JVM bindings decode, so this module keeps the
//! request/result to fixed-layout structs plus JSON for the variable-length
//! parts (daily rows, transaction rows, product rows).
//!
//! Nothing here decides anything: the window comes from `report-engine`'s
//! `period_bounds`, the range cap and grouping come from its reader, and the
//! database is opened read-only. JSON is serialized here only because the
//! Kotlin/Native side needs to decode it with explicit DTOs.

use std::collections::HashMap;
use std::ffi::{c_char, CStr};
use std::os::raw::c_int;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, OnceLock};

use report_engine as engine;
use serde::Serialize;

use crate::shim::{
    read_path, SHOPYOO_DB_BUSY, SHOPYOO_DB_UNAVAILABLE, SHOPYOO_INTERNAL, SHOPYOO_MALFORMED_ROW,
    SHOPYOO_OK, SHOPYOO_RANGE_TOO_LONG, SHOPYOO_SCHEMA_UNSUPPORTED,
};

/// `zone_id` is not a known IANA zone.
pub const SHOPYOO_INVALID_ZONE: c_int = 17;
/// The read stopped because its cancel handle fired.
pub const SHOPYOO_CANCELLED: c_int = 18;
/// A total no longer fits the Kotlin types.
pub const SHOPYOO_OVERFLOW: c_int = 19;
/// The reader hit its page budget before the period ended.
pub const SHOPYOO_PAGE_LIMIT: c_int = 20;

/// One period request. Mirrors `ShopYooReportPeriod` in the C header.
#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct ShopYooReportPeriod {
    /// One of `SHOPYOO_PRESET_*`.
    pub preset: i32,
    /// Whether [`Self::start_epoch_day`] is meaningful.
    pub has_start: i32,
    /// Whether [`Self::end_epoch_day`] is meaningful.
    pub has_end: i32,
    /// First day of a range, in epoch days.
    pub start_epoch_day: i64,
    /// Last day of a range, in epoch days (inclusive).
    pub end_epoch_day: i64,
    /// Wall clock in UTC millis.
    pub now_millis: i64,
    /// IANA zone of the store.
    pub zone_id: *const c_char,
}

/// Half-open UTC window of a period. Mirrors `ShopYooReportBounds`.
#[repr(C)]
#[derive(Debug, Clone, Copy, Default)]
pub struct ShopYooReportBounds {
    /// One of `SHOPYOO_*`.
    pub code: i32,
    /// First instant inside the period.
    pub start_millis: i64,
    /// First instant after the period.
    pub end_millis: i64,
}

fn preset_of(value: i32) -> engine::ReportPreset {
    match value {
        crate::shim::SHOPYOO_PRESET_TODAY => engine::ReportPreset::Today,
        crate::shim::SHOPYOO_PRESET_WEEK => engine::ReportPreset::Week,
        crate::shim::SHOPYOO_PRESET_MONTH => engine::ReportPreset::Month,
        crate::shim::SHOPYOO_PRESET_RANGE => engine::ReportPreset::Range,
        _ => engine::ReportPreset::All,
    }
}

fn period_of(request: &ShopYooReportPeriod) -> engine::ReportPeriod {
    engine::ReportPeriod {
        preset: preset_of(request.preset),
        start_epoch_day: (request.has_start != 0).then_some(request.start_epoch_day),
        end_epoch_day: (request.has_end != 0).then_some(request.end_epoch_day),
        zone_id: read_path(request.zone_id).unwrap_or_default(),
        now_millis: request.now_millis,
    }
}

fn status_of(error: &engine::ReportError) -> c_int {
    match error {
        engine::ReportError::InvalidZone { .. } => SHOPYOO_INVALID_ZONE,
        engine::ReportError::InvalidRange { .. } => crate::shim::SHOPYOO_INVALID_RANGE,
        engine::ReportError::RangeTooLong { .. } => SHOPYOO_RANGE_TOO_LONG,
        engine::ReportError::Cancelled => SHOPYOO_CANCELLED,
        engine::ReportError::Overflow => SHOPYOO_OVERFLOW,
        engine::ReportError::DatabaseUnavailable => SHOPYOO_DB_UNAVAILABLE,
        engine::ReportError::UnsupportedSchema { .. } => SHOPYOO_SCHEMA_UNSUPPORTED,
        engine::ReportError::DatabaseBusy => SHOPYOO_DB_BUSY,
        engine::ReportError::MalformedRow { .. } => SHOPYOO_MALFORMED_ROW,
        engine::ReportError::PageLimitReached { .. } => SHOPYOO_PAGE_LIMIT,
    }
}

/// Hands the JSON to the caller, who frees it with [`shop_yoo_report_free`].
fn write_json<T: Serialize>(value: &T, out: *mut *mut c_char) -> c_int {
    let text = match serde_json::to_string(value) {
        Ok(text) => text,
        Err(_) => return SHOPYOO_INTERNAL,
    };
    let mut owned = text.into_bytes();
    owned.push(0);
    let pointer = owned.as_mut_ptr() as *mut c_char;
    std::mem::forget(owned);
    if !out.is_null() {
        // SAFETY: the caller guarantees `out` is writable.
        unsafe { *out = pointer };
    }
    SHOPYOO_OK
}

fn cancels() -> &'static Mutex<HashMap<i64, Arc<engine::CancelToken>>> {
    static CANCELS: OnceLock<Mutex<HashMap<i64, Arc<engine::CancelToken>>>> = OnceLock::new();
    CANCELS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn registry() -> MutexGuard<'static, HashMap<i64, Arc<engine::CancelToken>>> {
    cancels()
        .lock()
        .unwrap_or_else(|poison| poison.into_inner())
}

fn cancel_for(handle: i64) -> Option<Arc<engine::CancelToken>> {
    if handle == 0 {
        return None;
    }
    registry().get(&handle).cloned()
}

/// JSON view of one daily row; field names match the Kotlin DTOs.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct DailyTotalJson {
    date: String,
    order_count: u32,
    revenue: i64,
}

/// JSON view of one transaction row.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct TransactionRowJson {
    id: i64,
    created_at: i64,
    date: String,
    customer_name: String,
    payment_method: String,
    grand_total: i64,
    item_count: u32,
}

/// JSON view of the Transactions tab.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct TransactionReportJson {
    order_count: u32,
    revenue: i64,
    average: i64,
    daily: Vec<DailyTotalJson>,
    rows: Vec<TransactionRowJson>,
    rows_truncated: bool,
}

/// JSON view of one product row.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProductSalesJson {
    key: String,
    name: String,
    badge_label: String,
    qty: u64,
    revenue: i64,
}

/// JSON view of the Products tab.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ProductReportJson {
    total_qty: u64,
    revenue: i64,
    unique_products: u32,
    rows: Vec<ProductSalesJson>,
    products_truncated: bool,
}

/// JSON view of both tabs.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct ReportResultJson {
    transactions: TransactionReportJson,
    products: ProductReportJson,
    scanned_orders: u64,
}

/// JSON view of one purchase day.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PurchaseDailyTotalJson {
    date: String,
    purchase_count: u32,
    spend: i64,
}

/// JSON view of the purchase summary.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PurchaseReportJson {
    purchase_count: u32,
    total_spend: i64,
    total_paid: i64,
    outstanding: i64,
    daily: Vec<PurchaseDailyTotalJson>,
}

/// JSON view of one price suggestion.
#[derive(Serialize)]
#[serde(rename_all = "camelCase")]
struct PriceSuggestionJson {
    price_idr: i64,
    supplier_name: String,
    purchased_at: i64,
    match_kind: &'static str,
}

/// One lookup request, mirroring the Kotlin `PriceLookup`.
#[derive(serde::Deserialize)]
#[serde(rename_all = "camelCase")]
struct PriceLookupJson {
    #[serde(default)]
    product_id: String,
    #[serde(default)]
    unit: String,
}

/// Resolves `period` into a half-open window without touching the database.
///
/// # Safety
///
/// `period` must be null or point to a readable [`ShopYooReportPeriod`] whose
/// `zone_id` is NUL-terminated UTF-8; `out` must be null or writable.
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_report_bounds(
    period: *const ShopYooReportPeriod,
    out: *mut ShopYooReportBounds,
) -> c_int {
    let code = catch_unwind(AssertUnwindSafe(|| {
        if period.is_null() {
            return SHOPYOO_INTERNAL;
        }
        // SAFETY: the caller promises a readable request.
        let period = unsafe { &*period };
        match engine::period_bounds(&period_of(period)) {
            Ok(bounds) => {
                if !out.is_null() {
                    // SAFETY: the caller guarantees `out` is writable.
                    unsafe {
                        *out = ShopYooReportBounds {
                            code: SHOPYOO_OK,
                            start_millis: bounds.start_millis,
                            end_millis: bounds.end_millis,
                        };
                    }
                }
                SHOPYOO_OK
            }
            Err(error) => status_of(&error),
        }
    }))
    .unwrap_or(SHOPYOO_INTERNAL);
    if !out.is_null() {
        // SAFETY: the caller guarantees `out` is writable.
        unsafe { (*out).code = code };
    }
    code
}

/// Creates a fresh, never-reused cancel handle.
#[no_mangle]
pub extern "C" fn shop_yoo_report_cancel_new() -> i64 {
    static NEXT: AtomicI64 = AtomicI64::new(1);
    let handle = NEXT.fetch_add(1, Ordering::Relaxed);
    registry().insert(handle, Arc::new(engine::CancelToken::new()));
    handle
}

/// Asks the read using `handle` to stop at the next page boundary.
#[no_mangle]
pub extern "C" fn shop_yoo_report_cancel_fire(handle: i64) -> c_int {
    match registry().get(&handle) {
        Some(token) => {
            token.cancel();
            SHOPYOO_OK
        }
        None => SHOPYOO_INTERNAL,
    }
}

/// Drops the handle; a later read cannot reuse it.
#[no_mangle]
pub extern "C" fn shop_yoo_report_cancel_free(handle: i64) -> c_int {
    match registry().remove(&handle) {
        Some(_) => SHOPYOO_OK,
        None => SHOPYOO_INTERNAL,
    }
}

/// Reads both report tabs for a window Kotlin already resolved.
///
/// # Safety
///
/// `db_path`, `zone_id`, and `hidden_ids_json` must be null or NUL-terminated
/// UTF-8; `out_json` must be null or writable for one `char *`.
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_report_summarize(
    db_path: *const c_char,
    start_millis: i64,
    end_millis: i64,
    zone_id: *const c_char,
    hidden_ids_json: *const c_char,
    cancel_handle: i64,
    out_json: *mut *mut c_char,
) -> c_int {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(db_path) = read_path(db_path) else {
            return SHOPYOO_DB_UNAVAILABLE;
        };
        let zone = read_path(zone_id).unwrap_or_default();
        let hidden: Vec<String> = match read_path(hidden_ids_json) {
            Some(text) if !text.trim().is_empty() => match serde_json::from_str(&text) {
                Ok(ids) => ids,
                Err(_) => return SHOPYOO_INTERNAL,
            },
            _ => Vec::new(),
        };
        let bounds = engine::PeriodBounds {
            start_millis,
            end_millis,
            zone_id: zone,
        };
        let token = cancel_for(cancel_handle);
        let result = match token {
            Some(token) => engine::summarize_from_db_cancellable(
                std::path::Path::new(&db_path),
                &bounds,
                &hidden,
                engine::MAX_PAGES,
                &token,
            ),
            None => {
                engine::summarize_from_db_bounds(std::path::Path::new(&db_path), &bounds, &hidden)
            }
        };
        match result {
            Ok(result) => write_json(&result_json(result), out_json),
            Err(error) => status_of(&error),
        }
    }))
    .unwrap_or(SHOPYOO_INTERNAL)
}

/// Summarizes supplier purchases for `period`.
///
/// # Safety
///
/// `db_path` must be null or NUL-terminated UTF-8; `period` must be null or
/// readable; `out_json` must be null or writable for one `char *`.
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_purchase_summary(
    db_path: *const c_char,
    period: *const ShopYooReportPeriod,
    out_json: *mut *mut c_char,
) -> c_int {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(db_path) = read_path(db_path) else {
            return SHOPYOO_DB_UNAVAILABLE;
        };
        if period.is_null() {
            return SHOPYOO_INTERNAL;
        }
        // SAFETY: the caller promises a readable request.
        let period = unsafe { &*period };
        let report = match engine::summarize_purchases_from_db(
            std::path::Path::new(&db_path),
            &period_of(period),
        ) {
            Ok(report) => report,
            Err(error) => return status_of(&error),
        };
        write_json(&purchase_json(report), out_json)
    }))
    .unwrap_or(SHOPYOO_INTERNAL)
}

/// Newest paid price for each requested product/unit pair.
///
/// # Safety
///
/// `db_path`, `lookups_json`, and `supplier_key` must be null or
/// NUL-terminated UTF-8; `out_json` must be null or writable for one `char *`.
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_purchase_suggest(
    db_path: *const c_char,
    lookups_json: *const c_char,
    supplier_key: *const c_char,
    out_json: *mut *mut c_char,
) -> c_int {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(db_path) = read_path(db_path) else {
            return SHOPYOO_DB_UNAVAILABLE;
        };
        let lookups: Vec<PriceLookupJson> = match read_path(lookups_json) {
            Some(text) if !text.trim().is_empty() => match serde_json::from_str(&text) {
                Ok(lookups) => lookups,
                Err(_) => return SHOPYOO_INTERNAL,
            },
            _ => Vec::new(),
        };
        let requests: Vec<engine::PriceLookupRequest> = lookups
            .into_iter()
            .map(|lookup| engine::PriceLookupRequest {
                product_id: lookup.product_id,
                unit: lookup.unit,
            })
            .collect();
        let supplier = read_path(supplier_key).unwrap_or_default();
        let suggestions = match engine::suggest_purchase_prices_from_db(
            std::path::Path::new(&db_path),
            &requests,
            &supplier,
        ) {
            Ok(suggestions) => suggestions,
            Err(error) => return status_of(&error),
        };
        let rows: Vec<Option<PriceSuggestionJson>> = suggestions
            .into_iter()
            .map(|suggestion| {
                suggestion.map(|s| PriceSuggestionJson {
                    price_idr: s.price_idr,
                    supplier_name: s.supplier_name,
                    purchased_at: s.purchased_at,
                    match_kind: match s.match_kind {
                        engine::PriceSuggestionMatch::SameSupplier => "sameSupplier",
                        engine::PriceSuggestionMatch::OtherSupplier => "otherSupplier",
                    },
                })
            })
            .collect();
        write_json(&rows, out_json)
    }))
    .unwrap_or(SHOPYOO_INTERNAL)
}

/// Frees a JSON string returned by this module.
///
/// # Safety
///
/// `json` must be null or was returned by this module and not freed yet.
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_report_free(json: *mut c_char) {
    if json.is_null() {
        return;
    }
    let raw = json as *mut u8;
    let len = unsafe { CStr::from_ptr(json) }.to_bytes().len();
    // SAFETY: `write_json` leaked exactly the text plus its terminator.
    drop(unsafe { Vec::from_raw_parts(raw, len + 1, len + 1) });
}

fn result_json(result: engine::ReportResult) -> ReportResultJson {
    ReportResultJson {
        transactions: TransactionReportJson {
            order_count: result.transactions.order_count,
            revenue: result.transactions.revenue,
            average: result.transactions.average,
            daily: result
                .transactions
                .daily
                .into_iter()
                .map(|day| DailyTotalJson {
                    date: day.date,
                    order_count: day.order_count,
                    revenue: day.revenue,
                })
                .collect(),
            rows: result
                .transactions
                .rows
                .into_iter()
                .map(|row| TransactionRowJson {
                    id: row.id,
                    created_at: row.created_at,
                    date: row.date,
                    customer_name: row.customer_name,
                    payment_method: row.payment_method,
                    grand_total: row.grand_total,
                    item_count: row.item_count,
                })
                .collect(),
            rows_truncated: result.transactions.rows_truncated,
        },
        products: ProductReportJson {
            total_qty: result.products.total_qty,
            revenue: result.products.revenue,
            unique_products: result.products.unique_products,
            rows: result
                .products
                .rows
                .into_iter()
                .map(|row| ProductSalesJson {
                    key: row.key,
                    name: row.name,
                    badge_label: row.badge_label,
                    qty: row.qty,
                    revenue: row.revenue,
                })
                .collect(),
            products_truncated: result.products.products_truncated,
        },
        scanned_orders: result.scanned_orders,
    }
}

fn purchase_json(report: engine::PurchaseReport) -> PurchaseReportJson {
    PurchaseReportJson {
        purchase_count: report.purchase_count,
        total_spend: report.total_spend,
        total_paid: report.total_paid,
        outstanding: report.outstanding,
        daily: report
            .daily
            .into_iter()
            .map(|day| PurchaseDailyTotalJson {
                date: day.date,
                purchase_count: day.purchase_count,
                spend: day.spend,
            })
            .collect(),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_unknown_cancel_handle_is_reported_not_dereferenced() {
        assert_eq!(shop_yoo_report_cancel_fire(9_999_999), SHOPYOO_INTERNAL);
        assert_eq!(shop_yoo_report_cancel_free(9_999_999), SHOPYOO_INTERNAL);
    }

    #[test]
    fn a_missing_database_is_reported_as_unavailable() {
        let mut out: *mut c_char = std::ptr::null_mut();
        let code = unsafe {
            shop_yoo_report_summarize(
                std::ptr::null(),
                0,
                1,
                std::ptr::null(),
                std::ptr::null(),
                0,
                &mut out,
            )
        };
        assert_eq!(code, SHOPYOO_DB_UNAVAILABLE);
        assert!(out.is_null());
    }
}
