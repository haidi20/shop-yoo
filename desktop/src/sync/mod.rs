//! Pulls the phone data into the local copy.
//!
//! Polling is the default (one request every [`POLL_INTERVAL`]); a live
//! WebSocket can be added later without changing the store contract.

use std::time::Duration;

use crate::net::client::ReportClient;
use crate::store::{self, SavedItem, SavedOrder};
use crate::transfer::parse_export;

/// How often the desktop asks the phone for changes.
pub const POLL_INTERVAL: Duration = Duration::from_secs(60);

/// What one pull changed in the local copy.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct SyncOutcome {
    pub written: usize,
    pub skipped: usize,
    /// Orders removed because the phone sent a newer tombstone.
    pub deleted: usize,
}

/// Pulls `/v1/export`, parses it, and upserts every order.
///
/// A malformed or foreign file writes nothing: parsing finishes before the
/// first upsert. Tombstones are applied last, so a file that carries both a
/// row and its delete ends with the row gone, exactly like the phone.
pub fn pull_once(
    connection: &rusqlite::Connection,
    client: &ReportClient,
    source: &str,
    now_millis: i64,
) -> Result<SyncOutcome, String> {
    let text = client.export().map_err(|error| error.to_string())?;
    let parsed = parse_export(&text).map_err(|error| error.to_string())?;
    let mut items_by_order: std::collections::HashMap<i64, Vec<SavedItem>> =
        std::collections::HashMap::new();
    for parsed_item in &parsed.items {
        items_by_order
            .entry(parsed_item.order_id)
            .or_default()
            .push(SavedItem {
                order_id: parsed_item.order_id,
                id: parsed_item.item.id,
                product_id: parsed_item.item.product_id.clone(),
                name: parsed_item.item.name.clone(),
                price: parsed_item.item.price,
                qty: parsed_item.item.qty,
            });
    }
    let mut outcome = SyncOutcome::default();
    for row in &parsed.orders {
        let saved = SavedOrder {
            id: row.id,
            created_at: row.created_at,
            updated_at: row.updated_at,
            grand_total: row.grand_total,
            customer_name: row.customer_name.clone(),
            payment_method: row.payment_method.clone(),
        };
        match store::upsert_order_with_uid(connection, &saved, &row.uid) {
            Ok(Some(local_id)) => {
                // Items belong to the id the copy already had, which may
                // differ from the phone id after a reinstall.
                if let Some(items) = items_by_order.get(&row.id) {
                    let mut local_items = items.clone();
                    for item in &mut local_items {
                        item.order_id = local_id;
                    }
                    store::replace_items(connection, local_id, &local_items)
                        .map_err(|error| error.to_string())?;
                }
                outcome.written += 1;
            }
            Ok(None) => outcome.skipped += 1,
            Err(error) => return Err(error.to_string()),
        }
    }
    for tombstone in &parsed.tombstones {
        if tombstone.table != "orders" {
            // Purchases, catalog, payment methods, and the store row are not
            // part of the desktop copy yet; counting them would report a
            // delete that never happened.
            continue;
        }
        let removed = store::delete_order_by_uid(connection, &tombstone.key, tombstone.deleted_at)
            .map_err(|error| error.to_string())?;
        outcome.deleted += removed;
    }
    store::save_sync_state(connection, source, now_millis, None)
        .map_err(|error| error.to_string())?;
    Ok(outcome)
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::transfer::checksum;
    use std::io::{Read, Write};
    use std::net::TcpListener;

    /// One-shot HTTP server returning `body` for any request.
    fn serve(body: String) -> (u16, std::thread::JoinHandle<()>) {
        let listener = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let handle = std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            let mut buffer = [0u8; 4096];
            let _ = stream.read(&mut buffer);
            let response = format!(
                "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{}",
                body.len(),
                body
            );
            stream.write_all(response.as_bytes()).unwrap();
        });
        (port, handle)
    }

    fn export_with(orders: &str) -> String {
        let meta = r#"{"type":"meta","format":"shop-yoo-data","version":1,"db_schema":17,"exported_at":"2026-12-19T08:00:00Z"}"#;
        let content = format!("{meta}\n{orders}");
        format!(
            "{content}{{\"type\":\"footer\",\"sha256\":\"{}\"}}\n",
            checksum(&content)
        )
    }

    fn memory() -> rusqlite::Connection {
        let connection = rusqlite::Connection::open_in_memory().unwrap();
        connection
            .execute_batch(
                "CREATE TABLE copy_orders (
                     id INTEGER PRIMARY KEY NOT NULL,
                     uid TEXT NOT NULL DEFAULT '',
                     created_at INTEGER NOT NULL,
                     updated_at INTEGER NOT NULL,
                     grand_total INTEGER NOT NULL,
                     customer_name TEXT NOT NULL,
                     payment_method TEXT NOT NULL
                 );
                 CREATE TABLE copy_meta (
                     id INTEGER PRIMARY KEY CHECK (id = 1),
                     source TEXT NOT NULL,
                     last_sync INTEGER NOT NULL,
                     cursor INTEGER
                 );",
            )
            .unwrap();
        connection
    }

    const ORDER: &str = r#"{"type":"order","row":{"id":1,"created_at":100,"updated_at":100,"grand_total":90000,"customer_name":"Ani","payment_method":"Tunai"}}"#;

    #[test]
    fn a_pull_writes_new_orders_and_skips_repeats() {
        let (port, server) = serve(export_with(&format!("{ORDER}\n")));
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        let connection = memory();

        assert_eq!(
            pull_once(&connection, &client, "SM-A176B", 1_000).unwrap(),
            SyncOutcome {
                written: 1,
                skipped: 0,
                deleted: 0
            }
        );
        server.join().unwrap();

        let (port, server) = serve(export_with(&format!("{ORDER}\n")));
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        assert_eq!(
            pull_once(&connection, &client, "SM-A176B", 2_000).unwrap(),
            SyncOutcome {
                written: 0,
                skipped: 1,
                deleted: 0
            }
        );
        server.join().unwrap();

        assert_eq!(store::orders(&connection).unwrap().len(), 1);
        assert_eq!(
            store::sync_state(&connection).unwrap(),
            Some(("SM-A176B".to_string(), 2_000, None))
        );
    }

    fn items_table(connection: &rusqlite::Connection) {
        connection
            .execute_batch(
                "CREATE TABLE copy_order_items (
                     order_id INTEGER NOT NULL,
                     id INTEGER NOT NULL,
                     product_id TEXT NOT NULL,
                     name TEXT NOT NULL,
                     price INTEGER NOT NULL,
                     qty INTEGER NOT NULL,
                     PRIMARY KEY (order_id, id)
                 );",
            )
            .unwrap();
    }

    fn v3_order(uid: &str, updated_at: i64) -> String {
        format!(
            r#"{{"type":"order","row":{{"id":5,"uid":"{uid}","customer_name":"Ani","payment_method":"Tunai","grand_total":90000,"created_at":100,"updated_at":{updated_at},"device_id":"android-b"}},"items":[{{"id":51,"product_id":"p1","name":"Pempek bulat","price":80000,"qty":1}}]}}"#
        )
    }

    fn v3_export(body: &str) -> String {
        let meta = r#"{"type":"meta","format":"shop-yoo-data","version":3,"db_schema":19,"exported_at":"2026-12-31T02:00:00Z","device_id":"android-b"}"#;
        let content = format!(
            "{meta}
{body}
"
        );
        format!(
            "{content}{{\"type\":\"footer\",\"lines\":9,\"sha256\":\"{}\"}}
",
            checksum(&content)
        )
    }

    #[test]
    fn an_order_deleted_on_the_phone_leaves_the_copy_without_its_items() {
        let connection = memory();
        items_table(&connection);

        let (port, server) = serve(v3_export(&format!(
            "{}
",
            v3_order("u-1", 500)
        )));
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        assert_eq!(
            pull_once(&connection, &client, "HP", 1_000)
                .unwrap()
                .written,
            1
        );
        server.join().unwrap();
        assert_eq!(
            store::items_between(&connection, 0, 10_000).unwrap().len(),
            1
        );

        let tombstone = r#"{"type":"tombstone","table":"orders","key":"u-1","deleted_at":600,"device_id":"android-b"}"#;
        let (port, server) = serve(v3_export(tombstone));
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        let outcome = pull_once(&connection, &client, "HP", 2_000).unwrap();
        server.join().unwrap();

        assert_eq!(outcome.deleted, 1);
        assert!(store::orders(&connection).unwrap().is_empty());
        assert!(store::items_between(&connection, 0, 10_000)
            .unwrap()
            .is_empty());
    }

    #[test]
    fn a_tombstone_older_than_the_last_edit_keeps_the_order() {
        let connection = memory();
        items_table(&connection);

        let (port, server) = serve(v3_export(&format!(
            "{}
",
            v3_order("u-1", 900)
        )));
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        pull_once(&connection, &client, "HP", 1_000).unwrap();
        server.join().unwrap();

        let tombstone = r#"{"type":"tombstone","table":"orders","key":"u-1","deleted_at":600,"device_id":"android-b"}"#;
        let (port, server) = serve(v3_export(tombstone));
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        let outcome = pull_once(&connection, &client, "HP", 2_000).unwrap();
        server.join().unwrap();

        assert_eq!(outcome.deleted, 0);
        assert_eq!(store::orders(&connection).unwrap().len(), 1);
    }

    #[test]
    fn a_reinstalled_phone_updates_the_same_order_instead_of_duplicating_it() {
        let connection = memory();
        items_table(&connection);

        let first = v3_order("u-1", 500);
        let (port, server) = serve(v3_export(&format!(
            "{first}
"
        )));
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        pull_once(&connection, &client, "HP", 1_000).unwrap();
        server.join().unwrap();

        let renumbered = v3_order("u-1", 700).replace(r#""id":5"#, r#""id":31"#);
        let (port, server) = serve(v3_export(&format!(
            "{renumbered}
"
        )));
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        pull_once(&connection, &client, "HP", 2_000).unwrap();
        server.join().unwrap();

        let rows = store::orders(&connection).unwrap();
        assert_eq!(rows.len(), 1, "the uid, not the phone id, is the key");
        assert_eq!(rows[0].updated_at, 700);
        assert_eq!(
            store::items_between(&connection, 0, 10_000).unwrap().len(),
            1
        );
    }

    #[test]
    fn a_bad_checksum_writes_nothing() {
        let body = export_with(&format!("{ORDER}\n")).replace("90000", "1");
        let (port, server) = serve(body);
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        let connection = memory();

        assert!(pull_once(&connection, &client, "HP", 1_000).is_err());
        server.join().unwrap();
        assert!(store::orders(&connection).unwrap().is_empty());
        assert_eq!(store::sync_state(&connection).unwrap(), None);
    }

    fn order_line(id: i64) -> String {
        format!(
            r#"{{"type":"order","row":{{"id":{id},"created_at":{id}00,"updated_at":{id}00,"grand_total":{id}000,"customer_name":"Pelanggan {id}","payment_method":"Tunai"}}}}"#
        )
    }

    #[test]
    fn a_write_failure_keeps_the_prefix_and_a_rerun_finishes() {
        let body = export_with(&format!(
            "{}\n{}\n{}\n",
            order_line(1),
            order_line(2),
            order_line(3)
        ));
        let connection = memory();
        connection
            .execute_batch(
                "CREATE TRIGGER fail_order_2 BEFORE INSERT ON copy_orders
                 WHEN NEW.id = 2
                 BEGIN SELECT RAISE(ABORT, 'boom'); END;",
            )
            .unwrap();

        let (port, server) = serve(body.clone());
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        assert!(pull_once(&connection, &client, "HP", 1_000).is_err());
        server.join().unwrap();

        let ids: Vec<i64> = store::orders(&connection)
            .unwrap()
            .into_iter()
            .map(|order| order.id)
            .collect();
        assert_eq!(ids, vec![1]);
        assert_eq!(store::sync_state(&connection).unwrap(), None);

        connection
            .execute_batch("DROP TRIGGER fail_order_2;")
            .unwrap();
        let (port, server) = serve(body);
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        assert_eq!(
            pull_once(&connection, &client, "HP", 2_000).unwrap(),
            SyncOutcome {
                written: 2,
                skipped: 1,
                deleted: 0
            }
        );
        server.join().unwrap();

        let ids: Vec<i64> = store::orders(&connection)
            .unwrap()
            .into_iter()
            .map(|order| order.id)
            .collect();
        assert_eq!(ids, vec![3, 2, 1]);
        assert_eq!(
            store::sync_state(&connection).unwrap(),
            Some(("HP".to_string(), 2_000, None))
        );
    }

    fn order_with_items(id: i64, created_at: i64, total: i64) -> String {
        format!(
            r#"{{"type":"order","row":{{"id":{id},"created_at":{created_at},"updated_at":{created_at},"grand_total":{total},"customer_name":"Pelanggan {id}","payment_method":"Tunai"}},"items":[{{"id":{id}1,"product_id":"1","name":"Pempek bulat","price":80000,"qty":2}},{{"id":{id}2,"product_id":"2","name":"Pemsoy","price":50000,"qty":1}}]}}"#
        )
    }

    #[test]
    fn items_follow_their_orders_into_the_copy() {
        let day = 1_776_000_000_000i64;
        let body = export_with(&format!(
            "{}\n{}\n",
            order_with_items(1, day, 210_000),
            order_with_items(2, day + 86_400_000, 210_000)
        ));
        let (port, server) = serve(body);
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        let connection = memory();
        connection
            .execute_batch(
                "CREATE TABLE copy_order_items (
                     order_id INTEGER NOT NULL,
                     id INTEGER NOT NULL,
                     product_id TEXT NOT NULL,
                     name TEXT NOT NULL,
                     price INTEGER NOT NULL,
                     qty INTEGER NOT NULL,
                     PRIMARY KEY (order_id, id)
                 );",
            )
            .unwrap();

        assert_eq!(
            pull_once(&connection, &client, "HP", 1_000).unwrap(),
            SyncOutcome {
                written: 2,
                skipped: 0,
                deleted: 0
            }
        );
        server.join().unwrap();

        let day2 = day + 86_400_000;
        let first = store::orders_between(&connection, day, day2).unwrap();
        let first_items = store::items_between(&connection, day, day2).unwrap();
        let summary = crate::report::summarize(&first, &first_items);
        assert_eq!(summary.order_count, 1);
        assert_eq!(summary.products.len(), 2);
        assert_eq!(summary.products[0].name, "Pempek bulat");
        assert_eq!(summary.products[0].qty, 2);

        let second = store::orders_between(&connection, day2, day2 + 1).unwrap();
        assert_eq!(second.len(), 1);
    }
}
