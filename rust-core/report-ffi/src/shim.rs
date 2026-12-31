//! Plain C ABI used by the Kotlin/Native LAN sender.
//!
//! UniFFI returns records inside `RustBuffer`s that only its generated
//! Swift/Kotlin-JVM bindings can decode. Kotlin/Native has no generator wired
//! up here, and decoding that buffer by hand would break silently whenever a
//! field moves. This shim narrows the boundary to what cinterop can check:
//! UTF-8 strings in, fixed-layout structs out, one integer status.
//!
//! The decision logic is untouched: `report-engine` still chooses the rows,
//! validates them, and resolves conflicts; Rust writes the JSONL itself and
//! opens the Room file read-only.

use std::ffi::{c_char, CStr};
use std::os::raw::c_int;
use std::panic::{catch_unwind, AssertUnwindSafe};

use report_engine::transfer as engine;
use report_engine::CancelToken;
use report_engine::{ReportPeriod, ReportPreset};

use crate::transfer::TransferError;

/// The export finished and the file is complete.
pub const SHOPYOO_OK: c_int = 0;
/// The database file is missing or cannot be opened read-only.
pub const SHOPYOO_DB_UNAVAILABLE: c_int = 1;
/// Another connection held the lock past the busy timeout.
pub const SHOPYOO_DB_BUSY: c_int = 2;
/// `PRAGMA user_version` is outside the range this build reads.
pub const SHOPYOO_SCHEMA_UNSUPPORTED: c_int = 3;
/// A row could not be read as its expected type.
pub const SHOPYOO_MALFORMED_ROW: c_int = 4;
/// The output path could not be created, written, or flushed.
pub const SHOPYOO_OUTPUT_UNAVAILABLE: c_int = 5;
/// The requested report window is longer than one export may carry.
pub const SHOPYOO_RANGE_TOO_LONG: c_int = 6;
/// The requested report window is missing, reversed, or out of the calendar.
pub const SHOPYOO_INVALID_RANGE: c_int = 7;
/// A native panic was caught at the boundary.
pub const SHOPYOO_INTERNAL: c_int = 8;
/// The import file could not be read at all.
pub const SHOPYOO_FILE_UNREADABLE: c_int = 9;
/// The file is not a `shop-yoo-data` backup or the sales CSV.
pub const SHOPYOO_FORMAT_UNSUPPORTED: c_int = 10;
/// The file was written by a newer app; the update must come first.
pub const SHOPYOO_VERSION_NEWER: c_int = 11;
/// The footer checksum does not match the payload.
pub const SHOPYOO_CHECKSUM_MISMATCH: c_int = 12;
/// The file is missing its footer or is cut short.
pub const SHOPYOO_INCOMPLETE: c_int = 13;
/// Lines were rejected; nothing was written for them.
pub const SHOPYOO_INVALID_ROWS: c_int = 14;
/// The import session was used out of order.
pub const SHOPYOO_INVALID_STATE: c_int = 15;
/// No open session carries that handle.
pub const SHOPYOO_UNKNOWN_HANDLE: c_int = 16;

/// Whole-database snapshot, filtered by `since_millis`.
pub const SHOPYOO_KIND_SNAPSHOT: i32 = 0;
/// Report export of one period.
pub const SHOPYOO_KIND_PERIOD: i32 = 1;

/// Preset values, matching `report_engine::ReportPreset`.
pub const SHOPYOO_PRESET_TODAY: i32 = 0;
/// Monday through Sunday of the current week.
pub const SHOPYOO_PRESET_WEEK: i32 = 1;
/// The current calendar month.
pub const SHOPYOO_PRESET_MONTH: i32 = 2;
/// A picked range, inclusive on both ends.
pub const SHOPYOO_PRESET_RANGE: i32 = 3;
/// Everything from the epoch; still capped by the report range limit.
pub const SHOPYOO_PRESET_ALL: i32 = 4;

/// Canonical JSONL, the format a backup can be imported back.
pub const SHOPYOO_FORMAT_JSONL: i32 = 0;
/// Human-readable CSV for a spreadsheet; cannot be imported back.
pub const SHOPYOO_FORMAT_CSV: i32 = 1;

/// One export request. Mirrors `ShopYooExportRequest` in `shopyoo_export.h`.
#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct ShopYooExportRequest {
    /// Room database file, opened read-only.
    pub db_path: *const c_char,
    /// File to create or truncate.
    pub out_path: *const c_char,
    /// Device written in the meta line; also the change filter.
    pub device_id: *const c_char,
    /// App version written in the meta line.
    pub app_version: *const c_char,
    /// IANA zone of the store; only read for [`SHOPYOO_KIND_PERIOD`].
    pub zone_id: *const c_char,
    /// Clock of the meta line, UTC epoch millis.
    pub now_millis: i64,
    /// Snapshot filter; `0` means every device's rows.
    pub since_millis: i64,
    /// First day of [`SHOPYOO_PRESET_RANGE`], in epoch days.
    pub start_epoch_day: i64,
    /// Last day of [`SHOPYOO_PRESET_RANGE`], in epoch days.
    pub end_epoch_day: i64,
    /// One of `SHOPYOO_KIND_*`.
    pub kind: i32,
    /// One of `SHOPYOO_PRESET_*`; only read for a period export.
    pub preset: i32,
    /// One of `SHOPYOO_FORMAT_*`; a snapshot is always JSONL.
    pub format: i32,
    /// Whether `start_epoch_day` is meaningful.
    pub has_start: i32,
    /// Whether `end_epoch_day` is meaningful.
    pub has_end: i32,
    /// Include the store logo PNG.
    pub include_logo: i32,
    /// Include the device tuning row.
    pub include_device_settings: i32,
    /// Include camera profiles and table-map revisions.
    pub include_camera_config: i32,
}

/// Counts of one export. Mirrors `ShopYooExportResult` in the C header.
#[repr(C)]
#[derive(Debug, Clone, Copy)]
pub struct ShopYooExportResult {
    /// One of `SHOPYOO_*`; every other field is zero unless this is OK.
    pub code: i32,
    /// Lines written, including `meta` and `footer`.
    pub lines: u32,
    /// Orders carried by the file.
    pub orders: u32,
    /// Bytes written, including the footer.
    pub bytes: u64,
    /// Lowercase SHA-256 of the payload; empty for CSV.
    pub sha256: [c_char; 65],
}

impl Default for ShopYooExportResult {
    fn default() -> Self {
        Self {
            code: SHOPYOO_OK,
            lines: 0,
            orders: 0,
            bytes: 0,
            sha256: [0; 65],
        }
    }
}

pub(crate) fn read_path(value: *const c_char) -> Option<String> {
    if value.is_null() {
        return None;
    }
    // SAFETY: the caller promises a NUL-terminated string that outlives the
    // call; `cstr` in Kotlin/Native produces exactly that.
    let text = unsafe { CStr::from_ptr(value) }.to_str().ok()?;
    Some(text.to_string())
}

pub(crate) fn status_of(error: &TransferError) -> c_int {
    match error {
        TransferError::DatabaseUnavailable => SHOPYOO_DB_UNAVAILABLE,
        TransferError::DatabaseBusy => SHOPYOO_DB_BUSY,
        TransferError::UnsupportedSchema { .. } => SHOPYOO_SCHEMA_UNSUPPORTED,
        TransferError::MalformedRow { .. } => SHOPYOO_MALFORMED_ROW,
        TransferError::OutputUnavailable => SHOPYOO_OUTPUT_UNAVAILABLE,
        TransferError::RangeTooLong { .. } => SHOPYOO_RANGE_TOO_LONG,
        TransferError::PageLimitReached { .. } => SHOPYOO_INVALID_RANGE,
        TransferError::FileUnreadable => SHOPYOO_FILE_UNREADABLE,
        TransferError::FormatUnsupported => SHOPYOO_FORMAT_UNSUPPORTED,
        TransferError::VersionNewer { .. } => SHOPYOO_VERSION_NEWER,
        TransferError::ChecksumMismatch => SHOPYOO_CHECKSUM_MISMATCH,
        TransferError::Incomplete => SHOPYOO_INCOMPLETE,
        TransferError::InvalidRows { .. } => SHOPYOO_INVALID_ROWS,
        TransferError::InvalidState { .. } => SHOPYOO_INVALID_STATE,
        TransferError::Cancelled | TransferError::Internal => SHOPYOO_INTERNAL,
    }
}

fn period_preset(value: i32) -> ReportPreset {
    match value {
        SHOPYOO_PRESET_TODAY => ReportPreset::Today,
        SHOPYOO_PRESET_WEEK => ReportPreset::Week,
        SHOPYOO_PRESET_MONTH => ReportPreset::Month,
        SHOPYOO_PRESET_RANGE => ReportPreset::Range,
        _ => ReportPreset::All,
    }
}

fn export(request: &ShopYooExportRequest) -> Result<engine::ExportSummary, TransferError> {
    // A missing database and an unusable output are different failures; the
    // Kotlin side shows a different sentence for each.
    let Some(db_path) = read_path(request.db_path) else {
        return Err(TransferError::DatabaseUnavailable);
    };
    let Some(out_path) = read_path(request.out_path) else {
        return Err(TransferError::OutputUnavailable);
    };
    let device_id = read_path(request.device_id).unwrap_or_default();
    let app_version = read_path(request.app_version).unwrap_or_default();
    let file = std::fs::File::create(&out_path).map_err(|_| TransferError::OutputUnavailable)?;
    let mut writer = std::io::BufWriter::new(file);
    let summary = if request.kind == SHOPYOO_KIND_PERIOD {
        let period = ReportPeriod {
            preset: period_preset(request.preset),
            start_epoch_day: (request.has_start != 0).then_some(request.start_epoch_day),
            end_epoch_day: (request.has_end != 0).then_some(request.end_epoch_day),
            zone_id: read_path(request.zone_id).unwrap_or_default(),
            now_millis: request.now_millis,
        };
        engine::export_data(
            &engine::ExportOptions {
                db_path,
                period,
                hidden_product_ids: Vec::new(),
                // A snapshot is the backup: only JSONL can be imported back,
                // so the format field is ignored there on purpose.
                jsonl: request.format != SHOPYOO_FORMAT_CSV,
                include_logo: request.include_logo != 0,
                include_device_settings: request.include_device_settings != 0,
                include_camera_config: request.include_camera_config != 0,
                app_version,
                now_millis: request.now_millis,
                device_id,
            },
            &mut writer,
            &CancelToken::new(),
        )?
    } else {
        engine::export_changes(
            &engine::ChangeExportOptions {
                db_path,
                device_id,
                since_millis: request.since_millis.max(0),
                app_version,
                now_millis: request.now_millis,
                include_logo: request.include_logo != 0,
                include_camera_config: request.include_camera_config != 0,
            },
            &mut writer,
            &CancelToken::new(),
        )?
    };
    std::io::Write::flush(&mut writer).map_err(|_| TransferError::OutputUnavailable)?;
    Ok(summary)
}

/// Counts of a would-be period export. Mirrors `ShopYooPreviewResult` in the
/// C header.
#[repr(C)]
#[derive(Debug, Clone, Copy, Default)]
pub struct ShopYooPreviewResult {
    /// One of `SHOPYOO_*`; every other field is zero unless this is OK.
    pub code: i32,
    /// Orders inside the requested period.
    pub orders: u32,
    /// Order lines inside the requested period.
    pub items: u32,
    /// Distinct catalog products sold in the period.
    pub products: u32,
    /// Supplier purchases in the backup.
    pub purchases: u32,
    /// Rough JSONL size, for the "perkiraan" line.
    pub estimated_bytes: u64,
}

/// Counts what a period export would carry, without writing anything.
///
/// Only `SHOPYOO_KIND_PERIOD` is meaningful here: a snapshot has no period to
/// preview, so it reports [`SHOPYOO_OK`] with zero counts instead of reading
/// the whole database for a number that will not be shown.
///
/// # Safety
///
/// `request` must be null or point to a readable [`ShopYooExportRequest`]
/// whose non-null strings are NUL-terminated UTF-8; `out` must be null or
/// writable for one [`ShopYooPreviewResult`].
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_export_preview(
    request: *const ShopYooExportRequest,
    out: *mut ShopYooPreviewResult,
) -> c_int {
    let code = catch_unwind(AssertUnwindSafe(|| {
        if request.is_null() {
            return SHOPYOO_INTERNAL;
        }
        // SAFETY: the caller promises a readable request.
        let request = unsafe { &*request };
        let Some(db_path) = read_path(request.db_path) else {
            return SHOPYOO_DB_UNAVAILABLE;
        };
        let preview = if request.kind == SHOPYOO_KIND_PERIOD {
            let period = ReportPeriod {
                preset: period_preset(request.preset),
                start_epoch_day: (request.has_start != 0).then_some(request.start_epoch_day),
                end_epoch_day: (request.has_end != 0).then_some(request.end_epoch_day),
                zone_id: read_path(request.zone_id).unwrap_or_default(),
                now_millis: request.now_millis,
            };
            let options = engine::ExportOptions {
                db_path,
                period,
                hidden_product_ids: Vec::new(),
                jsonl: request.format != SHOPYOO_FORMAT_CSV,
                include_logo: request.include_logo != 0,
                include_device_settings: request.include_device_settings != 0,
                include_camera_config: request.include_camera_config != 0,
                app_version: read_path(request.app_version).unwrap_or_default(),
                now_millis: request.now_millis,
                device_id: read_path(request.device_id).unwrap_or_default(),
            };
            match engine::preview_export(&options) {
                Ok(preview) => preview,
                // `preview_export` returns the transfer error; the shared
                // status table already knows every variant.
                Err(error) => return status_of(&TransferError::from(error)),
            }
        } else {
            engine::ExportPreview::default()
        };
        if !out.is_null() {
            // SAFETY: the caller guarantees `out` is writable.
            unsafe {
                *out = ShopYooPreviewResult {
                    code: SHOPYOO_OK,
                    orders: preview.orders,
                    items: preview.items,
                    products: preview.products,
                    purchases: preview.purchases,
                    estimated_bytes: preview.estimated_bytes,
                };
            }
        }
        SHOPYOO_OK
    }))
    .unwrap_or(SHOPYOO_INTERNAL);
    if !out.is_null() {
        // SAFETY: the caller guarantees `out` is writable.
        unsafe {
            if code == SHOPYOO_OK {
                (*out).code = code;
            } else {
                // A failed preview must not leave the previous counts behind:
                // a caller that only reads the fields would show stale numbers
                // for a period the engine refused.
                *out = ShopYooPreviewResult {
                    code,
                    ..ShopYooPreviewResult::default()
                };
            }
        }
    }
    code
}

/// Writes the requested export and fills `out`.
///
/// Returns the same code stored in `out.code`, so a caller that only checks
/// the return value cannot miss a failure. A panic becomes
/// [`SHOPYOO_INTERNAL`] instead of unwinding into Kotlin/Native.
///
/// # Safety
///
/// `request` must be null or point to a readable [`ShopYooExportRequest`]
/// whose non-null strings are NUL-terminated UTF-8. `out` must be null or
/// point to writable memory for one [`ShopYooExportResult`].
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_export(
    request: *const ShopYooExportRequest,
    out: *mut ShopYooExportResult,
) -> c_int {
    let code = catch_unwind(AssertUnwindSafe(|| {
        if request.is_null() {
            return SHOPYOO_INTERNAL;
        }
        // SAFETY: the caller promises a readable request.
        let request = unsafe { &*request };
        match export(request) {
            Ok(summary) => {
                if !out.is_null() {
                    let mut result = ShopYooExportResult {
                        code: SHOPYOO_OK,
                        lines: summary.lines,
                        orders: summary.orders,
                        bytes: summary.bytes,
                        ..ShopYooExportResult::default()
                    };
                    for (slot, byte) in result.sha256.iter_mut().zip(summary.sha256.bytes()) {
                        *slot = byte as c_char;
                    }
                    // SAFETY: the caller guarantees `out` is writable.
                    unsafe { *out = result };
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
