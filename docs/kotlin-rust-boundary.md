# Batas Rust dan Kotlin: yang sudah tepat dan yang belum

Status: 2026-12-27. Dokumen kerja, bukan ADR. Temuan F-01…F-11 sudah ditambal;
uraian "Kode sekarang" di §3 dipertahankan sebagai catatan asal. Angka yang
belum diukur ditulis **belum diverifikasi**, bukan dikarang.

Verifikasi tiga pilar 2026-12-27 menambahkan property/differential test SQL
Room dan proptest Rust; property test Room menemukan nomor HP berisi tab/newline
yang belum dianggap anonym, lalu normalisasi `TRIM` di `OrderDao.kt` diperbaiki.
Bukti lengkap ada di `docs/report-rust-db-test-plan.md` §11.16.

Tujuan dokumen ini menjawab tiga pertanyaan sekaligus:

1. Bagian apa yang memang harus di Rust, dan bagian apa yang memang harus di Kotlin.
2. Dari yang sudah dikerjakan, mana yang sudah tepat.
3. Dari kode yang ada sekarang, mana yang masih kurang tepat dan apa dampaknya.

Dokumen terkait (jangan digabung, ini rujukannya):

| Topik | Dokumen |
| --- | --- |
| Kontrak DB read-only, query keyset, `MAX_SCHEMA` | `docs/report-rust-db-plan.md` |
| Rollup harian, zona waktu, delta import | `docs/report-rollup-daily-plan.md` |
| Angka simulasi skala dan batas perangkat | `docs/report-scale-simulation.md` |
| Import/export: format, FFI, SAF | `docs/laporan-import-export.md` |
| Paging Home/riwayat (jalur Kotlin) | `docs/home-paging-plan.md` |
| Celah integrasi FFI CCTV (bukan laporan) | `docs/kotlin-rust-gaps.md` |

## 1. Keputusan yang dipegang

**Untuk laporan, pembacaan data penuh ada di Rust.** Kotlin tidak pernah memegang
daftar order untuk keperluan laporan; Kotlin hanya mengirim parameter, menampilkan
hasil, dan menulis ke Room saat import.

Alasannya bukan "Rust lebih cepat" secara umum, tetapi tiga hal yang bisa dibuktikan:

- Halaman 500 baris dapat dibuang sebelum halaman berikutnya dibaca, sehingga
  memori tidak tumbuh mengikuti jumlah order (`docs/report-scale-simulation.md` §2.1:
  puncak heap 0,36 MB tetap sama dari 100 ribu ke 5 juta order).
- Agregasi berjalan di luar main thread tanpa membawa objek per order melewati FFI.
  Yang menyeberang hanya hasil akhir yang kecil.
- Batas keras (`MAX_RANGE_DAYS`, `MAX_PAGES`, `PAGE_SIZE`, `TRANSACTION_ROW_LIMIT`,
  `PRODUCT_GROUP_LIMIT`, cek `user_version`) ditegakkan di satu tempat, dekat
  query, bukan tersebar di UI.

**Tapi "full di Rust" ada batasnya.** Yang tetap milik Kotlin:

| Tanggung jawab | Pemilik | Alasan |
| --- | --- | --- |
| Menulis dan memigrasikan DB | Kotlin/Room | Satu penulis. Rust hanya `SQLITE_OPEN_READ_ONLY` |
| Memilih periode (preset/pilih tanggal) | Kotlin (UI) | Keputusan pengguna, bukan perhitungan data |
| Menghitung batas millis dari periode | Rust (`periodBounds`) | Zona, DST, dan epoch day harus satu implementasi |
| Memasang batas itu ke `WHERE` | Rust | Kotlin mengirim `PeriodBounds` verbatim, tidak menurunkan ulang |
| Menavigasi, state layar, format tampilan | Kotlin | Compose/UI |
| SAF, cache file, transaksi tulis hasil import | Kotlin | Hanya Kotlin yang boleh menulis DB |
| Parse file import, validasi, deteksi konflik, susun batch | Rust | Logika bisnis dan parsing berat |
| Export streaming + checksum + footer | Rust | Logika format dan pembacaan DB |
| Statistik Home/riwayat (daftar order) | Kotlin (SQL agregat) | Bukan laporan; lihat `docs/home-paging-plan.md` |

## 2. Yang sudah tepat

Semua butir di bawah ini diverifikasi langsung di kode, bukan dari catatan lama.

### 2.1 Rust: query dan memori

| Yang dilakukan | Bukti | Kenapa tepat |
| --- | --- | --- |
| `SELECT` kolom eksplisit, bukan `SELECT *` | `rust-core/report-engine/src/db.rs:52`, `:61` | Halaman tetap kecil; kolom yang tidak dipakai laporan tidak pernah dibaca |
| Keyset paging, bukan `OFFSET` | `db.rs:69-77` (`ORDERS_PAGE_SQL`) | Biaya per halaman konstan; `OFFSET` akan makin lambat makin dalam |
| Item diambil per halaman, bukan per order | `db.rs:356` (`order_id IN (...)`) | Satu query per halaman, bukan N query |
| Halaman dibuang setelah dilipat ke akumulator | `db.rs:203-232` (`read_report`) | Puncak heap datar; ini inti bukti skala |
| Akumulator berplafon | `db.rs:39`, `:42`, `:25` | Daftar transaksi dibatasi 200 baris, grup produk 5.000, halaman 500 |
| Batas keras jumlah halaman | `db.rs:27` (`MAX_PAGES = 200_000`) | Kursor rusak tidak bisa berputar selamanya |
| Cap rentang 366 hari sebelum baris pertama | `db.rs:262-275` (`check_range`) | Rentang tidak wajar ditolak murah, bukan setelah scan |
| Buka read-only tanpa pernah membuat/migrasi file | `db.rs:167-194` | Memenuhi aturan "Room satu-satunya penulis" |
| `busy_timeout` 5 dtk + `cache_size` dibatasi | `db.rs:176-182` | Tidak menggantung saat Room menulis; cache SQLite tidak menutupi memori sendiri |
| Cek `user_version` 8..=17 | `db.rs:21-23`, `:183-192` | Skema tak dikenal gagal jelas, bukan membaca kolom yang salah |
| Pembatalan dicek di antara halaman | `db.rs:227-229` | Pindah filter tidak meninggalkan pass lama berjalan |

### 2.2 Rust: import/export

| Yang dilakukan | Bukti | Kenapa tepat |
| --- | --- | --- |
| Export streaming per halaman | `rust-core/report-engine/src/transfer/export.rs:440-465`, `:769-799` | File besar tidak pernah ditahan di memori |
| Export memilih kolom lengkap (15 kolom) | `export.rs:498-500` | **Sengaja**: file backup harus bisa dipulihkan utuh. Jangan "dioptimalkan" jadi 5 kolom |
| Import sebagai sesi bertahap, bukan satu panggilan raksasa | `rust-core/core-ffi/src/transfer.rs:602`, `:632`, `:637` | Preview → `next_batch` → tulis Room → `acknowledge`; crash di tengah meninggalkan prefix konsisten |
| Format dideteksi dari isi, bukan ekstensi | `docs/laporan-import-export.md` §8.3 | `.jsonl` hasil rename tetap terbaca |

### 2.3 Kotlin: yang memang tipis

| Yang dilakukan | Bukti | Kenapa tepat |
| --- | --- | --- |
| Batas periode diputuskan sekali lalu dikirim verbatim | `android/feature/order/src/main/kotlin/id/warung/monitor/feature/order/ui/ReportLoad.kt:95-111` | Komentar kodenya eksplisit: Rust tidak menurunkan ulang `WHERE` |
| Dua tab berbagi satu pass bila periodenya sama | `ReportLoad.kt:112-131` | Tidak membaca DB dua kali untuk rentang identik |
| Hasil lama tetap tampil saat refresh | `OrderRoute.kt:171-174` | Menghindari kedip "Memuat" yang dulu merusak tampilan filter |
| Pembatalan per pembacaan (token baru tiap pass) | `ReportLoad.kt:99-101`, `RustReportEngine.kt:59-74`, `EngineErrorMapping.kt` | Rancangannya benar: token yang sudah dibatalkan tidak meracuni pembacaan berikutnya. Sejak F-09/F-10, decorator meneruskan `newCancelHandle`/`summarizeFromDbBoundsCancellable` dan `ReportCancelled` lolos apa adanya; dijaga `RustEngineErrorMappingTest` |

## 3. Kode yang belum tepat

Urut dari dampak terbesar. Semua butir adalah temuan nyata di kode hari ini.

Cara membaca tiap butir:

- **Kode sekarang** - potongan apa adanya, dengan path dan baris.
- **Seharusnya** - bentuk kode yang benar, sedekat mungkin dengan gaya yang sudah
  dipakai repo (tanpa pustaka baru).
- **Cara membuktikan perbaikan** - test yang gagal sebelum dan lulus sesudah.
  Tanpa ini, perbaikan tidak bisa diverifikasi dan mudah muncul lagi.

**Status penambalan (2026-12-27): semua F-01…F-11 selesai.** Uraian di bawah
adalah catatan temuan awal, bukan daftar pekerjaan yang masih terbuka.

| Butir | Status | Bukti utama |
| --- | --- | --- |
| F-09 | Selesai | `EngineErrorMapping.kt` meneruskan `newCancelHandle` dan `summarizeFromDbBoundsCancellable`; `RustEngineErrorMappingTest` |
| F-10 | Selesai | `reportGuard` meloloskan `ReportCancelled`; `RustEngineErrorMappingTest` |
| F-11 | Selesai | `TransferCancelHandle`/`TransferCancelled` + tombol Batal; `ExportDataSheetTest`, `RustEngineErrorMappingTest` |
| F-01 | Selesai | `ReportEngine`/`TransferEngine` jadi singleton Hilt di `AppModule.kt`; `MainActivity.kt` menerima repository lewat injeksi |
| F-02 | Selesai | `previewExport` suspend + `withContext(dispatcher)`; `ReportTransferRepositoryTest` memakai `RecordingDispatcher` |
| F-03 | Selesai | `export_data(options, out, cancel)` + cancel token FFI + tombol Batal; test Rust `transfer` dan UI `ExportDataSheetTest` |
| F-04 | Selesai | `check_range` dipakai bersama preview/export; test 400 hari di `rust-core/report-engine/tests/transfer.rs` |
| F-05, F-06 | Selesai | API laporan in-memory dan `summarizeFromDb` sudah dihapus dari Kotlin; test `feature:order` hijau |
| F-07 | Selesai | `observeRevision` 1 baris, `observeTotals`/`observeChart` SQL, `pageFirst`/`pageAfter` keyset, `HistoryFilter.window`, `OrderPager`; `observeAll` sudah dihapus |
| F-08 | Selesai | `MonitorDatabase.create` memakai `WRITE_AHEAD_LOGGING`; `MonitorDatabaseJournalTest` memeriksa `PRAGMA journal_mode = wal` |

### F-09 (P0) Pembatalan laporan mati di lapisan decorator

Ini temuan paling serius, dan paling cocok dengan gejala "laporan terasa dihitung
berulang" yang dilaporkan.

**Kode sekarang.** `ReportEngine` punya dua anggota terkait pembatalan, keduanya
punya default no-op di interface (`Report.kt:192-215`):

```kotlin
// Report.kt:198
fun newCancelHandle(): ReportCancelHandle = object : ReportCancelHandle {
    override fun cancel() = Unit          // no-op
}
// Report.kt:210
fun summarizeFromDbBoundsCancellable(...): ReportResult =
    summarizeFromDbBounds(dbPath, bounds, hiddenProductIds)   // tanpa cek cancel
```

`RustReportEngine` meng-override keduanya dengan benar (`RustReportEngine.kt:90-105`,
token FFI sungguhan). Tetapi yang dipasang di produksi bukan `RustReportEngine`
langsung, melainkan decorator-nya (`MainActivity.kt:146-148`):

```kotlin
ReportRepository(engine = ErrorMappingReportEngine(RustReportEngine()))
```

`ErrorMappingReportEngine` (`EngineErrorMapping.kt:35-67`) hanya meng-override lima
fungsi: `periodBounds`, `summarizeTransactions`, `summarizeProducts`,
`summarizeFromDb`, `summarizeFromDbBounds`. **`newCancelHandle` dan
`summarizeFromDbBoundsCancellable` tidak di-override** - `rg -c newCancelHandle
EngineErrorMapping.kt` menghasilkan 0.

Akibatnya berantai:

1. `ReportRepository.newCancelHandle()` (`ReportRepository.kt:106`) mengembalikan
   handle no-op dari interface, bukan token Rust.
2. `ReportLoad.kt:101` melihat handle **tidak null**, jadi selalu memilih cabang
   "cancellable".
3. Cabang itu masuk ke default interface, yang memanggil `summarizeFromDbBounds` -
   jalur Rust **non-cancellable**.
4. Jadi FFI `summarizeFromDbBoundsCancellable` dengan token pembatalan **tidak
   pernah dipanggil di produksi**. `ReportCancelHandleHolder`
   (`ReportLoad.kt:18-32`), `reportCancel.replace/cancelCurrent`
   (`OrderRoute.kt:160`, `:166`, `:189`), dan `ReportLoadState.Cancelled`
   (`ReportLoad.kt:58`, `:136`) semuanya kode mati saat rilis.

Dampaknya bisa dihitung. `LaunchedEffect` memang membatalkan coroutine lama saat
filter berubah, tetapi pembatalan coroutine **tidak menghentikan panggilan JNI yang
sedang berjalan**: `withContext` baru memeriksa pembatalan setelah blok selesai.
Jadi pass lama tetap memindai seluruh rentang. Di 5 juta order itu 22,61 dtk
(`docs/report-scale-simulation.md` §2.1) per tap filter, berjalan bersamaan dengan
pass baru - dua scan penuh yang memperebutkan CPU dan I/O, lalu hasil pass lama
dibuang tanpa pernah terlihat.

**Seharusnya.** Decorator hanya memetakan error, jadi ia wajib meneruskan kedua
anggota itu:

```kotlin
// EngineErrorMapping.kt, di dalam ErrorMappingReportEngine
override fun newCancelHandle(): ReportCancelHandle = reportGuard {
    delegate.newCancelHandle()
}

override fun summarizeFromDbBoundsCancellable(
    dbPath: String,
    bounds: PeriodBounds,
    hiddenProductIds: Set<String>,
    cancel: ReportCancelHandle,
): ReportResult = reportGuard {
    delegate.summarizeFromDbBoundsCancellable(dbPath, bounds, hiddenProductIds, cancel)
}
```

**Cara membuktikan perbaikan.** Dua test unit:

1. Engine palsu yang mencatat pemanggilan `newCancelHandle`, dibungkus
   `ErrorMappingReportEngine`, lalu `cancel()` pada handle hasilnya harus
   menyalakan flag di engine palsu (sebelum perbaikan: tidak terjadi apa-apa).
2. `summarizeFromDbBoundsCancellable` pada decorator harus sampai ke delegate
   (dicatat sebagai `cancellable`), bukan jatuh ke `summarizeFromDbBounds`.

### F-10 (P0) Tipe error pembatalan dirusak decorator

Masih di berkas yang sama, dan tetap akan menggigit setelah F-09 diperbaiki.

**Kode sekarang.** `ReportCancelled` adalah `Exception`, bukan turunan
`ReportFailure` (`Report.kt:129-143`):

```kotlin
class ReportFailure(message: String, cause: Throwable? = null) : Exception(message, cause)
class ReportCancelled(message: String = "Perhitungan laporan dibatalkan") : Exception(message)
```

`reportGuard` (`EngineErrorMapping.kt:101-113`) hanya meloloskan `ReportFailure`
apa adanya, lalu menangkap **semua** `Exception` lain:

```kotlin
} catch (already: ReportFailure) {
    throw already
} catch (error: Exception) {
    throw ReportFailure(error.toUserMessage("Laporan gagal dihitung"), error)  // ReportCancelled ikut
}
```

Jadi `ReportCancelled` dari `RustReportEngine.reportCall`
(`RustReportEngine.kt:121-122`) diubah menjadi `ReportFailure`. Di hilir,
`ReportLoad.kt:136-139` tidak lagi mencocokkan `catch (cancelled: ReportCancelled)`,
sehingga jatuh ke `ReportLoadState.Failed("Laporan gagal dihitung")`.

Dampak: begitu F-09 diperbaiki, setiap tap filter akan menampilkan banner gagal
alih-alih diam menunggu hasil baru - regresi yang lebih buruk daripada bug aslinya,
dan sulit dilacak karena penyebabnya decorator, bukan engine.

**Seharusnya.** Satu cabang tambahan sebelum cabang `Exception`:

```kotlin
} catch (already: ReportFailure) {
    throw already
} catch (cancelled: ReportCancelled) {
    throw cancelled          // pembatalan bukan kegagalan
} catch (error: Exception) {
```

**Cara membuktikan perbaikan.** Engine palsu yang melempar `ReportCancelled`,
dibungkus decorator, lalu `assertFailsWith<ReportCancelled>`. Sebelum perbaikan,
test ini gagal karena yang keluar `ReportFailure`.

### F-11 (P2) Kontrak `Cancelled` di transfer sudah ada tapi belum dipakai

**Kode sekarang.** `TransferEngine` (`Transfer.kt:290-301`) belum punya parameter
cancel sama sekali, jadi ini bukan bug yang hilang di decorator melainkan fitur
yang belum ada (tercatat sebagai F-03). Yang perlu dicatat: `TransferError::Cancelled`
sudah didefinisikan (`rust-core/report-engine/src/transfer/error.rs:81`), dipetakan
ke `core-ffi` (`core-ffi/src/transfer.rs:973`), dan punya pesan pengguna
("Proses dibatalkan"), tetapi **tidak pernah dibangkitkan** di `report-engine/src`
- `rg TransferError::Cancelled` hanya menemukan definisi dan pemetaan, bukan
pemakaian.

**Seharusnya.** Saat F-03 dikerjakan, tambahkan parameter cancel ke
`export_data` dan `TransferEngine.export`, bangkitkan `Cancelled` di loop halaman,
lalu teruskan lewat `ErrorMappingTransferEngine` sekalian - jangan ulangi F-09.

Perhatikan satu celah yang harus ditutup bersamaan: di Kotlin belum ada padanan
`ReportCancelled`. `FfiTransferError.Cancelled` sekarang dipetakan menjadi
`TransferFailure` biasa (`RustTransferEngine.kt:102`, `:136`), jadi kalau F-03
hanya menambah token tanpa menambah tipe, export yang dibatalkan akan tampil
sebagai banner "Proses dibatalkan" - kegagalan yang sebenarnya bukan kegagalan.

**Cara membuktikan perbaikan.** Sama dengan F-03: token yang dibatalkan harus
menghasilkan `TransferError::Cancelled` dalam ≤ 1 halaman, dan di Kotlin
`TransferCancelled` (tipe baru) tidak boleh berubah menjadi `TransferFailure` -
padanan F-10 untuk jalur export.

### F-01 (P1) Objek repository dibuat ulang di dalam `setContent`

**Kode sekarang.** `MainActivity.kt:142-153`:

```kotlin
OrderRoute(
    repository = orderRepository,
    ...
    reportRepository = ReportRepository(               // dibuat di body composable
        engine = ErrorMappingReportEngine(RustReportEngine()),
    ),
    transferRepository = ReportTransferRepository(     // juga
        engine = ErrorMappingTransferEngine(RustTransferEngine()),
        writer = TransferWriter(database),
    ),
```

Body `setContent` adalah lambda composable tanpa `remember`, jadi baris ini
dieksekusi setiap kali body itu direkomposisi. Pemicu nyata hari ini tombol tema
(`MainActivity.kt:136-139`, `:156`); rekomposisi anak tidak menyentuh body ini,
jadi frekuensinya rendah — tetapi setiap kejadian menghasilkan objek baru.

Konsumen memakai identitas objek sebagai kunci: `OrderRoute.kt:146`
(`LaunchedEffect(reportRepository, ...)`) dan `OrderRoute.kt:90`
(`remember(repository) { repository?.observeAll() }`).

Dampak: setiap instance baru = kunci berubah = `LaunchedEffect` berjalan ulang =
**satu pass laporan penuh dari awal**, plus langganan `observeAll` dibuang dan
dipasang lagi. Biayanya 4,46 dtk untuk 1 juta order
(`docs/report-scale-simulation.md` §2.1).

**Seharusnya.** Objek dibuat sekali di luar lambda:

```kotlin
// sebelum setContent
private val reportRepository by lazy {
    ReportRepository(engine = ErrorMappingReportEngine(RustReportEngine()))
}
private val transferRepository by lazy {
    ReportTransferRepository(
        engine = ErrorMappingTransferEngine(RustTransferEngine()),
        writer = TransferWriter(database),
    )
}
// di dalam setContent cukup lewatkan objek yang sudah ada
```

`MainActivity` sudah memakai `@Inject lateinit var`, jadi menyediakan keduanya
lewat Hilt sama sahnya dan lebih konsisten dengan repo. Yang penting objeknya
stabil antar-rekomposisi.

**Cara membuktikan perbaikan.** Test Compose: ganti tema, lalu pastikan
`periodBounds`/`newCancelHandle` tidak dipanggil ulang akibat rekomposisi.
Catatan urutan: perbaiki F-09 dulu, karena selama decorator memutus pembatalan,
test ini bisa lulus secara palsu.

### F-02 (P1) `previewExport` jalan di main thread

**Kode sekarang.** `ReportTransferRepository.kt:50-54`:

```kotlin
fun previewExport(request: TransferExportRequest): TransferExportPreview? =
    engine?.previewExport(request)          // bukan suspend, tanpa dispatcher

suspend fun export(request: TransferExportRequest, outFd: Long): TransferExportResult? =
    withContext(dispatcher) { engine?.export(request, outFd) }   // <- yang benar
```

Pemanggilnya callback UI (`OrderRoute.kt:243-250`), dipicu `onOpenExport`
(`OrderRoute.kt:461`), `onExportFormatChange` (`:480`), `onExportScopeChange`
(`:484`). Yang dijalankan di jalur itu bukan query ringan: `preview_export`
melakukan `COUNT(*)` dan `COUNT(DISTINCT product_id)` atas seluruh rentang
(`rust-core/report-engine/src/transfer/export.rs:73-93`).

Dampak: satu kali buka sheet atau satu kali ganti format = dua agregasi penuh
**di UI thread**. Pada DB besar ini jank sampai ANR, dan tidak bisa dibatalkan
karena tidak ada titik suspensi.

**Seharusnya.** Samakan bentuknya dengan `export`:

```kotlin
suspend fun previewExport(request: TransferExportRequest): TransferExportPreview? =
    withContext(dispatcher) { engine?.previewExport(request) }
```

Dan di pemanggil (`OrderRoute.kt:243-250`) bungkus dengan `scope.launch`, karena
`refreshExportPreview` sudah bisa memakai `scope` yang ada (`OrderRoute.kt:108`).
State teks "Menghitung isi berkas..." sudah tersedia di
`ReportTransferSheet.kt:265`, jadi tidak perlu komponen baru.

**Cara membuktikan perbaikan.** Test dengan `StandardTestDispatcher`:
`previewExport` harus menangguhkan (belum ada hasil sebelum dispatcher dimajukan),
dan `Dispatchers.Main` tidak boleh dipakai. Sebelum perbaikan, fungsi mengembalikan
hasil seketika tanpa suspensi sehingga test gagal.

### F-03 (P1) Export tidak bisa dibatalkan

**Kode sekarang.**

```rust
// rust-core/core-ffi/src/transfer.rs:558
pub fn export_data(options: TransferExportOptions, out_fd: i64)
    -> Result<TransferExportSummary, TransferError>   // tidak ada cancel token
```

```kotlin
// ReportTransferSheet.kt:303-314
TextButton(onClick = onDismiss, enabled = state !is ExportSheetState.Saving)
Button(onClick = onPickLocation, enabled = state !is ExportSheetState.Saving)
```

Loop export (`export.rs:421`, `:742`) hanya berhenti karena `MAX_PAGES`.

Dampak: export 1 juta order butuh waktu seorder dengan laporan (±4,5 dtk host,
lebih lama di perangkat dan saat menulis file); bila pengguna salah pilih
rentang, satu-satunya jalan keluar adalah membunuh aplikasi.

**Seharusnya.** pakai pola yang sudah terbukti di laporan, bukan pola baru:

```rust
pub fn export_data(
    options: TransferExportOptions,
    out_fd: i64,
    cancel: Arc<CancelToken>,     // sama seperti summarize_from_db_bounds_cancellable
) -> Result<TransferExportSummary, TransferError>
```

Di kedua loop, tambahkan cek yang sama dengan `db.rs:227-229`:

```rust
if cancel.is_cancelled() {
    return Err(TransferError::Cancelled);   // sudah ada di error.rs:81
}
```

Di Kotlin, tambahkan parameter `cancel` ke `TransferEngine.export`, teruskan lewat
`ErrorMappingTransferEngine` (jangan ulangi F-09), lalu ganti tombol "Tutup"
menjadi "Batal" yang aktif saat `Saving` dan memanggil `cancel()`.

**Cara membuktikan perbaikan.** Test Rust: export dengan token yang sudah
dibatalkan harus mengembalikan `TransferError::Cancelled` dalam ≤1 halaman, bukan
menulis file penuh. Test UI: tombol Batal aktif saat `Saving`.

### F-04 (P2) Export tidak punya cap rentang

**Kode sekarang.** `check_range` sudah ada (`db.rs:262`) dan dipanggil dari
`read_report` (`db.rs:210`), tetapi `rg check_range` tidak menemukan pemanggil
lain. Export memakai `period_bounds` langsung, tanpa cek panjang:

```rust
// export.rs:35-37 (export_data)
let bounds = period_bounds(&options.period)?;
if !options.jsonl {
    return write_csv(out, &connection, &bounds, zone, &options.hidden_product_ids);
}
// export.rs:73-76 (preview_export) - sama, tanpa check_range
```

UI juga hanya menerapkan `rangeTooLong` pada pemilih tanggal tab laporan
(`ReportScreen.kt:516-517` dengan `Report.kt:20`), bukan pada rentang export.

Dampak: jalur laporan menolak rentang >366 hari, jalur export menerimanya.
Batas atas export jadi `MAX_PAGES` saja (200.000 halaman × 500 = 100 juta order),
yaitu puluhan menit dan file sangat besar di HP pengguna.

**Seharusnya.** Satu aturan, dipakai dua jalur — jadikan `check_range` publik di
`report-engine` lalu panggil di awal kedua fungsi:

```rust
// export_data dan preview_export, setelah period_bounds
let bounds = period_bounds(&options.period)?;
check_range(&bounds)?;      // RangeTooLong, sebelum satu baris pun dibaca
```

Jangan menyalin angka 366 ke `transfer/`; kalau disalin, dua aturan bisa
menyimpang lagi.

**Cara membuktikan perbaikan.** Test: `export_data`/`preview_export` dengan
rentang 400 hari harus mengembalikan error `RangeTooLong` **tanpa** membuat file.
Sebelum perbaikan, file terbentuk.

### F-05 (P3) API laporan in-memory masih ada padahal tidak dipakai

**Kode sekarang.** `ReportRepository.kt:35-71`:

```kotlin
fun toInputs(orders: List<OrderWithItems>, hidden: Set<String> = emptySet())
    : List<ReportOrderInput> = orders.map { ... }   // memetakan SELURUH daftar order

suspend fun transactions(orders: List<OrderWithItems>, period: ReportPeriod) =
    withContext(dispatcher) { engine?.summarizeTransactions(period, toInputs(orders)) }

suspend fun products(orders: List<OrderWithItems>, period: ReportPeriod, hidden: Set<String>) =
    withContext(dispatcher) { engine?.summarizeProducts(period, toInputs(orders, hidden)) }
```

Pencarian di `android/app/src/main` dan `android/feature/*/src/main` tidak
menemukan pemanggil untuk ketiganya. Yang tersisa hanya deklarasi
(`Report.kt:165-166`) dan override di test double (`ReportLoadTest.kt:65-73`).

Dampak: jalur ini **memetakan `List<OrderWithItems>` menjadi input laporan**, yang
persis dilarang aturan "Kotlin tidak pernah memegang daftar order untuk laporan".
Kode mati yang masih bisa dipakai orang berikutnya, dan membuat test double
terlihat seolah jalur itu resmi.

**Seharusnya.** Hapus `toInputs`/`transactions`/`products`, lalu hapus dua
deklarasi di `Report.kt:165-166` dan override-nya di `ReportLoadTest.kt:65-73`.
Ini murni penghapusan: tidak ada perilaku produksi yang hilang karena tidak ada
pemanggil.

**Cara membuktikan perbaikan.** `:app:compileDebugKotlin` dan
`:feature:order:testDebugUnitTest` tetap hijau setelah penghapusan. Kalau ada
pemanggil tersembunyi, kompilasi gagal — dan itu justru bukti jalur itu dipakai.

### F-06 (P3) `summarizeFromDb` (non-bounds) redundan

**Kode sekarang.** Dua pintu masuk ke pembacaan DB:

```kotlin
// Report.kt:174 - menurunkan ulang WHERE dari ReportPeriod di dalam Rust
fun summarizeFromDb(dbPath: String, period: ReportPeriod, hidden: Set<String>): ReportResult

// Report.kt:186 - menerima jendela yang sudah diputuskan Kotlin
fun summarizeFromDbBounds(dbPath: String, bounds: PeriodBounds, hidden: Set<String>): ReportResult
```

`ReportRepository.kt:79-85` dan `:93-99` meneruskan keduanya. Jalur UI hanya
memakai versi bounds (`ReportLoad.kt:103`, `:119`); versi non-bounds tidak punya
pemanggil di main.

Dampak: dua pintu masuk dengan kontrak berbeda. Pintu non-bounds membiarkan Rust
menurunkan ulang `WHERE` dari `ReportPeriod`, yang justru ingin dihindari
(`docs/report-rust-db-plan.md` §16.1: "jendela periode diputuskan Kotlin").

**Seharusnya.** Sisakan satu pintu (bounds, plus varian cancellable) dan hapus
`summarizeFromDb` beserta penerusnya di repository. Setelah F-09/F-10, pintu
cancellable adalah satu-satunya yang dipakai produksi.

**Cara membuktikan perbaikan.** Kompilasi hijau setelah penghapusan; test
`ReportLoadTest` tetap lulus karena hanya memakai jalur bounds.

### F-07 (P1) Pemicu reload rapuh, dan `observeAll` tanpa `LIMIT` jadi jalan buntu

**Kode sekarang.**

```kotlin
// OrderRoute.kt:90-91
val ordersFlow = remember(repository) { repository?.observeAll() ?: fallbackOrders }
val orders by ordersFlow.collectAsState(initial = emptyList())

// OrderRoute.kt:145 - satu-satunya pemicu reload laporan dari data order
val ordersRevision = orders.size to orders.firstOrNull()?.order?.updatedAt
```

```kotlin
// core/database/.../OrderDao.kt:21-23
@Transaction
@Query("SELECT * FROM orders ORDER BY updated_at DESC")
fun observeAll(): Flow<List<OrderWithItems>>
```

Tidak ada `LIMIT`, tidak ada `WHERE`, dan `@Transaction` dengan `@Relation`
membaca `order_items` untuk **setiap** baris. `orders` di state Compose adalah
seluruh tabel beserta itemnya.

**Kenapa ini rapuh (dua masalah berbeda).**

1. **Pemicu salah ukur.** `ordersRevision` hanya berubah bila jumlah order
   berubah atau `updated_at` baris teratas berubah. `updated_at` di-set `now`
   saat simpan (`OrderMapper.kt:40`) sehingga kasus umum terdeteksi, tetapi
   sifatnya kebetulan: edit yang tidak mengubah `updated_at` teratas (mis.
   import yang menjaga `updated_at` asli, `TransferWriter.kt:102`) tidak
   memicu reload, dan laporan tetap menampilkan angka lama tanpa tanda apa pun.
   Sebaliknya, satu order baru memaksa satu pass laporan penuh (4,46 dtk per
   1 juta order, `docs/report-scale-simulation.md` §2.1) walau tab laporan
   sedang menampilkan periode yang tidak tersentuh.
2. **Biaya memori milik jalur Kotlin.** Seluruh tabel di state Compose. Sudah
   dicatat belum aman di `docs/home-paging-plan.md` §1 dan §6.3 butir 2; angka
   batasnya ada di sana, jangan diukur ulang di sini.

Keduanya harus dipisah: pemicu diperbaiki tanpa menyentuh daftar, daftar
dipindah ke paging sesuai rencana yang sudah disetujui.

**Seharusnya.**

Pemicu ringkas: satu query agregat yang tidak pernah menarik baris.

```kotlin
// OrderDao.kt - pengganti ordersRevision
@Query("SELECT COUNT(*) AS count, COALESCE(MAX(updated_at), 0) AS newest FROM orders")
fun observeRevision(): Flow<OrderRevision>

// data class OrderRevision(val count: Long, val newest: Long)
```

```kotlin
// OrderRoute.kt - ganti baris 145
val revision by remember(repository) {
    repository?.observeRevision() ?: flowOf(OrderRevision(0, 0))
}.collectAsState(initial = OrderRevision(0, 0))
```

`COUNT(*)` + `MAX(updated_at)` memakai `index_orders_updated_at`
(`OrderEntity.kt:22`) dan mengembalikan satu baris, jadi biayanya tetap walau
tabel berisi 1 juta order. Kalau nanti terbukti `updated_at` tidak selalu
mewakili perubahan (mis. import yang mempertahankan nilai asli), ganti ke tabel
revisi satu baris (`report_revision(id, revision)`) yang ditulis dalam transaksi
yang sama dengan setiap simpan/hapus/import. Itu pola yang sama dengan
`TableConfigRevisionDao` yang sudah ada, bukan pola baru.

Daftar order: pindahkan Home/riwayat ke keyset paging (`docs/home-paging-plan.md`
§6.2), jangan tambal `observeAll`. Setelah itu `observeAll` tidak dipakai lagi
dan bisa dihapus, sehingga tidak ada yang bisa mengulang kesalahan ini.

**Cara membuktikan perbaikan.**

- Test DAO: sisipkan 1.000 order, `observeRevision()` harus mengembalikan satu
  baris dengan dua kolom (`count`, `newest`) dan **tidak** memuat
  `order_items`. Sebelum perbaikan, `observeAll()` mengembalikan 1.000 baris
  beserta relasinya.
- Test pemicu: simpan order baru, `revision` berubah. Edit order lama tanpa
  mengubah `updated_at` teratas, `revision` **tidak** berubah - ini yang
  membuktikan batasnya, dan sekaligus alasan beralih ke tabel revisi bila
  kasus itu nyata.
- Test anggaran: ukur heap saat `orders` 100 ribu baris; angka sebelum/sesudah
  dicatat di `docs/report-scale-simulation.md`, bukan dikarang di sini.

### F-08 (P2) WAL belum ditegakkan, padahal dokumen mengklaimnya

**Kode sekarang.**

```kotlin
// core/database/.../MonitorDatabase.kt:467-487
fun create(context: Context): MonitorDatabase =
    Room.databaseBuilder(context, MonitorDatabase::class.java, NAME)
        .addMigrations(MIGRATION_1_2, /* ... */ MIGRATION_16_17)
        .build()          // tidak ada setJournalMode
```

```text
docs/report-rust-db-plan.md:79  "Room sudah memakai WAL, sehingga pembaca tidak memblokir penulis."
```

`rg setJournalMode android` = 0 hasil. Klaim dokumen bertumpu pada default
Room, bukan pada pernyataan di kode.

**Kenapa ini belum tepat.**

Default Room memang `AUTOMATIC`, dan `AUTOMATIC` memilih WAL untuk
`minSdk >= 16`; jadi di mayoritas perangkat hari ini kemungkinan besar WAL.
Masalahnya ada tiga:

- **Tidak bisa dibuktikan dari kode.** Dokumen keamanan (`SQLITE_OPEN_READ_ONLY`
  + `busy_timeout`) bergantung pada WAL agar pembaca tidak memblokir penulis.
  Ketergantungan itu tidak terlihat di tempat yang dibaca orang.
- **Tidak ada test yang mengunci perilakunya.** Fixture Rust memaksa WAL
  (`rust-core/report-engine/tests/db.rs:40-42`), jadi test Rust lulus walau
  produksi bukan WAL. Test produksi tidak pernah menulis saat membaca.
- **`AUTOMATIC` tidak menetapkan nilai apa pun.** Room menyerahkan pilihan mode
  jurnal ke framework SQLite Android, jadi hasilnya bergantung pada versi API
  dan status perangkat (menurut AOSP, WAL jadi default sejak API 16 kecuali
  pada perangkat yang dilaporkan low-RAM) - bukan pada keputusan repo ini.
  Kalau mode yang terpilih bukan `wal`, pembaca read-only
  bisa terblokir atau kena `SQLITE_BUSY` di tengah laporan, dan gejalanya
  laporan gagal tanpa sebab jelas: bukan sesuatu yang mudah dilacak dari
  laporan bug.

**Seharusnya.**

```kotlin
fun create(context: Context): MonitorDatabase =
    Room.databaseBuilder(context, MonitorDatabase::class.java, NAME)
        .addMigrations(/* ... tidak berubah ... */)
        // Laporan Rust membuka file ini read-only dari thread lain; WAL wajib
        // agar pembaca tidak memblokir penulis dan sebaliknya.
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
        .build()
```

Tidak ada dependensi baru, tidak ada perubahan skema, jadi tidak menyentuh
migrasi Room (`AGENTS.md` §4 butir 6 tetap dipatuhi: Room satu-satunya penulis).

**Cara membuktikan perbaikan.**

- Test Robolectric di `core:database`: buka `MonitorDatabase.create(...)` pada
  file (bukan in-memory), lalu
  `database.openHelper.writableDatabase.query("PRAGMA journal_mode")` harus
  mengembalikan `wal`. Pola query mentah sudah dipakai
  (`OrderDaoTest.kt:140`), jadi tidak perlu helper baru.
- Test baca-saat-tulis: `@Transaction` menulis batch order sementara
  `ReportRepository`/`summarize_from_db` membaca DB yang sama; pembacaan harus
  selesai (bukan `DatabaseBusy`) dan melihat snapshot sebelum commit. Fixture
  Rust untuk pola ini sudah ada dan masih `#[ignore]`
  (`tests/hard.rs:678-679`), jadi yang perlu ditambah hanya sisi Kotlin yang
  membuktikan file produksi memang WAL.

## 4. Urutan prioritas tujuan

Disepakati, dan dipakai untuk memutuskan mana yang dikerjakan lebih dulu:

1. **Tanpa OOM.** Aplikasi tidak boleh mati karena memori. Ini di atas segalanya.
2. **Tanpa jank.** Tidak ada frame drop / ANR di jalur interaktif.
3. **Waktu.** Baru bicara kecepatan setelah dua di atas aman.
4. **Ukuran APK.** Paling akhir; ABI split sudah cukup untuk sekarang.

Konsekuensinya eksplisit: F-09/F-10, F-01, dan F-02/F-07 mendahului F-04 dan
F-08, dan F-05/F-06 (kebersihan) dieksekusi saat menyentuh berkasnya. F-09/F-10
di urutan pertama karena menyentuh prioritas 2 dan 3 sekaligus: tanpa
pembatalan, setiap ganti filter menjalankan dua scan penuh dan satu di antaranya
membuang hasilnya.

## 5. Anggaran performa

Angka anggaran yang mengikat, beserta alat ukur dan cara gagalnya, ada di
**§9** — itu satu-satunya sumber angka. Detail mentah tiap pengukuran ada di
`docs/report-scale-simulation.md`.

Yang perlu dibaca dari §9 sebelum menyentuh jalur laporan: laporan 5 juta order
sudah lulus anggaran memori (0,36 MB dari batas 20 MB) dan waktu (22,61 dtk dari
batas 30 dtk); sementara export, Home/riwayat, import, PSS perangkat, dan ABI
32-bit belum punya angka sehingga belum boleh diklaim aman. Dua bug yang dulu
tercatat (`previewExport` di main thread, F-02; export tanpa cancel, F-03) sudah
ditambal dan dijaga test, jadi pengukuran export kini bisa dihentikan aman.

Ambang yang berlaku per jalur (laporan, export, import, APK) beserta angka
terukurnya ada di tabel §9.1; yang belum punya angka ada di §9.4. Jangan
menambahkan tabel angka baru di bagian lain dokumen ini — perbarui §9.1.

## 6. Rencana penambalan

**Status 2026-12-27:** semua butir 1-8 sudah dikerjakan dan gate Rust + Kotlin
hijau. Daftar ini dipertahankan sebagai urutan keputusan.

Satu butir = satu commit, gate Rust + Kotlin hijau, tanpa mengubah
`feature:katalog`/`feature:struk`.

1. **F-09 lalu F-10** — pasang `newCancelHandle` dan
   `summarizeFromDbBoundsCancellable` di `ErrorMappingReportEngine`, dan biarkan
   `ReportCancelled` lolos apa adanya di `reportGuard`. Satu paket, dan **harus
   paling awal**: selama decorator memutus pembatalan, semua perbaikan laporan
   lain teruji pada jalur yang tidak dipakai produksi sehingga hasilnya bisa
   lulus palsu.
2. **F-01** — pindahkan konstruksi repository ke `Activity`, buktikan
   `LaunchedEffect` tidak restart saat tema diganti (test Compose: satu kali
   panggil mesin).
3. **F-02** — `previewExport` jadi `suspend`; tambah test yang memastikan tidak
   dipanggil dari `Dispatchers.Main`.
4. **F-03** — cancel token di `export_data`, tombol "Batal" aktif saat `Saving`.
5. **F-07** — pemicu reload ringkas (`COUNT(*)` + `MAX(updated_at)`, atau tabel
   revisi bila perlu); Home/riwayat paging sesuai `docs/home-paging-plan.md`,
   lalu hapus `observeAll`.
6. **F-04** — `check_range` dipakai bersama oleh laporan dan export.
7. **F-08** — `setJournalMode(WRITE_AHEAD_LOGGING)` eksplisit + test
   baca-saat-tulis.
8. **F-05, F-06** — hapus jalur in-memory dan pintu non-bounds.

Catatan urutan: F-09/F-10 lebih dulu karena keduanya syarat agar perbaikan lain
dapat diverifikasi. Tanpa itu, test "pembatalan bekerja" bisa lulus karena tidak
pernah benar-benar mencoba membatalkan apa pun.

## 7. Yang sengaja tidak diubah

- **Export memilih 15 kolom** (`export.rs:473-475`). Terlihat melanggar aturan
  "kolom seperlunya", tetapi ini file backup. Kolom lengkap adalah syarat restore.
- **Rust tidak pernah menulis DB.** Room tetap satu-satunya penulis; import
  menyusun batch di Rust lalu Kotlin yang meng-upsert (`TransferWriter`).
- **Statistik Home tidak dipindah ke Rust.** Itu bukan laporan; jalurnya SQL
  agregat di Kotlin sesuai `docs/home-paging-plan.md` §6.1.
- **`AGENTS.md` dan ADR** tidak disentuh di dokumen ini; bila F-01/F-02 diterima
  sebagai aturan, itu butuh persetujuan pemilik repo lebih dulu.

## 8. Keputusan: "campuran Kotlin + Rust" per komponen

Disetujui pemilik repo 2026-12-21. Isinya menegaskan bahwa **kombinasi Kotlin +
Rust bukan pilihan seragam**; tiap komponen dinilai sendiri apakah Rust benar-benar
berbayar di sana. Rust dipertahankan hanya bila ada satu dari tiga alasan konkret:
(a) loop frame/batas latensi tanpa GC, (b) kerja berat atas data besar sehingga
memori harus berplafon, (c) logika yang harus satu implementasi lintas bahasa
(parsing, format, zona/DST, validasi). Bila tidak ada, Kotlin lebih tepat karena
menghemat biner dan menghindari salinan data melewati FFI.

| Komponen | Pemilik | Alasan | Status |
| --- | --- | --- | --- |
| `stream-engine` (RTSP + ring buffer) | Rust | Loop frame tanpa GC; alokasi pra-alokasi; jitter Compose terlalu tinggi | Dipertahankan |
| `ai-engine` (YOLOv11n via `ort`) | Rust | Inferensi ONNX mahal; berada di jalur frame yang sama | Dipertahankan |
| `spatial-engine` (poligon, debounce) | Rust | Perhitungan per frame di jalur frame; satu semantik status | Dipertahankan |
| `report-engine` (baca DB, agregasi, import/export) | Rust | Puncak heap 0,36 MB datar 100 rb → 5 juta order; halaman dibuang | Dipertahankan (inti §2) |
| `core-ffi` (UniFFI, panic boundary) | Rust | Hanya perekat; tidak ada logika bisnis | Dipertahankan |
| UI, navigasi, state layar (`:app`, `feature:*`) | Kotlin | Compose/Android; tidak ada kerja data berat | Dipertahankan |
| `core:database` (Room, migrasi, tulis) | Kotlin | Satu-satunya penulis DB (AGENTS.md §4 butir 6) | Dipertahankan |
| `feature:order` form, katalog, struk, pembelian | Kotlin | Ukuran data wajar; agregasi Home pindah ke SQL, bukan Rust | Dipertahankan |
| `core:network` / `core:sync` (Ktor, outbox, heartbeat) | Kotlin | I/O jaringan, bukan CPU; pindah ke Rust tidak menambah nilai | Dipertahankan |
| Statistik Home & riwayat order | Kotlin (SQL agregat) | Bukan laporan; solusinya `LIMIT`/paging + query agregat, bukan Rust | Selesai (F-07): SQL agregat + keyset paging manual (Opsi B) |

### 8.1 Konsekuensi yang mengikat

1. **Tidak ada pemindahan besar ke Rust tanpa alasan (a)/(b)/(c).** Contoh yang
   ditolak: memindahkan `HomeStats`, katalog, atau sync ke Rust. Hanya menambah
   biner per ABI (`libcore_ffi.so` 4,25-5,62 MB) tanpa menghemat memori atau waktu.
2. **Kotlin tidak boleh tumbuh jalur data besar.** Setiap `SELECT *` tanpa `LIMIT`
   di `core:database` adalah pelanggaran arah keputusan ini, bukan sekadar utang
   teknis. Rujukan: `docs/home-paging-plan.md` §5.
3. **Batas FFI dijaga tetap kecil.** Yang menyeberang hanya parameter masuk dan
   hasil akhir terkecil yang mungkin; tidak ada daftar order per item.
4. **Logika lintas bahasa tinggal di Rust.** Zona/DST (`period.rs`), format file,
   deteksi CSV/JSONL, aturan konflik import: satu implementasi, dipakai dua klien
   (Android dan desktop) tanpa salinan aturan di Kotlin.
5. **Rust tetap read-only atas DB.** Tidak ada pengecualian: Room adalah
   satu-satunya penulis, termasuk untuk rollup bila fitur itu dikerjakan.
6. **Setiap penyimpangan dicatat di sini**, bukan diputuskan diam-diam di commit.

### 8.2 Yang belum diputuskan

Dicatat supaya tidak dianggap sudah final:

- Apakah `spatial-engine` tetap memakai geometri sendiri atau `geo` (AGENTS.md §3
  mencatat keduanya; belum ada keputusan ulang).
- Apakah statistik Home kelak juga memakai `report-engine` bila bentuk datanya
  menyatu dengan laporan (belum perlu hari ini; `docs/home-paging-plan.md` §6.1
  masih memadai).
- Rollup harian (`docs/report-rollup-daily-plan.md`) belum dikerjakan; bila jadi,
  penulis rollup tetap Room, pembaca tetap Rust.

## 9. Anggaran angka: "maksimal" diganti ambang yang bisa gagal

Disetujui 2026-12-21. Tujuan "performance maksimal, memori sedikit, bisa handle
sangat berat" tidak bisa diuji dan tidak bisa menolak perubahan yang merusaknya.
Karena itu setiap tujuan diberi **angka + alat ukur + cara gagal**. Angka di bawah
adalah **gate**, bukan cita-cita: perubahan yang melewati batas keras ditolak,
perubahan yang hanya melewati target harus menulis alasan di commit.

Batas keras dipilih dari satu prinsip: **HP 4 GB menyisakan sekitar 1,5-2 GB untuk
aplikasi** (`docs/report-scale-simulation.md` §4). Laporan tidak boleh memakai lebih
dari 1% dari ruang itu, supaya sisa RAM tetap untuk kamera, Compose, dan I/O.

Angka anggaran ini **sudah ada di kode test**, bukan hanya di dokumen:
`rust-core/report-engine/tests/scale.rs:41-45` menetapkan `HARD_CAP = 500 MB`,
`BUDGET = 20 MB`, dan `PHONE_RAM = 4 GB`; `:67` memanggil `std::process::abort()`
bila heap hidup melewati `HARD_CAP`, dan `:591` memastikan `BUDGET < HARD_CAP`.

### 9.1 Angka yang mengikat

| Dimensi | Batas keras (gagal kalau lewat) | Target | Terukur sekarang | Alat ukur |
| --- | --- | --- | --- | --- |
| Heap laporan, satu pass | **< 20 MB** | < 5 MB | **0,36 MB** (5 juta order, host) | `tests/scale.rs`, counting allocator |
| Puncak heap replay besar | **< 500 MB** (abort kalau lewat) | < 5 MB | **0,29 MB** (10 juta order) | `one_billion_orders_stay_under_500_mb` |
| Delta RSS perangkat saat laporan | **< 50 MB** | < 5 MB | **+1,5 MB** (100 ribu order, emulator 2 GB) | `/proc/self/status` di `ReportScaleDeviceTest` |
| Waktu laporan, 100 ribu order | **< 3 dtk** (hangat, perangkat) | < 1,5 dtk | **0,76 dtk** hangat / 28,3 dtk dingin (I/O) | test perangkat |
| Waktu laporan, 1 juta order | **< 10 dtk** (host) | < 5 dtk | **4,46 dtk** | `tests/scale.rs` |
| Waktu laporan, 5 juta order | **< 30 dtk** (host) | < 25 dtk | **22,61 dtk** | `tests/scale.rs` |
| Frame drop saat ganti filter | **0 frame > 32 ms** | 0 | **belum diverifikasi** | Perfetto / `android-profiler` |
| `previewExport` di main thread | **0 pemanggilan** | 0 | **0 panggilan di Main**; `withContext(dispatcher)` teruji | `ReportTransferRepositoryTest` (`RecordingDispatcher`) |
| Export bisa dibatalkan | **wajib** bila > 3 dtk | ada tombol Batal | **ada** tombol Batal + token FFI | `ExportDataSheetTest`, `transfer.rs` |
| Indikator progres muncul | ≤ **0,5 dtk** setelah aksi | ≤ 0,3 dtk | **belum diukur** | `transferFeedback`/`rememberTransferElapsed` |
| Ukuran APK per ABI | **≤ 65 MB** | ≤ 62 MB | 61-63 MB (3 ABI) | `assembleRelease` split ABI |
| `libcore_ffi.so` per ABI | **≤ 6 MB** | ≤ 5 MB | 4,25-5,62 MB | `build-rust.ps1` output |
| Import 10 ribu order | **< 10 dtk** | < 3 dtk | **belum diukur** | test import |
| Index `orders(created_at, id)` | **wajib ada** | — | ada; tanpa index 83x lebih lambat (55,70 vs 4,37 dtk) | `EXPLAIN QUERY PLAN` |
| Pemicu reload laporan (`observeRevision`) | **1 baris, tanpa `order_items`** | 1 baris | **ada**: 2 kolom (`count`, `newest`) | `OrderDaoTest` |
| `PRAGMA journal_mode` DB produksi | **`wal`** | `wal` | **`wal`** | `MonitorDatabaseJournalTest` (file DB Robolectric) |

### 9.2 Arti "sangat berat" dalam angka

Kalimat "bisa handle sangat berat" harus punya bentuk terukur, kalau tidak klaimnya
tidak bisa dibantah. Definisi yang dipakai:

- **Berat menurut desain:** 5 juta order dalam DB, jendela 366 hari, 200 produk,
  3 item per order. Batas keras: selesai < 30 dtk di host, heap < 20 MB. **Tercapai**
  (22,61 dtk / 0,36 MB).
- **Bukan target yang dijanjikan:** 1 miliar order dalam satu laporan. Itu **tidak
  mungkin by design** karena `MAX_RANGE_DAYS = 366` dan `MAX_PAGES`; yang diuji hanya
  bahwa mesinnya tidak meledak memori saat diberi beban itu secara sintetis
  (replay 10 juta → 0,29 MB). Jangan pernah menjanjikan 1 miliar order sebagai
  fitur; itu batas fisik storage, bukan batas kode.
- **Berat menurut perangkat:** DB 250 MB (setara 1 juta order) di HP 4 GB. Batas
  keras: delta RSS < 50 MB, tidak ada OOM. **Belum diverifikasi di perangkat fisik**;
  yang ada baru emulator 2 GB dengan 100 ribu order.

### 9.3 Aturan yang mengikat setelah angka ini disetujui

1. **Batas keras tidak boleh dinaikkan tanpa keputusan tertulis.** Menaikkan
   `MAX_RANGE_DAYS`, `MAX_PAGES`, atau ambang heap butuh alasan di commit dan
   pembaruan tabel §9.1.
2. **Test yang menjaga angka ini bukan test hiasan.** `tests/scale.rs` memakai
   counting allocator dan `HARD_CAP` yang **meng-abort** proses; kalau batas
   dilewati, test gagal keras, bukan sekadar log.
3. **Ukuran APK hanya boleh turun.** Split ABI sudah dipakai; menambah crate Rust
   baru harus disertai angka `libcore_ffi.so` sebelum/sesudah di commit.
4. **Angka yang belum diukur ditulis "belum diverifikasi"** di tabel, bukan
   diisi perkiraan. Ini berlaku juga untuk PSS perangkat dan ABI 32-bit.
5. **Setiap klaim performa di dokumen lain harus menunjuk ke tabel ini**, supaya
   tidak ada dua angka berbeda untuk hal yang sama.

### 9.4 Yang belum punya angka

Disebutkan supaya tidak terlihat lengkap padahal belum:

- **PSS perangkat** untuk beban laporan (yang dicatat RSS/VmHWM).
- **ABI 32-bit (`armeabi-v7a`)**: ruang alamat lebih sempit, batas 500 MB belum
  dibuktikan di sana.
- **Import 10 ribu order**: waktu dan memori belum diukur sama sekali.
- **Jank saat ganti filter**: butuh trace Perfetto di perangkat; unit test hanya
  bisa membuktikan "tidak ada pembacaan di main thread".
- **Export 1 juta order**: belum diukur; cancel sudah tersedia (F-03), jadi
  pengukuran bisa dihentikan aman, tetapi hasilnya belum dicatat di sini.
- **Heap/waktu Home 1 juta order**: SQL agregat + keyset paging sudah ada, tetapi
  baseline 1 juta order belum diukur (`docs/home-paging-plan.md` §8).
