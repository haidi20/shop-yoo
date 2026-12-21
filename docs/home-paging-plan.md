# Rencana Paging Home dan Riwayat (Batas Kotlin)

Status: **rencana, belum dikerjakan** (ditulis 2026-12-21).

Dokumen ini menjawab satu pertanyaan: kalau DB lokal berisi ratusan ribu sampai
1 juta order, jalur mana yang masih aman di Kotlin dan jalur mana yang harus
tetap di Rust. Kesimpulannya dua baris:

- **Laporan tetap di Rust.** Memindahkan agregasi laporan ke Kotlin tidak
  direkomendasikan, sekalipun memakai chunk.
- **Home dan riwayat justru belum aman hari ini.** Chunking/paging memang
  jawabannya, tetapi di layar itu, bukan di laporan.

Bukti angka laporan ada di `docs/report-scale-simulation.md`. Dokumen ini
melengkapi sisi yang belum pernah diukur: daftar order yang dibaca Kotlin.

## 1. Temuan: Home membaca seluruh tabel

Rantai yang berjalan sekarang:

| Titik | Kode | Masalah |
| --- | --- | --- |
| Query | `OrderDao.observeAll()` = `SELECT * FROM orders ORDER BY updated_at DESC` (`android/core/database/.../OrderDao.kt:22`) | **tanpa `LIMIT`**: seluruh tabel masuk memori |
| Pengumpulan | `repository.observeAll().collectAsState(...)` (`android/feature/order/.../ui/OrderRoute.kt:90`) | satu `List<OrderWithItems>` utuh ditahan di state Compose |
| Statistik | `HomeStats.from(orders, ...)` (`HomeOrdersScreen.kt:78`) | menghitung **semua** order; dipanggil tanpa `remember` sehingga ikut setiap recomposition |
| Grafik | `dailySales` (`HomeStats.kt:56`) | 7 hari × `filter` atas seluruh list = O(7N) per hitung |
| Filter riwayat | `HistoryFilter.apply` (`HistoryFilter.kt:34`) | `filter` + `sortedByDescending` atas seluruh list setiap ganti filter |

Yang **tidak** ada:

- Tidak ada `LIMIT` di query order mana pun.
- Tidak ada pemangkasan order. `DELETE FROM orders` hanya per-id
  (`OrderDao.kt:45`); tabel tumbuh selamanya.
- Tidak ada dependensi Paging di `android/gradle/libs.versions.toml`.

Yang **sudah** mendukung perbaikan (kabar baik):

- `index_orders_updated_at` dan `index_orders_created_at_id` sudah ada
  (`OrderEntity.kt:22`, `:24`), jadi keyset paging tidak butuh index baru.
- `index_order_items_order_id` juga ada (`OrderEntity.kt:79`).

## 2. Kenapa ini bukan masalah laporan

Laporan sudah lepas dari jalur di atas. `summarizeFromDbBounds` hanya mengirim
`dbPath` + dua millis + daftar produk tersembunyi, lalu Rust membaca per
halaman 500 baris, mengagregasi ke akumulator, dan membuang halamannya. Hasil
terukur: heap puncak 0,36 MB untuk 5 juta order, dan tetap 0,10 MB di halaman
ke-1.000 maupun ke-20.000 (`docs/report-scale-simulation.md` §2).

Jadi bila pengguna mengeluh "aplikasi berat setelah setahun", tersangka
utamanya bukan layar Laporan, melainkan Home dan riwayat yang masih memakai
`observeAll`.

## 3. Bisa tidak Kotlin menangani 1 juta order dengan chunk?

Bisa, tetapi hanya bila tiga syarat dipenuhi sekaligus.

| Syarat | Alasan |
| --- | --- |
| **Keyset paging, bukan `OFFSET`** | `LIMIT 500 OFFSET 900000` makin lambat makin dalam karena SQLite tetap menelusuri baris yang dilewati. Keyset (`WHERE (updated_at, id) < (?, ?)`) tetap datar, pola yang sama dipakai Rust di laporan |
| **Agregasi tidak di Kotlin** | total, harian, dan per produk tetap di SQL (`SELECT SUM/COUNT`) atau Rust. Kotlin hanya menampilkan halaman |
| **Jangan `Flow<List<OrderWithItems>>` utuh** | satu list 1 juta order + 3 item per order adalah perkiraan kasar ratusan MB sampai ~1 GB objek JVM. **Ini estimasi, belum diukur** di repo ini |

Syarat ketiga adalah yang paling sering diremehkan: 1 juta `OrderWithItems`
bukan satu array primitive, melainkan jutaan objek dengan header + referensi
list. GC akan bekerja keras walau datanya diproses per chunk, dan itu terasa
sebagai jank, bukan sebagai OOM.

## 4. Kenapa laporan tetap di Rust, bukan dipindah ke Kotlin

Bukan karena "Kotlin tidak sanggup", tetapi karena tiga hal yang bisa
dipertahankan:

1. **Satu sumber aturan.** `MAX_RANGE_DAYS` 366, `MAX_PAGES` 200.000,
   `TRANSACTION_ROW_LIMIT` 200, dan `PRODUCT_GROUP_LIMIT` 5.000 semuanya di
   `rust-core/report-engine/src/db.rs`. Kalau logika laporan diduplikasi di
   Kotlin, cepat atau lambat dua tempat memberi hasil berbeda, dan yang salah
   tidak terlihat.
2. **Sudah terukur, bukan asumsi.** 1 juta order: 4,46 dtk, heap 0,36 MB.
   Versi Kotlin belum punya angka sama sekali.
3. **Tidak ada GC di jalur kritis.** Rust memproses halaman lalu membuangnya
   tanpa siklus GC yang bisa memicu jank saat pengguna membuka laporan.

Chunking di Kotlin untuk laporan hanya akan menghasilkan versi yang lebih
lambat dan lebih rapuh daripada yang sudah ada.

## 5. Pembagian jalur yang disarankan

| Jalur | Penanggung jawab | Status |
| --- | --- | --- |
| Laporan (total, harian, per produk) | Rust read-only | Sudah benar, terukur |
| Import / export | Rust parse + format, Kotlin menulis via Room | Sudah benar, streaming |
| **Home + riwayat (daftar order)** | Kotlin | **Belum aman**: `observeAll` tanpa `LIMIT` |
| Katalog, pembelian | Kotlin | Aman, ukurannya wajar |

## 6. Rencana perbaikan Home dan riwayat

### 6.1 Statistik Home pindah ke SQL

`HomeStats.from(orders)` sekarang menurunkan empat angka dari list penuh.
Semuanya bisa dijawab SQL:

```sql
-- total dan omset (opsional dibatasi rentang yang sama dengan filter layar)
SELECT COUNT(*), COALESCE(SUM(grand_total), 0) FROM orders;

-- pelanggan unik: nomor telepon berbeda + order tanpa nomor
SELECT COUNT(DISTINCT lower(trim(customer_phone)))
FROM orders WHERE trim(customer_phone) <> '';
SELECT COUNT(*) FROM orders WHERE trim(customer_phone) = '';

-- grafik 7 hari: satu query, GROUP BY hari lokal
-- (batas hari dihitung Kotlin dari zona toko, sama seperti rentang laporan)
SELECT created_at, grand_total FROM orders
WHERE created_at >= ? AND created_at < ?;
```

Untuk grafik, 7 hari terakhir biasanya hanya ratusan baris, jadi query rentang
sudah cukup. Bila ternyata padat, agregasi grafik bisa dipindah ke Rust dengan
kontrak yang sama seperti laporan.

### 6.2 Daftar order pakai keyset paging

Dua pilihan, dengan rekomendasi di urutan pertama.

| Opsi | Cara | Kelebihan | Kekurangan |
| --- | --- | --- | --- |
| **A (disarankan)** | Paging 3 (`androidx.paging:paging-runtime` + `paging-compose`) dengan `PagingSource` keyset | bawaan Compose, `load`/`refresh` sudah ditangani, tidak perlu menulis state mesin sendiri | menambah satu dependensi inti (butuh catatan di `docs/`) |
| B | `Flow` manual: `LIMIT 50` + `WHERE (updated_at, id) < (?, ?)`, dipicu saat item terakhir terlihat | tanpa dependensi baru | harus menulis sendiri state loading/end-of-list dan penanganan sisipan baris baru |

Query keyset yang dipakai (memakai index yang sudah ada):

```sql
SELECT * FROM orders
WHERE (updated_at, id) < (:cursorUpdatedAt, :cursorId)
ORDER BY updated_at DESC, id DESC
LIMIT :pageSize;
```

Catatan penting untuk layar riwayat: filter tanggal sebaiknya menjadi bagian
`WHERE` (memakai `index_orders_created_at_id`), bukan `filter` di memori
seperti `HistoryFilter.apply` sekarang. Kalau filter tetap di memori, paging
akan memberi halaman yang setelah difilter bisa kosong, dan pengguna melihat
"tidak ada pesanan" padahal ada.

### 6.3 Tiga hal yang harus dihindari

1. **`OFFSET`** untuk halaman dalam. Terlihat benar di 1.000 baris, menjadi
   lambat di 500.000.
2. **`observeAll()` yang mengembalikan seluruh tabel** dipakai lagi di layar
   baru. Setiap pemakaian baru mengulang masalah yang sama.
3. **Menghitung agregat di Composable.** `HomeStats.from` tanpa `remember`
   sudah contohnya: setiap recomposition menghitung ulang seluruh list.

## 7. Pemangkasan data (opsional, keputusan terpisah)

Selama order disimpan selamanya, DB lokal tumbuh linear. Untuk warung dengan
50 order/hari, 5 tahun ≈ 91.000 order — masih wajar untuk paging. Untuk
volume 1 juta, retensi menjadi keputusan produk, bukan teknis:

- Arsipkan order lama ke file export (CSV/JSONL) lalu hapus dari tabel aktif.
- Atau pertahankan semua dan andalkan rollup (`docs/report-rollup-daily-plan.md`)
  untuk laporan, sementara daftar order dibatasi rentang tampil.

Belum diputuskan. Yang jelas: **jangan** menambah pemangkasan otomatis tanpa
persetujuan, karena menghapus riwayat penjualan adalah keputusan pemilik.

## 8. Cara mengukur sebelum dan sesudah

| Ukuran | Cara | Target |
| --- | --- | --- |
| Puncak heap Home | `Debug.getMemoryInfo`/`Runtime.totalMemory` saat membuka Home pada fixture 1 juta order | turun dari baseline penuh ke < 20 MB |
| Waktu buka Home | waktu sampai frame pertama daftar tampil | tidak tumbuh dengan jumlah order |
| Waktu query halaman | log `SupportSQLiteQuery` atau `EXPLAIN QUERY PLAN` | keyset tetap datar di halaman 1 vs halaman 10.000 |
| Jank | Macrobenchmark `frameTimingMetric` saat scroll | tidak ada frame > 32 ms |

Baseline 1 juta order **belum diukur**. Jangan menulis angka sebelum harness
benar-benar dijalankan; pola pengukuran bisa mengikuti
`rust-core/report-engine/tests/scale.rs` yang sudah ada.

## 9. Tahapan

| Tahap | Isi | Perkiraan |
| --- | --- | --- |
| 0 | Ukur baseline: buka Home dengan fixture 1 juta order, catat heap dan waktu | 1 jam |
| 1 | `HomeStats` dari SQL (COUNT/SUM/DISTINCT + grafik rentang 7 hari) | 2 jam |
| 2 | Riwayat: keyset paging (opsi A atau B) + filter tanggal masuk `WHERE` | 3-4 jam |
| 3 | Test + gate (`:app:testDebugUnitTest`, `:app:lintDebug`) | 1-2 jam |

Tahap 1 saja sudah menghilangkan O(N) terbesar di Home, karena statistik
adalah bagian yang dihitung setiap kali layar dibuka.

## 10. Risiko

- **Sisipan baris baru saat paging.** Order baru dengan `updated_at` lebih
  besar bisa menggeser halaman. Keyset menanganinya lebih baik daripada
  `OFFSET`, tetapi daftar bisa terasa "mundur" bila pengguna sedang scroll
  dalam saat order baru disimpan. Mitigasi: `refresh` saat layar kembali
  fokus, bukan saat scroll.
- **Filter di memori.** Selama filter tanggal masih `HistoryFilter.apply`,
  paging tidak akan benar. Keduanya harus dikerjakan bersamaan.
- **Dependensi baru.** Paging 3 adalah pustaka inti; menambahkannya butuh
  catatan alasan di `docs/` sesuai `AGENTS.md` §3.
