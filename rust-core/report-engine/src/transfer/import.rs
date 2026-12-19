//! Import of a JSONL backup: parse, validate, preview, and batch.
//!
//! Rust alone decides what happens to each row; the caller only writes the
//! batches it receives and acknowledges them. The database is opened
//! read-only, exactly like the report reader, so this module can never write
//! or migrate it. Memory stays bounded: the file bytes (or the cache path they
//! were spooled to) plus one action byte per line, and one batch of parsed rows
//! at a time.

use std::collections::HashSet;
use std::io::Read;
use std::path::Path;

use rusqlite::Connection;

use crate::db::open_read_only;

use super::base64::decode as decode_base64;
use super::error::TransferError;
use super::json::{self, JsonValue};
use super::model::{
    ConflictPolicy, TransferAction, TransferBatch, TransferCameraProfile, TransferCatalogMeta,
    TransferCatalogProduct, TransferCounts, TransferDeviceSettings, TransferEntry,
    TransferLineError, TransferOrder, TransferOrderItem, TransferPaymentMethod,
    TransferPaymentMethodMeta, TransferPreview, TransferRow, TransferScope, TransferStoreSettings,
    TransferSummary, TransferTableRevision,
};
use super::{FORMAT_NAME, FORMAT_VERSION};

/// Errors listed in a preview; the rest is only counted.
pub const MAX_REPORTED_ERRORS: u32 = 100;
/// Largest file accepted, matching the plan (2 GB).
pub const MAX_IMPORT_BYTES: u64 = 2 * 1024 * 1024 * 1024;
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
/// Largest accepted quantity; the order screen keeps `qty` in `0..=MAX_QTY`.
const MAX_QTY: i64 = 999;

/// Action byte of one line: none (meta) or a decided outcome.
const ACTION_NONE: u8 = 0;
const ACTION_INSERT: u8 = 1;
const ACTION_REPLACE: u8 = 2;
const ACTION_ERROR: u8 = 3;
const ACTION_SKIP: u8 = 4;

/// Header values of the meta line.
#[derive(Debug, Clone, Default)]
struct Meta {
    version: u32,
    db_schema: i32,
    app_version: String,
    exported_at: String,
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
    errors: Vec<TransferLineError>,
    total_errors: u32,
    counts: TransferCounts,
    orders: u32,
    items: u32,
    catalog: u32,
    payment_methods: u32,
    has_store: bool,
    policy: Option<ConflictPolicy>,
    cursor: usize,
    /// Actions of the last batch handed out, cleared by `acknowledge`.
    last_batch: Vec<TransferAction>,
    /// Rows parsed at preview time, so `next_batch` never re-reads the file.
    values: Vec<LineValue>,
    summary: TransferSummary,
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

    fn from_source(source: Source) -> Result<Self, TransferError> {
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
            exported_at: meta_value
                .get("exported_at")
                .and_then(JsonValue::as_str)
                .unwrap_or_default()
                .to_string(),
            scope,
        };
        Ok(Self {
            actions: vec![ACTION_NONE; starts.len()],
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
            catalog: 0,
            payment_methods: 0,
            has_store: false,
            policy: None,
            cursor: 1,
            last_batch: Vec::new(),
            summary: TransferSummary::default(),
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
        self.catalog = 0;
        self.payment_methods = 0;
        self.has_store = false;
        let mut seen_orders: HashSet<i64> = HashSet::new();
        let mut seen_catalog: HashSet<String> = HashSet::new();
        let mut seen_payment: HashSet<String> = HashSet::new();
        let mut seen_singletons: HashSet<&'static str> = HashSet::new();
        let lookups = Lookups::new(&connection)?;
        for index in 1..self.starts.len() - 1 {
            let text = self.text(index)?;
            let line_number = u32::try_from(index + 1).unwrap_or(u32::MAX);
            match parse_line(&text, &self.meta) {
                Ok(row) => {
                    self.values[index] = LineValue::Row(Box::new(row.clone()));
                    let decision = match &row {
                        TransferRow::Order(order) => {
                            self.orders = self.orders.saturating_add(1);
                            self.items = self.items.saturating_add(order.items.len() as u32);
                            if order.id <= 0 {
                                Err("id pesanan harus lebih dari 0".to_string())
                            } else if !seen_orders.insert(order.id) {
                                Err(format!("pesanan {} muncul dua kali", order.id))
                            } else {
                                lookups.order_action(order, policy)
                            }
                        }
                        TransferRow::CatalogProduct(product) => {
                            self.catalog = self.catalog.saturating_add(1);
                            if product.name.chars().count() > MAX_NAME_CHARS {
                                Err("nama produk maksimal 200 karakter".to_string())
                            } else if !seen_catalog.insert(product.id.clone()) {
                                Err(format!("produk {} muncul dua kali", product.id))
                            } else {
                                lookups.key_action(
                                    "SELECT 1 FROM catalog_products WHERE id = ?1",
                                    &product.id,
                                    policy,
                                )
                            }
                        }
                        TransferRow::CatalogMeta(_) => {
                            if !seen_singletons.insert("catalog_meta") {
                                Err("penanda katalog muncul dua kali".to_string())
                            } else {
                                lookups.singleton_action(
                                    "SELECT 1 FROM catalog_meta WHERE id = 1",
                                    policy,
                                )
                            }
                        }
                        TransferRow::PaymentMethod(method) => {
                            self.payment_methods = self.payment_methods.saturating_add(1);
                            if method.name.chars().count() > MAX_PAYMENT_NAME_CHARS {
                                Err("nama metode bayar maksimal 64 karakter".to_string())
                            } else if !seen_payment.insert(method.id.clone()) {
                                Err(format!("metode bayar {} muncul dua kali", method.id))
                            } else {
                                lookups.key_action(
                                    "SELECT 1 FROM payment_methods WHERE id = ?1",
                                    &method.id,
                                    policy,
                                )
                            }
                        }
                        TransferRow::PaymentMethodMeta(_) => {
                            if !seen_singletons.insert("payment_method_meta") {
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
                            } else if !seen_singletons.insert("store") {
                                Err("setelan toko muncul dua kali".to_string())
                            } else {
                                lookups.singleton_action(
                                    "SELECT 1 FROM store_settings WHERE id = 1",
                                    policy,
                                )
                            }
                        }
                        TransferRow::DeviceSettings(_) => {
                            if !seen_singletons.insert("device") {
                                Err("setelan perangkat muncul dua kali".to_string())
                            } else {
                                lookups.singleton_action(
                                    "SELECT 1 FROM device_settings WHERE id = 1",
                                    policy,
                                )
                            }
                        }
                        TransferRow::CameraProfile(camera) => lookups.camera_action(camera, policy),
                        TransferRow::TableRevision(revision) => {
                            lookups.revision_action(revision, policy)
                        }
                    };
                    match decision {
                        Ok(TransferAction::Insert) => {
                            self.actions[index] = ACTION_INSERT;
                            self.counts.insert = self.counts.insert.saturating_add(1);
                        }
                        Ok(TransferAction::Replace) => {
                            self.actions[index] = ACTION_REPLACE;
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
        // Every line is parsed now; release the file (and its spool copy).
        self.source = None;
        Ok(TransferPreview {
            counts: self.counts.clone(),
            scope: self.meta.scope.clone(),
            orders: self.orders,
            items: self.items,
            catalog: self.catalog,
            payment_methods: self.payment_methods,
            has_store: self.has_store,
            errors: self.errors.clone(),
            errors_truncated: self.total_errors > self.errors.len() as u32,
            version: self.meta.version,
            db_schema: self.meta.db_schema,
            app_version: self.meta.app_version.clone(),
            exported_at: self.meta.exported_at.clone(),
        })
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
        if self.cursor >= self.starts.len() - 1 {
            return Ok(None);
        }
        let limit = max_rows.max(1) as usize;
        let mut entries = Vec::new();
        let mut skipped = 0u32;
        let mut last_line = 0u32;
        while self.cursor < self.starts.len() - 1 && entries.len() < limit {
            let index = self.cursor;
            self.cursor += 1;
            last_line = u32::try_from(index + 1).unwrap_or(u32::MAX);
            match self.actions[index] {
                ACTION_SKIP => skipped = skipped.saturating_add(1),
                ACTION_INSERT | ACTION_REPLACE => {
                    let action = if self.actions[index] == ACTION_INSERT {
                        TransferAction::Insert
                    } else {
                        TransferAction::Replace
                    };
                    let Some(LineValue::Row(row)) = self.values.get(index).cloned() else {
                        return Err(TransferError::InvalidState {
                            reason: format!("baris {} belum divalidasi", index + 1),
                        });
                    };
                    entries.push(TransferEntry { action, row: *row });
                }
                _ => {}
            }
        }
        let finished = self.cursor >= self.starts.len() - 1;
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
                TransferAction::Replace => {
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

/// Parses and validates one payload line into its database row.
fn parse_line(text: &str, meta: &Meta) -> Result<TransferRow, String> {
    let value = json::parse(text).map_err(|error| format!("JSON tidak valid: {error}"))?;
    let kind = value
        .get("type")
        .and_then(JsonValue::as_str)
        .ok_or_else(|| "baris tanpa tipe".to_string())?;
    let row = value
        .get("row")
        .ok_or_else(|| "baris tanpa data".to_string())?;
    match kind {
        "store" => Ok(TransferRow::StoreSettings(parse_store(row, meta)?)),
        "catalog" => Ok(TransferRow::CatalogProduct(parse_catalog(row)?)),
        "catalog_meta" => Ok(TransferRow::CatalogMeta(TransferCatalogMeta {
            id: required_i64(row, "id")?,
            seeded: required_bool(row, "seeded")?,
        })),
        "payment_method" => Ok(TransferRow::PaymentMethod(TransferPaymentMethod {
            id: required_string(row, "id")?,
            name: required_string(row, "name")?,
            position: required_i64(row, "position")?,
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
            let mut order = parse_order(row)?;
            let items = value
                .get("items")
                .and_then(JsonValue::as_array)
                .ok_or_else(|| "pesanan tanpa daftar item".to_string())?;
            for item in items {
                order.items.push(parse_item(item, order.id)?);
            }
            Ok(TransferRow::Order(order))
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
    })
}

fn parse_catalog(row: &JsonValue) -> Result<TransferCatalogProduct, String> {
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

fn parse_order(row: &JsonValue) -> Result<TransferOrder, String> {
    Ok(TransferOrder {
        id: required_i64(row, "id")?,
        customer_name: required_string(row, "customer_name")?,
        customer_phone: required_string(row, "customer_phone")?,
        date_text: required_string(row, "date_text")?,
        mode: required_string(row, "mode")?,
        payment_method: required_string(row, "payment_method")?,
        instructions: required_string(row, "instructions")?,
        discount_idr: required_string(row, "discount_idr")?,
        shipping_idr: required_string(row, "shipping_idr")?,
        tax_percent: required_string(row, "tax_percent")?,
        custom_charge_amount: required_string(row, "custom_charge_amount")?,
        custom_charge_desc: required_string(row, "custom_charge_desc")?,
        grand_total: required_range(row, "grand_total", 0, i64::MAX)?,
        created_at: required_i64(row, "created_at")?,
        updated_at: required_i64(row, "updated_at")?,
        items: Vec::new(),
    })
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
}

impl<'a> Lookups<'a> {
    fn new(connection: &'a Connection) -> Result<Self, TransferError> {
        Ok(Self { connection })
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

    /// Cameras compare `updated_at` like orders.
    fn camera_action(
        &self,
        camera: &TransferCameraProfile,
        policy: ConflictPolicy,
    ) -> Result<TransferAction, String> {
        let existing = self.existing(
            "SELECT updated_at FROM camera_profiles WHERE id = ?1",
            rusqlite::params![camera.id],
        )?;
        Ok(match (existing, policy) {
            (None, _) => TransferAction::Insert,
            (Some(_), ConflictPolicy::SkipExisting) => TransferAction::Skip,
            (Some(updated_at), ConflictPolicy::UpdateIfNewer)
                if camera.updated_at <= updated_at =>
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
