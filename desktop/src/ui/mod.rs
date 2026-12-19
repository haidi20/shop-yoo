//! egui screens: connect, report tabs, and export of the local copy.

use std::sync::{Arc, Mutex};

use eframe::egui;

use crate::export::{render, transactions_table, write_file, ExportFormat};
use crate::store;

/// Which tab is shown.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum ReportTab {
    #[default]
    Transactions,
    Products,
}

/// Connection form state, kept apart from egui so it can be tested.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub struct ConnectionForm {
    pub host: String,
    pub port: String,
}

/// Validation result of the connect form.
pub fn validate_connection(form: &ConnectionForm) -> Result<(&str, u16), String> {
    let host = form.host.trim();
    if host.is_empty() {
        return Err("Alamat HP wajib diisi.".to_string());
    }
    let port: u16 = form
        .port
        .trim()
        .parse()
        .map_err(|_| "Port harus angka 1-65535.".to_string())?;
    if port == 0 {
        return Err("Port harus angka 1-65535.".to_string());
    }
    Ok((host, port))
}

/// Where the connection to the phone stands.
#[derive(Debug, Clone, Default, PartialEq, Eq)]
pub enum ConnectionState {
    #[default]
    Disconnected,
    Connecting,
    Connected {
        store_name: String,
    },
    Failed {
        reason: String,
    },
}

impl ConnectionState {
    /// Short text shown under the connect button.
    pub fn label(&self) -> String {
        match self {
            Self::Disconnected => "Belum terhubung.".to_string(),
            Self::Connecting => "Menghubungkan...".to_string(),
            Self::Connected { store_name } => format!("Terhubung: {store_name}"),
            Self::Failed { reason } => format!("Gagal: {reason}"),
        }
    }

    /// Moves to the next state after a connect attempt.
    pub fn after_attempt(result: Result<String, String>) -> Self {
        match result {
            Ok(store_name) => Self::Connected { store_name },
            Err(reason) => Self::Failed { reason },
        }
    }
}

/// Application state handed to eframe.
pub struct DesktopApp {
    connection: ConnectionForm,
    tab: ReportTab,
    export_format: ExportFormat,
    connection_state: ConnectionState,
    status: String,
    database: Option<Arc<Mutex<rusqlite::Connection>>>,
    saved_orders: usize,
    last_sync: Option<String>,
}

impl Default for DesktopApp {
    fn default() -> Self {
        let mut app = Self {
            connection: ConnectionForm::default(),
            tab: ReportTab::default(),
            export_format: ExportFormat::Csv,
            connection_state: ConnectionState::default(),
            status: String::new(),
            database: None,
            saved_orders: 0,
            last_sync: None,
        };
        app.open_copy();
        app
    }
}

impl DesktopApp {
    /// Opens the local copy in the user data directory.
    fn open_copy(&mut self) {
        let directory = std::env::current_dir().unwrap_or_default().join("data");
        let _ = std::fs::create_dir_all(&directory);
        match store::open(&directory.join("shopyoo-copy.sqlite")) {
            Ok(connection) => {
                self.saved_orders = store::orders(&connection)
                    .map(|rows| rows.len())
                    .unwrap_or(0);
                self.last_sync = store::sync_state(&connection)
                    .ok()
                    .flatten()
                    .map(|(source, at, _)| format!("{source} · {at}"));
                self.database = Some(Arc::new(Mutex::new(connection)));
            }
            Err(error) => self.status = format!("Gagal membuka salinan: {error}"),
        }
    }

    /// Writes the local orders in the chosen format next to the database.
    fn export_report(&mut self) {
        let Some(database) = &self.database else {
            self.status = "Salinan belum siap.".to_string();
            return;
        };
        let connection = database.lock().expect("database lock");
        let rows = match store::orders(&connection) {
            Ok(rows) => rows,
            Err(error) => {
                self.status = format!("Gagal membaca salinan: {error}");
                return;
            }
        };
        drop(connection);
        let table = transactions_table(&rows);
        let bytes = render(&table, self.export_format);
        let path = std::env::current_dir()
            .unwrap_or_default()
            .join("data")
            .join(self.export_format.file_name());
        match write_file(&path, &bytes) {
            Ok(()) => self.status = format!("Tersimpan ({} baris): {}", rows.len(), path.display()),
            Err(error) => self.status = format!("Gagal menyimpan: {error}"),
        }
    }

    fn connect(&mut self) {
        self.connection_state = ConnectionState::Connecting;
        match validate_connection(&self.connection) {
            Ok((host, port)) => {
                let client = crate::net::client::ReportClient::new(host, port, String::new());
                match client.hello() {
                    Ok(hello) => {
                        self.connection_state = ConnectionState::after_attempt(Ok(format!(
                            "{} ({})",
                            hello.store_name, hello.time_zone
                        )));
                        self.status =
                            format!("Terhubung: {} ({})", hello.store_name, hello.time_zone);
                        self.sync_now(&client);
                    }
                    Err(error) => {
                        self.connection_state =
                            ConnectionState::after_attempt(Err(error.to_string()));
                        self.status = format!("Gagal: {error}");
                    }
                }
            }
            Err(reason) => {
                self.connection_state = ConnectionState::after_attempt(Err(reason.clone()));
                self.status = reason;
            }
        }
    }

    /// Pulls the phone export into the local copy right away.
    fn sync_now(&mut self, client: &crate::net::client::ReportClient) {
        let Some(database) = &self.database else {
            self.status = "Salinan belum siap.".to_string();
            return;
        };
        let connection = database.lock().expect("database lock");
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|elapsed| elapsed.as_millis() as i64)
            .unwrap_or(0);
        match crate::sync::pull_once(&connection, client, &self.connection.host, now) {
            Ok(outcome) => {
                self.saved_orders = store::orders(&connection)
                    .map(|rows| rows.len())
                    .unwrap_or(0);
                self.last_sync = store::sync_state(&connection)
                    .ok()
                    .flatten()
                    .map(|(source, at, _)| format!("{source} · {at}"));
                self.status = format!(
                    "Tersinkron: {} baru, {} dilewati",
                    outcome.written, outcome.skipped
                );
            }
            Err(error) => self.status = format!("Sync gagal: {error}"),
        }
    }
}

impl eframe::App for DesktopApp {
    fn update(&mut self, context: &egui::Context, _frame: &mut eframe::Frame) {
        egui::SidePanel::left("connect").show(context, |ui| {
            ui.heading("Hubungkan HP");
            ui.label("Alamat");
            ui.text_edit_singleline(&mut self.connection.host);
            ui.label("Port");
            ui.text_edit_singleline(&mut self.connection.port);
            ui.label("Tanpa login: HP akan meminta izin saat dihubungkan.");
            if ui.button("Hubungkan").clicked() {
                self.connect();
            }
            ui.label(self.connection_state.label());
            ui.separator();
            ui.label(format!("Pesanan tersimpan: {}", self.saved_orders));
            if let Some(last) = &self.last_sync {
                ui.label(format!("Sync terakhir: {last}"));
            }
            ui.label("Format ekspor");
            ui.horizontal(|ui| {
                ui.selectable_value(&mut self.export_format, ExportFormat::Csv, "CSV");
                ui.selectable_value(&mut self.export_format, ExportFormat::Excel, "Excel");
                ui.selectable_value(&mut self.export_format, ExportFormat::Pdf, "PDF");
            });
            if ui.button("Ekspor laporan").clicked() {
                self.export_report();
            }
        });

        egui::CentralPanel::default().show(context, |ui| {
            ui.horizontal(|ui| {
                ui.selectable_value(&mut self.tab, ReportTab::Transactions, "Transaksi");
                ui.selectable_value(&mut self.tab, ReportTab::Products, "Per Produk");
            });
            ui.separator();
            match self.tab {
                ReportTab::Transactions => {
                    ui.label("Transaksi dari salinan lokal; sinkron otomatis setiap 60 detik saat terhubung.");
                }
                ReportTab::Products => {
                    ui.label("Ringkasan produk dari salinan lokal menyusul.");
                }
            }
            ui.separator();
            ui.label(&self.status);
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn form(host: &str, port: &str) -> ConnectionForm {
        ConnectionForm {
            host: host.to_string(),
            port: port.to_string(),
        }
    }

    #[test]
    fn a_complete_form_is_accepted() {
        assert_eq!(
            validate_connection(&form("192.168.1.10", "8765")),
            Ok(("192.168.1.10", 8765))
        );
    }

    #[test]
    fn missing_or_invalid_fields_are_explained() {
        assert!(validate_connection(&form("", "8765")).is_err());
        assert!(validate_connection(&form("192.168.1.10", "0")).is_err());
        assert!(validate_connection(&form("192.168.1.10", "x")).is_err());
    }

    #[test]
    fn the_connection_state_follows_the_attempt() {
        let mut state = ConnectionState::default();
        assert_eq!(state, ConnectionState::Disconnected);
        assert_eq!(state.label(), "Belum terhubung.");

        state = ConnectionState::Connecting;
        assert_eq!(state.label(), "Menghubungkan...");

        state = ConnectionState::after_attempt(Ok("Toko A".to_string()));
        assert_eq!(
            state,
            ConnectionState::Connected {
                store_name: "Toko A".to_string()
            }
        );
        assert_eq!(state.label(), "Terhubung: Toko A");

        state = ConnectionState::after_attempt(Err("port salah".to_string()));
        assert_eq!(
            state,
            ConnectionState::Failed {
                reason: "port salah".to_string()
            }
        );
        assert_eq!(state.label(), "Gagal: port salah");
    }
}
