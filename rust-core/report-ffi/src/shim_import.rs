//! Plain C ABI for the Kotlin/Native LAN receiver.
//!
//! The sender had to get bytes *out* of Rust; the receiver has to get decided
//! rows *in*. Both directions cross the same boundary: fixed-layout structs
//! and UTF-8 strings that cinterop can check, never a `RustBuffer` only the
//! generated UniFFI bindings can decode.
//!
//! Rows travel as JSON. The alternative — one C struct per Room table — would
//! duplicate twelve record layouts in the header and drift the moment a column
//! is added. JSON keeps the contract in one place (`report-ffi`'s records) and
//! the Kotlin side decodes it with explicit DTOs, so a missing field fails the
//! test instead of reading the next field's bytes.
//!
//! Sessions live in a registry keyed by a positive `i64`. Kotlin/Native would
//! otherwise have to hold an opaque pointer and free it by hand; a handle that
//! is simply unknown after `close` cannot be used twice by accident.

use std::collections::HashMap;
use std::ffi::{c_char, CStr};
use std::os::raw::c_int;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::atomic::{AtomicI64, Ordering};
use std::sync::{Mutex, MutexGuard, OnceLock};

use report_engine::transfer as engine;

pub use crate::shim::SHOPYOO_UNKNOWN_HANDLE;
use crate::shim::{read_path, status_of, SHOPYOO_INTERNAL, SHOPYOO_OK};
use crate::transfer::{TransferBatch, TransferError, TransferPreview, TransferSummary};

/// Policy values, matching `ConflictPolicy` in `shopyoo_import.h`.
pub const SHOPYOO_POLICY_SKIP_EXISTING: i32 = 0;
/// Replace only when the file row is newer.
pub const SHOPYOO_POLICY_UPDATE_IF_NEWER: i32 = 1;
/// Replace every existing row; the caller must confirm first.
pub const SHOPYOO_POLICY_REPLACE_ALL: i32 = 2;

/// Hands the JSON to the caller, who frees it with [`shop_yoo_import_free`].
///
/// The value travels as a plain `char *` rather than a struct: cinterop maps a
/// `struct *` out-parameter to `CValuesRef`, which then collides with the
/// struct's own member names on the Kotlin side, and the length is redundant
/// because JSON never contains a NUL byte (serde escapes control characters).
fn write_json<T: serde::Serialize>(value: &T, out: *mut *mut c_char) -> c_int {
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

type SharedSession = std::sync::Arc<Mutex<engine::ImportSession>>;

fn sessions() -> &'static Mutex<HashMap<i64, SharedSession>> {
    static SESSIONS: OnceLock<Mutex<HashMap<i64, SharedSession>>> = OnceLock::new();
    SESSIONS.get_or_init(|| Mutex::new(HashMap::new()))
}

fn registry() -> MutexGuard<'static, HashMap<i64, SharedSession>> {
    // A panic while the map was borrowed would leave a poisoned lock, but the
    // map itself is still consistent: the entry either moved or it did not.
    sessions()
        .lock()
        .unwrap_or_else(|poison| poison.into_inner())
}

fn next_handle() -> i64 {
    static NEXT: AtomicI64 = AtomicI64::new(1);
    NEXT.fetch_add(1, Ordering::Relaxed)
}

fn session_for(handle: i64) -> Option<SharedSession> {
    registry().get(&handle).cloned()
}

fn policy_from(value: i32) -> engine::ConflictPolicy {
    match value {
        SHOPYOO_POLICY_SKIP_EXISTING => engine::ConflictPolicy::SkipExisting,
        SHOPYOO_POLICY_REPLACE_ALL => engine::ConflictPolicy::ReplaceAll,
        _ => engine::ConflictPolicy::UpdateIfNewer,
    }
}

/// Opens a backup file and keeps the parsed session under a fresh handle.
///
/// Returns [`SHOPYOO_OK`] and fills `handle_out`, or a status code. Nothing is
/// written to the database; the file is only scanned and its footer checked.
///
/// # Safety
///
/// `path` must be null or NUL-terminated UTF-8. `handle_out` must be null or
/// writable for one `int64_t`.
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_import_open(path: *const c_char, handle_out: *mut i64) -> c_int {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(path) = read_path(path) else {
            return crate::shim::SHOPYOO_FILE_UNREADABLE;
        };
        let session = match engine::ImportSession::open_file(std::path::Path::new(&path)) {
            Ok(session) => session,
            Err(error) => return status_of(&TransferError::from(error)),
        };
        let handle = next_handle();
        registry().insert(handle, std::sync::Arc::new(Mutex::new(session)));
        if !handle_out.is_null() {
            // SAFETY: the caller guarantees `handle_out` is writable.
            unsafe { *handle_out = handle };
        }
        SHOPYOO_OK
    }))
    .unwrap_or(SHOPYOO_INTERNAL)
}

/// Validates every line against the database and returns the preview as JSON.
///
/// # Safety
///
/// `db_path` must be null or NUL-terminated UTF-8; `out` must be null or
/// writable for one `char *`.
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_import_preview(
    handle: i64,
    db_path: *const c_char,
    policy: i32,
    out: *mut *mut c_char,
) -> c_int {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(session) = session_for(handle) else {
            return SHOPYOO_UNKNOWN_HANDLE;
        };
        let Some(db_path) = read_path(db_path) else {
            return crate::shim::SHOPYOO_DB_UNAVAILABLE;
        };
        let mut session = session.lock().unwrap_or_else(|poison| poison.into_inner());
        match session.preview(&db_path, policy_from(policy)) {
            Ok(preview) => write_json(&TransferPreview::from(preview), out),
            Err(error) => status_of(&TransferError::from(error)),
        }
    }))
    .unwrap_or(SHOPYOO_INTERNAL)
}

/// Hands out the next batch as JSON.
///
/// `has_batch` is `0` when the file is finished, which is not an error. A
/// batch must be written and then acknowledged before the next one is asked
/// for, exactly like the UniFFI session.
///
/// # Safety
///
/// `has_batch` must be null or writable for one `int32_t`; `out` must be null
/// or writable for one `char *`.
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_import_next_batch(
    handle: i64,
    max_rows: u32,
    has_batch: *mut i32,
    out: *mut *mut c_char,
) -> c_int {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(session) = session_for(handle) else {
            return SHOPYOO_UNKNOWN_HANDLE;
        };
        if !has_batch.is_null() {
            // SAFETY: the caller guarantees `has_batch` is writable.
            unsafe { *has_batch = 0 };
        }
        let mut session = session.lock().unwrap_or_else(|poison| poison.into_inner());
        match session.next_batch(max_rows) {
            Ok(Some(batch)) => {
                if !has_batch.is_null() {
                    // SAFETY: the caller guarantees `has_batch` is writable.
                    unsafe { *has_batch = 1 };
                }
                write_json(&TransferBatch::from(batch), out)
            }
            Ok(None) => SHOPYOO_OK,
            Err(error) => status_of(&TransferError::from(error)),
        }
    }))
    .unwrap_or(SHOPYOO_INTERNAL)
}

/// Confirms that the caller committed the last batch of `rows`.
///
/// # Safety
///
/// Always safe: the handle is looked up, never dereferenced.
#[no_mangle]
pub extern "C" fn shop_yoo_import_acknowledge(handle: i64, rows: u32) -> c_int {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(session) = session_for(handle) else {
            return SHOPYOO_UNKNOWN_HANDLE;
        };
        let mut session = session.lock().unwrap_or_else(|poison| poison.into_inner());
        match session.acknowledge(rows) {
            Ok(()) => SHOPYOO_OK,
            Err(error) => status_of(&TransferError::from(error)),
        }
    }))
    .unwrap_or(SHOPYOO_INTERNAL)
}

/// Tally of the batches acknowledged so far, as JSON.
///
/// # Safety
///
/// `out` must be null or writable for one `char *`.
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_import_summary(handle: i64, out: *mut *mut c_char) -> c_int {
    catch_unwind(AssertUnwindSafe(|| {
        let Some(session) = session_for(handle) else {
            return SHOPYOO_UNKNOWN_HANDLE;
        };
        let session = session.lock().unwrap_or_else(|poison| poison.into_inner());
        write_json(&TransferSummary::from(session.summary()), out)
    }))
    .unwrap_or(SHOPYOO_INTERNAL)
}

/// Releases the session. A second close, or an unknown handle, is reported
/// instead of crashing; the caller uses it to catch a double free.
///
/// # Safety
///
/// Always safe: the handle is looked up, never dereferenced.
#[no_mangle]
pub extern "C" fn shop_yoo_import_close(handle: i64) -> c_int {
    catch_unwind(AssertUnwindSafe(|| match registry().remove(&handle) {
        Some(_) => SHOPYOO_OK,
        None => SHOPYOO_UNKNOWN_HANDLE,
    }))
    .unwrap_or(SHOPYOO_INTERNAL)
}

/// Frees a JSON string returned by this module.
///
/// Passing an already freed pointer, or one this module never returned, is
/// undefined behaviour; Kotlin frees each string exactly once in a `finally`.
///
/// # Safety
///
/// `json` must be null or was returned by this module and not freed yet.
#[no_mangle]
pub unsafe extern "C" fn shop_yoo_import_free(json: *mut c_char) {
    if json.is_null() {
        return;
    }
    let raw = json as *mut u8;
    let len = unsafe { CStr::from_ptr(json) }.to_bytes().len();
    // SAFETY: `write_json` leaked exactly the text plus its terminator.
    drop(unsafe { Vec::from_raw_parts(raw, len + 1, len + 1) });
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn an_unknown_handle_is_reported_not_dereferenced() {
        assert_eq!(shop_yoo_import_close(9_999_999), SHOPYOO_UNKNOWN_HANDLE);
        assert_eq!(
            shop_yoo_import_acknowledge(9_999_999, 1),
            SHOPYOO_UNKNOWN_HANDLE
        );
    }

    #[test]
    fn a_missing_path_is_file_unreadable() {
        let mut handle = 0i64;
        let code = unsafe { shop_yoo_import_open(std::ptr::null(), &mut handle) };
        assert_eq!(code, crate::shim::SHOPYOO_FILE_UNREADABLE);
    }
}
