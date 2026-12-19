fn main() -> eframe::Result<()> {
    let options = eframe::NativeOptions::default();
    eframe::run_native(
        "shop-yoo desktop",
        options,
        Box::new(|_creation| Ok(Box::new(shopyoo_desktop::ui::DesktopApp::default()))),
    )
}
