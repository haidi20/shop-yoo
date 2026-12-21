# Rencana Rollup Harian untuk Laporan (Tier 1)

Status: **rencana, belum dikerjakan**. Tier 0 (cap rentang, pembatalan,
satu pass dua tab) sudah ada di kode; lihat `docs/report-rust-db-plan.md`.

## 1. Masalah yang diselesaikan

Jalur sekarang (`orders` -> Rust read-only -> akumulator) sudah hemat memory,
tetapi biayanya **linear terhadap jumlah baris**: 1 juta order butuh 4,37 dtk
dan 5 juta order 21,18 dtk (angka terukur di
`docs/report-rust-db-test-plan.md` §10). Selama rentang tetap dibatasi 366
hari, itu wajar. Begitu aplikasi dipakai bertahun-tahun dan pemilik ingin
"total 3 tahun", laporan berubah menjadi ekspor tabel penuh.

Rollup harian memindahkan biaya baca dari "satu baris per pesanan" menjadi
"satu baris per hari", sehingga 5 tahun hanya ~1.825 baris.

## 2. Batasan yang tidak boleh dilanggar

- **Room tetap satu-satunya penulis.** Tabel rollup dibuat dan diisi lewat
  Room, bukan Rust. Rust hanya `SELECT`.
- Rollup ditulis **di transaksi yang sama** dengan `insert`/`replace`/
  `delete` pesanan, supaya tidak ada jendela di mana pesanan tersimpan tetapi
  rollup belum (atau sebaliknya).
- Tidak mengubah perilaku tab yang sudah ada bila rollup belum siap: bila
  rollup tidak ada/kosong, laporan jatuh ke jalur baris mentah yang sekarang.
- Index dan kolom laporan yang sekarang (`orders(created_at, id)`,
  `order_items(order_id)`) tetap dipertahankan untuk drill-down dan untuk
  pembangunan ulang rollup.

## 3. Model data

### 3.1 Bucket transaksi (wajib)

```sql
CREATE TABLE report_day (
    zone_id     TEXT    NOT NULL,  -- zona saat bucket dihitung
    day_epoch   INTEGER NOT NULL,  -- hari lokal, epoch day (bukan millis)
    order_count INTEGER NOT NULL,
    revenue     INTEGER NOT NULL,
    PRIMARY KEY (zone_id, day_epoch)
);
```

1825 baris untuk 5 tahun (1 zona). Cukup untuk total, jumlah transaksi, dan
grafik harian.

### 3.2 Bucket produk (opsional, Tahap 2)

Tab Per Produk butuh qty dan omzet per produk pada rentang bebas. Resolusi
**harian** per produk terlalu mahal (365 x 5.000 produk = 1,8 juta baris per
tahun), jadi pakai **bulanan**:

```sql
CREATE TABLE report_product_month (
    zone_id    TEXT    NOT NULL,
    month_epoch INTEGER NOT NULL,  -- bulan lokal, mis. 2026-12 -> 202612
    product_key TEXT   NOT NULL,   -- product_id, atau nama snapshot bila kosong
    name        TEXT   NOT NULL,   -- snapshot terakhir untuk label
    badge_label TEXT   NOT NULL,
    qty         INTEGER NOT NULL,
    revenue     INTEGER NOT NULL,
    PRIMARY KEY (zone_id, month_epoch, product_key)
);
```

5 tahun x 12 bulan x 5.000 produk = 300 ribu baris; masih wajar. Batas
`PRODUCT_GROUP_LIMIT` (5.000) tetap berlaku saat membaca.

### 3.3 Pembacaan rentang bebas

Untuk rentang `start..end`:

1. Bulan penuh di tengah -> baca `report_product_month` (maks. 60 baris per
   produk-tahun).
2. Hari di bulan awal/akhir -> baca baris mentah `orders`/`order_items`
   **hanya untuk ≤ 2 bulan pinggir** (maks. 62 hari), dengan query yang sudah
   ada.
3. Total transaksi/harian -> `report_day` (maks. 1.825 baris untuk 5 tahun).

Drill-down daftar transaksi tetap memakai baris mentah dengan
`TRANSACTION_ROW_LIMIT` (200 baris) — bukan seluruh rentang.

## 4. Keputusan terbuka: zona waktu

Ini **jebakan utama** dan sengaja belum diputuskan:

- `orders.created_at` adalah UTC millis, sedangkan "hari" laporan memakai
  zona toko (`store_settings.time_zone`) yang **bisa diubah pemilik**.
- Bila rollup menyimpan `day_epoch` hasil konversi zona lama, lalu pemilik
  mengganti zona, bucket jadi salah tanpa gejala yang terlihat.

Pilihan:

| Opsi | Cara kerja | Biaya | Risiko |
| --- | --- | --- | --- |
| A (disarankan) | Simpan `zone_id` di bucket; saat zona berubah, bangun ulang rollup | Rebuild sekali per ganti zona; 1 juta order ~ hitungan detik di background | Perlu progress/status rebuild dan penanda "rollup sedang dibangun" |
| B | Bucket per UTC, konversi saat baca | Tidak perlu rebuild | Hari lokal tidak bisa dijumlahkan benar (offset berbeda per musim DST untuk zona non-tropis) |
| C | Bucket per beberapa zona | Mahal, jarang dipakai | Storage berlipat |

**Keputusan yang diminta sebelum Tahap 1 dikerjakan:** pilih A, dan
tetapkan bahwa laporan memakai rollup hanya bila `zone_id` bucket sama dengan
zona toko saat ini; kalau berbeda, jatuh ke baris mentah sampai rebuild
selesai.

## 5. Titik tulis di Room

`OrderDao` sekarang sudah `@Transaction` pada `insert`, `replace`, `delete`,
dan `upsertImported`. Rollup ditambahkan di dalam transaksi yang sama:

| Operasi | Perubahan bucket |
| --- | --- |
| `insert` | `+1` order, `+grand_total` di `report_day`; `+qty`, `+qty*price` per produk di `report_product_month` |
| `replace` (edit) | kurangi nilai lama, tambah nilai baru (bila `created_at` berubah, dua hari berbeda) |
| `delete` | kurangi nilai lama |
| `upsertImported` | sama dengan `insert`/`replace` per baris batch |

Implementasi: `ReportRollupDao` dengan statement `INSERT ... ON CONFLICT DO
UPDATE ... SET order_count = order_count + ?`, dipanggil dari
`OrderRepository` **di dalam** transaksi yang sama, bukan dari UI.

## 6. Migrasi dan backfill

1. Room naik ke versi 18; tambah dua tabel di atas (migrasi otomatis Room
   atau SQL eksplisit, schema diekspor).
2. Naikkan `MAX_SCHEMA` di `rust-core/report-engine/src/db.rs` pada task yang
   sama (aturan `AGENTS.md` §4 butir 6).
3. Backfill dari `orders` berjalan sekali setelah migrasi, **bertahap**
   (mis. 50 ribu order per batch) memakai `WorkManager`, supaya 1 juta order
   tidak memblokir pembukaan aplikasi. Selama backfill berjalan, laporan
   memakai jalur baris mentah.
4. Tandai status `rollup_ready` (mis. di `device_settings` atau tabel meta
   kecil) agar UI bisa memilih jalur tanpa menebak.

## 7. Kontrak Rust

```rust
// Baru: total dari rollup + drill-down baris mentah.
fn summarize_from_rollup(
    db_path: String,
    bounds: PeriodBounds,
    hidden_product_ids: Vec<String>,
    cancel: Arc<ReportCancelToken>,
) -> Result<ReportResult, ReportError>;
```

- Rust memilih jalur sendiri: bila `report_day` punya baris untuk `zone_id`
  ini dan menutup seluruh rentang, pakai rollup; selain itu baris mentah.
- `scanned_orders` diisi dari `SUM(order_count)`, bukan hitungan baris.
- Pembatalan tetap berlaku (cek per halaman drill-down).
- `MAX_RANGE_DAYS` tetap dipakai untuk drill-down; untuk total, rentang
  panjang boleh **hanya** bila rollup lengkap. Ini keputusan terbuka kedua:
  apakah cap 366 hari dilonggarkan untuk total saja.

## 8. Test yang harus ada

| Test | Isi |
| --- | --- |
| Paritas rollup vs mentah | Untuk 200 rentang acak (1 hari..3 tahun), total dari rollup == hasil scan mentah pada fixture yang sama |
| Idempotensi tulis | `insert` dua kali (upsert) tidak menggandakan bucket |
| Edit dan hapus | Ubah `grand_total`/`created_at`, hapus order -> bucket kembali ke nilai sebelum insert |
| Zona berubah | Ganti `zone_id`, rollup lama tidak dipakai; setelah rebuild hasilnya sama dengan scan mentah di zona baru |
| Backfill terputus | Hentikan di tengah batch, jalankan ulang -> tidak ada bucket dobel |
| Rollup kosong | Jatuh ke jalur mentah, hasil identik dengan sebelum fitur |
| Memory | Baca 5 tahun dari rollup < 20 MB puncak (harness `tests/hard.rs`) |
| Regresi statis | Tidak ada `SELECT *`, tidak ada tulis dari Rust |

## 9. Estimasi storage

| Data | Baris (5 tahun) | Perkiraan |
| --- | --- | --- |
| `report_day` | 1.825 | < 100 KB |
| `report_product_month` | 300.000 (5.000 produk) | 15-30 MB |

Angka ini perlu diukur setelah implementasi, bukan diklaim sekarang.

## 10. Tahapan

| Tahap | Isi | Perkiraan |
| --- | --- | --- |
| 1 | Tabel `report_day`, tulis di transaksi order, backfill, Rust baca untuk total + harian | 3-4 jam |
| 2 | `report_product_month`, pembacaan hibrida (bulan penuh + pinggir mentah) | 3-4 jam |
| 3 | Rebuild saat zona berubah + status UI | 2 jam |
| 4 | Test paritas, memory, dan gate penuh | 2 jam |

Tahap 1 saja sudah menghilangkan scan jutaan baris untuk total dan grafik;
tab Per Produk tetap memakai jalur sekarang (dibatasi 366 hari).

## 11. Risiko

- **Drift rollup**: bila ada jalur tulis yang melewati `OrderDao`
  (mis. import batch langsung ke SQL), bucket bisa basi. Mitigasi: semua
  penulisan lewat DAO yang sama, dan test paritas dijalankan di CI.
- **Backfill di perangkat lambat**: 1 juta order bisa butuh puluhan detik;
  harus di background dan bisa dilanjutkan.
- **Migrasi skema**: menaikkan versi Room berarti `MAX_SCHEMA` harus naik di
  build yang sama, kalau tidak laporan menolak DB baru.
- **Rollup parsial**: rentang yang sebagian tertutup rollup harus jatuh ke
  mentah seluruhnya, bukan mencampur dua sumber yang bisa berbeda pembulatan.
