//! Writes dummy transaction and product reports in all three formats, then
//! opens them with real readers through `tools/export-check/check_exports.py`.
//!
//! The test is skipped (with a printed note) when Python or openpyxl is not
//! installed, so the Rust gate still runs on a bare machine.

use std::path::Path;
use std::process::Command;

use shopyoo_desktop::export::{
    products_table, render, transactions_table, write_file, ExportFormat,
};
use shopyoo_desktop::model::ProductSales;
use shopyoo_desktop::store::SavedOrder;

fn orders() -> Vec<SavedOrder> {
    vec![
        SavedOrder {
            id: 1,
            created_at: 1_700_000_000_000,
            updated_at: 1_700_000_000_000,
            grand_total: 90_000,
            customer_name: "Ani".to_string(),
            payment_method: "Tunai".to_string(),
        },
        SavedOrder {
            id: 2,
            created_at: 1_700_000_060_000,
            updated_at: 1_700_000_060_000,
            grand_total: 45_000,
            customer_name: "Budi".to_string(),
            payment_method: "QRIS".to_string(),
        },
    ]
}

fn products() -> Vec<ProductSales> {
    vec![
        ProductSales {
            key: "pempek-bulat".to_string(),
            name: "Pempek bulat".to_string(),
            badge_label: "Laris".to_string(),
            qty: 12,
            revenue: 216_000,
        },
        ProductSales {
            key: "tekwan".to_string(),
            name: "Tekwan".to_string(),
            badge_label: String::new(),
            qty: 4,
            revenue: 60_000,
        },
    ]
}

fn python_has_readers() -> bool {
    Command::new("python")
        .args(["-c", "import openpyxl, pypdf, fitz"])
        .output()
        .map(|output| output.status.success())
        .unwrap_or(false)
}

#[test]
fn every_report_opens_in_the_real_readers() {
    if !python_has_readers() {
        eprintln!("dilewati: python/openpyxl/pypdf/PyMuPDF tidak tersedia");
        return;
    }

    let folder = std::env::temp_dir().join(format!("shopyoo-formats-{}", std::process::id()));
    std::fs::create_dir_all(&folder).unwrap();

    let reports = [
        ("transaksi", transactions_table(&orders())),
        ("produk", products_table(&products())),
    ];
    for (name, table) in &reports {
        for format in [ExportFormat::Csv, ExportFormat::Excel, ExportFormat::Pdf] {
            let extension = format.file_name().rsplit('.').next().unwrap();
            write_file(
                &folder.join(format!("{name}.{extension}")),
                &render(table, format),
            )
            .unwrap();
        }
    }

    let script =
        Path::new(env!("CARGO_MANIFEST_DIR")).join("../tools/export-check/check_exports.py");
    let output = Command::new("python")
        .arg(script)
        .arg(&folder)
        .output()
        .unwrap();
    let stdout = String::from_utf8_lossy(&output.stdout);
    let stderr = String::from_utf8_lossy(&output.stderr);
    assert!(
        output.status.success(),
        "validator gagal\n{stdout}\n{stderr}"
    );
    assert!(stdout.contains("XLSX transaksi.xlsx"), "{stdout}");
    assert!(stdout.contains("PDF produk.pdf"), "{stdout}");

    std::fs::remove_dir_all(&folder).unwrap();
}
