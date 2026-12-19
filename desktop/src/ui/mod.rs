//! egui screens: connect, report tabs, and export of the local copy.

use std::sync::{Arc, Mutex};

use eframe::egui;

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
    pub token: String,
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
    if form.token.trim().is_empty() {
        return Err("Token wajib diisi.".to_string());
    }
    Ok((host, port))
}

/// Application state handed to eframe.
pub struct DesktopApp {
    connection: ConnectionForm,
    tab: ReportTab,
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
            status: "Belum terhubung.".to_string(),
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

    /// Writes the local orders as CSV next to the database.
    fn export_csv(&mut self) {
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
        let mut csv = String::from("id;tanggal;pelanggan;metode_bayar;total\n");
        for row in &rows {
            csv.push_str(&format!(
                "{};{};{};{};{}\n",
                row.id,
                row.created_at,
                row.customer_name.replace(';', ","),
                row.payment_method.replace(';', ","),
                row.grand_total
            ));
        }
        let path = std::env::current_dir()
            .unwrap_or_default()
            .join("data")
            .join("salinan-transaksi.csv");
        match std::fs::write(&path, csv) {
            Ok(()) => self.status = format!("Tersimpan: {}", path.display()),
            Err(error) => self.status = format!("Gagal menyimpan: {error}"),
        }
    }

    fn connect(&mut self) {
        match validate_connection(&self.connection) {
            Ok((_host, _port)) => {
                self.status = "Menghubungkan... (HTTP client menyusul)".to_string();
            }
            Err(reason) => self.status = reason,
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
            ui.label("Token");
            ui.text_edit_singleline(&mut self.connection.token);
            if ui.button("Hubungkan").clicked() {
                self.connect();
            }
            ui.separator();
            ui.label(format!("Pesanan tersimpan: {}", self.saved_orders));
            if let Some(last) = &self.last_sync {
                ui.label(format!("Sync terakhir: {last}"));
            }
            if ui.button("Ekspor CSV").clicked() {
                self.export_csv();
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
                    ui.label("Belum ada data langsung; tampilkan salinan lokal.");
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

    fn form(host: &str, port: &str, token: &str) -> ConnectionForm {
        ConnectionForm {
            host: host.to_string(),
            port: port.to_string(),
            token: token.to_string(),
        }
    }

    #[test]
    fn a_complete_form_is_accepted() {
        assert_eq!(
            validate_connection(&form("192.168.1.10", "8765", "abc")),
            Ok(("192.168.1.10", 8765))
        );
    }

    #[test]
    fn missing_or_invalid_fields_are_explained() {
        assert!(validate_connection(&form("", "8765", "abc")).is_err());
        assert!(validate_connection(&form("192.168.1.10", "0", "abc")).is_err());
        assert!(validate_connection(&form("192.168.1.10", "x", "abc")).is_err());
        assert!(validate_connection(&form("192.168.1.10", "8765", " ")).is_err());
    }
}
