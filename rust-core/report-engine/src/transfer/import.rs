//! Import of a backup or a sales CSV: parse, validate, preview, and batch.
//!
//! Rust alone decides what happens to each row; the caller only writes the
//! batches it receives and acknowledges them. The database is opened
//! read-only, exactly like the report reader, so this module can never write
//! or migrate it. Memory stays bounded: the file bytes (or the cache path they
//! were spooled to) plus one action byte per line, and one batch of parsed rows
//! at a time.
//!
//! Two input formats share the same session, chosen by the content of the
//! first line, never by the file extension: a JSONL backup starts with `{`
//! and is verified with its meta line and footer checksum; anything else is
//! read as the warung sales CSV, whose rows become ordinary orders and
//! catalog products before the preview.

use std::cmp::Ordering;
use std::collections::{HashMap, HashSet};
use std::io::Read;
use std::path::Path;

use chrono::{Datelike, NaiveDate, NaiveTime, TimeZone, Utc};
use chrono_tz::Tz;
use rusqlite::Connection;

use crate::db::open_read_only;

use super::base64::decode as decode_base64;
use super::csv::{self, CsvSale};
use super::error::TransferError;
use super::json::{self, JsonValue};
use super::model::{
    ConflictPolicy, ConflictWinner, TransferAction, TransferBatch, TransferCameraProfile,
    TransferCatalogMeta, TransferCatalogProduct, TransferConflict, TransferCounts,
    TransferDeviceSettings, TransferEntry, TransferLineError, TransferOrder, TransferOrderItem,
    TransferPaymentMethod, TransferPaymentMethodMeta, TransferPreview, TransferPurchase,
    TransferPurchaseItem, TransferRow, TransferScope, TransferStoreSettings, TransferSummary,
    TransferTableRevision, TransferTombstone,
};
use super::{FORMAT_NAME, FORMAT_VERSION};

/// Month prefixes of a printed `date_text`, Indonesian and English.
const MONTH_NAMES: [&str; 12] = [
    "jan", "feb", "mar", "apr", "mei", "jun", "jul", "agu", "sep", "okt", "nov", "des",
];
const MONTH_NAMES_EN: [&str; 12] = [
    "jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec",
];

/// Errors listed in a preview; the rest is only counted.
pub const MAX_REPORTED_ERRORS: u32 = 100;
/// Largest file accepted, matching the plan (2 GB).
pub const MAX_IMPORT_BYTES: u64 = 2 * 1024 * 1024 * 1024;
/// Largest sales CSV accepted: the file is parsed in memory, unlike a JSONL
/// backup that is read line by line. A hand-written spreadsheet stays far
/// below this.
pub const MAX_CSV_BYTES: u64 = 32 * 1024 * 1024;
/// Largest number of lines accepted.
pub const MAX_IMPORT_LINES: usize = 10_000_000;
/// Largest logo accepted from a file.
const MAX_LOGO_BYTES: usize = 4 * 1024 * 1024;
/// Longest product or item name.
const MAX_NAME_CHARS: usize = 200;
/// Longest store name.
const MAX_STORE_NAME_CHARS: usize = 100;
/// Longest phone.
const MAX_PHONE_CHARS: usize = 32;
/// Longest payment method name.
const MAX_PAYMENT_NAME_CHARS: usize = 64;
/// Longest supplier name snapshot.
const MAX_SUPPLIER_CHARS: usize = 200;
/// Longest purchase note.
const MAX_PURCHASE_NOTE_CHARS: usize = 200;
/// Largest accepted quantity; the order screen keeps `qty` in `0..=MAX_QTY`.
const MAX_QTY: i64 = 999;
/// Largest accepted purchase quantity in thousandths (999.999).
const MAX_QTY_MILLI: i64 = 999_999_000;
/// Canonical purchase units, mirrored from `PurchaseInput.kt`.
const PURCHASE_UNITS: [&str; 8] = [
    "pcs", "kg", "gram", "liter", "dus", "bungkus", "pack", "ikat",
];
/// Oldest `created_at` accepted from a file: 2000-01-01T00:00:00Z.
///
/// Zero, negative, and second-based stamps (about `1.7e9`) all fall below it.
/// An order carrying one would sit outside every report period while still
/// occupying a row, which is exactly the "imported but invisible" bug.
const MIN_ORDER_MILLIS: i64 = 946_684_800_000;
/// Newest `created_at` accepted from a file: 2100-01-01T00:00:00Z.
const MAX_ORDER_MILLIS: i64 = 4_102_444_800_000;
/// Badge colors of a product created from the CSV: the peachy default pair
/// used by the seeded catalog.
const DEFAULT_BADGE_COLOR1: i64 = 0xFFD6A874_u32 as i64;
const DEFAULT_BADGE_COLOR2: i64 = 0xFF7D5836_u32 as i64;

/// Action byte of one line: none (meta) or a decided outcome.
const ACTION_NONE: u8 = 0;
const ACTION_INSERT: u8 = 1;
const ACTION_REPLACE: u8 = 2;
const ACTION_ERROR: u8 = 3;
const ACTION_SKIP: u8 = 4;
const ACTION_DELETE: u8 = 5;

/// Header values of the meta line.
#[derive(Debug, Clone, Default)]
struct Meta {
    version: u32,
    db_schema: i32,
    app_version: String,
    exported_at: String,
    device_id: String,
    /// `exported_at` as epoch millis, the last fallback for a missing stamp.
    exported_at_millis: Option<i64>,
    scope: TransferScope,
}

/// One import run. The caller must call [`ImportSession::preview`] first.
pub struct ImportSession {
    /// The file, kept in memory or spooled to a cache file when large.
    ///
    /// Once every line is parsed it is released, so a finished session keeps
    /// only the small counters.
    source: Option<Source>,
    /// Path of the caller's file, kept so a new policy can preview again
    /// after the source was released. `None` for in-memory sessions.
    reopen_path: Option<std::path::PathBuf>,
    /// Byte offset of each line; the last entry is the footer.
    starts: Vec<u32>,
    meta: Meta,
    /// Action per line (index 0 is the meta line, the last is the footer).
    actions: Vec<u8>,
    /// 1-based file line of each entry, for error and progress text.
    lines: Vec<u32>,
    errors: Vec<TransferLineError>,
    total_errors: u32,
    counts: TransferCounts,
    orders: u32,
    items: u32,
    purchases: u32,
    purchase_items: u32,
    catalog: u32,
    payment_methods: u32,
    has_store: bool,
    conflicts: Vec<TransferConflict>,
    policy: Option<ConflictPolicy>,
    cursor: usize,
    /// Actions of the last batch handed out, cleared by `acknowledge`.
    last_batch: Vec<TransferAction>,
    /// Rows parsed at preview time, so `next_batch` never re-reads the file.
    values: Vec<LineValue>,
    /// Item line indexes grouped by their parent purchase uid.
    ///
    /// A purchase and all of its lines must reach the writer in one batch.
    /// Otherwise a crash between batches can leave a replaced purchase with
    /// no items, because the replacement deletes the old lines first.
    items_by_purchase: HashMap<String, Vec<usize>>,
    /// Item indexes already handed out together with their parent purchase.
    grouped_items: HashSet<usize>,
    summary: TransferSummary,
    /// Whether the file is a JSONL backup or the sales CSV.
    format: SourceFormat,
}

/// Input format of one session, decided from the first line.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum SourceFormat {
    /// Canonical backup with meta line and checksummed footer.
    Jsonl,
    /// Warung sales CSV written in a spreadsheet.
    Csv,
}

/// Where the file bytes live.
enum Source {
    /// Small files stay in memory.
    Memory(Vec<u8>),
    /// Files above [`SPOOL_THRESHOLD`] are written once to `path` and read
    /// back per line, so a 2 GB backup never sits in the heap.
    Spooled {
        path: std::path::PathBuf,
        len: u64,
        /// False for the caller's file (the SAF copy in the cache), which is
        /// never deleted here; true for the spool copy this session wrote.
        owned: bool,
    },
}

/// What one payload line turned into during the preview.
#[derive(Clone)]
enum LineValue {
    /// Nothing to write (meta or footer).
    None,
    /// A row already parsed and validated at preview time.
    Row(Box<TransferRow>),
}

impl Source {
    fn len(&self) -> u64 {
        match self {
            Self::Memory(bytes) => bytes.len() as u64,
            Self::Spooled { len, .. } => *len,
        }
    }

    /// Bytes of `[start, end)`, read from disk only when spooled.
    fn range(&self, start: u64, end: u64) -> Result<Vec<u8>, TransferError> {
        let (start, end) = (start as usize, end as usize);
        match self {
            Self::Memory(bytes) => Ok(bytes[start..end].to_vec()),
            Self::Spooled { path, .. } => {
                use std::io::{Seek, SeekFrom};
                let mut file =
                    std::fs::File::open(path).map_err(|_| TransferError::FileUnreadable)?;
                file.seek(SeekFrom::Start(start as u64))
                    .map_err(|_| TransferError::FileUnreadable)?;
                let mut buffer = vec![0u8; end - start];
                file.read_exact(&mut buffer)
                    .map_err(|_| TransferError::FileUnreadable)?;
                Ok(buffer)
            }
        }
    }

    /// One line as text, without its trailing newline; invalid UTF-8 becomes
    /// replacement characters, which the JSON parser then rejects.
    fn text(&self, starts: &[u32], index: usize, len: u64) -> Result<String, TransferError> {
        let start = u64::from(starts[index]);
        let end = starts.get(index + 1).map_or(len, |next| u64::from(*next));
        let line = self.range(start, end)?;
        let line = line.strip_suffix(b"\n").unwrap_or(&line);
        let line = line.strip_suffix(b"\r").unwrap_or(line);
        Ok(String::from_utf8_lossy(line).into_owned())
    }

    /// Whole file as text, only for the CSV format, which is capped at
    /// [`MAX_CSV_BYTES`] and parsed in one pass.
    fn all_text(&self) -> Result<String, TransferError> {
        let bytes = match self {
            Self::Memory(bytes) => bytes.clone(),
            Self::Spooled { path, len, .. } => {
                if *len > MAX_CSV_BYTES {
                    return Err(TransferError::FileUnreadable);
                }
                std::fs::read(path).map_err(|_| TransferError::FileUnreadable)?
            }
        };
        if bytes.len() as u64 > MAX_CSV_BYTES {
            return Err(TransferError::FileUnreadable);
        }
        Ok(String::from_utf8_lossy(&bytes).into_owned())
    }
}

impl Drop for Source {
    fn drop(&mut self) {
        if let Self::Spooled {
            path, owned: true, ..
        } = self
        {
            let _ = std::fs::remove_file(path);
        }
    }
}

/// Files above this size are spooled to the cache directory instead of RAM.
pub const SPOOL_THRESHOLD: usize = 32 * 1024 * 1024;

/// Keeps spool file names unique inside one process.
fn spool_counter() -> u64 {
    use std::sync::atomic::{AtomicU64, Ordering};
    static NEXT: AtomicU64 = AtomicU64::new(0);
    NEXT.fetch_add(1, Ordering::Relaxed)
}

impl ImportSession {
    /// Reads and verifies a file; the database is not touched yet.
    pub fn open(bytes: Vec<u8>) -> Result<Self, TransferError> {
        Self::open_with_spool_dir(bytes, &std::env::temp_dir())
    }

    /// [`Self::open`], spooling large files into `spool_dir` (the app cache).
    pub fn open_with_spool_dir(bytes: Vec<u8>, spool_dir: &Path) -> Result<Self, TransferError> {
        if bytes.len() as u64 > MAX_IMPORT_BYTES {
            return Err(TransferError::FileUnreadable);
        }
        let source = if bytes.len() > SPOOL_THRESHOLD {
            let path = spool_dir.join(format!(
                "import-{}-{}.jsonl",
                std::process::id(),
                self::spool_counter()
            ));
            std::fs::write(&path, &bytes).map_err(|_| TransferError::FileUnreadable)?;
            Source::Spooled {
                path,
                len: bytes.len() as u64,
                owned: true,
            }
        } else {
            Source::Memory(bytes)
        };
        Self::from_source(source)
    }

    /// [`Self::open`] for a file already on disk (the SAF copy in the cache):
    /// nothing is loaded into memory, the file is read line by line. The
    /// caller keeps ownership of the file.
    pub fn open_file(path: &Path) -> Result<Self, TransferError> {
        let len = std::fs::metadata(path)
            .map_err(|_| TransferError::FileUnreadable)?
            .len();
        if len > MAX_IMPORT_BYTES {
            return Err(TransferError::FileUnreadable);
        }
        let mut session = Self::from_source(Source::Spooled {
            path: path.to_path_buf(),
            len,
            // The file belongs to the caller; only spool copies are deleted.
            owned: false,
        })?;
        // Kept after the source is released so another policy can preview.
        session.reopen_path = Some(path.to_path_buf());
        Ok(session)
    }

    /// Format detected from the first line: JSONL backup or sales CSV.
    pub fn is_csv(&self) -> bool {
        self.format == SourceFormat::Csv
    }

    fn from_source(source: Source) -> Result<Self, TransferError> {
        if first_line_is_json(&source)? {
            Self::from_jsonl_source(source)
        } else {
            Self::from_csv_source(source)
        }
    }

    /// Session over a JSONL backup: scan lines, verify footer and checksum.
    fn from_jsonl_source(source: Source) -> Result<Self, TransferError> {
        let len = source.len();
        let mut starts = Vec::new();
        let mut offset = 0u64;
        // Find newlines in fixed chunks instead of one range per line: a
        // spooled file would otherwise be seeked once per line. The buffer
        // grows only as far as the longest line, then is compacted.
        const CHUNK: u64 = 1024 * 1024;
        let mut buffer = source.range(0, len.min(CHUNK))?;
        let mut buffer_start = 0u64;
        let mut scanned = 0usize;
        while offset < len {
            starts.push(u32::try_from(offset).map_err(|_| TransferError::FileUnreadable)?);
            loop {
                if let Some(index) = buffer[scanned..].iter().position(|&byte| byte == b'\n') {
                    scanned += index + 1;
                    offset = buffer_start + scanned as u64;
                    break;
                }
                scanned = buffer.len();
                if buffer_start + buffer.len() as u64 >= len {
                    offset = len;
                    break;
                }
                if scanned >= CHUNK as usize {
                    buffer.drain(..scanned);
                    buffer_start += scanned as u64;
                    scanned = 0;
                }
                let next_start = buffer_start + buffer.len() as u64;
                let chunk = source.range(next_start, len.min(next_start + CHUNK))?;
                buffer.extend_from_slice(&chunk);
            }
        }
        // Drop blank lines at the end so the footer is the last real line.
        while starts.len() > 1 {
            let last = starts.len() - 1;
            if source.text(&starts, last, len)?.trim().is_empty() {
                starts.pop();
            } else {
                break;
            }
        }
        if starts.len() < 2 {
            return Err(TransferError::FormatUnsupported);
        }
        if starts.len() > MAX_IMPORT_LINES {
            return Err(TransferError::FileUnreadable);
        }
        let footer = json::parse(&source.text(&starts, starts.len() - 1, len)?)
            .map_err(|_| TransferError::FormatUnsupported)?;
        if footer.get("type").and_then(JsonValue::as_str) != Some("footer") {
            return Err(TransferError::Incomplete);
        }
        let expected = footer
            .get("sha256")
            .and_then(JsonValue::as_str)
            .ok_or(TransferError::Incomplete)?;
        let declared = footer
            .get("lines")
            .and_then(JsonValue::as_i64)
            .ok_or(TransferError::Incomplete)?;
        let payload_lines = starts.len() - 1;
        if declared < 0 || declared as usize != payload_lines {
            return Err(TransferError::Incomplete);
        }
        let meta_value = json::parse(&source.text(&starts, 0, len)?)
            .map_err(|_| TransferError::FormatUnsupported)?;
        if meta_value.get("type").and_then(JsonValue::as_str) != Some("meta")
            || meta_value.get("format").and_then(JsonValue::as_str) != Some(FORMAT_NAME)
        {
            return Err(TransferError::FormatUnsupported);
        }
        let version = meta_value
            .get("version")
            .and_then(JsonValue::as_i64)
            .and_then(|value| u32::try_from(value).ok())
            .ok_or(TransferError::FormatUnsupported)?;
        if version == 0 || version > FORMAT_VERSION {
            return Err(TransferError::VersionNewer {
                found: version,
                max: FORMAT_VERSION,
            });
        }
        let mut hasher = super::sha256::Sha256::new();
        for index in 0..payload_lines {
            hasher.update(source.text(&starts, index, len)?.as_bytes());
            hasher.update(b"\n");
        }
        if hasher.finish_hex() != expected {
            return Err(TransferError::ChecksumMismatch);
        }
        let mut scope = TransferScope::default();
        if let Some(names) = meta_value.get("scope").and_then(JsonValue::as_array) {
            for name in names.iter().filter_map(JsonValue::as_str) {
                match name {
                    "orders" => scope.orders = true,
                    "purchases" => scope.purchases = true,
                    "catalog" => scope.catalog = true,
                    "payment_methods" => scope.payment_methods = true,
                    "store_settings" => scope.store_settings = true,
                    "logo" => scope.logo = true,
                    "device_settings" => scope.device_settings = true,
                    "camera_profiles" => scope.camera_profiles = true,
                    "table_config" => scope.table_config = true,
                    _ => {}
                }
            }
        }
        let exported_at = meta_value
            .get("exported_at")
            .and_then(JsonValue::as_str)
            .unwrap_or_default()
            .to_string();
        let meta = Meta {
            version,
            db_schema: meta_value
                .get("db_schema")
                .and_then(JsonValue::as_i64)
                .and_then(|value| i32::try_from(value).ok())
                .unwrap_or(0),
            app_version: meta_value
                .get("app_version")
                .and_then(JsonValue::as_str)
                .unwrap_or_default()
                .to_string(),
            exported_at_millis: parse_exported_at(&exported_at),
            exported_at,
            device_id: meta_value
                .get("device_id")
                .and_then(JsonValue::as_str)
                .unwrap_or_default()
                .to_string(),
            scope,
        };
        Ok(Self {
            actions: vec![ACTION_NONE; starts.len()],
            lines: (1..=starts.len() as u32).collect(),
            values: vec![LineValue::None; starts.len()],
            source: Some(source),
            reopen_path: None,
            starts,
            meta,
            errors: Vec::new(),
            total_errors: 0,
            counts: TransferCounts::default(),
            orders: 0,
            items: 0,
            purchases: 0,
            purchase_items: 0,
            catalog: 0,
            payment_methods: 0,
            has_store: false,
            conflicts: Vec::new(),
            policy: None,
            cursor: 1,
            last_batch: Vec::new(),
            items_by_purchase: HashMap::new(),
            grouped_items: HashSet::new(),
            summary: TransferSummary::default(),
            format: SourceFormat::Jsonl,
        })
    }

    /// Session over the sales CSV: the rows are built at preview time, so
    /// only the source is kept here. The file is parsed once here as well so
    /// a file that is not a sales sheet is rejected at open, like a bad backup.
    fn from_csv_source(source: Source) -> Result<Self, TransferError> {
        // The zone only fills `created_at`; any zone can decide whether the
        // file holds sale rows at all.
        let check = csv::parse_sales_csv(&source.all_text()?, Tz::UTC)?;
        if check.sales.is_empty() && check.errors.is_empty() {
            return Err(TransferError::FormatUnsupported);
        }
        Ok(Self {
            actions: vec![ACTION_NONE],
            lines: vec![1],
            values: vec![LineValue::None],
            source: Some(source),
            reopen_path: None,
            starts: vec![0],
            meta: Meta {
                version: 1,
                db_schema: 0,
                app_version: "Catatan penjualan (CSV)".to_string(),
                exported_at: String::new(),
                device_id: String::new(),
                exported_at_millis: None,
                // The CSV only carries orders and, when needed, products.
                scope: TransferScope {
                    orders: true,
                    catalog: true,
                    ..TransferScope::default()
                },
            },
            errors: Vec::new(),
            total_errors: 0,
            counts: TransferCounts::default(),
            orders: 0,
            items: 0,
            purchases: 0,
            purchase_items: 0,
            catalog: 0,
            payment_methods: 0,
            has_store: false,
            conflicts: Vec::new(),
            policy: None,
            cursor: 1,
            last_batch: Vec::new(),
            items_by_purchase: HashMap::new(),
            grouped_items: HashSet::new(),
            summary: TransferSummary::default(),
            format: SourceFormat::Csv,
        })
    }

    /// Validates every line against the database without writing anything.
    pub fn preview(
        &mut self,
        db_path: &str,
        policy: ConflictPolicy,
    ) -> Result<TransferPreview, TransferError> {
        if self.source.is_none() {
            self.reopen_source()?;
        }
        let connection = open_read_only(Path::new(db_path))?;
        self.policy = Some(policy);
        self.cursor = 1;
        self.last_batch.clear();
        self.summary = TransferSummary::default();
        self.errors.clear();
        self.total_errors = 0;
        self.counts = TransferCounts::default();
        self.orders = 0;
        self.items = 0;
        self.purchases = 0;
        self.purchase_items = 0;
        self.catalog = 0;
        self.payment_methods = 0;
        self.has_store = false;
        self.conflicts.clear();
        self.items_by_purchase.clear();
        self.grouped_items.clear();
        let lookups = Lookups::new(&connection)?;
        let store_zone = lookups.store_zone();
        let mut seen = Seen {
            catalog_names: lookups.catalog_by_name(),
            payment_names: lookups.payment_methods_by_name(),
            ..Seen::default()
        };
        match self.format {
            SourceFormat::Jsonl => {
                for index in 1..self.starts.len() - 1 {
                    let text = self.text(index)?;
                    let line_number = u32::try_from(index + 1).unwrap_or(u32::MAX);
                    let parsed = parse_line(&text, &self.meta, store_zone);
                    self.decide(index, line_number, parsed, policy, &lookups, &mut seen);
                }
            }
            SourceFormat::Csv => {
                let text = match &self.source {
                    Some(source) => source.all_text()?,
                    None => {
                        return Err(TransferError::InvalidState {
                            reason: "file sudah selesai diproses".to_string(),
                        })
                    }
                };
                // The store zone decides what a date like `1 October 2026`
                // means; without a store row the device zone is used.
                let zone = store_zone.unwrap_or(Tz::UTC);
                let parsed = csv::parse_sales_csv(&text, zone)?;
                if parsed.sales.is_empty() && parsed.errors.is_empty() {
                    // Nothing sale-like in the file: same answer as a random
                    // file, instead of a successful import of zero rows.
                    return Err(TransferError::FormatUnsupported);
                }
                let file_hash = super::sha256::hex(text.as_bytes());
                // Rows of the CSV become the whole session; the text lines
                // of the file are not reported one by one.
                self.starts = vec![0];
                self.actions = vec![ACTION_NONE];
                self.lines = vec![1];
                self.values = vec![LineValue::None];
                self.cursor = 1;
                for (row, line_number) in csv_rows(parsed, &lookups, &file_hash) {
                    let index = self.starts.len();
                    self.starts.push(0);
                    self.actions.push(ACTION_NONE);
                    self.lines.push(line_number);
                    self.values.push(LineValue::None);
                    self.decide(index, line_number, row, policy, &lookups, &mut seen);
                }
            }
        }
        // Every line is parsed now; release the file (and its spool copy).
        self.source = None;
        // Date span of the orders in the file, so the app can show the period
        // that contains the imported rows (a spreadsheet of past months is not
        // visible under the default "today" filter).
        let (mut first_order_at, mut last_order_at): (Option<i64>, Option<i64>) = (None, None);
        for value in &self.values {
            if let LineValue::Row(row) = value {
                if let TransferRow::Order(order) = row.as_ref() {
                    first_order_at = Some(
                        first_order_at
                            .map_or(order.created_at, |first| first.min(order.created_at)),
                    );
                    last_order_at = Some(
                        last_order_at.map_or(order.created_at, |last| last.max(order.created_at)),
                    );
                }
            }
        }
        Ok(TransferPreview {
            counts: self.counts.clone(),
            scope: self.meta.scope.clone(),
            orders: self.orders,
            items: self.items,
            purchases: self.purchases,
            purchase_items: self.purchase_items,
            catalog: self.catalog,
            payment_methods: self.payment_methods,
            has_store: self.has_store,
            errors: self.errors.clone(),
            errors_truncated: self.total_errors > self.errors.len() as u32,
            version: self.meta.version,
            db_schema: self.meta.db_schema,
            app_version: self.meta.app_version.clone(),
            exported_at: self.meta.exported_at.clone(),
            first_order_at,
            last_order_at,
            conflicts: self.conflicts.clone(),
        })
    }

    /// Applies the action decision of one parsed row.
    fn decide(
        &mut self,
        index: usize,
        line_number: u32,
        parsed: Result<TransferRow, String>,
        policy: ConflictPolicy,
        lookups: &Lookups<'_>,
        seen: &mut Seen,
    ) {
        match parsed {
            Ok(mut row) => {
                let v2 = self.meta.version >= 2;
                let fallback_device = self.meta.device_id.clone();
                let mut conflicts: Vec<TransferConflict> = Vec::new();
                let decision = match &mut row {
                    TransferRow::Order(order) => {
                        self.orders = self.orders.saturating_add(1);
                        self.items = self.items.saturating_add(order.items.len() as u32);
                        for item in &mut order.items {
                            seen.catalog_remap.apply_to_product(&mut item.product_id);
                        }
                        if v2 {
                            if order.uid.trim().is_empty() {
                                Err("uid pesanan kosong".to_string())
                            } else if !seen.orders.insert(format!("uid:{}", order.uid)) {
                                Err(format!("pesanan {} muncul dua kali", order.uid))
                            } else {
                                lookups.order_action_v2(
                                    order,
                                    policy,
                                    &fallback_device,
                                    &mut conflicts,
                                )
                            }
                        } else if order.id <= 0 {
                            Err("id pesanan harus lebih dari 0".to_string())
                        } else if !seen.orders.insert(format!("id:{}", order.id)) {
                            Err(format!("pesanan {} muncul dua kali", order.id))
                        } else {
                            lookups.order_action(order, policy)
                        }
                    }
                    TransferRow::Purchase(purchase) => {
                        self.purchases = self.purchases.saturating_add(1);
                        if self.meta.version < 3 {
                            Err("pembelian membutuhkan file versi 3".to_string())
                        } else if purchase.uid.trim().is_empty() {
                            Err("uid pembelian kosong".to_string())
                        } else if !seen.purchase_uids.insert(purchase.uid.clone()) {
                            Err(format!("pembelian {} muncul dua kali", purchase.uid))
                        } else if purchase.supplier_name.chars().count() > MAX_SUPPLIER_CHARS {
                            Err("nama pemasok maksimal 200 karakter".to_string())
                        } else if purchase.note.chars().count() > MAX_PURCHASE_NOTE_CHARS {
                            Err("catatan pembelian maksimal 200 karakter".to_string())
                        } else {
                            let file_id = purchase.id;
                            let result = lookups.purchase_action_v3(
                                purchase,
                                policy,
                                &fallback_device,
                                &mut conflicts,
                            );
                            if let Ok(action) = &result {
                                seen.purchase_parents.insert(
                                    file_id,
                                    PurchaseParent {
                                        uid: purchase.uid.clone(),
                                        id: purchase.id,
                                        skip: *action == TransferAction::Skip,
                                    },
                                );
                            }
                            result
                        }
                    }
                    TransferRow::PurchaseItem(item) => {
                        self.purchase_items = self.purchase_items.saturating_add(1);
                        seen.catalog_remap.apply_to_product(&mut item.product_id);
                        if self.meta.version < 3 {
                            Err("barang pembelian membutuhkan file versi 3".to_string())
                        } else {
                            let file_purchase_id = item.purchase_id;
                            match seen.purchase_parents.get(&file_purchase_id).cloned() {
                                None => {
                                    Err("barang pembelian merujuk pembelian yang tidak ada"
                                        .to_string())
                                }
                                Some(parent) => {
                                    if !item.purchase_uid.is_empty()
                                        && item.purchase_uid != parent.uid
                                    {
                                        Err("barang pembelian merujuk pembelian lain".to_string())
                                    } else if !seen
                                        .purchase_positions
                                        .insert((file_purchase_id, item.position))
                                    {
                                        Err("posisi barang pembelian muncul dua kali".to_string())
                                    } else {
                                        item.purchase_uid = parent.uid.clone();
                                        item.purchase_id = parent.id;
                                        if parent.skip {
                                            Ok(TransferAction::Skip)
                                        } else {
                                            self.items_by_purchase
                                                .entry(parent.uid)
                                                .or_default()
                                                .push(index);
                                            Ok(TransferAction::Insert)
                                        }
                                    }
                                }
                            }
                        }
                    }
                    TransferRow::CatalogProduct(product) => {
                        self.catalog = self.catalog.saturating_add(1);
                        // A product added on two phones carries two different
                        // ids; the name is what makes it the same shelf item.
                        let remapped = seen.catalog_remap.resolve(
                            &seen.catalog_names,
                            &product.id,
                            &product.name,
                        );
                        if let Some(local_id) = remapped.clone() {
                            product.id = local_id;
                        }
                        if product.name.chars().count() > MAX_NAME_CHARS {
                            Err("nama produk maksimal 200 karakter".to_string())
                        } else if !seen.catalog.insert(product.id.clone()) {
                            // Two file rows pointing at one local product are
                            // the same item, not a corrupt file.
                            if remapped.is_some() {
                                Ok(TransferAction::Skip)
                            } else {
                                Err(format!("produk {} muncul dua kali", product.id))
                            }
                        } else if v2 {
                            lookups.sync_entity_action(
                                "catalog",
                                "catalog_products",
                                &product.id,
                                product.updated_at,
                                &product.device_id,
                                &fallback_device,
                                policy,
                                &mut conflicts,
                            )
                        } else {
                            lookups.key_action(
                                "SELECT 1 FROM catalog_products WHERE id = ?1",
                                &product.id,
                                policy,
                            )
                        }
                    }
                    TransferRow::CatalogMeta(_) => {
                        if !seen.singletons.insert("catalog_meta") {
                            Err("penanda katalog muncul dua kali".to_string())
                        } else {
                            lookups
                                .singleton_action("SELECT 1 FROM catalog_meta WHERE id = 1", policy)
                        }
                    }
                    TransferRow::PaymentMethod(method) => {
                        self.payment_methods = self.payment_methods.saturating_add(1);
                        // Same reason as the catalog: the id is per-device.
                        let remapped = seen.payment_remap.resolve(
                            &seen.payment_names,
                            &method.id,
                            &method.name,
                        );
                        if let Some(local_id) = remapped.clone() {
                            method.id = local_id;
                        }
                        if method.name.chars().count() > MAX_PAYMENT_NAME_CHARS {
                            Err("nama metode bayar maksimal 64 karakter".to_string())
                        } else if !seen.payments.insert(method.id.clone()) {
                            if remapped.is_some() {
                                Ok(TransferAction::Skip)
                            } else {
                                Err(format!("metode bayar {} muncul dua kali", method.id))
                            }
                        } else if v2 {
                            lookups.sync_entity_action(
                                "payment_methods",
                                "payment_methods",
                                &method.id,
                                method.updated_at,
                                &method.device_id,
                                &fallback_device,
                                policy,
                                &mut conflicts,
                            )
                        } else {
                            lookups.key_action(
                                "SELECT 1 FROM payment_methods WHERE id = ?1",
                                &method.id,
                                policy,
                            )
                        }
                    }
                    TransferRow::PaymentMethodMeta(_) => {
                        if !seen.singletons.insert("payment_method_meta") {
                            Err("penanda metode bayar muncul dua kali".to_string())
                        } else {
                            lookups.singleton_action(
                                "SELECT 1 FROM payment_method_meta WHERE id = 1",
                                policy,
                            )
                        }
                    }
                    TransferRow::StoreSettings(store) => {
                        self.has_store = true;
                        if store.name.chars().count() > MAX_STORE_NAME_CHARS {
                            Err("nama toko maksimal 100 karakter".to_string())
                        } else if store.phone.chars().count() > MAX_PHONE_CHARS {
                            Err("telepon toko maksimal 32 karakter".to_string())
                        } else if !seen.singletons.insert("store") {
                            Err("setelan toko muncul dua kali".to_string())
                        } else if v2 {
                            lookups.sync_entity_action(
                                "store",
                                "store_settings",
                                "1",
                                store.updated_at,
                                &store.device_id,
                                &fallback_device,
                                policy,
                                &mut conflicts,
                            )
                        } else {
                            lookups.singleton_action(
                                "SELECT 1 FROM store_settings WHERE id = 1",
                                policy,
                            )
                        }
                    }
                    TransferRow::DeviceSettings(device) => {
                        if !seen.singletons.insert("device") {
                            Err("setelan perangkat muncul dua kali".to_string())
                        } else {
                            lookups.versioned_singleton_action(
                                "SELECT updated_at FROM device_settings WHERE id = 1",
                                device.updated_at,
                                policy,
                            )
                        }
                    }
                    TransferRow::CameraProfile(camera) => {
                        lookups.camera_action(camera, policy, &fallback_device)
                    }
                    TransferRow::TableRevision(revision) => {
                        lookups.revision_action(revision, policy)
                    }
                    TransferRow::Tombstone(tombstone) => lookups.tombstone_action(
                        tombstone,
                        policy,
                        &fallback_device,
                        &mut conflicts,
                    ),
                };
                self.values[index] = LineValue::Row(Box::new(row));
                self.conflicts.extend(conflicts);
                match decision {
                    Ok(TransferAction::Insert) => {
                        self.actions[index] = ACTION_INSERT;
                        self.counts.insert = self.counts.insert.saturating_add(1);
                    }
                    Ok(TransferAction::Replace) => {
                        self.actions[index] = ACTION_REPLACE;
                        self.counts.update = self.counts.update.saturating_add(1);
                    }
                    Ok(TransferAction::Delete) => {
                        self.actions[index] = ACTION_DELETE;
                        self.counts.update = self.counts.update.saturating_add(1);
                    }
                    Ok(TransferAction::Skip) => {
                        self.actions[index] = ACTION_SKIP;
                        self.counts.skip = self.counts.skip.saturating_add(1);
                    }
                    Err(reason) => self.reject(index, line_number, reason),
                }
            }
            Err(reason) => self.reject(index, line_number, reason),
        }
    }

    /// Next batch of rows to write, or `None` when the file is done.
    pub fn next_batch(&mut self, max_rows: u32) -> Result<Option<TransferBatch>, TransferError> {
        if self.policy.is_none() {
            return Err(TransferError::InvalidState {
                reason: "preview must run first".to_string(),
            });
        }
        if !self.last_batch.is_empty() {
            return Err(TransferError::InvalidState {
                reason: "previous batch was not acknowledged".to_string(),
            });
        }
        if self.total_errors > 0 {
            return Err(TransferError::InvalidRows {
                errors: self.errors.clone(),
                total: self.total_errors,
            });
        }
        if self.cursor >= self.end_index() {
            return Ok(None);
        }
        while self.cursor < self.end_index() && self.grouped_items.contains(&self.cursor) {
            self.cursor += 1;
        }
        if self.cursor >= self.end_index() {
            return Ok(None);
        }
        let limit = max_rows.max(1) as usize;
        let mut entries = Vec::new();
        let mut skipped = 0u32;
        let mut last_line = 0u32;
        while self.cursor < self.end_index() && entries.len() < limit {
            let index = self.cursor;
            self.cursor += 1;
            last_line = u32::try_from(index + 1).unwrap_or(u32::MAX);
            last_line = self.lines.get(index).copied().unwrap_or(last_line);
            if self.grouped_items.contains(&index) {
                continue;
            }
            match self.actions[index] {
                ACTION_SKIP => skipped = skipped.saturating_add(1),
                ACTION_INSERT | ACTION_REPLACE | ACTION_DELETE => {
                    let action = match self.actions[index] {
                        ACTION_INSERT => TransferAction::Insert,
                        ACTION_REPLACE => TransferAction::Replace,
                        _ => TransferAction::Delete,
                    };
                    let Some(LineValue::Row(row)) = self.values.get(index).cloned() else {
                        return Err(TransferError::InvalidState {
                            reason: format!("baris {} belum divalidasi", index + 1),
                        });
                    };
                    let purchase_uid = match row.as_ref() {
                        TransferRow::Purchase(purchase) if action != TransferAction::Delete => {
                            Some(purchase.uid.clone())
                        }
                        _ => None,
                    };
                    entries.push(TransferEntry { action, row: *row });
                    if let Some(uid) = purchase_uid {
                        if let Some(item_indexes) = self.items_by_purchase.remove(&uid) {
                            for item_index in item_indexes {
                                let Some(LineValue::Row(item)) =
                                    self.values.get(item_index).cloned()
                                else {
                                    return Err(TransferError::InvalidState {
                                        reason: format!(
                                            "baris {} belum divalidasi",
                                            item_index + 1
                                        ),
                                    });
                                };
                                let item_action = match self.actions[item_index] {
                                    ACTION_INSERT => TransferAction::Insert,
                                    ACTION_REPLACE => TransferAction::Replace,
                                    ACTION_DELETE => TransferAction::Delete,
                                    _ => continue,
                                };
                                entries.push(TransferEntry {
                                    action: item_action,
                                    row: *item,
                                });
                                last_line =
                                    last_line.max(self.lines.get(item_index).copied().unwrap_or(0));
                                self.grouped_items.insert(item_index);
                            }
                        }
                    }
                }
                _ => {}
            }
        }
        let finished = self.cursor >= self.end_index();
        self.last_batch = entries.iter().map(|entry| entry.action).collect();
        Ok(Some(TransferBatch {
            entries,
            skipped,
            last_line,
            finished,
        }))
    }

    /// Confirms that the caller committed the last batch of `rows`.
    pub fn acknowledge(&mut self, rows: u32) -> Result<(), TransferError> {
        if rows as usize != self.last_batch.len() {
            return Err(TransferError::InvalidState {
                reason: format!(
                    "acknowledged {rows} rows but the last batch had {}",
                    self.last_batch.len()
                ),
            });
        }
        for action in self.last_batch.drain(..) {
            match action {
                TransferAction::Insert => {
                    self.summary.insert = self.summary.insert.saturating_add(1);
                }
                TransferAction::Replace | TransferAction::Delete => {
                    self.summary.update = self.summary.update.saturating_add(1);
                }
                _ => {}
            }
        }
        Ok(())
    }

    /// Tally so far; skipped and rejected rows count from the preview.
    pub fn summary(&self) -> TransferSummary {
        TransferSummary {
            insert: self.summary.insert,
            update: self.summary.update,
            skip: self.counts.skip,
            error: self.total_errors,
        }
    }

    /// One line as text, read from the source while it is still held.
    fn text(&self, index: usize) -> Result<String, TransferError> {
        match &self.source {
            Some(source) => source.text(&self.starts, index, source.len()),
            None => Err(TransferError::InvalidState {
                reason: "file sudah selesai diproses".to_string(),
            }),
        }
    }

    /// First index past the payload rows: a JSONL file ends with its footer,
    /// a CSV file has no footer.
    fn end_index(&self) -> usize {
        match self.format {
            SourceFormat::Jsonl => self.starts.len().saturating_sub(1),
            SourceFormat::Csv => self.starts.len(),
        }
    }

    /// Re-reads the caller's file after a first preview, so the user can
    /// change the conflict policy and preview again.
    fn reopen_source(&mut self) -> Result<(), TransferError> {
        let Some(path) = self.reopen_path.clone() else {
            return Err(TransferError::InvalidState {
                reason: "file sudah selesai diproses".to_string(),
            });
        };
        let len = std::fs::metadata(&path)
            .map_err(|_| TransferError::FileUnreadable)?
            .len();
        self.source = Some(Source::Spooled {
            path,
            len,
            // The file belongs to the caller; only spool copies are deleted.
            owned: false,
        });
        // A CSV preview rebuilds its rows from the file, so the previous
        // ones are dropped first; a JSONL session keeps its line table.
        if self.format == SourceFormat::Csv {
            self.starts = vec![0];
            self.actions = vec![ACTION_NONE];
            self.lines = vec![1];
            self.values = vec![LineValue::None];
            self.cursor = 1;
        }
        Ok(())
    }

    fn reject(&mut self, index: usize, line_number: u32, reason: String) {
        self.actions[index] = ACTION_ERROR;
        self.total_errors = self.total_errors.saturating_add(1);
        self.counts.error = self.counts.error.saturating_add(1);
        if self.errors.len() < MAX_REPORTED_ERRORS as usize {
            self.errors.push(TransferLineError {
                line: line_number,
                reason,
            });
        }
    }
}

/// Keys already seen in one preview, to reject duplicates.
#[derive(Default)]
struct Seen {
    orders: HashSet<String>,
    catalog: HashSet<String>,
    payments: HashSet<String>,
    purchase_uids: HashSet<String>,
    purchase_parents: HashMap<i64, PurchaseParent>,
    purchase_positions: HashSet<(i64, i64)>,
    singletons: HashSet<&'static str>,
    /// Normalised catalog names already in the local database.
    catalog_names: HashMap<String, String>,
    catalog_remap: NameRemap,
    /// Normalised payment-method names already in the local database.
    payment_names: HashMap<String, String>,
    payment_remap: NameRemap,
}

/// The parent purchase a child line points at, after the LWW decision.
#[derive(Clone)]
struct PurchaseParent {
    uid: String,
    id: i64,
    skip: bool,
}

/// Maps a file's row ids to the local id of the same row, matched by name.
///
/// Two phones that both add "Es teh" store it under different ids
/// (`cat_<millis>`), and the same happens to a payment method (`pay_<millis>`),
/// so a plain id comparison would insert a second row and leave two identical
/// entries. Matching the normalised name (the same rule the CSV import already
/// uses) makes the second phone update the existing row instead, and rewrites
/// the order and purchase lines that point at a remapped product id so no
/// receipt loses its item.
#[derive(Default)]
struct NameRemap {
    /// File id -> local id, applied to every later line of the same file.
    file_to_local: HashMap<String, String>,
}

impl NameRemap {
    /// Local id for a file row, or `None` when the file id is already unique.
    fn resolve(
        &mut self,
        local_by_name: &HashMap<String, String>,
        file_id: &str,
        name: &str,
    ) -> Option<String> {
        if let Some(local) = self.file_to_local.get(file_id) {
            return (local != file_id).then(|| local.clone());
        }
        let local = local_by_name
            .get(&csv::normalize_catalog_name(name))?
            .clone();
        if local == file_id {
            return None;
        }
        self.file_to_local
            .insert(file_id.to_string(), local.clone());
        Some(local)
    }

    /// Rewrites a product reference when the file's id was remapped.
    fn apply_to_product(&self, product_id: &mut String) {
        if let Some(local) = self.file_to_local.get(product_id) {
            *product_id = local.clone();
        }
    }
}

/// Whether the first non-blank byte starts a JSON object.
fn first_line_is_json(source: &Source) -> Result<bool, TransferError> {
    let head = source.range(0, source.len().min(4096))?;
    let text = String::from_utf8_lossy(&head);
    let text = text.strip_prefix('\u{feff}').unwrap_or(&text);
    Ok(text.trim_start().starts_with('{'))
}

/// Turns the parsed sales into import rows: one order per sale and one
/// catalog row per product the database does not know yet.
///
/// Ids are derived from the file hash and the row, so importing the same
/// file twice is a no-op and two files never collide.
fn csv_rows(
    file: csv::CsvSalesFile,
    lookups: &Lookups<'_>,
    file_hash: &str,
) -> Vec<(Result<TransferRow, String>, u32)> {
    let mut rows = Vec::new();
    let mut used_ids: HashSet<i64> = HashSet::new();
    let mut known: HashMap<String, String> = lookups.catalog_by_name();
    let mut next_position = lookups
        .max_catalog_position()
        .unwrap_or(0)
        .saturating_add(1);
    for error in &file.errors {
        rows.push((
            Err(error.reason.clone()),
            u32::try_from(error.line).unwrap_or(u32::MAX),
        ));
    }
    for sale in &file.sales {
        let line = u32::try_from(sale.line).unwrap_or(u32::MAX);
        // Same file and row -> same id, so a second import is a no-op.
        let mut order_id = row_id(file_hash, sale);
        while !used_ids.insert(order_id) {
            order_id = order_id.saturating_add(1);
        }
        let mut items = Vec::new();
        for (position, item) in sale.items.iter().enumerate() {
            let key = csv::normalize_catalog_name(&item.name);
            let product_id = match known.get(&key) {
                Some(id) => id.clone(),
                None => {
                    let id = format!("cat_csv_{}", sanitize_id(&item.name));
                    rows.push((
                        Ok(TransferRow::CatalogProduct(TransferCatalogProduct {
                            id: id.clone(),
                            name: item.name.clone(),
                            subtitle: None,
                            price: item.price,
                            badge_label: item.badge().to_string(),
                            badge_color1: DEFAULT_BADGE_COLOR1,
                            badge_color2: DEFAULT_BADGE_COLOR2,
                            position: next_position,
                            show_in_report: true,
                            visible_in_order: true,
                            purchase_unit: "pcs".to_string(),
                            updated_at: 0,
                            device_id: String::new(),
                        })),
                        line,
                    ));
                    next_position = next_position.saturating_add(1);
                    known.insert(key, id.clone());
                    id
                }
            };
            items.push(TransferOrderItem {
                id: 0,
                order_id,
                product_id,
                name: item.name.clone(),
                subtitle: None,
                price: item.price,
                qty: i64::from(item.qty),
                badge_label: item.badge().to_string(),
                position: position as i64,
            });
        }
        let total = sale.total.unwrap_or_else(|| sale.computed_total());
        let order = TransferOrder {
            id: order_id,
            uid: String::new(),
            customer_name: customer_name(&sale.customer),
            customer_phone: String::new(),
            date_text: date_text(sale.created_at, lookups.store_zone()),
            mode: "CatalogOrder".to_string(),
            payment_method: String::new(),
            instructions: join_notes(customer_note(&sale.customer), &sale.note),
            discount_idr: if sale.discount > 0 {
                sale.discount.to_string()
            } else {
                String::new()
            },
            shipping_idr: "0".to_string(),
            tax_percent: "0".to_string(),
            custom_charge_amount: "0".to_string(),
            custom_charge_desc: String::new(),
            grand_total: total.max(0),
            created_at: sale.created_at,
            updated_at: sale.created_at,
            device_id: String::new(),
            items,
        };
        rows.push((Ok(TransferRow::Order(order)), line));
    }
    rows
}

/// Positive id derived from the file hash and the row, stable across runs.
fn row_id(file_hash: &str, sale: &CsvSale) -> i64 {
    let key = format!(
        "csv:{file_hash}:{}:{}:{}",
        sale.date,
        sale.customer,
        sale.total.unwrap_or(0)
    );
    let hash = super::sha256::hex(key.as_bytes());
    let value = i64::from_str_radix(&hash[..16], 16).unwrap_or(0);
    // Keep it positive and away from 0 ("new row") and small ids.
    (value & i64::MAX) | (1 << 40)
}

/// `dd/MM/yyyy HH:mm` in the store zone, the same clock the report uses.
fn date_text(millis: i64, zone: Option<Tz>) -> String {
    let zone = zone.unwrap_or(Tz::UTC);
    match Utc.timestamp_millis_opt(millis).single() {
        Some(instant) => instant
            .with_timezone(&zone)
            .format("%d/%m/%Y %H:%M")
            .to_string(),
        None => String::new(),
    }
}

/// `R - Ani` becomes `Ani`; `-` and empty mean no name.
fn customer_name(text: &str) -> String {
    let text = strip_prefix_marker(text);
    if text.trim().is_empty() || text.trim() == "-" {
        "Pelanggan".to_string()
    } else {
        text.trim().to_string()
    }
}

/// Note kept from the name prefix: reseller or ojek.
fn customer_note(text: &str) -> String {
    let upper = text.trim().to_uppercase();
    if upper.starts_with("R -") || upper.starts_with("R-") {
        "Reseller".to_string()
    } else if upper.starts_with("J -") || upper.starts_with("J-") {
        "Ojek".to_string()
    } else {
        String::new()
    }
}

/// Combines the note kept from the name prefix with the row's own note.
fn join_notes(marker: String, note: &str) -> String {
    let note = note.trim();
    match (marker.is_empty(), note.is_empty()) {
        (true, true) => String::new(),
        (false, true) => marker,
        (true, false) => note.to_string(),
        (false, false) => format!("{marker} - {note}"),
    }
}

fn strip_prefix_marker(text: &str) -> &str {
    let trimmed = text.trim();
    let upper = trimmed.to_uppercase();
    for marker in ["R -", "J -", "R-", "J-"] {
        if upper.starts_with(marker) {
            return &trimmed[marker.len()..];
        }
    }
    trimmed
}

/// Stable, lowercase, collision-free part of a generated catalog id.
fn sanitize_id(name: &str) -> String {
    let mut out = String::with_capacity(name.len());
    let mut last_separator = true;
    for ch in name.chars() {
        if ch.is_ascii_alphanumeric() {
            out.push(ch.to_ascii_lowercase());
            last_separator = false;
        } else if !last_separator {
            out.push('_');
            last_separator = true;
        }
    }
    while out.ends_with('_') {
        out.pop();
    }
    let mut hash = 0xcbf2_9ce4_8422_2325u64;
    for byte in name.as_bytes() {
        hash ^= u64::from(*byte);
        hash = hash.wrapping_mul(0x100_0000_01b3);
    }
    format!("{out}_{hash:x}")
}

/// Parses and validates one payload line into its database row.
fn parse_line(text: &str, meta: &Meta, zone: Option<Tz>) -> Result<TransferRow, String> {
    let value = json::parse(text).map_err(|error| format!("JSON tidak valid: {error}"))?;
    let kind = value
        .get("type")
        .and_then(JsonValue::as_str)
        .ok_or_else(|| "baris tanpa tipe".to_string())?;
    if kind == "tombstone" {
        let table = required_string(&value, "table")?;
        if !matches!(
            table.as_str(),
            "orders" | "purchases" | "catalog" | "payment_methods" | "store"
        ) {
            return Err(format!("tabel tombstone tidak dikenal: {table}"));
        }
        if table == "purchases" && meta.version < 3 {
            return Err("tombstone pembelian membutuhkan file versi 3".to_string());
        }
        let key = required_string(&value, "key")?;
        if key.is_empty() {
            return Err("kunci tombstone kosong".to_string());
        }
        let deleted_at = required_i64(&value, "deleted_at")?;
        if deleted_at <= 0 {
            return Err("deleted_at tombstone tidak valid".to_string());
        }
        return Ok(TransferRow::Tombstone(TransferTombstone {
            table,
            key,
            deleted_at,
            device_id: optional_text(&value, "device_id")?.unwrap_or_default(),
        }));
    }
    let row = value
        .get("row")
        .ok_or_else(|| "baris tanpa data".to_string())?;
    match kind {
        "store" => Ok(TransferRow::StoreSettings(parse_store(row, meta)?)),
        "catalog" => Ok(TransferRow::CatalogProduct(parse_catalog(row, meta)?)),
        "catalog_meta" => Ok(TransferRow::CatalogMeta(TransferCatalogMeta {
            id: required_i64(row, "id")?,
            seeded: required_bool(row, "seeded")?,
        })),
        "payment_method" => Ok(TransferRow::PaymentMethod(TransferPaymentMethod {
            id: required_string(row, "id")?,
            name: required_string(row, "name")?,
            position: required_i64(row, "position")?,
            updated_at: lenient_i64(row, "updated_at").unwrap_or(0),
            device_id: optional_text(row, "device_id")?.unwrap_or_else(|| meta.device_id.clone()),
        })),
        "payment_method_meta" => Ok(TransferRow::PaymentMethodMeta(TransferPaymentMethodMeta {
            id: required_i64(row, "id")?,
            seeded: required_bool(row, "seeded")?,
        })),
        "device_settings" => Ok(TransferRow::DeviceSettings(TransferDeviceSettings {
            id: required_i64(row, "id")?,
            inference_fps: row
                .get("inference_fps")
                .and_then(JsonValue::as_f64)
                .filter(|value| value.is_finite() && *value >= 0.0)
                .ok_or_else(|| "inference_fps tidak valid".to_string())?,
            intra_threads: required_range(row, "intra_threads", 1, 64)?,
            p95_inference_ms: optional_i64(row, "p95_inference_ms")?
                .map(|value| checked_range(value, 0, i64::MAX, "p95_inference_ms"))
                .transpose()?,
            updated_at: required_i64(row, "updated_at")?,
        })),
        "camera_profile" => Ok(TransferRow::CameraProfile(parse_camera(row)?)),
        "table_config_revision" => Ok(TransferRow::TableRevision(TransferTableRevision {
            id: required_i64(row, "id")?,
            camera_id: required_string(row, "camera_id")?,
            revision: required_range(row, "revision", 0, i64::MAX)?,
            config_json: required_string(row, "config_json")?,
            frame_width: required_range(row, "frame_width", 0, i64::MAX)?,
            frame_height: required_range(row, "frame_height", 0, i64::MAX)?,
            aspect_ratio: required_string(row, "aspect_ratio")?,
            created_at: required_i64(row, "created_at")?,
        })),
        "order" => {
            let mut order = parse_order(row, meta, zone)?;
            let items = value
                .get("items")
                .and_then(JsonValue::as_array)
                .ok_or_else(|| "pesanan tanpa daftar item".to_string())?;
            for item in items {
                order.items.push(parse_item(item, order.id)?);
            }
            Ok(TransferRow::Order(order))
        }
        "purchase" => {
            if meta.version < 3 {
                return Err("pembelian membutuhkan file versi 3".to_string());
            }
            Ok(TransferRow::Purchase(parse_purchase(row, meta)?))
        }
        "purchase_item" => {
            if meta.version < 3 {
                return Err("barang pembelian membutuhkan file versi 3".to_string());
            }
            Ok(TransferRow::PurchaseItem(parse_purchase_item(row)?))
        }
        other => Err(format!("tipe baris tidak dikenal: {other}")),
    }
}

fn parse_store(row: &JsonValue, meta: &Meta) -> Result<TransferStoreSettings, String> {
    let logo = match row.get("logo_base64") {
        None | Some(JsonValue::Null) => None,
        Some(value) => {
            let text = value
                .as_str()
                .ok_or_else(|| "logo bukan teks base64".to_string())?;
            let bytes = decode_base64(text).ok_or_else(|| "logo bukan base64 valid".to_string())?;
            if bytes.len() > MAX_LOGO_BYTES {
                return Err("logo maksimal 4 MB".to_string());
            }
            Some(bytes)
        }
    };
    if logo.is_some() && !meta.scope.logo {
        return Err("logo tidak tercantum di scope file".to_string());
    }
    Ok(TransferStoreSettings {
        id: required_i64(row, "id")?,
        name: required_string(row, "name")?,
        phone: required_string(row, "phone")?,
        tiktok: required_string(row, "tiktok")?,
        show_phone: required_bool(row, "show_phone")?,
        show_tiktok: required_bool(row, "show_tiktok")?,
        time_zone: required_string(row, "time_zone")?,
        logo,
        show_logo: required_bool(row, "show_logo")?,
        updated_at: lenient_i64(row, "updated_at").unwrap_or(0),
        device_id: optional_text(row, "device_id")?.unwrap_or_else(|| meta.device_id.clone()),
    })
}

fn parse_catalog(row: &JsonValue, meta: &Meta) -> Result<TransferCatalogProduct, String> {
    let purchase_unit = optional_text(row, "purchase_unit")?
        .filter(|unit| !unit.is_empty())
        .unwrap_or_else(|| "pcs".to_string());
    if purchase_unit.chars().count() > 32 {
        return Err("purchase_unit maksimal 32 karakter".to_string());
    }
    Ok(TransferCatalogProduct {
        id: required_string(row, "id")?,
        name: required_string(row, "name")?,
        subtitle: optional_text(row, "subtitle")?,
        price: required_range(row, "price", 0, i64::MAX)?,
        badge_label: required_string(row, "badge_label")?,
        badge_color1: required_i64(row, "badge_color1")?,
        badge_color2: required_i64(row, "badge_color2")?,
        position: required_i64(row, "position")?,
        show_in_report: required_bool(row, "show_in_report")?,
        visible_in_order: optional_bool(row, "visible_in_order")?.unwrap_or(true),
        purchase_unit,
        updated_at: lenient_i64(row, "updated_at").unwrap_or(0),
        device_id: optional_text(row, "device_id")?.unwrap_or_else(|| meta.device_id.clone()),
    })
}

fn parse_purchase(row: &JsonValue, meta: &Meta) -> Result<TransferPurchase, String> {
    let purchased_at = required_range(row, "purchased_at", MIN_ORDER_MILLIS, MAX_ORDER_MILLIS)?;
    let created_at = required_range(row, "created_at", MIN_ORDER_MILLIS, MAX_ORDER_MILLIS)?;
    let updated_at = match lenient_i64(row, "updated_at") {
        Some(value) if (MIN_ORDER_MILLIS..=MAX_ORDER_MILLIS).contains(&value) => {
            value.max(created_at)
        }
        _ => created_at,
    };
    Ok(TransferPurchase {
        id: required_range(row, "id", 1, i64::MAX)?,
        uid: required_string(row, "uid")?,
        supplier_name: required_string(row, "supplier_name")?,
        purchased_at,
        items_total: required_range(row, "items_total", 0, i64::MAX)?,
        shipping_idr: required_range(row, "shipping_idr", 0, i64::MAX)?,
        discount_idr: required_range(row, "discount_idr", 0, i64::MAX)?,
        total_idr: required_range(row, "total_idr", 0, i64::MAX)?,
        paid_idr: required_range(row, "paid_idr", 0, i64::MAX)?,
        note: required_string(row, "note")?,
        created_at,
        updated_at,
        device_id: optional_text(row, "device_id")?.unwrap_or_else(|| meta.device_id.clone()),
    })
}

fn parse_purchase_item(row: &JsonValue) -> Result<TransferPurchaseItem, String> {
    let unit = required_string(row, "unit")?;
    if !PURCHASE_UNITS.contains(&unit.as_str()) {
        return Err(format!("satuan pembelian tidak dikenal: {unit}"));
    }
    let name = required_string(row, "name")?;
    if name.chars().count() > MAX_NAME_CHARS {
        return Err("nama barang maksimal 200 karakter".to_string());
    }
    Ok(TransferPurchaseItem {
        id: required_range(row, "id", 0, i64::MAX)?,
        purchase_id: required_range(row, "purchase_id", 1, i64::MAX)?,
        purchase_uid: optional_text(row, "purchase_uid")?.unwrap_or_default(),
        product_id: required_string(row, "product_id")?,
        name,
        unit,
        qty_milli: required_range(row, "qty_milli", 1, MAX_QTY_MILLI)?,
        unit_price: required_range(row, "unit_price", 0, i64::MAX)?,
        subtotal: required_range(row, "subtotal", 0, i64::MAX)?,
        position: required_range(row, "position", 0, i32::MAX as i64)?,
    })
}

fn parse_camera(row: &JsonValue) -> Result<TransferCameraProfile, String> {
    Ok(TransferCameraProfile {
        id: required_string(row, "id")?,
        label: required_string(row, "label")?,
        source_type: required_string(row, "source_type")?,
        host: optional_text(row, "host")?,
        port: optional_i64(row, "port")?
            .map(|value| checked_range(value, 0, 65_535, "port"))
            .transpose()?,
        stream_path: optional_text(row, "stream_path")?,
        username: optional_text(row, "username")?,
        created_at: required_i64(row, "created_at")?,
        updated_at: required_i64(row, "updated_at")?,
        last_opened_at: optional_i64(row, "last_opened_at")?,
        monitoring_enabled: required_bool(row, "monitoring_enabled")?,
        device_id: optional_text(row, "device_id")?,
    })
}

fn parse_order(row: &JsonValue, meta: &Meta, zone: Option<Tz>) -> Result<TransferOrder, String> {
    // A file written by another tool may omit the label entirely; it is
    // derived from `created_at` below, so a missing one is not an error.
    let label = optional_text(row, "date_text")?.unwrap_or_default();
    let created_at = resolve_created_at(row, &label, meta, zone)?;
    // A row written before `updated_at` existed has nothing better than the
    // instant it was created at; it must never stay 0.
    let updated_at = match lenient_i64(row, "updated_at") {
        Some(value) if (MIN_ORDER_MILLIS..=MAX_ORDER_MILLIS).contains(&value) => {
            value.max(created_at)
        }
        _ => created_at,
    };
    // The label is only a view of `created_at`. Keep it when it really is a
    // date, otherwise rebuild it: history and the date filter read this text,
    // so "kemarin" would hide the order from every day view.
    let date_text = if parse_date_text(&label, zone).is_some() {
        label
    } else {
        date_text(created_at, zone)
    };
    Ok(TransferOrder {
        id: required_i64(row, "id")?,
        uid: optional_text(row, "uid")?.unwrap_or_default(),
        customer_name: required_string(row, "customer_name")?,
        customer_phone: required_string(row, "customer_phone")?,
        date_text,
        mode: required_string(row, "mode")?,
        payment_method: required_string(row, "payment_method")?,
        instructions: required_string(row, "instructions")?,
        discount_idr: required_string(row, "discount_idr")?,
        shipping_idr: required_string(row, "shipping_idr")?,
        tax_percent: required_string(row, "tax_percent")?,
        custom_charge_amount: required_string(row, "custom_charge_amount")?,
        custom_charge_desc: required_string(row, "custom_charge_desc")?,
        grand_total: required_range(row, "grand_total", 0, i64::MAX)?,
        created_at,
        updated_at,
        device_id: optional_text(row, "device_id")?.unwrap_or_else(|| meta.device_id.clone()),
        items: Vec::new(),
    })
}

/// `created_at` of one imported order, never zero.
///
/// Order of trust: the stored stamp, then the printed `date_text` in the
/// store zone, then the file's `exported_at`. Anything else is rejected, so a
/// row without a usable date can never enter the database and vanish from the
/// report.
fn resolve_created_at(
    row: &JsonValue,
    date_text: &str,
    meta: &Meta,
    zone: Option<Tz>,
) -> Result<i64, String> {
    if let Some(value) = lenient_i64(row, "created_at") {
        if (MIN_ORDER_MILLIS..=MAX_ORDER_MILLIS).contains(&value) {
            return Ok(value);
        }
    }
    if let Some(millis) = parse_date_text(date_text, zone) {
        return Ok(millis);
    }
    meta.exported_at_millis
        .filter(|value| (MIN_ORDER_MILLIS..=MAX_ORDER_MILLIS).contains(value))
        .ok_or_else(|| "created_at kosong dan tanggal tidak bisa dibaca".to_string())
}

/// Epoch millis written as a number or as digits in a string.
///
/// Only the two order timestamps read this way: they are the fields a
/// hand-edited or third-party file most often gets wrong, and a wrong shape
/// must fall back to the printed date instead of rejecting a whole order.
fn lenient_i64(row: &JsonValue, key: &str) -> Option<i64> {
    match row.get(key)? {
        JsonValue::Null => None,
        value => value
            .as_i64()
            .or_else(|| value.as_str().and_then(|text| text.trim().parse().ok())),
    }
}

/// Epoch millis of a printed date: `19 Des 2026 08:30`, `19/12/2026`,
/// `2026-12-19`. The clock part defaults to midnight in the store zone.
fn parse_date_text(text: &str, zone: Option<Tz>) -> Option<i64> {
    let zone = zone.unwrap_or(Tz::UTC);
    let trimmed = text.trim();
    if trimmed.is_empty() {
        return None;
    }
    let (date_part, clock_part) = split_clock(trimmed);
    let time = match clock_part {
        None => NaiveTime::MIN,
        Some(clock) => {
            let mut pieces = clock.split(':');
            let hour: u32 = pieces.next()?.parse().ok()?;
            let minute: u32 = pieces.next()?.parse().ok()?;
            if pieces.next().is_some() {
                return None;
            }
            NaiveTime::from_hms_opt(hour, minute, 0)?
        }
    };
    let date = parse_printed_date(date_part).or_else(|| csv::parse_named_date(date_part))?;
    let naive = date.and_time(time);
    zone.from_local_datetime(&naive)
        .earliest()
        .map(|instant| instant.timestamp_millis())
}

/// `19 Des 2026 08:30` becomes (`19 Des 2026`, `08:30`); a date alone keeps
/// `None`.
fn split_clock(text: &str) -> (&str, Option<&str>) {
    match text.rsplit_once(' ') {
        Some((date, clock)) if clock.contains(':') => (date.trim(), Some(clock.trim())),
        _ => (text, None),
    }
}

/// `dd MMM yyyy` with an Indonesian or English month prefix.
fn parse_printed_date(text: &str) -> Option<NaiveDate> {
    let parts: Vec<&str> = text.split_whitespace().collect();
    if parts.len() != 3 {
        return None;
    }
    let day: u32 = parts[0].parse().ok()?;
    let month_text = parts[1].to_lowercase();
    let index = MONTH_NAMES
        .iter()
        .position(|name| month_text.starts_with(name))
        .or_else(|| {
            MONTH_NAMES_EN
                .iter()
                .position(|name| month_text.starts_with(name))
        })?;
    let month = u32::try_from(index).ok()? + 1;
    let year: i32 = parts[2].parse().ok()?;
    let date = NaiveDate::from_ymd_opt(year, month, day)?;
    if date.day() != day {
        return None;
    }
    Some(date)
}

/// `exported_at` of the meta line, `None` when absent or malformed.
fn parse_exported_at(text: &str) -> Option<i64> {
    chrono::DateTime::parse_from_rfc3339(text)
        .ok()
        .map(|instant| instant.timestamp_millis())
}

fn parse_item(row: &JsonValue, order_id: i64) -> Result<TransferOrderItem, String> {
    let claimed_order = optional_i64(row, "order_id")?;
    if claimed_order.is_some_and(|claimed| claimed != order_id) {
        return Err("item merujuk pesanan lain".to_string());
    }
    Ok(TransferOrderItem {
        id: required_i64(row, "id")?,
        order_id,
        product_id: required_string(row, "product_id")?,
        name: required_string(row, "name")?,
        subtitle: optional_text(row, "subtitle")?,
        price: required_range(row, "price", 0, i64::MAX)?,
        qty: required_range(row, "qty", 0, MAX_QTY)?,
        badge_label: required_string(row, "badge_label")?,
        position: required_i64(row, "position")?,
    })
}

fn required_string(row: &JsonValue, key: &str) -> Result<String, String> {
    row.get(key)
        .and_then(JsonValue::as_str)
        .map(str::to_string)
        .ok_or_else(|| format!("{key} bukan teks"))
}

fn optional_text(row: &JsonValue, key: &str) -> Result<Option<String>, String> {
    match row.get(key) {
        None | Some(JsonValue::Null) => Ok(None),
        Some(value) => value
            .as_str()
            .map(|text| Some(text.to_string()))
            .ok_or_else(|| format!("{key} bukan teks")),
    }
}

fn required_i64(row: &JsonValue, key: &str) -> Result<i64, String> {
    row.get(key)
        .and_then(JsonValue::as_i64)
        .ok_or_else(|| format!("{key} bukan angka bulat"))
}

fn optional_i64(row: &JsonValue, key: &str) -> Result<Option<i64>, String> {
    match row.get(key) {
        None | Some(JsonValue::Null) => Ok(None),
        Some(value) => value
            .as_i64()
            .map(Some)
            .ok_or_else(|| format!("{key} bukan angka bulat")),
    }
}

fn required_bool(row: &JsonValue, key: &str) -> Result<bool, String> {
    row.get(key)
        .and_then(JsonValue::as_bool)
        .ok_or_else(|| format!("{key} bukan true/false"))
}

fn optional_bool(row: &JsonValue, key: &str) -> Result<Option<bool>, String> {
    match row.get(key) {
        None | Some(JsonValue::Null) => Ok(None),
        Some(value) => value
            .as_bool()
            .map(Some)
            .ok_or_else(|| format!("{key} bukan true/false")),
    }
}

fn checked_range(value: i64, min: i64, max: i64, key: &str) -> Result<i64, String> {
    if (min..=max).contains(&value) {
        Ok(value)
    } else {
        Err(format!("{key} di luar rentang {min}..{max}"))
    }
}

fn required_range(row: &JsonValue, key: &str, min: i64, max: i64) -> Result<i64, String> {
    checked_range(required_i64(row, key)?, min, max, key)
}

/// Prepared existence checks of one preview, all parameterized.
struct Lookups<'a> {
    connection: &'a Connection,
    sync_columns: bool,
    purchase_columns: bool,
}

type SyncVersion = (i64, String);

impl<'a> Lookups<'a> {
    fn new(connection: &'a Connection) -> Result<Self, TransferError> {
        let schema = connection
            .query_row("PRAGMA user_version", [], |row| row.get::<_, i32>(0))
            .unwrap_or(0);
        Ok(Self {
            connection,
            sync_columns: schema >= 18,
            purchase_columns: schema >= 19,
        })
    }

    /// Store zone, `None` when the store row was never saved.
    fn store_zone(&self) -> Option<Tz> {
        let text: String = self
            .connection
            .query_row(
                "SELECT time_zone FROM store_settings WHERE id = 1",
                [],
                |row| row.get(0),
            )
            .ok()?;
        text.parse().ok()
    }

    /// Catalog products by normalised name, so a CSV column finds its row.
    fn catalog_by_name(&self) -> HashMap<String, String> {
        let mut map = HashMap::new();
        let Ok(mut statement) = self
            .connection
            .prepare("SELECT id, name FROM catalog_products ORDER BY position, id")
        else {
            return map;
        };
        let Ok(mut rows) = statement.query([]) else {
            return map;
        };
        while let Ok(Some(row)) = rows.next() {
            let (Ok(id), Ok(name)) = (row.get::<_, String>(0), row.get::<_, String>(1)) else {
                continue;
            };
            map.entry(csv::normalize_catalog_name(&name)).or_insert(id);
        }
        map
    }

    /// Payment methods by normalised name, for the same cross-device match.
    fn payment_methods_by_name(&self) -> HashMap<String, String> {
        let mut map = HashMap::new();
        let Ok(mut statement) = self
            .connection
            .prepare("SELECT id, name FROM payment_methods ORDER BY position, id")
        else {
            return map;
        };
        let Ok(mut rows) = statement.query([]) else {
            return map;
        };
        while let Ok(Some(row)) = rows.next() {
            let (Ok(id), Ok(name)) = (row.get::<_, String>(0), row.get::<_, String>(1)) else {
                continue;
            };
            map.entry(csv::normalize_catalog_name(&name)).or_insert(id);
        }
        map
    }

    /// Next free sort position of the catalog.
    fn max_catalog_position(&self) -> Option<i64> {
        self.connection
            .query_row(
                "SELECT COALESCE(MAX(position), 0) FROM catalog_products",
                [],
                |row| row.get(0),
            )
            .ok()
    }

    /// Action of a row keyed by `sql` with the key as `?1`.
    fn key_action(
        &self,
        sql: &str,
        key: &str,
        policy: ConflictPolicy,
    ) -> Result<TransferAction, String> {
        let exists = self.exists(sql, rusqlite::params![key])?;
        Ok(match (exists, policy) {
            (false, _) => TransferAction::Insert,
            (true, ConflictPolicy::SkipExisting) => TransferAction::Skip,
            (true, _) => TransferAction::Replace,
        })
    }

    /// Action of a one-row table whose row carries `updated_at` but no author.
    ///
    /// `device_settings` has no `updated_by`, so the only ordering it can offer
    /// is its clock. A file row that is not newer is skipped under
    /// `UpdateIfNewer`; equal millis do not replace, because the local row was
    /// measured on this phone. `ReplaceAll` still overwrites after the second
    /// confirmation.
    fn versioned_singleton_action(
        &self,
        sql: &str,
        remote_updated_at: i64,
        policy: ConflictPolicy,
    ) -> Result<TransferAction, String> {
        let existing = self.existing(sql, [])?;
        Ok(match (existing, policy) {
            (None, _) => TransferAction::Insert,
            (Some(_), ConflictPolicy::SkipExisting) => TransferAction::Skip,
            (Some(local_updated_at), ConflictPolicy::UpdateIfNewer)
                if remote_updated_at <= local_updated_at =>
            {
                TransferAction::Skip
            }
            (Some(_), _) => TransferAction::Replace,
        })
    }

    /// Action of a one-row table.
    fn singleton_action(
        &self,
        sql: &str,
        policy: ConflictPolicy,
    ) -> Result<TransferAction, String> {
        let exists = self.exists(sql, [])?;
        Ok(match (exists, policy) {
            (false, _) => TransferAction::Insert,
            (true, ConflictPolicy::SkipExisting) => TransferAction::Skip,
            (true, _) => TransferAction::Replace,
        })
    }

    /// Orders compare `updated_at` when the policy allows updating.
    fn order_action(
        &self,
        order: &TransferOrder,
        policy: ConflictPolicy,
    ) -> Result<TransferAction, String> {
        let existing = self.existing(
            "SELECT updated_at FROM orders WHERE id = ?1",
            rusqlite::params![order.id],
        )?;
        Ok(match (existing, policy) {
            (None, _) => TransferAction::Insert,
            (Some(_), ConflictPolicy::SkipExisting) => TransferAction::Skip,
            (Some(updated_at), ConflictPolicy::UpdateIfNewer) if order.updated_at <= updated_at => {
                TransferAction::Skip
            }
            (Some(_), _) => TransferAction::Replace,
        })
    }

    /// Action for one v2 order, keyed by its global uid.
    ///
    /// The local row id is never trusted from another device: an existing uid
    /// keeps this device's id, a new uid becomes `0` so Room inserts it. The
    /// caller rewrites every item's `order_id` with the same value.
    fn order_action_v2(
        &self,
        order: &mut TransferOrder,
        policy: ConflictPolicy,
        fallback_device: &str,
        conflicts: &mut Vec<TransferConflict>,
    ) -> Result<TransferAction, String> {
        if !self.sync_columns {
            // A schema-17 database has no global `uid`; its local `id` is the
            // identity, so a legacy import must keep the file's id intact.
            return self.order_action(order, policy);
        }

        let local = self.existing_order_row(&order.uid)?;
        let tombstone = self.tombstone_version("orders", &order.uid)?;
        let row_exists = local.is_some();
        let local_id = local.as_ref().map(|(id, _, _)| *id);
        let row_version = local
            .as_ref()
            .map(|(_, updated_at, device_id)| (*updated_at, device_id.clone()));
        let effective = latest_version(row_version, tombstone);
        let remote = incoming_version(order.updated_at, &order.device_id, fallback_device);

        let action = match policy {
            ConflictPolicy::SkipExisting => {
                if row_exists || effective.is_some() {
                    TransferAction::Skip
                } else {
                    TransferAction::Insert
                }
            }
            ConflictPolicy::ReplaceAll => {
                if row_exists || effective.is_some() {
                    TransferAction::Replace
                } else {
                    TransferAction::Insert
                }
            }
            ConflictPolicy::UpdateIfNewer => match &effective {
                None => TransferAction::Insert,
                Some(local_version) => {
                    let winner = compare_versions(local_version, &remote);
                    record_conflict(
                        conflicts,
                        "orders",
                        &order.uid,
                        local_version,
                        &remote,
                        winner,
                    );
                    if winner == Ordering::Less {
                        TransferAction::Replace
                    } else {
                        TransferAction::Skip
                    }
                }
            },
        };

        match action {
            TransferAction::Insert => rewrite_order_id(order, 0),
            TransferAction::Replace => rewrite_order_id(order, local_id.unwrap_or(0)),
            _ => {}
        }
        Ok(action)
    }

    /// Action for one v3 purchase, keyed by its global uid.
    fn purchase_action_v3(
        &self,
        purchase: &mut TransferPurchase,
        policy: ConflictPolicy,
        fallback_device: &str,
        conflicts: &mut Vec<TransferConflict>,
    ) -> Result<TransferAction, String> {
        if !self.sync_columns || !self.purchase_columns {
            return Err("database belum mendukung pembelian".to_string());
        }
        let local = self.existing_purchase_row(&purchase.uid)?;
        let tombstone = self.tombstone_version("purchases", &purchase.uid)?;
        let row_exists = local.is_some();
        let local_id = local.as_ref().map(|(id, _, _)| *id);
        let row_version = local
            .as_ref()
            .map(|(_, updated_at, device_id)| (*updated_at, device_id.clone()));
        let effective = latest_version(row_version, tombstone);
        let remote = incoming_version(purchase.updated_at, &purchase.device_id, fallback_device);

        let action = match policy {
            ConflictPolicy::SkipExisting => {
                if row_exists || effective.is_some() {
                    TransferAction::Skip
                } else {
                    TransferAction::Insert
                }
            }
            ConflictPolicy::ReplaceAll => {
                if row_exists || effective.is_some() {
                    TransferAction::Replace
                } else {
                    TransferAction::Insert
                }
            }
            ConflictPolicy::UpdateIfNewer => match &effective {
                None => TransferAction::Insert,
                Some(local_version) => {
                    let winner = compare_versions(local_version, &remote);
                    record_conflict(
                        conflicts,
                        "purchases",
                        &purchase.uid,
                        local_version,
                        &remote,
                        winner,
                    );
                    if winner == Ordering::Less {
                        TransferAction::Replace
                    } else {
                        TransferAction::Skip
                    }
                }
            },
        };
        match action {
            TransferAction::Insert => purchase.id = 0,
            TransferAction::Replace => purchase.id = local_id.unwrap_or(0),
            _ => {}
        }
        Ok(action)
    }

    /// Action for one v2 row in a table with `updated_at`/`updated_by`.
    #[allow(clippy::too_many_arguments)]
    fn sync_entity_action(
        &self,
        table: &str,
        db_table: &str,
        key: &str,
        updated_at: i64,
        device_id: &str,
        fallback_device: &str,
        policy: ConflictPolicy,
        conflicts: &mut Vec<TransferConflict>,
    ) -> Result<TransferAction, String> {
        validate_sync_table(table, db_table)?;
        if !self.sync_columns {
            return match table {
                "store" => {
                    self.singleton_action("SELECT 1 FROM store_settings WHERE id = 1", policy)
                }
                _ => self.key_action(
                    if table == "catalog" {
                        "SELECT 1 FROM catalog_products WHERE id = ?1"
                    } else {
                        "SELECT 1 FROM payment_methods WHERE id = ?1"
                    },
                    key,
                    policy,
                ),
            };
        }

        let row = self.row_version_for_table(table, key)?;
        let row_exists = row.is_some();
        let tombstone = self.tombstone_version(table, key)?;
        let effective = latest_version(row, tombstone);
        let remote = incoming_version(updated_at, device_id, fallback_device);

        match policy {
            ConflictPolicy::SkipExisting => Ok(if row_exists || effective.is_some() {
                TransferAction::Skip
            } else {
                TransferAction::Insert
            }),
            ConflictPolicy::ReplaceAll => Ok(if row_exists || effective.is_some() {
                TransferAction::Replace
            } else {
                TransferAction::Insert
            }),
            ConflictPolicy::UpdateIfNewer => match &effective {
                None => Ok(TransferAction::Insert),
                Some(local_version) => {
                    let winner = compare_versions(local_version, &remote);
                    record_conflict(conflicts, table, key, local_version, &remote, winner);
                    Ok(if winner == Ordering::Less {
                        TransferAction::Replace
                    } else {
                        TransferAction::Skip
                    })
                }
            },
        }
    }

    /// Action for an incoming tombstone. A newer tombstone deletes the row;
    /// a newer local row wins and the stale tombstone is skipped.
    fn tombstone_action(
        &self,
        tombstone: &TransferTombstone,
        policy: ConflictPolicy,
        fallback_device: &str,
        conflicts: &mut Vec<TransferConflict>,
    ) -> Result<TransferAction, String> {
        if !self.sync_columns {
            return Err("database belum mendukung sinkronisasi tombstone".to_string());
        }
        if tombstone.table == "store" && tombstone.key != "1" {
            return Err("kunci tombstone toko harus 1".to_string());
        }
        let row = self.row_version_for_table(&tombstone.table, &tombstone.key)?;
        let row_exists = row.is_some();
        let existing_tombstone = self.tombstone_version(&tombstone.table, &tombstone.key)?;
        let tombstone_exists = existing_tombstone.is_some();
        let effective = latest_version(row, existing_tombstone);
        let remote = incoming_version(tombstone.deleted_at, &tombstone.device_id, fallback_device);

        let action = match policy {
            ConflictPolicy::SkipExisting => {
                if row_exists || tombstone_exists {
                    TransferAction::Skip
                } else {
                    TransferAction::Insert
                }
            }
            ConflictPolicy::ReplaceAll => {
                if row_exists {
                    TransferAction::Delete
                } else if tombstone_exists {
                    TransferAction::Replace
                } else {
                    TransferAction::Insert
                }
            }
            ConflictPolicy::UpdateIfNewer => match &effective {
                None => TransferAction::Insert,
                Some(local_version) => {
                    let winner = compare_versions(local_version, &remote);
                    record_conflict(
                        conflicts,
                        &tombstone.table,
                        &tombstone.key,
                        local_version,
                        &remote,
                        winner,
                    );
                    if winner == Ordering::Less {
                        if row_exists {
                            TransferAction::Delete
                        } else if tombstone_exists {
                            TransferAction::Replace
                        } else {
                            TransferAction::Insert
                        }
                    } else {
                        TransferAction::Skip
                    }
                }
            },
        };
        Ok(action)
    }

    fn row_version_for_table(&self, table: &str, key: &str) -> Result<Option<SyncVersion>, String> {
        if table == "purchases" && !self.purchase_columns {
            return Err("database belum mendukung pembelian".to_string());
        }
        let sql = match table {
            "orders" => "SELECT updated_at, updated_by FROM orders WHERE uid = ?1",
            "purchases" => "SELECT updated_at, updated_by FROM purchases WHERE uid = ?1",
            "catalog" => "SELECT updated_at, updated_by FROM catalog_products WHERE id = ?1",
            "payment_methods" => "SELECT updated_at, updated_by FROM payment_methods WHERE id = ?1",
            "store" => "SELECT updated_at, updated_by FROM store_settings WHERE id = 1",
            other => return Err(format!("tabel sinkronisasi tidak dikenal: {other}")),
        };
        if table == "store" {
            if key != "1" {
                return Ok(None);
            }
            self.existing_version(sql, [])
        } else {
            self.existing_version(sql, rusqlite::params![key])
        }
    }

    fn tombstone_version(&self, table: &str, key: &str) -> Result<Option<SyncVersion>, String> {
        if !self.sync_columns {
            return Ok(None);
        }
        self.existing_version(
            "SELECT deleted_at, device_id FROM sync_tombstones \
             WHERE table_name = ?1 AND row_key = ?2",
            rusqlite::params![table, key],
        )
    }

    fn existing_order_row(&self, uid: &str) -> Result<Option<(i64, i64, String)>, String> {
        use rusqlite::OptionalExtension;
        self.connection
            .query_row(
                "SELECT id, updated_at, updated_by FROM orders WHERE uid = ?1",
                rusqlite::params![uid],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .optional()
            .map_err(|error| format!("database tidak bisa dibaca: {error}"))
    }

    fn existing_purchase_row(&self, uid: &str) -> Result<Option<(i64, i64, String)>, String> {
        use rusqlite::OptionalExtension;
        self.connection
            .query_row(
                "SELECT id, updated_at, updated_by FROM purchases WHERE uid = ?1",
                rusqlite::params![uid],
                |row| Ok((row.get(0)?, row.get(1)?, row.get(2)?)),
            )
            .optional()
            .map_err(|error| format!("database tidak bisa dibaca: {error}"))
    }

    fn existing_version(
        &self,
        sql: &str,
        params: impl rusqlite::Params,
    ) -> Result<Option<SyncVersion>, String> {
        use rusqlite::OptionalExtension;
        self.connection
            .query_row(sql, params, |row| Ok((row.get(0)?, row.get(1)?)))
            .optional()
            .map_err(|error| format!("database tidak bisa dibaca: {error}"))
    }

    /// Cameras compare `(updated_at, device_id)` like the sync tables.
    ///
    /// `camera_profiles.device_id` is nullable, so an empty value stands in for
    /// "unknown author" and the file's meta device id is used instead.
    fn camera_action(
        &self,
        camera: &TransferCameraProfile,
        policy: ConflictPolicy,
        fallback_device: &str,
    ) -> Result<TransferAction, String> {
        use rusqlite::OptionalExtension;
        let existing: Option<(i64, Option<String>)> = self
            .connection
            .query_row(
                "SELECT updated_at, device_id FROM camera_profiles WHERE id = ?1",
                rusqlite::params![camera.id],
                |row| Ok((row.get(0)?, row.get(1)?)),
            )
            .optional()
            .map_err(|error| format!("database tidak bisa dibaca: {error}"))?;
        let local = existing.as_ref().map(|(updated_at, device)| {
            let device = device.as_deref().filter(|value| !value.is_empty());
            incoming_version(
                *updated_at,
                device.unwrap_or(fallback_device),
                fallback_device,
            )
        });
        let remote = incoming_version(
            camera.updated_at,
            camera.device_id.as_deref().unwrap_or_default(),
            fallback_device,
        );
        Ok(match (local, policy) {
            (None, _) => TransferAction::Insert,
            (Some(_), ConflictPolicy::SkipExisting) => TransferAction::Skip,
            (Some(local), ConflictPolicy::UpdateIfNewer)
                if compare_versions(&local, &remote) != Ordering::Less =>
            {
                TransferAction::Skip
            }
            (Some(_), _) => TransferAction::Replace,
        })
    }

    /// Revisions are append-only: an existing `(camera_id, revision)` is kept.
    fn revision_action(
        &self,
        revision: &TransferTableRevision,
        _policy: ConflictPolicy,
    ) -> Result<TransferAction, String> {
        let exists = self.exists(
            "SELECT 1 FROM table_config_revisions WHERE camera_id = ?1 AND revision = ?2",
            rusqlite::params![revision.camera_id, revision.revision],
        )?;
        Ok(if exists {
            TransferAction::Skip
        } else {
            TransferAction::Insert
        })
    }

    fn exists(&self, sql: &str, params: impl rusqlite::Params) -> Result<bool, String> {
        Ok(self.existing::<i64>(sql, params)?.is_some())
    }

    fn existing<T: rusqlite::types::FromSql>(
        &self,
        sql: &str,
        params: impl rusqlite::Params,
    ) -> Result<Option<T>, String> {
        use rusqlite::OptionalExtension;
        self.connection
            .query_row(sql, params, |row| row.get(0))
            .optional()
            .map_err(|error| format!("database tidak bisa dibaca: {error}"))
    }
}

fn validate_sync_table(table: &str, db_table: &str) -> Result<(), String> {
    let valid = matches!(
        (table, db_table),
        ("catalog", "catalog_products")
            | ("purchases", "purchases")
            | ("payment_methods", "payment_methods")
            | ("store", "store_settings")
    );
    if valid {
        Ok(())
    } else {
        Err(format!(
            "tabel sinkronisasi tidak dikenal: {table}/{db_table}"
        ))
    }
}

fn incoming_version(updated_at: i64, device_id: &str, fallback_device: &str) -> SyncVersion {
    let device = if device_id.is_empty() {
        fallback_device
    } else {
        device_id
    };
    (updated_at, device.to_string())
}

fn latest_version(left: Option<SyncVersion>, right: Option<SyncVersion>) -> Option<SyncVersion> {
    match (left, right) {
        (None, value) | (value, None) => value,
        (Some(left), Some(right)) => {
            if compare_versions(&left, &right) == Ordering::Less {
                Some(right)
            } else {
                Some(left)
            }
        }
    }
}

/// Ordering of `(updated_at, device_id)`: a positive result means `left` is
/// newer. Device ids are the deterministic tie-breaker for equal millis.
fn compare_versions(left: &SyncVersion, right: &SyncVersion) -> Ordering {
    left.0.cmp(&right.0).then_with(|| left.1.cmp(&right.1))
}

fn record_conflict(
    conflicts: &mut Vec<TransferConflict>,
    table: &str,
    key: &str,
    local: &SyncVersion,
    remote: &SyncVersion,
    ordering: Ordering,
) {
    if local == remote {
        return;
    }
    conflicts.push(TransferConflict {
        table: table.to_string(),
        row_key: key.to_string(),
        local_updated_at: local.0,
        remote_updated_at: remote.0,
        remote_device_id: remote.1.clone(),
        winner: if ordering == Ordering::Less {
            ConflictWinner::Remote
        } else {
            ConflictWinner::Local
        },
    });
}

fn rewrite_order_id(order: &mut TransferOrder, id: i64) {
    order.id = id;
    for item in &mut order.items {
        item.order_id = id;
    }
}
