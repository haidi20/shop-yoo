# Perencanaan UI/UX: Fitur Pembelian Penjual ke Pemasok

Status: **perencanaan**, belum diimplementasikan. Tanggal: 2026-12-21.
Dokumen ini merancang fitur **Pembelian** (belanja bahan/barang dari pemasok)
untuk aplikasi `shopyoo`: penempatan menu, alur layar, state, UI detail, model
data, pembagian kerja Rust vs Kotlin, integrasi laporan, sampai rencana uji.
Mengikat `AGENTS.md` (DB -> Rust -> Kotlin, Room satu-satunya penulis DB,
bahasa UI Indonesia, tema gelap default).

Dokumen terkait yang harus dibaca bersama:

- `docs/mvp-order-struk.md` - form order, format uang, tema.
- `docs/laporan-ux.md` - pola tab + filter periode per tab.
- `docs/report-rust-db-plan.md` - jalur Rust membaca DB read-only.
- `docs/laporan-import-export.md` - cakupan backup/restore.
- `docs/order-qty-input-plan.md` - pola input qty lewat keyboard.

### Catatan interpretasi

Kata "pembelian" bisa berarti dua hal di aplikasi ini:

1. **Pembelian oleh pelanggan** - ini sudah menjadi fitur order/struk dan
   **tidak** diubah dokumen ini.
2. **Pembelian oleh penjual** (kulakan/belanja ke pemasok) - ini yang
   dirancang di sini.

Seluruh dokumen memakai arti kedua. Bila maksudnya arti pertama, dokumen ini
tidak perlu dieksekusi dan cukup dirujuk ke `docs/mvp-order-struk.md`.

### Aktor dan arah barang

Fitur ini **hanya untuk penjual** (pemilik warung yang memakai aplikasi), dan
arahnya **barang masuk**: penjual membeli barang dari pemasok untuk dijual
kembali atau dipakai berjualan.

```
pemasok --(barang)--> PENJUAL / warung --(barang)--> pelanggan
                      ^                              ^
               fitur Pembelian                  fitur Order
                (uang keluar)                   (uang masuk)
```

Konsekuensinya, yang dicatat adalah:

- **Pihak lain = pemasok** (toko grosir, agen, pengepul, pasar induk).
  Tidak ada data pelanggan di fitur ini.
- **Uang keluar** dari kas warung, beserta utang warung ke pemasok.
  Tidak ada piutang pelanggan di fitur ini.
- **Satu pengguna** (penjual). Tidak ada pembagian peran, kasir, atau login;
  sama seperti fitur lain di aplikasi ini.

### Istilah

| Istilah di dokumen dan UI | Arti |
| --- | --- |
| **Pemasok** | pihak yang menjual barang ke warung. Di lapangan disebut juga agen, grosir, toko bahan, pasar, atau supplier |
| **Pembelian** | satu transaksi belanja warung ke pemasok |
| **Barang** | satu baris item yang dibeli (nama, satuan, qty, harga) |
| **Sisa bayar / utang** | bagian total pembelian yang belum dibayar ke pemasok |

UI memakai kata **"Pemasok"** karena satu kata, pendek, dan netral untuk semua
lawan transaksi warung: grosir, agen, pasar, pengepul, sampai sales. Kata
"Distributor" sengaja tidak dipakai sebagai label karena terlalu sempit -
belanja di pasar pagi atau ke agen gas bukan belanja ke distributor. "Vendor"
juga tidak dipakai karena di Indonesia kata itu lekat dengan pengadaan
korporat/IT, bukan bahasa warung.

Contoh nyata tetap ditampilkan di hint field (`Toko Sinar, Pasar Pagi`) supaya
user tahu isinya bebas. Identifier kode memakai bahasa Inggris sesuai konvensi
repo: `supplier_name`, `recentSuppliers()`.

Keputusan (2026-12-21): label UI memakai **Pemasok**; "Distributor" dan
"Vendor" ditolak sebagai label.

## 1. Ringkasan keputusan

| Topik | Keputusan |
| --- | --- |
| Arti "Pembelian" | Belanja/kulakan ke pemasok (uang keluar), bukan penjualan |
| Pintu masuk utama | **Ikon Pembelian di header kiri atas Home** (`TopStart`), pasangan ikon Laporan di `TopEnd` |
| Pintu masuk kedua | Baris **Pembelian** di Pengaturan (untuk yang mencari lewat pengaturan) |
| Bottom bar | Tetap **Beranda / `+` / Pengaturan**, tidak ditambah tab |
| Bentuk layar | Daftar pembelian + form catat/ubah pembelian (halaman penuh, bukan sheet) |
| Ringkasan periode | Di dalam layar Pembelian, chip periode sendiri: Hari ini / Minggu ini / Bulan ini / Semua / Pilih tanggal. Default **Bulan ini** |
| Kartu "Sisa bayar" | Selalu **semua waktu**, tidak ikut periode (utang lama tidak boleh hilang dari angka) |
| Tab ketiga di Laporan | **Tidak** di v1; dicatat sebagai opsi fase 2 |
| Utang | Nominal dibayar + status turunan (Lunas / Sebagian / Belum bayar) |
| Stok | **Tidak** ada pelacakan stok di v1 (dicatat sebagai risiko/opsi fase 2) |
| Pemasok | Teks bebas di tiap pembelian (snapshot) + saran dari riwayat, tanpa tabel master |
| Qty | Desimal maksimal 3 angka di belakang koma, disimpan sebagai `qty_milli` |
| Logika angka | Hitung subtotal & ringkasan di Rust; Kotlin hanya state form + render |
| Skema DB | Room v18 (`purchases`, `purchase_items`); `MAX_SCHEMA` Rust ikut naik ke 18 |
| Export/import | `purchases` + `purchase_items` masuk paket "Data warung", `FORMAT_VERSION` naik |

## 2. Definisi dan ruang lingkup

### 2.1 Apa yang dicatat

Satu **pembelian** = satu transaksi belanja ke pemasok pada satu tanggal, berisi
satu atau banyak baris barang:

```
Pembelian
  pemasok (opsional, teks bebas)
  tanggal belanja
  baris barang: nama, satuan, qty, harga satuan, subtotal
  biaya lain (ongkir) dan diskon (opsional)
  total
  dibayar (nominal) -> status Lunas / Sebagian / Belum bayar
  catatan (opsional)
```

Contoh nyata warung pempek: "beli 2,5 kg gula Rp 17.000/kg dan 1 dus telur
Rp 52.000 dari Toko Sinar, dibayar Rp 100.000, sisanya jadi utang".

### 2.2 Yang **bukan** fitur ini

- Bukan penjualan. Penjualan tetap di form order dan tidak boleh tercampur.
- Bukan pencatatan pembelian dari pelanggan, dan bukan piutang pelanggan.
  Semua data pelanggan tetap hanya ada di order/struk.
- Bukan pembukuan laba. Omset penjualan minus pembelian **bukan** laba: bahan
  yang dibeli bulan ini bisa baru terjual bulan depan. Ini penting supaya angka
  di layar tidak dibaca sebagai keuntungan bersih.
- Bukan manajemen stok. Tidak ada pengurangan stok otomatis saat order; lihat
  §8.5 untuk alasan dan opsi fase 2.
- Bukan fitur multi-pengguna. Tidak ada kasir, shift, atau persetujuan; satu HP
  dipakai satu penjual seperti fitur lain.

### 2.3 Tiga angka yang harus dibedakan di UI

| Istilah | Sumber | Arti |
| --- | --- | --- |
| **Omset** | tab Transaksi di Laporan | uang masuk dari penjualan |
| **Pembelian** | layar Pembelian | uang keluar untuk kulakan |
| **Sisa bayar** | layar Pembelian | total pembelian yang belum dibayar |

Copywriting tidak boleh memakai kata "laba", "untung", atau "profit" di v1.

## 3. Penempatan pintu masuk

### 3.1 Opsi yang dibandingkan

| Opsi | Kelebihan | Kekurangan |
| --- | --- | --- |
| A. Ikon di header kiri atas Home | satu tap, simetris dengan ikon Laporan di kanan, tidak menambah tinggi halaman | dua ikon di header bisa terasa padat di layar 5" |
| B. Baris di Pengaturan saja | tidak menyentuh header | tersembunyi 3 tap, padahal dipakai harian saat kulakan |
| C. Tab baru di bottom bar | sangat terlihat | bottom bar jadi 4 item + `+`; melanggar keputusan `docs/laporan-ux.md` §1 |
| D. Kartu ringkasan di Home | angka langsung terlihat | butuh ruang vertikal; mendorong riwayat transaksi ke bawah |

**Rekomendasi: A**, ditambah baris di Pengaturan sebagai jalur kedua. Opsi D
dikerjakan di fase 2 sebagai kartu kecil, bukan pintu masuk utama.

Alasannya sejalan dengan keputusan menu Laporan: pembelian adalah aktivitas
operasional harian, bukan konfigurasi. Header Home sudah dipakai Laporan di
kanan, jadi kiri dipakai pembelian supaya mata belajar satu pola:
**kiri = uang keluar, kanan = uang masuk**.

### 3.2 Wireframe header Home

```
+----------------------------------------------+
| [Pembelian]     ( logo toko )      [Laporan] |
|                Halo, Cemilin                 |
|          Ringkasan warung hari ini           |
+----------------------------------------------+
```

`[Pembelian]` di `TopStart` (ikon + label aksesibilitas), `[Laporan]` di
`TopEnd`.

Aturan teknis header:

- `Box(fillMaxWidth())` sudah ada; tambahkan `IconButton` di
  `Alignment.TopStart` dengan `padding(start = 8.dp)`.
- Ukuran tap target minimal `48.dp` (Material 3).
- Ikon: `Icons.Outlined.ShoppingCart`; `contentDescription = "Pembelian"`.
- Test tag: `home-purchases` (pasangan `home-report` yang sudah ada).
- `material-icons-extended` sudah menjadi dependensi `:feature:order`
  (`build.gradle.kts` baris 50), jadi tidak perlu menambah pustaka ikon.
- Ikon kiri dan kanan berada di sisi berbeda sehingga tidak perlu pengaturan
  jarak antar ikon. Bila teks tengah bertabrakan di layar sempit, teks memakai
  `weight` dan ikon menyusut ke `40.dp` (tap area tetap 48 dp).

### 3.3 Baris di Pengaturan

Tepat di bawah baris "Metode pembayaran":

```
+----------------------------------------------+
| Pembelian                                  > |
| Catat belanja bahan dan utang ke pemasok     |
+----------------------------------------------+
```

- Test tag: `settings-purchases-row`.
- Subtitle memakai kata "belanja" dan "utang" supaya jelas beda dari order.

## 4. Peta layar dan navigasi

### 4.1 Destinasi baru

`OrderDestination` (di `OrderRoute.kt`) bertambah dua nilai:

```kotlin
enum class OrderDestination {
    Home, Form, History, Settings, Logo, Catalog, Payments,
    Purchases, PurchaseForm, Report,
}
```

Karena form butuh id pembelian yang sedang diubah, state-nya dipisah:

```kotlin
var purchaseFormId by remember { mutableStateOf<Long?>(null) } // null = pembelian baru
```

### 4.2 Peta alur

```
Home --[ikon Pembelian]--------> Pembelian (daftar + ringkasan)
  |
  +--[Pengaturan]--> Pengaturan --[baris Pembelian]--> Pembelian
  |
  +--[ikon Laporan]--> Laporan (tidak berubah di v1)

Pembelian --[+ Pembelian]--> Form Pembelian (baru)
          --[tap baris]----> Form Pembelian (ubah, id terisi)
```

Back behavior (mengikuti pola `BackHandler` yang sudah ada):

| Layar sekarang | Back ke |
| --- | --- |
| Form Pembelian (baru/ubah) | Pembelian; bila ada perubahan, konfirmasi "Buang perubahan?" |
| Pembelian dibuka dari Home | Home |
| Pembelian dibuka dari Pengaturan | Pengaturan |
| Pengaturan | Home |

Simpan asal layar di `purchaseReturn` (`rememberSaveable`), sama seperti pola
`logoReturn` yang sudah dipakai.

## 5. Alur utama mencatat pembelian

### 5.1 Langkah pengguna

1. Tap ikon **Pembelian** di Home (atau baris Pembelian di Pengaturan).
2. Layar **Pembelian** menampilkan ringkasan periode + daftar pembelian.
3. Tap tombol **`+ Pembelian`**.
4. Form terbuka dengan tanggal = hari ini dan satu baris barang kosong.
5. Isi **Pemasok** (opsional, ada saran dari riwayat).
6. Tambah barang: ketik nama, satuan, qty, harga satuan. Boleh juga
   **pilih dari katalog** supaya nama produk konsisten.
7. (Opsional) buka **Biaya lain & diskon**: ongkir, diskon, catatan.
8. Isi **Dibayar**; status (Lunas/Sebagian/Belum bayar) muncul otomatis.
9. Tap **Simpan**. Sukses -> kembali ke daftar Pembelian, baris baru di paling
   atas, dan snackbar "Pembelian disimpan".
10. Gagal simpan -> tetap di form, isian tidak hilang, pesan error di dekat
    tombol dan pada field yang salah.

### 5.2 State machine layar

```
Idle --tambah/ubah--> Editing --tap simpan--> Validating
                                              |
                        ada error ------------+- -> Editing (error per field)
                        valid ----------------+- -> Saving
                                                  |
                                    sukses -------+- -> Saved, kembali ke daftar
                                    gagal --------+- -> Editing (banner, data utuh)
```

Aturan:

- `Saving` men-disable tombol simpan dan seluruh input (mencegah double-submit).
- Tombol simpan menampilkan spinner + teks "Menyimpan..." selama proses.
- Tidak ada autosave. Berbeda dari Pengaturan, pembelian adalah data
  transaksional; simpan harus eksplisit.
- Kalau layar ditinggalkan saat `Editing` dengan isian tidak kosong, tampilkan
  dialog **"Buang pembelian ini?"** dengan tombol `Buang` / `Lanjut isi`.

## 6. UI detail per layar

### 6.1 Layar Pembelian (daftar + ringkasan)

```
+----------------------------------------------+
| <   Pembelian                                |
+----------------------------------------------+
| [Hari ini] [Minggu ini] [Bulan ini] [Pilih]  |
+----------------------------------------------+
|   +--------------------------------------+   |
|   | Total belanja            Rp 1.245.000|   |
|   | 12 pembelian                         |   |
|   +--------------------------------------+   |
|   +--------------------------------------+   |
|   | Sudah dibayar        Sisa bayar      |   |
|   | Rp 1.100.000         Rp 145.000      |   |
|   +--------------------------------------+   |
+----------------------------------------------+
| 20/12  Toko Sinar          Rp 95.500  >      |
|        2,5 kg gula + 1 dus telur             |
|        Sebagian, sisa Rp 45.500              |
+----------------------------------------------+
| 18/12  Pasar Pagi         Rp 210.000  >      |
|        3 item, Lunas                         |
+----------------------------------------------+
|                       [ + Pembelian ]        |
+----------------------------------------------+
```

Chip periode digulir horizontal (`LazyRow`) karena lima pilihan tidak muat di
layar 360 dp; "Pilih" selalu jadi chip terakhir. Baris pertama kartu ringkasan
adalah total periode, baris kedua jumlah pembelian. Kartu kedua dua kolom:
"Sudah dibayar" (ikut periode) dan "Sisa bayar (semua)" (semua waktu).

Aturan tampilan:

- Kartu ringkasan memakai `OrderColors.card` + radius `14.dp`, konsisten dengan
  `ReportStatCard` di layar Laporan.
- Chip periode memakai `FilterChip` seperti `ReportFilterRow`, tetapi state-nya
  **milik layar Pembelian sendiri** (tidak dibagi dengan Laporan).
- Chip menambah satu pilihan **Semua** dibanding Laporan. Alasannya: pembelian
  lebih jarang daripada penjualan, dan user sering perlu mencari nota lama saat
  melunasi utang. Tanpa "Semua", nota lama hanya bisa dicari dengan mengganti
  chip berkali-kali.
- Default chip **Bulan ini**, bukan Hari ini seperti Laporan. Kulakan tidak
  terjadi setiap hari, jadi default "Hari ini" akan sering menampilkan daftar
  kosong dan terasa rusak.
- `ReportFilterRow` dan `ReportStatCard` di `ReportScreen.kt` masih `private`.
  Jangan menyalin blok kodenya. Ekstrak keduanya menjadi composable bersama
  (`PeriodFilterRow`, `StatCard`) di `feature:order/ui`, lalu pakai di layar
  Laporan dan Pembelian. Perubahan ini kecil dan tidak mengubah tampilan
  Laporan.
- **Kartu "Sisa bayar" tidak difilter periode.** Labelnya
  "Sisa bayar (semua)" dan angkanya berasal dari ringkasan semua waktu. Kalau
  ikut periode, utang bulan lalu akan tampak hilang padahal masih harus dibayar.
  Kartu "Total belanja" dan "Sudah dibayar" tetap mengikuti chip periode.
- Baris daftar: tanggal ringkas (`dd/MM`), nama pemasok (fallback
  "Tanpa pemasok"), ringkasan item (maks 2 nama, sisanya "+N item"), total, dan
  badge status.
- Badge status: `Lunas` (accent hijau), `Sebagian` (kuning), `Belum bayar`
  (merah lembut). Warna tidak boleh jadi satu-satunya penanda; teks status
  selalu ikut.
- Daftar diurutkan `purchased_at DESC, id DESC`.
- Tombol `+ Pembelian` memakai `colors.accent` dengan teks `colors.onAccent`,
  bukan ikon saja, supaya artinya jelas.

### 6.2 Keadaan kosong, memuat, dan gagal

| Keadaan | Tampilan | Aksi |
| --- | --- | --- |
| Belum ada pembelian sama sekali | ikon + "Belum ada pembelian" + "Catat belanja pertama" | tombol `+ Pembelian` |
| Ada data, tapi periode kosong | "Tidak ada pembelian pada periode ini" | tombol `Pindah ke bulan ini` |
| Sedang memuat | skeleton 3 baris (bukan spinner layar penuh) | - |
| Gagal baca DB | banner "Pembelian gagal dimuat" + `Coba lagi` | retry |

Pembedaan "belum ada data" vs "kosong di periode ini" wajib, karena keduanya
kebutuhannya berbeda. Pola ini sudah dipakai di layar Laporan.

### 6.3 Form Pembelian

```
+----------------------------------------------+
| <   Pembelian baru                           |
+----------------------------------------------+
| Tanggal                                      |
| [ 21/12/2026 ]      hari ini                 |
|                                              |
| Pemasok (opsional)                           |
| [ Toko Sinar, Pasar Pagi ]   saran: v        |
+----------------------------------------------+
| Barang                                       |
|   +--------------------------------------+   |
|   | Gula pasir       Hapus               |   |
|   | [kg]  qty [2,5]   @ [17.000]         |   |
|   |               Subtotal Rp 42.500     |   |
|   +--------------------------------------+   |
|   +--------------------------------------+   |
|   | Telur            Hapus               |   |
|   | [dus] qty [1]     @ [52.000]         |   |
|   |               Subtotal Rp 52.000     |   |
|   +--------------------------------------+   |
| [ + Tambah barang ] [ + Pilih katalog ]      |
+----------------------------------------------+
| Biaya lain & diskon              v           |
+----------------------------------------------+
| Total pembelian        Rp 94.500             |
| Dibayar                [94.500    ]          |
| Status: Lunas                                |
| Catatan (opsional)                           |
| [                                ]           |
+----------------------------------------------+
|         [   Simpan pembelian   ]             |
+----------------------------------------------+
```

Keterangan: baris `Biaya lain & diskon` adalah header collapsible (ketuk untuk
membuka sheet §6.4). Simbol `v` hanya penanda buka/tutup, bukan karakter UI.

Aturan form:

- Urutan field: identitas (tanggal, pemasok), barang, biaya lain, total,
  pembayaran, simpan. Total tidak ditaruh di atas barang karena angkanya belum
  lengkap saat user mengisi.
- Baris barang adalah kartu, bukan tabel, supaya tidak perlu scroll horizontal
  di layar 5".
- Tiap baris punya tombol hapus berlabel teks "Hapus" (bukan hanya ikon tempat
  sampah), dengan tap target 48 dp.
- `+ Pilih dari katalog` membuka sheet berisi produk katalog (nama + harga
  terakhir) dan mengisi nama + harga satuan; qty tetap 1 dan satuan default
  `pcs` (boleh diubah).
- Nama barang bebas. Kalau namanya sama dengan produk katalog, tetap tidak
  dianggap stok (lihat §2.2).
- Barang gratis (harga 0) diperbolehkan (mis. bonus), subtotal tampil `0`.
- Perubahan harga/qty langsung memperbarui subtotal; tidak ada tombol hitung
  manual.
- Saat keyboard muncul, field yang difokus dijaga di atas IME (`imePadding()`
  + `BringIntoViewRequester`).
- Lebar >= 840 dp (tablet/landscape): form dua kolom (barang di kiri; biaya,
  total, simpan di kanan), bukan melebar satu kolom.

### 6.4 Sheet "Biaya lain & diskon"

Boleh berupa `ModalBottomSheet` seperti modal order:

| Field | Aturan |
| --- | --- |
| Ongkir | nominal rupiah, format titik ribuan |
| Diskon | nominal rupiah, **tidak boleh** lebih besar dari subtotal + ongkir |
| Catatan | teks bebas, maks 200 karakter, boleh kosong |

Pesan validasi tampil **di bawah field** yang salah, bukan hanya di atas form.

## 7. Aturan input angka

### 7.1 Uang

Pakai ulang yang sudah ada di `MoneyInput.kt`:

- `normalizeMoneyDigits` + `formatMoneyDigits` + `MoneyVisualTransformation`.
- State menyimpan digit mentah; tampilan otomatis bertitik (`1.000.000`).
- Kursor boleh digeser; mengetik di tengah tetap menghasilkan format valid
  (sudah ditangani `MoneyOffsetMapping`).

Field yang memakai format ini: harga satuan, ongkir, diskon, dibayar.
Total pembelian bukan input, jadi tidak perlu format input.

### 7.2 Qty desimal

Ini berbeda dari order (qty order bulat). Pembelian butuh 2,5 kg atau 0,25 kg.

Keputusan: **qty desimal maksimal 3 angka di belakang koma**, disimpan sebagai
bilangan bulat `qty_milli` (qty x 1000) supaya tidak ada pembulatan float.

| Input pengguna | `qty_milli` | Tampil |
| --- | --- | --- |
| `2` | 2000 | `2` |
| `2,5` | 2500 | `2,5` |
| `2.5` | 2500 | `2,5` (titik dianggap koma saat mengetik) |
| `0,25` | 250 | `0,25` |
| `0,0005` | ditolak, maks 3 desimal | - |

Fungsi murni yang harus dibuat di `domain/PurchaseInput.kt`:

```kotlin
const val MAX_QTY_MILLI = 999_999_000L   // 999.999,000

fun sanitizeQtyDecimal(raw: String): String   // buang non-digit, 1 pemisah, maks 3 desimal
fun qtyToMilli(text: String): Long?           // null = tidak valid
fun formatQtyMilli(milli: Long): String       // "2,5", "2", "0,25"
```

Aturan tambahan:

- Kosong saat diedit tidak langsung menghapus baris; commit saat kehilangan
  fokus.
- qty 0 atau kosong saat blur -> baris dihapus (sama seperti pola order).
- Tanpa nol di depan yang tidak perlu (`02` -> `2`).
- Tanpa tanda minus, tanpa spasi, tanpa eksponen.

### 7.3 Satuan

- Field teks bebas pendek (maks 8 karakter) dengan saran: `pcs`, `kg`, `gram`,
  `liter`, `dus`, `bungkus`, `pack`, `ikat`.
- Default `pcs`.
- Satuan disimpan per baris, bukan tabel master.

### 7.4 Pembulatan subtotal

`subtotal = (qty_milli * harga_satuan + 500) / 1000` (pembulatan setengah ke
atas), lalu dijumlahkan ke total. Tanpa `Double`/`Float` di titik mana pun.

Contoh yang wajib jadi test:

| qty | harga | subtotal |
| --- | --- | --- |
| 2,5 | 17.000 | 42.500 |
| 0,333 | 1.000 | 333 |
| 1,5 | 333 | 500 (499,5 dibulatkan ke 500) |
| 0,001 | 500 | 1 (0,5 dibulatkan ke 1) |

## 8. Model data

### 8.1 Room v18

Dua entity baru, mengikuti gaya `OrderEntity`/`OrderItemEntity` (snapshot, bukan
join yang bisa berubah):

```sql
CREATE TABLE purchases (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    supplier_name TEXT NOT NULL,
    purchased_at INTEGER NOT NULL,      -- epoch millis UTC
    items_total INTEGER NOT NULL,       -- jumlah subtotal baris
    shipping_idr INTEGER NOT NULL,
    discount_idr INTEGER NOT NULL,
    total_idr INTEGER NOT NULL,
    paid_idr INTEGER NOT NULL,
    note TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);
CREATE INDEX index_purchases_purchased_at_id ON purchases(purchased_at, id);

CREATE TABLE purchase_items (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    purchase_id INTEGER NOT NULL,
    product_id TEXT NOT NULL,           -- string kosong bila bukan dari katalog
    name TEXT NOT NULL,
    unit TEXT NOT NULL,
    qty_milli INTEGER NOT NULL,
    unit_price INTEGER NOT NULL,
    subtotal INTEGER NOT NULL,
    position INTEGER NOT NULL,
    FOREIGN KEY(purchase_id) REFERENCES purchases(id) ON DELETE CASCADE
);
CREATE INDEX index_purchase_items_purchase_id ON purchase_items(purchase_id);
```

Alasan memilih `INTEGER` (bukan `TEXT` mentah seperti `orders.discount_percent`):

- Tidak ada kebutuhan memutar ulang teks form; semua nilai sudah numerik.
- Ringkasan Rust menjumlahkan langsung tanpa parsing.
- Perbandingan `paid_idr >= total_idr` untuk status Lunas jadi murah.

### 8.2 Status pembayaran (turunan, tidak disimpan)

```kotlin
enum class PurchasePaymentStatus { Paid, Partial, Unpaid }

fun statusOf(total: Long, paid: Long): PurchasePaymentStatus = when {
    paid >= total -> PurchasePaymentStatus.Paid
    paid <= 0L -> PurchasePaymentStatus.Unpaid
    else -> PurchasePaymentStatus.Partial
}
```

`paid` di-clamp ke `total` saat simpan (lebih bayar tidak disimpan sebagai
angka lebih besar; UI cukup menampilkan "Lunas").

### 8.3 Migrasi

- `MonitorDatabase.VERSION` 17 -> 18.
- `MIGRATION_17_18`: `CREATE TABLE` + `CREATE INDEX` persis seperti di atas.
- Schema export ikut ditulis ulang (`exportSchema = true` sudah aktif).
- `rust-core/report-engine/src/db.rs`: `MAX_SCHEMA` 17 -> 18 pada task yang sama
  (aturan `AGENTS.md` §4 butir 6). `MIN_SCHEMA` tetap 8.
- Tidak ada perubahan pada `orders`, `order_items`, `catalog_products`.

### 8.4 DAO

```kotlin
@Dao
interface PurchaseDao {
    @Query("SELECT * FROM purchases ORDER BY purchased_at DESC, id DESC")
    fun observeAll(): Flow<List<PurchaseEntity>>

    @Transaction
    @Query("SELECT * FROM purchases WHERE id = :id")
    suspend fun withItems(id: Long): PurchaseWithItems?

    @Insert
    suspend fun insert(purchase: PurchaseEntity): Long

    @Update
    suspend fun update(purchase: PurchaseEntity)

    @Query("DELETE FROM purchases WHERE id = :id")
    suspend fun delete(id: Long): Int

    @Transaction
    suspend fun save(purchase: PurchaseEntity, items: List<PurchaseItemEntity>): Long

    @Query(
        "SELECT DISTINCT supplier_name FROM purchases " +
            "WHERE supplier_name <> '' ORDER BY purchased_at DESC LIMIT 20"
    )
    suspend fun recentSuppliers(): List<String>
}
```

`save` menghapus baris lama (`DELETE FROM purchase_items WHERE purchase_id = ?`)
lalu menulis ulang semua baris dalam satu transaksi, pola sama seperti
`OrderRepository.save`.

### 8.5 Kenapa belum ada stok

Pelacakan stok butuh minimal: satuan konversi (kg vs gram), opname, dan
penyesuaian manual. Kalau dipaksa sekarang, angka stok cepat salah dan user
berhenti percaya. Untuk v1, pembelian hanya mencatat uang keluar. Opsi fase 2
dicatat di §14.

## 9. Pembagian kerja Rust dan Kotlin

### 9.1 Prinsip

- Kotlin menulis `purchases`/`purchase_items` lewat Room. Tidak ada penulis lain.
- Rust membaca DB read-only untuk **ringkasan periode** (total belanja, sudah
  dibayar, sisa bayar, jumlah pembelian, rincian harian).
- Daftar pembelian di layar dibaca dari Room (Flow), karena itu data mentah,
  sama seperti riwayat order.

### 9.2 Kontrak FFI baru

Di `core-ffi`, tambah satu fungsi (nama mengikuti gaya `summarizeFromDb`):

```rust
// rust-core/core-ffi/src/purchase.rs
#[uniffi::export]
pub fn summarize_purchases_from_db(
    db_path: String,
    period: ReportPeriod,
) -> Result<PurchaseReport, ReportError>
```

Penamaan mengikuti konvensi yang sudah ada: `snake_case` di Rust
(`summarize_from_db`, `summarize_transactions` di `core-ffi/src/report.rs`),
lalu UniFFI mengekspornya sebagai `summarizePurchasesFromDb` di Kotlin.

```kotlin
data class PurchaseDailyTotal(val date: String, val purchaseCount: Int, val spend: Long)

data class PurchaseReport(
    val purchaseCount: Int,
    val totalSpend: Long,
    val totalPaid: Long,
    val outstanding: Long,
    val daily: List<PurchaseDailyTotal>,
)
```

- `ReportPeriod` dipakai ulang (preset + rentang + zona toko), jadi tidak ada
  tipe periode kedua yang harus disinkronkan.
- Query keyset sama seperti `ORDERS_PAGE_SQL`:

```sql
SELECT id, purchased_at, total_idr, paid_idr
FROM purchases
WHERE purchased_at >= ?1 AND purchased_at < ?2
  AND (purchased_at < ?3 OR (purchased_at = ?3 AND id < ?4))
ORDER BY purchased_at DESC, id DESC
LIMIT ?5
```

- `PAGE_SIZE` 500 dan `MAX_PAGES` dipakai ulang; tiap halaman diproses ke
  akumulator lalu dibuang (pelajaran dari bug `read_report` yang menumpuk
  halaman).
- `outstanding = totalSpend - totalPaid`, dihitung di Rust, tidak di UI.
- Error yang sudah ada dipakai ulang (`UnsupportedSchema`, `DatabaseBusy`,
  `MalformedRow`, `Overflow`); tidak perlu tipe error baru.

Dua angka perlu dibedakan di kontrak, karena kartu "Sisa bayar" tidak ikut
periode (§6.1):

- `totalSpend`, `totalPaid`, `purchaseCount`, `daily` = **di dalam periode**.
- `outstanding` = **semua waktu**, dihitung lewat query agregat terpisah:

```sql
SELECT COALESCE(SUM(total_idr - paid_idr), 0) FROM purchases WHERE paid_idr < total_idr
```

Query itu tidak bisa memakai index `purchases(purchased_at, id)` karena
filternya `paid_idr < total_idr`, jadi SQLite memindai tabel. Untuk warung,
jumlah baris pembelian masih ribuan, jadi ini tetap cepat (target di bawah
10 ms). Kalau nanti terbukti lambat pada data besar, tambah partial index
`purchases(total_idr, paid_idr) WHERE paid_idr < total_idr` di migrasi
berikutnya, bukan sekarang, supaya v18 tetap kecil.

**Perhatian pada pesan error.** `user_message()` di `core-ffi/src/report.rs`
saat ini mengembalikan teks khusus laporan, misalnya
`"Data pesanan tidak bisa dibaca"` dan `"Data pesanan rusak"`. Kalau dipakai
apa adanya di layar Pembelian, user akan melihat kata "pesanan" untuk masalah
belanja. Dua opsi:

| Opsi | Perilaku | Catatan |
| --- | --- | --- |
| A (rekomendasi) | Jenderalisir pesan menjadi netral: `"Data tidak bisa dibaca"`, `"Data rusak"` | satu perubahan kecil, dipakai kedua layar, tidak ada string ganda |
| B | Tambah parameter sumber (`Report`/`Purchase`) ke mapper pesan | lebih tepat, tetapi menambah cabang dan test |

Terlepas dari pilihan, jangan menampilkan `Debug` error Rust ke UI. Pesan tetap
pendek, tanpa path file dan tanpa nama tabel.

### 9.3 Yang tetap di Kotlin

- State form, validasi ringan (field wajib, diskon > subtotal), format tampilan.
- Subtotal per baris saat mengetik boleh dihitung di Kotlin dengan fungsi murni
  yang rumusnya sama dengan Rust; angka yang disimpan tetap hasil Kotlin saat
  simpan, lalu diverifikasi Rust saat ringkasan. Test paritas wajib ada
  (§12.3).

## 10. Integrasi dengan Home dan Laporan

### 10.1 Home

Fase 1: hanya ikon header. Fase 2 (opsional): kartu kecil di bawah stat card:

```
+----------------------------------------------+
| Pembelian bulan ini      Rp 1.245.000     >  |
+----------------------------------------------+
```

Kalau kartu ini dipakai, ia harus membaca ringkasan Rust yang sama dengan layar
Pembelian, bukan menghitung ulang di Compose.

### 10.2 Laporan

v1: **tidak ada tab baru**. Alasan:

- Tab Laporan saat ini menjawab "uang masuk". Menambah "uang keluar" di tab yang
  sama membuat dua pertanyaan berbeda bercampur.
- Filter periode per tab sudah jadi keputusan; tab ketiga menambah satu lagi
  state yang harus dijelaskan.

Opsi fase 2 (bila pemilik produk ingin melihat keduanya berdampingan): tab
**Pembelian** di Laporan berisi tabel ringkasan + daftar, memakai kontrak Rust
yang sama. Bila diambil, aturan filter per tab tetap berlaku (pembelian punya
periode sendiri).

### 10.3 Larangan copywriting

Kalimat yang **tidak boleh** muncul di v1:

- "Laba bulan ini Rp ..."
- "Keuntungan bersih ..."

Kalimat yang boleh:

- "Total belanja periode ini"
- "Sisa bayar ke pemasok"
- "Omset tidak dikurangi pembelian" (bila user bertanya, di UI bantuan)

## 11. Import/Export dan backup

Fitur pembelian wajib ikut cadangan, kalau tidak data hilang saat pindah HP.

Perubahan pada `docs/laporan-import-export.md` yang harus dieksekusi:

| Item | Perubahan |
| --- | --- |
| Cakupan "Data warung" | tambah `purchases` + `purchase_items` |
| Urutan tulis | `purchases` sebelum `purchase_items` (FK) |
| Urutan hapus saat restore | `purchase_items` dulu, lalu `purchases` |
| `FORMAT_VERSION` | 1 -> 2 |
| Import file versi 2 di app lama | ditolak: "File dibuat aplikasi versi lebih baru" |
| Import file versi 1 di app baru | diterima, pembelian kosong (bukan error) |
| Ringkasan preview | tambah baris "Pembelian: N" |

Upsert memakai `id` yang sama seperti pola sekarang; konflik tetap diputuskan
Rust, Kotlin hanya mengeksekusi batch.

Titik kode yang ikut berubah karena `TransferRow` adalah `sealed interface`:

- `domain/Transfer.kt`: tambah `TransferRow.Purchase` dan
  `TransferRow.PurchaseItem`. `when` di `TransferWriter.write` wajib
  exhaustive, jadi compiler akan menolak build bila ada cabang yang lupa.
- `TransferWriter` menerima `PurchaseDao` di konstruktor dan menulis
  `purchases` sebelum `purchase_items`.
- `docs/laporan-import-export.md` §3, §4, dan tabel entity diperbarui pada
  task yang sama.

## 12. Rencana pengujian

Prinsip repo: tanpa TDD, tetapi test ditambah untuk menjaga perilaku. Semua test
di bawah bisa dijalankan tanpa perangkat.

### 12.1 Kotlin JVM (fungsi murni, tanpa Android)

| Test | Yang dibuktikan |
| --- | --- |
| `sanitizeQtyDecimal` | `2,5` tetap `2,5`; `2,5555` -> `2,555`; `,,` -> kosong; `-3` -> `3` |
| `qtyToMilli` | `2,5` -> 2500; `0,001` -> 1; `999999,001` -> null (di atas batas) |
| `formatQtyMilli` | 2500 -> `2,5`; 2000 -> `2`; 250 -> `0,25` |
| Subtotal rounding | tabel §7.4 harus persis |
| `statusOf` | paid 0 -> Unpaid; 500 dari 1000 -> Partial; 1000 -> Paid; 1500 -> Paid |
| Diskon > subtotal+ongkir | validasi menolak dengan pesan field |
| `PurchaseDraft.toEntity` | `paid` di-clamp ke `total`; `total` = items + ongkir - diskon |
| Saran pemasok | daftar kosong tidak crash; maksimum 20 |

### 12.2 Rust

| Test | Yang dibuktikan |
| --- | --- |
| `summarize_purchases_empty_period` | nol, bukan error |
| `summarize_purchases_totals` | totalSpend/totalPaid/outstanding cocok fixture |
| `summarize_purchases_paritas_sql` | hasil Rust == `SUM()` SQL langsung |
| `summarize_purchases_keyset_pages` | 1.200 baris -> 3 halaman, hasil sama dengan sekali baca |
| `summarize_purchases_schema_18` | `user_version = 18` diterima; 19 ditolak `UnsupportedSchema` |
| `summarize_purchases_malformed` | `qty_milli` negatif -> `MalformedRow`, tidak panic |
| `summarize_purchases_overflow` | total mendekati `i64::MAX` -> `Overflow` |
| `export_roundtrip_purchases` | export -> import menghasilkan baris identik |

### 12.3 Paritas angka

Satu fixture (JSON) berisi 50 pembelian dengan qty desimal "aneh" (0,333;
1,005; 999,999). Test Kotlin menghitung total, test Rust menghitung total, dan
keduanya harus sama persis. Ini yang mencegah pembulatan berbeda antara form dan
ringkasan.

### 12.4 Uji manual (checklist)

- [ ] Dark mode dan light mode: badge status tetap terbaca (kontras >= 4.5:1).
- [ ] Keyboard muncul tidak menutupi field qty/harga.
- [ ] Rotasi layar saat form terisi: isian tidak hilang.
- [ ] Proses mati (kill app) saat form terisi: tidak ada data setengah jadi.
- [ ] Simpan 200 pembelian: daftar tetap mulus (60 fps), tanpa jank.
- [ ] Qty `2,5` + harga `17.000` -> subtotal `42.500` dan total benar.
- [ ] Tambah/hapus baris cepat berkali-kali: tidak ada baris hantu.
- [ ] TalkBack: setiap input uang dan qty terbaca dengan label + satuan.
- [ ] Layar 5" (360 dp) dan tablet (>= 840 dp) tidak ada teks terpotong.

## 13. Rencana kerja (3 jam MVP)

Target: bisa mencatat, mengubah, menghapus, dan melihat ringkasan pembelian di
HP. Export/import dan kartu Home masuk fase 2.

| # | Pekerjaan | Estimasi |
| --- | --- | --- |
| 1 | Room v18: entity, DAO, migrasi, schema export, `MAX_SCHEMA` Rust 18 | 35 mnt |
| 2 | `PurchaseInput.kt` + test JVM murni (qty desimal, subtotal, status) | 25 mnt |
| 3 | Layar daftar: chip periode, kartu ringkasan, baris, empty/loading/error | 40 mnt |
| 4 | Form: tanggal, pemasok + saran, baris barang, biaya lain, dibayar, simpan | 50 mnt |
| 5 | Rust `summarizePurchasesFromDb` + binding FFI + test | 20 mnt |
| 6 | Navigasi (header Home, baris Pengaturan, back, konfirmasi buang) | 10 mnt |
| 7 | Gate: `cargo test -p report-engine`, `:app:testDebugUnitTest`, `:app:lintDebug` | sisanya |

Fase 2 (setelah MVP terpakai): kartu Home, tab Laporan, export/import
(`FORMAT_VERSION` 2), stok sederhana, lampiran foto nota.

## 14. Risiko dan hal yang perlu diputuskan pemilik

| # | Risiko / keputusan | Dampak bila salah | Rekomendasi |
| --- | --- | --- | --- |
| R1 | Istilah "Pembelian" bisa disangka pembelian oleh pelanggan | user bingung | subtitle "Catat belanja bahan dan utang ke pemasok" |
| R2 | Qty desimal dianggap rumit | user salah ketik | maks 3 desimal + format otomatis + test paritas |
| R3 | Belum ada stok padahal user mengharapkan sisa bahan | kepercayaan turun | tulis di UI bantuan: fitur ini mencatat uang keluar, bukan stok |
| R4 | Utang tanpa jatuh tempo | lupa bayar | fase 2: field `jatuh tempo` opsional |
| R5 | `MAX_SCHEMA` naik sehingga export lama dibaca app baru | aman, tetapi app lama menolak DB baru | ekspektasi normal; tidak ada downgrade |
| R6 | Diskon bisa membuat total negatif | angka tidak masuk akal | validasi diskon <= subtotal + ongkir |
| R7 | Dua ikon di header Home terasa padat | sulit tap | tap target 48 dp, ikon 24 dp, jarak tepi 8 dp |

Keputusan yang masih terbuka dan sebaiknya dikonfirmasi pemilik produk:

1. Perlu jatuh tempo utang di v1? (rekomendasi: tidak, fase 2)
2. Perlu lampiran foto nota di v1? (rekomendasi: tidak, fase 2)
3. Pemasok cukup teks bebas, atau perlu master pemasok + nomor HP?
   (rekomendasi: teks bebas dulu)
4. Perlu lihat pembelian di tab Laporan? (rekomendasi: tidak di v1)

## 15. Checklist implementasi

- [ ] `PurchaseEntity`, `PurchaseItemEntity`, `PurchaseWithItems`, `PurchaseDao`
      + `MIGRATION_17_18` + `VERSION = 18`.
- [ ] `rust-core/report-engine/src/db.rs` `MAX_SCHEMA = 18`; test schema.
- [ ] `PurchaseInput.kt`: sanitasi qty desimal, subtotal, status bayar,
      validasi diskon.
- [ ] `PurchaseRepository`: observe daftar, simpan transaksi, hapus, saran
      pemasok.
- [ ] Layar `PurchasesScreen`: chip periode, kartu ringkasan, daftar, empty
      state, error banner + retry, tombol `+ Pembelian`.
- [ ] `PurchaseFormScreen`: tanggal, pemasok, baris barang, sheet biaya lain,
      total, dibayar, status, catatan, tombol simpan dengan spinner.
- [ ] Sheet pilih dari katalog mengisi nama + harga satuan.
- [ ] Navigasi: `home-purchases` di header Home, `settings-purchases-row` di
      Pengaturan, `purchaseReturn`, back + konfirmasi buang perubahan.
- [ ] Rust `summarizePurchasesFromDb` + binding `core-ffi` + akumulator per
      halaman.
- [ ] Test §12.1, §12.2, §12.3 hijau.
- [ ] `:app:lintDebug` 0 error; `:app:assembleDebug` sukses; naikkan
      `versionCode`/`versionName` sesuai aturan rilis.
- [ ] Catat status implementasi di `docs/status.md` setelah selesai.
