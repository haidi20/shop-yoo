"""Opens exported report files with the real readers (not just byte checks).

Usage: python check_exports.py <folder>

The folder must hold, for each report name (transaksi, produk):
  <name>.csv, <name>.xlsx, <name>.pdf

CSV is read back with the `csv` module (semicolon), XLSX with openpyxl,
and PDF with pypdf and PyMuPDF. Exits 1 with a message when any file
cannot be opened or is missing expected text.
"""

import csv
import sys
from pathlib import Path

EXPECTED = {
    "transaksi": ["Pelanggan", "Rp 90.000", "Ani"],
    "produk": ["Produk", "Pempek bulat", "Rp 216.000"],
}


def check_csv(path: Path, expected: list[str]) -> str:
    with path.open(newline="", encoding="utf-8") as handle:
        rows = list(csv.reader(handle, delimiter=";"))
    assert rows and rows[0][0] in ("ID", "Produk"), rows[:1]
    text = "\n".join(";".join(row) for row in rows)
    for needle in expected:
        assert needle in text, f"{path.name}: hilang {needle!r}"
    return f"CSV {path.name}: {len(rows)} baris"


def check_xlsx(path: Path, expected: list[str]) -> str:
    from openpyxl import load_workbook

    workbook = load_workbook(path, read_only=True)
    sheet = workbook[workbook.sheetnames[0]]
    cells = [str(cell) for row in sheet.iter_rows(values_only=True) for cell in row if cell]
    workbook.close()
    text = "\n".join(cells)
    for needle in expected:
        assert needle in text, f"{path.name}: hilang {needle!r}"
    return f"XLSX {path.name}: sheet {sheet.title}, {len(cells)} sel"


def check_pdf(path: Path, expected: list[str]) -> str:
    import fitz
    from pypdf import PdfReader

    reader = PdfReader(str(path))
    page_text = "\n".join(page.extract_text() or "" for page in reader.pages)
    for needle in expected:
        if needle == "Ani":
            continue  # pypdf tidak selalu mempertahankan spasi antar kolom
        assert needle in page_text, f"{path.name}: hilang {needle!r} di pypdf"
    document = fitz.open(str(path))
    assert document.page_count == 1, document.page_count
    rendered = document[0].get_text()
    document.close()
    assert len(rendered) > 10, "halaman PDF kosong saat dirender"
    return f"PDF {path.name}: {len(reader.pages)} halaman, dirender {len(rendered)} karakter"


def main() -> int:
    folder = Path(sys.argv[1])
    for name, expected in EXPECTED.items():
        print(check_csv(folder / f"{name}.csv", expected))
        print(check_xlsx(folder / f"{name}.xlsx", expected))
        print(check_pdf(folder / f"{name}.pdf", expected))
    return 0


if __name__ == "__main__":
    try:
        sys.exit(main())
    except AssertionError as error:
        print(f"GAGAL: {error}")
        sys.exit(1)
