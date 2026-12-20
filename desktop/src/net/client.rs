//! Minimal REST client for `/v1/hello`, `/v1/pair`, `/v1/report`, and
//! `/v1/export` served by the phone.

use crate::model::ReportRequest;
use crate::model::ReportResult;

/// Failure that the UI can show without exposing internals.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ClientError {
    /// The phone could not be reached at all.
    Unreachable(String),
    /// The phone answered with a non-success status.
    Status { code: u16, body: String },
    /// The body did not match the expected shape.
    Malformed(String),
}

impl std::fmt::Display for ClientError {
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            Self::Unreachable(reason) => write!(formatter, "Tidak bisa terhubung: {reason}"),
            Self::Status { code, body } => write!(formatter, "HP menolak ({code}): {body}"),
            Self::Malformed(reason) => write!(formatter, "Jawaban HP tidak dikenali: {reason}"),
        }
    }
}

impl std::error::Error for ClientError {}

/// Parsed `/v1/hello` payload.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HelloInfo {
    pub store_name: String,
    pub app_version: String,
    pub time_zone: String,
}

/// Reads a `"key":"value"` pair without a JSON dependency.
fn string_field(body: &str, key: &str) -> Option<String> {
    let needle = format!("\"{key}\"");
    let start = body.find(&needle)? + needle.len();
    let rest = &body[start..];
    let colon = rest.find(':')?;
    let rest = rest[colon + 1..].trim_start();
    let rest = rest.strip_prefix('"')?;
    let end = rest.find('"')?;
    Some(rest[..end].to_string())
}

/// Parses the flat object returned by `/v1/hello`.
pub fn parse_hello(body: &str) -> Result<HelloInfo, ClientError> {
    Ok(HelloInfo {
        store_name: string_field(body, "store_name")
            .ok_or_else(|| ClientError::Malformed("store_name hilang".to_string()))?,
        app_version: string_field(body, "app_version")
            .ok_or_else(|| ClientError::Malformed("app_version hilang".to_string()))?,
        time_zone: string_field(body, "time_zone")
            .ok_or_else(|| ClientError::Malformed("time_zone hilang".to_string()))?,
    })
}

/// Client bound to one phone and its session token.
pub struct ReportClient {
    base_url: String,
    token: String,
}

impl std::fmt::Debug for ReportClient {
    /// The token is a secret: never print it, even in a panic message.
    fn fmt(&self, formatter: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        formatter
            .debug_struct("ReportClient")
            .field("base_url", &self.base_url)
            .field("token", &"<redacted>")
            .finish()
    }
}

impl ReportClient {
    /// Creates a client for `host:port` after the user allowed the session.
    pub fn new(host: &str, port: u16, token: String) -> Self {
        Self {
            base_url: format!("http://{host}:{port}"),
            token,
        }
    }

    fn get(&self, path: &str) -> Result<String, ClientError> {
        let url = format!("{}{}", self.base_url, path);
        match ureq::get(&url)
            .header("Authorization", &format!("Bearer {}", self.token))
            .call()
        {
            Ok(response) => response
                .into_body()
                .read_to_string()
                .map_err(|error| ClientError::Unreachable(error.to_string())),
            Err(ureq::Error::StatusCode(code)) => Err(ClientError::Status {
                code,
                body: String::new(),
            }),
            Err(error) => Err(ClientError::Unreachable(error.to_string())),
        }
    }

    /// Reads the store identity shown in the connect screen.
    pub fn hello(&self) -> Result<HelloInfo, ClientError> {
        parse_hello(&self.get("/v1/hello")?)
    }

    /// Streams the JSONL exchange file used to fill the local copy.
    pub fn export(&self) -> Result<String, ClientError> {
        self.get("/v1/export?format=jsonl")
    }

    /// Fetch for the report body; JSON parsing arrives with the phone server.
    pub fn report(&self, request: &ReportRequest) -> Result<ReportResult, ClientError> {
        let body = self.get(&format!("/v1/report?{}", request.query()))?;
        Err(ClientError::Malformed(format!(
            "parser laporan belum tersedia ({} byte)",
            body.len()
        )))
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn hello_reads_the_three_fields() {
        let body = r#"{"store_name":"Cemilin Pempek","app_version":"1.4.2 (12)","time_zone":"Asia/Makassar"}"#;
        assert_eq!(
            parse_hello(body).unwrap(),
            HelloInfo {
                store_name: "Cemilin Pempek".to_string(),
                app_version: "1.4.2 (12)".to_string(),
                time_zone: "Asia/Makassar".to_string(),
            }
        );
    }

    #[test]
    fn hello_rejects_a_missing_field() {
        assert!(matches!(
            parse_hello(r#"{"store_name":"X"}"#),
            Err(ClientError::Malformed(_))
        ));
    }

    /// One-shot HTTP server answering with `status` and `body`.
    fn serve(status: u16, body: &'static str) -> u16 {
        use std::io::{Read, Write};
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        std::thread::spawn(move || {
            let (mut stream, _) = listener.accept().unwrap();
            let mut buffer = [0u8; 4096];
            let _ = stream.read(&mut buffer);
            let reason = if status == 200 { "OK" } else { "Error" };
            let response = format!(
                "HTTP/1.1 {status} {reason}\r\nContent-Type: application/json\r\nContent-Length: {}\r\nConnection: close\r\n\r\n{body}",
                body.len()
            );
            stream.write_all(response.as_bytes()).unwrap();
        });
        port
    }

    #[test]
    fn a_rejected_request_is_a_status_error() {
        let port = serve(403, "{\"error\":\"token\"}");
        let client = ReportClient::new("127.0.0.1", port, "bad".to_string());
        assert!(matches!(
            client.hello(),
            Err(ClientError::Status { code: 403, .. })
        ));
    }

    #[test]
    fn a_server_error_is_a_status_error() {
        let port = serve(500, "boom");
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        assert!(matches!(
            client.hello(),
            Err(ClientError::Status { code: 500, .. })
        ));
    }

    #[test]
    fn a_closed_port_is_unreachable() {
        let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
        let port = listener.local_addr().unwrap().port();
        drop(listener);
        let client = ReportClient::new("127.0.0.1", port, "tok".to_string());
        assert!(matches!(client.hello(), Err(ClientError::Unreachable(_))));
    }

    #[test]
    fn the_debug_output_hides_the_token() {
        let client = ReportClient::new("127.0.0.1", 8765, "rahasia-sekali".to_string());
        let text = format!("{client:?}");
        assert!(text.contains("<redacted>"), "{text}");
        assert!(!text.contains("rahasia-sekali"), "{text}");
    }
}
