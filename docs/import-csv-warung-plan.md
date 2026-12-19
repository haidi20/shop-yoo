# Perencanaan: Import Catatan Penjualan CSV (nama produk mengikuti JSONL)

Status: dikerjakan (2026-12-19). Parser CSV, peta nama, preview, dan batch import
sudah ada di `rust-core/report-engine/src/transfer/` (`csv.rs`, `import.rs`) dengan
test di `rust-core/report-engine/tests/transfer.rs`. Format dideteksi dari isi file
(baris pertama `{` -> JSONL, selain itu CSV), bukan dari ekstensi. Gate Rust
(`fmt`, `clippy -D warnings`, `cargo test --workspace`) dan
`:feature:order:testDebugUnitTest` hijau.
Acuan: `docs/laporan-import-export.md` (import JSONL kanonik), `docs/laporan-ux.md`,
`docs/report-rust-db-plan.md` §16.1 (Room satu-satunya penulis DB).

## 1. Tujuan

Mengimpor catatan penjualan warung yang ditulis manual di spreadsheet (CSV, lihat §3)
ke aplikasi, dengan **nama produk mengikuti katalog JSONL** (patokan), bukan singkatan
CSV. Bila CSV merujuk produk yang tidak ada di katalog JSONL, produk itu **ditambahkan**
dari data CSV (nama, harga, qty).

Contoh data sumber: `48b257a8-...-csv.csv` - 118 baris, Oktober-Desember 2026,
46 transaksi terisi, 2 baris `TOTAL` bulanan.

## 2. Keputusan

| Topik | Keputusan |
| --- | --- |
| Peran tiap file | JSONL = patokan nama produk; CSV = sumber transaksi (qty, harga, total) |
| Kunci pencocokan | `id` produk untuk JSONL; `(kategori, ukuran)` untuk kolom CSV |
| Produk tidak dikenal | Tambah ke katalog dengan nama dari CSV, qty > 0 di file |
| Identitas order | `csv:<file sha256>:<bulan>:<No.>` - idempoten, dapat dihitung Rust |
| Tanggal | Dari teks `TANGGAL` (bukan nomor hari), zona waktu toko |
| Harga | Per baris dari kolom HARGA; katalog hanya diisi bila produk baru |
| Baris `TOTAL`, `UPDATE STOK`, bulan kosong | Dilewati, dilaporkan sebagai ringkasan |
| Penulis DB | Room (Kotlin); Rust parse, validasi, preview, batch |

## 3. Struktur CSV sumber

32 kolom, tiga tingkat header (baris 1-2), blok bulanan dipisah baris `OKTOBER 2026`
dan `TOTAL`.

| Posisi | Isi |
| --- | --- |
| 0 | `No.` urut per bulan (kosong di sebagian baris) |
| 1 | `TANGGAL` - teks `1 October 2026`, urut tidak selalu naik |
| 2 | `NAMA` pelanggan; prefix `R -` = reseller, `J -` = jalan, `-` = tanpa nama |
| 3 | `TT/IG/WA` - selalu `WA` |
| 4-11 | Qty: BULAT, PEMSOY, SELAM, LENJER, THERMAL BAG besar/kecil, CUKO 250/150 |
| 12 | ALAMAT (kosong di semua baris contoh) |
| 13-20 | HARGA per item (teks `"80,000"`), urutan sama dengan kolom 4-11 |
| 21 | DISC/PROMO |
| 22 | TOTAL (teks) |
| 23 | KETERANGAN |
| 24-31 | KEUNTUNGAN per item - **tidak diimpor** |

Header berulang di dalam satu baris data (`THERMAL BAG`, `CUKO` muncul dua kali), jadi
ambiguity hanya bisa dipecahkan dengan **posisi kolom**, bukan label.

## 4. Peta nama produk (JSONL = patokan)

Header kolom 1-2 CSV dipetakan ke nama katalog JSONL:

| Kategori CSV | Ukuran CSV | Nama JSONL (patokan) |
| --- | --- | --- |
| BULAT | - | `Pempek bulat` |
| PEMSOY | - | `Pempek siomay` |
| SELAM | - | `Pempek kapal selam` |
| LENJER | - | `Pempek lenjer` |
| THERMAL BAG | BESAR | `Thermal bag besar` |
| THERMAL BAG | KECIL | `Thermal bag kecil` |
| CUKO | 250ml | `Extra cuko ±250 ml` |
| CUKO | 150ml | `Extra cuko ±150 ml` |

Aturan pencocokan (di Rust):

1. Cocokkan persis `(kategori, ukuran)` dari tabel di atas ke entri katalog.
2. Normalisasi bila tidak persis: huruf kecil, trim, buang spasi ganda, samakan
   `±`/`+-`, satuan `ml`/`ML`. Hanya untuk toleransi, bukan menebak.
3. Bila ada lebih dari satu kandidat (mis. dua "Extra cuko" tanpa ukuran) -> jangan
   menebak; tandai `AmbiguousProduct` dan tampilkan di UI untuk dipilih.
4. Bila tidak ada kandidat -> produk baru (lihat §5).
5. Nama di `order_items.name` selalu **salinan nama katalog JSONL** saat import.

Contoh tidak konsisten yang sudah ada: item order 5 di JSONL bernama
`Extra cuko (bulat, selam, lenjer)` dengan `product_id` yang di katalog bernama
`Extra cuko ±250 ml`. Import baru tidak boleh menghasilkan kasus seperti ini.

## 5. Produk baru dari CSV

- Dibuat dengan: `name` = `"<Nama dasar> <ukuran>"` (mis. `Kentang mustofa 400 gram`,
  atau tanpa ukuran bila kosong), `price` = harga baris pertama dengan qty > 0,
  `badge_label` dari tabel singkatan (PE untuk pempek, EX cuko, TH thermal, KE
  kentang), `position` = urutan kemunculan setelah produk terakhir, `show_in_report`
  = true, warna badge = pasangan default berulang.
- `id` dibuat Room (`cat_<epoch millis>` pola yang sudah dipakai).
- Selalu ditampilkan di preview sebagai daftar "Produk baru" dengan checkbox
  (default centang); user boleh membatalkan agar qty-nya dianggap item kustom.
- Catatan: CSV contoh punya kolom `CUKO 150ml` dan `THERMAL BAG` yang sudah ada di
  katalog JSONL, dan tidak punya kolom Kentang mustofa - jadi produk baru hanya
  muncul bila CSV memang memuat kategori yang belum ada di katalog.

## 6. Baris yang diimpor

- Baris transaksi: `No.` kosong/terisi tidak masalah; `TANGGAL` terisi; minimal satu
  qty > 0.
- Order baru dibuat per baris: `customer_name` dari NAMA (prefix `R - `, `J - `
  dibuang dari nama, dicatat di `instructions` sebagai `Reseller`/`Ojek`),
  `customer_phone` kosong (CSV tidak punya), `payment_method` kosong, `mode` =
  `CatalogOrder`, `discount_idr` dari DISC/PROMO bila nominal, `shipping_idr` 0
  (CSV tidak punya ongkir).
- `grand_total` diambil dari kolom TOTAL, tetapi divalidasi: `sum(qty * harga) -
  disc` harus sama. Bila beda -> `TotalMismatch` di preview (lihat §10).
- `created_at` dari tanggal teks + jam `00:00` (CSV tidak punya jam), waktu toko.
  Beberapa baris bertanggal mundur (mis. 18 Nov setelah 23 Nov) - dipertahankan apa
  adanya, urutan laporan memakai `created_at`.
- `date_text` disimpan ulang dari `created_at` agar konsisten.

## 7. Yang dilewati

- Baris `TOTAL` bulanan.
- Blok `UPDATE STOK` (multi-baris berkutip).
- Baris bulan kosong (Desember: hanya placeholder `WA`).
- Kolom KEUNTUNGAN (informasi internal pemilik, bukan data transaksi).
- Baris tanpa qty dan tanpa total.

Ringkasan "dilewati" ditampilkan di preview (mis. "2 baris TOTAL, 1 blok stok,
14 baris kosong").

## 8. Identitas dan upsert

- Key order: `csv:<sha256 file>:<YYYY-MM>:<No.>`. Bila No. kosong, pakai nomor urut
  baris transaksi dalam bulan tersebut. Import file yang sama dua kali -> semua
  `skip`.
- Katalog: kunci `catalog_products.id`; produk baru dibuat sekali, pencocokan ulang
  di import berikutnya lewat §4 (nama), bukan membuat duplikat.
- Konflik order (id sudah ada, isi beda): default `skip`, opsi `update` mengganti
  order + item dalam satu transaksi (CASCADE Room untuk item lama).
- `items.id` dibiarkan autoincrement Room; item lama milik order yang di-update
  dihapus dulu oleh CASCADE saat order diganti.

## 9. Kontrak FFI (UniFFI)

Ditambahkan di `report-engine` (jalur laporan), bukan crate baru:

```rust
pub struct CsvImportOptions {
    pub csv_fd: i64,
    pub catalog_jsonl_fd: Option<i64>, // patokan nama; None = pakai DB
    pub db_path: String,
    pub policy: ConflictPolicy,
    pub add_missing_products: bool,
}

pub struct CsvImportSession;

impl CsvImportSession {
    pub fn open(options: CsvImportOptions) -> Result<CsvImportSession, TransferError>;
    /// Parse + validasi + bandingkan katalog (DB read-only). Tanpa menulis.
    pub fn preview(&mut self) -> Result<CsvImportPreview, TransferError>;
    /// Batch siap tulis: order, item, produk baru, aksi per baris.
    pub fn next_batch(&mut self, max_rows: u32)
        -> Result<Option<CsvImportBatch>, TransferError>;
    pub fn acknowledge(&mut self, rows: u32) -> Result<(), TransferError>;
    pub fn summary(&self) -> CsvImportSummary;
}

pub struct CsvImportPreview {
    pub orders_new: u32,
    pub orders_skip: u32,
    pub products_matched: u32,
    pub products_new: Vec<NewProduct>,
    pub ambiguous: Vec<AmbiguousProduct>,
    pub lines_ignored: u32,
    pub warnings: Vec<CsvImportWarning>,
}
```

- Rust memakai parser CSV sendiri (quoting RFC 4180, multiline field) atau crate
  `csv` yang sudah ada di workspace bila tersedia - tanpa dependensi baru bila bisa.
- Kotlin hanya: pilih file SAF, tampilkan preview, jalankan upsert per batch di
  transaksi Room, progress/cancel.

## 10. Error dan peringatan

| Kode | Pesan UI |
| --- | --- |
| `CsvUnreadable` | "File CSV tidak bisa dibaca." |
| `CsvMalformed { line, reason }` | "Baris N: <alasan>." |
| `CsvHeaderMissing` | "Header kolom produk tidak dikenali." |
| `AmbiguousProduct { category, size }` | "Produk '<x>' cocok ke lebih dari satu katalog." |
| `TotalMismatch { line, csv, hitung }` | "Baris N: total CSV beda dengan hitungan." (peringatan; baris tetap diimpor dengan hitungan bila user setuju) |
| `DateUnparsable { line, text }` | "Baris N: tanggal '<x>' tidak dikenali." |
| `NoImportableRows` | "Tidak ada transaksi yang bisa diimpor." |

Tanggal CSV berbahasa Inggris (`1 October 2026`) - parser harus menerima nama bulan
Inggris apa adanya, tanpa mengubah locale perangkat.

## 11. UI/UX

Di menu Laporan -> Import, tambah pilihan "Catatan penjualan (CSV)".

1. Pilih file CSV (SAF). Opsional: pilih file JSONL katalog sebagai patokan
   (default: katalog di DB, yang berasal dari import JSONL sebelumnya).
2. Preview: ringkasan §9 + daftar produk yang cocok, produk baru (checkbox),
   produk ambigu (pilihan), dan peringatan per baris.
3. Tombol "Impor" -> progress per batch, bisa batal (rollback batch terakhir).
4. Ringkasan hasil: N order ditambahkan, M dilewati, K produk baru.

## 12. Testing

- Rust unit: parser CSV (quoting, multiline, header berulang), peta nama §4,
  normalisasi, tanggal Inggris, validasi total, batch.
- Fixture: salinan anonim CSV contoh (pelanggan diganti `Pelanggan 1..n`, nomor
  telepon dihapus) disimpan di `testdata` kecil, bukan file asli.
- Kasus: import dua kali = idempoten; produk ambigu; produk baru ditolak;
  total mismatch; baris DESC tidak ada; urutan tanggal mundur.
- Kotlin: upsert batch di transaksi, rollback saat gagal, state UI.
- Gate: `cargo test --workspace`, `:feature:order:testDebugUnitTest`,
  `:app:lintDebug`; tanpa Gradle untuk test Rust.

## 13. Tahapan

1. Parser CSV + peta nama + fixture anonim (Rust).
2. Preview + kontrak FFI + binding.
3. Batch upsert + transaksi Room + UI SAF.
4. Produk baru/ambigu + peringatan.
5. Test penuh, dokumentasi hasil aktual di sini.

## 14. Pertanyaan terbuka

- Prefix `R -`/`J -` di NAMA: disimpan dalam nama pelanggan atau dicatat terpisah?
  Rencana awal: dibuang dari nama, dicatat di keterangan order.
- DISC/PROMO di CSV berisi nominal rupiah atau teks bebas? Contoh kosong; perlu
  data nyata untuk memastikan.
- Produk baru dari CSV perlu ikut `show_in_report` true? Rencana awal: ya.
