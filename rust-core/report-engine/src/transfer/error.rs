//! Failure returned by the import/export feature.

use thiserror::Error;

use super::model::TransferLineError;

/// Why a transfer could not run.
#[derive(Debug, Clone, PartialEq, Eq, Error)]
pub enum TransferError {
    /// The file could not be read.
    #[error("transfer file is not readable")]
    FileUnreadable,
    /// The first line is not a `shop-yoo-data` meta line.
    #[error("transfer file is not a shop-yoo backup")]
    FormatUnsupported,
    /// The file was written by a newer format version.
    #[error("transfer format {found} is newer than {max}")]
    VersionNewer {
        /// Version found in the file.
        found: u32,
        /// Newest version this build reads.
        max: u32,
    },
    /// The footer checksum does not match the payload.
    #[error("transfer checksum does not match")]
    ChecksumMismatch,
    /// The file is missing its footer or is cut short.
    #[error("transfer file is incomplete")]
    Incomplete,
    /// Lines were rejected and nothing was written.
    #[error("transfer file has invalid rows")]
    InvalidRows {
        /// First rejected lines.
        errors: Vec<TransferLineError>,
        /// Total rejected lines.
        total: u32,
    },
    /// The database could not be read.
    #[error("transfer database is not readable")]
    DatabaseUnavailable,
    /// Another connection held the lock past the busy timeout.
    #[error("transfer database is busy")]
    DatabaseBusy,
    /// The database schema is outside the supported range.
    #[error("transfer database schema {found} is not supported")]
    UnsupportedSchema {
        /// `PRAGMA user_version` of the file.
        found: i32,
    },
    /// A database row could not be read as its expected type.
    #[error("transfer database row is malformed: {reason}")]
    MalformedRow {
        /// Short reason.
        reason: String,
    },
    /// The caller used the session out of order.
    #[error("transfer session is not in the right state: {reason}")]
    InvalidState {
        /// Short reason.
        reason: String,
    },
    /// A write target could not be opened.
    #[error("transfer output is not writable")]
    OutputUnavailable,
    /// The requested window is longer than one transfer may carry.
    #[error("transfer range covers {days} days, more than the {max_days} allowed")]
    RangeTooLong {
        /// Length of the rejected window, in days.
        days: i64,
        /// Longest window this build accepts.
        max_days: i64,
    },
    /// The reader hit its page budget before the window ended.
    #[error("transfer reader stopped after {pages} pages")]
    PageLimitReached {
        /// Page budget the reader was given.
        pages: u32,
    },
    /// The read was stopped by its cancel token.
    #[error("transfer read was cancelled")]
    Cancelled,
}

impl TransferError {
    /// Message that is safe to show in the app.
    pub fn user_message(&self) -> &'static str {
        match self {
            Self::FileUnreadable => "File tidak bisa dibaca",
            Self::FormatUnsupported => "Bukan file cadangan aplikasi ini",
            Self::VersionNewer { .. } => "File dari versi aplikasi lebih baru, perbarui aplikasi",
            Self::ChecksumMismatch => "File rusak atau tidak lengkap",
            Self::Incomplete => "File cadangan tidak lengkap",
            Self::InvalidRows { .. } => "Ada baris yang tidak valid",
            Self::DatabaseUnavailable => "Data warung tidak bisa dibaca",
            Self::DatabaseBusy => "Data sedang dipakai, coba lagi",
            Self::UnsupportedSchema { .. } => "Perbarui aplikasi",
            Self::MalformedRow { .. } => "Data warung rusak",
            Self::InvalidState { .. } => "Urutan proses import salah",
            Self::OutputUnavailable => "Lokasi simpan tidak bisa dibuka",
            Self::RangeTooLong { .. } => "Rentang terlalu panjang, perkecil rentangnya",
            Self::PageLimitReached { .. } => "Terlalu banyak pesanan, perkecil rentangnya",
            Self::Cancelled => "Proses dibatalkan",
        }
    }
}

impl From<crate::error::ReportError> for TransferError {
    fn from(error: crate::error::ReportError) -> Self {
        match error {
            crate::error::ReportError::DatabaseUnavailable => Self::DatabaseUnavailable,
            crate::error::ReportError::DatabaseBusy => Self::DatabaseBusy,
            crate::error::ReportError::UnsupportedSchema { found, .. } => {
                Self::UnsupportedSchema { found }
            }
            crate::error::ReportError::MalformedRow { reason } => Self::MalformedRow { reason },
            crate::error::ReportError::RangeTooLong { days, max_days } => {
                Self::RangeTooLong { days, max_days }
            }
            crate::error::ReportError::PageLimitReached { pages } => {
                Self::PageLimitReached { pages }
            }
            crate::error::ReportError::Cancelled => Self::Cancelled,
            crate::error::ReportError::InvalidZone { .. }
            | crate::error::ReportError::InvalidRange { .. }
            | crate::error::ReportError::Overflow => Self::MalformedRow {
                reason: error.to_string(),
            },
        }
    }
}
