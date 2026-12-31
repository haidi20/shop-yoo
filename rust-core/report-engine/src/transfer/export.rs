//! Export of the warung data from the read-only Room database.
//!
//! Nothing here writes to the database: it is opened exactly like the report
//! reader (`SQLITE_OPEN_READ_ONLY`, `user_version` check, keyset pages), and
//! only the output file receives bytes. JSONL is the canonical backup; CSV is
//! a human-readable view that cannot be imported back.

use std::collections::{BTreeMap, HashMap};
use std::io::Write;
use std::path::Path;

use chrono::{DateTime, Utc};
use chrono_tz::Tz;
use rusqlite::Connection;

use crate::cancel::CancelToken;
use crate::db::{check_range, map_sql_error, open_read_only, MAX_PAGES, PAGE_SIZE};
use crate::period::{parse_zone, period_bounds};

use super::base64::encode as base64;
use super::error::TransferError;
use super::json::write_string;
use super::model::{
    ChangeExportOptions, ExportOptions, ExportPreview, ExportSummary, TransferCameraProfile,
    TransferCatalogMeta, TransferCatalogProduct, TransferDeviceSettings, TransferOrder,
    TransferOrderItem, TransferPaymentMethod, TransferPaymentMethodMeta, TransferPurchase,
    TransferPurchaseItem, TransferStoreSettings, TransferTableRevision, TransferTombstone,
};
use super::sha256::Sha256;
use super::{FORMAT_NAME, FORMAT_VERSION};

/// Exports the selected package to `out`, streaming rows from the database.
pub fn export_data(
    options: &ExportOptions,
    out: &mut dyn Write,
    cancel: &CancelToken,
) -> Result<ExportSummary, TransferError> {
    if cancel.is_cancelled() {
        return Err(TransferError::Cancelled);
    }
    let zone = parse_zone(&options.period.zone_id)?;
    let bounds = period_bounds(&options.period)?;
    check_range(&bounds)?;
    let connection = open_read_only(Path::new(&options.db_path))?;
    if cancel.is_cancelled() {
        return Err(TransferError::Cancelled);
    }
    let schema = schema_version(&connection);
    let sync = schema >= 18;
    let purchases_enabled = schema >= 19;
    if !options.jsonl {
        return write_csv(
            out,
            &connection,
            &bounds,
            zone,
            &options.hidden_product_ids,
            sync,
            cancel,
        );
    }
    let store = read_store_settings(&connection, options.include_logo, sync)?;
    let catalog_meta = read_catalog_meta(&connection)?;
    let payment_meta = read_payment_meta(&connection)?;
    let catalog = read_catalog(&connection, sync, purchases_enabled)?;
    let payment_methods = read_payment_methods(&connection, sync)?;
    let (purchases, purchase_items) = if purchases_enabled {
        read_purchases(&connection)?
    } else {
        (Vec::new(), Vec::new())
    };
    let device = if options.include_device_settings {
        read_device_settings(&connection)?
    } else {
        None
    };
    let (cameras, revisions) = if options.include_camera_config {
        (read_cameras(&connection)?, read_revisions(&connection)?)
    } else {
        (Vec::new(), Vec::new())
    };
    // Only deletions from this same window travel with it: a tombstone from
    // another period would delete rows this file never looked at. The full
    // snapshot path (`export_changes` with `since == 0`) still carries all.
    let tombstones = if sync {
        read_tombstones_in_window(&connection, bounds.start_millis, bounds.end_millis)?
    } else {
        Vec::new()
    };
    write_jsonl(
        out,
        options,
        &connection,
        &bounds,
        sync,
        store,
        catalog_meta,
        payment_meta,
        catalog,
        payment_methods,
        purchases,
        purchase_items,
        device,
        cameras,
        revisions,
        tombstones,
        cancel,
    )
}

/// Exports incremental sync rows (or a full snapshot when `since_millis == 0`).
///
/// The file is the same JSONL v3 format as a normal backup, so an incoming
/// change file can be validated and previewed by [`super::ImportSession`].
pub fn export_changes(
    options: &ChangeExportOptions,
    out: &mut dyn Write,
    cancel: &CancelToken,
) -> Result<ExportSummary, TransferError> {
    if cancel.is_cancelled() {
        return Err(TransferError::Cancelled);
    }
    let connection = open_read_only(Path::new(&options.db_path))?;
    let version = schema_version(&connection);
    if version < 18 {
        return Err(TransferError::UnsupportedSchema { found: version });
    }
    let since = options.since_millis.max(0);
    let store =
        read_store_settings_since(&connection, options.include_logo, since, &options.device_id)?;
    // The seeded markers are only needed by a full snapshot. Sending them in
    // every incremental file would make an otherwise empty push look non-empty.
    let (catalog_meta, payment_meta) = if since == 0 {
        (
            read_catalog_meta(&connection)?,
            read_payment_meta(&connection)?,
        )
    } else {
        (None, None)
    };
    let purchases_enabled = version >= 19;
    let catalog = read_catalog_since(&connection, since, &options.device_id, purchases_enabled)?;
    let payment_methods = read_payment_methods_since(&connection, since, &options.device_id)?;
    let (purchases, purchase_items) = if purchases_enabled {
        read_purchases_since(&connection, since, &options.device_id)?
    } else {
        (Vec::new(), Vec::new())
    };
    let (cameras, revisions) = if options.include_camera_config {
        (read_cameras(&connection)?, read_revisions(&connection)?)
    } else {
        (Vec::new(), Vec::new())
    };
    let tombstones = read_tombstones(&connection, since, &options.device_id)?;
    let mut orders = read_orders_since(&connection, since, &options.device_id)?;
    if cancel.is_cancelled() {
        return Err(TransferError::Cancelled);
    }
    let order_count = orders.len() as u32;
    write_jsonl_changes(
        out,
        options,
        store,
        catalog_meta,
        payment_meta,
        catalog,
        payment_methods,
        purchases,
        purchase_items,
        cameras,
        revisions,
        std::mem::take(&mut orders),
        tombstones,
        cancel,
    )
    .map(|mut summary| {
        summary.orders = order_count;
        summary
    })
}

fn schema_version(connection: &Connection) -> i32 {
    connection
        .query_row("PRAGMA user_version", [], |row| row.get(0))
        .unwrap_or(0)
}

/// Counts what would be exported, for the preview text in the sheet.
pub fn preview_export(options: &ExportOptions) -> Result<ExportPreview, TransferError> {
    let bounds = period_bounds(&options.period)?;
    check_range(&bounds)?;
    let connection = open_read_only(Path::new(&options.db_path))?;
    let (orders, items) = count_orders(&connection, bounds.start_millis, bounds.end_millis)?;
    let products: i64 = connection
        .query_row(
            "SELECT COUNT(DISTINCT product_id) FROM order_items WHERE order_id IN \
             (SELECT id FROM orders WHERE created_at >= ?1 AND created_at < ?2)",
            rusqlite::params![bounds.start_millis, bounds.end_millis],
            |row| row.get(0),
        )
        .map_err(map_sql_error)?;
    let purchases: i64 = if schema_version(&connection) >= 19 {
        connection
            .query_row("SELECT COUNT(*) FROM purchases", [], |row| row.get(0))
            .map_err(map_sql_error)?
    } else {
        0
    };
    // Roughly the JSONL size: one order plus its lines, and one purchase.
    let estimated_bytes =
        (orders as u64) * 320 + (items as u64) * 130 + (purchases as u64) * 330 + 4_096;
    Ok(ExportPreview {
        orders: u32::try_from(orders).unwrap_or(u32::MAX),
        items: u32::try_from(items).unwrap_or(u32::MAX),
        products: u32::try_from(products).unwrap_or(u32::MAX),
        purchases: u32::try_from(purchases).unwrap_or(u32::MAX),
        estimated_bytes,
    })
}

fn count_orders(
    connection: &Connection,
    start: i64,
    end: i64,
) -> Result<(i64, i64), TransferError> {
    let orders: i64 = connection
        .query_row(
            "SELECT COUNT(*) FROM orders WHERE created_at >= ?1 AND created_at < ?2",
            rusqlite::params![start, end],
            |row| row.get(0),
        )
        .map_err(map_sql_error)?;
    let items: i64 = connection
        .query_row(
            "SELECT COUNT(*) FROM order_items WHERE order_id IN \
             (SELECT id FROM orders WHERE created_at >= ?1 AND created_at < ?2)",
            rusqlite::params![start, end],
            |row| row.get(0),
        )
        .map_err(map_sql_error)?;
    Ok((orders, items))
}

fn read_optional<T, F>(
    connection: &Connection,
    sql: &str,
    map: F,
) -> Result<Option<T>, TransferError>
where
    F: FnOnce(&rusqlite::Row<'_>) -> rusqlite::Result<T>,
{
    // A one-row read: cached so the same lookup is reused across exports.
    let mut statement = connection.prepare_cached(sql).map_err(map_sql_error)?;
    let mut rows = statement.query([]).map_err(map_sql_error)?;
    match rows.next().map_err(map_sql_error)? {
        Some(row) => map(row)
            .map(Some)
            .map_err(|error| TransferError::from(map_sql_error(error))),
        None => Ok(None),
    }
}

fn read_store_settings(
    connection: &Connection,
    include_logo: bool,
    sync: bool,
) -> Result<Option<TransferStoreSettings>, TransferError> {
    let sync_columns = if sync {
        "updated_at, updated_by"
    } else {
        "0, ''"
    };
    let logo_column = if include_logo { "logo" } else { "NULL" };
    let sql = format!(
        "SELECT id, name, phone, tiktok, show_phone, show_tiktok, time_zone, {logo_column}, \
         show_logo, {sync_columns} FROM store_settings WHERE id = 1"
    );
    read_optional(connection, &sql, |row| {
        Ok(TransferStoreSettings {
            id: row.get(0)?,
            name: row.get(1)?,
            phone: row.get(2)?,
            tiktok: row.get(3)?,
            show_phone: row.get(4)?,
            show_tiktok: row.get(5)?,
            time_zone: row.get(6)?,
            logo: row.get(7)?,
            show_logo: row.get(8)?,
            updated_at: row.get(9)?,
            device_id: row.get(10)?,
        })
    })
}

fn read_store_settings_since(
    connection: &Connection,
    include_logo: bool,
    since: i64,
    device_id: &str,
) -> Result<Option<TransferStoreSettings>, TransferError> {
    let logo_column = if include_logo { "logo" } else { "NULL" };
    let sql = format!(
        "SELECT id, name, phone, tiktok, show_phone, show_tiktok, time_zone, {logo_column}, \
         show_logo, updated_at, updated_by FROM store_settings \
         WHERE id = 1 AND updated_at >= ?1 \
           AND (?1 = 0 OR updated_by = '' OR updated_by = ?2)"
    );
    let mut statement = connection.prepare_cached(&sql).map_err(map_sql_error)?;
    let mut rows = statement
        .query(rusqlite::params![since, device_id])
        .map_err(map_sql_error)?;
    match rows.next().map_err(map_sql_error)? {
        Some(row) => Ok(Some(
            (|| -> rusqlite::Result<TransferStoreSettings> {
                Ok(TransferStoreSettings {
                    id: row.get(0)?,
                    name: row.get(1)?,
                    phone: row.get(2)?,
                    tiktok: row.get(3)?,
                    show_phone: row.get(4)?,
                    show_tiktok: row.get(5)?,
                    time_zone: row.get(6)?,
                    logo: row.get(7)?,
                    show_logo: row.get(8)?,
                    updated_at: row.get(9)?,
                    device_id: row.get(10)?,
                })
            })()
            .map_err(|error| TransferError::from(map_sql_error(error)))?,
        )),
        None => Ok(None),
    }
}

fn read_catalog_meta(
    connection: &Connection,
) -> Result<Option<TransferCatalogMeta>, TransferError> {
    read_optional(
        connection,
        "SELECT id, seeded FROM catalog_meta WHERE id = 1",
        |row| {
            Ok(TransferCatalogMeta {
                id: row.get(0)?,
                seeded: row.get(1)?,
            })
        },
    )
}

fn read_payment_meta(
    connection: &Connection,
) -> Result<Option<TransferPaymentMethodMeta>, TransferError> {
    read_optional(
        connection,
        "SELECT id, seeded FROM payment_method_meta WHERE id = 1",
        |row| {
            Ok(TransferPaymentMethodMeta {
                id: row.get(0)?,
                seeded: row.get(1)?,
            })
        },
    )
}

fn read_catalog(
    connection: &Connection,
    sync: bool,
    purchase_columns: bool,
) -> Result<Vec<TransferCatalogProduct>, TransferError> {
    let sync_columns = if sync {
        "updated_at, updated_by"
    } else {
        "0, ''"
    };
    let purchase_columns = if purchase_columns {
        "visible_in_order, purchase_unit"
    } else {
        "1 AS visible_in_order, 'pcs' AS purchase_unit"
    };
    let sql = format!(
        "SELECT id, name, subtitle, price, badge_label, badge_color1, badge_color2, \
         position, show_in_report, {purchase_columns}, {sync_columns} \
         FROM catalog_products ORDER BY position, name, id"
    );
    let mut statement = connection.prepare(&sql).map_err(map_sql_error)?;
    let rows = statement
        .query_map([], |row| {
            Ok(TransferCatalogProduct {
                id: row.get(0)?,
                name: row.get(1)?,
                subtitle: row.get(2)?,
                price: row.get(3)?,
                badge_label: row.get(4)?,
                badge_color1: row.get(5)?,
                badge_color2: row.get(6)?,
                position: row.get(7)?,
                show_in_report: row.get(8)?,
                visible_in_order: row.get(9)?,
                purchase_unit: row.get(10)?,
                updated_at: row.get(11)?,
                device_id: row.get(12)?,
            })
        })
        .map_err(map_sql_error)?;
    rows.collect::<Result<_, _>>()
        .map_err(|error| TransferError::from(map_sql_error(error)))
}

fn read_catalog_since(
    connection: &Connection,
    since: i64,
    device_id: &str,
    purchase_columns: bool,
) -> Result<Vec<TransferCatalogProduct>, TransferError> {
    let purchase_columns = if purchase_columns {
        "visible_in_order, purchase_unit"
    } else {
        "1 AS visible_in_order, 'pcs' AS purchase_unit"
    };
    let sql = format!(
        "SELECT id, name, subtitle, price, badge_label, badge_color1, badge_color2, \
         position, show_in_report, {purchase_columns}, updated_at, updated_by \
         FROM catalog_products \
         WHERE updated_at >= ?1 \
           AND (?1 = 0 OR updated_by = '' OR updated_by = ?2) \
         ORDER BY updated_at, id"
    );
    let mut statement = connection.prepare(&sql).map_err(map_sql_error)?;
    let rows = statement
        .query_map(rusqlite::params![since, device_id], |row| {
            Ok(TransferCatalogProduct {
                id: row.get(0)?,
                name: row.get(1)?,
                subtitle: row.get(2)?,
                price: row.get(3)?,
                badge_label: row.get(4)?,
                badge_color1: row.get(5)?,
                badge_color2: row.get(6)?,
                position: row.get(7)?,
                show_in_report: row.get(8)?,
                visible_in_order: row.get(9)?,
                purchase_unit: row.get(10)?,
                updated_at: row.get(11)?,
                device_id: row.get(12)?,
            })
        })
        .map_err(map_sql_error)?;
    rows.collect::<Result<_, _>>()
        .map_err(|error| TransferError::from(map_sql_error(error)))
}

fn read_payment_methods(
    connection: &Connection,
    sync: bool,
) -> Result<Vec<TransferPaymentMethod>, TransferError> {
    let sync_columns = if sync {
        "updated_at, updated_by"
    } else {
        "0, ''"
    };
    let sql = format!(
        "SELECT id, name, position, {sync_columns} \
         FROM payment_methods ORDER BY position, name, id"
    );
    let mut statement = connection.prepare(&sql).map_err(map_sql_error)?;
    let rows = statement
        .query_map([], |row| {
            Ok(TransferPaymentMethod {
                id: row.get(0)?,
                name: row.get(1)?,
                position: row.get(2)?,
                updated_at: row.get(3)?,
                device_id: row.get(4)?,
            })
        })
        .map_err(map_sql_error)?;
    rows.collect::<Result<_, _>>()
        .map_err(|error| TransferError::from(map_sql_error(error)))
}

fn read_payment_methods_since(
    connection: &Connection,
    since: i64,
    device_id: &str,
) -> Result<Vec<TransferPaymentMethod>, TransferError> {
    let mut statement = connection
        .prepare(
            "SELECT id, name, position, updated_at, updated_by FROM payment_methods \
             WHERE updated_at >= ?1 \
               AND (?1 = 0 OR updated_by = '' OR updated_by = ?2) \
             ORDER BY updated_at, id",
        )
        .map_err(map_sql_error)?;
    let rows = statement
        .query_map(rusqlite::params![since, device_id], |row| {
            Ok(TransferPaymentMethod {
                id: row.get(0)?,
                name: row.get(1)?,
                position: row.get(2)?,
                updated_at: row.get(3)?,
                device_id: row.get(4)?,
            })
        })
        .map_err(map_sql_error)?;
    rows.collect::<Result<_, _>>()
        .map_err(|error| TransferError::from(map_sql_error(error)))
}

fn read_purchases(
    connection: &Connection,
) -> Result<(Vec<TransferPurchase>, Vec<TransferPurchaseItem>), TransferError> {
    let mut statement = connection
        .prepare(
            "SELECT id, uid, supplier_name, purchased_at, items_total, shipping_idr, \
             discount_idr, total_idr, paid_idr, note, created_at, updated_at, updated_by \
             FROM purchases ORDER BY purchased_at, id",
        )
        .map_err(map_sql_error)?;
    let purchases = statement
        .query_map([], purchase_from_row)
        .map_err(map_sql_error)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(map_sql_error)?;
    let items = read_purchase_items_for(connection, &purchases)?;
    Ok((purchases, items))
}

fn read_purchases_since(
    connection: &Connection,
    since: i64,
    device_id: &str,
) -> Result<(Vec<TransferPurchase>, Vec<TransferPurchaseItem>), TransferError> {
    let mut statement = connection
        .prepare(
            "SELECT id, uid, supplier_name, purchased_at, items_total, shipping_idr, \
             discount_idr, total_idr, paid_idr, note, created_at, updated_at, updated_by \
             FROM purchases \
             WHERE updated_at >= ?1 \
               AND (?1 = 0 OR updated_by = '' OR updated_by = ?2) \
             ORDER BY updated_at, id",
        )
        .map_err(map_sql_error)?;
    let purchases = statement
        .query_map(rusqlite::params![since, device_id], purchase_from_row)
        .map_err(map_sql_error)?
        .collect::<Result<Vec<_>, _>>()
        .map_err(map_sql_error)?;
    let items = read_purchase_items_for(connection, &purchases)?;
    Ok((purchases, items))
}

fn purchase_from_row(row: &rusqlite::Row<'_>) -> rusqlite::Result<TransferPurchase> {
    Ok(TransferPurchase {
        id: row.get(0)?,
        uid: row.get(1)?,
        supplier_name: row.get(2)?,
        purchased_at: row.get(3)?,
        items_total: row.get(4)?,
        shipping_idr: row.get(5)?,
        discount_idr: row.get(6)?,
        total_idr: row.get(7)?,
        paid_idr: row.get(8)?,
        note: row.get(9)?,
        created_at: row.get(10)?,
        updated_at: row.get(11)?,
        device_id: row.get(12)?,
    })
}

fn read_purchase_items_for(
    connection: &Connection,
    purchases: &[TransferPurchase],
) -> Result<Vec<TransferPurchaseItem>, TransferError> {
    if purchases.is_empty() {
        return Ok(Vec::new());
    }
    let uid_by_id: HashMap<i64, &str> = purchases
        .iter()
        .map(|purchase| (purchase.id, purchase.uid.as_str()))
        .collect();
    let mut ids: Vec<i64> = purchases.iter().map(|purchase| purchase.id).collect();
    ids.sort_unstable();
    let mut items = Vec::new();
    for chunk in ids.chunks(500) {
        let placeholders = (1..=chunk.len())
            .map(|index| format!("?{index}"))
            .collect::<Vec<_>>()
            .join(", ");
        let sql = format!(
            "SELECT id, purchase_id, product_id, name, unit, qty_milli, unit_price, \
             subtotal, position FROM purchase_items \
             WHERE purchase_id IN ({placeholders}) \
             ORDER BY purchase_id, position, id"
        );
        let mut statement = connection.prepare(&sql).map_err(map_sql_error)?;
        let mut rows = statement
            .query(rusqlite::params_from_iter(chunk.iter()))
            .map_err(map_sql_error)?;
        while let Some(row) = rows.next().map_err(map_sql_error)? {
            let purchase_id: i64 = row.get(1).map_err(map_sql_error)?;
            let purchase_uid = uid_by_id
                .get(&purchase_id)
                .copied()
                .unwrap_or_default()
                .to_string();
            items.push(TransferPurchaseItem {
                id: row.get(0).map_err(map_sql_error)?,
                purchase_id,
                purchase_uid,
                product_id: row.get(2).map_err(map_sql_error)?,
                name: row.get(3).map_err(map_sql_error)?,
                unit: row.get(4).map_err(map_sql_error)?,
                qty_milli: row.get(5).map_err(map_sql_error)?,
                unit_price: row.get(6).map_err(map_sql_error)?,
                subtotal: row.get(7).map_err(map_sql_error)?,
                position: row.get(8).map_err(map_sql_error)?,
            });
        }
    }
    Ok(items)
}

/// Tombstones of one period window, for the "hanya periode ini" export.
///
/// A tombstone carries no creation date, so a tombstone from another window
/// says nothing about the rows this file is allowed to touch. Sending it
/// would let a "today only" file delete last month's rows on the receiver.
fn read_tombstones_in_window(
    connection: &Connection,
    start: i64,
    end: i64,
) -> Result<Vec<TransferTombstone>, TransferError> {
    let mut statement = connection
        .prepare(
            "SELECT table_name, row_key, deleted_at, device_id FROM sync_tombstones \
             WHERE deleted_at >= ?1 AND deleted_at < ?2 \
             ORDER BY deleted_at, table_name, row_key",
        )
        .map_err(map_sql_error)?;
    let rows = statement
        .query_map(rusqlite::params![start, end], |row| {
            Ok(TransferTombstone {
                table: row.get(0)?,
                key: row.get(1)?,
                deleted_at: row.get(2)?,
                device_id: row.get(3)?,
            })
        })
        .map_err(map_sql_error)?;
    rows.collect::<Result<_, _>>()
        .map_err(|error| TransferError::from(map_sql_error(error)))
}

fn read_tombstones(
    connection: &Connection,
    since: i64,
    device_id: &str,
) -> Result<Vec<TransferTombstone>, TransferError> {
    let mut statement = connection
        .prepare(
            "SELECT table_name, row_key, deleted_at, device_id FROM sync_tombstones \
             WHERE deleted_at >= ?1 \
               AND (?1 = 0 OR device_id = '' OR device_id = ?2) \
             ORDER BY deleted_at, table_name, row_key",
        )
        .map_err(map_sql_error)?;
    let rows = statement
        .query_map(rusqlite::params![since, device_id], |row| {
            Ok(TransferTombstone {
                table: row.get(0)?,
                key: row.get(1)?,
                deleted_at: row.get(2)?,
                device_id: row.get(3)?,
            })
        })
        .map_err(map_sql_error)?;
    rows.collect::<Result<_, _>>()
        .map_err(|error| TransferError::from(map_sql_error(error)))
}

fn read_device_settings(
    connection: &Connection,
) -> Result<Option<TransferDeviceSettings>, TransferError> {
    read_optional(
        connection,
        "SELECT id, inference_fps, intra_threads, p95_inference_ms, updated_at \
         FROM device_settings WHERE id = 1",
        |row| {
            Ok(TransferDeviceSettings {
                id: row.get(0)?,
                inference_fps: row.get(1)?,
                intra_threads: row.get(2)?,
                p95_inference_ms: row.get(3)?,
                updated_at: row.get(4)?,
            })
        },
    )
}

fn read_cameras(connection: &Connection) -> Result<Vec<TransferCameraProfile>, TransferError> {
    let mut statement = connection
        .prepare(
            "SELECT id, label, source_type, host, port, stream_path, username, created_at, \
             updated_at, last_opened_at, monitoring_enabled, device_id FROM camera_profiles \
             ORDER BY id",
        )
        .map_err(map_sql_error)?;
    let rows = statement
        .query_map([], |row| {
            Ok(TransferCameraProfile {
                id: row.get(0)?,
                label: row.get(1)?,
                source_type: row.get(2)?,
                host: row.get(3)?,
                port: row.get(4)?,
                stream_path: row.get(5)?,
                username: row.get(6)?,
                created_at: row.get(7)?,
                updated_at: row.get(8)?,
                last_opened_at: row.get(9)?,
                monitoring_enabled: row.get(10)?,
                device_id: row.get(11)?,
            })
        })
        .map_err(map_sql_error)?;
    rows.collect::<Result<_, _>>()
        .map_err(|error| TransferError::from(map_sql_error(error)))
}

fn read_revisions(connection: &Connection) -> Result<Vec<TransferTableRevision>, TransferError> {
    let mut statement = connection
        .prepare(
            "SELECT id, camera_id, revision, config_json, frame_width, frame_height, \
             aspect_ratio, created_at FROM table_config_revisions ORDER BY camera_id, revision",
        )
        .map_err(map_sql_error)?;
    let rows = statement
        .query_map([], |row| {
            Ok(TransferTableRevision {
                id: row.get(0)?,
                camera_id: row.get(1)?,
                revision: row.get(2)?,
                config_json: row.get(3)?,
                frame_width: row.get(4)?,
                frame_height: row.get(5)?,
                aspect_ratio: row.get(6)?,
                created_at: row.get(7)?,
            })
        })
        .map_err(map_sql_error)?;
    rows.collect::<Result<_, _>>()
        .map_err(|error| TransferError::from(map_sql_error(error)))
}

/// Writes the JSONL file line by line and hashes each payload line as it goes.
#[allow(clippy::too_many_arguments)]
fn write_jsonl(
    out: &mut dyn Write,
    options: &ExportOptions,
    connection: &Connection,
    bounds: &crate::model::PeriodBounds,
    sync: bool,
    store: Option<TransferStoreSettings>,
    catalog_meta: Option<TransferCatalogMeta>,
    payment_meta: Option<TransferPaymentMethodMeta>,
    catalog: Vec<TransferCatalogProduct>,
    payment_methods: Vec<TransferPaymentMethod>,
    purchases: Vec<TransferPurchase>,
    purchase_items: Vec<TransferPurchaseItem>,
    device: Option<TransferDeviceSettings>,
    cameras: Vec<TransferCameraProfile>,
    revisions: Vec<TransferTableRevision>,
    tombstones: Vec<TransferTombstone>,
    cancel: &CancelToken,
) -> Result<ExportSummary, TransferError> {
    if cancel.is_cancelled() {
        return Err(TransferError::Cancelled);
    }
    let mut writer = JsonlWriter::new(out);
    let mut scope: Vec<&str> = vec![
        "orders",
        "purchases",
        "catalog",
        "payment_methods",
        "store_settings",
    ];
    if store.as_ref().is_some_and(|row| row.logo.is_some()) {
        scope.push("logo");
    }
    if device.is_some() {
        scope.push("device_settings");
    }
    if !cameras.is_empty() {
        scope.push("camera_profiles");
    }
    if !revisions.is_empty() {
        scope.push("table_config");
    }
    let exported_at = DateTime::from_timestamp_millis(options.now_millis)
        .unwrap_or_default()
        .format("%Y-%m-%dT%H:%M:%SZ")
        .to_string();
    let mut meta = String::from("{\"type\":\"meta\",\"format\":");
    write_string(&mut meta, FORMAT_NAME);
    meta.push_str(&format!(
        ",\"version\":{FORMAT_VERSION},\"db_schema\":{},\"app_version\":",
        crate::db::MAX_SCHEMA
    ));
    write_string(&mut meta, &options.app_version);
    meta.push_str(",\"exported_at\":");
    write_string(&mut meta, &exported_at);
    meta.push_str(",\"device_id\":");
    write_string(&mut meta, &options.device_id);
    meta.push_str(",\"scope\":[");
    for (index, name) in scope.iter().enumerate() {
        if index > 0 {
            meta.push(',');
        }
        write_string(&mut meta, name);
    }
    meta.push_str("]}");
    writer.line(&meta)?;

    if let Some(store) = &store {
        writer.line(&format!(
            "{{\"type\":\"store\",\"row\":{}}}",
            store_json(store, &options.device_id)
        ))?;
    }
    for product in &catalog {
        writer.line(&format!(
            "{{\"type\":\"catalog\",\"row\":{}}}",
            catalog_json(product, &options.device_id)
        ))?;
    }
    if let Some(meta_row) = &catalog_meta {
        writer.line(&format!(
            "{{\"type\":\"catalog_meta\",\"row\":{{\"id\":{},\"seeded\":{}}}}}",
            meta_row.id, meta_row.seeded
        ))?;
    }
    for method in &payment_methods {
        writer.line(&format!(
            "{{\"type\":\"payment_method\",\"row\":{{\"id\":{},\"name\":{},\"position\":{},\
             \"updated_at\":{},\"device_id\":{}}}}}",
            quote(&method.id),
            quote(&method.name),
            method.position,
            method.updated_at,
            quote(fallback_device(&method.device_id, &options.device_id))
        ))?;
    }
    if let Some(meta_row) = &payment_meta {
        writer.line(&format!(
            "{{\"type\":\"payment_method_meta\",\"row\":{{\"id\":{},\"seeded\":{}}}}}",
            meta_row.id, meta_row.seeded
        ))?;
    }
    if let Some(device) = &device {
        writer.line(&format!(
            "{{\"type\":\"device_settings\",\"row\":{}}}",
            device_json(device)
        ))?;
    }
    for camera in &cameras {
        writer.line(&format!(
            "{{\"type\":\"camera_profile\",\"row\":{}}}",
            camera_json(camera)
        ))?;
    }
    for revision in &revisions {
        writer.line(&format!(
            "{{\"type\":\"table_config_revision\",\"row\":{}}}",
            revision_json(revision)
        ))?;
    }
    for purchase in &purchases {
        if cancel.is_cancelled() {
            return Err(TransferError::Cancelled);
        }
        writer.line(&format!(
            "{{\"type\":\"purchase\",\"row\":{}}}",
            purchase_json(purchase, &options.device_id)
        ))?;
    }
    for item in &purchase_items {
        if cancel.is_cancelled() {
            return Err(TransferError::Cancelled);
        }
        writer.line(&format!(
            "{{\"type\":\"purchase_item\",\"row\":{}}}",
            purchase_item_json(item)
        ))?;
    }

    let mut orders = 0u32;
    let mut cursor: Option<(i64, i64)> = None;
    let mut pages = 0u32;
    loop {
        pages += 1;
        if pages > MAX_PAGES {
            return Err(TransferError::MalformedRow {
                reason: "pagination did not terminate".to_string(),
            });
        }
        if cancel.is_cancelled() {
            return Err(TransferError::Cancelled);
        }
        let page = read_order_page(
            connection,
            bounds.start_millis,
            bounds.end_millis,
            cursor,
            sync,
        )?;
        let Some(last) = page.last().map(|order| (order.created_at, order.id)) else {
            break;
        };
        for order in page {
            orders = orders.saturating_add(1);
            writer.line(&format!(
                "{{\"type\":\"order\",\"row\":{},\"items\":[{}]}}",
                order_json(&order, &options.device_id),
                order
                    .items
                    .iter()
                    .map(item_json)
                    .collect::<Vec<_>>()
                    .join(",")
            ))?;
        }
        cursor = Some(last);
    }
    for tombstone in &tombstones {
        writer.line(&tombstone_json(tombstone, &options.device_id))?;
    }
    let payload = writer.payload_lines;
    let sha256 = writer.hasher.finish_hex();
    let mut footer = format!("{{\"type\":\"footer\",\"lines\":{payload},\"sha256\":");
    write_string(&mut footer, &sha256);
    footer.push('}');
    writer
        .out
        .write_all(footer.as_bytes())
        .and_then(|_| writer.out.write_all(b"\n"))
        .map_err(|_| TransferError::OutputUnavailable)?;
    let bytes = writer.bytes + footer.len() as u64 + 1;
    Ok(ExportSummary {
        bytes,
        lines: payload.saturating_add(1),
        orders,
        sha256,
    })
}

/// Writes a JSONL v3 change/snapshot file from rows already selected.
#[allow(clippy::too_many_arguments)]
fn write_jsonl_changes(
    out: &mut dyn Write,
    options: &ChangeExportOptions,
    store: Option<TransferStoreSettings>,
    catalog_meta: Option<TransferCatalogMeta>,
    payment_meta: Option<TransferPaymentMethodMeta>,
    catalog: Vec<TransferCatalogProduct>,
    payment_methods: Vec<TransferPaymentMethod>,
    purchases: Vec<TransferPurchase>,
    purchase_items: Vec<TransferPurchaseItem>,
    cameras: Vec<TransferCameraProfile>,
    revisions: Vec<TransferTableRevision>,
    orders: Vec<TransferOrder>,
    tombstones: Vec<TransferTombstone>,
    cancel: &CancelToken,
) -> Result<ExportSummary, TransferError> {
    if cancel.is_cancelled() {
        return Err(TransferError::Cancelled);
    }
    let mut writer = JsonlWriter::new(out);
    let mut scope: Vec<&str> = vec![
        "orders",
        "purchases",
        "catalog",
        "payment_methods",
        "store_settings",
    ];
    if store.as_ref().is_some_and(|row| row.logo.is_some()) {
        scope.push("logo");
    }
    if !cameras.is_empty() {
        scope.push("camera_profiles");
    }
    if !revisions.is_empty() {
        scope.push("table_config");
    }
    let exported_at = DateTime::from_timestamp_millis(options.now_millis)
        .unwrap_or_default()
        .format("%Y-%m-%dT%H:%M:%SZ")
        .to_string();
    let mut meta = String::from("{\"type\":\"meta\",\"format\":");
    write_string(&mut meta, FORMAT_NAME);
    meta.push_str(&format!(
        ",\"version\":{FORMAT_VERSION},\"db_schema\":{},\"app_version\":",
        crate::db::MAX_SCHEMA
    ));
    write_string(&mut meta, &options.app_version);
    meta.push_str(",\"exported_at\":");
    write_string(&mut meta, &exported_at);
    meta.push_str(",\"device_id\":");
    write_string(&mut meta, &options.device_id);
    meta.push_str(",\"scope\":[");
    for (index, name) in scope.iter().enumerate() {
        if index > 0 {
            meta.push(',');
        }
        write_string(&mut meta, name);
    }
    meta.push_str("]}");
    writer.line(&meta)?;

    if let Some(store) = &store {
        writer.line(&format!(
            "{{\"type\":\"store\",\"row\":{}}}",
            store_json(store, &options.device_id)
        ))?;
    }
    for product in &catalog {
        writer.line(&format!(
            "{{\"type\":\"catalog\",\"row\":{}}}",
            catalog_json(product, &options.device_id)
        ))?;
    }
    if let Some(meta_row) = &catalog_meta {
        writer.line(&format!(
            "{{\"type\":\"catalog_meta\",\"row\":{{\"id\":{},\"seeded\":{}}}}}",
            meta_row.id, meta_row.seeded
        ))?;
    }
    for method in &payment_methods {
        writer.line(&format!(
            "{{\"type\":\"payment_method\",\"row\":{{\"id\":{},\"name\":{},\"position\":{},\
             \"updated_at\":{},\"device_id\":{}}}}}",
            quote(&method.id),
            quote(&method.name),
            method.position,
            method.updated_at,
            quote(fallback_device(&method.device_id, &options.device_id))
        ))?;
    }
    if let Some(meta_row) = &payment_meta {
        writer.line(&format!(
            "{{\"type\":\"payment_method_meta\",\"row\":{{\"id\":{},\"seeded\":{}}}}}",
            meta_row.id, meta_row.seeded
        ))?;
    }
    for camera in &cameras {
        writer.line(&format!(
            "{{\"type\":\"camera_profile\",\"row\":{}}}",
            camera_json(camera)
        ))?;
    }
    for revision in &revisions {
        writer.line(&format!(
            "{{\"type\":\"table_config_revision\",\"row\":{}}}",
            revision_json(revision)
        ))?;
    }
    for purchase in &purchases {
        if cancel.is_cancelled() {
            return Err(TransferError::Cancelled);
        }
        writer.line(&format!(
            "{{\"type\":\"purchase\",\"row\":{}}}",
            purchase_json(purchase, &options.device_id)
        ))?;
    }
    for item in &purchase_items {
        if cancel.is_cancelled() {
            return Err(TransferError::Cancelled);
        }
        writer.line(&format!(
            "{{\"type\":\"purchase_item\",\"row\":{}}}",
            purchase_item_json(item)
        ))?;
    }
    let order_count = orders.len() as u32;
    for order in &orders {
        if cancel.is_cancelled() {
            return Err(TransferError::Cancelled);
        }
        writer.line(&format!(
            "{{\"type\":\"order\",\"row\":{},\"items\":[{}]}}",
            order_json(order, &options.device_id),
            order
                .items
                .iter()
                .map(item_json)
                .collect::<Vec<_>>()
                .join(",")
        ))?;
    }
    for tombstone in &tombstones {
        writer.line(&tombstone_json(tombstone, &options.device_id))?;
    }
    let payload = writer.payload_lines;
    let sha256 = writer.hasher.finish_hex();
    let mut footer = format!("{{\"type\":\"footer\",\"lines\":{payload},\"sha256\":");
    write_string(&mut footer, &sha256);
    footer.push('}');
    writer
        .out
        .write_all(footer.as_bytes())
        .and_then(|_| writer.out.write_all(b"\n"))
        .map_err(|_| TransferError::OutputUnavailable)?;
    let bytes = writer.bytes + footer.len() as u64 + 1;
    Ok(ExportSummary {
        bytes,
        lines: payload.saturating_add(1),
        orders: order_count,
        sha256,
    })
}

fn read_order_page(
    connection: &Connection,
    start: i64,
    end: i64,
    cursor: Option<(i64, i64)>,
    sync: bool,
) -> Result<Vec<TransferOrder>, TransferError> {
    let (cursor_at, cursor_id) = cursor.unwrap_or((i64::MAX, i64::MAX));
    // A schema-17 database has no `uid` column yet. Derive a deterministic
    // legacy identity so the v2 writer never emits an empty uid, and a later
    // import has a stable key instead of rejecting the row.
    let uid = if sync {
        "uid"
    } else {
        "('legacy-' || id) AS uid"
    };
    let updated_by = if sync {
        "updated_by"
    } else {
        "'' AS updated_by"
    };
    let sql = format!(
        "SELECT id, {uid}, customer_name, customer_phone, date_text, mode, payment_method, \
         instructions, discount_percent, shipping_idr, tax_percent, custom_charge_amount, \
         custom_charge_desc, grand_total, created_at, updated_at, {updated_by} \
         FROM orders WHERE created_at >= ?1 AND created_at < ?2 \
           AND (created_at < ?3 OR (created_at = ?3 AND id < ?4)) \
         ORDER BY created_at DESC, id DESC LIMIT ?5"
    );
    let mut statement = connection.prepare_cached(&sql).map_err(map_sql_error)?;
    let mut page: Vec<TransferOrder> = statement
        .query_map(
            rusqlite::params![start, end, cursor_at, cursor_id, PAGE_SIZE],
            |row| {
                Ok(TransferOrder {
                    id: row.get(0)?,
                    uid: row.get(1)?,
                    customer_name: row.get(2)?,
                    customer_phone: row.get(3)?,
                    date_text: row.get(4)?,
                    mode: row.get(5)?,
                    payment_method: row.get(6)?,
                    instructions: row.get(7)?,
                    discount_idr: row.get(8)?,
                    shipping_idr: row.get(9)?,
                    tax_percent: row.get(10)?,
                    custom_charge_amount: row.get(11)?,
                    custom_charge_desc: row.get(12)?,
                    grand_total: row.get(13)?,
                    created_at: row.get(14)?,
                    updated_at: row.get(15)?,
                    device_id: row.get(16)?,
                    items: Vec::new(),
                })
            },
        )
        .map_err(map_sql_error)?
        .collect::<Result<_, _>>()
        .map_err(map_sql_error)?;
    attach_items(connection, &mut page)?;
    Ok(page)
}

fn read_orders_since(
    connection: &Connection,
    since: i64,
    device_id: &str,
) -> Result<Vec<TransferOrder>, TransferError> {
    let mut page_out = Vec::new();
    let mut cursor: Option<(i64, i64)> = None;
    let mut pages = 0u32;
    loop {
        pages += 1;
        if pages > MAX_PAGES {
            return Err(TransferError::MalformedRow {
                reason: "pagination did not terminate".to_string(),
            });
        }
        let mut statement = if let Some((cursor_at, cursor_id)) = cursor {
            let mut statement = connection
                .prepare_cached(
                    "SELECT id, uid, customer_name, customer_phone, date_text, mode, \
                     payment_method, instructions, discount_percent, shipping_idr, tax_percent, \
                     custom_charge_amount, custom_charge_desc, grand_total, created_at, \
                     updated_at, updated_by FROM orders \
                     WHERE updated_at >= ?1 \
                       AND (?1 = 0 OR updated_by = '' OR updated_by = ?2) \
                       AND (updated_at > ?3 OR (updated_at = ?3 AND id > ?4)) \
                     ORDER BY updated_at ASC, id ASC LIMIT ?5",
                )
                .map_err(map_sql_error)?;
            let page = statement
                .query_map(
                    rusqlite::params![since, device_id, cursor_at, cursor_id, PAGE_SIZE],
                    order_from_row,
                )
                .map_err(map_sql_error)?
                .collect::<Result<Vec<_>, _>>()
                .map_err(map_sql_error)?;
            page
        } else {
            let mut statement = connection
                .prepare_cached(
                    "SELECT id, uid, customer_name, customer_phone, date_text, mode, \
                     payment_method, instructions, discount_percent, shipping_idr, tax_percent, \
                     custom_charge_amount, custom_charge_desc, grand_total, created_at, \
                     updated_at, updated_by FROM orders \
                     WHERE updated_at >= ?1 \
                       AND (?1 = 0 OR updated_by = '' OR updated_by = ?2) \
                     ORDER BY updated_at ASC, id ASC LIMIT ?3",
                )
                .map_err(map_sql_error)?;
            let page = statement
                .query_map(
                    rusqlite::params![since, device_id, PAGE_SIZE],
                    order_from_row,
                )
                .map_err(map_sql_error)?
                .collect::<Result<Vec<_>, _>>()
                .map_err(map_sql_error)?;
            page
        };
        let Some(last) = statement.last().map(|order| (order.updated_at, order.id)) else {
            break;
        };
        attach_items(connection, &mut statement)?;
        page_out.extend(statement);
        cursor = Some(last);
    }
    Ok(page_out)
}

fn order_from_row(row: &rusqlite::Row<'_>) -> rusqlite::Result<TransferOrder> {
    Ok(TransferOrder {
        id: row.get(0)?,
        uid: row.get(1)?,
        customer_name: row.get(2)?,
        customer_phone: row.get(3)?,
        date_text: row.get(4)?,
        mode: row.get(5)?,
        payment_method: row.get(6)?,
        instructions: row.get(7)?,
        discount_idr: row.get(8)?,
        shipping_idr: row.get(9)?,
        tax_percent: row.get(10)?,
        custom_charge_amount: row.get(11)?,
        custom_charge_desc: row.get(12)?,
        grand_total: row.get(13)?,
        created_at: row.get(14)?,
        updated_at: row.get(15)?,
        device_id: row.get(16)?,
        items: Vec::new(),
    })
}

fn attach_items(connection: &Connection, page: &mut [TransferOrder]) -> Result<(), TransferError> {
    if page.is_empty() {
        return Ok(());
    }
    let placeholders = (1..=page.len())
        .map(|index| format!("?{index}"))
        .collect::<Vec<_>>()
        .join(", ");
    let sql = format!(
        "SELECT id, order_id, product_id, name, subtitle, price, qty, badge_label, position \
         FROM order_items WHERE order_id IN ({placeholders}) ORDER BY order_id, position, id"
    );
    let mut indexes: std::collections::HashMap<i64, usize> = std::collections::HashMap::new();
    for (index, order) in page.iter().enumerate() {
        indexes.insert(order.id, index);
    }
    let mut items = connection.prepare(&sql).map_err(map_sql_error)?;
    let mut rows = items
        .query(rusqlite::params_from_iter(
            page.iter().map(|order| order.id),
        ))
        .map_err(map_sql_error)?;
    while let Some(row) = rows.next().map_err(map_sql_error)? {
        let order_id: i64 = row.get(1).map_err(map_sql_error)?;
        let Some(&index) = indexes.get(&order_id) else {
            continue;
        };
        page[index].items.push(TransferOrderItem {
            id: row.get(0).map_err(map_sql_error)?,
            order_id,
            product_id: row.get(2).map_err(map_sql_error)?,
            name: row.get(3).map_err(map_sql_error)?,
            subtitle: row.get(4).map_err(map_sql_error)?,
            price: row.get(5).map_err(map_sql_error)?,
            qty: row.get(6).map_err(map_sql_error)?,
            badge_label: row.get(7).map_err(map_sql_error)?,
            position: row.get(8).map_err(map_sql_error)?,
        });
    }
    Ok(())
}

/// Writes lines and keeps the running hash of the payload.
struct JsonlWriter<'a> {
    out: &'a mut dyn Write,
    hasher: Sha256,
    payload_lines: u32,
    bytes: u64,
}

impl<'a> JsonlWriter<'a> {
    fn new(out: &'a mut dyn Write) -> Self {
        Self {
            out,
            hasher: Sha256::new(),
            payload_lines: 0,
            bytes: 0,
        }
    }

    fn line(&mut self, text: &str) -> Result<(), TransferError> {
        self.hasher.update(text.as_bytes());
        self.hasher.update(b"\n");
        self.out
            .write_all(text.as_bytes())
            .and_then(|_| self.out.write_all(b"\n"))
            .map_err(|_| TransferError::OutputUnavailable)?;
        self.payload_lines = self.payload_lines.saturating_add(1);
        self.bytes += text.len() as u64 + 1;
        Ok(())
    }
}

fn quote(text: &str) -> String {
    let mut out = String::new();
    write_string(&mut out, text);
    out
}

fn optional<T: std::fmt::Display>(value: &Option<T>) -> String {
    match value {
        Some(value) => value.to_string(),
        None => "null".to_string(),
    }
}

fn optional_text(value: &Option<String>) -> String {
    match value {
        Some(value) => quote(value),
        None => "null".to_string(),
    }
}

fn fallback_device<'a>(stored: &'a str, fallback: &'a str) -> &'a str {
    if stored.is_empty() {
        fallback
    } else {
        stored
    }
}

fn store_json(store: &TransferStoreSettings, fallback: &str) -> String {
    let logo = match &store.logo {
        Some(bytes) => format!(",\"logo_base64\":{}", quote(&base64(bytes))),
        None => String::new(),
    };
    format!(
        "{{\"id\":{},\"name\":{},\"phone\":{},\"tiktok\":{},\"show_phone\":{},\"show_tiktok\":{},\
         \"time_zone\":{},\"show_logo\":{}{logo},\"updated_at\":{},\"device_id\":{}}}",
        store.id,
        quote(&store.name),
        quote(&store.phone),
        quote(&store.tiktok),
        store.show_phone,
        store.show_tiktok,
        quote(&store.time_zone),
        store.show_logo,
        store.updated_at,
        quote(fallback_device(&store.device_id, fallback))
    )
}

fn catalog_json(product: &TransferCatalogProduct, fallback: &str) -> String {
    format!(
        "{{\"id\":{},\"name\":{},\"subtitle\":{},\"price\":{},\"badge_label\":{},\
         \"badge_color1\":{},\"badge_color2\":{},\"position\":{},\"show_in_report\":{},\
         \"visible_in_order\":{},\"purchase_unit\":{},\"updated_at\":{},\"device_id\":{}}}",
        quote(&product.id),
        quote(&product.name),
        optional_text(&product.subtitle),
        product.price,
        quote(&product.badge_label),
        product.badge_color1,
        product.badge_color2,
        product.position,
        product.show_in_report,
        product.visible_in_order,
        quote(&product.purchase_unit),
        product.updated_at,
        quote(fallback_device(&product.device_id, fallback))
    )
}

fn purchase_json(purchase: &TransferPurchase, fallback: &str) -> String {
    format!(
        "{{\"id\":{},\"uid\":{},\"supplier_name\":{},\"purchased_at\":{},\
         \"items_total\":{},\"shipping_idr\":{},\"discount_idr\":{},\"total_idr\":{},\
         \"paid_idr\":{},\"note\":{},\"created_at\":{},\"updated_at\":{},\"device_id\":{}}}",
        purchase.id,
        quote(&purchase.uid),
        quote(&purchase.supplier_name),
        purchase.purchased_at,
        purchase.items_total,
        purchase.shipping_idr,
        purchase.discount_idr,
        purchase.total_idr,
        purchase.paid_idr,
        quote(&purchase.note),
        purchase.created_at,
        purchase.updated_at,
        quote(fallback_device(&purchase.device_id, fallback))
    )
}

fn purchase_item_json(item: &TransferPurchaseItem) -> String {
    format!(
        "{{\"id\":{},\"purchase_id\":{},\"purchase_uid\":{},\"product_id\":{},\"name\":{},\
         \"unit\":{},\"qty_milli\":{},\"unit_price\":{},\"subtotal\":{},\"position\":{}}}",
        item.id,
        item.purchase_id,
        quote(&item.purchase_uid),
        quote(&item.product_id),
        quote(&item.name),
        quote(&item.unit),
        item.qty_milli,
        item.unit_price,
        item.subtotal,
        item.position
    )
}

fn device_json(device: &TransferDeviceSettings) -> String {
    format!(
        "{{\"id\":{},\"inference_fps\":{},\"intra_threads\":{},\"p95_inference_ms\":{},\
         \"updated_at\":{}}}",
        device.id,
        device.inference_fps,
        device.intra_threads,
        optional(&device.p95_inference_ms),
        device.updated_at
    )
}

fn camera_json(camera: &TransferCameraProfile) -> String {
    format!(
        "{{\"id\":{},\"label\":{},\"source_type\":{},\"host\":{},\"port\":{},\"stream_path\":{},\
         \"username\":{},\"created_at\":{},\"updated_at\":{},\"last_opened_at\":{},\
         \"monitoring_enabled\":{},\"device_id\":{}}}",
        quote(&camera.id),
        quote(&camera.label),
        quote(&camera.source_type),
        optional_text(&camera.host),
        optional(&camera.port),
        optional_text(&camera.stream_path),
        optional_text(&camera.username),
        camera.created_at,
        camera.updated_at,
        optional(&camera.last_opened_at),
        camera.monitoring_enabled,
        optional_text(&camera.device_id)
    )
}

fn revision_json(revision: &TransferTableRevision) -> String {
    format!(
        "{{\"id\":{},\"camera_id\":{},\"revision\":{},\"config_json\":{},\"frame_width\":{},\
         \"frame_height\":{},\"aspect_ratio\":{},\"created_at\":{}}}",
        revision.id,
        quote(&revision.camera_id),
        revision.revision,
        quote(&revision.config_json),
        revision.frame_width,
        revision.frame_height,
        quote(&revision.aspect_ratio),
        revision.created_at
    )
}

fn order_json(order: &TransferOrder, fallback: &str) -> String {
    format!(
        "{{\"id\":{},\"uid\":{},\"customer_name\":{},\"customer_phone\":{},\"date_text\":{},\
         \"mode\":{},\
         \"payment_method\":{},\"instructions\":{},\"discount_idr\":{},\"shipping_idr\":{},\
         \"tax_percent\":{},\"custom_charge_amount\":{},\"custom_charge_desc\":{},\
         \"grand_total\":{},\"created_at\":{},\"updated_at\":{},\"device_id\":{}}}",
        order.id,
        quote(&order.uid),
        quote(&order.customer_name),
        quote(&order.customer_phone),
        quote(&order.date_text),
        quote(&order.mode),
        quote(&order.payment_method),
        quote(&order.instructions),
        quote(&order.discount_idr),
        quote(&order.shipping_idr),
        quote(&order.tax_percent),
        quote(&order.custom_charge_amount),
        quote(&order.custom_charge_desc),
        order.grand_total,
        order.created_at,
        order.updated_at,
        quote(fallback_device(&order.device_id, fallback))
    )
}

fn tombstone_json(tombstone: &TransferTombstone, fallback: &str) -> String {
    format!(
        "{{\"type\":\"tombstone\",\"table\":{},\"key\":{},\"deleted_at\":{},\"device_id\":{}}}",
        quote(&tombstone.table),
        quote(&tombstone.key),
        tombstone.deleted_at,
        quote(fallback_device(&tombstone.device_id, fallback))
    )
}

fn item_json(item: &TransferOrderItem) -> String {
    format!(
        "{{\"id\":{},\"product_id\":{},\"name\":{},\"subtitle\":{},\"price\":{},\"qty\":{},\
         \"badge_label\":{},\"position\":{}}}",
        item.id,
        quote(&item.product_id),
        quote(&item.name),
        optional_text(&item.subtitle),
        item.price,
        item.qty,
        quote(&item.badge_label),
        item.position
    )
}

/// CSV view of the same period: two sections a human reads in Excel.
fn write_csv(
    out: &mut dyn Write,
    connection: &Connection,
    bounds: &crate::model::PeriodBounds,
    zone: Tz,
    hidden_product_ids: &[String],
    sync: bool,
    cancel: &CancelToken,
) -> Result<ExportSummary, TransferError> {
    if cancel.is_cancelled() {
        return Err(TransferError::Cancelled);
    }
    let hidden: std::collections::HashSet<&str> =
        hidden_product_ids.iter().map(String::as_str).collect();
    // BOM so Excel detects UTF-8, then ';' as the Indonesian list separator.
    let first = "Transaksi\nid;tanggal;pelanggan;metode_bayar;jumlah_item;total\n";
    out.write_all(b"\xEF\xBB\xBF")
        .and_then(|_| out.write_all(first.as_bytes()))
        .map_err(|_| TransferError::OutputUnavailable)?;
    let mut bytes = 3 + first.len() as u64;
    let mut orders = 0u32;
    let mut cursor: Option<(i64, i64)> = None;
    let mut pages = 0u32;
    loop {
        pages += 1;
        if pages > MAX_PAGES {
            return Err(TransferError::MalformedRow {
                reason: "pagination did not terminate".to_string(),
            });
        }
        if cancel.is_cancelled() {
            return Err(TransferError::Cancelled);
        }
        let page = read_order_page(
            connection,
            bounds.start_millis,
            bounds.end_millis,
            cursor,
            sync,
        )?;
        let Some(last) = page.last().map(|order| (order.created_at, order.id)) else {
            break;
        };
        for order in page {
            orders = orders.saturating_add(1);
            let line = format!(
                "{};{};{};{};{};{}\n",
                order.id,
                local_minute(order.created_at, zone),
                csv_field(&order.customer_name),
                csv_field(&order.payment_method),
                order.items.iter().map(|item| item.qty).sum::<i64>(),
                order.grand_total
            );
            bytes += line.len() as u64;
            out.write_all(line.as_bytes())
                .map_err(|_| TransferError::OutputUnavailable)?;
        }
        cursor = Some(last);
    }
    if cancel.is_cancelled() {
        return Err(TransferError::Cancelled);
    }
    let header = "\nProduk\nproduct_id;nama;badge;qty;omzet\n";
    out.write_all(header.as_bytes())
        .map_err(|_| TransferError::OutputUnavailable)?;
    bytes += header.len() as u64;
    let mut grouped: BTreeMap<String, (String, String, i64, i64)> = BTreeMap::new();
    let mut statement = connection
        .prepare(
            "SELECT i.product_id, i.name, i.badge_label, i.qty, i.price FROM order_items i \
             JOIN orders o ON o.id = i.order_id \
             WHERE o.created_at >= ?1 AND o.created_at < ?2 ORDER BY i.product_id, i.id",
        )
        .map_err(map_sql_error)?;
    let mut rows = statement
        .query(rusqlite::params![bounds.start_millis, bounds.end_millis])
        .map_err(map_sql_error)?;
    while let Some(row) = rows.next().map_err(map_sql_error)? {
        if cancel.is_cancelled() {
            return Err(TransferError::Cancelled);
        }
        let id: String = row.get(0).map_err(map_sql_error)?;
        let name: String = row.get(1).map_err(map_sql_error)?;
        let badge: String = row.get(2).map_err(map_sql_error)?;
        let qty: i64 = row.get(3).map_err(map_sql_error)?;
        let price: i64 = row.get(4).map_err(map_sql_error)?;
        if hidden.contains(id.as_str()) {
            continue;
        }
        let entry = grouped
            .entry(id)
            .or_insert((name.clone(), badge.clone(), 0, 0));
        // Newest snapshot wins, like the Products tab.
        entry.0 = name;
        entry.1 = badge;
        entry.2 += qty;
        entry.3 += price.saturating_mul(qty);
    }
    for (id, (name, badge, qty, revenue)) in &grouped {
        let line = format!(
            "{};{};{};{};{}\n",
            csv_field(id),
            csv_field(name),
            csv_field(badge),
            qty,
            revenue
        );
        bytes += line.len() as u64;
        out.write_all(line.as_bytes())
            .map_err(|_| TransferError::OutputUnavailable)?;
    }
    Ok(ExportSummary {
        bytes,
        lines: orders
            .saturating_add(grouped.len() as u32)
            .saturating_add(4),
        orders,
        sha256: String::new(),
    })
}

fn local_minute(millis: i64, zone: Tz) -> String {
    let Some(utc) = DateTime::<Utc>::from_timestamp_millis(millis) else {
        return millis.to_string();
    };
    utc.with_timezone(&zone)
        .format("%Y-%m-%d %H:%M")
        .to_string()
}

/// One CSV cell, quoted only when it needs to be.
///
/// A leading `=`, `+`, `-`, or `@` is prefixed with a single quote so a
/// spreadsheet treats the value as text. Without that, a customer name such as
/// `=HYPERLINK(...)` runs as a formula when the owner opens the export.
fn csv_field(text: &str) -> String {
    let escapes_formula = text.starts_with(['=', '+', '-', '@', '\t', '\r']);
    let mut value = String::with_capacity(text.len() + 2);
    if escapes_formula {
        value.push('\'');
    }
    value.push_str(text);
    if value.contains([';', '"', '\n', '\r']) {
        format!("\"{}\"", value.replace('"', "\"\""))
    } else {
        value
    }
}
