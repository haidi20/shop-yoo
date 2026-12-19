# Keputusan UI/UX: Produk yang Ditampilkan di Laporan

Status: diputuskan dan dikerjakan. Tanggal: 2026-12-19.
Menggantikan bagian "UI form katalog" dan "Indikator di daftar katalog" pada
`docs/catalog-report-visibility-plan.md`; bagian teknis lainnya tetap berlaku.

## 1. Masalah

Laporan tab **Per Produk** saat ini menghitung semua baris item pesanan. Warung
ingin menyembunyikan sebagian produk (kantong plastik, produk uji, produk lama)
dari laporan, dan sering perlu melakukannya untuk beberapa produk sekaligus.

## 2. Opsi yang dibandingkan

| Opsi | Kelebihan | Kekurangan |
| --- | --- | --- |
| A. Switch "Tampilkan di laporan" di form katalog | Dekat ke objeknya, jelas per produk | Menyembunyikan 5-10 produk berarti membuka form satu per satu |
| B. Laci "Produk di laporan" dari tab Per Produk | Kelola banyak sekaligus, efek langsung terlihat, cocok untuk koreksi cepat | Perlu masuk ke laporan dulu |

## 3. Keputusan: opsi B

Kontrol utama ada di layar **Laporan**, tab **Per Produk**, sebagai laci
checkbox. Data tetap disimpan sebagai satu flag per produk katalog
(`show_in_report`), jadi laporan selalu dibaca dari sumber yang sama.

Alasan:

- Kebutuhan nyata adalah mengatur beberapa produk sekaligus.
- User langsung melihat dampaknya ke angka ringkasan saat mencentang.
- Satu flag per produk menghindari dua kontrol yang saling bertentangan.

Tidak dipakai:

- Toggle global di Pengaturan: terlalu jauh dari laporan dan membingungkan.
- Switch penuh di form katalog bersamaan dengan laci laporan: dua kontrol
  penuh tanpa hierarki. Bila nanti diinginkan, switch katalog hanya boleh
  menjadi shortcut yang mengubah flag yang sama dan menyebut "bisa juga diatur
  dari layar Laporan".

## 4. UI/UX

### 4.1 Tab Per Produk

```
Laporan  [ Transaksi ] [ Per Produk ]
Periode: Bulan ini

[ Item terjual ] [ Omzet produk ] [ Produk unik ]
2 produk disembunyikan                    [ Atur ]

Daftar produk...
```

- Baris `"N produk disembunyikan"` hanya muncul bila ada yang tidak dicentang.
- Tombol **"Atur"** (test tag `report-products-manage`) membuka laci.

### 4.2 Laci "Produk di laporan"

- `ModalBottomSheet` berjudul **"Produk di laporan"**.
- Teks bantuan di bawah judul: *"Yang tidak dicentang disembunyikan dan tidak
  dihitung di tab Per Produk. Total di tab Transaksi tetap utuh."*
- Aksi cepat: **"Centang semua"** dan **"Kosongkan"** (test tag
  `report-products-check-all` / `report-products-uncheck-all`).
- Kolom cari muncul bila produk lebih dari 10.
- Tiap baris: `Checkbox` (test tag `report-products-check-<id>`), nama produk,
  dan harga kecil. Seluruh baris bisa diketuk.
- Setiap centang langsung tersimpan (autosave lewat repository katalog), tanpa
  tombol Simpan; tombol **"Selesai"** hanya menutup laci.
- Default tercentang untuk produk baru, data lama (`DEFAULT 1` di migrasi), item
  custom, dan produk yang sudah dihapus dari katalog.

## 5. Perilaku

- Produk yang tidak dicentang tetap bisa dipesan, tetap muncul di sheet tambah
  item, dan tetap tercetak di struk. Hanya tab Per Produk yang berubah.
- Tab Transaksi, total omzet, dan struk tidak berubah.
- Penghitungan penyaringan dilakukan di Rust (`summarize_products`), bukan di
  Compose.

## 6. Rancangan teknis

1. **Database** (`core:database`, Room v15 -> v16)
   - `CatalogProductEntity.showInReport: Boolean = true` dengan
     `@ColumnInfo(name = "show_in_report")`.
   - `MIGRATION_15_16`:
     `ALTER TABLE catalog_products ADD COLUMN show_in_report INTEGER NOT NULL DEFAULT 1`.
   - Schema `16.json` diekspor; test migrasi memverifikasi baris lama menjadi 1.
2. **Domain/Repository** (`feature:order`)
   - `CatalogProduct.showInReport: Boolean = true`.
   - `CatalogRepository.setShowInReport(id, show)` di Room
     (`CatalogDao.setShowInReport`).
3. **Rust**
   - `ReportItemInput` mendapat `visible: bool` (engine + FFI).
   - `summarize_products` melewati item `!visible`; `summarize_transactions`
     tetap menghitung semua.
4. **Kotlin laporan**
   - `ReportItemInput.visible: Boolean = true`.
   - `ReportRepository.toInputs(orders, hiddenProductIds)` mengisi `visible`
     dari flag katalog (join `product_id`; tidak ditemukan = true).
   - `ReportEngine.summarizeProducts(period, orders, hiddenProductIds)`.
5. **UI**
   - `ReportScreen` menerima `catalog`, `onCatalogVisibilityChange`, dan
     `hiddenProductCount`; laci ada di `ReportScreen.kt`.
   - `OrderRoute` meneruskan katalog dan `scope.launch { catalogRepository?.setShowInReport(...) }`.

## 7. Rencana test

- `CatalogRepositoryTest`: flag tersimpan dan terbaca, default true.
- `MonitorDatabaseMigrationTest`: migrasi 15 -> 16 menjaga baris dan memberi nilai 1.
- Rust `aggregate.rs`: `summarize_products` melewati `visible = false`,
  `summarize_transactions` tetap menghitungnya.
- `ReportRepositoryTest`: `product_id` tanpa entri katalog dianggap tampil.
- Compose test `ReportScreen`/`CatalogScreenTest`: laci tampil, centang tersimpan.
