# Keputusan UX fitur Laporan

Status: **keputusan desain**, 2026-12-19. Dokumen ini mencatat arah UX untuk
fitur laporan pada MVP order/struk (`shopyoo`). Implementasi belum dibuat.

## 1. Ringkasan keputusan

- Menu **Laporan** adalah fitur operasional, bukan pengaturan.
- Pintu masuk utama berada di **Home**, bukan di Pengaturan.
- Penempatan yang dipilih: **ikon Laporan di header kanan atas Home**.
- Bottom navigation tidak ditambah tab keempat; tetap **Beranda, `+`, Pengaturan**.
- Di dalam layar Laporan, dua jenis laporan disajikan sebagai **tab**, bukan
  halaman menu perantara.
- Dua tab laporan: **Transaksi** dan **Per Produk**.
- Tab default: **Transaksi**.
- Filter periode disimpan terpisah per tab: pilihan di satu tab tidak
  mengubah tab lain.
- Perhitungan laporan dijalankan di Rust (`report-engine`) lewat UniFFI;
  Kotlin hanya membaca Room dan menampilkan UI.
- Bottom navigation disembunyikan di layar Laporan; tombol back kembali ke Home.

## 2. Penempatan menu Laporan

### Keputusan

Tombol Laporan diletakkan di **header kanan atas Home**.

Urutan preferensi bila nanti perlu diubah:

1. Ikon/tombol di header kanan atas Home.
2. Tombol teks 'Lihat laporan' di bawah kartu grafik 'Transaksi per hari'.
3. Link sekunder di Pengaturan.

Pengaturan bukan pintu masuk utama karena laporan sering dipakai untuk
operasional harian, sedangkan Pengaturan berisi konfigurasi toko, katalog,
metode pembayaran, logo, dan zona waktu.

### Alasan

- Home sudah berfungsi sebagai dashboard: total transaksi, total customer,
  grafik 7 hari, dan riwayat transaksi.
- Header kanan atas memberi akses satu tap tanpa menambah tinggi halaman.
- Tidak menggeser riwayat transaksi ke bawah seperti tombol tambahan di badan
  dashboard.
- Tidak menambah tab baru di bottom bar yang sudah berisi Beranda, `+`, dan
  Pengaturan.
- Lebih mudah ditemukan daripada menu yang tersembunyi di Pengaturan.

### Detail tampilan header

- Bungkus header Home dengan `Box(fillMaxWidth())`.
- Logo/avatar, sapaan, dan subtitle tetap berada di tengah.
- Tombol Laporan ditempatkan di `Alignment.TopEnd` dengan padding kanan
  sekitar `8-12.dp`.
- Gunakan `IconButton` dengan tap target minimal `48.dp`.
- Ikon yang disarankan: `Assessment` atau `BarChart`.
- Beri latar bulat tipis `surfaceElevated` bila ikon perlu lebih menonjol.
- `contentDescription = Laporan`.
- Test tag: `home-report`.
- Bila lebar layar cukup, boleh memakai tombol ikon + teks 'Laporan'; pada
  layar sempit cukup ikon dengan deskripsi aksesibilitas.
- Tombol membuka layar Laporan; tombol back mengembalikan pengguna ke Home.

## 3. Struktur layar Laporan

### Keputusan

Gunakan **tab di dalam layar Laporan**, bukan menu awal berisi dua pilihan,
dan setiap tab memegang **filter periodenya sendiri**.

Struktur yang disarankan:

```text
<- Laporan
[ Transaksi ] [ Per Produk ]
Filter periode: Hari ini | Minggu ini | Bulan ini | Rentang
Isi laporan sesuai tab
```

### Alasan tab

- Dua laporan berada pada level yang sejajar, bukan induk-submenu.
- Pengguna dapat berpindah laporan tanpa kembali ke halaman menu.
- Hanya ada dua jenis laporan, sehingga tab lebih cepat daripada menu
  perantara.
- Menu perantara baru dipertimbangkan bila jenis laporan bertambah banyak
  atau alurnya sangat berbeda.

### Detail tab

- Gunakan `PrimaryTabRow` atau `SecondaryTabRow` Material 3 di bawah judul
  'Laporan'.
- Label tab: **Transaksi** dan **Per Produk**.
- Tab default: **Transaksi**.
- Simpan pilihan tab terakhir dengan `rememberSaveable`.
- Test tag yang disarankan: `report-tab-transactions` dan
  `report-tab-products`.
- Bottom navigation disembunyikan di layar Laporan, mengikuti pola Form,
  Katalog, dan Metode Pembayaran.
- Tombol back kembali ke Home.

### Filter per tab

- Baris filter berada di bawah tab dan hanya memengaruhi tab yang sedang
  aktif.
- Setiap tab menyimpan periode dan rentang tanggalnya sendiri. Saat kembali
  ke tab, filter terakhirnya dipulihkan.
- Default kedua tab: **Hari ini**.
- Simpan state per tab dengan `rememberSaveable`, misalnya
  `transactionsPeriod`, `productsPeriod`, atau satu map
  `Map<ReportTab, ReportPeriodState>`.
- Chip periode yang aktif selalu terlihat, sehingga kasir tahu filter mana
  yang sedang dipakai walaupun tiap tab berbeda.
- Filter memakai ulang pola `HistoryFilter` yang sudah ada untuk Hari ini,
  Minggu ini, dan Bulan ini; pilihan tanggal tunggal diganti chip
  **Rentang** (lihat bagian 7).

### Alasan filter per tab

- Dua laporan punya irama pemakaian berbeda: transaksi biasanya dicek harian,
  sedangkan produk lebih sering dilihat mingguan atau bulanan.
- Mengubah periode di satu tab tidak diam-diam mengubah angka di tab lain.
- Membandingkan dua tab dengan periode berbeda menjadi keputusan sadar,
  bukan efek samping.

Konsekuensinya, bila kasir ingin kedua tab menampilkan periode yang sama,
periode diubah di masing-masing tab. Chip yang aktif harus tetap terbaca
agar perbedaan ini tidak terasa seperti filter yang 'hilang'.

## 4. Cakupan dua laporan

### Laporan Transaksi

- Menampilkan daftar transaksi/order yang tersimpan.
- Mengikuti filter periode milik tab Transaksi.
- Dapat memakai data `OrderWithItems` yang sudah ada.

### Laporan Per Produk

- Menampilkan agregasi penjualan per produk.
- Sumber data: snapshot item pada `order_items`, bukan hanya katalog saat
  ini, agar produk yang sudah diubah atau dihapus tetap dapat dilaporkan.
- Mengikuti filter periode milik tab Per Produk.

## 5. Catatan implementasi

- Tambahkan destinasi `OrderDestination.Report` di `OrderRoute`.
- Tombol `home-report` di `HomeOrdersScreen` memanggil callback untuk membuka
  destinasi laporan.
- Perhitungan laporan dilakukan di domain/repository, bukan di composable.
- Jangan menambahkan tab Laporan ke `OrderBottomBar`.
- Sembunyikan `OrderBottomBar` saat destinasi aktif adalah Report, sama
  seperti Form, Catalog, dan Payments.

## 6. Hal yang belum diputuskan

- Isi kolom dan format angka pada masing-masing laporan.
- Apakah laporan perlu tombol share/export.
- Apakah filter periode disimpan per sesi atau selalu kembali ke default.
- Apakah laporan produk menampilkan total qty, total omzet, atau keduanya
  (API Rust sudah mengembalikan keduanya).

## 7. Filter rentang tanggal

### Keputusan

`Pilih tanggal` diganti chip **Rentang**. Satu hari hanyalah rentang dengan
tanggal mulai sama dengan tanggal selesai, sehingga satu kontrol cukup.

Empat chip: `Hari ini`, `Minggu ini`, `Bulan ini`, `Rentang`.

### Dialog rentang

Tanggal mulai dan selesai dipilih di satu tempat, satu dialog:

```text
+- Pilih rentang tanggal --------------+
| 12 Des 2026  ->  18 Des 2026          |
| [ kalender bulan Desember 2026 ]      |
|                                       |
| [ Batal ]                 [ Pilih ]   |
+---------------------------------------+
```

- Tap chip `Rentang` membuka dialog; tap tanggal pertama, lalu tanggal
  terakhir. Keduanya tampil di header dialog.
- Tap ulang tanggal di kalender untuk mengganti pilihan; tap header untuk
  mengosongkan dan memilih dari awal.
- Tombol `Pilih` baru aktif setelah tanggal mulai dan selesai terisi.
- Setelah dikonfirmasi, label chip menjadi `12-18 Des` dan tap chip membuka
  dialog lagi dengan pilihan lama agar bisa diedit.
- Untuk satu hari, tap tanggal yang sama dua kali.
- Tanggal akhir inklusif: transaksi pada hari terakhir ikut dihitung.
- Format tanggal `dd MMM yyyy` dengan locale `id-ID`, zona waktu mengikuti
  `StoreSettings.timeZone`.

### State per tab

```kotlin
data class ReportPeriodState(
    val preset: ReportPreset = ReportPreset.Today,
    val start: LocalDate? = null,
    val end: LocalDate? = null,
)
```

- `Transaksi` dan `Per Produk` masing-masing menyimpan
  `ReportPeriodState` sendiri lewat `rememberSaveable` dengan `Saver`.
- Mengubah rentang di satu tab tidak menyentuh tab lain.
- Nilai rentang terakhir tetap disimpan walau kasir memilih preset lain,
  supaya chip `Rentang` bisa dibuka lagi tanpa memilih ulang.
- Default kedua tab tetap `Hari ini`.

### Penyaringan data

- `Today`, `Week`, dan `Month` memakai `HistoryFilter` yang sudah ada.
- `Rentang` menyaring `created_at` per hari dalam zona toko:
  `start.atStartOfDay(zone)..end.plusDays(1).atStartOfDay(zone)`.
- Kartu ringkasan dan daftar hanya menghitung isi rentang.
- Empty state menyesuaikan: `Tidak ada transaksi pada rentang itu` dan
  `Belum ada produk terjual pada rentang itu`.

### Aksesibilitas dan tag test

- `contentDescription` chip rentang:
  `Rentang 12 sampai 18 Desember 2026`.
- Tag dasar: `report-filter-Today`, `report-filter-Week`,
  `report-filter-Month`, `report-filter-Range`, `report-range-start`,
  `report-range-end`, `report-range-confirm`, `report-range-cancel`.
- Prefix tag per tab (`transactions`/`products`) agar unik, misalnya
  `report-transactions-filter-Range`.
## 8. Pemrosesan data laporan di Rust

### Keputusan

- Kotlin hanya menangani UI: memberi path database, periode, dan id produk
  tersembunyi ke Rust, memformat angka dan tanggal, lalu menggambar layar.
- Rust membuka file Room **read-only** dan membaca per halaman keyset; Kotlin
  tidak lagi mengoper daftar order ke laporan. Detail dan pagar keselamatan ada
  di `docs/report-rust-db-plan.md`.
- Penyaringan periode, pengelompokan, agregasi, dan pengurutan laporan
  dikerjakan modul Rust baru `report-engine`, diekspos ke Kotlin lewat
  UniFFI di `core-ffi`.
- Room tetap satu-satunya penulis dan migrator (ADR 0006); Rust hanya pembaca
  read-only dengan `busy_timeout` dan cek `PRAGMA user_version`.
- Sejalan dengan ADR 0002 (core Rust + UniFFI) dan ADR 0006 (database dan
  sinkronisasi di Kotlin).

### Batas tanggung jawab

| Tanggung jawab | Lokasi |
| --- | --- |
| Menulis order dan migrasi schema | `OrderRepository` / Room (Kotlin) |
| Baca order untuk laporan | `report-engine::summarize_from_db` (Rust, read-only) |
| Path database dan periode | `ReportRepository` (Kotlin) |
| Resolusi periode ke rentang UTC dan kunci hari di zona toko | `report-engine` (Rust, `reportPeriodBounds`) |
| Memutuskan jendela yang dipakai query | `ReportLoad` (Kotlin) mengirim `PeriodBounds` hasil `reportPeriodBounds` ke `summarizeFromDbBounds`; Rust memakainya verbatim sebagai `WHERE` |
| Filter periode, grup per hari, jumlah transaksi, omzet, rata-rata | `report-engine` (Rust) |
| Agregasi per produk, qty, urutan deterministik | `report-engine` (Rust) |
| Format `Rp`, label tanggal, warna, tata letak, navigasi | Kotlin UI |

### Modul dan file

```text
rust-core/
  report-engine/
    Cargo.toml
    src/lib.rs        # API publik: period_bounds, summarize_transactions, summarize_products
    src/period.rs     # ReportPeriod -> rentang UTC, kunci hari lokal
    src/model.rs      # record input/output
    src/aggregate.rs  # agregasi transaksi dan produk
    src/error.rs      # ReportError
    tests/period.rs
    tests/aggregate.rs
  core-ffi/
    src/report.rs     # facade UniFFI: ReportEngine + konversi error
```

```text
android/feature/order/
  data/ReportRepository.kt   # panggil ReportEngine di Dispatchers.Default
  ui/ReportScreen.kt         # tab, filter, daftar
```

### Kontrak FFI (UniFFI record dan enum)

```rust
pub enum ReportPreset { Today, Week, Month, Range }

pub struct ReportPeriod {
    pub preset: ReportPreset,
    pub start: Option<i64>,  // epoch day, hanya dipakai untuk Range
    pub end: Option<i64>,
    pub zone_id: String,     // mis. "Asia/Makassar"
}

pub struct ReportItemInput {
    pub product_id: String,
    pub name: String,
    pub badge_label: String,
    pub unit_price: i64,
    pub qty: u32,
}

pub struct ReportOrderInput {
    pub id: i64,
    pub created_at: i64,     // UTC epoch millis
    pub grand_total: i64,
    pub customer_name: String,
    pub payment_method: String,
    pub items: Vec<ReportItemInput>,
}

pub struct DailyTotal {
    pub date: String,       // ISO yyyy-MM-dd dalam zona toko
    pub order_count: u32,
    pub revenue: i64,
}

pub struct TransactionRow {
    pub id: i64,
    pub created_at: i64,    // UTC epoch millis
    pub date: String,       // ISO yyyy-MM-dd dalam zona toko
    pub customer_name: String,
    pub payment_method: String,
    pub grand_total: i64,
    pub item_count: u32,    // jumlah qty item
}

pub struct TransactionReport {
    pub order_count: u32,
    pub revenue: i64,
    pub average: i64,
    pub daily: Vec<DailyTotal>,
    pub rows: Vec<TransactionRow>,   // order dalam periode, terbaru dulu
}

pub struct ProductSales {
    pub key: String,
    pub name: String,
    pub badge_label: String,
    pub qty: u64,
    pub revenue: i64,
}

pub struct ProductReport {
    pub total_qty: u64,
    pub revenue: i64,
    pub unique_products: u32,
    pub rows: Vec<ProductSales>,
}
```

API yang diekspos `ReportEngine`:

```rust
fn period_bounds(period: ReportPeriod) -> Result<PeriodBounds, ReportError>;
fn summarize_transactions(
    period: ReportPeriod,
    orders: Vec<ReportOrderInput>,
) -> Result<TransactionReport, ReportError>;
fn summarize_products(
    period: ReportPeriod,
    orders: Vec<ReportOrderInput>,
) -> Result<ProductReport, ReportError>;
```

### Aturan perhitungan (semua di Rust)

- Periode dihitung dalam zona toko: `Hari ini` = awal hari sampai awal hari
  berikutnya; `Minggu ini` = Senin sampai Minggu pada minggu kalender;
  `Bulan ini` = bulan kalender; `Rentang` = awal tanggal mulai sampai awal
  hari setelah tanggal selesai, sehingga tanggal akhir inklusif.
- Order masuk periode berdasarkan `created_at`, bukan `updated_at`.
- Omzet transaksi = jumlah `grand_total` (sudah memperhitungkan diskon,
  ongkir, dan pajak), bukan jumlah harga item.
- Rata-rata = omzet / jumlah transaksi, pembulatan ke bawah, `0` bila kosong.
- Grup harian memakai kunci tanggal lokal ISO; UI yang memformat `dd MMM`.
- Daftar transaksi memakai `rows` (terbaru dulu, tie-break `id` menurun);
  `daily` hanya untuk header per tanggal.
- Produk dikelompokkan per `product_id`; bila kosong, fallback ke nama yang
  dinormalisasi. Nama dan badge yang ditampilkan adalah snapshot terbaru
  dalam periode ( `created_at` terbesar).
- Omzet produk = Sigma(`unit_price` x `qty`), qty = Sigma(`qty`). Diskon,
  pajak, dan ongkir tingkat order tidak dialokasikan.
- Pesanan mode tagih tanpa katalog (tanpa baris item) tidak muncul di
  laporan produk, tetapi tetap dihitung di laporan transaksi.
- Urutan produk: omzet menurun, lalu qty menurun, lalu nama menaik, supaya
  hasil deterministik. Chip urut di UI hanya memilih kunci yang sudah
  disediakan Rust bila diperlukan.
- Penjumlahan memakai `i64`/`u64`; tidak ada saturasi diam-diam.

### Alur data

```text
OrderRoute (Flow orders dari Room)
      |
      v
ReportRepository.toInputs(orders)        Kotlin: mapping saja
      |
      v  withContext(Dispatchers.Default)
ReportEngine.summarize_transactions(..)  Rust
      |
      v
ReportScreen (Compose)                   Kotlin: format Rp, label, warna
```

- Hitung ulang hanya saat `(orders, period)` berubah; simpan hasil di
  `StateFlow` atau `derivedStateOf`.
- Pemanggilan UniFFI sinkron, jadi jangan dijalankan di main thread.
- Untuk data besar: panggil `period_bounds` dari Rust, lalu
  `OrderDao.observeBetween(start, end)` (butuh index `created_at` dan
  migrasi Room). Logika tanggal tetap di Rust.

### Dependensi

- `report-engine`: `thiserror` (workspace), `chrono`, dan `chrono-tz` untuk
  kalender dan zona waktu, ditambahkan ke `[workspace.dependencies]` dengan
  versi pin. Alternatif `time` + `tzdb` bila ingin biner lebih kecil.
- `core-ffi`: bergantung pada `report-engine` lewat `path`, ditambah
  `uniffi` yang sudah ada.

### Pengemasan APK

- Saat ini `android/app/build.gradle.kts` mengecualikan `libcore_ffi.so`
  dari APK (`jniLibs.excludes += "**/libcore_ffi.so"`) karena MVP order
  tidak memakai engine Rust. Pengecualian itu harus dihapus, dan
  `libc++_shared.so` ikut dikemas per ABI (sudah dilakukan
  `tools/android-build/build-rust.ps1`).
- Naikkan `versionCode` sebelum build dibagikan (aturan AGENTS.md butir 18).
- Ukuran APK bertambah; catat ukuran baru setelah build pertama.

### Error

- Rust mengembalikan `Result<_, ReportError>` dengan pesan pendek siap
  tampil. Zona tidak dikenal, rentang kosong/terbalik, dan tanggal di luar
  jangkauan menjadi error, bukan panic.
- Kotlin menampilkan pesan di bawah baris filter, bukan crash layar.

### Test dan gate

- `report-engine/tests/period.rs`: batas tengah malam di zona toko, minggu
  mulai Senin, akhir bulan, tahun kabisat, rentang inklusif, rentang satu
  hari, dan `start > end`.
- `report-engine/tests/aggregate.rs`: omzet dari `grand_total`, rata-rata
  pembulatan, grup harian, qty/omzet produk, fallback nama, urutan
  deterministik, dan daftar kosong.
- `core-ffi/tests/kotlin_contract.rs`: record dan enum terekspos sesuai
  kontrak.
- Kotlin: test UI `feature:order` hanya untuk pemetaan tampilan (format Rp,
  empty state, chip aktif), bukan matematika laporan.
- Gate: `cargo fmt --all -- --check`,
  `cargo clippy --workspace --all-targets -- -D warnings`,
  `cargo test --workspace`, lalu
  `./gradlew :feature:order:testDebugUnitTest :app:lintDebug :app:assembleDebug`
  dan `tools/android-build/build-rust.ps1`.

### Alternatif yang ditolak

- ~~**Rust membuka SQLite langsung**~~: sekarang dipakai dengan pola single
  writer/multiple readers - Room satu-satunya penulis, Rust pembaca
  `SQLITE_OPEN_READ_ONLY` + WAL + `busy_timeout` (dibuktikan skenario S5 di
  `docs/report-rust-db-test-plan.md`). Alternatif lama (Kotlin memuat semua
  order) ditolak karena memory sebanding seluruh riwayat.
- **Perhitungan di Kotlin, Rust hanya memformat**: tidak memenuhi tujuan;
  logika laporan tetap berpindah ke Rust.
- ~~**Kotlin menghitung batas tanggal, Rust hanya menjumlah**~~: zona/DST tetap
  dihitung Rust lewat `reportPeriodBounds`. Yang pindah ke Kotlin hanyalah
  *keputusan memakai jendela mana*: `ReportLoad` mengirim `PeriodBounds` ke
  `summarizeFromDbBounds`, lalu `start_millis`/`end_millis` itu menjadi
  `WHERE` di SQL dan jendela akumulator. Ini menghapus kemungkinan Rust
  menurunkan ulang batas yang berbeda dari yang dipilih kasir, tanpa
  memindahkan matematika kalender ke Kotlin.
- **JNI manual alih-alih UniFFI**: bertentangan dengan ADR 0002.

### Risiko yang perlu diverifikasi

- Biaya salin data lewat UniFFI untuk ribuan order perlu diukur; bila
  signifikan, pakai query rentang di atas.
- `chrono-tz` menambah ukuran biner; ukur dampaknya ke APK.
- Bila kasir mengubah zona toko saat layar terbuka, `ReportPeriod` membawa
  `zone_id` pilihan, sehingga hasil konsisten dengan pengaturan yang
  ditampilkan.

### Belum diputuskan

- Alokasi diskon/pajak pro-rata ke omzet produk.
- Tombol share/export laporan periode.

## 9. Rencana pengerjaan maksimal 3 jam (siap pakai)

### Target akhir

APK debug yang bisa dipakai dengan:

- Tombol Laporan di header kanan atas Home.
- Layar Laporan dengan tab `Transaksi` dan `Per Produk`.
- Filter `Hari ini`, `Minggu ini`, `Bulan ini`, `Rentang` per tab, termasuk
  dialog rentang satu tempat.
- Semua agregasi dihitung `report-engine` (Rust) lewat UniFFI; Kotlin hanya
  membaca Room dan menampilkan.
- Empty state untuk tiap tab dan tombol back ke Home.
- Gate hijau: `cargo test -p report-engine`, `cargo clippy`, test
  `:feature:order`, `:app:lintDebug`, dan `:app:assembleDebug`.
- Dipasang dan dicoba di perangkat bila `adb devices` terisi. Bila tidak,
  APK tetap dihasilkan dan langkah manual dicatat sebagai belum
  diverifikasi.

### Ruang lingkup yang sengaja ditunda

Jangan dikerjakan dalam slot 3 jam: share/export laporan periode, bottom
sheet detail transaksi, persistensi filter antar restart aplikasi, alokasi
diskon/pajak ke produk, chip urut produk, dan perubahan dashboard Home lain
selain tombol Laporan.

### Jadwal 180 menit

| Menit | Kegiatan | Output / gate |
| --- | --- | --- |
| 0-10 | Baseline: `git status`, baca file terkait, cek `adb devices` | Ruang lingkup terkunci, baseline bersih |
| 10-55 | Buat crate `report-engine`: `model.rs`, `period.rs`, `aggregate.rs`, `error.rs` + unit test | `cargo test -p report-engine` hijau |
| 55-75 | Facade `core-ffi/src/report.rs`, daftarkan di `lib.rs`, generate binding | Binding Kotlin memuat tipe laporan |
| 75-95 | Kotlin: `ReportRepository`, query `OrderDao.observeBetween`, pemetaan entity ke record FFI | Kompilasi modul `feature:order` |
| 95-140 | `ReportScreen`: tab, baris filter per tab, dialog rentang, kartu ringkasan, daftar, empty state | Kedua tab tampil dan bisa dikompilasi |
| 140-155 | Wiring: `OrderDestination.Report`, tombol `home-report`, sembunyikan bottom bar/back | Alur Home -> Laporan -> back |
| 155-175 | Build dan perbaikan: `cargo fmt/clippy/test`, `:feature:order:testDebugUnitTest`, `:app:lintDebug`, `:app:assembleDebug` | Semua gate hijau |
| 175-180 | Pasang APK bila perangkat ada, smoke test, catat status di dokumen | Siap pakai atau daftar verifikasi tertunda |

### Checkpoint dan aturan potong

- **Menit 55**: bila `report-engine` belum hijau, buang grup harian dan
  rata-rata dari Rust; kembalikan `daily = []` dan `average = 0`.
- **Menit 95**: bila binding UniFFI macet, prioritaskan memperbaiki kontrak
  sebelum menyentuh UI; UI tidak boleh selesai dengan data dummy.
- **Menit 140**: bila kedua tab belum tampil, sederhanakan UI ke daftar datar
  tanpa kartu ringkasan; kedua tab tetap wajib ada.
- **Menit 155**: setelah ini tidak ada fitur baru. Hanya perbaikan gate.
- **Menit 175**: bila `assembleDebug` belum hijau, laporkan error yang tersisa
  alih-alih memotong gate diam-diam.

### Urutan fallback

1. Hapus kartu ringkasan dan chip urut produk; daftar dan filter tetap.
2. Hapus dialog rentang kustom; pakai dialog Material standar lebar penuh.
3. Hapus `observeBetween`; kirim semua order ke Rust dan biarkan Rust
   menyaring (lebih lambat, tetapi benar untuk data warung).
4. Bila perangkat tidak ada, berhenti di APK + smoke test manual yang
   didokumentasikan.

### Definition of done

- Kedua tab menampilkan data dari Rust dengan filter masing-masing.
- `Rentang` bisa memilih tanggal mulai dan selesai di satu dialog.
- Back kembali ke Home; bottom bar tidak muncul di layar Laporan.
- Gate di tabel hijau, atau setiap gate yang gagal/tertunda disebutkan
  dengan alasannya.
- Diff dilaporkan; commit/push hanya dilakukan bila diminta pada giliran
  itu.

## 10. Rancangan layar Laporan (lengkap)

Status: kumpulan rancangan dari diskusi 2026-12-19. Butir bertanda
**(usulan)** belum dikunci; butir lain sudah menjadi keputusan di bagian
1-9.

### 10.1 Kerangka layar

```text
+--------------------------------------+
| <-   Laporan                         |
+--------------------------------------+
| [ Transaksi ] [ Per Produk ]         |
| (Hari ini)(Minggu ini)(Bulan ini)(Rentang)
+--------------------------------------+
|  isi tab: ringkasan + daftar          |
+--------------------------------------+
```

- Top bar mengikuti pola `OrderHistoryScreen`: `IconButton` back 48 dp
  (`report-back`), judul `Laporan` 17 sp SemiBold, `statusBarsPadding`.
- Di bawah judul, `PrimaryTabRow`/`SecondaryTabRow`; detail di bagian 3.
- Baris filter di bawah tab, satu instance per tab (bagian 7).
- `OrderBottomBar` tidak ditampilkan; tombol back layar dan back sistem
  kembali ke Home.
- (usulan) Di tablet/landscape, konten dibatasi sekitar 600 dp dan
  di tengah supaya baris tidak terlalu panjang.

### 10.2 Tab Transaksi (diimplementasikan)

- Dua kartu ringkasan di atas daftar: jumlah transaksi dan total omzet
  periode aktif; rata-rata per transaksi ditulis di bawah kartu.
- Daftar diurutkan terbaru dulu.
- Untuk `Minggu ini`, `Bulan ini`, dan `Rentang`, kelompokkan per tanggal
  dengan header `19 Des 2026 - Rp 350.000`. Untuk `Hari ini` atau satu
  tanggal, tampilkan daftar datar.
- Anatomi baris: jam `HH:mm`, nama pelanggan (atau `Tanpa nama`),
  `n item`, total di kanan.
- Empty state dibedakan: `Belum ada pesanan tersimpan` vs
  `Tidak ada transaksi {periode}`.
- Kartu ringkasan ikut di-scroll di dalam `LazyColumn`, bukan menempel
  di atas.
- (usulan, fase lanjutan) Tap baris membuka bottom sheet detail:
  nama/nomor pelanggan, metode bayar, rincian item `2x 80.000` + total,
  subtotal, ongkir, diskon, pajak, total, dan tombol `Bagikan struk`
  memakai `OrderShareHelper`. Sheet ini ditunda dari slot 3 jam
  (bagian 9).

### 10.3 Tab Per Produk (diimplementasikan)

- Tiga kartu ringkasan: total item terjual (qty), total omzet, jumlah
  produk unik.
- (usulan, ditunda) Chip urut `Omzet` (default) atau `Qty`. Tanpa chip,
  urutan dari Rust: omzet menurun, qty menurun, nama menaik.
- Anatomi baris: badge inisial dari snapshot `badgeLabel`, nama produk,
  `12x`, omzet, dan bar tipis proporsi omzet terhadap produk teratas.
- Pengelompokan per `productId`; fallback ke nama untuk item lama. Nama
  yang tampil adalah snapshot terbaru dalam periode.
- Empty state: `Belum ada produk terjual {periode}`.
- API Rust (`ProductReport`) mengembalikan qty dan omzet sekaligus; UI
  boleh menampilkan keduanya.

### 10.4 State dan perhitungan

```kotlin
data class ReportPeriodState(
    val preset: ReportPreset = ReportPreset.Today,
    val start: LocalDate? = null,
    val end: LocalDate? = null,
)
```

- Tiap tab menyimpan `ReportPeriodState` sendiri via `rememberSaveable`.
- Preset `Hari ini`, `Minggu ini`, `Bulan ini` memakai `HistoryFilter`
  yang ada; `Rentang` dikirim ke Rust.
- Agregasi di Rust (`report-engine`), bukan di composable (bagian 8).

### 10.5 File yang disentuh

- `feature/order/ui/ReportScreen.kt` - layar stateless + callback.
- `feature/order/ui/TransactionDetailSheet.kt` - (usulan, fase lanjutan).
- `rust-core/report-engine/...` dan `core-ffi/src/report.rs` - bagian 8.
- `feature/order/data/ReportRepository.kt` - pemetaan dan pemanggilan
  FFI.
- `OrderRoute.kt` - destinasi `Report`, sembunyikan bottom bar, back ke
  Home.
- `HomeOrdersScreen.kt` - tombol header (`Box` + `Alignment.TopEnd`,
  tag `home-report`).
- `HistoryFilterRow.kt` - parameter `tagPrefix` (default
  `history-filter`) agar tag laporan tidak bertabrakan dengan riwayat.

### 10.6 Aksesibilitas, tema, dan tag test

- Ikon punya `contentDescription` (`Laporan`, `Kembali`, `Bagikan`).
- Tap target minimal 48 dp; nominal uang dibaca utuh oleh pembaca layar.
- Palet `DarkOrderColors`/`LightOrderColors`; accent hijau untuk
  indikator tab dan angka omzet utama.
- Tag test: `home-report`, `report-back`, `report-tab-transactions`,
  `report-tab-products`, `report-filter-<nama>`, `report-range-*`,
  `report-summary-omzet`, `report-row-<orderId>`, `report-product-<key>`.

### 10.7 Butir terbuka tambahan

Butir terbuka lama tetap di bagian 6; rancangan ini menambahkan:

- (usulan) Tombol share/export laporan periode sebagai teks.
- (usulan) Baris transaksi membuka sheet detail atau langsung form
  pesanan.

