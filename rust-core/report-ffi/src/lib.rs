//! Slim UniFFI facade for the iOS order and report MVP.
//!
//! This crate deliberately depends only on `report-engine`, so iOS does not
//! pull in the Android CCTV, ONNX, or RTSP stack.

uniffi::setup_scaffolding!();

/// Failure returned when the report-engine bridge cannot complete a call.
#[derive(Debug, Clone, PartialEq, Eq, thiserror::Error, uniffi::Error)]
pub enum ReportFfiError {
    /// The supplied IANA time zone is not recognized.
    #[error("invalid time zone: {zone}")]
    InvalidZone {
        /// Zone identifier that was rejected.
        zone: String,
    },
}

/// Minimal round-trip used by the iOS Phase 0 spike.
#[uniffi::export]
pub fn report_ffi_probe(zone_id: String) -> Result<String, ReportFfiError> {
    let zone = report_engine::parse_zone(&zone_id).map_err(|_| ReportFfiError::InvalidZone {
        zone: zone_id.clone(),
    })?;
    Ok(format!("Rust report-engine OK: {}", zone.name()))
}

#[cfg(test)]
mod tests {
    use super::{report_ffi_probe, ReportFfiError};

    #[test]
    fn probe_accepts_known_zone() {
        assert_eq!(
            report_ffi_probe("Asia/Makassar".to_string()),
            Ok("Rust report-engine OK: Asia/Makassar".to_string())
        );
    }

    #[test]
    fn probe_rejects_unknown_zone() {
        assert_eq!(
            report_ffi_probe("Mars/Olympus".to_string()),
            Err(ReportFfiError::InvalidZone {
                zone: "Mars/Olympus".to_string(),
            })
        );
    }
}
