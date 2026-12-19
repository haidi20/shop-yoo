# Perencanaan UI/UX: Toggle "Tampilkan di Laporan" di Form Katalog

Status: digantikan oleh `docs/report-product-visibility-decision.md` untuk bagian
UI (keputusan: laci checkbox di tab Per Produk). Bagian teknis di bawah tetap
berlaku. Tanggal: 2026-12-19.

## 1. Latar belakang

Tab **Per Produk** di layar Laporan sekarang menghitung semua baris item dari
pesanan tersimpan, dikelompokkan per `product_id` di Rust
(`rust-core/report-engine/src/aggregate.rs` `summarize_products`). Tidak ada cara
menyembunyikan produk tertentu dari laporan.

Contoh kebutuhan warung:

- Kantong plastik, sedotan, atau biaya kemasan tidak ingin dilihat sebagai "produk".
- Produk uji coba / item internal (mis. "Test") tidak ingin mengotori daftar.
- Produk yang sudah diganti versi baru, tetapi riwayat lamanya ingin disembunyikan.

## 2. Keputusan produk yang harus diambil dulu

Toggle ini punya dua kemungkinan makna. Rekomendasi: **opsi A**.

| Opsi | Perilaku | Trade-off |
| --- | --- | --- |
| A (rekomendasi) | Baris produk disembunyikan dari tab Per Produk. Total omzet tab Transaksi tidak berubah. | Angka laporan produk bisa lebih kecil dari total transaksi; jelaskan dengan teks. |
| B | Produk diabaikan total: baris dan omzetnya dibuang dari kedua tab. | Laporan transaksi jadi tidak cocok dengan uang yang benar-benar masuk; menyesatkan. |

Soal data lampau: apakah toggle berlaku ke transaksi lama?

- **Rekomendasi:** ya, berlaku ke semua data, karena ini atribut produk (join
  ke katalog saat laporan), bukan snapshot transaksi. Toggle langsung terasa.
- Alternatif snapshot per baris pesanan lebih stabil secara historis, tetapi
  user harus paham bahwa toggle baru berlaku untuk pesanan berikutnya.

## 3. UI form katalog

Form ada di `CatalogScreen.kt` `CatalogProductSheet` (sheet "Produk baru" /
"Ubah produk"), dengan field Nama, Keterangan, dan Harga.

```
Produk baru

Nama produk
[ Pempek bulat                     ]
Keterangan (opsional)
[ Â± 900 gram                      ]
Harga (Rp)
[ 80.000                           ]
Rp 80.000

Tampilkan di laporan            [ ON ]
Produk ini muncul di tab Per Produk.

[ Batal ]  [ Simpan ]
```

Detail:

- Komponen: satu baris dengan teks di kiri dan `Switch` Material 3 di kanan,
  dipisahkan dari field harga oleh jarak 4dp ekstra. Tinggi area sentuh minimal
  48dp; seluruh baris bisa diketuk, bukan hanya switch.
- Label: **"Tampilkan di laporan"**. Subteks saat ON: "Produk ini muncul di tab
  Per Produk." Saat OFF: "Disembunyikan dari tab Per Produk."
- Default ON untuk produk baru dan untuk data lama (`DEFAULT 1` di migrasi).
- Warna: switch memakai `colors.accent` saat ON, `colors.surfaceElevated` saat
  OFF, agar konsisten dengan tema gelap/terang.
- Test tag: `catalog-form-report-switch`.
- Tidak perlu dialog konfirmasi; perubahan kecil dan mudah dibalik.

## 4. Indikator di daftar katalog

Agar status terlihat tanpa membuka form:

- Baris katalog yang OFF menampilkan teks kecil "Disembunyikan dari laporan" di
  bawah harga, warna `colors.textSecondary`, atau ikon eye-off 14dp.
- Tidak ada badge untuk produk ON (hindari kebisingan; mayoritas ON).

## 5. Perilaku lain

- Produk yang disembunyikan **tetap bisa dipesan**, tetap muncul di sheet
  tambah item, dan tetap tercetak di struk. Hanya laporan yang berubah.
- Jika produk dihapus dari katalog: transaksi lama tetap tersimpan di
  `order_items`; karena filter berbasis join katalog, baris itu kembali tampil
  (default tampil) atau digabung per nama. Putuskan: untuk produk yang sudah
  tidak ada di katalog, rekomendasi tetap **tampil** agar data tidak hilang diam-diam.
- Item custom (dibuat dari "Buat item sendiri", id `custom_...`) tidak punya
  entri katalog; default tampil. Bila nanti masuk katalog, flag mengikuti.
- Tab Transaksi, struk, dan total omzet tidak berubah.

## 6. Rancangan teknis (untuk implementasi)

1. **Database** (`core:database`)
   - `CatalogProductEntity` + `@ColumnInfo(name = "show_in_report") val showInReport: Boolean = true`.
   - Migrasi Room 15 -> 16: `ALTER TABLE catalog_products ADD COLUMN show_in_report INTEGER NOT NULL DEFAULT 1`.
   - Schema `16.json` diekspor; test migrasi memverifikasi baris lama menjadi 1.
2. **Domain/Repository** (`feature:order`)
   - `CatalogProduct.showInReport: Boolean = true` (default agar pemanggil lama aman).
   - `CatalogRepository.toDomain/toEntity` meneruskan flag.
3. **Laporan**
   - Karena aturan repo "UI tidak menghitung laporan", filter dikerjakan di
     Rust: tambah `visible: bool` pada `ReportItemInput` (FFI + engine), dan
     `summarize_products` melewati item `!visible`. `summarize_transactions`
     tetap menghitung semua.
   - `ReportRepository.toInputs` mengisi `visible` dengan flag katalog
     (join berdasarkan `product_id`; tidak ditemukan = true).
   - Alternatif sementara yang lebih murah: filter di `ReportRepository` sebelum
     memanggil engine. Tidak direkomendasikan karena logika laporan pindah ke Kotlin.
4. **UI**
   - `CatalogProductSheet`: state `showInReport` (`rememberSaveable(product?.id)`),
     baris switch, dan kirim di `onSave(...copy(showInReport = ...))`.
   - Baris daftar: indikator saat OFF.

## 7. Rencana test

- `CatalogRepositoryTest`: flag tersimpan dan terbaca (true/false), default true.
- `MonitorDatabaseMigrationTest`: migrasi 15 -> 16 menjaga baris dan memberi nilai 1.
- Rust `aggregate.rs`: `summarize_products` melewati item `visible = false`,
  sementara `summarize_transactions` tetap menghitungnya; total qty/omzet/unique
  hanya dari baris yang tampil.
- `ReportRepositoryTest`: `product_id` tanpa entri katalog dianggap tampil.
- Compose test `CatalogScreenTest`: switch default ON, matikan lalu simpan ->
  produk tersimpan dengan `showInReport = false`, dan baris menampilkan indikator.

## 8. Risiko

- Perbedaan total antara tab Transaksi dan Per Produk bisa dikira bug. Mitigasi:
  catatan kecil di bawah kartu ringkasan Per Produk saat ada produk tersembunyi:
  "N produk disembunyikan".
- Lupa menambahkan flag ke mapper katalog membuat toggle tampak tidak berfungsi.
  Mitigasi: test repository + test UI.
- Migrasi salah default (0) akan menyembunyikan semua produk. Mitigasi: test migrasi.
