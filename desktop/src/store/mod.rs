//! Local copy of the phone data, saved in the desktop's own SQLite file.
//!
//! Unlike the phone (Room is the only writer), this database belongs to the
//! desktop and is written by Rust alone.

use std::path::Path;

use rusqlite::{params, Connection, OptionalExtension};

/// Schema version stored in `PRAGMA user_version`.
///
/// v3 adds `copy_orders.uid`, the phone-wide identity of an order: the same
/// order can carry a different `id` on each phone, so deletes from the phone
/// (`tombstone` lines) can only be matched by `uid`.
pub const SCHEMA_VERSION: i32 = 3;

/// One order saved from the phone.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SavedOrder {
    pub id: i64,
    pub created_at: i64,
    pub updated_at: i64,
    pub grand_total: i64,
    pub customer_name: String,
    pub payment_method: String,
}

/// One product line saved with its order.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SavedItem {
    pub order_id: i64,
    pub id: i64,
    pub product_id: String,
    pub name: String,
    pub price: i64,
    pub qty: i64,
}

/// Opens (and creates if needed) the local copy database.
pub fn open(path: &Path) -> rusqlite::Result<Connection> {
    let connection = Connection::open(path)?;
    connection.pragma_update(None, "journal_mode", "WAL")?;
    connection.busy_timeout(std::time::Duration::from_secs(5))?;
    migrate(&connection)?;
    Ok(connection)
}

fn migrate(connection: &Connection) -> rusqlite::Result<()> {
    let version: i32 = connection.query_row("PRAGMA user_version", [], |row| row.get(0))?;
    if version >= SCHEMA_VERSION {
        return Ok(());
    }
    connection.execute_batch(
        "CREATE TABLE IF NOT EXISTS copy_orders (
             id INTEGER PRIMARY KEY NOT NULL,
             uid TEXT NOT NULL DEFAULT '',
             created_at INTEGER NOT NULL,
             updated_at INTEGER NOT NULL,
             grand_total INTEGER NOT NULL,
             customer_name TEXT NOT NULL,
             payment_method TEXT NOT NULL
         );
         CREATE TABLE IF NOT EXISTS copy_meta (
             id INTEGER PRIMARY KEY CHECK (id = 1),
             source TEXT NOT NULL,
             last_sync INTEGER NOT NULL,
             cursor INTEGER
         );
         CREATE TABLE IF NOT EXISTS copy_order_items (
             order_id INTEGER NOT NULL REFERENCES copy_orders(id) ON DELETE CASCADE,
             id INTEGER NOT NULL,
             product_id TEXT NOT NULL,
             name TEXT NOT NULL,
             price INTEGER NOT NULL,
             qty INTEGER NOT NULL,
             PRIMARY KEY (order_id, id)
         );
         CREATE INDEX IF NOT EXISTS copy_order_items_product
             ON copy_order_items(product_id);",
    )?;
    if version > 0 && version < 3 {
        // v1/v2 copies predate `uid`; the table exists without the column.
        connection
            .execute_batch("ALTER TABLE copy_orders ADD COLUMN uid TEXT NOT NULL DEFAULT '';")?;
    }
    connection.execute_batch(
        "CREATE UNIQUE INDEX IF NOT EXISTS copy_orders_uid
             ON copy_orders(uid) WHERE uid <> '';",
    )?;
    connection.pragma_update(None, "user_version", SCHEMA_VERSION)?;
    Ok(())
}

/// Inserts or updates one order, keeping the newest `updated_at`.
///
/// Returns `true` when the row was written (new or newer), `false` when the
/// stored copy is already up to date.
pub fn upsert_order(connection: &Connection, order: &SavedOrder) -> rusqlite::Result<bool> {
    upsert_order_with_uid(connection, order, "").map(|stored| stored.is_some())
}

/// Inserts or updates one order identified by the phone-wide `uid`.
///
/// Returns the `id` the row has in the local copy when it was written, or
/// `None` when the stored copy is already at least as new. The returned id is
/// what items must be attached to: an order keeps the id it was first stored
/// with, so a later pull with a different phone id does not orphan its lines.
///
/// An empty `uid` (v1 files) falls back to the phone `id`.
pub fn upsert_order_with_uid(
    connection: &Connection,
    order: &SavedOrder,
    uid: &str,
) -> rusqlite::Result<Option<i64>> {
    let uid = uid.trim();
    if uid.is_empty() {
        let written = connection.execute(
            "INSERT INTO copy_orders (id, created_at, updated_at, grand_total, customer_name, payment_method)
             VALUES (?1, ?2, ?3, ?4, ?5, ?6)
             ON CONFLICT(id) DO UPDATE SET
                 created_at = excluded.created_at,
                 updated_at = excluded.updated_at,
                 grand_total = excluded.grand_total,
                 customer_name = excluded.customer_name,
                 payment_method = excluded.payment_method
             WHERE excluded.updated_at > copy_orders.updated_at",
            params![
                order.id,
                order.created_at,
                order.updated_at,
                order.grand_total,
                order.customer_name,
                order.payment_method
            ],
        )?;
        return Ok((written == 1).then_some(order.id));
    }
    if let Some((local_id, updated_at)) = version_by_uid(connection, uid)? {
        if order.updated_at <= updated_at {
            return Ok(None);
        }
        update_order(connection, local_id, order)?;
        return Ok(Some(local_id));
    }
    match connection
        .query_row(
            "SELECT uid, updated_at FROM copy_orders WHERE id = ?1",
            params![order.id],
            |row| Ok((row.get::<_, String>(0)?, row.get::<_, i64>(1)?)),
        )
        .optional()?
    {
        // The phone restarted its auto-increment, so this id belongs to
        // another order now: drop it together with its lines.
        Some((other_uid, _)) if !other_uid.is_empty() => {
            connection.execute(
                "DELETE FROM copy_order_items WHERE order_id = ?1",
                params![order.id],
            )?;
            connection.execute("DELETE FROM copy_orders WHERE id = ?1", params![order.id])?;
        }
        // A v1 row has no uid yet: adopt it so its id stays stable.
        Some((_, updated_at)) => {
            if order.updated_at <= updated_at {
                return Ok(None);
            }
            connection.execute(
                "UPDATE copy_orders SET uid = ?2 WHERE id = ?1",
                params![order.id, uid],
            )?;
            update_order(connection, order.id, order)?;
            return Ok(Some(order.id));
        }
        None => {}
    }
    connection.execute(
        "INSERT INTO copy_orders (id, uid, created_at, updated_at, grand_total, customer_name, payment_method)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7)",
        params![
            order.id,
            uid,
            order.created_at,
            order.updated_at,
            order.grand_total,
            order.customer_name,
            order.payment_method
        ],
    )?;
    Ok(Some(order.id))
}

fn version_by_uid(connection: &Connection, uid: &str) -> rusqlite::Result<Option<(i64, i64)>> {
    connection
        .query_row(
            "SELECT id, updated_at FROM copy_orders WHERE uid = ?1",
            params![uid],
            |row| Ok((row.get(0)?, row.get(1)?)),
        )
        .optional()
}

fn update_order(connection: &Connection, id: i64, order: &SavedOrder) -> rusqlite::Result<usize> {
    connection.execute(
        "UPDATE copy_orders SET
             created_at = ?2,
             updated_at = ?3,
             grand_total = ?4,
             customer_name = ?5,
             payment_method = ?6
         WHERE id = ?1",
        params![
            id,
            order.created_at,
            order.updated_at,
            order.grand_total,
            order.customer_name,
            order.payment_method
        ],
    )
}

/// Deletes the order with `uid` when it is older than the phone tombstone.
///
/// A tombstone only wins over a row that was updated before the delete; a
/// newer local edit survives, matching the `newer` conflict policy. Returns
/// how many orders were removed (0 or 1).
pub fn delete_order_by_uid(
    connection: &Connection,
    uid: &str,
    deleted_at: i64,
) -> rusqlite::Result<usize> {
    connection.execute(
        "DELETE FROM copy_order_items WHERE order_id IN
             (SELECT id FROM copy_orders WHERE uid = ?1 AND updated_at < ?2)",
        params![uid, deleted_at],
    )?;
    connection.execute(
        "DELETE FROM copy_orders WHERE uid = ?1 AND updated_at < ?2",
        params![uid, deleted_at],
    )
}

/// Replaces the items of `order_id`. Old lines are dropped first so a
/// corrected order never keeps stale products.
pub fn replace_items(
    connection: &Connection,
    order_id: i64,
    items: &[SavedItem],
) -> rusqlite::Result<()> {
    connection.execute(
        "DELETE FROM copy_order_items WHERE order_id = ?1",
        params![order_id],
    )?;
    let mut statement = connection.prepare(
        "INSERT INTO copy_order_items (order_id, id, product_id, name, price, qty)
         VALUES (?1, ?2, ?3, ?4, ?5, ?6)",
    )?;
    for item in items {
        statement.execute(params![
            order_id,
            item.id,
            item.product_id,
            item.name,
            item.price,
            item.qty
        ])?;
    }
    Ok(())
}

/// Orders created inside `[from, to)` epoch millis, with their items.
pub fn orders_between(
    connection: &Connection,
    from: i64,
    to: i64,
) -> rusqlite::Result<Vec<SavedOrder>> {
    let mut statement = connection.prepare(
        "SELECT id, created_at, updated_at, grand_total, customer_name, payment_method
         FROM copy_orders WHERE created_at >= ?1 AND created_at < ?2
         ORDER BY created_at DESC, id DESC",
    )?;
    let rows = statement.query_map(params![from, to], |row| {
        Ok(SavedOrder {
            id: row.get(0)?,
            created_at: row.get(1)?,
            updated_at: row.get(2)?,
            grand_total: row.get(3)?,
            customer_name: row.get(4)?,
            payment_method: row.get(5)?,
        })
    })?;
    rows.collect()
}

/// Items of the orders created inside `[from, to)`.
pub fn items_between(
    connection: &Connection,
    from: i64,
    to: i64,
) -> rusqlite::Result<Vec<SavedItem>> {
    let mut statement = connection.prepare(
        "SELECT i.order_id, i.id, i.product_id, i.name, i.price, i.qty
         FROM copy_order_items i
         JOIN copy_orders o ON o.id = i.order_id
         WHERE o.created_at >= ?1 AND o.created_at < ?2",
    )?;
    let rows = statement.query_map(params![from, to], |row| {
        Ok(SavedItem {
            order_id: row.get(0)?,
            id: row.get(1)?,
            product_id: row.get(2)?,
            name: row.get(3)?,
            price: row.get(4)?,
            qty: row.get(5)?,
        })
    })?;
    rows.collect()
}

/// Saves the sync cursor and time after a successful pull.
pub fn save_sync_state(
    connection: &Connection,
    source: &str,
    last_sync: i64,
    cursor: Option<i64>,
) -> rusqlite::Result<()> {
    connection.execute(
        "INSERT INTO copy_meta (id, source, last_sync, cursor)
         VALUES (1, ?1, ?2, ?3)
         ON CONFLICT(id) DO UPDATE SET
             source = excluded.source,
             last_sync = excluded.last_sync,
             cursor = excluded.cursor",
        params![source, last_sync, cursor],
    )?;
    Ok(())
}

/// Last successful sync, if any: `(source, time, cursor)`.
pub fn sync_state(connection: &Connection) -> rusqlite::Result<Option<(String, i64, Option<i64>)>> {
    let mut statement =
        connection.prepare("SELECT source, last_sync, cursor FROM copy_meta WHERE id = 1")?;
    let mut rows = statement.query([])?;
    rows.next()?
        .map(|row| {
            Ok((
                row.get::<_, String>(0)?,
                row.get::<_, i64>(1)?,
                row.get::<_, Option<i64>>(2)?,
            ))
        })
        .transpose()
}

/// All saved orders, newest first.
pub fn orders(connection: &Connection) -> rusqlite::Result<Vec<SavedOrder>> {
    let mut statement = connection.prepare(
        "SELECT id, created_at, updated_at, grand_total, customer_name, payment_method
         FROM copy_orders ORDER BY created_at DESC, id DESC",
    )?;
    let rows = statement.query_map([], |row| {
        Ok(SavedOrder {
            id: row.get(0)?,
            created_at: row.get(1)?,
            updated_at: row.get(2)?,
            grand_total: row.get(3)?,
            customer_name: row.get(4)?,
            payment_method: row.get(5)?,
        })
    })?;
    rows.collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn memory() -> Connection {
        let connection = Connection::open_in_memory().unwrap();
        migrate(&connection).unwrap();
        connection
    }

    fn order(id: i64, updated_at: i64) -> SavedOrder {
        SavedOrder {
            id,
            created_at: 100,
            updated_at,
            grand_total: 90_000,
            customer_name: format!("Pelanggan {id}"),
            payment_method: "Tunai".to_string(),
        }
    }

    #[test]
    fn a_new_order_is_inserted_once() {
        let connection = memory();
        assert!(upsert_order(&connection, &order(1, 10)).unwrap());
        assert!(!upsert_order(&connection, &order(1, 10)).unwrap());
        assert_eq!(orders(&connection).unwrap().len(), 1);
    }

    #[test]
    fn a_newer_copy_replaces_the_older_one() {
        let connection = memory();
        upsert_order(&connection, &order(1, 10)).unwrap();
        let mut newer = order(1, 20);
        newer.grand_total = 50_000;
        assert!(upsert_order(&connection, &newer).unwrap());
        assert_eq!(orders(&connection).unwrap()[0].grand_total, 50_000);
    }

    #[test]
    fn an_older_copy_never_overwrites() {
        let connection = memory();
        upsert_order(&connection, &order(1, 20)).unwrap();
        let mut older = order(1, 10);
        older.grand_total = 1;
        assert!(!upsert_order(&connection, &older).unwrap());
        assert_eq!(orders(&connection).unwrap()[0].grand_total, 90_000);
    }

    fn with_uid(id: i64, updated_at: i64, uid: &str) -> SavedOrder {
        SavedOrder {
            id,
            created_at: 100,
            updated_at,
            grand_total: 90_000,
            customer_name: format!("Pelanggan {uid}"),
            payment_method: "Tunai".to_string(),
        }
    }

    #[test]
    fn the_same_uid_keeps_the_id_it_was_first_stored_with() {
        let connection = memory();
        // The phone reinstalled, so the same order arrives with a new id but
        // the same uid. The copy must not grow a second row.
        assert_eq!(
            upsert_order_with_uid(&connection, &with_uid(7, 10, "u-1"), "u-1").unwrap(),
            Some(7)
        );
        assert_eq!(
            upsert_order_with_uid(&connection, &with_uid(12, 20, "u-1"), "u-1").unwrap(),
            Some(7),
            "the stored id stays stable"
        );
        let rows = orders(&connection).unwrap();
        assert_eq!(rows.len(), 1);
        assert_eq!(rows[0].id, 7);
        assert_eq!(rows[0].updated_at, 20);
    }

    #[test]
    fn a_reused_id_from_another_order_is_replaced_not_merged() {
        let connection = memory();
        upsert_order_with_uid(&connection, &with_uid(3, 10, "old"), "old").unwrap();
        assert_eq!(
            upsert_order_with_uid(&connection, &with_uid(3, 11, "new"), "new").unwrap(),
            Some(3)
        );
        assert_eq!(orders(&connection).unwrap().len(), 1);
        assert_eq!(
            orders(&connection).unwrap()[0].customer_name,
            "Pelanggan new"
        );
    }

    #[test]
    fn an_older_uid_copy_never_overwrites() {
        let connection = memory();
        upsert_order_with_uid(&connection, &with_uid(1, 20, "u-1"), "u-1").unwrap();
        assert_eq!(
            upsert_order_with_uid(&connection, &with_uid(1, 10, "u-1"), "u-1").unwrap(),
            None
        );
        assert_eq!(orders(&connection).unwrap()[0].updated_at, 20);
    }

    #[test]
    fn an_order_is_deleted_only_by_a_newer_tombstone() {
        let connection = memory();
        upsert_order_with_uid(&connection, &with_uid(1, 500, "u-1"), "u-1").unwrap();

        // A delete older than the last edit loses.
        assert_eq!(delete_order_by_uid(&connection, "u-1", 400).unwrap(), 0);
        assert_eq!(orders(&connection).unwrap().len(), 1);

        assert_eq!(delete_order_by_uid(&connection, "u-1", 600).unwrap(), 1);
        assert!(orders(&connection).unwrap().is_empty());
    }

    #[test]
    fn sync_state_round_trips() {
        let connection = memory();
        assert_eq!(sync_state(&connection).unwrap(), None);
        save_sync_state(&connection, "SM-A176B", 1_797_681_600_000, Some(42)).unwrap();
        assert_eq!(
            sync_state(&connection).unwrap(),
            Some(("SM-A176B".to_string(), 1_797_681_600_000, Some(42)))
        );
    }

    fn temp_path(name: &str) -> std::path::PathBuf {
        std::env::temp_dir().join(format!("shopyoo-copy-{}-{name}.sqlite", std::process::id()))
    }

    #[test]
    fn an_old_v2_copy_is_upgraded_and_keeps_its_rows() {
        let path = temp_path("v2-upgrade");
        {
            // A v2 file from the previous build: no `uid` column.
            let old = Connection::open(&path).unwrap();
            old.execute_batch(
                "CREATE TABLE copy_orders (
                     id INTEGER PRIMARY KEY NOT NULL,
                     created_at INTEGER NOT NULL,
                     updated_at INTEGER NOT NULL,
                     grand_total INTEGER NOT NULL,
                     customer_name TEXT NOT NULL,
                     payment_method TEXT NOT NULL
                 );
                 PRAGMA user_version = 2;",
            )
            .unwrap();
            old.execute(
                "INSERT INTO copy_orders VALUES (1, 100, 10, 90000, 'Ani', 'Tunai')",
                [],
            )
            .unwrap();
        }

        let connection = open(&path).unwrap();
        let version: i32 = connection
            .query_row("PRAGMA user_version", [], |row| row.get(0))
            .unwrap();
        assert_eq!(version, SCHEMA_VERSION);
        assert_eq!(orders(&connection).unwrap().len(), 1);

        // The old row adopts the uid of the first v2 file that mentions it.
        assert_eq!(
            upsert_order_with_uid(&connection, &with_uid(1, 20, "u-1"), "u-1").unwrap(),
            Some(1)
        );
        assert_eq!(orders(&connection).unwrap()[0].updated_at, 20);
        drop(connection);
        std::fs::remove_file(&path).unwrap();
    }

    #[test]
    fn a_corrupt_file_is_reported_not_panicking() {
        let path = temp_path("corrupt");
        std::fs::write(&path, b"this is not a database, just text").unwrap();
        let result = open(&path);
        assert!(result.is_err(), "{result:?}");
        std::fs::remove_file(&path).unwrap();
    }

    #[test]
    fn a_write_failure_is_returned() {
        let connection = memory();
        connection.execute_batch("PRAGMA query_only = ON;").unwrap();
        assert!(upsert_order(&connection, &order(1, 10)).is_err());
    }

    #[test]
    fn two_connections_share_one_file_without_losing_rows() {
        let path = temp_path("concurrent");
        let first = open(&path).unwrap();
        let second = open(&path).unwrap();

        let writers: Vec<_> = [(first, 1i64), (second, 101i64)]
            .into_iter()
            .map(|(connection, start)| {
                std::thread::spawn(move || {
                    for id in start..start + 100 {
                        upsert_order(&connection, &order(id, 10)).unwrap();
                    }
                })
            })
            .collect();
        for writer in writers {
            writer.join().unwrap();
        }

        let check = open(&path).unwrap();
        assert_eq!(orders(&check).unwrap().len(), 200);
        drop(check);
        std::fs::remove_file(&path).unwrap();
    }

    #[test]
    fn a_slower_writer_never_overwrites_the_newer_row() {
        let path = temp_path("race");
        let older = open(&path).unwrap();
        let newer = open(&path).unwrap();

        upsert_order(&newer, &order(1, 20)).unwrap();
        assert!(!upsert_order(&older, &order(1, 10)).unwrap());
        assert_eq!(orders(&older).unwrap()[0].updated_at, 20);

        drop(older);
        drop(newer);
        std::fs::remove_file(&path).unwrap();
    }
}
