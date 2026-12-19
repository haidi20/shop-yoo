//! Pulls the phone data into the local copy.
//!
//! Polling is the default (one request every [`POLL_INTERVAL`]); a live
//! WebSocket can be added later without changing the store contract.

use std::time::Duration;

use crate::net::client::ReportClient;
use crate::store::{self, SavedOrder};
use crate::transfer::parse_export;

/// How often the desktop asks the phone for changes.
pub const POLL_INTERVAL: Duration = Duration::from_secs(60);

/// What one pull changed in the local copy.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub struct SyncOutcome {
    pub written: usize,
    pub skipped: usize,
}

/// Pulls `/v1/export`, parses it, and upserts every order.
///
/// A malformed or foreign file writes nothing: parsing finishes before the
/// first upsert.
pub fn pull_once(
    connection: &rusqlite::Connection,
    client: &ReportClient,
    source: &str,
    now_millis: i64,
) -> Result<SyncOutcome, String> {
    let text = client.export().map_err(|error| error.to_string())?;
    let parsed = parse_export(&text).map_err(|error| error.to_string())?;
    let mut outcome = SyncOutcome::default();
    for row in parsed.orders {
        let saved = SavedOrder {
            id: row.id,
            created_at: row.created_at,
            updated_at: row.updated_at,
            grand_total: row.grand_total,
            customer_name: row.customer_name,
            payment_method: row.payment_method,
        };
        match store::upsert_order(connection, &saved) {
            Ok(true) => outcome.written += 1,
            Ok(false) => outcome.skipped += 1,
            Err(error) => return Err(error.to_string()),
        }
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
                skipped: 0
            }
        );
        server.join().unwrap();

        let (port, server) = serve(export_with(&format!("{ORDER}\n")));
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        assert_eq!(
            pull_once(&connection, &client, "SM-A176B", 2_000).unwrap(),
            SyncOutcome {
                written: 0,
                skipped: 1
            }
        );
        server.join().unwrap();

        assert_eq!(store::orders(&connection).unwrap().len(), 1);
        assert_eq!(
            store::sync_state(&connection).unwrap(),
            Some(("SM-A176B".to_string(), 2_000, None))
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
                skipped: 1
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
}
