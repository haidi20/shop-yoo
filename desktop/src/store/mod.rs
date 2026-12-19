//! Local copy of the phone data, saved in the desktop's own SQLite file.
//!
//! Unlike the phone (Room is the only writer), this database belongs to the
//! desktop and is written by Rust alone.

use std::path::Path;

use rusqlite::{params, Connection};

/// Schema version stored in `PRAGMA user_version`.
pub const SCHEMA_VERSION: i32 = 2;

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
         );",
    )?;
    if version < 2 {
        connection.execute_batch(
            "CREATE TABLE IF NOT EXISTS copy_order_items (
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
    }
    connection.pragma_update(None, "user_version", SCHEMA_VERSION)?;
    Ok(())
}

/// Inserts or updates one order, keeping the newest `updated_at`.
///
/// Returns `true` when the row was written (new or newer), `false` when the
/// stored copy is already up to date.
pub fn upsert_order(connection: &Connection, order: &SavedOrder) -> rusqlite::Result<bool> {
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
    Ok(written == 1)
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
