# Simulasi skala laporan: HP 4 GB, 1 miliar order, dan CPU

Status: **sebagian terverifikasi, sebagian belum**. Dokumen ini memisahkan
angka yang benar-benar diukur dari angka yang masih proyeksi. Tidak ada angka
karangan: setiap baris di §2 dan §3 punya perintah dan sumbernya.

Tanggal: 2026-12-21.

## 1. Pertanyaan yang dijawab

1. Apakah laporan tetap aman di HP 4 GB?
2. Apakah membaca 1 miliar order tetap di bawah 500 MB RAM?
3. Berapa biaya CPU-nya, dan apakah itu mengunci perangkat?

Jawaban singkat:

- **RAM: terbukti terkendali.** Puncak heap Rust 0,29-0,36 MB pada 100 ribu
  sampai 5 juta order, dan RSS proses hanya naik 1,5 MB di perangkat saat
  membaca 100 ribu order. Batas 500 MB tidak pernah didekati.
- **1 miliar order: tidak pernah dijalankan sampai selesai.** Dua percobaan
  literal berhenti karena proses eksternal (restart sesi), bukan karena gagal.
  Yang ada: 10 juta order terukur penuh plus proyeksi linier ke 1 miliar.
- **CPU: 4,4 µs/order di host, 7,4 µs/order di perangkat (hangat).** Satu inti
  dipakai penuh; tidak ada jalan paralel di jalur baca.
- **1 miliar order dalam satu laporan secara desain tidak mungkin**, lihat §5.

## 2. Angka yang benar-benar diukur

### 2.1 Host Windows, DB SQLite nyata

Harness: `rust-core/report-engine/tests/scale.rs`, test
`real_database_run_stays_under_budget`. Fixture berbentuk tabel Room
(`orders` + `order_items`, index `orders(created_at, id)` dan
`order_items(order_id)`, `user_version = 17`), 3 item per order, 200 produk,
rentang 365 hari. `peak_mb` adalah puncak **allocator Rust**, bukan RSS proses.

| Order | File DB | Wall | CPU | ns/order | Puncak heap | Order terbaca |
| --- | --- | --- | --- | --- | --- | --- |
| 100.000 | 25,1 MB | 0,56 dtk | 0,53 dtk | 5.312 | 0,36 MB | 100.000 |
| 1.000.000 | 254,7 MB | 4,46 dtk | 4,36 dtk | 4.359 | 0,36 MB | 1.000.000 |
| 5.000.000 | 1.294,2 MB | 22,61 dtk | 22,28 dtk | 4.456 | 0,36 MB | 5.000.000 |

Yang penting di tabel ini bukan angka waktunya, tapi kolom puncak heap yang
**tidak bergerak** dari 100 ribu ke 5 juta order (50x data, heap sama).

### 2.2 Host Windows, replay virtual 10 juta order

Harness: test `one_billion_orders_stay_under_500_mb` dengan
`REPORT_SCALE_BILLION=10000000`. Halaman 500 order dibangkitkan, dimasukkan ke
akumulator, lalu dibuang; `HARD_CAP` 500 MB aktif dan **mematikan proses** bila
dilewati.

| Order | Halaman | Wall | CPU | ns/order | Puncak heap | Live hal. 1.000 | Live hal. terakhir |
| --- | --- | --- | --- | --- | --- | --- | --- |
| 10.000.000 | 20.000 | 13,75 dtk | 13,23 dtk | 1.323 | 0,29 MB | 0,10 MB | 0,10 MB |

Dua kolom live terakhir adalah inti buktinya: heap di halaman ke-20.000 sama
dengan heap di halaman ke-1.000. Tidak ada akumulasi per halaman.

Proyeksi linier ke 1 miliar dari run ini: **±22,9 menit wall, ±22,1 menit CPU**
di satu inti host.

### 2.3 Perangkat: emulator x86_64, RAM 2 GB, API 34

Harness: `android/app/src/androidTest/kotlin/id/warung/monitor/order/ReportScaleDeviceTest.kt`.
Fixture Room-shaped 100.000 order / 300.000 item / 23,5 MB, dibaca lewat
`summarizeFromDbBoundsCancellable` (jalur FFI yang dipakai layar Laporan).
Angka RSS/HWM dari `/proc/self/status`, CPU dari `/proc/self/stat`.

| Putaran | RSS sebelum | RSS sesudah | Delta RSS | VmHWM | Wall | CPU | ns/order |
| --- | --- | --- | --- | --- | --- | --- | --- |
| Dingin | 246,9 MB | 248,3 MB | +1,5 MB | 249,3 MB | 28,3 dtk | 9,73 dtk | 97.300 |
| Hangat | 248,3 MB | 248,4 MB | +0,0 MB | 249,3 MB | 0,76 dtk | 0,74 dtk | 7.400 |

Hasil: lolos. `scanned = 100.000`, `order_count = 100.000`,
`revenue = 1.300.000.000`.

Dua hal yang perlu dibaca jujur dari tabel ini:

- Putaran dingin 28 dtk itu **bukan** biaya laporan. Itu biaya I/O pertama kali
  file 23,5 MB menyentuh page cache emulator; CPU-nya hanya 9,7 dtk dan sisanya
  menunggu disk. Putaran hangat, yang mewakili pengguna yang berpindah filter,
  0,76 dtk.
- RSS 249 MB itu **seluruh proses uji** (instrumentation, Compose, SQLite,
  runtime Android), bukan laporan. Delta yang laporan sebabkan 1,5 MB.

### 2.4 Angka lama yang tetap berlaku

Diukur 2026-12-19 lewat `tests/hard.rs`, masih relevan sebagai pembanding:
S1 1 juta order 4,37 dtk / heap 0,35 MB; S2 5 juta order 21,18 dtk / 1,64 MB;
S6 hidden 50 ribu 4,85 MB; S7 tanpa index 200 ribu order 55,70 dtk (83x lebih
lambat).

## 3. Yang belum terverifikasi

Ditulis apa adanya, jangan dianggap lulus:

1. **Run literal 1.000.000.000 order tidak selesai.** Dua percobaan berhenti
   karena restart sesi pada menit ±24, bukan karena assertion gagal atau
   `ABORT`. Tidak ada angka 1e9 yang bisa dikutip. Yang ada hanya replay 10 juta
   (§2.2) dan proyeksinya.
2. **HP 4 GB fisik belum diuji.** Perangkat yang dipakai emulator x86_64 dengan
   RAM 2 GB - lebih ketat dari 4 GB, tetapi tetap bukan ARM, bukan flash
   eMMC/UFS nyata, dan bukan tekanan memori OS sungguhan. Angka CPU emulator
   juga tidak mewakili Snapdragon/MediaTek.
3. **PSS perangkat belum diukur untuk beban ini.** Yang dicatat RSS dan VmHWM.
   PSS butuh `dumpsys meminfo` di luar proses uji.
4. **ABI 32-bit (`armeabi-v7a`) belum dijalankan** (S10). Di 32-bit ruang alamat
   per proses lebih sempit; batas 500 MB belum dibuktikan di sana.
5. **Soak berjam-jam belum dijalankan.** Yang ada pembacaan berulang puluhan
   detik; kebocoran lambat tidak akan terlihat dari itu.

## 4. Kenapa HP 4 GB aman

Anggaran laporan adalah 20 MB heap dan batas keras 500 MB. Puncak terukur
0,36 MB di host dan delta RSS 1,5 MB di perangkat - dua orde besaran di bawah
batas keras.

Kerangka berpikirnya:

- HP 4 GB menyisakan sekitar 1,5-2 GB untuk aplikasi setelah kernel dan vendor
  blobs.
- 500 MB adalah 12% dari RAM fisik 4 GB, dan 25% dari emulator 2 GB yang dipakai
  di §2.3 - dan laporan tetap hanya memakai ~1,5 MB dari itu.
- Karena halaman dibuang sebelum halaman berikutnya dibaca, biaya RAM tidak
  tumbuh dengan jumlah order. Yang tumbuh hanya waktu.

## 5. Batas desain yang membuat 1 miliar order tidak relevan

Ini temuan yang lebih penting daripada angka RAM: aplikasi sudah menolak
skenario itu sebelum Rust membaca satu baris pun.

| Batas | Nilai | Efek |
| --- | --- | --- |
| `MAX_RANGE_DAYS` | 366 hari | Laporan maksimal satu tahun; rentang lebih panjang ditolak `RangeTooLong` sebelum query |
| `MAX_PAGES` x `PAGE_SIZE` | 200.000 x 500 | Maksimal 100.000.000 order per laporan, lalu `PageLimitReached` |
| `PRODUCT_GROUP_LIMIT` | 5.000 | Grup produk dibatasi, sisanya dilipat ke bucket overflow |
| `TRANSACTION_ROW_LIMIT` | 200 | Baris daftar transaksi dibatasi; total tetap penuh |

Artinya:

- 1 miliar order **tidak bisa** masuk satu laporan: batas halaman memotong di
  100 juta, dan batas 366 hari membatasi jendela waktunya.
- Kalau suatu saat angka itu benar-benar dibutuhkan, jawabannya bukan
  "optimalkan Rust", melainkan rollup harian/bulanan (Tier 1 di
  `report-rust-db-plan.md`) atau pemrosesan di server.
- Uji 1e9 di §2.2 tetap berguna sebagai **stres pada loop**, bukan sebagai
  skenario produk: ia membuktikan loop tidak menyimpan apa pun per halaman.

## 6. Biaya CPU dan dampaknya ke pengguna

Per order, satu inti:

- host x86_64: ±4,4 µs
- emulator x86_64: ±7,4 µs (hangat)

Turunan praktisnya untuk warung nyata (ratusan sampai beberapa ribu order per
bulan), dengan asumsi perangkat ARM kira-kira 2-4x lebih lambat dari host:

| Volume laporan | Estimasi CPU |
| --- | --- |
| 1.000 order | 4-30 ms |
| 10.000 order | 40-300 ms |
| 100.000 order | 0,4-3 dtk |
| 1.000.000 order | 4-30 dtk |

Konsekuensi UI yang sudah ada dan tetap benar: pembacaan dijalankan di thread
latar, ada `ReportCancelToken` yang menghentikan di batas halaman, dan filter
yang berubah cepat membatalkan bacaan lama. Yang belum ada dan sebaiknya
ditambahkan bila volume besar jadi nyata: indikator progres deterministik
(`scanned_orders` sudah tersedia dari Rust, jadi tinggal dialirkan).

Jalur ini **single-thread**. `cores_used` di harness keluar 0,96-0,99, artinya
waktu CPU hampir sama dengan wall time. Memparalelkan tidak sederhana karena
keyset cursor berurutan; kalau throughput jadi masalah, rollup lebih murah
daripada paralelisasi.

## 7. Perbaikan harness pada sesi ini

`tests/scale.rs` versi awal tidak bisa dipakai apa adanya:

1. Periode 2020-2030 melanggar `MAX_RANGE_DAYS` 366 yang baru ditambahkan di
   `2c98fae` - diganti 19 Des 2025 s/d 19 Des 2026.
2. Jalur abort memakai `eprintln!`, yang bisa mengalokasi dan rekursi ke
   allocator saat cap terlampaui - diganti tulis byte statis ke stderr plus
   flag anti-rekursi.
3. `format!` per item di 3 miliar baris akan mengukur biaya format test, bukan
   biaya reader - katalog 200 produk dibangun sekali di awal.
4. Baris dengan `created_at == NOW` jatuh di luar jendela half-open sehingga
   hitungan "terkirim vs terbaca" selisih satu - digeser ke dalam jendela.
5. `usize` tidak bisa di-bind ke `rusqlite` - diganti `i64`.

Test perangkat juga punya satu bug yang sudah diperbaiki: baris terakhir fixture
dibuat tepat di `end_millis`, sehingga `scanned` 199.999 dari 200.000. Bukan bug
reader; fixture-nya yang salah menempatkan baris di batas eksklusif.

## 8. Cara menjalankan ulang

Host, DB nyata:

```powershell
$env:PATH = "C:\Users\nhaid\.rustup\toolchains\1.96.0-x86_64-pc-windows-msvc\bin;C:\Users\nhaid\.cargo\bin;" + $env:PATH
cd D:\projects\shop-yoo\rust-core
$env:REPORT_SCALE_ORDERS = "1000000"
cargo test -p report-engine --release --test scale real_database -- --ignored --nocapture --test-threads=1
```

Host, replay virtual (ganti angkanya sesuai kebutuhan):

```powershell
$env:REPORT_SCALE_BILLION = "10000000"
cargo test -p report-engine --release --test scale one_billion -- --ignored --nocapture --test-threads=1
```

Perangkat:

```powershell
cd D:\projects\shop-yoo\android
.\gradlew.bat :app:connectedDebugAndroidTest `
  -Pandroid.testInstrumentationRunnerArguments.class=id.warung.monitor.order.ReportScaleDeviceTest `
  -Pandroid.testInstrumentationRunnerArguments.scaleOrders=100000
```

Jalankan test perangkat **sendiri**, karena `VmHWM` bersifat process-wide.
Jumlah baris bisa dinaikkan lewat `scaleOrders`, tetapi emulator 2 GB hanya
punya ±4,4 GB ruang disk bebas; 1e9 baris (ratusan GB) tidak mungkin di
perangkat mana pun.

## 9. Kesimpulan

| Klaim | Status | Bukti |
| --- | --- | --- |
| Laporan tidak menumpuk data per halaman | Terbukti | heap 0,10 MB di halaman 1.000 dan 20.000 (§2.2) |
| Puncak heap < 20 MB | Terbukti sampai 5 juta order | 0,36 MB (§2.1) |
| Puncak < 500 MB di 1 miliar order | Sebagian | replay 10 juta 0,29 MB; literal 1e9 belum selesai (§3.1) |
| Aman di HP 4 GB | Terbukti tidak langsung | emulator 2 GB, delta RSS 1,5 MB (§2.3); HP 4 GB fisik belum |
| CPU terukur | Terbukti | 4,4 µs/order host, 7,4 µs/order perangkat (§2.1, §2.3) |
| 1e9 order dalam satu laporan | Tidak mungkin by design | `MAX_RANGE_DAYS` 366 dan `MAX_PAGES` 1e8 (§5) |

Catatan batas cakupan: semua angka di atas hanya mengukur **jalur laporan**
(Rust read-only). Layar Home dan riwayat masih membaca seluruh tabel order
lewat `OrderDao.observeAll()` tanpa `LIMIT`, dan itu **belum diukur** di sini.
Analisis serta rencana perbaikannya ada di
`docs/home-paging-plan.md`; kesimpulannya, paging/chunk dibutuhkan di Home,
bukan di laporan.

## 10. Log hasil testing (mentah)

Bagian ini mencatat **setiap** eksekusi, termasuk yang gagal, yang dibatalkan,
dan yang gagal karena masalah lingkungan. Angka di §2 disalin dari sini. Semua
dijalankan 2026-12-21 di host Windows (Ryzen 7 4800HS, 16 logical CPU) dan
emulator `sdk_gphone64_x86_64` API 34, RAM 2 GB.

### 10.1 Gate Rust

| Perintah | Hasil |
| --- | --- |
| `cargo fmt --all -- --check` | lolos (exit 0) |
| `cargo clippy -p report-engine --all-targets -j 2 -- -D warnings` | lolos setelah 2 temuan diperbaiki (§10.5) |
| `cargo test -p report-engine --release --test scale --no-run` | gagal 1x (bind `usize`), lalu lolos |
| `cargo test -p report-engine --release --test scale` | `ok. 1 passed; 0 failed; 2 ignored` |

Output test cepat:

```
running 3 tests
test one_billion_orders_stay_under_500_mb ... ignored, millions of pages; run manually
test real_database_run_stays_under_budget ... ignored, builds a multi-GB fixture on disk; run manually
test four_gb_phone_has_room_for_the_report ... ok
4 GB phone: report budget 20 MB, hard cap 500 MB, device 4096 MB
test result: ok. 1 passed; 0 failed; 2 ignored; 0 measured; 0 filtered out; finished in 0.00s
```

### 10.2 Host, DB SQLite nyata

Perintah (diulang dengan `REPORT_SCALE_ORDERS` berbeda):

```powershell
$env:REPORT_SCALE_ORDERS = "1000000"
cargo test -p report-engine --release --test scale real_database -- --ignored --nocapture --test-threads=1
```

| # | `REPORT_SCALE_ORDERS` | Hasil | Output |
| --- | --- | --- | --- |
| 1 | 100.000 | lolos | `real-db: orders=100000 pages=200 file_mb=25.1 wall_s=0.56 cpu_s=0.53 cpu_per_order_ns=5312 peak_mb=0.36 early_live_mb=0.00 late_live_mb=0.00 orders_per_s=179386 cores_used=0.95 scanned=100000 product_rows=200` |
| 2 | 1.000.000 | lolos | `real-db: orders=1000000 pages=2000 file_mb=254.7 wall_s=4.46 cpu_s=4.36 cpu_per_order_ns=4359 peak_mb=0.36 ... orders_per_s=224015 cores_used=0.98 scanned=1000000 product_rows=200` |
| 3 | 5.000.000 | lolos | `real-db: orders=5000000 pages=10000 file_mb=1294.2 wall_s=22.61 cpu_s=22.28 cpu_per_order_ns=4456 peak_mb=0.36 ... orders_per_s=221143 cores_used=0.99 scanned=5000000 product_rows=200` |

Total wall termasuk pembuatan fixture: 1,62 dtk / 17,87 dtk / 82,89 dtk.

### 10.3 Host, replay virtual

| # | `REPORT_SCALE_BILLION` | Hasil | Catatan |
| --- | --- | --- | --- |
| 1 | 10.000.000 | **gagal** | `scanned=9972602` dari 10.000.000; panik di `assert_eq!(scanned, orders)`. Penyebab: baris dengan `created_at == NOW` jatuh di luar jendela half-open. Bug fixture, bukan reader |
| 2 | 10.000.000 | lolos | `wall_s=13.75 cpu_s=13.23 cpu_per_order_ns=1323 peak_mb=0.29 early_live_mb=0.10 late_live_mb=0.10 orders_per_s=727009 cores_used=0.96 scanned=10000000 product_rows=200` |
| 3 | 1.000.000.000 | **tidak selesai** | Proses terhenti karena restart sesi pada menit ±24. Log terakhir hanya `test one_billion_orders_stay_under_500_mb ...`. Tidak ada angka yang bisa dikutip |
| 4 | 1.000.000.000 | **tidak selesai** | Percobaan kedua, terhenti lagi karena restart sesi. Sama, tanpa angka |

Proyeksi dari run #2: `1e9 orders on this core would take 22.9 min wall, 22.1 min CPU`.

### 10.4 Perangkat

Perintah:

```powershell
.\gradlew.bat :app:connectedDebugAndroidTest `
  -Pandroid.testInstrumentationRunnerArguments.class=id.warung.monitor.order.ReportScaleDeviceTest `
  -Pandroid.testInstrumentationRunnerArguments.scaleOrders=100000
```

| # | `scaleOrders` | Hasil | Catatan |
| --- | --- | --- | --- |
| 1 | 200.000 | **gagal** (736,3 dtk) | `reader scanned every order expected:<200000> but was:<199999>`. Bug fixture: baris terakhir dibuat tepat di `end_millis`, padahal jendela half-open |
| 2 | 100.000 | **lolos** | Angka lengkap di bawah |
| 3 | 100.000 | **tidak selesai** | Gradle gagal sebelum test jalan karena lock file hasil run sebelumnya (§10.6) |

Output run yang lolos (logcat, tag `ReportScaleDevice`):

```
device: orders=100000 items_per_order=3 file_mb=23.5 rss_before_mb=246.9
cold: rss_before_mb=246.9 rss_after_mb=248.3 hwm_mb=249.3 delta_mb=1.5 wall_ms=28292 cpu_ms=9730 scanned=100000 orders=100000 revenue=1300000000
warm: rss_before_mb=248.3 rss_after_mb=248.4 hwm_mb=249.3 delta_mb=0.0 wall_ms=755 cpu_ms=740 scanned=100000 orders=100000 revenue=1300000000
device-cpu: cold=97300 ns/order, warm=7400 ns/order
```

Assertion yang lolos di run ini: `scanned == 100000`, `order_count == 100000`,
peak proses < 500 MB, delta RSS hangat < 500 MB.

### 10.5 Kegagalan kompilasi yang ditemukan dan diperbaiki

Semua ini terjadi di sesi yang sama, bukan temuan lama:

| # | Gejala | Sebab | Perbaikan |
| --- | --- | --- | --- |
| 1 | `the trait ToSql is not implemented for usize` | `position` (usize) di-bind ke `rusqlite::params!` | cast ke `i64` |
| 2 | `warning: this assertion has a constant value` x2 | `assert!` atas konstanta; clippy `-D warnings` menolaknya | dibungkus `const { assert!(...) }` |
| 3 | `Unresolved reference 'arguments'` | `InstrumentationRegistry` bukan properti instance | `InstrumentationRegistry.getArguments()` |
| 4 | `actual type is 'ULong', but 'Long' was expected` | `orderCount`/`scannedOrders` UniFFI bertipe `UInt`/`ULong` | `.toInt()` / `.toLong()` |
| 5 | `Outer class ... cannot be used as receiver` | helper `report()` di dalam kelas non-inner dipanggil dari `data class` bersarang | helper dipindah ke top-level |

### 10.6 Kegagalan lingkungan (bukan bug kode)

1. **Gradle `resultsDir` tidak terbaca** -
   `Failed to create MD5 hash for file '...\utp.0.log.lck'`. Sisa lock dari run
   yang dibunuh. Test tidak jalan sama sekali; tidak ada hasil yang hilang.
2. **Dua run 1e9 terhenti** oleh restart sesi T3 pada menit ±24, bukan oleh
   assertion, `ABORT` cap, maupun panic Rust.
3. **Satu log nyasar** tertulis ke `rust-core/TEMPscale-1e9.log` karena
   ekspansi `$env:TEMP` di dalam `cmd /c`. File sudah dihapus dan tidak ikut
   commit.

### 10.7 Yang tidak diukur sama sekali

- RSS/PSS host (yang dicatat hanya heap allocator Rust).
- PSS perangkat untuk beban ini (hanya RSS dan VmHWM).
- ABI `armeabi-v7a`.
- Soak berjam-jam.
- HP 4 GB fisik.
- Grafik/trace CPU per fase (hanya total user+system).

### 10.8 Eksekusi ulang macOS Apple Silicon + Android ARM64 + iOS simulator (2026-12-26)

Run ini dilakukan di macOS Apple Silicon dengan emulator Android
`sdk_gphone64_arm64` API 34 (RAM ±6 GB, `/data` bebas ±4,5 GB) dan simulator
iOS iPhone 17 Pro iOS 26.5. Angka Windows/x86_64 di §2 dan §10.1–§10.7 tetap
menjadi bukti historis; angka di bawah adalah lingkungan berbeda.

Versi aplikasi naik dari `23 / 0.2.17` menjadi `24 / 0.2.18` saat build APK
debug + test APK. APK dipasang sebagai update (`adb install -r`) tanpa
uninstall; `firstInstallTime` tetap `2026-12-23 11:05:05`.

Android instrumentation:

| Test | `scaleOrders` | Hasil | Output |
| --- | --- | --- | --- |
| `ReportScaleDeviceTest` | 100.000 | **lolos** (6,687 dtk) | lihat logcat di bawah |
| `ReceiptWallDeviceTest` | — | **lolos** | 4/4 test |
| `EngineAbiTest` | — | **lolos** | 3/3 test |

Logcat `ReportScaleDevice`:

```text
orders=100000 items_per_order=3 file_mb=23.5
cold: rss_before_mb=267.6 rss_after_mb=269.9 hwm_mb=310.6 delta_mb=2.3 wall_ms=257 cpu_ms=250 scanned=100000 orders=100000 revenue=1300000000
warm: rss_before_mb=269.9 rss_after_mb=270.1 hwm_mb=310.6 delta_mb=0.2 wall_ms=246 cpu_ms=240
device-cpu: cold=2500 ns/order, warm=2400 ns/order
```

Hasil ini lebih cepat dari emulator x86_64 Windows (§2.3) karena halaman
fixture sudah hangat dan host/emulator ARM64 berbeda; tetap memenuhi batas
500 MB (`hwm_mb=310.6`, delta RSS hangat 0,2 MB).

Host Rust di macOS:

| Harness | Hasil | Output utama |
| --- | --- | --- |
| `cargo test --release -p report-engine --test hard -- --ignored --test-threads=1` | **lolos** | 5 passed, 0 failed, 62,31 dtk |
| `REPORT_SCALE_ORDERS=1000000 ... real_database` | **lolos** | `orders=1000000 pages=2000 file_mb=254.7 wall_s=2.29 peak_mb=0.36 orders_per_s=437467` |
| `REPORT_SCALE_BILLION=10000000 ... one_billion` | **lolos** | `orders=10000000 pages=20000 wall_s=8.08 peak_mb=0.30`; live hal. 1.000 dan terakhir 0,10 MB |

Catatan: `cpu_s`, `cpu_per_order_ns`, dan `cores_used` tercatat 0,00 di macOS
(keterbatasan pengukuran `getrusage`), jadi angka CPU dari run ini tidak
dipakai. Proyeksi 1e9 dari run virtual: 13,5 menit wall di core ini.

Yang tetap belum diverifikasi: run literal 1e9, HP 4 GB fisik, ABI 32-bit,
soak berjam-jam, dan PSS perangkat. Untuk iOS, hard test Room KMP (50.000
baris × 3 siklus) dan FFI 50.000 panggilan lulus di simulator; rinciannya ada
di `docs/ios-migration-log.md`.

### 10.9 Verifikasi ulang setelah perbaikan test (2026-12-26)

Setelah `EngineListenerPanicTest` dan `DecoderJniTest` diperbaiki, build APK
debug + test APK menaikkan versi dari `24 / 0.2.18` ke `25 / 0.2.19` dan
dipasang sebagai update tanpa uninstall (`firstInstallTime` tetap
`2026-12-23 11:05:05`). Suite instrumentation Android lengkap:

```text
Time: 15.471
OK (14 tests)
```

Tiga test (`DevVideoPipelineTest`, `DeviceInferenceBenchmarkTest`,
`DeviceSoakTest`) tetap assumption-skipped karena model ONNX/video clip belum
didorong; dua test yang sebelumnya gagal kini lulus.

Logcat `ReportScaleDevice` dari run penuh ini:

```text
orders=100000 items_per_order=3 file_mb=23.5 rss_before_mb=280.9
cold: rss_before_mb=280.9 rss_after_mb=282.5 hwm_mb=343.1 delta_mb=1.6 wall_ms=712 cpu_ms=480 scanned=100000 orders=100000 revenue=1300000000
warm: rss_before_mb=282.5 rss_after_mb=282.7 hwm_mb=343.1 delta_mb=0.3 wall_ms=540 cpu_ms=510 scanned=100000 orders=100000 revenue=1300000000
device-cpu: cold=4800 ns/order, warm=5100 ns/order
```

Angka wall/CPU berbeda dari §10.8 karena emulator menjalankan seluruh suite
dalam satu proses; batas 500 MB tetap terpenuhi. Gate unit test Kotlin
seluruh modul: 1312 test, 0 gagal; lint 0 error / 48 warning.
