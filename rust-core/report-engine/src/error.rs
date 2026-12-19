//! Failure returned to the caller.
//!
//! Messages are short and safe to show: they name the zone or the range
//! problem, never a file path or an endpoint.

use thiserror::Error;

/// Why a report could not be computed.
#[derive(Debug, Clone, PartialEq, Eq, Error)]
pub enum ReportError {
    /// `zone_id` is not a known IANA time zone.
    #[error("unknown time zone: {zone}")]
    InvalidZone {
        /// The zone string that was rejected.
        zone: String,
    },
    /// The picked range is missing, reversed, or out of the calendar.
    #[error("invalid date range: {reason}")]
    InvalidRange {
        /// Short explanation, e.g. `start is after end`.
        reason: String,
    },
    /// A sum no longer fits in `i64`/`u64`.
    #[error("report total overflowed")]
    Overflow,
}

impl ReportError {
    /// Message that is safe to show in the app.
    pub fn user_message(&self) -> &'static str {
        match self {
            Self::InvalidZone { .. } => "Zona waktu tidak dikenal",
            Self::InvalidRange { .. } => "Rentang tanggal tidak valid",
            Self::Overflow => "Angka laporan terlalu besar",
        }
    }
}
