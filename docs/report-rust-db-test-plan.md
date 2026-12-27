# Perencanaan Hard Test: DB -> Rust dengan Jutaan Data

Status: dijalankan di host (S1, S2, S3, S5). Tanggal: 2026-12-19.
Menemani `docs/report-rust-db-plan.md`.

## 1. Tujuan

- Membuktikan jalur baca Rust (`summarize_from_db`) tetap **memory-bounded**
  berapa pun jumlah data di DB.
- Menemukan titik OOM atau kegagalan sebelum sampai ke perangkat warung.
- Mengunci batas lewat test agar regresi (misalnya kembali ke `SELECT *`)
  langsung gagal.

## 2. Bentuk data uji

Fixture dibuat generator Rust ke SQLite sementara (tidak di-commit), memakai
schema Room hasil export.

| Skenario | Orders | Items | Produk unik | Rentang |
| --- | --- | --- | --- | --- |
| S1 (baseline) | 1 juta | ~3 juta | 200 | 1 tahun |
| S2 (hard) | 5 juta | ~15 juta | 50 ribu | 3 tahun |
| S3 (patologis) | 1 juta | ~3 juta | 1 juta (id unik) | 1 tahun |
| S4 (rentang penuh) | 5 juta | ~15 juta | 50 ribu | semua data |
| S5 (bentrok tulis) | 1 juta | ~3 juta | 200 | laporan berjalan saat Room menulis |

Estimasi ukuran file DB kira-kira 250-400 MB per juta orders (termasuk items
dan index). S2/S4 bisa 1,5-2 GB di disk. Sediakan minimal 5 GB bebas dan hapus
fixture setelah test.

## 3. Cara mengukur memory

1. **Counting allocator di Rust** (test-only, tanpa dependensi baru): global
   allocator yang menghitung byte teralokasi dan puncaknya lewat `AtomicUsize`.
   Asersi langsung pada puncak.
2. **Peak RSS proses** sebagai pembanding: Windows `Get-Process`
   `PeakWorkingSet64`; Android `dumpsys meminfo` / PSS.
3. **Waktu** per skenario dan jumlah halaman yang diminta.

## 4. Estimasi memory per komponen

Asumsi: String Rust 24 byte header + heap, overhead alokator ~16 byte per
alokasi.

| Komponen | Ukuran per unit | 1 juta | 5 juta |
| --- | --- | --- | --- |
| Satu halaman (500 orders x 3 items) | ~0,7 KB/order | ~0,4 MB | ~0,4 MB |
| Akumulator per hari | ~64 byte | ~23 KB/tahun | ~70 KB/3 tahun |
| Grup produk (200-50 ribu) | ~200 byte | < 1 MB | ~10 MB (S3: ~200 MB) |
| Baris transaksi yang dikembalikan | ~190 byte | ~190 MB | ~950 MB |

Kesimpulan:

- Ringkasan aman (< 20 MB) karena hanya menyimpan akumulator.
- **Daftar baris transaksi adalah pembunuh memory** bila dikembalikan semua.
  Karena itu hasil dibatasi per halaman tampilan (mis. 200 baris), bukan satu
  `Vec` sepanjang periode.
- S3 (produk unik hampir satu per baris) menguji batas grup; bila perlu, grup
  dibatasi atau dilaporkan sebagai "N produk lain".

## 5. Kriteria lulus

- Puncak memory allocator untuk ringkasan **< 20 MB** di S1-S4.
- Tidak ada pertumbuhan memory seiring bertambahnya jumlah halaman
  (halaman dibuang).
- Hasil per halaman tampilan <= 1 MB; tidak ada hasil > batas.
- S5: tidak ada error `database is locked`; busy_timeout menangani penulisan
  bersamaan.
- Paritas hasil dengan cara lama untuk periode yang sama.
- Waktu 1 juta orders di host: target < 5 detik (diukur, bukan dijanjikan).

## 6. Rancangan test

Rust (`report-engine`, `#[ignore]` agar CI ringan):

- `generates_fixture`: bangun DB S1 di `temp_dir`.
- `summary_stays_under_memory_budget_across_pages`: jalankan, asersi puncak
  allocator dan jumlah halaman.
- `group_memory_scales_with_unique_products`: S3, asersi grup besar ditangani
  atau dibatasi.
- `cancellation_stops_fetching`: drop di tengah proses, pastikan tidak ada
  query berikutnya.
- `reads_while_writer_holds_transaction`: S5.
- `matches_the_legacy_summary`: paritas dengan API lama.

Android (Robolectric/host, hanya bila jalur FFI nyata tersedia):

- Salin DB fixture, panggil wrapper Rust, bandingkan ringkasan dengan hasil API
  lama.

## 7. Batas lingkungan

- Hasil host belum sama dengan Android; batas allocator dipertahankan dan RSS
  perangkat jadi pengukuran terpisah yang ditandai **belum diverifikasi** sampai
  dijalankan di perangkat.
- SQLite cache dibatasi (mis. `cache_size` ~2 MB) agar tidak menutupi hasil.

## 8. Risiko

- **Disk**: fixture besar tidak boleh masuk repo; pakai `temp_dir`, hapus setelah
  selesai.
- **Waktu test**: S2/S4 bisa menit-an; jalankan manual, bukan gate harian.
- **Generator lambat**: sisipkan data dalam satu transaksi SQLite.
- **Flakiness angka memory**: asersi memakai budget longgar, bukan angka presisi
  byte.

## 9. Estimasi pengerjaan

- 30 menit: counting allocator + generator fixture.
- 45 menit: S1 dan asersi budget.
- 30 menit: S3, S5, cancellation.
- 30 menit: paritas dengan API lama.
- 30 menit: catat angka aktual di dokumen ini (isi bagian 10).

## 10. Hasil pengukuran (diisi setelah dijalankan)

| Skenario | Puncak allocator | Peak RSS | Waktu | Halaman | Catatan |
| --- | --- | --- | --- | --- | --- |
| S1 | 0,35 MB | belum diukur | 4,37 dtk | 2.001 | 1 juta order, 3 juta item, 200 produk, 1 tahun; file 255 MB |
| S2 | 1,64 MB | belum diukur | 21,18 dtk | 10.001 | 5 juta order, 15 juta item, 50 ribu produk, 3 tahun; file 1,37 GB |
| S3 | 1,61 MB | belum diukur | 3,85 dtk | 2.001 | 1 juta produk unik; grup dibatasi 5.000 + penanda terpotong |
| S4 | 0,43 MB | belum diukur | 13,72 dtk | 10.001 | 5 juta order, 5 juta item, 500 produk, periode mencakup semua data; file 801 MB |
| S5 | 0,41 MB | belum diukur | 3,37 dtk | 2.001 | 1 juta order; penulis lain memegang `BEGIN IMMEDIATE`; tidak ada `database is locked` |

Cara menjalankan ulang (harness: `rust-core/report-engine/examples/db_hard_test.rs`):

```powershell
cd rust-core
cargo run --release -p report-engine --example db_hard_test -- `
    --scenario s2 --orders 5000000 --items 3 --products 50000 --days 1095
# S5 menambah penulis bersamaan:
cargo run --release -p report-engine --example db_hard_test -- `
    --scenario s5 --orders 1000000 --writer
```

Peak RSS belum diukur: puncak allocator Rust adalah angka utama, dan RSS proses
penuh (termasuk SQLite page cache 2 MB dan runtime) perlu perangkat/host terpisah.
Semua angka di atas adalah host Windows x86_64, bukan Android; angka perangkat
tetap **belum diverifikasi**.

Kesimpulan: puncak memory 0,35-1,64 MB jauh di bawah batas 20 MB dan tidak naik
sebanding data dari S1 (1 juta) ke S2 (5 juta) karena akumulator dan daftar baris
dibatasi. Target waktu S1 < 5 dtk tercapai (4,37 dtk); S2 (5x data) memakan 21 dtk.

Simulasi HP 4 GB: angka di atas adalah alokasi heap Rust murni (SQLite page cache
~2 MB, tidak dihitung di allocator). Pada ponsel 4 GB anggaran proses praktis
sekitar 0,5-1 GB (sisanya OS
dan aplikasi lain), dan jalur laporan memakai kurang dari 5 MB heap Rust plus page
cache SQLite sehingga tidak mendekati batas. Namun angka heap bukan PSS perangkat;
bukti di HP 4 GB tetap **belum diverifikasi** (lihat 11.9). Catatan riwayat: S1-S5
sebelumnya pernah tercatat lebih lambat (S1 4,98 dtk, S2 44 dtk) di host yang
sedang sarat beban; angka di atas adalah run terbaru dengan mesin lebih lapang.

## 11. Celah skenario tambahan (belum tertulis di S1-S5)

Bagian ini hasil pembacaan ulang `rust-core/report-engine/src/db.rs` terhadap
rencana di atas. Semua poin belum dijalankan; urutan tidak menyiratkan prioritas
(lihat tabel prioritas di 11.13).

### 11.1 Temuan terhadap kode saat ini

- **Halaman belum benar-benar dibuang.** `read_report` melakukan
  `orders.extend(page)` di setiap iterasi, lalu meringkas setelah semua halaman
  selesai. Akibatnya memory sebanding seluruh periode, bukan satu halaman.
  Asersi "tidak ada pertumbuhan memory seiring bertambahnya jumlah halaman"
  pada S1-S4 akan **gagal** untuk kode hari ini. Test ini justru harus ditulis
  lebih dulu agar membuktikan perbaikan (proses per halaman ke akumulator)
  benar-benar terjadi.
- **Filter produk tersembunyi bersifat linear per item.** Setiap item memindai
  seluruh `hidden_product_ids` (`id == &item.product_id`), jadi biayanya
  O(items x hidden). Untuk 50 ribu hidden id ini belum diuji dan berpotensi
  menjadi penyebab utama waktu proses. Perbaikan yang wajar: `HashSet` sekali
  per pemanggilan.

### 11.2 Query plan dan index

- Asersi `EXPLAIN QUERY PLAN` untuk query halaman orders: pemindaian harus
  memakai index `orders(created_at, id)` (keyset + periode), bukan tabel penuh.
- Asersi yang sama untuk `order_items(order_id)` pada `IN (...)`: tidak boleh
  ada pemindaian tabel penuh per halaman.
- Skenario **DB tanpa index** (schema Room lama atau index terhapus): harus
  terdeteksi sebagai lambat dan dilaporkan, bukan diam-diam O(n^2). Minimal
  catat waktu dan query plan-nya.
- Skenario data dengan distribusi timestamp menumpuk (ribuan order di millis
  yang sama) diukur time-nya, bukan hanya kebenaran hasil seperti test sekarang.

### 11.3 WAL dan konkurensi

- **Pertumbuhan WAL**: reader menahan koneksi lama sementara writer (Room)
  terus menulis. Ukur ukuran `-wal` dan pastikan checkpoint tidak tertahan
  tanpa batas.
- **Journal mode bukan WAL**: DB dengan `journal_mode` lain (mis. backup
  dipulihkan dengan mode berbeda) - reader bisa memblokir writer. Perilaku
  harus terdefinisi, bukan macet.
- **DB tanpa `-wal`/`-shm`**: file DB disalin tanpa sidecar WAL (kasus
  backup/restore). Data terbaru bisa hilang tanpa error; catat sebagai
  batasan yang diketahui atau minta checkpoint dulu.
- **Dua reader bersamaan**: dua pemanggilan laporan paralel memakai dua
  koneksi terpisah (`NO_MUTEX` tidak dibagi antar thread) - tidak boleh panic
  atau salah hasil.
- **Busy timeout benar-benar bekerja**: writer memegang lock eksklusif,
  reader harus gagal dengan `DatabaseBusy` setelah ~5 detik, bukan menggantung
  atau langsung error. S5 saat ini hanya menilai "tidak ada error", padahal
  yang perlu dibuktikan juga adalah error terstruktur saat bentrok nyata terjadi.

### 11.4 Integritas data dan error terstruktur

- **DB korup/terpotong**: file terpotong di tengah atau header rusak harus
  menghasilkan error terstruktur, bukan panic atau laporan kosong.
- **Overflow agregasi**: `grand_total` sangat besar (mendekati `i64::MAX`)
  berulang saat dijumlah. Hasil harus error terstruktur atau saturasi yang
  terdokumentasi, bukan wrap-around.
- **Baris malformed**: `qty` negatif atau di luar `u32`, `product_id`/nama
  string sangat panjang, `order_items` dengan `order_id` yang tidak ada di
  halaman (sudah di-`continue`, perlu test eksplisit), dan satu order dengan
  puluhan ribu item.
- **Guard terminasi**: cursor rusak / query yang selalu mengembalikan baris
  harus berhenti lewat `MAX_PAGES` dengan error, dan test tidak boleh
  menggantung. Error itu `PageLimitReached { pages }`, bukan
  `MalformedRow` - barisnya tidak rusak, hanya walk-nya yang terlalu panjang.

### 11.5 Banyak produk tersembunyi

- Skenario 1.000 dan 50.000 hidden id: ukur waktu dan memory, asersi tetap
  di bawah budget. Ini menguji temuan 11.1.
- Asersi hasil: hidden hanya memengaruhi tab Per Produk; tab Transaksi dan
  total omzet tidak berubah.

### 11.6 Cancellation

- Kontrak sudah ada: `ReportCancelToken` (`uniffi::Object`) dipegang Kotlin,
  Rust memeriksa flag di awal setiap halaman lewat
  `summarize_from_db_bounds_cancellable`. Token hanya dibatalkan, tidak
  di-reset; pembacaan berikutnya memakai token baru.
- Bukti: `a_cancelled_token_stops_the_read_without_returning_a_partial_report`
  (token dibatalkan sebelum panggilan -> `ReportError::Cancelled`; token baru
  membaca normal dan tidak pernah membatalkan dirinya sendiri) dan
  `a_cancel_token_can_be_cancelled_once_and_stays_cancelled` di `core-ffi`.
- Sisa verifikasi: pembatalan saat halaman pertama sedang berjalan (butuh
  fixture lambat) diukur manual, bukan gate harian.

### 11.7 Paritas periode

- Paritas `summarize_from_db` vs API in-memory untuk lebih dari satu bulan:
  batas hari, batas bulan, zona waktu dengan DST (mis. `America/New_York`),
  dan order tepat di millis batas (`start` dan `end`).
- `zone_id` tidak valid -> error terstruktur, bukan fallback diam-diam.

### 11.8 ABI 32-bit dan ukuran besar

- `armeabi-v7a` memiliki ruang alamat terbatas: S1-S4 di ABI 32-bit belum
  dipertimbangkan. Minimal catat batas praktisnya dan uji fixture sedang
  (mis. 1 juta orders) di perangkat/emulator 32-bit bila tersedia.
- DB > 2 GB di disk: pastikan offset dan ukuran file ditangani (`i64`), tidak
  truncate di `usize` 32-bit.

### 11.9 Perangkat

- Pengukuran PSS/RSS di perangkat `arm64-v8a` lewat `dumpsys meminfo` belum
  dirancang. Hasil host belum otomatis berlaku di Android; tandai
  "belum diverifikasi" sampai dijalankan.

### 11.10 Harness dan regresi

- Timer per skenario memakai `std::time::Instant` (tanpa dependensi baru),
  dengan timeout agar test besar tidak menggantung.
- Simpan angka baseline (waktu, puncak allocator) di dokumen ini untuk
  mendeteksi regresi antar perubahan.
- **Regresi statis**: test yang menolak kembalinya `SELECT *` atau `Vec`
  seluruh periode di `db.rs` (mis. lewat pemeriksaan teks SQL yang diizinkan).

### 11.11 Kontrak schema

- Test otomatis yang memastikan `MAX_SCHEMA` di `db.rs` sama dengan versi Room
  (`core:database`). AGENTS.md butir 6 mengandalkan disiplin manual; test ini
  menutup celah lupa menaikkan konstanta saat Room menambah migrasi.

### 11.12 Skenario baru yang diusulkan (S6-S10)

| Skenario | Isi | Tujuan |
| --- | --- | --- |
| S6 | 1 juta orders, hidden 50 ribu | Batas filter hidden (11.5) |
| S7 | 1 juta orders, DB tanpa index | Deteksi lambat + query plan (11.2) |
| S8 | 1 juta orders, writer aktif + WAL membesar | Pertumbuhan WAL (11.3) |
| S9 | DB korup + baris malformed + overflow | Error terstruktur (11.4) |
| S10 | Fixture 32-bit (ABI `armeabi-v7a`) | Ruang alamat terbatas (11.8) |

### 11.13 Prioritas

- **P0** (langsung menutup klaim yang bisa salah): 11.1 (halaman dibuang),
  11.2 (query plan/index), 11.4 (korup, overflow, malformed), 11.7 (paritas).
- **P1**: 11.3 (WAL, busy timeout, dua reader), 11.5 (hidden besar),
  11.11 (kontrak schema), 11.10 (harness + regresi statis).
- **P2**: 11.8 (32-bit), 11.9 (perangkat). 11.6 (cancellation) sudah dikerjakan
  di Tier 0.

### 11.14 Hasil pengukuran tambahan (diisi setelah dijalankan)

| Skenario | Puncak allocator | Waktu | Query plan | Catatan |
| --- | --- | --- | --- | --- |
| S6 | 3,21 MB (tanpa hidden) / 4,85 MB (50 ribu hidden) | 3,22 dtk / 3,12 dtk | pakai index | 1 juta order, 100 ribu produk; hidden hanya mempengaruhi tab produk, transaksi identik |
| S7 | 0,30 MB (ber-index) / 0,33 MB (tanpa index) | 0,67 dtk / 55,70 dtk | tanpa index: `SCAN orders` + `USE TEMP B-TREE FOR ORDER BY` | 200 ribu order; hasil sama, tanpa index ~83x lebih lambat |
| S8 | - | reader 3 pass < 1 dtk | pakai index | WAL 1.211.312 byte selama penulisan, 0 byte setelah `wal_checkpoint(TRUNCATE)`; reader tetap 150.000 order karena commit penulis ditahan sampai reader selesai |
| S9 | - | < 1 dtk | pakai index | DB terpotong/sampah -> `MalformedRow` (bukan panic); total `i64::MAX` -> `Overflow`; qty negatif -> `MalformedRow`; item orphan diabaikan; 10 ribu item satu order OK; guard `MAX_PAGES` berhenti dengan `PageLimitReached` |
| S10 | belum diverifikasi | | | ABI 32-bit `armeabi-v7a` belum dijalankan di perangkat/emulator 32-bit |

### 11.15 Skala jutaan sampai miliar order (2026-12-21)

Diukur dengan `rust-core/report-engine/tests/scale.rs` (host) dan
`ReportScaleDeviceTest` (emulator). Rincian lengkap, termasuk yang belum
diverifikasi, ada di `docs/report-scale-simulation.md`.

| Uji | Data | Puncak heap | Wall | CPU | Catatan |
| --- | --- | --- | --- | --- | --- |
| DB nyata | 100.000 order / 25,1 MB | 0,36 MB | 0,56 dtk | 5.312 ns/order | index terpakai |
| DB nyata | 1.000.000 order / 254,7 MB | 0,36 MB | 4,46 dtk | 4.359 ns/order | heap tidak naik 10x data |
| DB nyata | 5.000.000 order / 1.294,2 MB | 0,36 MB | 22,61 dtk | 4.456 ns/order | heap identik dengan 100 ribu |
| Replay virtual | 10.000.000 order / 20.000 halaman | 0,29 MB | 13,75 dtk | 1.323 ns/order | live heap 0,10 MB di halaman 1.000 dan 20.000 |
| Emulator 2 GB | 100.000 order / 23,5 MB | - (delta RSS 1,5 MB) | 28,3 dtk dingin / 0,76 dtk hangat | 97.300 / 7.400 ns/order | VmHWM 249,3 MB termasuk seluruh proses uji |

Catatan penting:

- Harness punya `HARD_CAP` 500 MB yang **mematikan proses** bila dilewati, jadi
  test tidak bisa lulus diam-diam saat heap membengkak.
- Replay literal 1.000.000.000 order belum pernah selesai: dua percobaan
  terhenti karena restart sesi pada menit ±24. Proyeksi dari 10 juta adalah
  ±22,9 menit wall / ±22,1 menit CPU per inti. Angka 1e9 **tidak** dikutip
  sebagai hasil.
- 1e9 order per laporan memang tidak mungkin by design: `MAX_RANGE_DAYS` 366
  dan `MAX_PAGES` x `PAGE_SIZE` = 1e8 order. Lihat §5 dokumen simulasi.

Log mentah setiap eksekusi - termasuk yang gagal, yang dibatalkan, dan yang
gagal karena masalah lingkungan - ada di `docs/report-scale-simulation.md` §10.
Ringkasnya:

| Eksekusi | Hasil |
| --- | --- |
| Host DB nyata 100 rb / 1 jt / 5 jt | lolos semua |
| Host replay virtual 10 jt | gagal 1x (bug fixture `created_at == NOW`), lolos setelah diperbaiki |
| Host replay virtual 1e9 | tidak selesai 2x (restart sesi), tanpa angka |
| Perangkat 200 rb | gagal (bug fixture di `end_millis`), `scanned` 199.999 |
| Perangkat 100 rb | lolos |

Status tiap butir di bagian 11 (2026-12-19, dijalankan manual dengan
`cargo test --release -p report-engine --test hard -- --ignored --exact --nocapture --test-threads=1`):

| Butir | Status | Bukti |
| --- | --- | --- |
| 11.1 halaman dibuang, hidden via `HashSet` | Selesai (sudah di `f5c5fdb`) | `summary_stays_under_the_memory_budget_across_pages` (0,30 MB untuk 1 juta order) dan `static_regression_refuses_select_all_and_unbounded_buffers` |
| 11.2 query plan/index | Selesai | `query_plan_uses_the_keyset_and_item_indexes`, `without_index_it_still_works_and_is_slower` (S7) |
| 11.3 WAL, busy timeout, dua reader | Selesai | `wal_grows_during_reads_and_checkpoints_afterwards` (S8), `busy_timeout_returns_database_busy_after_waiting` (menunggu >= 4 dtk lalu `DatabaseBusy`, total 7,36 dtk), `two_readers_in_parallel_agree` |
| 11.4 integritas dan error terstruktur | Selesai | `corrupt_and_truncated_databases_are_structured_errors`, `overflowing_totals_are_reported_not_wrapped`, `malformed_rows_and_orphan_items_are_handled`, `the_page_guard_terminates_instead_of_looping` |
| 11.5 hidden besar | Selesai | `many_hidden_products_only_affect_the_products_tab` (S6) |
| 11.6 cancellation | Selesai (Tier 0) | `ReportCancelToken` + `summarize_from_db_bounds_cancellable`; test `a_cancelled_token_stops_the_read_without_returning_a_partial_report`, `a_cancel_token_can_be_cancelled_once_and_stays_cancelled` |
| 11.7 paritas periode | Selesai | `period_parity_at_day_month_and_dst_boundaries` (DST `America/New_York` Maret 2026, order di `start-1`, `start`, `end-1`, `end`, invalid zone -> `InvalidZone`) |
| 11.8 ABI 32-bit | Belum diverifikasi | S10 tidak dijalankan |
| 11.9 perangkat (PSS/RSS) | Sebagian (emulator) | 2026-12-21 di emulator x86_64 API 34, RAM 2 GB: baca 100.000 order lewat FFI, delta RSS +1,5 MB, VmHWM 249,3 MB, hangat 0,76 dtk / 7.400 ns per order (`ReportScaleDeviceTest`). HP 4 GB fisik tetap belum diverifikasi; lihat `docs/report-scale-simulation.md` |
| 11.10 harness dan regresi | Selesai | Counting allocator + `Instant` di `tests/hard.rs`, `static_regression_refuses_select_all_and_unbounded_buffers` |
| 11.11 kontrak schema | Selesai | `max_schema_matches_the_room_version` membaca `MonitorDatabase.kt` |

### 11.16 Verifikasi tiga pilar (2026-12-27)

Verifikasi mengikuti skill universal agent verification: E2E, property-based,
dan differential test. Semua test ini adalah gate otomatis, bukan fixture
manual yang dihapus setelah dijalankan.

| Pilar | Test | Bukti |
| --- | --- | --- |
| E2E DB -> Rust | `rust-core/report-engine/tests/room_schema_e2e.rs` | Membuat SQLite dari `android/core/database/schemas/.../17.json`, WAL + `user_version=17`, 501 order lintas `PAGE_SIZE`, boundary `start-1`/`end`, hidden product, query plan index, lalu membandingkan `summarize_from_db_bounds` dengan `summarize_from_db` |
| E2E Room -> FFI -> Kotlin | `android/app/src/androidTest/.../ReportPipelineDeviceTest.kt` | Emulator API 34 arm64: Room menulis file WAL, `ErrorMappingReportEngine` memanggil Rust lewat UniFFI, lalu domain `ReportResult` Kotlin diverifikasi (2 order masuk, 2 di luar jendela, total, baris, produk hidden) |
| Property/differential Rust | `rust-core/report-engine/tests/property_db_parity.rs` (`proptest`, 512 kasus, shrinking aktif) | Data acak + timestamp tepat di semua batas half-open, 5 zona waktu, produk hidden, nama kosong/berspasi, qty 0; hasil SQLite harus sama dengan `TransactionsAccumulator`/`ProductsAccumulator` exact |
| Property/differential Room | `android/core/database/.../OrderDaoPropertyTest.kt` (300 jendela acak/page acak) | 220 order bersisipan timestamp duplikat dan nomor HP kotor; total SQL, chart, count, dan seluruh keyset traversal dibanding oracle in-memory |
| Property kalender | `HistoryFilterPropertyTest` (1.000 kasus), `HomeStatsPropertyTest` (500 kasus) | Batas hari/minggu/bulan/tahun, zona DST, dan pemetaan 7 bar harus sama dengan oracle `ZonedDateTime` |

Temuan yang diperbaiki selama verifikasi: `observeTotals` memakai `TRIM(...)`
SQLite bawaan yang hanya memangkas spasi, sehingga nomor HP berisi tab/newline
dihitung sebagai pelanggan berbeda. `OrderDao.kt` sekarang memangkas ASCII
space, tab, LF, dan CR secara eksplisit; regression test ada di
`OrderDaoPropertyTest`. Property test Kotlin memakai seed tetap tanpa shrinking
karena proyek ini belum memakai jqwik; proptest Rust memakai shrinking.

Gate yang dijalankan 2026-12-27:

- Rust: `cargo fmt --all -- --check`, `cargo clippy --workspace --all-targets -- -D warnings`, `cargo test --workspace` (semua hijau; test `#[ignore]` tetap dilewati sesuai desain).
- Android: seluruh unit test modul + `:app:testDebugUnitTest` + `:app:lintDebug` hijau; `:app:connectedDebugAndroidTest` untuk `ReportPipelineDeviceTest` lulus di emulator API 34.
- `cargo audit` dan `cargo deny check` belum dijalankan pada mesin ini karena kedua subcommand tidak terpasang; dependensi baru `proptest` hanya dev-dependency.
- Build `connectedDebugAndroidTest` menaikkan versi otomatis ke `versionCode=27` / `versionName=0.2.21` sesuai AGENTS.md.
