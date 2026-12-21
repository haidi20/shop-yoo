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
