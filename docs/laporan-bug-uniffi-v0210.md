# Bug laporan v0.2.10: teks internal "uniffi" terlihat pengguna

Status: analisis, belum diperbaiki
Versi terdampak: `versionName` 0.2.10 (`versionCode` 15)

## 1. Gejala

Di layar Laporan muncul tulisan internal yang mengandung kata `uniffi`
(mis. `UniFFI contract version mismatch: try cleaning and rebuilding your
project`, `UniFFI API checksum mismatch: ...`, atau
`UniffiHandleMap: Invalid handle`). Pengguna tidak boleh pernah melihat teks
teknis ini: itu bug UX, bukan pesan yang bisa ditindaklanjuti.

## 2. Cara teks itu bisa sampai ke UI

Jalur pesan dari Rust sampai layar:

1. `RustReportEngine.summarizeFromDb` (`android/app/.../data/RustReportEngine.kt:63`)
   hanya menangkap `FfiReportError` dan menggantinya dengan `userMessage()`.
2. Tetapi binding UniFFI juga bisa melempar exception **lain** yang bukan
   `FfiReportError`:
   - `RuntimeException("UniFFI contract version mismatch: ...")` - versi
     kontrak binding Kotlin != scaffolding `.so` (lihat
     `core_ffi.kt:958`).
   - `RuntimeException("UniFFI API checksum mismatch: ...")` - `.so` lama
     tertinggal saat update APK (`core_ffi.kt:963+`).
   - `InternalException("UniffiHandleMap...: Invalid handle")` atau
     `InternalException("Rust panic")` (`core_ffi.kt:290-385`).
   - `UnsatisfiedLinkError`/`ExceptionInInitializerError` bila
     `libcore_ffi.so` tidak bisa dimuat.
3. Exception itu tidak tertangkap di lapisan data, lalu di
   `OrderRoute.kt:171` ditampilkan apa adanya:
   `reportError = error.message ?: "Laporan gagal dihitung"`.
4. Jalur impor/ekspor sama: `OrderRoute.kt:231,275,313,503,557` memakai
   `error.message` mentah, termasuk `InternalException` dari binding.

Penyebab paling mungkin di perangkat: APK diperbarui tetapi `.so` lama
masih termuat (proses aplikasi belum mati penuh), atau APK split ABI yang
dipasang tidak cocok dengan binding Kotlin yang dihasilkan (binding dan
`libcore_ffi.so` berasal dari build berbeda). Ini bukan kesalahan data
warung; laporan seharusnya tetap bisa dibuka setelah aplikasi di-restart
atau diinstal ulang dengan paket yang konsisten.

## 3. Dampak

- Pesan teknis berbahasa Inggris dan menyebut nama pustaka internal -
  melanggar aturan repo (UI berbahasa Indonesia, tanpa detail internal).
- Bisa menyamarkan masalah nyata: pengguna mengira datanya rusak.
- Jalur laporan/impor/ekspor menampilkan exception apa pun secara mentah,
  jadi bug ini akan berulang untuk exception jenis lain.

## 4. Perbaikan yang diusulkan

Prinsip: **satu gerbang pesan** - UI hanya menerima pesan yang sudah
dipetakan, tidak pernah `Throwable.message` mentah.

1. Tambah `fun Throwable.toUserMessage(fallback: String): String` di
   `feature/order/domain` (atau `app/data`), yang:
   - `ReportFailure`/`TransferFailure` -> pesan yang sudah ada.
   - `RuntimeException` berisi "UniFFI contract version mismatch" atau
     "UniFFI API checksum mismatch" -> `"Laporan tidak bisa dibuka. Restart
     aplikasi lalu coba lagi; bila tetap, instal ulang aplikasi."`
   - `InternalException`/`UnsatisfiedLinkError`/`ExceptionInInitializerError`
     -> `"Layanan laporan gagal dimuat. Restart aplikasi."`
   - selain itu -> `fallback` (mis. "Laporan gagal dihitung").
2. Ganti semua `error.message ?: "..."` di `OrderRoute.kt` (baris 171, 231,
   275, 313, 503, 557) dengan `error.toUserMessage("...")`.
3. Di `RustReportEngine`/`RustTransferEngine`, bungkus pemanggilan FFI
   dengan `catch (error: Exception)` setelah `catch (FfiReportError)` agar
   exception binding ikut dipetakan - jangan biarkan `RuntimeException`
   keluar ke UI.
4. (Pencegahan) Saat update APK, pastikan proses aplikasi berhenti total
   sebelum `.so` baru dimuat; dokumentasikan di `docs/release.md`. Split ABI
   harus dibangun dari commit yang sama dengan binding Kotlin.

## 5. Rencana uji (mock, tanpa gradle)

### 5.1 Detail teknis yang perlu diputuskan saat implementasi

- **Lokasi helper**: `Throwable.toUserMessage(fallback: String)` ditaruh di
  `feature/order/domain` (dekat `ReportFailure`/`TransferFailure`,
  `Report.kt:113`, `Transfer.kt:278`) supaya bisa dipakai route maupun
  repository tanpa ketergantungan ke binding UniFFI. Jangan taruh di
  `app/data` karena `OrderRoute` (feature module) tidak boleh bergantung
  pada binding.
- **Pencocokan teks**: cocokkan prefix stabil, bukan seluruh kalimat:
  `UniFFI contract version mismatch`, `UniFFI API checksum mismatch`,
  `UniffiHandleMap`, `Rust panic`. Gunakan `contains(ignoreCase = true)`
  pada satu konstanta yang didokumentasikan, karena kalimat lengkap berasal
  dari kode generated dan bisa berubah saat upgrade UniFFI.
- **Urutan catch** di `RustReportEngine`/`RustTransferEngine`:
  `catch (FfiReportError/FfiTransferError)` dulu, lalu `catch (Exception)`
  (termasuk `RuntimeException`, `InternalException`), lalu
  `catch (LinkageError)` untuk `UnsatisfiedLinkError`/
  `ExceptionInInitializerError`. `LinkageError` bukan `Exception`, jadi
  harus disebut terpisah. Jangan menangkap `CancellationException`.
- **Tanpa kebocoran detail**: pesan boleh menyebut "aplikasi", "laporan",
  "restart", "instal ulang"; tidak boleh menyebut `uniffi`, nama file
  `.so`, stack trace, atau path.
- **Log**: detail lengkap tetap dicatat lewat logger (debug-only) agar
  developer bisa mendiagnosis, tetapi tidak pernah masuk state UI.
- **Jangan menelan error nyata**: `ReportFailure`/`TransferFailure` yang
  sudah dipetakan dari Rust harus diteruskan apa adanya.

### 5.2 Tabel kasus uji

| No | Lapisan | Kasus | Harapan |
| --- | --- | --- | --- |
| M1 | unit (murni) | `RuntimeException("UniFFI contract version mismatch: ...")` ke `toUserMessage` | Pesan "Restart aplikasi…", tanpa kata `uniffi` |
| M2 | unit (murni) | `RuntimeException("UniFFI API checksum mismatch: ...")` | Sama seperti M1 |
| M3 | unit (murni) | `InternalException("UniffiHandleMap: Invalid handle")` | Pesan "Restart aplikasi" |
| M4 | unit (murni) | `InternalException("Rust panic")` | Pesan "Restart aplikasi" |
| M5 | unit (murni) | `UnsatisfiedLinkError("...core_ffi...")` | Pesan "Restart aplikasi", bukan nama library |
| M6 | unit (murni) | `ExceptionInInitializerError` | Pesan "Restart aplikasi" |
| M7 | unit (murni) | `ReportFailure("Data pesanan rusak")` | Pesan asli tetap |
| M8 | unit (murni) | `TransferFailure("File rusak atau tidak lengkap")` | Pesan asli tetap |
| M9 | unit (murni) | `IllegalStateException("boom")` tak dikenal | Fallback yang diberikan pemanggil |
| M10 | unit (murni) | `CancellationException` | Dilempar ulang, tidak dipetakan |
| M11 | unit (murni) | Exception tanpa message (`RuntimeException()`) | Fallback, bukan "null" |
| E1 | engine wrapper | Fake `ReportEngine` melempar M1 | `summarizeFromDb` menghasilkan `ReportFailure` dengan pesan ramah |
| E2 | engine wrapper | Fake `TransferEngine.export` melempar M3 | `TransferFailure` pesan ramah |
| E3 | engine wrapper | Fake `openImport` melempar M5 | `TransferFailure` pesan ramah |
| R1 | Compose/Robolectric | `ReportScreen(errorMessage = <hasil E1>)` | Teks tampil, tidak mengandung `uniffi`/`.so` (case-insensitive) |
| R2 | Compose/Robolectric | Regresi: untuk semua pesan M1-M6 lewat pemetaan, `onNodeWithText("uniffi", substring = true)` tidak ada | Tidak ada node yang cocok |
| R3 | Compose/Robolectric | Sheet impor `ImportUiState.Failed(<hasil E2>)` | Pesan ramah tampil, tanpa detail internal |
| R4 | Compose/Robolectric | `ReportFailure` asli | Teks asli tampil (tidak over-redact) |

### 5.3 Cara menjalankan (mock, tanpa gradle)

- File unit murni: `android/feature/order/src/test/.../domain/UserMessageTest.kt`
  (JUnit biasa, tanpa Robolectric).
- File Compose: `android/feature/order/src/test/.../ui/ReportErrorTextTest.kt`
  dengan pola yang sudah ada di `ReportScreenVisibilityTest.kt`
  (`@RunWith(RobolectricTestRunner::class)`, `@Config(sdk = [33],
  qualifiers = "w411dp-h891dp-xxhdpi")`, `createComposeRule()`).
- Fake engine untuk E1-E3 adalah kelas kecil yang meng-override
  `ReportEngine`/`TransferEngine` dan melempar exception yang diinginkan;
  tidak ada pemanggilan `.so`, jaringan, Room, atau DB nyata.
- Daftar file test yang disentuh ditulis di commit message saat
  dikerjakan, mengikuti kebiasaan repo ("2 file test").

## 6. Catatan versi

Belum ada tag rilis `v0.2.10` di repo; `0.2.10` adalah `versionName` bawaan
di `android/app/build.gradle.kts`. Perbaikan ini harus menaikkan
`versionCode` (aturan repo: `versionCode` tidak boleh turun) dan
`versionName` saat dirilis.

## 7. File yang akan disentuh saat diperbaiki

| File | Perubahan |
| --- | --- |
| `android/feature/order/src/main/.../domain/Report.kt` (atau file helper baru) | `Throwable.toUserMessage(fallback)` |
| `android/feature/order/src/main/.../ui/OrderRoute.kt` | Ganti `error.message ?:` di baris 171, 231, 275, 313, 503, 557 |
| `android/app/src/main/.../data/RustReportEngine.kt` | Tangkap `Exception` + `LinkageError` setelah error FFI |
| `android/app/src/main/.../data/RustTransferEngine.kt` | Sama, termasuk `FfiImportSessionWrapper` |
| `android/feature/order/src/test/.../domain/UserMessageTest.kt` | Baru: M1-M11 |
| `android/feature/order/src/test/.../ui/ReportErrorTextTest.kt` | Baru: R1-R4 |
| `android/app/src/test/.../data/RustEngineErrorMappingTest.kt` | Baru: E1-E3 |

## 8. Pertanyaan terkait laporan: kenapa ekspor JSON berekstensi `.jsonl`?

Bukan bug, tetapi memang membingungkan. Yang diekspor bukan satu dokumen
JSON, melainkan **JSON Lines (JSONL/NDJSON)**: satu objek JSON per baris.

### 8.1 Fakta di kode

- `OrderRoute.kt:242-245` (`defaultExportName`):
  `val extension = if (format == TransferFormat.Csv) "csv" else "jsonl"`.
- SAF `CreateDocument` memakai MIME `application/x-ndjson` untuk JSONL
  (`OrderRoute.kt:249-253`), bukan `application/json`.
- Chip di UI berlabel `JSONL (cadangan)`
  (`ReportTransferSheet.kt:140`), bukan "JSON".
- Rust menulis baris per baris (`write_jsonl`, `JsonlWriter` di
  `rust-core/report-engine/src/transfer/export.rs:312-345`), menghitung
  checksum sambil streaming, lalu menutup dengan footer.
- Import membaca file JSONL yang sama; file sementara import juga
  bernama `import-<nano>.jsonl` (`OrderRoute.kt:291`).
- Dokumentasi format: `docs/laporan-import-export.md` §5.2 "JSONL (kanonik)".

### 8.2 Kenapa `.jsonl` dan bukan `.json`

- File berisi banyak objek JSON berturut-turut tanpa koma dan tanpa
  pembungkus `[ ... ]`; membukanya dengan `JSON.parse`/parser JSON biasa
  akan gagal. Memberi nama `.json` akan menyesatkan aplikasi lain
  (editor, parser, antivirus) yang mengira ini satu dokumen JSON valid.
- Streaming: Rust bisa menulis ribuan/miliaran baris tanpa menahan seluruh
  isi di memori. Format `[` + elemen + `]` memaksa ada koma antar-elemen dan
  penutup di akhir, lebih rawan saat proses terputus.
- Satu baris = satu baris database, sehingga baris rusak bisa dilaporkan
  per nomor baris saat import (halaman "Error per baris").
- Ekstensi `.jsonl`/`.ndjson` sudah standar industri untuk format ini.

### 8.3 Opsi perbaikan UX (pilih salah satu)

| Opsi | Perubahan | Catatan |
| --- | --- | --- |
| A (rekomendasi) | Biarkan `.jsonl`, perjelas chip menjadi `JSON Lines (cadangan)` dan tambah hint `Satu objek JSON per baris, aman untuk impor ulang` | Tidak menyentuh format/data |
| B | Ganti nama file menjadi `.ndjson` | Sama saja, hanya lebih jarang dikenal |
| C | Tawarkan `.json` sebagai array JSON | Butuh pembungkus `[ ]`, pembaca non-streaming saat import, dan perubahan kontrak Rust - tidak disarankan |

**Keputusan (2026-12-19): opsi A disetujui.** Ekstensi tetap `.jsonl`,
hanya label dan hint di UI yang diperjelas. Opsi B dan C tidak dikerjakan.

Opsi A cukup di Kotlin (label + hint), tidak mengubah Rust maupun format
file, sehingga file lama tetap bisa diimpor.

### 8.4 Uji

| No | Kasus | Harapan |
| --- | --- | --- |
| J1 | `defaultExportName(Jsonl)` | Berakhir `.jsonl`, tidak pernah `.json` |
| J2 | `defaultExportName(Csv)` | Berakhir `.csv` |
| J3 | Export JSONL lalu import ulang | Berhasil, jumlah baris sama |
| J4 | Shell mengirim MIME | `application/x-ndjson` untuk JSONL, `text/csv` untuk CSV |
| J5 | Label chip | Menyebut `JSON Lines`, bukan hanya `JSON` |

## 8A. Bug kedua: di Laporan tidak muncul datanya (kedua tab kosong)

Gejala: layar Laporan terbuka, filter periode ada, tetapi tab `Transaksi`
maupun `Per Produk` tidak menampilkan data (kosong atau "tidak tersedia"),
padahal ada pesanan di Home/Riwayat.

### 8A.1 Jalur data saat ini (untuk mempersempit penyebab)

1. `MainActivity` mengirim `reportDbPath =
   getDatabasePath(MonitorDatabase.NAME).absolutePath` (`monitor.db`,
   `MonitorDatabase.kt:86`) dan `ReportRepository(engine = RustReportEngine())`.
2. `OrderRoute` menjalankan `LaunchedEffect` (baris 141-174) setiap kali
   `ordersRevision`, periode per tab, zona waktu, tujuan layar, atau daftar
   produk tersembunyi berubah. Bila `reportRepository` atau `reportDbPath`
   `null`, efek langsung `return` dan `reportResult` tetap `null`.
3. `ReportRepository.summarizeFromDb` -> `RustReportEngine.summarizeFromDb`
   -> `summarize_from_db(db_path, period, hidden_product_ids)` (FFI).
4. Rust `db::summarize_from_db` membuka file read-only, cek
   `PRAGMA user_version` (harus 8..=17), lalu membaca per halaman keyset
   `created_at >= start AND created_at < end` berdasarkan batas periode.
5. Hasil `ReportResult` dipakai kedua tab (`transactions` dan `products`).
   Jadi satu kegagalan di langkah 3-4 mengosongkan **kedua** tab sekaligus -
   sesuai gejala.

### 8A.2 Kandidat penyebab (urut kemungkinan)

| No | Penyebab | Bukti/cara memastikan | Perbaikan |
| --- | --- | --- | --- |
| C1 | Exception UniFFI (lihat §2: mismatch/checksum/`LinkageError`) membuat efek gagal; `reportError` tampil tetapi kedua tab kosong | Log debug saat `catch`; bila pesan UI menyebut restart aplikasi | Sama dengan §4 (gerbang pesan) + pastikan `reportResult` tidak dibiarkan kosong tanpa alasan |
| C2 | `created_at` pesanan tersimpan di luar rentang periode (stempel waktu jam perangkat bergeser, data impor dari perangkat dengan jam berbeda) | Bandingkan `createdAt` baris di DB dengan batas dari `reportPeriodBounds` untuk periode `Hari ini` | Tampilkan state kosong yang jujur ("Tidak ada transaksi hari ini") dan tombol pindah ke `Bulan ini`/rentang; jangan diam-diam kosong |
| C3 | Zona waktu toko salah (mis. `UTC` atau `Asia/Makassar` vs jam perangkat), sehingga batas hari tidak cocok dengan data | Cek `store.timeZone` di Pengaturan vs tanggal struk | Validasi zona, hint di pengaturan, dan uji batas hari |
| C4 | Semua produk disembunyikan (`showInReport = false`), sehingga tab `Per Produk` kosong walau ada transaksi | Hitung `hiddenProductIds`; baris "N produk disembunyikan" | Tetap tampilkan ringkasan omset dan jelaskan bahwa daftar produk kosong karena disembunyikan |
| C5 | `user_version` di luar 8..=17 (DB lama/dimigrasi sebagian) -> `UnsupportedSchema` -> kedua tab kosong | `PRAGMA user_version` pada salinan DB | Pesan "Perbarui aplikasi" + jangan tampilkan tab kosong seolah tidak ada data |
| C6 | DB terkunci (`DatabaseBusy`) saat penulisan aktif | Log; `busy_timeout` 5 dtk di Rust | Tombol "Coba lagi" di layar laporan |
| C7 | File DB tidak ada di path yang diberikan (`DatabaseUnavailable`), mis. path beda setelah restore/instalasi | Log path (redacted) vs `context.getDatabasePath` | Ambil path dari sumber yang sama dengan Room |
| C8 | Halaman gagal di tengah jalan (`MalformedRow`, mis. qty di luar `u32`) -> seluruh hasil dibatalkan | Log yang menyebut halaman/baris | Jangan batalkan semua: laporkan baris rusak, tampilkan sisa data yang valid bila aman |

### 8A.3 Prinsip UX yang harus dipegang

- Tiga keadaan berbeda dan tidak boleh tercampur:
  - **Belum ada pesanan sama sekali** -> "Belum ada pesanan tersimpan".
  - **Ada pesanan, tidak ada di periode ini** -> "Tidak ada transaksi
    <periode>" + tombol pindah periode.
  - **Gagal dihitung** -> pesan ramah + "Coba lagi", bukan tampilan kosong.
- `reportResult == null` karena efek belum jalan/engine `null` harus
  dibedakan dari hasil nol. Saat ini `null` berarti "tidak tersedia", yang
  menyamarkan C1/C5/C7 sebagai data kosong.
- `errorMessage` di `ReportScreen` hanya satu baris abu-abu kecil
  (`ReportScreen.kt:201-207`); kegagalan harus lebih jelas (banner/bagian
  dengan tombol).

### 8A.4 Rencana uji (mock, tanpa gradle)

| No | Kasus | Harapan |
| --- | --- | --- |
| N1 | Fake engine mengembalikan `ReportResult` dengan 0 order | Kedua tab menampilkan "Tidak ada transaksi <periode>", bukan "tidak tersedia" |
| N2 | Fake engine mengembalikan order di luar periode | Tab transaksi menyebut periode; tombol pindah periode ada |
| N3 | `reportRepository == null` | Pesan "Laporan tidak tersedia" + alasan, bukan diam |
| N4 | `reportDbPath == null` | Sama seperti N3 |
| N5 | Fake engine melempar `ReportFailure` (C5) | Banner "Perbarui aplikasi" + tombol coba lagi |
| N6 | Fake engine melempar `DatabaseBusy` | Banner "Data sedang dipakai, coba lagi" + tombol coba lagi |
| N7 | Semua katalog tersembunyi | Tab per produk menjelaskan daftar kosong karena disembunyikan, omset tetap tampil |
| N8 | Ada order hari ini, periode `Bulan ini` | Kedua tab menampilkan data |
| N9 | Ada order kemarin, periode `Hari ini` | Kosong dengan pesan periode, bukan error |
| N10 | Regresi: `reportResult == null` tidak pernah ditampilkan sebagai "0 transaksi" | Bedakan null vs nol |

## 9. Prompt pengerjaan (siap tempel ke thread utama)

> Kerjakan perbaikan bug laporan v0.2.10 sesuai
> `docs/laporan-bug-uniffi-v0210.md` (baca §2-§5, §7, §8, §8A).
>
> Scope: jalur laporan/impor/ekspor saja. Jangan ubah fitur order/katalog/struk
> lain, jangan ubah migrasi Room atau kode Rust.
>
> 0. §8A: reproduksi dulu kenapa kedua tab kosong. Tambahkan pembeda state
>    `null` (belum dihitung / engine tidak tersedia / gagal) vs hasil nol, log
>    penyebab (debug), dan banner gagal dengan tombol "Coba lagi". Uji N1-N10.
> 1. §4: tambah `Throwable.toUserMessage(fallback: String)` di
>    `feature/order/domain` (dekat `ReportFailure`/`TransferFailure`, tanpa
>    ketergantungan binding UniFFI). Petakan mismatch UniFFI/`InternalException`/
>    `LinkageError` ke pesan Indonesia ramah; teruskan `ReportFailure`/
>    `TransferFailure` apa adanya; lempar ulang `CancellationException`.
> 2. §4: ganti semua `error.message ?:` di `OrderRoute.kt` (baris 171, 231, 275,
>    313, 503, 557) dengan `error.toUserMessage(...)`, lalu bungkus pemanggilan FFI
>    di `RustReportEngine`/`RustTransferEngine` dengan catch FFI -> `Exception` ->
>    `LinkageError`.
> 3. §5: tulis test mock tanpa `.so`/jaringan/Room:
>    `UserMessageTest.kt` (M1-M11), `RustEngineErrorMappingTest.kt` (E1-E3),
>    `ReportErrorTextTest.kt` (R1-R4, pola `ReportScreenVisibilityTest.kt`).
> 4. §8.3 opsi A: chip format jadi `JSON Lines (cadangan)` + hint
>    "Satu objek JSON per baris, aman untuk impor ulang"; ekstensi tetap `.jsonl`.
>    Tambah test J1-J5.
> 5. Tidak ada teks `uniffi`, `.so`, stack trace, atau path di UI. Semua teks UI
>    Bahasa Indonesia. Tanpa dependensi baru.
> 6. Naikkan `versionCode` (aturan repo: tidak boleh turun); `versionName`
>    diserahkan ke tahap rilis.
> 7. Gate: jalankan test modul terkait lewat wrapper `gradle-run`
>    (`:feature:order:testDebugUnitTest`, `:app:testDebugUnitTest`), lalu
>    `$gitpush` satu commit per task (stage path task saja, ikuti AGENTS.md).
