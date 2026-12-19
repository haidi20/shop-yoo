//! Live updates over WebSocket with reconnect and backoff.
//!
//! The phone is the server (`/v1/live`); the desktop only receives small
//! events `{table, id, updated_at}` and then pulls the delta over REST.

use std::net::TcpStream;
use std::time::Duration;

use tungstenite::stream::MaybeTlsStream;
use tungstenite::{connect, Message, WebSocket};

/// Reconnect delays: 1 s, 2 s, 4 s, ... capped at [`MAX_BACKOFF`].
pub const BASE_BACKOFF: Duration = Duration::from_secs(1);
pub const MAX_BACKOFF: Duration = Duration::from_secs(60);

/// One change announced by the phone.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LiveEvent {
    pub table: String,
    pub id: i64,
    pub updated_at: i64,
}

/// Parses the event body sent by the phone.
pub fn parse_event(body: &str) -> Option<LiveEvent> {
    let value: serde_json::Value = serde_json::from_str(body).ok()?;
    Some(LiveEvent {
        table: value.get("table")?.as_str()?.to_string(),
        id: value.get("id")?.as_i64()?,
        updated_at: value.get("updated_at")?.as_i64()?,
    })
}

/// Backoff for the `attempt`-th failed reconnect (0-based).
pub fn backoff(attempt: u32) -> Duration {
    BASE_BACKOFF
        .saturating_mul(1 << attempt.min(6))
        .min(MAX_BACKOFF)
}

type Socket = WebSocket<MaybeTlsStream<TcpStream>>;

/// Open connection to the phone's `/v1/live`.
pub struct LiveConnection {
    socket: Socket,
}

/// Result of one reconnect round.
pub enum Reconnect {
    /// Connected again after `attempts` failed tries.
    Connected {
        connection: Box<LiveConnection>,
        attempts: u32,
    },
    /// Gave up after the attempt budget.
    GaveUp { attempts: u32 },
}

impl std::fmt::Debug for Reconnect {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Connected { attempts, .. } => write!(f, "Connected {{ attempts: {attempts} }}"),
            Self::GaveUp { attempts } => write!(f, "GaveUp {{ attempts: {attempts} }}"),
        }
    }
}

impl PartialEq for Reconnect {
    fn eq(&self, other: &Self) -> bool {
        match (self, other) {
            (
                Self::Connected { attempts: left, .. },
                Self::Connected {
                    attempts: right, ..
                },
            ) => left == right,
            (Self::GaveUp { attempts: left }, Self::GaveUp { attempts: right }) => left == right,
            _ => false,
        }
    }
}

impl Eq for Reconnect {}

impl LiveConnection {
    /// Retries `open` with exponential backoff, at most `max_attempts` times.
    ///
    /// `wait` is called between tries so tests can pass a no-op instead of
    /// sleeping for real.
    pub fn reconnect<W: FnMut(Duration)>(
        host: &str,
        port: u16,
        max_attempts: u32,
        mut wait: W,
    ) -> Reconnect {
        for attempt in 0..max_attempts {
            if attempt > 0 {
                wait(backoff(attempt - 1));
            }
            if let Ok(connection) = Self::open(host, port) {
                return Reconnect::Connected {
                    connection: Box::new(connection),
                    attempts: attempt + 1,
                };
            }
        }
        Reconnect::GaveUp {
            attempts: max_attempts,
        }
    }
}

impl LiveConnection {
    /// Connects to `ws://host:port/v1/live`.
    pub fn open(host: &str, port: u16) -> Result<Self, String> {
        let url = format!("ws://{host}:{port}/v1/live");
        let (socket, _response) = connect(url).map_err(|error| error.to_string())?;
        Ok(Self { socket })
    }

    /// Next event, or `None` when the phone closed the socket.
    pub fn next_event(&mut self) -> Result<Option<LiveEvent>, String> {
        loop {
            match self.socket.read().map_err(|error| error.to_string())? {
                Message::Text(text) => return Ok(parse_event(&text)),
                Message::Close(_) => return Ok(None),
                Message::Ping(payload) => {
                    self.socket
                        .send(Message::Pong(payload))
                        .map_err(|error| error.to_string())?;
                }
                _ => {}
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn events_are_parsed_and_bad_bodies_ignored() {
        assert_eq!(
            parse_event(r#"{"table":"orders","id":7,"updated_at":123}"#),
            Some(LiveEvent {
                table: "orders".to_string(),
                id: 7,
                updated_at: 123
            })
        );
        assert_eq!(parse_event(r#"{"table":"orders"}"#), None);
        assert_eq!(parse_event("not json"), None);
    }

    #[test]
    fn backoff_grows_then_caps() {
        assert_eq!(backoff(0), Duration::from_secs(1));
        assert_eq!(backoff(1), Duration::from_secs(2));
        assert_eq!(backoff(3), Duration::from_secs(8));
        assert_eq!(backoff(20), MAX_BACKOFF);
    }

    #[test]
    fn an_event_arrives_over_a_real_socket() {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        let server = std::thread::spawn(move || {
            let (stream, _) = listener.accept().unwrap();
            let mut socket = tungstenite::accept(stream).unwrap();
            socket
                .send(Message::Text(
                    r#"{"table":"orders","id":7,"updated_at":123}"#.into(),
                ))
                .unwrap();
            socket.send(Message::Close(None)).unwrap();
        });

        let mut connection = LiveConnection::open("127.0.0.1", port).unwrap();
        assert_eq!(
            connection.next_event().unwrap(),
            Some(LiveEvent {
                table: "orders".to_string(),
                id: 7,
                updated_at: 123
            })
        );
        assert_eq!(connection.next_event().unwrap(), None);
        server.join().unwrap();
    }

    #[test]
    fn reconnect_succeeds_after_the_first_tries_fail() {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();

        let server = std::thread::spawn(move || {
            // Close the first two connections before the handshake so the
            // client fails deterministically and has to retry.
            for _ in 0..2 {
                let (stream, _) = listener.accept().unwrap();
                drop(stream);
            }
            let (stream, _) = listener.accept().unwrap();
            let mut socket = tungstenite::accept(stream).unwrap();
            socket.send(Message::Close(None)).unwrap();
        });

        let result = LiveConnection::reconnect("127.0.0.1", port, 50, |_| {});
        server.join().unwrap();
        assert!(
            matches!(result, Reconnect::Connected { attempts: 3, .. }),
            "{result:?}"
        );
    }

    #[test]
    fn reconnect_gives_up_after_the_budget() {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        drop(listener);

        let result = LiveConnection::reconnect("127.0.0.1", port, 3, |_| {});
        assert_eq!(result, Reconnect::GaveUp { attempts: 3 });
    }
}
