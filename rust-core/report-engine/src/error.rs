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
    /// The window is longer than the report may scan in one call.
    ///
    /// The app caps the picker at the same length, so this only fires for a
    /// caller that built bounds by hand.
    #[error("report range covers {days} days, more than the {max_days} allowed")]
    RangeTooLong {
        /// Length of the rejected window, in days.
        days: i64,
        /// Longest window this build accepts.
        max_days: i64,
    },
    /// The reader was stopped by its cancel token between two pages.
    #[error("report read was cancelled")]
    Cancelled,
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
    /// The page cursor stopped advancing, so the reader stopped on purpose.
    ///
    /// Not "malformed": the rows are fine, the walk is not. Kept apart so the
    /// UI never tells a cashier their data is corrupt when it is not.
    #[error("report reader stopped after {pages} pages")]
    PageLimitReached {
        /// Page budget the reader was given.
        pages: u32,
    },
}

impl ReportError {
    /// Message that is safe to show in the app.
    pub fn user_message(&self) -> &'static str {
        match self {
            Self::InvalidZone { .. } => "Zona waktu tidak dikenal",
            Self::InvalidRange { .. } => "Rentang tanggal tidak valid",
            Self::RangeTooLong { .. } => "Rentang terlalu panjang, perkecil rentangnya",
            Self::Cancelled => "Perhitungan laporan dibatalkan",
            Self::Overflow => "Angka laporan terlalu besar",
            Self::DatabaseUnavailable => "Data pesanan tidak bisa dibaca",
            Self::UnsupportedSchema { .. } => "Perbarui aplikasi",
            Self::DatabaseBusy => "Data sedang dipakai, coba lagi",
            Self::MalformedRow { .. } => "Data pesanan rusak",
            Self::PageLimitReached { .. } => "Terlalu banyak pesanan, perkecil rentangnya",
        }
    }
}
