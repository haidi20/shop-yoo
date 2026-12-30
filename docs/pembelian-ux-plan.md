# Perencanaan UI/UX: Fitur Pembelian Penjual ke Pemasok

Status: **diimplementasikan** (2026-12-30); dokumen ini tetap menjadi acuan
keputusan. Tanggal rancangan: 2026-12-21.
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

**Desain visual (FigCraft):** `docs/design/pembelian-ux.figcraft`, dibuat ulang
oleh `docs/design/build-pembelian-design.ps1` dan diperiksa oleh
`docs/design/verify-pembelian-design.ps1`. Peta layar dan token ada di
`docs/design/README.md`. Desain memakai token `DarkOrderColors` yang sama, jadi
warna di mockup bisa langsung dipakai di Compose.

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
"Vendor" ditolak sebagai label. **Pemasok wajib diisi** pada setiap pembelian
baru; data lama yang pemasoknya kosong tetap dibaca dan ditampilkan.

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
| Pemasok | **Wajib diisi** di tiap pembelian baru; teks bebas (snapshot) + saran dari riwayat, tanpa tabel master. Data lama tanpa pemasok tetap dibaca |
| Sumber barang | **Hanya produk dari katalog**; tidak ada input nama barang bebas di form pembelian |
| Pemilih barang | Sheet **`Pilih dari katalog`**: pencarian, multi-pilih, empty state + `Buka Katalog`; tidak ada tombol buat produk di dalam sheet (§6.3a) |
| Kolom katalog baru | `visible_in_order` (default 1) untuk menyembunyikan bahan dari form order, `purchase_unit` (default `pcs`) untuk satuan awal (§8.1a, §6.3b) |
| Harga per pemasok | Harga barang yang sama boleh berbeda per pemasok; riwayat harga dikunci per `(produk, satuan, pemasok)` |
| Isi otomatis harga | Harga terakhir dari pemasok yang sama; bila kosong, pakai harga terakhir dari pemasok lain (boleh diubah) |
| Qty | Desimal maksimal 3 angka di belakang koma, disimpan sebagai `qty_milli` |
| Logika angka | Hitung subtotal & ringkasan di Rust; Kotlin hanya state form + render |
| Skema DB | Room v19 (`purchases`, `purchase_items`, kolom turunan `supplier_key`, index `(product_id, unit)`); `MAX_SCHEMA` Rust ikut naik ke 19 |
| Export/import | `purchases` + `purchase_items` masuk paket "Data warung"; `FORMAT_VERSION` 3 |

## 2. Definisi dan ruang lingkup

### 2.1 Apa yang dicatat

Satu **pembelian** = satu transaksi belanja ke pemasok pada satu tanggal, berisi
satu atau banyak baris barang:

```
Pembelian
  pemasok (wajib, teks bebas, minimal 1 karakter setelah trim)
  tanggal belanja
  baris barang: produk katalog, satuan, qty, harga satuan, subtotal
  biaya lain (ongkir) dan diskon (opsional)
  total
  dibayar (nominal) -> status Lunas / Sebagian / Belum bayar
  catatan (opsional)
```

Contoh nyata warung pempek: "beli 2,5 kg gula Rp 17.000/kg dan 1 dus telur
Rp 52.000 dari Toko Sinar, dibayar Rp 100.000, sisanya jadi utang".

**Barang pembelian selalu produk yang sudah ada di Katalog.** Form pembelian
tidak punya input nama bebas. Kalau bahan yang dibeli belum ada, user
menambahkannya di Katalog lebih dulu (satu kali), lalu memakainya berulang.
Konsekuensinya barang yang dibeli dan barang yang dijual memakai daftar yang
sama, sehingga nama tidak bercabang menjadi `gula`, `Gula Pasir`, dan
`gula pasir 1kg`. `purchase_items` tetap menyimpan **salinan nama** saat
transaksi, jadi mengganti nama atau menghapus produk di katalog tidak mengubah
nota lama.

**Harga milik barang + pemasok, bukan barang saja.** Barang yang sama boleh
punya harga berbeda di pemasok berbeda, dan itu bukan kesalahan input. Harga
gula di Toko Sinar bisa `17.000/kg`, sedangkan di Pasar Pagi `16.000/kg` atau
`17.500/kg` tergantung kualitas. Yang disimpan adalah **harga yang benar-benar
dibayar pada pembelian itu** (snapshot), beserta pemasoknya. Tidak ada tabel
harga master yang menimpa riwayat.

**Pemasok wajib diisi.** Form menolak menyimpan bila field pemasok kosong
setelah trim, karena field ini yang membuat riwayat harga per pemasok punya
arti. Tanpa nama pemasok, harga sebuah barang tidak bisa dijelaskan berasal
dari mana saat user memeriksa utang lama.

Pengecualian hanya untuk **data lama** (pembelian yang tersimpan sebelum
aturan ini berlaku): baris itu tetap dibaca, ditampilkan dengan label
`(Tanpa pemasok)`, dan harganya tetap masuk kelompok "tanpa pemasok" supaya
tidak menyebar ke pemasok lain. Begitu pembelian lama itu diubah dan disimpan
ulang, pemasok wajib diisi pada baris tersebut.

### 2.2 Yang **bukan** fitur ini

- Bukan penjualan. Penjualan tetap di form order dan tidak boleh tercampur.
- Bukan tempat membuat produk baru. Produk baru dibuat di layar Katalog; form
  pembelian hanya memilih produk yang sudah ada.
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

### 2.4 Harga berbeda per pemasok

Barang yang sama boleh punya harga berbeda di pemasok berbeda. Itu bukan bug,
bukan duplikat, dan bukan data yang perlu diseragamkan. Contoh nyata:

| Barang | Pemasok | Harga |
| --- | --- | --- |
| Gula pasir (kg) | Toko Sinar | 17.000 |
| Gula pasir (kg) | Pasar Pagi | 16.000 |
| Telur (dus) | Toko Sinar | 52.000 |
| Telur (dus) | Pasar Pagi | 51.000 |

Yang disimpan adalah **harga yang benar-benar dibayar pada pembelian itu**
(snapshot di `purchase_items.unit_price`), bukan satu harga acuan per barang.
Riwayat harga dikelompokkan per pasangan **barang + pemasok**.

Tiga aturan yang mengikat:

1. **Satu harga tidak pernah menimpa harga pemasok lain.** Menyimpan pembelian
   di Pasar Pagi tidak mengubah harga Toko Sinar.
2. **Harga terakhir dipakai sebagai isi otomatis, bukan sebagai kunci.**
   Saat user mencatat barang yang sudah pernah dibeli, field harga terisi
   otomatis dari harga terakhir, dan user tetap boleh mengubahnya (§6.5).
3. **Pemasok kosong hanya sisa data lama.** Semua pembelian baru wajib
   berpemasok. Baris lama yang pemasoknya kosong tetap menjadi kelompok sendiri
   dan tidak dipakai sebagai acuan untuk pemasok mana pun, supaya harga tanpa
   keterangan tidak menyebar ke semua pemasok.

Tujuan UX-nya: mencatat belanja berulang jadi cepat (harga sudah terisi) tanpa
kehilangan fakta bahwa tiap pemasok punya harga sendiri.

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
4. Form terbuka dengan tanggal = hari ini dan daftar barang masih kosong
   (belum ada baris).
5. Isi **Pemasok** (wajib, ada saran dari riwayat). Field ditandai `*`; bila
   dikosongkan, **Simpan** menolak dan menampilkan `Pemasok wajib diisi` di
   bawah field.
6. Tambah barang: tap **`+ Pilih dari katalog`**, centang satu atau beberapa
   produk, lalu isi qty. Nama dan satuan ikut produk katalog; **harga terakhir
   untuk pemasok itu terisi otomatis** (detail §6.5) dan user boleh
   menimpanya. Tidak ada input nama barang bebas.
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
- Urutan validasi saat **Simpan**: (1) pemasok wajib, (2) minimal satu barang,
   (3) qty/harga tiap baris valid, (4) diskon <= subtotal + ongkir. Validasi
   berhenti di kesalahan pertama yang ditemukan; field yang salah mendapat
   fokus dan pesan `Pemasok wajib diisi` tampil **di bawah field pemasok**.
- Mengisi harga otomatis (§6.5) bukan perubahan data; ia hanya mengisi field
  yang masih kosong lalu menandai sumbernya. Tidak membuat dialog konfirmasi.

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
  "Tanpa pemasok" **hanya untuk data lama** yang tersimpan sebelum pemasok
  wajib), ringkasan item (maks 2 nama, sisanya "+N item"), total, dan badge
  status. Pembelian baru tidak mungkin menampilkan fallback ini karena form
  menolak pemasok kosong.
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
| Daftar barang di form masih kosong | kotak putus-putus "Belum ada barang" + tombol `+ Pilih dari katalog` | buka sheet katalog |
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
| Pemasok *                                    |
| [ Toko Sinar, Pasar Pagi ]   saran: v        |
| Pemasok wajib diisi                          |
+----------------------------------------------+
| Barang                                       |
|   +--------------------------------------+   |
|   | Gula pasir             Hapus         |   |
|   | [kg]  qty [2,5]   @ [16.000]         |   |
|   | (i) terakhir 10/12 Pasar Pagi        |   |
|   |             Subtotal Rp 40.000       |   |
|   +--------------------------------------+   |
|   +--------------------------------------+   |
|   | Telur                  Hapus         |   |
|   | [dus] qty [1]    @ [52.000]          |   |
|   | (i) pemasok lain 11/12 Toko Sinar    |   |
|   |             Subtotal Rp 52.000       |   |
|   +--------------------------------------+   |
|              [ + Pilih dari katalog ]        |
+----------------------------------------------+
| Biaya lain & diskon              v           |
+----------------------------------------------+
| Total pembelian        Rp 92.000             |
| Dibayar                [92.000    ]          |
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
- **Pemasok adalah field wajib pertama yang harus diisi.** Ia sengaja
  diletakkan sebelum daftar barang karena nama pemasok menentukan harga mana
  yang akan diisi otomatis; mengisi barang lebih dulu lalu mengganti pemasok
  membuat harga terisi ulang dan membingungkan.
- Label memakai tanda `*` setelah teks (`Pemasok *`) plus hint `wajib` lewat
  `semantics` supaya TalkBack membacakannya. Pesan `Pemasok wajib diisi` hanya
  muncul setelah user menekan **Simpan** atau setelah field pernah disentuh
  lalu dikosongkan - jangan menyala saat form baru dibuka.
- Baris barang adalah kartu, bukan tabel, supaya tidak perlu scroll horizontal
  di layar 5".
- Tiap baris punya tombol hapus berlabel teks "Hapus" (bukan hanya ikon tempat
  sampah), dengan tap target 48 dp.
- `+ Pilih dari katalog` adalah **satu-satunya** cara menambah baris. Sheet
  berisi produk katalog dengan pencarian nama, dikelompokkan seperti urutan
  katalog (`position`), bukan abjad. Bisa centang beberapa produk sekaligus,
  lalu `Tambahkan N barang`.
- Produk yang sudah ada di daftar ditandai `sudah di daftar` dan tidak bisa
  dicentang lagi. Tidak ada penggabungan qty otomatis, karena qty baru
  ditentukan setelah baris masuk.
- Nama dan satuan baris disalin dari produk katalog saat baris dibuat. Nama di
  baris **tidak bisa diedit**; kalau namanya salah, perbaiki di Katalog.
- Satuan (mis. `pcs` -> `kg`) dan qty tetap bisa diubah per baris, karena satu
  produk katalog bisa dibeli dalam satuan berbeda. Mengubah satuan ikut
  mengubah kunci riwayat harga.
- Harga satuan **tidak** diambil dari harga jual katalog. Harga diisi dari
  riwayat pembelian (§6.5); bila belum ada riwayat, field harga kosong dengan
  hint `harga belum pernah dicatat`. Harga jual katalog adalah angka lain dan
  tidak boleh dipakai sebagai harga kulakan.
- Kalau katalog masih kosong, sheet menampilkan keadaan kosong dengan tombol
  `Buka Katalog`; form pembelian tidak menawarkan jalan pintas membuat produk
  baru.
- Barang gratis (harga 0) diperbolehkan (mis. bonus), subtotal tampil `0`.
- Perubahan harga/qty langsung memperbarui subtotal; tidak ada tombol hitung
  manual.
- Saat keyboard muncul, field yang difokus dijaga di atas IME (`imePadding()`
  + `BringIntoViewRequester`).
- Lebar >= 840 dp (tablet/landscape): form dua kolom (barang di kiri; biaya,
  total, simpan di kanan), bukan melebar satu kolom.
- Detail sheet pemilih barang (struktur, keadaan kosong, aturan pilih, test
  tag) ada di §6.3a; perubahan form Katalog ada di §6.3b.

### 6.3a Sheet "Pilih dari katalog"

Ini **satu-satunya** jalan menambah barang, jadi paling sering dibuka. Bentuknya
mengikuti sheet "Tambah item" di form order (`AddItemsSheetContent`): header
dengan `Batal` di kiri, judul di tengah, daftar yang scroll sendiri, dan footer
tombol aksi yang tetap di bawah. Tujuannya user tidak perlu belajar dua pola
sheet berbeda di aplikasi yang sama.

```
+----------------------------------------------+
| Batal        Pilih dari katalog              |
|                                              |
| [ Cari barang...                    ]        |
|                                              |
| KATALOG                                      |
|                                              |
| [x] Gula pasir                      10/12    |
|     kg   16.000   Pasar Pagi                 |
| [ ] Tepung beras                             |
|     kg   belum ada harga                     |
| [x] Telur                           11/12    |
|     dus  52.000   Toko Sinar                 |
| [ ] Pempek bulat   sudah di daftar           |
|                                              |
| 2 dipilih          [ Tambahkan 2 barang ]    |
+----------------------------------------------+
```

#### Struktur sheet

| Bagian | Isi | Tinggi / perilaku |
| --- | --- | --- |
| Header | `Batal` di kiri, judul `Pilih dari katalog` di tengah, sisi kanan dibiarkan kosong sebagai penyeimbang | 56 dp, tidak ikut scroll |
| Pencarian | `OutlinedTextField` dengan ikon kaca pembesar, tombol `X` muncul saat ada teks | 56 dp + margin 8 dp |
| Judul bagian | teks kecil `KATALOG` | 24 dp |
| Daftar | `LazyColumn`, `key = { it.id }` | sisa ruang, scroll sendiri |
| Footer | jumlah terpilih di kiri, tombol utama di kanan | 72 dp + inset navigasi |

Sheet memakai `skipPartiallyExpanded = true` dan tinggi 92% layar, sama seperti
sheet order. Tidak ada tombol simpan di header; satu aksi tunggal di footer
supaya tidak ada dua tombol yang bersaing.

Teks jumlah di footer memakai bentuk ringkas `2 dipilih` (bukan `2 barang
dipilih`) supaya muat di layar 360 dp bersama tombol; TalkBack tetap membacakan
bentuk panjangnya (lihat bagian Aksesibilitas).

#### Anatomi satu baris

```
[x] Gula pasir                      10/12
    kg   16.000   Pasar Pagi
```

| Elemen | Aturan |
| --- | --- |
| Baris | tinggi minimal 56 dp, seluruh baris bisa diketuk (`toggleable`) |
| Checkbox | 48 dp tap target, `Material 3` `Checkbox` dengan `colors.accent` |
| Nama | `maxLines = 1`, ellipsis bila panjang; teks penuh tetap dibacakan TalkBack |
| Baris kedua | satuan awal (`purchase_unit`) + harga terakhir + nama pemasok, satu baris |
| Tanggal | `dd/MM` di kanan atas, warna `textSecondary` |
| Tanpa riwayat | teks `belum ada harga` warna `textSecondary`, **bukan** `0` |
| Sudah ada di daftar | baris `enabled = false`, checkbox kosong, label kecil `sudah di daftar`, opacity 0.5 |
| Terpilih | checkbox terisi + nama `SemiBold`; bukan hanya warna latar |

Label `sudah di daftar` mencegah user mengira checkbox gagal berfungsi. Tanpa
keterangan, baris yang tidak merespons terasa seperti bug.

#### Keadaan sheet

| Keadaan | Tampilan | Aksi |
| --- | --- | --- |
| Katalog punya produk | daftar baris sesuai urutan katalog | centang lalu `Tambahkan N barang` |
| Katalog kosong | ikon + "Katalog masih kosong" + "Tambahkan bahan atau produk dulu di layar Katalog, lalu kembali ke sini." | `Buka Katalog` |
| Pencarian tanpa hasil | `Tidak ada barang cocok dengan "X".` | `Hapus pencarian` |
| Semua produk sudah di daftar | `Semua barang katalog sudah masuk daftar pembelian ini.` | `Tutup` |
| Gagal baca katalog | banner `Katalog gagal dimuat` | `Coba lagi` |

```
+----------------------------------------------+
| Batal        Pilih dari katalog              |
|                                              |
| [ Cari barang...                    ]        |
|                                              |
|            ( ikon katalog )                  |
|                                              |
|          Katalog masih kosong                |
|                                              |
| Tambahkan bahan atau produk dulu di          |
| layar Katalog, lalu kembali ke sini.         |
|                                              |
| [          Buka Katalog          ]           |
+----------------------------------------------+
```

```
+----------------------------------------------+
| Batal        Pilih dari katalog              |
|                                              |
| [ Cari barang... "tepung"       X ]          |
|                                              |
|   Tidak ada barang cocok dengan "tepung".    |
|                                              |
| [         Hapus pencarian        ]           |
+----------------------------------------------+
```

Larangan: jangan pernah menampilkan daftar kosong tanpa penjelasan dan tanpa
tombol keluar. Setiap keadaan kosong wajib punya satu aksi jelas.

#### Aturan pemilihan

1. **Multi-pilih.** Satu kunjungan sheet bisa menambah beberapa barang, karena
   belanja biasanya 5-10 baris sekaligus.
2. **Tombol footer tidak di-disable saat 0 terpilih.** Label berubah menjadi
   `Tambahkan barang` tanpa angka, dan saat diketuk muncul pesan
   `Pilih minimal satu barang` tepat di atas tombol. Tombol mati tanpa
   penjelasan membuat user menebak-nebak.
3. **Pilihan bertahan saat pencarian berubah.** Mengetik lalu menghapus kata
   kunci tidak boleh menghilangkan centang.
4. **Pilihan bertahan saat rotasi**, disimpan di `rememberSaveable`
   (`Set<String>` id produk).
5. **`Batal`, tombol back, atau geser sheet ke bawah membuang semua centang.**
   Ini disengaja: barang masuk daftar hanya lewat tombol footer.
6. **Tidak ada penggabungan qty otomatis** untuk produk yang sudah ada di
   daftar. Qty ditentukan setelah baris masuk, jadi menggabung akan mengubah
   angka yang sudah diketik user tanpa izin.

#### Pencarian dan urutan

- Urutan default mengikuti `position` katalog, sama dengan layar Katalog,
  **bukan** abjad. User hafal posisi barangnya sendiri.
- Pencarian mencocokkan nama dan subjudul (`contains`, tanpa peduli huruf besar
  kecil). Filter dilakukan di memori atas `Flow` katalog, jadi tidak ada query
  DB per ketikan dan tidak perlu debounce.
- Saat pencarian aktif, urutan tetap `position`; jangan mengurutkan ulang per
  skor kecocokan karena posisi baris yang berpindah membuat salah ketuk.
- Kolom pencarian **tidak** mencari harga atau nama pemasok.
- Bahan dan produk jualan **tidak** dipisah menjadi dua bagian. Untuk belanja,
  keduanya sederajat; memisah hanya menambah judul dan menggulir. Produk dengan
  `visible_in_order = 0` cukup diberi label kecil `bahan` di barisnya.

#### Kenapa tidak ada input nama bebas dan tidak ada tombol "buat barang baru"

Kalau sheet punya jalan pintas membuat produk, user akan membuat produk duplikat
saat buru-buru mencatat belanja, dan itulah sumber nama bercabang yang membuat
riwayat harga pecah. Satu-satunya jalan keluar adalah `Buka Katalog`, dan form
pembelian tetap menyimpan isian saat user kembali.

#### Keyboard dan fokus

- Kolom pencarian **tidak** auto-focus saat sheet terbuka. Auto-focus
  memunculkan keyboard dan menutupi separuh daftar sebelum user melihat isinya.
- Saat user mengetuk kolom pencarian, daftar memakai `imePadding()` supaya
  baris terakhir tetap bisa digulir ke atas keyboard.
- `ImeAction.Search` menutup keyboard, tidak men-submit apa pun.

#### Layar lebar

Di lebar >= 840 dp sheet menjadi panel di tengah dengan lebar maksimum 640 dp,
bukan melebar penuh. Daftar tetap satu kolom; dua kolom membuat urutan
`position` sulit diikuti mata.

#### Aksesibilitas

- Baris memakai `Modifier.toggleable(role = Role.Checkbox)` dengan
  `contentDescription` lengkap, mis.
  `Gula pasir, kg, 16.000, terakhir 10/12 Pasar Pagi`.
- Baris yang tidak aktif memakai `stateDescription = "sudah di daftar"`, jadi
  TalkBack menyebut alasannya.
- Jumlah terpilih diumumkan lewat `liveRegion = LiveRegionMode.Polite` saat
  berubah, mis. `2 barang dipilih`.
- Kontras teks `belum ada harga` tetap >= 4.5:1; jangan pakai abu-abu tipis.
- Target sentuh minimal 48 dp dengan jarak antar baris minimal 8 dp.

#### Test tag

| Tag | Elemen |
| --- | --- |
| `purchase-picker-sheet` | akar sheet |
| `purchase-picker-search` | kolom pencarian |
| `purchase-picker-row-<id>` | baris produk |
| `purchase-picker-confirm` | tombol footer |
| `purchase-picker-empty-catalog` | keadaan katalog kosong |
| `purchase-picker-open-catalog` | tombol `Buka Katalog` |

#### Performa

- `LazyColumn` dengan `key = { it.id }`; centang disimpan di
  `mutableStateMapOf<String, Boolean>` atau `Set<String>` yang di-`remember` /
  `rememberSaveable`, bukan state per baris di dalam item.
- Jangan menghitung ulang harga semua baris tiap centang. Harga datang dari
  saran per `(produk, satuan)` yang di-cache, bukan per ketukan.
- Lookup dijalankan lazy **dan** digabung: hanya baris yang dikomposisi
  `LazyColumn` yang meminta harga, lalu request ditampung dan dikirim sebagai
  satu panggilan batch (`onSuggestPrices`) per jendela 120 ms atau 8 baris.
  Rust membuka file read-only sekali per batch dan memakai satu prepared
  statement untuk semua pasangan (`suggest_purchase_prices_from_db`).
- Hasil terukur 2026-12-30 di emulator `KartaTablet_API34` (arm64, arm64-v8a):
  - 10 pasangan: jalur per-baris **16,12 ms** vs satu batch **1,95 ms**
    (p50, 20 sampel) = **88% hemat**.
  - Buka sheet katalog 200 baris: **10 lookup dalam 2 panggilan batch**,
    ~0,7-1,7 dtk; jalur per-baris butuh 10 panggilan.
  - Delapan swipe sampai ujung daftar: **190 lookup dalam 27-33 panggilan
    batch** (sebelum penggabungan jendela: 136 panggilan). Menjelajah seluruh
    katalog tetap 190 pasangan unik; yang turun adalah jumlah buka koneksi.
  - Satu lookup Rust (8 baris riwayat/produk): p50 1,9-2,2 ms, p95 2,6-3,0 ms.
- Batas yang masih ada: 190 pasangan unik tetap berarti 190 eksekusi statement
  (satu per pasangan) di dalam satu batch. Bila katalog tumbuh jauh melebihi
  200 baris, langkah berikutnya adalah satu query `IN (...)` berkelompok,
  bukan menyalin pemilihan pemasok ke Kotlin.
- Angka frame dari emulator bukan klaim performa HP warung: buka sheet 42-98
  frame dengan 6-9% janky (p50 17 ms), scroll 34-84 frame dengan 25-68% janky
  dan p90 117-450 ms. Emulator memakai renderer software dan hanya me-render
  puluhan frame untuk 8 swipe; angka dipakai sebagai pembanding regresi.
  Perangkat fisik (`SM-A176B`) belum terpasang saat pengukuran, jadi klaim
  FPS di HP warung **belum terverifikasi**.
- Katalog warung realistis ratusan baris; ini jauh di bawah batas yang butuh
  paging. Bila nanti melewati 2.000 baris, tambahkan paging, bukan sekarang.

### 6.3b Perubahan form Katalog

Karena barang pembelian hanya berasal dari katalog, form Katalog ikut berubah.
Ini bukan fitur baru, hanya dua kontrol tambahan di sheet produk yang sudah ada
(`CatalogProductSheet` di `CatalogScreen.kt`).

```
+----------------------------------------------+
| Batal           Produk baru                  |
|                                              |
| Nama produk                                  |
| [ Pempek bulat                   ]           |
| Keterangan (opsional)                        |
| [ kira-kira 900 gram             ]           |
| Harga jual (Rp)                              |
| [ 80.000                         ]           |
| Rp 80.000                                    |
|                                              |
| Satuan beli                                  |
| [pcs] [kg] [gram] [liter] [dus] [pack] >     |
|                                              |
| [x] Tampilkan di form order                  |
|     Matikan untuk bahan yang tidak dijual    |
|     ke pelanggan.                            |
|                                              |
| [     Batal     ] [     Simpan     ]         |
+----------------------------------------------+
```

| Kontrol | Aturan |
| --- | --- |
| `Satuan beli` | `FilterChip` horizontal-scroll, satu terpilih, default `pcs`; menentukan `purchase_unit` |
| `Tampilkan di form order` | `Switch` di kanan, default ON, seluruh baris bisa diketuk (48 dp) |

Subteks `Tampilkan di form order` saat OFF: `Hanya dipakai saat mencatat pembelian.`
Saat ON: `Bisa dipilih saat membuat pesanan.`

Karena bahan biasanya tidak dijual, keadaan switch OFF juga mengubah field harga:

```
+----------------------------------------------+
| Batal           Produk baru                  |
|                                              |
| Nama produk                                  |
| [ Gula pasir                     ]           |
| Keterangan (opsional)                        |
| [ 1 kg                           ]           |
| Harga jual (opsional)                        |
| [                                ]           |
| Tidak dipakai bila barang tidak              |
| dijual ke pelanggan.                         |
|                                              |
| Satuan beli                                  |
| [pcs] [kg] [gram] [liter] [dus] >            |
|                                              |
| [ ] Tampilkan di form order                  |
|     Hanya dipakai saat mencatat              |
|     pembelian.                               |
|                                              |
| [     Batal     ] [     Simpan     ]         |
+----------------------------------------------+
```

Catatan: form katalog **tidak** mendapat switch `Tampilkan di laporan`. Sesuai
keputusan 2026-12-19 (`docs/report-product-visibility-decision.md`), flag
`show_in_report` diatur dari laci `Produk di laporan` di tab Per Produk, supaya
tidak ada dua kontrol penuh untuk satu flag yang sama. Sheet ini hanya
menambah dua kontrol baru: `Satuan beli` dan `Tampilkan di form order`.

#### Validasi yang ikut berubah

Saat ini `CatalogScreen` menolak simpan bila `price <= 0`. Itu tidak berlaku
untuk bahan:

- `visibleInOrder = true` -> `price > 0` tetap wajib (harga jual masuk struk).
- `visibleInOrder = false` -> `price` **boleh 0**, dan field harga diberi label
  `Harga jual (opsional)` dengan hint `Tidak dipakai bila barang tidak dijual`.

Tanpa pengecualian ini user terpaksa mengisi harga jual palsu untuk gula atau
gas, dan angka palsu itu bisa bocor ke laporan.

#### Indikator di daftar Katalog

- Baris dengan `visibleInOrder = false` menampilkan label kecil `bahan` di
  samping harga, warna `textSecondary`. Tanpa badge untuk produk normal.
- Harga yang 0 untuk bahan ditampilkan `-`, bukan `Rp 0`, supaya tidak terlihat
  seperti produk gratis.

```
+----------------------------------------------+
| Katalog                      [ + Produk ]    |
|                                              |
| [ Gula pasir                    ]  bahan   - |
| kg                                           |
|                                              |
| Pempek bulat                       80.000    |
| porsi                                        |
|                                              |
| Telur                           bahan 62.000 |
| dus                                          |
+----------------------------------------------+
```

#### Menghapus produk yang sudah dipakai di pembelian

Dialog konfirmasi yang ada tetap dipakai, dengan satu kalimat tambahan:
`Riwayat pembelian yang memakai produk ini tetap tersimpan.`

Setelah dihapus, produk hilang dari sheet pilihan tetapi baris pembelian lama
tetap tampil dengan nama tersimpan (snapshot). Tanpa kalimat ini user takut
menghapus karena mengira riwayat ikut hilang.

### 6.4 Sheet "Biaya lain & diskon"

Boleh berupa `ModalBottomSheet` seperti modal order:

| Field | Aturan |
| --- | --- |
| Ongkir | nominal rupiah, format titik ribuan |
| Diskon | nominal rupiah, **tidak boleh** lebih besar dari subtotal + ongkir |
| Catatan | teks bebas, maks 200 karakter, boleh kosong |

Pesan validasi tampil **di bawah field** yang salah, bukan hanya di atas form.

### 6.5 Harga otomatis per pemasok

Ini bagian yang membuat harga "ikut pemasok". Aturan intinya: **harga tidak
pernah dipaksa sama antar pemasok**, tetapi user tidak perlu mengetik ulang bila
harga itu sudah pernah dicatat.

#### Urutan sumber harga (3 lapis)

Saat baris barang baru masuk dari katalog, sistem mencari harga dengan urutan
berikut dan berhenti di lapis pertama yang ketemu. Kunci pencarian adalah
**`product_id` + satuan**, bukan teks nama:

| Lapis | Sumber | Kapan dipakai | Label bantuan di kartu |
| --- | --- | --- | --- |
| 1 | **Pemasok yang sedang dipilih** | pemasok terisi dan ada riwayat produk ini di satuan ini pada pemasok itu | `(i) terakhir 10/12 di Pasar Pagi` |
| 2 | **Pemasok lain** | pemasok terisi, tapi riwayat hanya ada di pemasok lain | `(i) pemasok lain 11/12 Toko Sinar` |
| 3 | **Tanpa pemasok (data lama)** | belum ada riwayat berpemasok sama sekali; hanya berasal dari pembelian lama yang pemasoknya kosong | `(i) tanpa pemasok 09/12` |

Harga jual di `catalog_products.price` **tidak pernah** dipakai sebagai lapis
harga. Angka itu harga jual ke pelanggan; memakainya sebagai harga kulakan akan
mengisi field dengan angka yang salah dan terlihat sah.

Lapis 3 tidak akan pernah berasal dari pembelian **baru**, karena pemasok wajib
diisi. Ia dipertahankan hanya supaya barang yang riwayatnya cuma ada di
pembelian lama (sebelum aturan wajib pemasok) tetap mendapat isi otomatis,
bukan field kosong tanpa penjelasan.

Kalau lapis 2 yang dipakai, harga tetap masuk ke field dan user **boleh
langsung mengubahnya**. Yang tersimpan nanti adalah harga hasil ketikan user
untuk pemasok yang dipilih sekarang, bukan harga milik pemasok lain.

#### Kapan pengisian terjadi

| Kejadian | Perilaku |
| --- | --- |
| Baris baru masuk dari sheet katalog | isi harga bila field harga masih kosong (debounce 400 ms agar tidak memblokir sheet) |
| Satuan diubah setelah baris ada | cari ulang hanya bila field harga masih kosong atau masih nilai hasil isi otomatis |
| Pemasok diisi/diubah sebelum harga pernah diketik | cari ulang sesuai pemasok baru |
| Pemasok wajib sudah terisi saat barang ditambahkan | isi otomatis langsung memakai lapis 1/2/3 sesuai ketersediaan riwayat |
| Pemasok diubah setelah user mengetik harga sendiri | **tidak** menimpa; tampilkan saran kecil `Pakai harga Pasar Pagi: 16.000` yang bisa diketuk |
| Beberapa baris ditambahkan sekaligus | tiap baris memakai hasil pencariannya sendiri, dijalankan sekali per baris setelah sheet tertutup |
| Baris diubah dari riwayat pembelian lama | jangan isi otomatis; pertahankan harga tersimpan di baris itu |

Prinsipnya: **isi otomatis hanya menyentuh field yang belum disentuh user**.
Setelah user mengetik angka, harga itu milik user sampai baris dihapus.

#### Kenapa tidak ada dialog konfirmasi

Mengisi harga adalah bantuan, bukan perubahan data tersimpan. Dialog akan
mengganggu saat mencatat 10 baris belanja. Sebagai gantinya:

- Harga hasil isi otomatis ditampilkan dengan warna teks normal, bukan abu-abu,
  supaya tidak terlihat "belum diisi".
- Baris bantuan `(i)` menunjukkan sumber + tanggal, dan bisa diketuk untuk
  melihat riwayat harga barang itu di beberapa pemasok.
- Begitu user mengetik, label bantuan berubah menjadi `(i) diubah manual` agar
  jelas angka bukan hasil sistem.

#### Batas pencocokan

Karena barang hanya berasal dari katalog, pencocokan tidak lagi bergantung pada
ejaan nama. Kuncinya:

1. `product_id` produk katalog (stabil walau nama produk diganti).
2. Satuan kanonik dari daftar tetap (§7.3). Satuan bukan teks bebas, sehingga
   `kg` tidak pernah bercabang menjadi `kilo` atau `KG`.
3. Pasangan `(product_id, satuan)` disimpan di kolom `unit` dan di-index
   bersama `product_id`; tidak ada normalisasi teks saat query.
4. Produk yang sudah dihapus dari katalog tetap punya riwayat, tetapi tidak
   muncul di sheet pilihan. Riwayat itu tidak dipakai lagi sampai produk
   dipulihkan.

Contoh kunci: `(8f1c..., kg)`, `(2a90..., dus)`.

#### Yang harus dihindari

- Jangan menampilkan "harga rata-rata" atau "harga termurah" sebagai isi field.
  Yang diisi adalah **harga terakhir yang benar-benar dibayar**, karena itu yang
  paling mungkin terulang.
- Jangan mengisi otomatis setelah user mengetik, walau pemasok diganti. Itu
  membuat angka user berubah sendiri.
- Jangan menyimpan harga saran ke DB sebelum user menekan simpan. Saran hanya
  hidup di state form.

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

- Pilihan tetap (bukan teks bebas): `pcs`, `kg`, `gram`, `liter`, `dus`,
  `bungkus`, `pack`, `ikat`. Ditampilkan sebagai chip kecil di baris barang.
- Default `pcs` saat baris masuk dari katalog.
- Satuan disimpan per baris (bukan tabel master), tetapi nilainya selalu salah
  satu dari daftar di atas. Alasannya: satuan ikut menentukan kunci riwayat
  harga (§6.5), jadi varian ejaan akan memecah riwayat tanpa manfaat.
- Bila pemilik butuh satuan lain, daftar ini ditambah di kode (satu konstanta),
  bukan diketik bebas oleh user.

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

### 8.1 Room v19

Dua entity baru, mengikuti gaya `OrderEntity`/`OrderItemEntity` (snapshot, bukan
join yang bisa berubah):

```sql
CREATE TABLE purchases (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    supplier_name TEXT NOT NULL,        -- wajib untuk baris baru; '' hanya data lama
    supplier_key TEXT NOT NULL,         -- hasil normalisasi supplier_name; '' hanya data lama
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
CREATE INDEX index_purchases_supplier_key ON purchases(supplier_key, purchased_at DESC);

CREATE TABLE purchase_items (
    id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
    purchase_id INTEGER NOT NULL,
    product_id TEXT NOT NULL,           -- id produk katalog, tanpa FK (lihat catatan)
    name TEXT NOT NULL,                 -- salinan nama saat transaksi (snapshot)
    unit TEXT NOT NULL,                 -- salah satu satuan kanonik, mis. "kg"
    qty_milli INTEGER NOT NULL,
    unit_price INTEGER NOT NULL,
    subtotal INTEGER NOT NULL,
    position INTEGER NOT NULL,
    FOREIGN KEY(purchase_id) REFERENCES purchases(id) ON DELETE CASCADE
);
CREATE INDEX index_purchase_items_purchase_id ON purchase_items(purchase_id);
CREATE INDEX index_purchase_items_product_unit ON purchase_items(product_id, unit);
```

Alasan memilih `INTEGER` (bukan `TEXT` mentah seperti `orders.discount_percent`):

- Tidak ada kebutuhan memutar ulang teks form; semua nilai sudah numerik.
- Ringkasan Rust menjumlahkan langsung tanpa parsing.
- Perbandingan `paid_idr >= total_idr` untuk status Lunas jadi murah.

`purchase_items.product_id` **tidak** diberi foreign key ke `catalog_products`,
sama seperti `order_items`. Kalau produk dihapus, riwayat belanja dan utang
tetap harus bisa dibaca; snapshot `name`/`unit` sudah cukup untuk menampilkan
nota lama.

Kenapa hanya `supplier_key` yang jadi kolom turunan:

- Pemasok tetap teks bebas (tetapi **wajib diisi**), jadi `Toko Sinar`,
  `toko  sinar`, dan `toko-sinar` harus dianggap sama. Normalisasi dilakukan
  **sekali saat simpan**, bukan dihitung ulang di setiap query.
- Kunci disimpan sebagai teks jadi SQLite bisa memakai index; tidak ada
  `LOWER()`/`TRIM()` di klausa `WHERE` yang membatalkan index.
- Kunci **ditulis oleh Kotlin** (satu-satunya penulis DB) memakai fungsi murni
  yang sama dengan form. Rust hanya membaca kunci tersimpan, tidak pernah
  menghitung ulang, sehingga tidak ada dua versi normalisasi yang bisa berbeda.
- Barang tidak butuh kunci teks karena sudah punya `product_id` dari katalog.
  Pasangan `(product_id, unit)` di-index langsung, jadi pencocokan harga tidak
  lagi bergantung pada ejaan nama.

Aturan wajib pemasok di sisi tulis:

- `PurchaseDraft.toEntity` dan `PurchaseRepository.save` menolak
  `supplier_name` yang kosong setelah `trim()` (lempar `IllegalArgumentException`
  atau kembalikan hasil validasi gagal; form sudah memvalidasi lebih dulu,
  repository adalah jaring pengaman).
- `supplier_key` hasil `normalizeSupplierKey(supplierName)` tidak boleh string
  kosong untuk baris baru. Bila kosong, simpan ditolak - jangan menyimpan baris
  tanpa kunci.
- Tidak ada `CHECK` constraint di SQLite untuk aturan ini: data lama dan hasil
  import file versi lama harus tetap bisa masuk dengan `supplier_name = ''`.
  Penegakan ada di Kotlin (satu-satunya penulis DB), bukan di skema.

### 8.1a Kolom baru di `catalog_products`

Karena barang pembelian **wajib** produk katalog, katalog perlu dua kolom
tambahan supaya (a) bahan yang tidak dijual tidak mengotori form order, dan
(b) satuan beli punya nilai awal yang benar:

```sql
ALTER TABLE catalog_products ADD COLUMN visible_in_order INTEGER NOT NULL DEFAULT 1;
ALTER TABLE catalog_products ADD COLUMN purchase_unit TEXT NOT NULL DEFAULT 'pcs';
```

| Kolom | Arti | Default |
| --- | --- | --- |
| `visible_in_order` | `0` = produk hanya untuk pembelian (bahan), tidak muncul di form order | `1` (perilaku lama tidak berubah) |
| `purchase_unit` | satuan awal saat produk dipilih di form pembelian | `pcs` |

Alasannya: warung pempek membeli gula, tepung, dan ikan yang **tidak dijual**
langsung. Tanpa `visible_in_order`, semua bahan itu ikut muncul di layar order
dan membuat daftar produk penjualan penuh barang yang tidak bisa dipesan.
Dengan kolom ini, satu katalog tetap menjadi satu-satunya daftar barang, dan
form order cukup menambah filter `visible_in_order = 1`.

`purchase_unit` mencegah riwayat harga pecah: tanpa nilai awal, setiap pembelian
gula harus diubah manual dari `pcs` ke `kg`, dan satu kelalaian menghasilkan
kunci riwayat baru yang kosong.

Di form Katalog, tambah satu checkbox **"Tampilkan di form order"** (default
tercentang) plus pemilih satuan beli. Produk yang tidak dicentang diberi label
kecil `bahan` di daftar katalog. Form katalog tidak mendapat switch laporan:
flag `show_in_report` diatur dari laci `Produk di laporan` di tab Per Produk
(`docs/report-product-visibility-decision.md`).

Kedua flag jangan dicampur artinya:

| Flag | Menyembunyikan produk dari | Tidak berpengaruh ke |
| --- | --- | --- |
| `show_in_report` (sudah ada, diatur di laci Laporan) | tab Per Produk di Laporan | form order, form pembelian |
| `visible_in_order` (baru, diatur di form Katalog) | form order | Laporan, form pembelian |

Titik kode yang ikut berubah:

- `CatalogProductEntity`: tambah `visibleInOrder: Boolean = true` dan
  `purchaseUnit: String = "pcs"`.
- `CatalogDao`: query untuk form order memakai `WHERE visible_in_order = 1`;
  query untuk sheet pembelian **tidak** memfilter kolom itu.
- `CatalogScreen`: tambah checkbox + pemilih satuan di form produk, dan label
  `bahan` pada baris yang tidak tampil di order.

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

- `MonitorDatabase.VERSION` 18 -> 19.
- `MIGRATION_18_19`: `CREATE TABLE` + `CREATE INDEX` persis seperti di atas,
  ditambah dua `ALTER TABLE catalog_products` (§8.1a).
- Schema export ikut ditulis ulang (`exportSchema = true` sudah aktif).
- `rust-core/report-engine/src/db.rs`: `MAX_SCHEMA` 18 -> 19 pada task yang sama
  (aturan `AGENTS.md` §4 butir 6). `MIN_SCHEMA` tetap 8.
- Tidak ada perubahan pada `orders` dan `order_items`. `catalog_products` hanya
  bertambah dua kolom dengan default, jadi baris lama otomatis valid.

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

    @Query("SELECT COUNT(*) FROM purchases WHERE supplier_key = ''")
    suspend fun countWithoutSupplier(): Int

    @Query(
        "SELECT * FROM purchase_items " +
            "WHERE product_id = :productId AND unit = :unit " +
            "ORDER BY id DESC LIMIT :limit"
    )
    suspend fun priceHistory(
        productId: String,
        unit: String,
        limit: Int = 30,
    ): List<PurchaseItemEntity>
}
```

`save` menghapus baris lama (`DELETE FROM purchase_items WHERE purchase_id = ?`)
lalu menulis ulang semua baris dalam satu transaksi, pola sama seperti
`OrderRepository.save`.

`recentSuppliers` tetap memakai `WHERE supplier_name <> ''` sebagai penjaga
data lama: baris tanpa pemasok tidak boleh muncul sebagai saran di dropdown
pemasok. `countWithoutSupplier` hanya untuk pemeriksaan data lama (dipakai di
test dan di layar Pengaturan bila nanti perlu menawarkan pelengkapan pemasok);
bukan untuk memblokir apa pun.

`priceHistory` hanya untuk sheet riwayat harga; query sumber saran harga ada di
§8.6 supaya bisa dipakai Rust dan Kotlin dengan hasil yang sama.

### 8.5 Kenapa belum ada stok

Pelacakan stok butuh minimal: satuan konversi (kg vs gram), opname, dan
penyesuaian manual. Kalau dipaksa sekarang, angka stok cepat salah dan user
berhenti percaya. Untuk v1, pembelian hanya mencatat uang keluar. Opsi fase 2
dicatat di §14.

### 8.6 Riwayat harga per pemasok (tanpa tabel harga terpisah)

Supaya isi otomatis §6.5 mungkin, sistem butuh "harga terakhir barang X".
Pertanyaannya: apakah perlu tabel `supplier_prices` sendiri?

**Keputusan: tidak.** Riwayat harga sudah tersimpan lengkap di
`purchase_items.unit_price` + `purchases.supplier_key`. Menambah tabel harga
akan menduplikasi sumber kebenaran dan berisiko basi (tabel harga bilang
17.000, padahal pembelian terakhir 16.000). Query agregat cukup cepat dengan
index.

Query saran harga (dipakai Rust):

```sql
SELECT pi.unit_price, pi.name, pi.unit,
       p.supplier_name, p.supplier_key, p.purchased_at
FROM purchase_items pi
JOIN purchases p ON p.id = pi.purchase_id
WHERE pi.product_id = ?1
  AND pi.unit = ?2
  AND pi.unit_price > 0
ORDER BY p.purchased_at DESC, pi.id DESC
LIMIT 8
```

`product_id` + `unit` adalah kunci riwayat (lihat §6.5). Karena barang wajib
produk katalog, tidak ada lagi risiko `gula` tidak cocok dengan `gula pasir`;
yang tersisa hanya risiko satuan berbeda, dan itu justru harus dipisah.

Index yang dipakai: `purchase_items(product_id, unit)` dan
`purchases(purchased_at, id)` untuk join balik. `LIMIT 8` cukup: delapan baris
terakhir hampir selalu memuat pemasok yang sedang dipilih, kalau tidak ada
berarti memang belum pernah beli di sana.

Aturan pemilihan (dilakukan Rust, bukan UI):

1. Ambil `LIMIT 8` baris terbaru untuk `(product_id, unit)`.
2. Bila `supplier_key` terisi: pilih baris pertama yang `supplier_key`-nya sama.
3. Bila tidak ada yang sama: pilih baris pertama (paling baru) dan tandai
   `OtherSupplier`.
4. Bila `supplier_key` kosong, kemungkinan hanya dua: form baru yang belum
   mengisi pemasok (baris harga belum perlu dicari), atau pembelian lama tanpa
   pemasok yang sedang diubah. Untuk kasus kedua, tetap pakai baris terbaru dan
   tandai `OtherSupplier` dengan `supplierName` aslinya (`""` bila memang tidak
   ada). Fungsi ini tidak pernah menolak karena pemasok kosong; penolakan
   terjadi di form saat simpan.
5. Tidak ada baris -> `null`, field harga dibiarkan kosong.

`unit_price > 0` disengaja: baris bonus (harga 0) tidak boleh menjadi isi
otomatis, karena 0 bukan harga beli normal.

Batas yang disadari:

- Barang dengan satuan berbeda tidak dicocokkan, walau produknya sama. Harga
  per kg tidak boleh mengisi harga per gram; itu memang perilaku yang benar.
- Produk yang dihapus dari katalog tidak lagi muncul di sheet pilihan, jadi
  riwayatnya berhenti dipakai sampai produk dipulihkan. Ini konsekuensi
  disengaja dari keputusan "barang hanya dari katalog".
- Query ini tidak menyentuh `catalog_products` sama sekali. Harga jual katalog
  tidak pernah menjadi sumber harga beli; katalog hanya sumber nama, satuan
  awal, dan `product_id`.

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
berikutnya, bukan sekarang, supaya migrasi v19 tetap kecil.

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

### 9.3 Kontrak FFI: saran harga per pemasok

Satu fungsi lagi, dipanggil setiap kali baris barang ditambahkan, satuan
diubah, atau pemasok diubah (setelah debounce 400 ms):

```rust
// rust-core/core-ffi/src/purchase.rs
#[uniffi::export]
pub fn suggest_purchase_price_from_db(
    db_path: String,
    product_id: String,     // wajib, dari produk katalog
    unit: String,           // salah satu satuan kanonik, mis. "kg"
    supplier_key: String,   // kosong hanya saat form belum diisi / data lama
) -> Result<Option<PriceSuggestion>, ReportError>
```

```kotlin
enum class PriceSuggestionMatch { SameSupplier, OtherSupplier }

data class PriceSuggestion(
    val priceIdr: Long,
    val supplierName: String,     // "" hanya untuk pembelian lama tanpa pemasok
    val purchasedAt: Long,        // epoch millis UTC
    val match: PriceSuggestionMatch,
)
```

Aturan kontrak:

- `Option::None` dipetakan ke `null`; Kotlin tidak mengisi field harga dan
  menyembunyikan baris bantuan.
- Fungsi ini **read-only** dan tidak menulis apa pun. Tidak ada cache di Rust;
  SQLite sudah cukup cepat untuk query ber-index.
- Hasil tidak disimpan ke state persisten. Kalau user menutup form, saran
  hilang; itu memang yang diinginkan.
- Fungsi ini tidak dipanggil saat mengubah pembelian lama yang barisnya sudah
  punya harga, supaya harga tersimpan tidak tertimpa.
- Fungsi ini **tidak** memvalidasi wajib pemasok. Validasi adalah urusan form
  dan repository Kotlin, supaya satu aturan tidak hidup di dua tempat.
- Format tanggal untuk label bantuan dilakukan Kotlin (`dd/MM`), Rust hanya
  mengirim epoch millis. Ini menjaga Rust bebas dari urusan locale.

Kenapa keputusan pemilihan ada di Rust: aturan "pemasok sama menang, kalau tidak
ada pakai yang terbaru" adalah logika bisnis. Kalau ditaruh di Compose, aturan
itu bercabang dua dengan layar lain yang mungkin memakainya nanti.

#### Varian batch (2026-12-30)

Picker memakai varian batch supaya satu jendela baris tidak membuka file
read-only berkali-kali:

```rust
#[uniffi::export]
pub fn suggest_purchase_prices_from_db(
    db_path: String,
    requests: Vec<PriceLookupRequest>,  // product_id + unit
    supplier_key: String,
) -> Result<Vec<Option<PriceSuggestion>>, ReportError>
```

- Hasil selaras indeks dengan `requests`; `null` berarti pasangan itu belum
  punya riwayat harga.
- Satu koneksi read-only dan satu prepared statement melayani semua pasangan;
  aturan pemilihan pemasok tetap sama persis dengan varian tunggal (dijaga
  test `batch_price_lookup_matches_the_single_lookup_for_every_pair`).
- `Vec` kosong mengembalikan `Vec` kosong tanpa membuka database. Tabel
  pembelian yang belum ada mengembalikan semua `null`, bukan error.
- Varian tunggal tetap ada karena form memakainya setelah baris dipilih dan
  satuan/pemasok berubah; ia sekarang hanya membungkus batch berisi satu item.

### 9.4 Yang tetap di Kotlin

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
| `FORMAT_VERSION` | 1 -> 3 (v2 untuk sync; v3 menambah pembelian) |
| Import file versi 2 di app lama | ditolak: "File dibuat aplikasi versi lebih baru" |
| Import file versi 1 di app baru | diterima, pembelian kosong (bukan error) |
| Ringkasan preview | tambah baris "Pembelian: N" |
| Baris `catalog` | ikut membawa `visible_in_order` + `purchase_unit`; file versi 1 dianggap `1` dan `pcs` |
| Kolom `supplier_key` | **tidak** ikut file; turunan yang dihitung ulang Kotlin saat import |
| Baris hasil upsert | kunci dihitung dari nama pemasok mentah baris itu, bukan disalin dari file |
| Baris pembelian tanpa pemasok di file | **diterima** (kompatibilitas data lama/versi 1), `supplier_key = ''`, tampil `Tanpa pemasok`; tidak memblokir import, karena import harus bisa memulihkan data apa adanya |
| Baris pembelian baru dibuat lewat form | pemasok wajib; tidak ada jalur UI yang menghasilkan `supplier_name = ''` |
| `purchase_items.product_id` | ikut file apa adanya; produk yang tidak ada di katalog tujuan tetap diimpor sebagai riwayat |

Upsert memakai `id` yang sama seperti pola sekarang; konflik tetap diputuskan
Rust, Kotlin hanya mengeksekusi batch.

File transfer tetap membawa **nama pemasok mentah** (`supplier_name`), bukan
`supplier_key`. Alasannya: kunci adalah hasil normalisasi versi aplikasi
tertentu. Kalau kunci ikut ditulis ke file lalu aturan normalisasi berubah di
versi berikutnya, file lama akan membawa kunci basi dan pemasok yang sama
berhenti dikelompokkan. Dengan menghitung ulang saat import, file lama otomatis
ikut aturan terbaru. Konsekuensinya `TransferWriter` memanggil fungsi
normalisasi yang sama dengan form (satu fungsi murni, bukan dua salinan) sebelum
menulis baris pembelian, dan hasilnya diverifikasi oleh test roundtrip pada
§12.2.

Baris `purchase_items` membawa `product_id`, `name`, `unit` sebagai snapshot.
Kalau produk dengan id itu tidak ada di katalog tujuan (mis. backup dari
perangkat lain yang katalognya berbeda), baris **tetap** diimpor supaya riwayat
belanja dan utang tidak hilang. Baris seperti itu hanya tidak bisa dipakai lagi
sebagai pilihan baru sampai produknya dibuat ulang di katalog.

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
| Pemasok wajib | `supplierName = ""` atau hanya spasi -> simpan ditolak, pesan `Pemasok wajib diisi`; `"  Toko Sinar  "` diterima dan disimpan setelah trim |
| Pemasok wajib pada mode ubah | pembelian lama tanpa pemasok yang disimpan ulang tanpa diisi -> ditolak; setelah diisi -> tersimpan dengan `supplier_key` baru |
| Data lama tanpa pemasok | baris `supplier_name = ''` tetap bisa dibaca, label daftar `Tanpa pemasok`, dan tidak muncul di `recentSuppliers` |
| `PurchaseDraft.toEntity` | `paid` di-clamp ke `total`; `total` = items + ongkir - diskon |
| Saran pemasok | daftar kosong tidak crash; maksimum 20 |
| `normalizeSupplierKey` | `Toko Sinar`, `toko  sinar`, `toko-sinar` menghasilkan kunci sama |
| Pilihan satuan kanonik | hanya satuan di daftar §7.3 yang diterima; nilai lain ditolak validasi |
| Filter katalog order | produk `visible_in_order = 0` tidak muncul di sheet order, masih muncul di sheet pembelian |
| Import katalog versi 1 | baris `catalog` tanpa `visible_in_order`/`purchase_unit` diisi default `1` dan `pcs` |
| Isi otomatis tidak menimpa | harga yang sudah diketik user tidak berubah saat pemasok diganti |
| Isi otomatis boleh menimpa | harga yang masih hasil isi otomatis diganti saat pemasok berubah |
| Baris edit mode | pembelian lama tidak memicu isi otomatis; harga tersimpan dipertahankan |
| Produk sudah dipilih | produk yang sudah ada di daftar tidak bisa dicentang dua kali di sheet |
| `PriceSuggestionMatch.OtherSupplier` | kartu menampilkan label `pemasok lain` + nama pemasok + tanggal `dd/MM` |
| Pilih sheet filter | pencarian mencocokkan nama/subjudul tanpa peduli huruf besar kecil; tanpa hasil -> keadaan `tidak cocok`, bukan daftar kosong |
| Pilih sheet baris nonaktif | produk yang sudah ada di daftar tetap tampil tetapi `enabled = false` dan tidak bisa dicentang |
| Pilih sheet nol pilihan | ketuk footer saat 0 terpilih memunculkan `Pilih minimal satu barang`, sheet tetap terbuka |
| Pilih sheet pilihan bertahan | centang tidak hilang saat query pencarian diketik lalu dihapus |
| Pilih sheet batal | menutup sheet lewat `Batal`/back tidak mengubah daftar barang di form |
| Katalog validasi harga | `visibleInOrder = false` boleh harga 0; `visibleInOrder = true` wajib `> 0` |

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
| `suggest_price_same_supplier` | pemasok sama menang walau ada baris lebih baru dari pemasok lain |
| `suggest_price_fallback_other_supplier` | tidak ada riwayat di pemasok itu -> match `OtherSupplier`, harga terbaru |
| `suggest_price_no_history` | tidak ada baris -> `None`, bukan harga 0 |
| `suggest_price_skips_zero_price` | baris bonus harga 0 dilewati, ambil baris berbayar terakhir |
| `suggest_price_unit_mismatch_no_match` | produk sama, unit `gram` tidak cocok dengan unit `kg` |
| `suggest_price_empty_supplier_key` | `supplier_key` kosong -> ambil baris terbaru apa pun, match `OtherSupplier` |
| `suggest_price_legacy_row_empty_supplier` | baris lama `supplier_name = ''` tetap memberi saran (lapis 3), bukan error |
| `suggest_price_limit_eight` | lebih dari 8 riwayat: hanya 8 terbaru yang dibaca (batas `LIMIT`) |
| `suggest_price_deleted_product_history` | riwayat tetap terbaca by `product_id` walau produk sudah tidak ada di katalog |

### 12.3 Paritas angka

Satu fixture (JSON) berisi 50 pembelian dengan qty desimal "aneh" (0,333;
1,005; 999,999). Test Kotlin menghitung total, test Rust menghitung total, dan
keduanya harus sama persis. Ini yang mencegah pembulatan berbeda antara form dan
ringkasan.

### 12.4 Uji manual (checklist)

- [ ] Dark mode dan light mode: badge status tetap terbaca (kontras >= 4.5:1).
- [ ] Buka form baru, langsung ketuk **Simpan**: pesan `Pemasok wajib diisi`
      muncul di bawah field pemasok dan form tidak tertutup.
- [ ] Isi pemasok dengan spasi saja lalu simpan: tetap ditolak.
- [ ] Simpan berhasil, buka lagi pembelian itu: nama pemasok tampil apa adanya
      (setelah trim), tanpa spasi berlebih di awal/akhir.
- [ ] Keyboard muncul tidak menutupi field qty/harga.
- [ ] Rotasi layar saat form terisi: isian tidak hilang.
- [ ] Proses mati (kill app) saat form terisi: tidak ada data setengah jadi.
- [ ] Simpan 200 pembelian: daftar tetap mulus (60 fps), tanpa jank.
- [ ] Qty `2,5` + harga `17.000` -> subtotal `42.500` dan total benar.
- [ ] Tambah/hapus baris cepat berkali-kali: tidak ada baris hantu.
- [ ] TalkBack: setiap input uang dan qty terbaca dengan label + satuan.
- [ ] Layar 5" (360 dp) dan tablet (>= 840 dp) tidak ada teks terpotong.
- [ ] Ketik harga sendiri lalu ganti pemasok: angka **tidak** berubah, hanya
      muncul saran kecil yang bisa diketuk.
- [ ] Ketuk saran itu: angka berganti ke harga pemasok baru dan label berubah
      jadi `diubah manual`.
- [ ] Barang yang belum pernah dibeli di pemasok mana pun: harga tetap kosong,
      tanpa label bantuan palsu.
- [ ] Produk sama dengan satuan berbeda: harga tidak terisi dari satuan lain.
- [ ] Katalog kosong: sheet pilih barang menampilkan keadaan kosong + tombol
      `Buka Katalog`, bukan daftar kosong tanpa penjelasan.
- [ ] Produk bahan (`visible_in_order = 0`): muncul di sheet pembelian, tidak
      muncul di sheet order.
- [ ] Produk yang sudah ada di daftar: tidak bisa dicentang dua kali.
- [ ] Buka sheet pilih barang: keyboard **tidak** muncul otomatis.
- [ ] Centang 5 barang lalu `Batal`: daftar barang di form tidak berubah.
- [ ] Rotasi layar saat sheet terbuka: centang tetap bertahan.
- [ ] TalkBack: baris yang sudah ada dibacakan `sudah di daftar`, bukan diam.
- [ ] Bahan dengan harga jual 0: tersimpan tanpa pesan error, daftar menampilkan `-`.

## 13. Rencana kerja

Target MVP: bisa mencatat, mengubah, menghapus, dan melihat ringkasan pembelian
di HP. Export/import dan kartu Home masuk fase 2.

### 13.1 Jalur MVP (target 3 jam, siap pakai)

| # | Pekerjaan | Estimasi |
| --- | --- | --- |
| 1 | Room v19: entity, DAO, migrasi (termasuk dua kolom baru katalog), schema export, `MAX_SCHEMA` Rust 19 | 40 mnt |
| 2 | `PurchaseInput.kt` + test JVM murni (qty desimal, subtotal, status) | 25 mnt |
| 3 | Layar daftar ringkas: kartu ringkasan + daftar + empty/loading/error, periode default bulan ini | 30 mnt |
| 4 | Form: tanggal, **pemasok wajib** (+ pesan validasi), sheet pilih dari katalog **single-select tanpa pencarian**, biaya lain, dibayar, simpan | 45 mnt |
| 5 | Navigasi: masuk dari Home/Pengaturan, back, simpan lalu kembali ke daftar | 15 mnt |
| 6 | Gate: `cargo test -p report-engine`, `:app:testDebugUnitTest`, `:app:lintDebug` | 20 mnt |

Total jalur MVP: 175 menit (2 jam 55 menit).

Catatan: langkah 4 sengaja memakai versi sederhana sheet (satu barang per
kunjungan, daftar polos). Versi penuh yang dirancang di §6.3a (pencarian,
multi-pilih, empty state) masuk lewat `4b` di §13.2, sehingga UI akhirnya tidak
perlu dibongkar, hanya ditambah.

### 13.2 Tambahan sampai versi penuh

| # | Pekerjaan | Estimasi |
| --- | --- | --- |
| 2b | `normalizeSupplierKey` + daftar satuan kanonik + test JVM | 10 mnt |
| 2c | `PurchasePriceSuggester` + FFI `suggestPurchasePriceFromDb` + test Rust | 20 mnt |
| 3b | Chip periode (hari ini/minggu/bulan/pilih tanggal) di layar daftar | 10 mnt |
| 4b | Sheet pilih dari katalog versi penuh: pencarian, multi-pilih, keadaan kosong + `Buka Katalog`, test tag | 45 mnt |
| 4c | Isi otomatis harga di baris form (tiga lapis sumber, label `terakhir` / `pemasok lain` / `diubah manual`) | 20 mnt |
| 4d | Form Katalog: pemilih `Satuan beli` + switch `Tampilkan di form order` + validasi harga kondisional + label `bahan` | 20 mnt |
| 5 | Rust `summarizePurchasesFromDb` + binding FFI + test | 20 mnt |
| 6b | Konfirmasi buang perubahan + baris `Pembelian` di Pengaturan | 10 mnt |

Total versi penuh: 175 + 155 = 330 menit (5 jam 30 menit).

Urutan potong yang aman bila waktu mepet, dari yang paling boleh ditunda:

1. `2c` dan `4c` (isi otomatis harga): kirim form dengan harga manual dulu.
   Kolom `supplier_key` dan dua kolom katalog tetap dibuat di migrasi v19
   supaya tidak perlu migrasi tambahan nanti.
2. `3b` (chip periode): default bulan ini sudah cukup untuk MVP.
3. `6b` (baris Pengaturan): pintu masuk dari header Home sudah ada.

Fase 2 (setelah MVP terpakai): kartu Home, tab Laporan, stok sederhana,
lampiran foto nota. Export/import pembelian sudah ikut `FORMAT_VERSION` 3.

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
| R8 | Satuan dipilih beda (`kg` vs `gram`) dari pembelian sebelumnya | harga tidak terisi, user merasa fitur rusak | label bantuan menyebut sebabnya ("belum ada riwayat untuk satuan ini") + satu ketuk untuk melihat riwayat satuan lain |
| R9 | Query saran harga dipanggil tiap perubahan baris | boros CPU/baterai saat menambah banyak baris | debounce 400 ms, index `purchase_items(product_id, unit)`, `LIMIT 8`, tanpa cache; dibatalkan bila form ditutup |
| R10 | Harga pemasok lain terisi lalu user simpan tanpa sadar | harga tercatat milik pemasok yang salah | label `pemasok lain` selalu tampil + nama pemasok asal; angka tetap boleh diubah |
| R11 | Kolom kunci basi karena aturan normalisasi berubah di versi berikutnya | pencocokan harga meleset | kunci dihitung ulang saat import; bila aturan berubah, sediakan backfill sekali jalan di migrasi berikutnya dan catat di `docs/status.md` |
| R12 | Barang yang dibutuhkan belum ada di katalog saat user mau mencatat belanja | user terhenti di tengah form | tombol `Buka Katalog` di empty state sheet, form tetap tersimpan saat kembali; catat sebagai trade-off keputusan "hanya dari katalog" |
| R13 | Produk bahan ikut muncul di form order | kasir melihat barang yang tidak dijual | switch `Tampilkan di form order` (`visible_in_order`) default ON; produk bahan wajib dimatikan sekali saat dibuat |
| R14 | Sheet katalog adalah satu-satunya jalan menambah barang, padahal katalog sering bolong | user buntu, pembelian tidak tersimpan | empty state wajib punya `Buka Katalog`; isian form dipertahankan (`rememberSaveable`) saat pindah layar dan kembali |
| R15 | Pencarian tanpa hasil disangka katalog rusak | user mengira data hilang | pesan menyebut kata kunci yang dicari + tombol `Hapus pencarian`; jangan tampilkan daftar kosong polos |
| R16 | Harga 0 pada bahan disangka barang gratis atau data rusak | user ragu menyimpan | tampil `-` di daftar katalog, bukan `Rp 0`; hint `harga jual opsional` hanya muncul saat `visibleInOrder = false` |
| R17 | `purchase_unit` default `pcs` dipakai apa adanya untuk barang curah | riwayat harga terpecah antara `pcs` dan `kg` | chip satuan di baris form selalu terlihat; ganti satuan tidak menghapus harga yang sudah diketik, hanya memunculkan saran baru |
| R18 | Pemasok wajib membuat user buntu saat lupa/belum tahu nama pemasok | pembelian tidak tersimpan, user menganggap fitur rusak | field punya saran dari riwayat (`recentSuppliers`, maks 20) dan boleh diisi nama kasar (`Pasar`, `Agen gas`); pesan error menyebut field, bukan sekadar menolak simpan |
| R19 | Data lama tanpa pemasok disangka data rusak saat aturan baru berlaku | user bingung melihat `Tanpa pemasok` | label `Tanpa pemasok` diberi warna `textSecondary`; saat pembelian itu dibuka dan disimpan, pemasok wajib diisi sehingga data lama bisa dirapikan bertahap |

Keputusan yang masih terbuka dan sebaiknya dikonfirmasi pemilik produk:

1. Perlu jatuh tempo utang di v1? (rekomendasi: tidak, fase 2)
2. Perlu lampiran foto nota di v1? (rekomendasi: tidak, fase 2)
3. Pemasok **wajib** dan tetap teks bebas. Apakah perlu master pemasok +
   nomor HP? (rekomendasi: belum; teks bebas wajib dulu, master pemasok fase 2
   bila user mulai butuh nomor telepon/alamat)
4. Perlu lihat pembelian di tab Laporan? (rekomendasi: tidak di v1)

## 15. Checklist implementasi

- [x] `PurchaseEntity`, `PurchaseItemEntity`, `PurchaseWithItems`, `PurchaseDao`
      + `MIGRATION_18_19` + `VERSION = 19`.
- [x] `rust-core/report-engine/src/db.rs` `MAX_SCHEMA = 19`; test schema.
- [ ] `PurchaseInput.kt`: sanitasi qty desimal, subtotal, status bayar,
      validasi diskon, validasi `Pemasok wajib diisi`.
- [ ] `normalizeSupplierKey` + daftar satuan kanonik dipakai bersama oleh form,
      `PurchaseRepository`, dan `TransferWriter`; test JVM hijau.
- [ ] `catalog_products` + `visible_in_order` + `purchase_unit`; form Katalog
      punya checkbox `Tampilkan di form order` dan pemilih satuan beli; form
      order memfilter `visible_in_order = 1`.
- [ ] Validasi harga katalog per `visibleInOrder`: `true` wajib `price > 0`,
      `false` boleh 0 dan field berlabel `Harga jual (opsional)`; daftar
      katalog menampilkan label `bahan` dan harga 0 sebagai `-`.
- [ ] Dialog hapus produk menampilkan kalimat
      `Riwayat pembelian yang memakai produk ini tetap tersimpan.`
- [ ] `PurchasePriceSuggester` (Rust) + FFI `suggestPurchasePriceFromDb`:
      pemasok sama menang, fallback pemasok lain, `None` bila tidak ada
      riwayat, lewati harga 0, kunci `product_id` + `unit`.
- [ ] Isi otomatis harga di form: debounce 400 ms, hanya sentuh field yang
      belum disentuh user, label bantuan `terakhir` / `pemasok lain` /
      `diubah manual`, saran ketuk saat pemasok diganti setelah harga diketik.
- [ ] `PurchaseRepository`: observe daftar, simpan transaksi, hapus, saran
      pemasok; tolak `supplier_name` kosong setelah trim sebelum menulis apa
      pun (jaring pengaman, bukan hanya validasi form).
- [ ] Layar `PurchasesScreen`: chip periode, kartu ringkasan, daftar, empty
      state, error banner + retry, tombol `+ Pembelian`.
- [ ] `PurchaseFormScreen`: tanggal, pemasok **wajib** (label `*`, pesan
      `Pemasok wajib diisi` di bawah field), baris barang (hanya dari katalog),
      sheet biaya lain, total, dibayar, status, catatan, tombol simpan dengan
      spinner.
- [ ] `PurchaseItemPickerSheet` (§6.3a): pencarian, urutan `position`,
      multi-pilih, produk terpilih ditandai `sudah di daftar`, empty state +
      `Buka Katalog`, footer tidak di-disable saat 0 terpilih. Mengisi nama +
      satuan awal (`purchase_unit`); harga dari riwayat, bukan harga jual.
- [ ] Test tag sheet: `purchase-picker-sheet`, `purchase-picker-search`,
      `purchase-picker-row-<id>`, `purchase-picker-confirm`,
      `purchase-picker-empty-catalog`, `purchase-picker-open-catalog`.
- [ ] Sheet riwayat harga (dibuka dari label `(i)`): daftar pemasok + harga
      terakhir + tanggal `dd/MM`, urut terbaru, maksimal 8 baris.
- [ ] Navigasi: `home-purchases` di header Home, `settings-purchases-row` di
      Pengaturan, `purchaseReturn`, back + konfirmasi buang perubahan.
- [ ] Rust `summarizePurchasesFromDb` + binding `core-ffi` + akumulator per
      halaman.
- [ ] Test §12.1, §12.2, §12.3 hijau.
- [ ] `:app:lintDebug` 0 error; `:app:assembleDebug` sukses; naikkan
      `versionCode`/`versionName` sesuai aturan rilis.
- [ ] Catat status implementasi di `docs/status.md` setelah selesai.
