# Batas Rust dan Kotlin: yang sudah tepat dan yang belum

Status: 2026-12-21. Dokumen kerja, bukan ADR. Setiap butir menyebut berkas dan
baris yang bisa diperiksa ulang hari ini. Angka yang belum diukur ditulis
**belum diverifikasi**, bukan dikarang.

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
| Item diambil per halaman, bukan per order | `db.rs:350` (`order_id IN (...)`) | Satu query per halaman, bukan N query |
| Halaman dibuang setelah dilipat ke akumulator | `db.rs:203-232` (`read_report`) | Puncak heap datar; ini inti bukti skala |
| Akumulator berplafon | `db.rs:39`, `:42`, `:25` | Daftar transaksi dibatasi 200 baris, grup produk 5.000, halaman 500 |
| Batas keras jumlah halaman | `db.rs:27` (`MAX_PAGES = 200_000`) | Kursor rusak tidak bisa berputar selamanya |
| Cap rentang 366 hari sebelum baris pertama | `db.rs:256-275` (`check_range`) | Rentang tidak wajar ditolak murah, bukan setelah scan |
| Buka read-only tanpa pernah membuat/migrasi file | `db.rs:166-194` | Memenuhi aturan "Room satu-satunya penulis" |
| `busy_timeout` 5 dtk + `cache_size` dibatasi | `db.rs:176-182` | Tidak menggantung saat Room menulis; cache SQLite tidak menutupi memori sendiri |
| Cek `user_version` 8..=17 | `db.rs:21-23`, `:183-192` | Skema tak dikenal gagal jelas, bukan membaca kolom yang salah |
| Pembatalan dicek di antara halaman | `db.rs:227-229` | Pindah filter tidak meninggalkan pass lama berjalan |

### 2.2 Rust: import/export

| Yang dilakukan | Bukti | Kenapa tepat |
| --- | --- | --- |
| Export streaming per halaman | `rust-core/report-engine/src/transfer/export.rs:464-478` | File besar tidak pernah ditahan di memori |
| Export memilih kolom lengkap (15 kolom) | `export.rs:473-475` | **Sengaja**: file backup harus bisa dipulihkan utuh. Jangan "dioptimalkan" jadi 5 kolom |
| Import sebagai sesi bertahap, bukan satu panggilan raksasa | `rust-core/core-ffi/src/transfer.rs:600`, `:630`, `:635` | Preview → `next_batch` → tulis Room → `acknowledge`; crash di tengah meninggalkan prefix konsisten |
| Format dideteksi dari isi, bukan ekstensi | `docs/laporan-import-export.md` §8.3 | `.jsonl` hasil rename tetap terbaca |

### 2.3 Kotlin: yang memang tipis

| Yang dilakukan | Bukti | Kenapa tepat |
| --- | --- | --- |
| Batas periode diputuskan sekali lalu dikirim verbatim | `android/feature/order/src/main/kotlin/id/warung/monitor/feature/order/ui/ReportLoad.kt:95-111` | Komentar kodenya eksplisit: Rust tidak menurunkan ulang `WHERE` |
| Dua tab berbagi satu pass bila periodenya sama | `ReportLoad.kt:112-131` | Tidak membaca DB dua kali untuk rentang identik |
| Hasil lama tetap tampil saat refresh | `OrderRoute.kt:167-171` | Menghindari kedip "Memuat" yang dulu merusak tampilan filter |
| Pembatalan per pembacaan (token baru tiap pass) | `ReportLoad.kt:99-101` | Token yang sudah dibatalkan tidak meracuni pembacaan berikutnya |

## 3. Kode yang belum tepat

Urut dari dampak terbesar. Semua butir adalah temuan nyata di kode hari ini.

### F-01 (P1) Objek repository dibuat ulang di dalam `setContent`

Bukti:

- `android/app/src/main/kotlin/id/warung/monitor/MainActivity.kt:146-153`
  memanggil `ReportRepository(engine = ErrorMappingReportEngine(RustReportEngine()))`
  dan `ReportTransferRepository(...)` **langsung di dalam lambda `setContent`**.
- Isi lambda `setContent` dieksekusi ulang setiap kali body-nya direkomposisi,
  tanpa `remember`. Pemicu yang nyata hari ini: tombol tema
  (`MainActivity.kt:136-139`, `:156`). Rekomposisi anak (`OrderRoute`) tidak
  menyentuh body ini, jadi frekuensinya rendah — tetapi setiap kali terjadi,
  objeknya benar-benar baru.
- `OrderRoute` memakai `reportRepository` sebagai kunci: `OrderRoute.kt:146`
  (`LaunchedEffect(reportRepository, ...)`) dan `OrderRoute.kt:90`
  (`remember(repository) { repository?.observeAll() }`).

Dampak: setiap instance baru = kunci berubah = `LaunchedEffect` berjalan ulang =
**satu pass laporan penuh dari awal**, plus langganan `observeAll` dibuang dan
dipasang lagi. Biayanya nyata: 4,46 dtk untuk 1 juta order
(`docs/report-scale-simulation.md` §2.1). Belum diukur: apakah ini juga penyebab
gejala "laporan terasa dihitung berulang" yang dilaporkan — perlu trace Compose
sebelum diklaim sebagai akar tunggal.

Perbaikan: buat kedua repository sekali di level `Activity`/`Application`
(`by lazy` atau Hilt), lewatkan objek stabil ke `OrderRoute`. Tidak perlu
perubahan API. Ini juga menghapus satu sumber "identitas objek berubah" sebelum
mencari penyebab lain.

### F-02 (P1) `previewExport` jalan di main thread

Bukti:

- `android/feature/order/src/main/kotlin/id/warung/monitor/feature/order/data/ReportTransferRepository.kt:50-51`
  — `previewExport` **bukan** `suspend` dan tidak `withContext(dispatcher)`.
  Bandingkan dengan `export` di baris `53-54` yang punya keduanya.
- Dipanggil dari callback UI: `OrderRoute.kt:243-250` (`refreshExportPreview`),
  yang dipicu `OrderRoute.kt:461` (`onOpenExport`), `:480` (`onExportFormatChange`),
  `:484` (`onExportScopeChange`).
- `preview_export` menjalankan `COUNT(*)` dan `COUNT(DISTINCT product_id)` atas
  seluruh rentang: `rust-core/report-engine/src/transfer/export.rs:73-93`.

Dampak: satu kali buka sheet atau satu kali ganti format = dua agregasi penuh
**di UI thread**. Pada DB besar ini jank sampai ANR, dan tidak bisa dibatalkan
karena tidak ada titik suspensi.

Perbaikan: jadikan `suspend` + `withContext(dispatcher)`, panggil dari
`scope.launch`, dan tampilkan state "Menghitung isi berkas..." yang sudah ada
(`ReportTransferSheet.kt:265`).

### F-03 (P1) Export tidak bisa dibatalkan

Bukti:

- `rust-core/core-ffi/src/transfer.rs:558-588` — `export_data(options, out_fd)`
  tanpa cancel token; loop di `export.rs:421` dan `:742` hanya berhenti karena
  `MAX_PAGES`.
- `android/feature/order/.../ui/ReportTransferSheet.kt:303-320` — tombol
  "Tutup" dan "Pilih lokasi & simpan" di-`enabled = state !is Saving`, jadi
  selama export berjalan **pengguna terkunci di sheet**.

Dampak: export 1 juta order butuh waktu seorder dengan laporan (±4,5 dtk host,
lebih lama di perangkat dan saat menulis file); bila pengguna salah pilih
rentang, satu-satunya jalan keluar adalah membunuh aplikasi.

Perbaikan: tambahkan token cancel pada `export_data` (pola sama dengan
`ReportCancelHandle`), cek per halaman, lalu aktifkan tombol "Batal".

### F-04 (P2) Export tidak punya cap rentang

Bukti:

- `check_range` hanya dipanggil dari `db.rs:210`. `rg check_range` tidak menemukan
  pemakaian lain.
- Export memakai `period_bounds` langsung: `export.rs:36-37` dan `:75`.
- UI hanya menerapkan `rangeTooLong` pada pemilih tanggal tab laporan
  (`ReportScreen.kt:516-517`, `Report.kt:20`), bukan pada alur export.

Dampak: jalur laporan menolak rentang >366 hari, jalur export menerimanya.
Batas atas export jadi `MAX_PAGES` saja (200.000 halaman × 500 = 100 juta order),
yaitu puluhan menit dan file sangat besar di HP pengguna.

Perbaikan: panggil `check_range` (atau fungsi yang sama) di `export_data` dan
`preview_export` supaya kedua jalur memakai satu aturan.

### F-05 (P3) API laporan in-memory masih ada padahal tidak dipakai

Bukti:

- `android/feature/order/.../data/ReportRepository.kt:35` (`toInputs`),
  `:58` (`transactions`), `:65` (`products`).
- `android/feature/order/.../domain/Report.kt:165-166`
  (`summarizeTransactions`, `summarizeProducts`).
- Pencarian di `android/app/src/main` dan `android/feature/*/src/main` tidak
  menemukan pemanggil untuk ketiganya.

Dampak: jalur ini **memetakan `List<OrderWithItems>` menjadi input laporan**, yang
persis dilarang aturan "Kotlin tidak pernah memegang daftar order untuk laporan".
Kode mati yang masih bisa dipakai orang berikutnya, dan membuat test double
terlihat seolah jalur itu resmi.

Perbaikan: hapus `toInputs`/`transactions`/`products` beserta deklarasi engine-nya,
lalu sesuaikan test double.

### F-06 (P3) `summarizeFromDb` (non-bounds) redundan

Bukti: `Report.kt:174-178`, `ReportRepository.kt:79-85`. Tidak ada pemanggil di
main; jalur UI memakai versi bounds (`Report.kt:186`, `ReportRepository.kt:93`).

Dampak: dua pintu masuk dengan kontrak berbeda. Pintu non-bounds membiarkan Rust
menurunkan ulang `WHERE` dari `ReportPeriod`, yang justru ingin dihindari
(`docs/report-rust-db-plan.md` §16.1).

Perbaikan: sisakan satu pintu (bounds + cancellable), hapus yang lain.

### F-07 (P1) Pemicu reload rapuh, dan bergantung pada `observeAll` tanpa `LIMIT`

Bukti:

- `OrderRoute.kt:145` — `val ordersRevision = orders.size to orders.firstOrNull()?.order?.updatedAt`.
- `OrderRoute.kt:90-91` — sumbernya `repository.observeAll()` lalu `collectAsState`.
- `android/core/database/src/main/kotlin/id/warung/monitor/core/database/OrderDao.kt:22`
  — `SELECT * FROM orders ORDER BY updated_at DESC`, **tanpa `LIMIT`**.

Dampak dua lapis:

1. Revisi hanya berubah bila jumlah order berubah atau `updated_at` baris teratas
   berubah. `updated_at` memang di-set `now` saat simpan (`OrderMapper.kt:40`),
   jadi sering terdeteksi — tetapi ketergantungan pada satu baris teratas tetap
   rapuh, dan seluruh tabel ikut terbaca hanya untuk memicu refresh.
2. Biaya memorinya milik jalur Kotlin, bukan laporan: 1 juta order tanpa `LIMIT`
   berarti seluruh tabel di state Compose. Ini sudah dicatat sebagai belum aman di
   `docs/home-paging-plan.md` §5; jangan diukur ulang di sini.

Perbaikan: ganti pemicu dengan versi ringkas (`SELECT COUNT(*), MAX(updated_at)`)
atau tabel revisi, dan pindahkan Home/riwayat ke paging sesuai rencana yang sudah ada.

### F-08 (P2) WAL belum ditegakkan, padahal dokumen mengklaimnya

Bukti:

- `docs/report-rust-db-plan.md:79` menyatakan Room sudah memakai WAL.
- `android/core/database/src/main/kotlin/id/warung/monitor/core/database/MonitorDatabase.kt:467-487`
  — builder hanya memasang `addMigrations`, **tidak ada `setJournalMode`**.
- Fixture test memakai WAL (`rust-core/report-engine/tests/db.rs:42`), produksi
  tidak pernah dinyatakan.

Dampak: Room default WAL untuk API ≥16, jadi kemungkinan besar benar — tetapi tanpa
pernyataan eksplisit ini asumsi, bukan jaminan. Kalau suatu saat ada yang memaksa
`TRUNCATE`, pembaca read-only bisa gagal `SQLITE_BUSY` di tengah laporan tanpa
alasan yang jelas.

Perbaikan: `setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)` eksplisit
+ test yang membaca DB saat ada penulisan berjalan.

## 4. Urutan prioritas tujuan

Disepakati, dan dipakai untuk memutuskan mana yang dikerjakan lebih dulu:

1. **Tanpa OOM.** Aplikasi tidak boleh mati karena memori. Ini di atas segalanya.
2. **Tanpa jank.** Tidak ada frame drop / ANR di jalur interaktif.
3. **Waktu.** Baru bicara kecepatan setelah dua di atas aman.
4. **Ukuran APK.** Paling akhir; ABI split sudah cukup untuk sekarang.

Konsekuensinya eksplisit: F-01, F-02, F-07 (P1) mendahului F-04 dan F-08 (P2),
dan F-05/F-06 (P3, kebersihan) dieksekusi saat menyentuh berkasnya.

## 5. Anggaran performa

Angka anggaran yang mengikat, beserta alat ukur dan cara gagalnya, ada di
**§9** — itu satu-satunya sumber angka. Detail mentah tiap pengukuran ada di
`docs/report-scale-simulation.md`.

Yang perlu dibaca dari §9 sebelum menyentuh jalur laporan: laporan 5 juta order
sudah lulus anggaran memori (0,36 MB dari batas 20 MB) dan waktu (22,61 dtk dari
batas 30 dtk); sementara export, Home/riwayat, import, PSS perangkat, dan ABI
32-bit belum punya angka sehingga belum boleh diklaim aman. Dua di antaranya
adalah bug yang sudah dicatat, bukan sekadar belum diukur: `previewExport` di
main thread (F-02) dan export tanpa cancel (F-03).

Ambang yang berlaku per jalur (laporan, export, import, APK) beserta angka
terukurnya ada di tabel §9.1; yang belum punya angka ada di §9.4. Jangan
menambahkan tabel angka baru di bagian lain dokumen ini — perbarui §9.1.

## 6. Rencana penambalan

Satu butir = satu commit, gate Rust + Kotlin hijau, tanpa mengubah
`feature:katalog`/`feature:struk`.

1. **F-01** — pindahkan konstruksi repository ke `Activity`, buktikan `LaunchedEffect`
   tidak restart saat tema diganti (test Compose: satu kali panggil mesin).
2. **F-02** — `previewExport` jadi `suspend`; tambah test yang memastikan tidak
   dipanggil dari `Dispatchers.Main`.
3. **F-03** — cancel token di `export_data`, tombol "Batal" aktif saat `Saving`.
4. **F-07** — pemicu reload ringkas; Home paging sesuai `docs/home-paging-plan.md`.
5. **F-04** — `check_range` dipakai bersama oleh laporan dan export.
6. **F-08** — mode jurnal eksplisit + test baca-saat-tulis.
7. **F-05, F-06** — hapus jalur in-memory dan pintu non-bounds.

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
| Statistik Home & riwayat order | Kotlin (SQL agregat) | Bukan laporan; solusinya `LIMIT`/paging + query agregat, bukan Rust | Diperbaiki (§F-07) |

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
| `previewExport` di main thread | **0 pemanggilan** | 0 | **belum** (F-02 masih bug) | test: panggil dari `Dispatchers.Main` harus gagal |
| Export bisa dibatalkan | **wajib** bila > 3 dtk | ada tombol Batal | **belum** (F-03) | test UI + FFI cancel token |
| Indikator progres muncul | ≤ **0,5 dtk** setelah aksi | ≤ 0,3 dtk | **belum diukur** | `transferFeedback`/`rememberTransferElapsed` |
| Ukuran APK per ABI | **≤ 65 MB** | ≤ 62 MB | 61-63 MB (3 ABI) | `assembleRelease` split ABI |
| `libcore_ffi.so` per ABI | **≤ 6 MB** | ≤ 5 MB | 4,25-5,62 MB | `build-rust.ps1` output |
| Import 10 ribu order | **< 10 dtk** | < 3 dtk | **belum diukur** | test import |
| Index `orders(created_at, id)` | **wajib ada** | — | ada; tanpa index 83x lebih lambat (55,70 vs 4,37 dtk) | `EXPLAIN QUERY PLAN` |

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
- **Export 1 juta order**: belum diukur sampai F-03 (cancel) selesai, karena
  mengukur operasi yang tidak bisa dihentikan itu berisiko mengunci perangkat uji.
