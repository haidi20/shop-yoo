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
    /// The database file does not exist or cannot be opened read-only.
    #[error("report database is not readable")]
    DatabaseUnavailable,
    /// The database schema was written by a newer app than this build knows.
    #[error("report database schema {found} is not supported (expected {min}..={max})")]
    UnsupportedSchema {
        /// `PRAGMA user_version` read from the file.
        found: i32,
        /// Oldest schema this build reads.
        min: i32,
        /// Newest schema this build reads.
        max: i32,
    },
    /// Another connection kept the write lock past the busy timeout.
    #[error("report database is busy")]
    DatabaseBusy,
    /// A stored value could not be read as the expected type.
    #[error("report database row is malformed: {reason}")]
    MalformedRow {
        /// Short explanation, e.g. `qty is negative`.
        reason: String,
    },
}

impl ReportError {
    /// Message that is safe to show in the app.
    pub fn user_message(&self) -> &'static str {
        match self {
            Self::InvalidZone { .. } => "Zona waktu tidak dikenal",
            Self::InvalidRange { .. } => "Rentang tanggal tidak valid",
            Self::Overflow => "Angka laporan terlalu besar",
            Self::DatabaseUnavailable => "Data pesanan tidak bisa dibaca",
            Self::UnsupportedSchema { .. } => "Perbarui aplikasi",
            Self::DatabaseBusy => "Data sedang dipakai, coba lagi",
            Self::MalformedRow { .. } => "Data pesanan rusak",
        }
    }
}
