//! Host-only entry point for generating iOS Swift bindings.
//!
//! ```text
//! cargo run -p report-ffi --features cli --bin uniffi-bindgen -- \
//!   generate --library target/aarch64-apple-ios-sim/release/libreport_ffi.a \
//!   --language swift --out-dir ../iosApp/Generated/ReportFFI
//! ```

fn main() {
    uniffi::uniffi_bindgen_main();
}
