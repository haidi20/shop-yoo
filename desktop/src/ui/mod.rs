//! egui screens: connect, report tabs, and export of the local copy.

use std::sync::{Arc, Mutex};

use chrono::NaiveDate;
use eframe::egui;

use crate::export::{render, transactions_table, write_file, ExportFormat};
use crate::report::{self, Period, Preset, Summary};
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

/// Reads `dd/mm/yyyy` (also `d-m-yyyy`) as a date.
pub fn parse_day(text: &str) -> Option<NaiveDate> {
    let text = text.trim();
    let separator = if text.contains('/') { '/' } else { '-' };
    let mut parts = text.split(separator);
    let day: u32 = parts.next()?.trim().parse().ok()?;
    let month: u32 = parts.next()?.trim().parse().ok()?;
    let year: i32 = parts.next()?.trim().parse().ok()?;
    if parts.next().is_some() {
        return None;
    }
    NaiveDate::from_ymd_opt(year, month, day)
}

/// Store zone, falling back to WITA for an unknown name.
pub fn store_zone() -> chrono_tz::Tz {
    report::DEFAULT_ZONE
        .parse()
        .unwrap_or(chrono_tz::Asia::Makassar)
}

/// How much horizontal room the window has.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Layout {
    /// Phone-sized window: one column, side panel folded at the top.
    Compact,
    /// Small laptop: side panel stays, dense rows.
    Medium,
    /// Wide monitor: full panel and labels.
    Wide,
}

/// Breakpoints in logical points, tested at 320/375/414/768/1024/1440.
pub fn layout_for(width: f32) -> Layout {
    if width < 720.0 {
        Layout::Compact
    } else if width < 1100.0 {
        Layout::Medium
    } else {
        Layout::Wide
    }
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
    transactions_period: Period,
    products_period: Period,
    range_start: String,
    range_end: String,
    transactions_summary: Summary,
    products_summary: Summary,
    shown_periods: (Period, Period),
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
            transactions_period: Period::default(),
            products_period: Period::default(),
            range_start: String::new(),
            range_end: String::new(),
            transactions_summary: Summary::default(),
            products_summary: Summary::default(),
            shown_periods: (Period::default(), Period::default()),
        };
        app.open_copy();
        app.refresh_reports(true);
        app
    }
}

impl DesktopApp {
    /// Recomputes both tabs when their period changed (or when forced).
    fn refresh_reports(&mut self, force: bool) {
        let periods = (
            self.transactions_period.clone(),
            self.products_period.clone(),
        );
        if !force && periods == self.shown_periods {
            return;
        }
        let Some(database) = &self.database else {
            return;
        };
        let connection = database.lock().expect("database lock");
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|elapsed| elapsed.as_millis() as i64)
            .unwrap_or(0);
        let zone = store_zone();
        let read = |period: &Period| -> Summary {
            let (from, to) = period.bounds(now, zone);
            let orders = store::orders_between(&connection, from, to).unwrap_or_default();
            let items = store::items_between(&connection, from, to).unwrap_or_default();
            let mut summary = report::summarize(&orders, &items);
            report::fill_daily(&mut summary, &orders, from, to, zone);
            summary
        };
        self.transactions_summary = read(&periods.0);
        self.products_summary = read(&periods.1);
        self.shown_periods = periods;
    }

    /// Filter chips of one tab; returns `true` when the period changed.
    fn period_chips(ui: &mut egui::Ui, period: &mut Period) -> bool {
        let before = period.clone();
        ui.horizontal(|ui| {
            for preset in Preset::ALL {
                let label = if preset == Preset::Range && period.preset == Preset::Range {
                    period.chip_label()
                } else {
                    preset.label().to_string()
                };
                ui.selectable_value(&mut period.preset, preset, label);
            }
        });
        before != *period
    }

    /// Two date fields shown only for `Rentang`.
    fn range_fields(
        ui: &mut egui::Ui,
        period: &mut Period,
        start_text: &mut String,
        end_text: &mut String,
    ) -> bool {
        let mut changed = false;
        if period.preset != Preset::Range {
            return changed;
        }
        ui.horizontal(|ui| {
            ui.label("Mulai");
            changed |= ui.text_edit_singleline(start_text).changed();
            ui.label("Selesai");
            changed |= ui.text_edit_singleline(end_text).changed();
            if let Some(day) = parse_day(start_text) {
                changed |= period.start != Some(day);
                period.start = Some(day);
            }
            if let Some(day) = parse_day(end_text) {
                changed |= period.end != Some(day);
                period.end = Some(day);
            }
            ui.label("dd/mm/yyyy");
        });
        changed
    }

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
                drop(connection);
                self.refresh_reports(true);
            }
            Err(error) => self.status = format!("Sync gagal: {error}"),
        }
    }
}

impl eframe::App for DesktopApp {
    fn update(&mut self, context: &egui::Context, _frame: &mut eframe::Frame) {
        let layout = layout_for(context.screen_rect().width());
        let connect_panel = |app: &mut Self, ui: &mut egui::Ui| {
            ui.heading("Hubungkan HP");
            ui.horizontal(|ui| {
                ui.label("Alamat");
                ui.text_edit_singleline(&mut app.connection.host);
                ui.label("Port");
                ui.add_sized(
                    [56.0, 20.0],
                    egui::TextEdit::singleline(&mut app.connection.port),
                );
            });
            ui.label("Tanpa login: HP akan meminta izin saat dihubungkan.");
            if ui.button("Hubungkan").clicked() {
                app.connect();
            }
            ui.label(app.connection_state.label());
            ui.separator();
            ui.label(format!("Pesanan tersimpan: {}", app.saved_orders));
            if let Some(last) = &app.last_sync {
                ui.label(format!("Sync terakhir: {last}"));
            }
        };

        if layout == Layout::Compact {
            egui::TopBottomPanel::top("connect").show(context, |ui| {
                connect_panel(self, ui);
            });
        } else {
            egui::SidePanel::left("connect")
                .resizable(true)
                .default_width(if layout == Layout::Wide { 280.0 } else { 220.0 })
                .show(context, |ui| connect_panel(self, ui));
        }

        let mut changed = false;
        egui::CentralPanel::default().show(context, |ui| {
            ui.horizontal_wrapped(|ui| {
                ui.selectable_value(&mut self.tab, ReportTab::Transactions, "Transaksi");
                ui.selectable_value(&mut self.tab, ReportTab::Products, "Per Produk");
            });
            ui.separator();
            match self.tab {
                ReportTab::Transactions => {
                    changed |= Self::period_chips(ui, &mut self.transactions_period);
                    changed |= Self::range_fields(
                        ui,
                        &mut self.transactions_period,
                        &mut self.range_start,
                        &mut self.range_end,
                    );
                    ui.separator();
                    summary_cards(ui, &self.transactions_summary);
                    ui.separator();
                    ui.label("Transaksi dari salinan lokal; sinkron otomatis setiap 60 detik saat terhubung.");
                }
                ReportTab::Products => {
                    changed |= Self::period_chips(ui, &mut self.products_period);
                    changed |= Self::range_fields(
                        ui,
                        &mut self.products_period,
                        &mut self.range_start,
                        &mut self.range_end,
                    );
                    ui.separator();
                    summary_cards(ui, &self.products_summary);
                    ui.separator();
                    product_list(ui, &self.products_summary);
                }
            }
            ui.separator();
            ui.label(&self.status);
            ui.separator();
            ui.horizontal(|ui| {
                ui.label("Format ekspor");
                ui.selectable_value(&mut self.export_format, ExportFormat::Csv, "CSV");
                ui.selectable_value(&mut self.export_format, ExportFormat::Excel, "Excel");
                ui.selectable_value(&mut self.export_format, ExportFormat::Pdf, "PDF");
                if ui.button("Ekspor laporan").clicked() {
                    self.export_report();
                }
            });
        });
        if changed {
            self.refresh_reports(false);
        }
    }
}

/// `Item terjual` and `Produk unik` on row 1, `Omset` on row 2.
fn summary_cards(ui: &mut egui::Ui, summary: &Summary) {
    let cards = [
        ("Item terjual", summary.item_qty.to_string()),
        ("Produk unik", summary.unique_products.to_string()),
        ("Transaksi", summary.order_count.to_string()),
        ("Omset", crate::export::rupiah(summary.revenue)),
    ];
    let available = ui.available_width();
    // Keep every card readable: drop to two per row, then one.
    let per_row = if available >= 840.0 {
        4
    } else if available >= 420.0 {
        2
    } else {
        1
    };
    let card_width = (available - 12.0 * per_row as f32) / per_row as f32;
    for chunk in cards.chunks(per_row) {
        ui.horizontal(|ui| {
            for (label, value) in chunk {
                ui.allocate_ui_with_layout(
                    egui::vec2(card_width, 44.0),
                    egui::Layout::top_down(egui::Align::Min),
                    |ui| {
                        ui.group(|ui| {
                            ui.set_min_width(card_width - 12.0);
                            ui.label(*label);
                            ui.strong(value);
                        });
                    },
                );
            }
        });
    }
    daily_chart(ui, summary);
}

/// Revenue per day as horizontal bars; one bar per day, height fixed.
fn daily_chart(ui: &mut egui::Ui, summary: &Summary) {
    if summary.daily.is_empty() {
        return;
    }
    let max = summary
        .daily
        .iter()
        .map(|(_, revenue)| *revenue)
        .max()
        .unwrap_or(0)
        .max(1);
    egui::ScrollArea::horizontal()
        .id_salt("daily-chart")
        .max_height(120.0)
        .show(ui, |ui| {
            ui.horizontal(|ui| {
                for (day, revenue) in &summary.daily {
                    let height = 80.0 * *revenue as f32 / max as f32;
                    let (rect, response) =
                        ui.allocate_exact_size(egui::vec2(18.0, 90.0), egui::Sense::hover());
                    let painter = ui.painter();
                    let base = rect.bottom();
                    let bar = egui::Rect::from_min_max(
                        egui::pos2(rect.left() + 3.0, base - height.max(1.0)),
                        egui::pos2(rect.right() - 3.0, base),
                    );
                    painter.rect_filled(bar, 2.0, egui::Color32::from_rgb(37, 211, 102));
                    response.on_hover_text(format!(
                        "{}: {}",
                        day.format("%d/%m"),
                        crate::export::rupiah(*revenue)
                    ));
                }
            });
            ui.horizontal(|ui| {
                for (day, _) in &summary.daily {
                    ui.label(day.format("%d").to_string());
                }
            });
        });
}

/// Vertical product list: one row per product, sorted by qty.
fn product_list(ui: &mut egui::Ui, summary: &Summary) {
    if summary.products.is_empty() {
        ui.label("Belum ada produk terjual pada periode itu.");
        return;
    }
    egui::ScrollArea::vertical().show(ui, |ui| {
        egui::Grid::new("products").striped(true).show(ui, |ui| {
            ui.strong("Produk");
            ui.strong("Qty");
            ui.strong("Omset");
            ui.end_row();
            let max = summary
                .products
                .iter()
                .map(|p| p.qty)
                .max()
                .unwrap_or(1)
                .max(1);
            for product in &summary.products {
                ui.label(&product.name);
                ui.label(product.qty.to_string());
                ui.horizontal(|ui| {
                    let width = 120.0 * product.qty as f32 / max as f32;
                    ui.add(
                        egui::ProgressBar::new(product.qty as f32 / max as f32)
                            .desired_width(width.max(8.0)),
                    );
                    ui.label(crate::export::rupiah(product.revenue));
                });
                ui.end_row();
            }
        });
    });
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

    #[test]
    fn a_day_is_read_from_the_range_fields() {
        assert_eq!(
            parse_day("12/12/2026"),
            NaiveDate::from_ymd_opt(2026, 12, 12)
        );
        assert_eq!(parse_day(" 1-2-2026 "), NaiveDate::from_ymd_opt(2026, 2, 1));
        assert_eq!(parse_day("31/02/2026"), None);
        assert_eq!(parse_day("12/2026"), None);
        assert_eq!(parse_day("12/12/2026/1"), None);
        assert_eq!(parse_day(""), None);
    }

    #[test]
    fn the_layout_follows_the_window_width() {
        for (width, expected) in [
            (320.0, Layout::Compact),
            (375.0, Layout::Compact),
            (414.0, Layout::Compact),
            (768.0, Layout::Medium),
            (1024.0, Layout::Medium),
            (1440.0, Layout::Wide),
        ] {
            assert_eq!(layout_for(width), expected, "{width}");
        }
    }
}
