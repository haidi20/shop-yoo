#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() -> eframe::Result<()> {
    let icon =
        eframe::icon_data::from_png_bytes(include_bytes!("../assets/icon.png")).unwrap_or_default();
    let options = eframe::NativeOptions {
        viewport: eframe::egui::ViewportBuilder::default().with_icon(icon),
        ..eframe::NativeOptions::default()
    };
    eframe::run_native(
        "shop-yoo desktop",
        options,
        Box::new(|_creation| Ok(Box::new(shopyoo_desktop::ui::DesktopApp::default()))),
    )
}
