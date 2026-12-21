# Perencanaan: Menu Laporan Sepenuhnya di Rust (Kotlin = FE)

Status: diimplementasikan (Rust + FFI + Room 17 + wiring Kotlin). Tanggal: 2026-12-19.
Hasil hard test ada di `docs/report-rust-db-test-plan.md` §10.

## 1. Keputusan

- Di menu Laporan, **seluruh logika** dijalankan di Rust: rentang periode, paging,
  pengelompokan, total, filter produk tersembunyi, dan penyusunan hasil.
- **Kotlin hanya FE**: memilih periode/tab, memanggil Rust, dan menampilkan hasil.
- Alur data: **DB -> Rust -> Kotlin**.
- **Dilarang `SELECT *`** atau memuat seluruh riwayat ke memory. Data dibaca
  bertahap dengan `LIMIT` dan keyset cursor.
- Rust adalah **satu-satunya pembaca** tabel laporan. Room (Kotlin) tetap
  satu-satunya penulis dan migrator schema.

## 2. Kondisi sekarang

- `ReportRepository` menerima hasil `OrderDao.all()`, yaitu
  `SELECT * FROM orders ORDER BY updated_at DESC` beserta item per pesanan
  (`OrderWithItems`).
- Seluruh hasil itu dipetakan ke `ReportOrderInput` lalu dikirim ke Rust dalam
  satu pemanggilan FFI.
- Rust membuang pesanan di luar periode setelah semuanya sudah dimuat
  (`period_bounds` di `rust-core/report-engine/src/aggregate.rs`).
- Akibatnya memory dan waktu baca DB sebanding **seluruh riwayat**, bukan
  periode yang dipilih. Untuk data setahun atau lebih ini pemborosan besar.

## 3. Arsitektur target

```
ReportScreen (Compose, Kotlin)          <- hanya tampilan
   |  pilih periode / tab
   v
ReportViewModel (Kotlin)
   |  summarizeFromDb(dbPath, period, hiddenProductIds)
   v
RustReportEngine (FFI wrapper)
   |
   v
report-engine (Rust)                   <- seluruh logika laporan
   |  query keyset + LIMIT (read-only)
   v
Room SQLite (dibuka Rust read-only)
   |
   v
ReportResult { summary, daily, products, rows }
   |
   v
ReportScreen
```

## 4. Batas kepemilikan

| Hal | Pemilik |
| --- | --- |
| Menulis pesanan, migrasi schema, index | Room (Kotlin) |
| Membaca data laporan | Rust (read-only) |
| Periode, paging, agregasi, filter produk | Rust |
| Memilih periode/tab, menampilkan angka | Kotlin |

Kotlin tidak pernah menerima daftar pesanan untuk laporan, dan tidak menghitung
total apa pun.

## 5. Model akses DB

| Opsi | Siapa yang query laporan | Hasil |
| --- | --- | --- |
| A (dipakai) | Rust membuka file SQLite Room secara read-only | Kotlin benar-benar hanya tampilan |
| B | Callback paged: Rust meminta halaman, Kotlin yang query | Aman, tetapi Kotlin masih menyentuh DB |
| C | Kotlin memuat semua, Rust agregasi | Kondisi sekarang, berat |

Keputusan: **opsi A**, dengan pagar keselamatan di bagian 6.

## 6. Pagar keselamatan akses DB

- Buka dengan `SQLITE_OPEN_READ_ONLY`; Rust tidak pernah `CREATE`, `ALTER`,
  `INSERT`, `UPDATE`, atau migrasi.
- Room sudah memakai WAL, sehingga pembaca tidak memblokir penulis.
  Set `PRAGMA busy_timeout = 5000`.
  Catatan (2026-12-21): klaim "Room sudah memakai WAL" belum ditegakkan di kode -
  `MonitorDatabase.create` tidak memasang `setJournalMode`, jadi ini mengandalkan
  default Room. Lihat `docs/kotlin-rust-boundary.md` F-08.
- Setiap pemanggilan laporan membuka koneksi sendiri di thread background
  (bukan main thread). `rusqlite::Connection` tidak `Sync`, jadi tidak dibagi
  antar thread.
- SQLite dibundel di Android (`bundled` feature) agar tidak bergantung versi
  sistem.
- Sebelum query, baca `PRAGMA user_version` dan cocokkan dengan rentang schema
  yang didukung Rust. Di luar rentang: kembalikan error terstruktur
  ("perbarui aplikasi"), bukan laporan kosong atau salah.
- Path DB diberikan Kotlin dari `context.getDatabasePath(...)`; tidak ada path
  yang ditulis di kode Rust.
- **Cap rentang**: satu laporan hanya boleh memindai `MAX_RANGE_DAYS = 366`
  hari (satu tahun kabisat). Picker di UI menolak rentang lebih panjang
  sebelum panggilan FFI ("Rentang maksimal 1 tahun"), dan Rust tetap
  memvalidasi `PeriodBounds` sebagai jaring pengaman untuk pemanggil yang
  menyusun bounds sendiri (`ReportError::RangeTooLong`). Batas ini menjaga
  laporan tetap "laporan", bukan ekspor seluruh riwayat.
- **Pembatalan**: pembacaan berjalan blocking di dalam SQLite, jadi coroutine
  cancellation tidak bisa menyentuhnya. Kotlin memegang `ReportCancelToken`
  untuk panggilan yang sedang berjalan dan memanggil `cancel()` saat filter
  berubah atau layar ditutup; Rust memeriksa flag itu di antara halaman dan
  mengembalikan `ReportError::Cancelled`. Token hanya bisa dibatalkan, tidak
  di-reset: setiap pembacaan baru membuat token baru.

## 7. Query tanpa SELECT all

Halaman pesanan (keyset, bukan offset):

```sql
SELECT id, created_at, grand_total, customer_name, payment_method
FROM orders
WHERE created_at >= ?1 AND created_at < ?2
  AND (?3 IS NULL OR created_at < ?3 OR (created_at = ?3 AND id < ?4))
ORDER BY created_at DESC, id DESC
LIMIT ?5
```

Item untuk halaman tersebut (bukan join tanpa batas):

```sql
SELECT order_id, product_id, name, badge_label, price, qty
FROM order_items
WHERE order_id IN (...)
```

Aturan:

- Daftar kolom tidak ditulis ulang di SQL: `ORDER_COLUMNS` dan
  `ITEM_COLUMNS` di `db.rs` adalah satu-satunya sumber, dan
  `ORDERS_PAGE_SQL`/`items_sql()` mengembang dari situ. Kolom tabel yang tidak
  dipakai laporan (`discount_percent`, `shipping_idr`, `tax_percent`, `mode`,
  `instructions`, `customer_phone`, `date_text`, `updated_at`, custom charge,
  `subtitle`, `id` item) tidak pernah ikut di-`SELECT`.
- `?1`/`?2` pada `WHERE created_at >= ?1 AND created_at < ?2` **bukan** hasil
  hitung ulang di Rust pada alur UI: Kotlin memanggil `reportPeriodBounds`,
  lalu mengirim `PeriodBounds` itu ke `summarizeFromDbBounds`
  (`summarize_from_db_bounds`). Rust memakai dua millis tersebut persis, baik
  di SQL maupun di akumulator, sehingga baris yang dihitung sama dengan baris
  yang di-`WHERE`.
- Ukuran halaman default 500 pesanan, dapat diubah Rust.
- `MAX_PAGES` (200 000) berhenti dengan `ReportError::PageLimitReached`, bukan
  `MalformedRow`: barisnya sehat, hanya walk-nya yang terlalu panjang, sehingga
  UI tidak pernah bilang "data rusak" saat datanya baik-baik saja.
- `has_more` diketahui dengan meminta `limit + 1` baris lalu memotong.
- Cursor gabungan `(created_at, id)` mencegah baris terlewat atau dobel saat
  ada beberapa pesanan dengan timestamp sama.
- Tidak ada query yang mengembalikan seluruh tabel.

## 8. Index dan migrasi

Di Room (`core:database`):

- `orders(created_at, id)` untuk query periode dan keyset.
- `order_items(order_id)` untuk pengambilan item per halaman.

Migrasi Room kecil, diekspor schema-nya, dan diuji bahwa baris lama tetap utuh.
Index ini milik Room; Rust hanya memanfaatkannya.

## 9. Kontrak FFI (UniFFI)

```rust
impl ReportEngine {
    fn summarize_from_db(
        &self,
        db_path: String,
        period: ReportPeriod,
        hidden_product_ids: Vec<String>,
    ) -> Result<ReportResult, ReportError>;

    // Alur UI: jendela diputuskan Kotlin, Rust tidak menghitung ulang.
    fn report_period_bounds(period: ReportPeriod) -> Result<PeriodBounds, ReportError>;
    fn summarize_from_db_bounds(
        &self,
        db_path: String,
        bounds: PeriodBounds,
        hidden_product_ids: Vec<String>,
    ) -> Result<ReportResult, ReportError>;

    // Jalur yang dipakai layar Laporan: sama dengan di atas, tetapi bisa
    // dihentikan di antara halaman lewat handle yang dipegang Kotlin.
    fn summarize_from_db_bounds_cancellable(
        &self,
        db_path: String,
        bounds: PeriodBounds,
        hidden_product_ids: Vec<String>,
        cancel: Arc<ReportCancelToken>,
    ) -> Result<ReportResult, ReportError>;
}
```

- Tidak ada callback; Kotlin tidak memegang data pesanan.
- `hidden_product_ids` hanya set kecil id produk, dikirim sekali.
- `ReportResult` berisi ringkasan transaksi, total harian, grup produk, dan
  baris transaksi **terbatas per halaman tampilan**.
- `summarize_from_db_bounds` adalah jalur yang dipakai layar Laporan:
  `PeriodBounds { start_millis, end_millis, zone_id }` dihasilkan
  `report_period_bounds`, lalu dipakai verbatim sebagai `WHERE` dan sebagai
  jendela akumulator. `zone_id` hanya memberi label hari pada rincian harian;
  ia tidak menggeser jendela.
- API lama (`summarizeTransactions`, `summarizeProducts`) tetap dipertahankan
  untuk test dan paritas, dan `summarize_from_db` tetap ada untuk pemanggil
  yang hanya punya `ReportPeriod`.
- `ReportCancelToken` diekspor sebagai `uniffi::Object` dengan konstruktor
  `new()`, `cancel()`, dan `is_cancelled()`; dua handle menunjuk flag atomic
  yang sama. `summarize_from_db_bounds_cancellable` mengembalikan
  `ReportError::Cancelled` (tidak pernah laporan setengah jadi) setelah paling
  banyak satu halaman terbuang.
- Satu panggilan `summarize_from_db_bounds*` sudah mengisi kedua tab. Bila
  filter Transaksi dan Per Produk sama, Kotlin hanya memanggil sekali; bila
  berbeda, tab kedua memakai token yang sama sehingga keduanya ikut berhenti
  saat filter berubah.

## 10. Perubahan Rust

1. Modul pembaca DB read-only di `report-engine` (fitur `sqlite`), atau crate
   `report-db` yang dipakai `report-engine`.
2. `summarize_from_db`:
   - Hitung bounds periode sekali dari `zone_id`.
   - Loop halaman: query pesanan, ambil item, proses langsung ke akumulator
     `BTreeMap` per hari / per produk, lalu buang halaman.
   - Filter produk tersembunyi saat item diproses (`product_id` tidak ada di
     katalog dianggap tampil).
   - Berhenti saat `has_more == false` atau batas maksimum halaman tercapai.
3. Batas baris transaksi yang dikembalikan (mis. 200 per tampilan) dengan
   penanda ada halaman berikutnya.
4. Guard: batas iterasi untuk mencegah loop tak berujung.
5. Error terstruktur: DB tidak ada, schema tidak didukung, DB terkunci, overflow.
6. Validasi panjang rentang (`MAX_RANGE_DAYS`) sebelum baris pertama dibaca,
   dan pengecekan `CancelToken` di setiap awal halaman.

## 11. Perubahan Kotlin

- `OrderRoute`: berhenti memanggil `OrderDao.all()` untuk laporan; teruskan
  path DB, periode, dan id produk tersembunyi.
- `ReportRepository`: berhenti memetakan `OrderWithItems -> ReportOrderInput`
  untuk alur laporan; cukup memanggil engine.
- `RustReportEngine`: implementasi `summarizeFromDb`.
- `ReportViewModel`: tetap memegang periode/tab, panggil di
  `Dispatchers.Default`.
- `ReportScreen`: perilaku tampilan tidak berubah, hanya sumber data.
- `OrderDao.all()` tetap ada untuk kebutuhan lain, tetapi tidak dipakai laporan.

## 12. Kasus tepi

- **Produk tersembunyi**: tab Per Produk melewati baris itu; tab Transaksi dan
  struk tetap menghitung. Item custom tanpa entri katalog tetap tampil.
- **Zona waktu**: bounds dihitung Rust dari `zone_id`; SQLite hanya menerima
  millis.
- **Timestamp sama**: cursor `(created_at, id)`.
- **Engine native tidak tersedia**: UI menampilkan alasan, bukan laporan kosong.
- **DB terkunci saat penulisan**: busy_timeout 5 detik, lalu error yang bisa
  di-retry.
- **Schema lebih baru dari aplikasi**: error "perbarui aplikasi".
- **Rentang terlalu panjang**: picker menolak > 366 hari; bila tetap sampai ke
  Rust, `RangeTooLong { days, max_days }` dan UI menyarankan memperkecil
  rentang, bukan menampilkan laporan kosong.
- **Filter berubah saat laporan masih dihitung**: token lama dibatalkan,
  pembacaan berhenti di batas halaman, hasilnya `Cancelled` dan tidak pernah
  ditampilkan; layar mempertahankan hasil terakhir sampai hasil baru siap.
- **Walk terlalu panjang**: `PageLimitReached { pages }` dengan pesan
  "Terlalu banyak pesanan, perkecil rentangnya" (bukan "data rusak").

## 13. Target performa dan memory

- Puncak memory Rust sebanding satu halaman + akumulator, bukan seluruh periode.
- Data warung setahun (puluhan ribu baris) diharapkan selesai di bawah 1 detik
  di host; angka final diukur, bukan dijanjikan.
- Tidak ada `Vec` yang memuat seluruh periode untuk tab Per Produk.
- Rincian pengukuran jutaan data ada di `docs/report-rust-db-test-plan.md`.

## 14. Paritas hasil

- Hasil `summarize_from_db` harus sama persis dengan cara lama
  (`all()` + `summarize_transactions`/`summarize_products`) untuk periode yang
  sama pada dataset uji.
- Paritas diuji sebelum API lama dihapus dari alur UI.

## 15. Tahapan dan estimasi

1. **(45 menit)** `rusqlite` bundled, pembuka read-only, cek `user_version`,
   busy_timeout.
2. **(45 menit)** Query keyset orders + items per halaman dan akumulator di
   `summarize_from_db`.
3. **(30 menit)** Kontrak FFI dan wiring Kotlin (path DB, periode, hidden).
4. **(30 menit)** Test Rust paritas + Robolectric.
5. **(15 menit)** `:app:assembleDebug`, lint, split ABI prod.
6. **(30 menit)** Hard test jutaan data sesuai dokumen test plan.

## 16. Risiko dan mitigasi

- **Schema berubah tanpa Rust tahu**: cek `user_version` + test paritas
  terhadap schema Room yang diekspor.
- **Akses paralel dengan penulisan Room**: read-only + WAL + busy_timeout.
- **Ukuran APK bertambah** karena SQLite bundled: ukur di build split ABI.
- **`rusqlite` di Android butuh NDK**: build lewat `cargo ndk` untuk tiga ABI.
- **Dua jalur sementara (lama dan baru)**: hapus API lama setelah paritas hijau.
- **Path DB salah / DB belum ada**: error terstruktur yang tampil di UI.

### 16.1 Pembagian peran DB (keputusan)

Pola **single writer, multiple readers** dipakai dan tetap mengikat:

- **Kotlin/Room adalah satu-satunya penulis dan migrator.** Semua upsert,
  delete, dan perubahan skema terjadi di Room.
- **Rust hanya membaca**, dibuka dengan
  `OpenFlags::SQLITE_OPEN_READ_ONLY | SQLITE_OPEN_NO_MUTEX`, tanpa pernah
  membuat atau memigrasikan file DB. Bila file tidak ada, hasilnya
  `DatabaseUnavailable`, bukan DB baru.
- Pembacaan dilakukan per halaman keyset (bounded memory), dengan
  `busy_timeout`, `cache_size` dibatasi, dan `PRAGMA user_version` dicek
  terhadap `MIN_SCHEMA..=MAX_SCHEMA`.
- Koneksi Rust tidak boleh menjalankan `VACUUM`, `PRAGMA` yang mengubah file,
  atau statement DDL/DML.
- **Jendela periode diputuskan Kotlin.** `reportPeriodBounds` tetap dihitung
  Rust (zona/DST/epoch day), tetapi hasil `PeriodBounds` dikirim balik ke
  `summarizeFromDbBounds` dan dipakai verbatim sebagai `?1`/`?2`. Rust tidak
  menurunkan ulang batas dari `ReportPeriod` pada jalur UI, sehingga "yang
  dipilih kasir" dan "yang dibaca SQL" tidak bisa berbeda.

Ini standar industri untuk SQLite di aplikasi mobile: satu penulis
menghindari lock ganda dan dua sumber skema, sementara pembaca read-only
dapat berjalan bersamaan berkat WAL. Aturan yang sama diringkas di
`AGENTS.md` §4.

## 17. Di luar cakupan

- Mengganti Room dengan database lain.
- Menghitung laporan di Kotlin atau SQL Kotlin.
- Perubahan tampilan UI Laporan selain integrasi data.
- Sinkronisasi server laporan.
