//! egui screens: connect, report tabs, and export of the local copy.

use std::sync::{Arc, Mutex};

use chrono::{Datelike, NaiveDate};
use eframe::egui;

use crate::export::{render, transactions_table, write_file, ExportFormat};
use crate::model::{DeviceInfo, ProductSales};
use crate::net::{client::ReportClient, discovery};
use crate::report::{self, Period, Preset, Summary};
use crate::store::{self, SavedOrder};

/// Which color scheme the window uses.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum ThemeMode {
    /// Default; the MVP palette from the design system.
    #[default]
    Dark,
    /// Light scheme for bright rooms; same accent and semantics.
    Light,
}

impl ThemeMode {
    /// Short label of the toggle.
    pub fn label(self) -> &'static str {
        match self {
            Self::Dark => "Gelap",
            Self::Light => "Terang",
        }
    }

    /// The other scheme, used by the toggle button.
    pub fn toggled(self) -> Self {
        match self {
            Self::Dark => Self::Light,
            Self::Light => Self::Dark,
        }
    }
}

/// Colors of one scheme.
#[derive(Debug, Clone, Copy)]
pub struct Palette {
    /// Window background.
    pub background: egui::Color32,
    /// Panels and cards.
    pub surface: egui::Color32,
    /// Secondary surface behind rows.
    pub muted_surface: egui::Color32,
    /// Borders and separators.
    pub border: egui::Color32,
    /// Primary text.
    pub foreground: egui::Color32,
    /// Helper text.
    pub muted: egui::Color32,
    /// Success, connect, and chart accent.
    pub accent: egui::Color32,
    /// Text drawn on top of [`Palette::accent`].
    pub on_accent: egui::Color32,
}

/// Dark scheme.
pub const DARK: Palette = Palette {
    background: egui::Color32::from_rgb(0x02, 0x06, 0x17),
    surface: egui::Color32::from_rgb(0x0E, 0x12, 0x23),
    muted_surface: egui::Color32::from_rgb(0x1A, 0x1E, 0x2F),
    border: egui::Color32::from_rgb(0x33, 0x41, 0x55),
    foreground: egui::Color32::from_rgb(0xF8, 0xFA, 0xFC),
    muted: egui::Color32::from_rgb(0x94, 0xA3, 0xB8),
    accent: egui::Color32::from_rgb(0x22, 0xC5, 0x5E),
    on_accent: egui::Color32::from_rgb(0x02, 0x06, 0x17),
};

/// Light scheme: the dark hues inverted, accent kept for charts and success.
pub const LIGHT: Palette = Palette {
    background: egui::Color32::from_rgb(0xF8, 0xFA, 0xFC),
    surface: egui::Color32::from_rgb(0xFF, 0xFF, 0xFF),
    muted_surface: egui::Color32::from_rgb(0xEE, 0xF2, 0xF7),
    border: egui::Color32::from_rgb(0xCB, 0xD5, 0xE1),
    foreground: egui::Color32::from_rgb(0x0F, 0x17, 0x2A),
    muted: egui::Color32::from_rgb(0x47, 0x55, 0x69),
    accent: egui::Color32::from_rgb(0x15, 0x80, 0x3D),
    on_accent: egui::Color32::from_rgb(0xFF, 0xFF, 0xFF),
};

/// Palette of `mode`.
pub fn palette(mode: ThemeMode) -> &'static Palette {
    match mode {
        ThemeMode::Dark => &DARK,
        ThemeMode::Light => &LIGHT,
    }
}

/// Applies the scheme to egui; cheap enough to run every frame.
pub fn apply_theme(context: &egui::Context, mode: ThemeMode) {
    let palette = palette(mode);
    let mut visuals = match mode {
        ThemeMode::Dark => egui::Visuals::dark(),
        ThemeMode::Light => egui::Visuals::light(),
    };
    visuals.panel_fill = palette.background;
    visuals.window_fill = palette.surface;
    visuals.extreme_bg_color = palette.surface;
    visuals.faint_bg_color = palette.muted_surface;
    visuals.override_text_color = Some(palette.foreground);
    visuals.widgets.noninteractive.bg_fill = palette.surface;
    visuals.widgets.noninteractive.bg_stroke = egui::Stroke::new(1.0, palette.border);
    visuals.widgets.inactive.bg_fill = palette.muted_surface;
    visuals.widgets.inactive.weak_bg_fill = palette.muted_surface;
    visuals.widgets.hovered.bg_fill = palette.border;
    visuals.widgets.hovered.weak_bg_fill = palette.border;
    visuals.widgets.active.bg_fill = palette.accent;
    visuals.widgets.active.weak_bg_fill = palette.accent;
    visuals.selection.bg_fill = palette.accent.linear_multiply(0.45);
    visuals.selection.stroke = egui::Stroke::new(1.0, palette.foreground);
    visuals.window_stroke = egui::Stroke::new(1.0, palette.border);
    context.set_visuals(visuals);
}

/// Which tab is shown.
#[derive(Debug, Clone, Copy, Default, PartialEq, Eq)]
pub enum ReportTab {
    #[default]
    Transactions,
    Products,
}

/// Rows per page offered in the product list; `0` means all rows.
pub const PER_PAGE_OPTIONS: [usize; 4] = [10, 25, 50, 0];

/// Products whose name, key, or badge contains `search`, case-insensitive.
///
/// An empty search returns every product, so the list is unchanged until
/// the user types.
pub fn filtered_products<'a>(products: &'a [ProductSales], search: &str) -> Vec<&'a ProductSales> {
    let needle = search.trim().to_lowercase();
    if needle.is_empty() {
        return products.iter().collect();
    }
    products
        .iter()
        .filter(|product| {
            product.name.to_lowercase().contains(&needle)
                || product.key.to_lowercase().contains(&needle)
                || product.badge_label.to_lowercase().contains(&needle)
        })
        .collect()
}

/// Number of pages for `total` rows; always at least one so the toolbar
/// never shows `Hal 0/0` on an empty result.
pub fn page_count(total: usize, per_page: usize) -> usize {
    if per_page == 0 {
        return 1;
    }
    total.div_ceil(per_page).max(1)
}

/// Keeps `page` inside `0..page_count`, e.g. after a search narrows the list.
pub fn clamp_page(page: usize, total: usize, per_page: usize) -> usize {
    page.min(page_count(total, per_page) - 1)
}

/// Half-open row range `[start, end)` of `page`.
pub fn page_bounds(page: usize, total: usize, per_page: usize) -> (usize, usize) {
    if per_page == 0 {
        return (0, total);
    }
    let start = (page * per_page).min(total);
    (start, (start + per_page).min(total))
}

/// Orders whose id, customer, or payment method contains `search`.
///
/// An empty search keeps every order; the total is formatted too, so
/// typing `25000` finds an order without opening it.
pub fn filtered_orders<'a>(orders: &'a [SavedOrder], search: &str) -> Vec<&'a SavedOrder> {
    let needle = search.trim().to_lowercase();
    if needle.is_empty() {
        return orders.iter().collect();
    }
    orders
        .iter()
        .filter(|order| {
            order.id.to_string().contains(&needle)
                || order.customer_name.to_lowercase().contains(&needle)
                || order.payment_method.to_lowercase().contains(&needle)
                || crate::export::rupiah(order.grand_total)
                    .to_lowercase()
                    .contains(&needle)
                || order.grand_total.to_string().contains(&needle)
        })
        .collect()
}

/// Short date label used by the range buttons, e.g. `18 Des 2026`.
pub fn date_label(date: NaiveDate) -> String {
    const MONTHS: [&str; 12] = [
        "Jan", "Feb", "Mar", "Apr", "Mei", "Jun", "Jul", "Agu", "Sep", "Okt", "Nov", "Des",
    ];
    format!(
        "{} {} {}",
        date.day(),
        MONTHS[date.month0() as usize],
        date.year()
    )
}

/// First day of the calendar month shown for `date`.
pub fn month_start(date: NaiveDate) -> NaiveDate {
    NaiveDate::from_ymd_opt(date.year(), date.month(), 1).unwrap_or(date)
}

/// Shifts `date` by whole months, clamping the day to the target month.
pub fn shift_month(date: NaiveDate, months: i32) -> NaiveDate {
    let index = date.year() * 12 + date.month0() as i32 + months;
    let (year, month0) = (index.div_euclid(12), index.rem_euclid(12) as u32);
    let first = NaiveDate::from_ymd_opt(year, month0 + 1, 1).unwrap_or(date);
    let next_month = if month0 == 11 {
        NaiveDate::from_ymd_opt(year + 1, 1, 1)
    } else {
        NaiveDate::from_ymd_opt(year, month0 + 2, 1)
    }
    .unwrap_or(first);
    let last_day = next_month.pred_opt().unwrap_or(first).day();
    NaiveDate::from_ymd_opt(year, month0 + 1, date.day().min(last_day)).unwrap_or(first)
}

/// Month and year header of the calendar, e.g. `Desember 2026`.
pub fn month_label(date: NaiveDate) -> String {
    const MONTHS: [&str; 12] = [
        "Januari",
        "Februari",
        "Maret",
        "April",
        "Mei",
        "Juni",
        "Juli",
        "Agustus",
        "September",
        "Oktober",
        "November",
        "Desember",
    ];
    format!("{} {}", MONTHS[date.month0() as usize], date.year())
}

/// Six weeks of the month containing `month`, Monday first, padded with
/// `None` so the grid never changes height between months.
pub fn month_grid(month: NaiveDate) -> Vec<Option<NaiveDate>> {
    let first = month_start(month);
    let offset = u64::from(first.weekday().num_days_from_monday());
    let start = first - chrono::Days::new(offset);
    (0..42)
        .map(|index| start.checked_add_days(chrono::Days::new(index)))
        .collect()
}

/// Clicked day of a calendar popup, if any.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum CalendarChoice {
    Day(NaiveDate),
    PreviousMonth,
    NextMonth,
}

/// Draws one month as a grid; returns the clicked cell.
pub fn calendar(
    ui: &mut egui::Ui,
    month: &mut NaiveDate,
    selected: Option<NaiveDate>,
    palette: Palette,
) -> Option<CalendarChoice> {
    let mut choice = None;
    ui.horizontal(|ui| {
        if ui.button("<").on_hover_text("Bulan sebelumnya").clicked() {
            choice = Some(CalendarChoice::PreviousMonth);
        }
        ui.label(
            egui::RichText::new(month_label(*month))
                .strong()
                .color(palette.foreground),
        );
        if ui.button(">").on_hover_text("Bulan berikutnya").clicked() {
            choice = Some(CalendarChoice::NextMonth);
        }
    });
    ui.horizontal(|ui| {
        for day in ["Sn", "Sl", "Rb", "Km", "Jm", "Sb", "Mg"] {
            ui.add_sized(
                [24.0, 18.0],
                egui::Label::new(egui::RichText::new(day).small().color(palette.muted)),
            );
        }
    });
    egui::Grid::new("calendar")
        .spacing([2.0, 2.0])
        .show(ui, |ui| {
            for (index, cell) in month_grid(*month).into_iter().enumerate() {
                match cell {
                    Some(date) => {
                        let is_selected = selected == Some(date);
                        let label = if is_selected {
                            egui::RichText::new(date.day().to_string()).color(palette.on_accent)
                        } else {
                            egui::RichText::new(date.day().to_string())
                        };
                        let button = egui::Button::new(label)
                            .min_size(egui::vec2(24.0, 22.0))
                            .selected(is_selected);
                        if ui.add(button).clicked() {
                            choice = Some(CalendarChoice::Day(date));
                        }
                    }
                    None => {
                        ui.add_sized([24.0, 22.0], egui::Label::new(" "));
                    }
                }
                if index % 7 == 6 {
                    ui.end_row();
                }
            }
        });
    choice
}

/// Pops the calendar under `button_text`; returns the picked day.
pub fn date_picker(
    ui: &mut egui::Ui,
    id: &str,
    button_text: String,
    value: Option<NaiveDate>,
    today: NaiveDate,
    palette: Palette,
) -> Option<NaiveDate> {
    let mut picked = None;
    let memory_id = egui::Id::new(("date-picker", id));
    let mut month = ui.data_mut(|data| {
        data.get_temp_mut_or_insert_with(memory_id, || value.unwrap_or(today))
            .to_owned()
    });
    ui.menu_button(button_text, |ui| {
        match calendar(ui, &mut month, value, palette) {
            Some(CalendarChoice::Day(date)) => {
                picked = Some(date);
                ui.close();
            }
            Some(CalendarChoice::PreviousMonth) => {
                month = month_start(shift_month(month_start(month), -1));
            }
            Some(CalendarChoice::NextMonth) => {
                month = month_start(shift_month(month_start(month), 1));
            }
            None => {}
        }
        if ui.button("Hari ini").clicked() {
            picked = Some(today);
            ui.close();
        }
    });
    ui.data_mut(|data| data.insert_temp(memory_id, month));
    picked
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
    tab: ReportTab,
    export_format: ExportFormat,
    connection_state: ConnectionState,
    devices: Vec<DeviceInfo>,
    selected_device: Option<String>,
    scanning: bool,
    scan_receiver: Option<std::sync::mpsc::Receiver<Result<Vec<DeviceInfo>, String>>>,
    connected_device: Option<DeviceInfo>,
    theme: ThemeMode,
    status: String,
    database: Option<Arc<Mutex<rusqlite::Connection>>>,
    saved_orders: usize,
    last_sync: Option<String>,
    transactions_period: Period,
    products_period: Period,
    transactions_summary: Summary,
    products_summary: Summary,
    shown_periods: (Period, Period),
    transactions: Vec<SavedOrder>,
    transaction_search: String,
    transaction_page: usize,
    transaction_per_page: usize,
    product_search: String,
    product_page: usize,
    product_per_page: usize,
}

impl Default for DesktopApp {
    fn default() -> Self {
        let mut app = Self {
            tab: ReportTab::default(),
            export_format: ExportFormat::Csv,
            connection_state: ConnectionState::default(),
            devices: Vec::new(),
            selected_device: None,
            scanning: false,
            scan_receiver: None,
            connected_device: None,
            theme: ThemeMode::default(),
            status: String::new(),
            database: None,
            saved_orders: 0,
            last_sync: None,
            transactions_period: Period::default(),
            products_period: Period::default(),
            transactions_summary: Summary::default(),
            products_summary: Summary::default(),
            shown_periods: (Period::default(), Period::default()),
            transactions: Vec::new(),
            transaction_search: String::new(),
            transaction_page: 0,
            transaction_per_page: PER_PAGE_OPTIONS[0],
            product_search: String::new(),
            product_page: 0,
            product_per_page: PER_PAGE_OPTIONS[0],
        };
        app.open_copy();
        app.refresh_reports(true);
        app
    }
}

impl DesktopApp {
    /// Palette of the current scheme.
    fn palette(&self) -> &'static Palette {
        palette(self.theme)
    }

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
        let read = |period: &Period| -> (Summary, Vec<SavedOrder>) {
            let (from, to) = period.bounds(now, zone);
            let orders = store::orders_between(&connection, from, to).unwrap_or_default();
            let items = store::items_between(&connection, from, to).unwrap_or_default();
            let mut summary = report::summarize(&orders, &items);
            report::fill_daily(&mut summary, &orders, from, to, zone);
            (summary, orders)
        };
        let (transactions_summary, transactions) = read(&periods.0);
        let (products_summary, _) = read(&periods.1);
        self.transactions_summary = transactions_summary;
        self.transactions = transactions;
        self.products_summary = products_summary;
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

    /// Two calendar pickers shown only for `Rentang`; no manual typing.
    fn range_fields(
        ui: &mut egui::Ui,
        id: &str,
        period: &mut Period,
        today: NaiveDate,
        palette: Palette,
    ) -> bool {
        let mut changed = false;
        if period.preset != Preset::Range {
            return changed;
        }
        ui.horizontal_wrapped(|ui| {
            ui.label("Mulai");
            let start_text = period
                .start
                .map(date_label)
                .unwrap_or_else(|| "Pilih tanggal".to_string());
            if let Some(day) = date_picker(
                ui,
                &format!("{id}-start"),
                start_text,
                period.start,
                today,
                palette,
            ) {
                if period.start != Some(day) {
                    period.start = Some(day);
                    if period.end.is_some_and(|end| end < day) {
                        period.end = Some(day);
                    }
                    changed = true;
                }
            }
            ui.label("Selesai");
            let end_text = period
                .end
                .map(date_label)
                .unwrap_or_else(|| "Pilih tanggal".to_string());
            if let Some(day) = date_picker(
                ui,
                &format!("{id}-end"),
                end_text,
                period.end,
                today,
                palette,
            ) {
                if period.end != Some(day) {
                    period.end = Some(day);
                    if period.start.is_some_and(|start| start > day) {
                        period.start = Some(day);
                    }
                    changed = true;
                }
            }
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

    /// Starts an mDNS scan on a worker thread so the window stays responsive.
    fn start_scan(&mut self) {
        if self.scanning {
            return;
        }
        self.scanning = true;
        self.devices.clear();
        self.selected_device = None;
        self.status = "Mencari HP di Wi-Fi yang sama...".to_string();
        let (sender, receiver) = std::sync::mpsc::channel();
        self.scan_receiver = Some(receiver);
        std::thread::spawn(move || {
            let result = discovery::scan().map_err(|error| error.to_string());
            let _ = sender.send(result);
        });
    }

    /// Takes the scan result when the worker thread finished.
    fn poll_scan(&mut self) {
        let Some(receiver) = &self.scan_receiver else {
            return;
        };
        match receiver.try_recv() {
            Ok(Ok(devices)) => {
                self.scanning = false;
                self.scan_receiver = None;
                self.status = if devices.is_empty() {
                    "Tidak ada HP ditemukan. Pastikan layar Hubungkan desktop terbuka di HP dan satu Wi-Fi.".to_string()
                } else {
                    format!("{} HP ditemukan.", devices.len())
                };
                self.selected_device = devices.first().map(|device| device.id.clone());
                self.devices = devices;
            }
            Ok(Err(reason)) => {
                self.scanning = false;
                self.scan_receiver = None;
                self.connection_state = ConnectionState::after_attempt(Err(reason.clone()));
                self.status = reason;
            }
            Err(std::sync::mpsc::TryRecvError::Empty) => {}
            Err(std::sync::mpsc::TryRecvError::Disconnected) => {
                self.scanning = false;
                self.scan_receiver = None;
            }
        }
    }

    /// Device the user picked in the scan list.
    fn selected(&self) -> Option<DeviceInfo> {
        let id = self.selected_device.as_ref()?;
        self.devices.iter().find(|device| &device.id == id).cloned()
    }

    fn connect_to(&mut self, device: DeviceInfo) {
        self.connection_state = ConnectionState::Connecting;
        let client = ReportClient::new(&device.host, device.port, String::new());
        match client.hello() {
            Ok(hello) => {
                self.connection_state = ConnectionState::after_attempt(Ok(format!(
                    "{} ({})",
                    hello.store_name, hello.time_zone
                )));
                self.status = format!("Terhubung: {} ({})", hello.store_name, hello.time_zone);
                self.connected_device = Some(device.clone());
                self.sync_now(&client, &device.name);
            }
            Err(error) => {
                self.connection_state = ConnectionState::after_attempt(Err(error.to_string()));
                self.status = format!("Gagal: {error}");
            }
        }
    }

    /// Pulls the phone export into the local copy right away.
    fn sync_now(&mut self, client: &ReportClient, source: &str) {
        let Some(database) = &self.database else {
            self.status = "Salinan belum siap.".to_string();
            return;
        };
        let connection = database.lock().expect("database lock");
        let now = std::time::SystemTime::now()
            .duration_since(std::time::UNIX_EPOCH)
            .map(|elapsed| elapsed.as_millis() as i64)
            .unwrap_or(0);
        match crate::sync::pull_once(&connection, client, source, now) {
            Ok(outcome) => {
                self.saved_orders = store::orders(&connection)
                    .map(|rows| rows.len())
                    .unwrap_or(0);
                self.last_sync = store::sync_state(&connection)
                    .ok()
                    .flatten()
                    .map(|(source, at, _)| format!("{source} · {at}"));
                self.status = if outcome.deleted > 0 {
                    format!(
                        "Tersinkron: {} baru, {} diperbarui, {} dihapus",
                        outcome.written, outcome.skipped, outcome.deleted
                    )
                } else {
                    format!(
                        "Tersinkron: {} baru, {} dilewati",
                        outcome.written, outcome.skipped
                    )
                };
                drop(connection);
                self.refresh_reports(true);
            }
            Err(error) => self.status = format!("Sync gagal: {error}"),
        }
    }
}

impl eframe::App for DesktopApp {
    fn update(&mut self, context: &egui::Context, _frame: &mut eframe::Frame) {
        apply_theme(context, self.theme);
        let palette = *self.palette();
        let today = {
            let now = chrono::Utc::now().with_timezone(&store_zone());
            now.date_naive()
        };
        self.poll_scan();
        if self.scanning {
            context.request_repaint_after(std::time::Duration::from_millis(120));
        }
        let layout = layout_for(context.screen_rect().width());
        let connect_panel = |app: &mut Self, ui: &mut egui::Ui| {
            ui.add_space(8.0);
            ui.heading("Hubungkan HP");
            ui.label(
                egui::RichText::new("Pastikan HP dan desktop di Wi-Fi yang sama.")
                    .color(palette.muted),
            );
            ui.add_space(8.0);
            let scan_label = if app.scanning {
                "Mencari..."
            } else {
                "Scan HP"
            };
            let scan = ui.add_enabled(
                !app.scanning,
                egui::Button::new(egui::RichText::new(scan_label).strong())
                    .min_size(egui::vec2(ui.available_width().min(200.0), 32.0)),
            );
            if scan.clicked() {
                app.start_scan();
            }
            if app.scanning {
                ui.spinner();
            }
            ui.add_space(4.0);
            for device in &app.devices {
                let selected = app.selected_device.as_deref() == Some(device.id.as_str());
                let row = ui.add(
                    egui::Button::new(format!("{}\n{}:{}", device.name, device.host, device.port))
                        .selected(selected)
                        .min_size(egui::vec2(ui.available_width(), 28.0)),
                );
                if row.clicked() {
                    app.selected_device = Some(device.id.clone());
                }
            }
            if let Some(device) = app.selected() {
                ui.add_space(4.0);
                let connect = ui.add(
                    egui::Button::new(egui::RichText::new("Hubungkan").strong())
                        .fill(palette.accent)
                        .min_size(egui::vec2(ui.available_width().min(200.0), 32.0)),
                );
                if connect.clicked() {
                    app.connect_to(device);
                }
            }
            ui.add_space(4.0);
            ui.label(app.connection_state.label());
            let theme_button = ui.add(
                egui::Button::new(format!("Tema: {}", app.theme.label()))
                    .min_size(egui::vec2(ui.available_width().min(200.0), 28.0)),
            );
            if theme_button.clicked() {
                app.theme = app.theme.toggled();
            }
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
            ui.horizontal(|ui| {
                ui.heading("Laporan Penjualan");
                ui.with_layout(egui::Layout::right_to_left(egui::Align::Center), |ui| {
                    let connected = match (&self.connected_device, &self.connection_state) {
                        (Some(device), ConnectionState::Connected { .. }) => Some(device.name.clone()),
                        _ => None,
                    };
                    match connected {
                        Some(name) => {
                            ui.label(
                                egui::RichText::new(format!("Terhubung: {name}"))
                                    .color(palette.accent),
                            );
                        }
                        None => {
                            ui.label(egui::RichText::new("Belum terhubung").color(palette.muted));
                        }
                    }
                });
            });
            ui.add_space(4.0);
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
                        "transactions",
                        &mut self.transactions_period,
                        today,
                        palette,
                    );
                    ui.separator();
                    summary_cards(ui, &self.transactions_summary, palette);
                    ui.separator();
                    transaction_list(
                        ui,
                        &self.transactions,
                        &mut self.transaction_search,
                        &mut self.transaction_page,
                        &mut self.transaction_per_page,
                    );
                    ui.label("Transaksi dari salinan lokal; sinkron otomatis setiap 60 detik saat terhubung.");
                }
                ReportTab::Products => {
                    changed |= Self::period_chips(ui, &mut self.products_period);
                    changed |= Self::range_fields(
                        ui,
                        "products",
                        &mut self.products_period,
                        today,
                        palette,
                    );
                    ui.separator();
                    summary_cards(ui, &self.products_summary, palette);
                    ui.separator();
                    product_list(
                        ui,
                        &self.products_summary,
                        &mut self.product_search,
                        &mut self.product_page,
                        &mut self.product_per_page,
                    );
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
fn summary_cards(ui: &mut egui::Ui, summary: &Summary, palette: Palette) {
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
    daily_chart(ui, summary, palette);
}

/// Revenue per day as horizontal bars; one bar per day, height fixed.
fn daily_chart(ui: &mut egui::Ui, summary: &Summary, palette: Palette) {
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
                    painter.rect_filled(bar, 2.0, palette.accent);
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

/// Vertical product list with search, page size, and paging.
fn product_list(
    ui: &mut egui::Ui,
    summary: &Summary,
    search: &mut String,
    page: &mut usize,
    per_page: &mut usize,
) {
    if summary.products.is_empty() {
        ui.label("Belum ada produk terjual pada periode itu.");
        return;
    }
    ui.horizontal_wrapped(|ui| {
        ui.label("Cari");
        ui.add(
            egui::TextEdit::singleline(search)
                .hint_text("nama produk")
                .desired_width(180.0),
        );
        if !search.is_empty()
            && ui
                .add(egui::Button::new("x").min_size(egui::vec2(20.0, 20.0)))
                .on_hover_text("Hapus pencarian")
                .clicked()
        {
            search.clear();
        }
        ui.separator();
        ui.label("Per halaman");
        for option in PER_PAGE_OPTIONS {
            let label = if option == 0 {
                "Semua".to_string()
            } else {
                option.to_string()
            };
            ui.selectable_value(&mut *per_page, option, label);
        }
    });
    let filtered = filtered_products(&summary.products, search);
    let total = filtered.len();
    *page = clamp_page(*page, total, *per_page);
    let pages = page_count(total, *per_page);
    ui.horizontal(|ui| {
        let previous = ui.add_enabled(*page > 0, egui::Button::new("<"));
        if previous.clicked() {
            *page -= 1;
        }
        ui.label(format!("Hal {}/{} - {} produk", *page + 1, pages, total));
        let next = ui.add_enabled(*page + 1 < pages, egui::Button::new(">"));
        if next.clicked() {
            *page += 1;
        }
    });
    if filtered.is_empty() {
        ui.label("Tidak ada produk yang cocok dengan pencarian.");
        return;
    }
    let (start, end) = page_bounds(*page, total, *per_page);
    let max = filtered.iter().map(|p| p.qty).max().unwrap_or(1).max(1);
    egui::ScrollArea::vertical()
        .id_salt("products")
        .show(ui, |ui| {
            egui::Grid::new("products-grid")
                .striped(true)
                .show(ui, |ui| {
                    ui.strong("Produk");
                    ui.strong("Qty");
                    ui.strong("Omset");
                    ui.end_row();
                    for product in &filtered[start..end] {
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

/// One order row: date, customer, payment, items, total.
fn transaction_list(
    ui: &mut egui::Ui,
    orders: &[SavedOrder],
    search: &mut String,
    page: &mut usize,
    per_page: &mut usize,
) {
    if orders.is_empty() {
        ui.label("Belum ada transaksi pada periode itu.");
        return;
    }
    ui.horizontal_wrapped(|ui| {
        ui.label("Cari");
        ui.add(
            egui::TextEdit::singleline(search)
                .hint_text("pelanggan, bayar, total")
                .desired_width(180.0),
        );
        if !search.is_empty()
            && ui
                .add(egui::Button::new("x").min_size(egui::vec2(20.0, 20.0)))
                .on_hover_text("Hapus pencarian")
                .clicked()
        {
            search.clear();
        }
        ui.separator();
        ui.label("Per halaman");
        for option in PER_PAGE_OPTIONS {
            let label = if option == 0 {
                "Semua".to_string()
            } else {
                option.to_string()
            };
            ui.selectable_value(&mut *per_page, option, label);
        }
    });
    let filtered = filtered_orders(orders, search);
    let total = filtered.len();
    *page = clamp_page(*page, total, *per_page);
    let pages = page_count(total, *per_page);
    ui.horizontal(|ui| {
        if ui.add_enabled(*page > 0, egui::Button::new("<")).clicked() {
            *page -= 1;
        }
        ui.label(format!("Hal {}/{} - {} transaksi", *page + 1, pages, total));
        if ui
            .add_enabled(*page + 1 < pages, egui::Button::new(">"))
            .clicked()
        {
            *page += 1;
        }
    });
    if filtered.is_empty() {
        ui.label("Tidak ada transaksi yang cocok dengan pencarian.");
        return;
    }
    let (start, end) = page_bounds(*page, total, *per_page);
    egui::ScrollArea::vertical()
        .id_salt("transactions")
        .show(ui, |ui| {
            egui::Grid::new("transactions-grid")
                .striped(true)
                .show(ui, |ui| {
                    ui.strong("Tanggal");
                    ui.strong("Pelanggan");
                    ui.strong("Bayar");
                    ui.strong("Total");
                    ui.end_row();
                    for order in &filtered[start..end] {
                        ui.label(transaction_date(order.created_at));
                        let customer = if order.customer_name.is_empty() {
                            "-"
                        } else {
                            &order.customer_name
                        };
                        ui.label(customer);
                        let payment = if order.payment_method.is_empty() {
                            "-"
                        } else {
                            &order.payment_method
                        };
                        ui.label(payment);
                        ui.label(crate::export::rupiah(order.grand_total));
                        ui.end_row();
                    }
                });
        });
}

/// `dd/mm hh:mm` of an order timestamp in the store zone.
fn transaction_date(created_at: i64) -> String {
    chrono::DateTime::from_timestamp_millis(created_at)
        .map(|instant| {
            instant
                .with_timezone(&store_zone())
                .format("%d/%m %H:%M")
                .to_string()
        })
        .unwrap_or_else(|| "-".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    fn products(names: &[&str]) -> Vec<ProductSales> {
        names
            .iter()
            .enumerate()
            .map(|(index, name)| ProductSales {
                key: format!("k{index}"),
                name: name.to_string(),
                badge_label: if name.contains("Pempek") {
                    "Makanan".to_string()
                } else {
                    "Minuman".to_string()
                },
                qty: index as i64 + 1,
                revenue: (index as i64 + 1) * 1000,
            })
            .collect()
    }

    #[test]
    fn search_matches_name_case_insensitively() {
        let list = products(&["Pempek bulat", "Es teh", "Pempek lenjer"]);
        assert_eq!(filtered_products(&list, "").len(), 3);
        assert_eq!(filtered_products(&list, "  ").len(), 3);
        let found = filtered_products(&list, "PEMPEK");
        assert_eq!(
            found.iter().map(|p| p.name.as_str()).collect::<Vec<_>>(),
            vec!["Pempek bulat", "Pempek lenjer"]
        );
        assert_eq!(filtered_products(&list, "makanan").len(), 2);
        assert!(filtered_products(&list, "kopi").is_empty());
    }

    #[test]
    fn pages_split_rows_and_never_go_below_one() {
        assert_eq!(page_count(0, 10), 1);
        assert_eq!(page_count(10, 10), 1);
        assert_eq!(page_count(11, 10), 2);
        assert_eq!(page_count(7, 0), 1);
        assert_eq!(page_bounds(0, 25, 10), (0, 10));
        assert_eq!(page_bounds(2, 25, 10), (20, 25));
        assert_eq!(page_bounds(9, 25, 10), (25, 25));
        assert_eq!(page_bounds(1, 25, 0), (0, 25));
    }

    #[test]
    fn the_page_is_clamped_after_the_search_narrows_the_list() {
        assert_eq!(clamp_page(5, 25, 10), 2);
        assert_eq!(clamp_page(5, 5, 10), 0);
        assert_eq!(clamp_page(0, 0, 10), 0);
        assert_eq!(clamp_page(3, 25, 0), 0);
    }

    fn orders() -> Vec<SavedOrder> {
        [
            (1, 25_000, "Sari", "Tunai"),
            (2, 40_000, "Budi", "QRIS"),
            (3, 12_500, "", ""),
        ]
        .into_iter()
        .map(|(id, total, customer, payment)| SavedOrder {
            id,
            created_at: 1_760_000_000_000,
            updated_at: 1_760_000_000_000,
            grand_total: total,
            customer_name: customer.to_string(),
            payment_method: payment.to_string(),
        })
        .collect()
    }

    #[test]
    fn orders_are_searched_by_customer_payment_and_total() {
        let list = orders();
        assert_eq!(filtered_orders(&list, "").len(), 3);
        let ids = |search: &str| {
            filtered_orders(&list, search)
                .iter()
                .map(|order| order.id)
                .collect::<Vec<_>>()
        };
        assert_eq!(ids("sari"), vec![1]);
        assert_eq!(ids("qris"), vec![2]);
        assert_eq!(ids("40000"), vec![2]);
        assert_eq!(ids("40.000"), vec![2]);
        assert!(ids("kopi").is_empty());
    }

    #[test]
    fn an_order_timestamp_is_shown_in_the_store_zone() {
        assert_eq!(transaction_date(0), "01/01 08:00");
        assert_eq!(transaction_date(i64::MIN), "-");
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
    fn a_picked_day_is_labelled_and_the_month_grid_is_stable() {
        let day = NaiveDate::from_ymd_opt(2026, 12, 12).unwrap();
        assert_eq!(date_label(day), "12 Des 2026");
        assert_eq!(month_label(day), "Desember 2026");
        // Desember 2026 starts on a Tuesday; the grid pads the Monday before.
        let grid = month_grid(day);
        assert_eq!(grid.len(), 42);
        assert_eq!(
            grid[0],
            Some(NaiveDate::from_ymd_opt(2026, 11, 30).unwrap())
        );
        assert_eq!(grid[1], day.with_day(1));
        assert!(grid.contains(&Some(day)));
    }

    #[test]
    fn months_shift_and_clamp_the_day() {
        let january_31 = NaiveDate::from_ymd_opt(2026, 1, 31).unwrap();
        assert_eq!(
            shift_month(january_31, 1),
            NaiveDate::from_ymd_opt(2026, 2, 28).unwrap()
        );
        assert_eq!(
            shift_month(NaiveDate::from_ymd_opt(2026, 1, 15).unwrap(), -1),
            NaiveDate::from_ymd_opt(2025, 12, 15).unwrap()
        );
        assert_eq!(
            month_start(NaiveDate::from_ymd_opt(2026, 1, 31).unwrap()),
            NaiveDate::from_ymd_opt(2026, 1, 1).unwrap()
        );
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

    #[test]
    fn the_selected_device_is_the_one_highlighted() {
        let mut app = DesktopApp {
            devices: vec![
                DeviceInfo {
                    id: "a".to_string(),
                    name: "HP A".to_string(),
                    host: "10.0.0.1".to_string(),
                    port: 8765,
                },
                DeviceInfo {
                    id: "b".to_string(),
                    name: "HP B".to_string(),
                    host: "10.0.0.2".to_string(),
                    port: 8765,
                },
            ],
            selected_device: Some("b".to_string()),
            ..DesktopApp::default()
        };
        assert_eq!(app.selected().unwrap().name, "HP B");
        app.selected_device = Some("hilang".to_string());
        assert_eq!(app.selected(), None);
    }

    #[test]
    fn a_finished_scan_selects_the_first_device() {
        let (sender, receiver) = std::sync::mpsc::channel();
        let mut app = DesktopApp {
            scanning: true,
            scan_receiver: Some(receiver),
            ..DesktopApp::default()
        };
        sender
            .send(Ok(vec![DeviceInfo {
                id: "a".to_string(),
                name: "HP A".to_string(),
                host: "10.0.0.1".to_string(),
                port: 8765,
            }]))
            .unwrap();
        app.poll_scan();
        assert!(!app.scanning);
        assert_eq!(app.devices.len(), 1);
        assert_eq!(app.selected_device.as_deref(), Some("a"));
    }

    #[test]
    fn a_failed_scan_is_reported() {
        let (sender, receiver) = std::sync::mpsc::channel();
        let mut app = DesktopApp {
            scanning: true,
            scan_receiver: Some(receiver),
            ..DesktopApp::default()
        };
        sender.send(Err("mdns mati".to_string())).unwrap();
        app.poll_scan();
        assert!(!app.scanning);
        assert_eq!(
            app.connection_state,
            ConnectionState::Failed {
                reason: "mdns mati".to_string()
            }
        );
    }

    #[test]
    fn the_default_theme_is_dark_and_toggles() {
        assert_eq!(ThemeMode::default(), ThemeMode::Dark);
        assert_eq!(ThemeMode::Dark.toggled(), ThemeMode::Light);
        assert_eq!(ThemeMode::Light.toggled(), ThemeMode::Dark);
        assert_eq!(ThemeMode::Dark.label(), "Gelap");
        assert_eq!(ThemeMode::Light.label(), "Terang");
    }

    #[test]
    fn both_schemes_keep_readable_contrast() {
        // WCAG relative luminance, used only to keep the two palettes honest.
        fn luminance(color: egui::Color32) -> f32 {
            let channel = |value: u8| {
                let value = value as f32 / 255.0;
                if value <= 0.039_28 {
                    value / 12.92
                } else {
                    ((value + 0.055) / 1.055).powf(2.4)
                }
            };
            0.2126 * channel(color.r()) + 0.7152 * channel(color.g()) + 0.0722 * channel(color.b())
        }
        fn contrast(a: egui::Color32, b: egui::Color32) -> f32 {
            let (high, low) = {
                let (la, lb) = (luminance(a), luminance(b));
                if la >= lb {
                    (la, lb)
                } else {
                    (lb, la)
                }
            };
            (high + 0.05) / (low + 0.05)
        }
        for mode in [ThemeMode::Dark, ThemeMode::Light] {
            let palette = palette(mode);
            assert!(
                contrast(palette.foreground, palette.background) >= 4.5,
                "{mode:?} teks/latar"
            );
            assert!(
                contrast(palette.muted, palette.background) >= 4.5,
                "{mode:?} teks bantu/latar"
            );
            assert!(
                contrast(palette.on_accent, palette.accent) >= 4.5,
                "{mode:?} teks di atas aksen"
            );
        }
    }
}
