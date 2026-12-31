# Perencanaan: Import (Upsert) dan Export di Menu Laporan

Status: format v3 (2026-12-30); v3 menambah pembelian pemasok di atas format
v2 yang dipakai sinkronisasi Google Drive. Import tetap menerima v1 dan v2.
Menemani `docs/laporan-ux.md` dan `docs/report-rust-db-plan.md`.

## 1. Keputusan

- **Seluruh logika import/export dijalankan di Rust** (`report-engine`):
  membaca DB untuk export, memformat file, mem-parse file import, validasi,
  checksum, menentukan aksi konflik (skip/insert/update), dan menyusun batch
  yang siap ditulis.
- **Kotlin hanya UI + platform + eksekutor tulis**: memilih file lewat SAF,
  menampilkan pratinjau/progress, dan menjalankan upsert yang sudah diputuskan
  Rust di transaksi Room. Kotlin tidak memuat logika bisnis import/export.
- Satu-satunya pengecualian pada aturan "100% Rust" adalah **SQL tulis**:
  `AGENTS.md` §4 butir 6 menetapkan Room (Kotlin) sebagai satu-satunya
  penulis dan migrator DB. Rust tidak menulis ke DB, hanya ke file export.
- Alur data:
  - Export: **DB -> Rust -> file** (Room tidak disentuh untuk tulis).
  - Import: **file -> Rust (parse/validasi/rencana) -> batch -> Room (Kotlin) -> DB**.
- Ringkasnya: **data keluar: DB -> Rust -> Kotlin**. **Data masuk:
  Rust -> Kotlin -> DB** (Kotlin hanya mengeksekusi, keputusan tetap dari Rust).

## 2. Batas tanggung jawab

| Hal | Pemilik |
| --- | --- |
| Membaca DB untuk export | Rust (read-only, koneksi sama dengan laporan) |
| Format CSV/JSONL, urutan kolom, escaping | Rust |
| Parse file, validasi tipe/rentang/versi, checksum SHA-256 | Rust |
| Menentukan aksi per baris (skip/insert/update) terhadap DB | Rust (baca read-only) |
| Penyusunan batch dan ringkasan hasil | Rust |
| SAF (pilih file/lokasi), lifecycle UI, progress/cancel | Kotlin |
| Eksekusi `@Upsert`/`@Insert` di transaksi Room | Kotlin |
| Menampilkan error terstruktur | Kotlin |

Aturan tegas:

- **Semua logika berat dan logika bisnis di Rust**: parse, validasi, checksum,
  keputusan konflik, urutan baris, penggabungan, dan ringkasan.
- **Kotlin tinggal menerima** daftar `action` + baris dari Rust dan menulisnya
  ke Room. Satu-satunya keputusan Kotlin adalah "sudah ditulis" atau "gagal,
  rollback".
- Kotlin tidak pernah mem-parse isi file, menentukan konflik, atau menghitung
  ringkasan import. Rust tidak pernah membuat, mengubah, atau memigrasikan tabel.

## 3. Cakupan data

Room v19 menyimpan data warung berikut. Paket default dan opsional:

### Paket "Data warung" (default, selalu ikut)

- `orders` + `order_items` - pesanan, item, diskon, ongkir, pajak, total.
- `purchases` + `purchase_items` - pembelian ke pemasok, utang, dan snapshot
  harga per satuan.
- `catalog_products` + `catalog_meta` - katalog termasuk `show_in_report`.
- `payment_methods` + `payment_method_meta` - metode bayar.
- `store_settings` - nama toko, telepon, TikTok, zona waktu, `show_logo`.

### Opsional (centang, default mati)

- `store_settings.logo` (PNG, base64) - centang "Sertakan logo toko".
- `device_settings` - hasil tuning perangkat. Mengimpor dari perangkat lain
  bisa memperburuk performa; default **tidak** ikut.
- `camera_profiles`, `table_config_revisions` - konfigurasi kamera/meja untuk
  pindah perangkat.

### Tidak pernah ikut

- `outbox` - event yang belum di-ACK server; digabung antar perangkat bisa
  menggandakan atau menghilangkan event.
- `table_logs` - riwayat yang bisa di-prune dan bukan data warung.
- `catalog_meta`/`payment_method_meta` dikirim sebagai bagian paketnya
  (penanda `seeded`), bukan pilihan terpisah.

## 4. UI/UX

### 4.1 Lokasi menu

Di **overflow (⋮) top bar layar Laporan**, bukan tab baru:

- `Ekspor data...`
- `Impor data...`

Alasannya: dipakai sesekali, dan tab serta filter periode tetap fokus ke
laporan.

### 4.2 Export

Bottom sheet setelah tap:

1. **Format**: `CSV (untuk Excel)` (default) atau `JSONL (cadangan/impor ulang)`.
2. **Isi**: `Data warung` (default) atau `Cadangan lengkap` (membuka centang
   opsional di §3).
3. **Pratinjau** dari Rust: "Des 2026 · 1.234 pesanan · 56 produk · ±240 KB".
4. `Pilih lokasi & simpan` -> SAF `CreateDocument`, nama default
   `data-warung-2026-12-19-0815.jsonl`.

Setelah selesai: snackbar "Tersimpan: <nama file>" + aksi `Buka` / `Bagikan`
(share sheet, tidak ada auto-upload).

Aturan:

- CSV hanya untuk dibaca manusia (Excel); **tidak bisa diimpor ulang**.
- JSONL adalah format kanonik cadangan/import.
- File besar ditulis streaming ke SAF via `ParcelFileDescriptor`; Kotlin
  tidak pernah memuat seluruh file ke memory.

### 4.3 Import

1. Sheet penjelasan: "Menambahkan atau memperbarui data warung dari file
   cadangan aplikasi ini."
2. Banner opsional: `Ekspor dulu sebagai cadangan` (tercentang default).
3. `Pilih file` -> SAF `OpenDocument` (jsonl).
4. **Pratinjau validasi** (belum ada yang ditulis):
   - `12.345 baru · 230 diperbarui · 12 dilewati (lebih lama) · 3 error`
   - Per grup: pesanan, item, katalog, metode bayar, setelan toko.
   - Error per baris: `baris 1.200: qty bukan angka` + `Salin laporan error`.
5. **Kebijakan konflik** (satu pilihan untuk semua):
   - `Lewati yang sudah ada` (default)
   - `Perbarui bila file lebih baru` (bandingkan `updated_at`)
   - `Timpa dengan isi file` (dulu `Ganti semua`) - wajib ketik konfirmasi, hanya untuk restore. Menimpa baris yang ada di file tanpa melihat tanggal; baris lokal yang tidak ada di file **tidak** dihapus.
6. Konfirmasi -> progress (baris diproses / total, tombol `Batalkan`).
7. Hasil: `Berhasil`, `Dibatalkan (sebagian sudah tersimpan)`, atau
   `Gagal - tidak ada perubahan pada file rusak/checksum salah`.

### 4.4 Indikator loading (import dan export)

Keputusan (2026-12-19): indikator mengikuti batas waktu yang lazim dipakai
(Nielsen response time limits), bukan menunggu 3 detik:

- `0-500 ms` - tanpa indikator; operasi pendek tidak boleh berkedip.
- `>=500 ms` - indikator muncul (spinner atau bar).
- `>3 detik` - progress detail wajib: bar deterministik bila total diketahui
  (`120 dari 480 baris`), spinner bila tidak (export tanpa hitungan baris).
- `>10 detik` - tombol `Batalkan` wajib.

Untuk import, `Batalkan` juga tampil begitu progress detail muncul, karena
batch selalu bisa dibatalkan di antara batch. Export tidak bisa dibatalkan
(streaming satu panggilan FFI); sheet-nya dikunci (`Tutup` nonaktif) sampai
selesai agar hasilnya tidak hilang.

Implementasi: `transferFeedback` dan `rememberTransferElapsed` di
`ReportTransferSheet.kt`; total baris import diambil dari preview
(`insert + update`) dan diisi ke `ImportUiState.Importing.planned`.

## 5. Format file

### 5.1 CSV export (hanya tampilan)

UTF-8 dengan BOM, separator `;` (Excel Indonesia), uang sebagai integer
rupiah tanpa pemisah ribuan, tanggal `yyyy-MM-dd HH:mm` waktu toko.

```text
Transaksi
id;tanggal;pelanggan;metode_bayar;jumlah_item;total
123;2026-12-19 08:00;Ani;Tunai;3;90000

Produk
product_id;nama;badge;qty;omzet
1;Pempek bulat;PB;12;960000
```

### 5.2 JSONL (kanonik, format v3)

UTF-8 tanpa BOM, satu objek JSON per baris, urutan baris:
`meta` -> `store` -> `catalog`/`catalog_meta` -> `payment_method`/
`payment_method_meta` -> (opsional `device_settings`, `camera_profile`,
`table_config_revision`) -> `purchase` -> `purchase_item` -> `order`
(item inline) -> `tombstone` -> `footer`. Header pembelian selalu ditulis
sebelum item-itemnya karena item merujuk `purchase_id`/`purchase_uid`.

```json
{"type":"meta","format":"shop-yoo-data","version":3,"db_schema":19,
 "app_version":"1.4.2 (12)","exported_at":"2026-12-19T08:00:00Z",
 "device_id":"android-7f3a...",
 "scope":["orders","purchases","catalog","payment_methods","store_settings"]}
{"type":"store","row":{"id":1,"name":"Cemilin Pempek","phone":"...",
 "tiktok":"...","show_phone":true,"show_tiktok":false,
 "time_zone":"Asia/Makassar","show_logo":true,
 "updated_at":1797681600000,"device_id":"android-7f3a..."}}
{"type":"catalog","row":{"id":"1","name":"Pempek bulat","price":8000,
 "badge_label":"PB","badge_color1":-1,"badge_color2":-1,
 "position":0,"show_in_report":true,
 "updated_at":1797681600000,"device_id":"android-7f3a..."}}
{"type":"payment_method","row":{"id":"p1","name":"Tunai","position":0,
 "updated_at":1797681600000,"device_id":"android-7f3a..."}}
{"type":"purchase","row":{"id":9,"uid":"p-9f1c...","supplier_name":"Toko Sinar",
 "purchased_at":1797681600000,"items_total":42500,"shipping_idr":1000,
 "discount_idr":0,"total_idr":43500,"paid_idr":20000,"note":"gula",
 "created_at":1797681600000,"updated_at":1797681605000,
 "device_id":"android-7f3a..."}}
{"type":"purchase_item","row":{"id":1,"purchase_id":9,"purchase_uid":"p-9f1c...",
 "product_id":"1","name":"Gula pasir","unit":"kg","qty_milli":2500,
 "unit_price":17000,"subtotal":42500,"position":0}}
{"type":"order","row":{"id":123,"uid":"1f2e...","customer_name":"Ani",
 "customer_phone":"","date_text":"19/12/2026","mode":"Dine-in",
 "payment_method":"Tunai","instructions":"","discount_idr":"0",
 "shipping_idr":"0","tax_percent":"0","custom_charge_amount":"0",
 "custom_charge_desc":"","grand_total":90000,
 "created_at":1797681600000,"updated_at":1797681600000,
 "device_id":"android-7f3a..."},
 "items":[{"id":1,"product_id":"1","name":"Pempek bulat",
  "subtitle":null,"price":80000,"qty":1,"badge_label":"PB","position":0}]}
{"type":"tombstone","table":"catalog","key":"cat-lama",
 "deleted_at":1797681700000,"device_id":"android-7f3a..."}
{"type":"footer","lines":8,"sha256":"<hash baris meta..tombstone>"}
```

Aturan format:

- `version` adalah versi format (terbaru **3**) dan yang menentukan cara
  parse; import tetap menerima file `version` 1 dan 2. `db_schema`
  hanya informasi diagnostik (dipakai untuk peringatan).
- Baris v2/v3 membawa `updated_at` dan `device_id` (perangkat penulis
  terakhir); order dan pembelian membawa `uid` global UUID. Tombstone membawa
  `table`, `key`
  (`orders` = uid, `catalog`/`payment_methods` = id, `store` = `1`),
  `deleted_at`, dan `device_id`.
- Snapshot backup memakai format v3 yang sama, menyertakan tombstone dan
  (opsional) kamera/revisi meja. File incremental Google Drive memakai writer
  yang sama dengan filter `updated_at`/`deleted_at >= kursor`.
- Baris `purchase`/`purchase_item` hanya ada di v3. `purchase_uid` adalah
  identitas lintas perangkat; `supplier_key` **tidak** ditulis ke file dan
  dihitung ulang dari `supplier_name` saat import. Header dan semua item satu
  pembelian selalu berada dalam satu batch, jadi import yang berhenti di
  antara batch tidak menghapus rincian pembelian yang sudah diganti.
  Pengelompokan ini hanya mengubah isi batch, bukan jumlah baris: terukur
  2026-12-30 di host untuk 2.000 pembelian x 3 item (8.000 baris) tetap
  **80 batch** (limit 100 baris), preview 347 ms, total 357 ms; sebelum
  perubahan 80 batch, preview 335 ms, total 337 ms. Jadi biayanya di bawah
  6% (dalam rentang noise) dan bukan regression performa.
- Uang selalu integer rupiah; timestamp epoch millis + teks lokal.
- `logo` disimpan base64 di baris `store` hanya bila dicentang.
- Checksum SHA-256 dihitung Rust atas semua baris sebelum `footer`.
- Kolom historis (`discount_percent` berisi nominal rupiah) dipetakan Rust
  ke nama logis `discount_idr`, tidak dibocorkan ke pengguna.
- `created_at` dan `updated_at` wajib berisi epoch millis yang masuk akal
  (2000-01-01 s/d 2100-01-01), boleh sebagai angka atau teks angka. Bila
  `date_text` tidak ada, label dibangun dari `created_at`. Urutan penentuan
  `created_at` saat import:
  1. `created_at` dari file bila di dalam rentang tsb;
  2. `date_text` baris itu (`19 Des 2026 08:30`, `19/12/2026`,
     `2026-12-19`; tanpa jam = tengah malam) di zona waktu toko;
  3. `exported_at` baris `meta`.
  Bila ketiganya tidak ada, baris **ditolak** (tidak masuk DB) dengan alasan
  "created_at kosong dan tanggal tidak bisa dibaca". `updated_at` yang
  kosong/0/di luar rentang selalu disamakan dengan `created_at`, dan nilai
  yang valid tidak pernah lebih kecil dari `created_at`. `date_text` yang
  bukan tanggal dibangun ulang dari `created_at` di zona toko.

## 6. Kontrak FFI (UniFFI)

```rust
pub enum ExportFormat { Csv, Jsonl }

pub struct ExportOptions {
    pub db_path: String,
    pub period: ReportPeriod,
    pub hidden_product_ids: Vec<String>,
    pub format: ExportFormat,
    pub include_logo: bool,
    pub include_device_settings: bool,
    pub include_camera_config: bool,
}

pub fn export_data(
    options: ExportOptions,
    out_fd: i64,           // ParcelFileDescriptor dari SAF
) -> Result<ExportSummary, TransferError>;

pub enum ConflictPolicy { SkipExisting, UpdateIfNewer, ReplaceAll }

pub struct ImportSession;

impl ImportSession {
    pub fn open(in_fd: i64) -> Result<ImportSession, TransferError>;
    /// Membaca metadata + checksum + membandingkan dengan DB (read-only),
    /// tanpa menulis apa pun.
    pub fn preview(&mut self, db_path: String, policy: ConflictPolicy)
        -> Result<ImportPreview, TransferError>;
    /// Satu batch siap tulis (maks N baris) atau `None` bila selesai.
    pub fn next_batch(&mut self, max_rows: u32)
        -> Result<Option<ImportBatch>, TransferError>;
    /// Dipanggil setelah batch berhasil di-commit Kotlin.
    pub fn acknowledge(&mut self, rows: u32) -> Result<(), TransferError>;
    pub fn summary(&self) -> ImportSummary;
}
```

- `out_fd`/`in_fd` dipakai agar Rust menulis/membaca langsung stream dari SAF
  tanpa menyalin seluruh file. Alternatif fallback: path file cache sementara.
- `ImportBatch` berisi baris bertipe per tabel (`Vec<OrderRow>`,
  `Vec<OrderItemRow>`, `Vec<CatalogRow>`, ...) plus `action` per baris yang
  sudah diputuskan Rust.
- `preview` membuka DB read-only (aturan yang sama dengan laporan:
  `SQLITE_OPEN_READ_ONLY`, `busy_timeout`, cek `user_version`).

## 7. Alur import end-to-end

1. Kotlin membuka file SAF dan memanggil `ImportSession.open`.
2. Rust membaca baris `meta`, memeriksa `format`, `version`, checksum; gagal
   -> error sebelum DB disentuh.
3. `preview` membaca DB read-only, membandingkan kunci per baris, dan
   mengembalikan rencana: `insert`, `update`, `skip`, `error { line, reason }`.
4. Kotlin menampilkan pratinjau; user memilih kebijakan dan konfirmasi.
5. Kotlin memanggil `next_batch` -> Rust mem-parse dan memvalidasi maks N baris
   -> Kotlin menulis batch di `withTransaction` Room -> `acknowledge`.
6. Batch berulang hingga habis; kotak rangkuman ditampilkan.

Pilihan transaksi:

- Batch per 10.000 baris, masing-masing transaksi Room sendiri. Karena
  upsert bersifat idempotent, pembatalan meninggalkan prefix yang konsisten
  dan import ulang file yang sama melanjutkan tanpa dobel.
- Mode `Timpa dengan isi file` dijalankan dalam **satu** transaksi (berlaku hanya untuk
  database kosong/restore yang disahkan), sehingga batal = rollback penuh.

## 8. Identitas dan aturan upsert

- Kunci: order dan pembelian memakai `uid` UUID (Room v18/v19; baris lama
  di-backfill saat migrasi), katalog/metode bayar memakai primary key,
  setelan toko `1`.
- `orders.id` tetap ID lokal untuk laporan/relasi Room; `id` autoincrement
  tidak dipakai sebagai identitas lintas perangkat.
- LWW: `(updated_at, device_id)`; tombstone yang lebih baru menghapus baris,
  baris yang lebih baru mengalahkan tombstone lama.
- `device_settings` tidak punya kolom penulis, jadi hanya `updated_at` yang
  dibandingkan; baris dengan milidetik sama tetap milik HP ini (hasil ukur
  perangkat ini tidak diganti oleh kiriman lain).
- `camera_profiles` memakai `(updated_at, device_id)` dengan `device_id` hasil
  ekspor; kolom yang kosong/NULL jatuh ke `device_id` baris `meta`.
- Idempotent: mengimpor file yang sama dua kali tidak mengubah apa pun.
- Order yang sudah ada dan file lebih lama -> `skip` (default).
- `REPLACE_ALL` hanya untuk DB kosong atau setelah konfirmasi `GANTI`.
- Item mengikuti order induknya (CASCADE Room menangani penghapusan).
- Timestamp tidak pernah di-reset oleh upsert: `created_at` yang sudah ada di
  Room dipertahankan saat baris di-update (dipakai sebagai kunci "lebih baru"
  lewat `updated_at`), dan baris tanpa timestamp tidak pernah ditulis.

## 9. Error terstruktur

| Error | Pesan UI |
| --- | --- |
| `FileUnreadable` | "File tidak bisa dibaca." |
| `FormatUnsupported` | "Bukan file cadangan aplikasi ini." |
| `VersionNewer { found, max }` | "File dari versi aplikasi lebih baru. Perbarui aplikasi." |
| `ChecksumMismatch` | "File rusak atau tidak lengkap." |
| `MalformedRow { line, reason }` | "Baris N: <alasan>" (maks 100 ditampilkan) |
| `DatabaseBusy` | "Data sedang dipakai. Coba lagi." |
| `ImportFailedRolledBack` | "Import gagal, tidak ada perubahan." |

Validasi baris di Rust: tipe, rentang (`qty` 0..999, harga >= 0), panjang
string (nama maks 200, telepon 32), enum (`mode`, `payment_method` boleh
teks bebas), referensi (`order_id` item harus ada), dan duplikat dalam file.

## 10. Keamanan dan privasi

- File berisi nama/telepon pelanggan: tampilkan peringatan "Berisi data
  pelanggan" dan jangan auto-bagikan.
- Selalu lewat SAF; tidak ada path yang dibangun dari input user (tanpa
  path traversal).
- Tidak ada SQL dinamis: semua query Rust memakai parameter.
- File sementara di cache dihapus di `finally`.
- Tidak ada jaringan; tidak ada upload otomatis.

## 11. Batas dan performa

- Maks 1 file, 2 GB, 10 juta baris.
- Export membaca DB dengan keyset yang sama dengan laporan; memory
  sebanding satu halaman + buffer tulis (bounded).
- Import membaca baris per baris; batch dibatasi `N` baris sehingga memory
  aplikasi tidak tumbuh dengan ukuran file.
- WAL SQLite yang tumbuh selama import besar dicatat; checkpoint setelah
  selesai.
- Budget memory diuji dengan harness di
  `docs/report-rust-db-test-plan.md` §11 (counting allocator).

## 12. Testing

Rust (`report-engine`, tanpa Gradle):

- Round-trip: ekspor JSONL -> impor ke DB kosong -> DB identik (per tabel).
- CSV: urutan kolom, quoting, BOM, uang tanpa pemisah ribuan.
- Malformed: file kosong, baris terpotong, BOM salah, CRLF, JSON rusak,
  `qty` negatif, versi lebih baru, checksum salah, referensi item yatim.
- Kebijakan konflik: skip/update-if-newer/replace pada fixture yang sama.
- Idempotent: impor dua kali -> tidak ada perubahan pada kali kedua.
- Memory: 1 juta baris JSONL, puncak allocator di bawah budget.
- Export dari DB besar: jumlah halaman terbatas dan tidak ada `SELECT *`.

Kotlin (Room, host test):

- `@Upsert` per batch dan rollback saat DAO melempar error di tengah.
- Resume setelah batal: prefix tersimpan, import ulang melanjutkan.
- `REPLACE_ALL` dalam satu transaksi -> batal = rollback penuh.

UI:

- State machine `Idle -> Picking -> Validating -> Preview -> Importing ->
  Done/Error`, termasuk tombol `Batalkan`.

## 13. Tahapan dan estimasi

1. **(1 jam)** Kontrak FFI + export CSV/JSONL streaming dari DB.
2. **(45 menit)** Writer JSONL + checksum + footer.
3. **(1,5 jam)** Import: parse, validasi, preview konflik, batch.
4. **(45 menit)** Room upsert per batch + state machine UI + SAF.
5. **(45 menit)** Test Rust/Kotlin + pencatatan angka.
6. **(1 jam, tahap 2)** `external_id` UUID, mode replace, share sheet.

Total MVP: ± 4,5 jam.

## 14. Status implementasi

### 14.1 Pembaruan 2026-12-30 (format v3 + pembelian)

- Format JSONL naik ke **v3** menambahkan `purchase`/`purchase_item`; import
  tetap menerima v1 dan v2. File v2 yang membawa baris pembelian ditolak
  dengan pesan versi 3, jadi tidak ada data separuh terbaca.
- Room naik ke **v19** (`purchases`, `purchase_items`, `visible_in_order`,
  `purchase_unit`); `MAX_SCHEMA` Rust = 19.
- Batch import mengelompokkan satu pembelian dan seluruh itemnya supaya
  penggantian header tidak pernah menghapus rincian lebih dulu.

### 14.2 Pembaruan 2026-12-28 (format v2 + sinkronisasi)

- Format JSONL naik ke **v2** (`uid`, `updated_at`, `device_id`, tombstone,
  meta `device_id`); import kompatibel dengan v1.
- Room naik ke **v18**; `MAX_SCHEMA` Rust = 18.
- `export_changes`/snapshot backup disiapkan untuk Google Drive sync.
Detail keputusan ada di `docs/backup-google-drive-plan.md` dan ADR 0012.

### 14.3 Implementasi awal (2026-12-19)

Sudah dikerjakan:

- Rust `report-engine::transfer`: parse JSONL spooled, validasi, checksum,
  preview konflik, batch `ImportSession`, export CSV/JSONL streaming dari DB
  read-only. `open_file` tidak menghapus file milik pemanggil (SAF cache).
- FFI `core-ffi/src/transfer.rs`: `exportData`, `previewExport`,
  `ImportSession` (open/preview/nextBatch/acknowledge/summary).
- Kotlin: `Transfer.kt` (domain), `TransferWriter` (upsert Room per batch;
  order mempertahankan id file, item mendapat id baru), `ReportTransferRepository`
  (state machine + mode satu transaksi untuk `Timpa dengan isi file`),
  `RustTransferEngine`, sheet export/import di menu overflow Laporan, SAF
  `CreateDocument`/`OpenDocument`.

Angka test aktual:

| Gate | Hasil |
| --- | --- |
| `cargo test -p report-engine` | 53 test hijau (15 di antaranya `tests/transfer.rs`), 5 ignored |
| `cargo test --workspace` | seluruh binary hijau |
| `cargo clippy --workspace --all-targets -- -D warnings` | hijau |
| `cargo fmt --all -- --check` | hijau |
| `:core:database:testDebugUnitTest` | hijau (termasuk 2 test upsert import) |
| `:feature:order:testDebugUnitTest` | hijau (termasuk `ReportTransferStateTest`) |
| `:app:testDebugUnitTest` + `:app:lintDebug` | hijau |

Verifikasi end-to-end di emulator (2026-12-19, `emulator-5554`, x86_64,
API 34, RAM 2 GB - bukan 4 GB):

- Export CSV lewat SAF `CreateDocument` berhasil (134 B, 5 baris, file terbaca
  dengan header `Transaksi` dan `Produk`).
- Export JSONL berhasil (2.568 B, 16 baris) dengan `meta`, `catalog`,
  `payment_method`, `order`, dan `footer` ber-checksum; checksum footer
  dicocokkan ulang secara eksternal dan sama.
- Import JSONL lewat SAF `OpenDocument`: preview `0 baru · 0 diperbarui ·
  14 dilewati · 0 error`, lalu ganti kebijakan ke `Timpa dengan isi file` dengan
  konfirmasi `GANTI`: preview `0 baru · 14 diperbarui`, import selesai
  `0 baru · 14 diperbarui · 0 dilewati · 0 error`, dan laporan tetap
  `Rp 50.000` setelahnya.
- PSS aplikasi setelah import: 136.921 kB, RSS 227.188 kB (`dumpsys meminfo`).

Dua bug ditemukan dan diperbaiki dari verifikasi ini:

1. `open_file` mengosongkan path sumber, sehingga `preview` gagal dengan
   `FileUnreadable`. Kepemilikan file sekarang ditandai flag `owned`, bukan
   path kosong; test `open_file_reads_the_callers_file_and_never_deletes_it`.
2. Mengganti kebijakan konflik memanggil `preview` lagi, tetapi sumber file
   sudah dilepas setelah preview pertama (`InvalidState`). Path pemanggil kini
   disimpan dan dibuka ulang; test
   `preview_can_run_again_after_changing_the_policy`.

Catatan: `jniLibs` di mesin ini sempat memuat `libcore_ffi.so` lama tanpa
simbol transfer; jalankan `tools/android-build/build-rust.ps1` sebelum
`assembleDebug`.

Belum diverifikasi: harness memory jutaan baris
(`docs/report-rust-db-test-plan.md` §11) dan klaim RAM di HP 4 GB asli.
