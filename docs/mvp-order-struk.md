# MVP order/struk warung (arah terbaru)

Status dokumen: **rencana MVP terbaru**, menggantikan arah MVP CCTV
[`mvp-priority.md`](mvp-priority.md) untuk pekerjaan baru. Dokumen CCTV tetap
disimpan sebagai riwayat dan acuan kode yang sudah ada.

Sumber: percakapan Gemini https://share.gemini.google/7d1eMOixxlLv (dibuka
2026-12-14) plus revisi struk di https://share.gemini.google/nUd0ntJnPNuV.

## 1. Ringkasan produk

Aplikasi Kotlin + Jetpack Compose untuk warung **Cemilin Pempek Samarinda**:
penjual membuat order (dari katalog atau nominal bebas), memilih pelanggan dari
kontak, lalu mengirim struk/invoice ke WhatsApp Business pelanggan.

- Satu fitur inti, satu file awal: `CreateOrderFeature.kt`
  (package `com.cemilin.pempek.order` di draf Gemini; di repo ini pakai namespace
  modul yang sudah ada, `id.warung.monitor`).
- Tampilan meniru layar **"Create order" WhatsApp Business** versi gelap.
- Bahasa tampilan ke pengguna: **Bahasa Indonesia**.
- Mode **gelap sebagai default**, mode terang tersedia (lihat §7).
- Tanpa login/PIN: akses pertama langsung ke layar order.

## 2. State layar

`CreateOrderUiState` menyimpan semua state di satu objek:

| State | Isi layar |
| --- | --- |
| Empty catalog | Katalog kosong dengan tombol putih `Charge without catalog` |
| Charge without catalog | Input nominal besar `Rp 0` + deskripsi (`What's this charge for?`) |
| Catalog order | Daftar produk katalog, stepper `- qty +`, subtotal otomatis |
| Items added | Item terpilih + tombol hijau `Add discount, shipping or tax` + tombol putih `Send order` |
| Additional charges | Modal diskon (Rp), ongkir (Rp), pajak (%) |
| Payment & instructions | Metode pembayaran (QRIS, Transfer Bank, COD, E-Wallet) + instruksi khusus |
| Send order | Render struk lalu share ke WhatsApp/WhatsApp Business |

Field utama: `customer` (nama, nomor HP, tanggal), `mode`
(`CATALOG_ORDER`/`CHARGE_WITHOUT_CATALOG`), `catalog`, `selectedItems`,
`customChargeAmount`, `customChargeDesc`, `discountIdr`, `shippingIdr`,
`taxPercent`, `paymentMethod`, `customInstructions`, dan flag modal/sheet.

Perhitungan turunan (semua di state, bukan di composable):

- `itemsSubtotal = sum(price * qty)`
- `activeSubtotal` = nominal bebas saat mode charge, selain itu `itemsSubtotal`
- `discountValue = diskon nominal (Rp) yang diketik kasir`
- `taxValue = (activeSubtotal - discountValue) * pajak% / 100`
- `grandTotal = max(0, activeSubtotal - discountValue + ongkir + taxValue)`
- `canSendOrder` = ada item/nominal > 0

## 3. Katalog bawaan

| Produk | Harga |
| --- | --- |
| Pempek bulat | Rp 80.000 |
| Pempek siomay (pemsoy) | Rp 50.000 |
| Ekstra cuko 250 ml (bulat, selam, lenjer) | Rp 15.000 |
| Ekstra cuko 150 ml (pemsoy) | Rp 9.000 |
| Kentang Mustofa (pesan dulu, 2 varian) | Rp 87.000 |
| Kapal selam isi telur (±900 gram) | Rp 87.000 |
| Pempek lenjer (±900 gram) | Rp 85.000 |

Ada juga `Create a custom item` (nama + harga) untuk produk di luar katalog.
Thumbnail produk digambar sebagai kotak gradien berlabel inisial (mis. `PB`,
`250ml`) - tanpa aset foto.

## 4. Pelanggan

- Tombol picker membuka kontak Android (`ActivityResultContracts.PickContact`),
  lalu nama + nomor HP diisi otomatis lewat query `ContactsContract`.
- Nomor dinormalisasi ke format `62...` (`0` di awal diganti `62`, awalan `62`
  dipertahankan).
- Avatar = inisial nama (lingkaran), karena foto profil WhatsApp kontak lain
  **tidak bisa** diambil lewat API resmi Android/WhatsApp.
- Izin `READ_CONTACTS` dideklarasikan di manifest dan diminta saat picker dipakai.
- **Tanggal pesanan bisa dipilih.** Baris `Tgl Pesanan` di kartu Pelanggan
  (`order-date-row`) diketuk untuk membuka date picker Material, jadi kasir bisa
  mencatat pesanan yang masuk kemarin tanpa harus mengubah jam perangkat.
  Order baru langsung bertanggal **hari ini** di zona toko, dan picker terbuka
  dengan hari ini terpilih; semua hari sebelumnya tetap bisa dipilih. Saat
  mengedit order lama, picker terbuka pada tanggal order itu, sehingga menekan
  "Pilih" tanpa mengubah apa pun tidak memindahkan order ke hari ini. Picker
  hanya memilih **hari**; jam tetap jam yang sudah tampil di baris itu. Hari di
  masa depan juga bisa dipilih, misalnya untuk pesanan yang dipesan lebih dulu
  (pre-order); tidak ada batas atas tanggal.
- Tanggal pilihan itu menjadi `created_at` (satu-satunya sumber kebenaran untuk
  Home, riwayat, dan laporan), dan label `dateText` selalu dibangun ulang dari
  `created_at` di zona toko. Menyimpan ulang pesanan lama tanpa memilih tanggal
  tidak menggeser `created_at`.

## 5. Format struk (teks)

`buildOrderText(state)` menghasilkan teks berformat WhatsApp:

```
*CEMILIN PEMPEK SAMARINDA*
TikTok: @cemilinpempek  WA: 0812...
===============================
Nama         : <nama pelanggan>
No. HP       : <nomor yang diketik kasir, apa adanya>
Tgl Pesanan  : <tanggal pesanan>
Pembayaran   : <metode>
-------------------------------
<nama produk>
<n>x <harga * n tanpa Rp>
-------------------------------
Subtotal     : Rp ...
Ongkir       : Rp ...
Diskon       : -Rp ...
Pajak        : Rp ...
*Total Harga : Rp ...*
===============================
Catatan: <instruksi khusus>
TERIMA KASIH SUDAH ORDER
```

Aturan dari revisi terakhir:

- Hanya nama, nomor HP, tanggal pesanan, daftar produk, ongkir, diskon, total,
  lalu ucapan terima kasih.
- Tanggal masuk/keluar dihapus; alamat dihapus.
- Nomor HP pelanggan dicetak persis seperti yang diketik kasir (biasanya
  `08...` atau `62...`), tanpa awalan `+` yang ditambahkan otomatis.
- Baris `Pembayaran :` di bawah tanggal pesanan, diikuti garis putus-putus.
- TikTok dan No HP toko berada dalam satu baris di bawah judul toko: TikTok
  rata kiri dan No HP toko rata kanan pada dinding separator, dengan jarak
  minimum 8 px ke TikTok. Baris itu digambar lebih kecil dari info pelanggan
  serta daftar produk; bila teksnya lebih lebar dari dinding, ukuran font
  diturunkan bertahap (maksimum 13 px, minimum 9 px) supaya handle TikTok
  tampil utuh sebelum dipersingkat. Bila salah satu disembunyikan, No HP toko
  saja tetap rata kanan pada kolom separator.
- Padding kiri/kanan gambar struk 20 px, bukan 44 px, supaya teks tidak jauh
  dari tepi.
- Semua `:` sejajar (kolom ke-12 dari label): satu kolom untuk `Nama`,
  `No. HP`, `Tgl Pesanan`, `Pembayaran`, dan kolom yang sama untuk `Ongkir`,
  `Diskon`, `Pajak`, `Total Harga`.
- Baris di bawah nama produk menjorok dua spasi, lalu `<n>x` (mis. `2x`)
  diikuti **harga satuan** tanpa awalan `Rp`, dan **total item**
  (`harga * n`) rata kanan pada kolom separator:
  `  2x 80.000              160.000`. Tidak ada kata `Qty`.
- `Subtotal` dicetak sebagai baris pertama blok total (di atas `Ongkir`,
  `Diskon`, `Pajak`) dan memakai `activeSubtotal`, yaitu total item atau
  nominal saat mode tagih tanpa katalog. Baris ini hanya dicetak bila ada
  lebih dari satu item atau saat mode tagih tanpa katalog, supaya nominal
  satu item tidak tampil dua kali. Form order menampilkan ringkasan
  Subtotal, Diskon, Ongkir, Pajak; Total ada di bilah bawah.
- Tanpa ruang kosong berlebih di antara bagian.
- Baris judul pemilik tetap `CEMILIN PEMPEK SAMARINDA`.

## 6. Share struk (chooser semua app)

1. Render struk menjadi PNG via `Canvas` (lebar 720 px, latar terang
   `#F8F8F6`, teks `#1A1A1A` monospace, tinggi mengikuti jumlah baris).
2. Simpan ke `cacheDir/invoices/invoice_<millis>.png`.
3. Bagikan lewat `FileProvider`
   (`${applicationId}.fileprovider`, `<cache-path name="invoices" path="invoices/"/>`
   di `res/xml/file_paths.xml`) dengan `Intent.ACTION_SEND` `image/png` +
   `EXTRA_TEXT` struk.
4. Selalu lewat chooser sistem (`Intent.createChooser`) tanpa `setPackage`,
   jadi semua app penerima gambar muncul: WhatsApp, WhatsApp Business,
   Telegram, email, Drive, dan lainnya.
5. Bila nomor pelanggan ada, sertakan extra `jid` = `<nomor>@s.whatsapp.net`;
   app yang tidak memakai extra ini mengabaikannya.

Manifest yang dibutuhkan: `READ_CONTACTS`, provider `FileProvider` dengan
`android:exported="false"` dan `grantUriPermissions="true"`, dan
`androidx.compose.material:material-icons-extended` di Gradle.

## 7. Tema

- Mode gelap (default): BgBlack `0xFF0B0B0B`, CardDark `0xFF171717`,
  SurfaceElevated `0xFF232323`, InputBoxDark `0xFF262626`, DividerDark
  `0xFF282828`, TextWhite `0xFFF5F5F5`, TextGray `0xFF8E8E93`, WaGreen
  `0xFF25D366`, DisabledBtnBg `0xFF222222`, DisabledBtnText `0xFF666666`.
- Mode terang tersedia dan harus terbaca; nilai pastinya ditentukan saat
  implementasi, dengan hijau WhatsApp tetap sebagai aksen.
- Default gelap: `MonitorTheme` dimulai dengan `darkTheme = true`, bukan
  mengikuti `isSystemInDarkTheme()`. Pilihan pengguna (bila ada) menimpa default.

Status 2026-12-14: `MonitorTheme` di `core:ui` (dipakai `MainActivity`) dan di
`app` kini default `darkTheme = true`. `resolveDarkTheme(savedChoice, isSystemDark)`
memutuskan tema akhir: pilihan tersimpan menang, tanpa pilihan berarti gelap, dan
`ThemeChoice.System` baru mengikuti sistem. Diuji `ThemeChoiceTest` (4 test).

## 8. Batasan

- Tanpa backend/server untuk MVP order: data order hidup di layar dan struk.
- Foto profil WhatsApp pelanggan tidak ditampilkan (tidak ada API resmi).
- Aset gambar/foto produk tidak dibuat oleh agen; thumbnail memakai bentuk dan
  warna Compose.
- Tanpa TDD: implementasi langsung di kode utama (lihat `AGENTS.md` §4.1).

## 9. Urutan pengerjaan yang disarankan

1. Model state + katalog + perhitungan total (port dari `CreateOrderUiState`).
2. Format struk teks (`buildOrderText`) dan render PNG + FileProvider.
3. Layar Compose: top bar, customer picker, katalog, stepper qty, bottom action bar.
4. Sheet tambahan: diskon/ongkir/pajak, metode pembayaran, custom item.
5. Tema gelap/terang dengan default gelap dan uji build `:app:assembleDebug`.

Gate verifikasi Android tetap mengikuti `AGENTS.md` §5 (Gradle lewat skill
`gradle-run`, `:app:lintDebug`, `:app:assembleDebug`).

## 10. Status implementasi 2026-12-15

Modul `feature:order` dibuat dan halaman order sudah menjadi layar utama
`MainActivity` (langsung terbuka, tanpa login/PIN):

- `domain/OrderState.kt` - `CreateOrderUiState`, katalog bawaan, subtotal,
  diskon, pajak, ongkir, grand total, stepper qty, normalisasi nomor HP.
- `domain/OrderShare.kt` - `buildOrderText` dan format `Rp`.
- `data/ReceiptRenderer.kt` - render struk PNG 720 px ke `cache/invoices`.
- `data/OrderShareHelper.kt` - share struk PNG lewat chooser sistem ke app apa pun.
- `ui/OrdersScreen.kt` - top bar (dengan toggle tema), kontak pelanggan,
  charge tanpa katalog, katalog + stepper, sheet diskon/ongkir/pajak,
  sheet pembayaran + instruksi, item kustom, bottom action bar.
- `ui/OrderColors.kt` - palet gelap (default) dan terang.
- `AndroidManifest.xml` - `READ_CONTACTS` + `FileProvider` dengan
  `res/xml/file_paths.xml`.

Bukti: `:feature:order:testDebugUnitTest` lulus 8 test (`OrderStateTest`),
`:app:compileDebugKotlin` dan `:app:assembleDebug` hijau. Binding UniFFI
digenerate dari build host Rust (`core_ffi.dll`) karena `cargo-ndk` tidak
terpasang di mesin ini; `:app:lintDebug` belum dijalankan, dan layar belum
dijalankan di perangkat.

## 11. CRUD database lokal (2026-12-15)

Pesanan disimpan di Room, bukan hanya di memori layar:

- `core:database` versi 7 -> 8 (`MIGRATION_7_8`): tabel `orders` (pelanggan,
  tanggal, mode, pembayaran, instruksi, diskon/ongkir/pajak sebagai teks apa
  adanya, `grand_total`, `created_at`, `updated_at`) dan `order_items`
  (FK `order_id` ON DELETE CASCADE, salinan `product_id`, nama, subtitle,
  harga, qty, badge, posisi).
- `OrderDao`: `observeAll`/`all`/`find` (dengan `@Transaction`), `insert`
  atomik (induk + baris), `replace` (update + tulis ulang baris), `delete`
  (baris ikut terhapus via cascade), `count`.
- `feature:order` `data/OrderRepository.kt`: `save(state, id)` memperbarui
  bila id ada, menyisipkan baris baru bila id sudah hilang; `load(id)`
  mengembalikan state form; `delete(id)`; `observeAll()` untuk riwayat.
- `ui/OrderHistoryScreen.kt` + `ui/OrderRoute.kt`: ikon riwayat di top bar,
  daftar pesanan terbaru, buka untuk edit, hapus dengan dialog konfirmasi;
  ikon simpan menyimpan form (baru atau update).
- `MainActivity` memakai `OrderRoute` dengan `OrderRepository` dari Hilt
  (`AppModule`).

Bukti: `:core:database:testDebugUnitTest` hijau (termasuk `OrderDaoTest`
5 test), `:feature:order:testDebugUnitTest` hijau (`OrderStateTest` 8 +
`OrderRepositoryTest` 5), `:app:assembleDebug` hijau. Schema baru
`core/database/schemas/.../8.json` diekspor.

## 12. Shell navigasi bawah, Home, dan pengaturan toko (2026-12-15)

Akses pertama langsung ke **Home**; login/PIN tidak dipakai. Navigasi bawah
punya tiga tombol:

- **Kiri - Home**: total transaksi, total customer, chart transaksi per hari
  (7 hari terakhir), lalu daftar riwayat transaksi di bawahnya. Mengetuk satu
  baris membuka pesanan itu di form order.
- **Tengah - tombol bulat `+`**: membuka form order baru (state dikosongkan,
  id form dihapus).
- **Kanan - Setting**: form nama toko, no HP toko, username TikTok, plus
  switch tampil/sembunyi baris no HP dan TikTok pada struk.

Detail implementasi:

- `domain/HomeStats.kt` menghitung total dari `OrderWithItems` yang tersimpan:
  `orderCount` = jumlah transaksi, `customerCount` = nomor HP unik (pesanan
  tanpa nomor dihitung satu customer per pesanan), `revenue` = jumlah grand
  total, `daily` = 7 hari terakhir per tanggal lokal. Chart digambar dengan box
  Compose sederhana, tanpa pustaka chart.
- `ui/OrderBottomBar.kt` berisi `OrderTab` (Home/Settings) dan bar 3 tombol;
  tombol tengah menonjol di atas bar.
- `ui/HomeOrdersScreen.kt` dan `ui/StoreSettingsScreen.kt` adalah tab; form dan
  riwayat dibuka dari Home lewat `ui/OrderRoute.kt`.
- `domain/StoreSettings.kt` menyimpan nama, no HP, TikTok, dan dua flag
  tampil. `buildOrderText(state, store)` memakai nilai ini sebagai header
  struk; flag hanya menyembunyikan baris, nilai tetap tersimpan.
- `core:database` versi 8 -> 9 (`MIGRATION_8_9`): tabel satu baris
  `store_settings` (`id` PK, `name`, `phone`, `tiktok`, `show_phone`,
  `show_tiktok`) + `StoreSettingsDao` dengan CRUD penuh: `settings`/`observe`
  (read), `save` (insert atau replace), dan `clear` (delete; aplikasi kembali
  ke identitas toko default). Layar Setting punya tombol "Hapus pengaturan
  toko" dengan dialog konfirmasi.
  `RoomOrderRepository` kini membaca/menyimpan pengaturan ini, dan
  `OrderShareHelper`/`ReceiptRenderer` menerimanya saat membuat struk.

Bukti: `:core:database:testDebugUnitTest` dan `:feature:order:testDebugUnitTest`
hijau (termasuk `StoreSettingsDaoTest` 4, `HomeStatsTest` 4, `StoreSettingsTest`
4, dan round-trip + delete pengaturan di `OrderRepositoryTest`), `:app:assembleDebug`
hijau, schema `9.json` diekspor. Belum dijalankan di perangkat.

## 13. Zona waktu: simpan UTC, tampilkan per zona (2026-12-15)

- Semua timestamp disimpan sebagai **UTC epoch millis** di Room (`created_at`,
  `updated_at`). Tidak ada tanggal lokal yang disimpan sebagai angka.
- Zona tampilan pengguna disimpan di `store_settings.time_zone` sebagai id IANA
  (bukan offset), default **`Asia/Makassar` (WITA)**. Pilihan: WITA, WIB, WIT,
  UTC, diatur lewat radio di layar Setting.
- `domain/TimeZoneSetting.kt`: enum zona + `format(epochMillis)` (`dd MMMM yyyy
  HH:mm`, locale `id-ID`) dan `fromSaved` yang jatuh ke WITA bila kosong/tak dikenal.
- `domain/UtcStorage.kt`: `toEpochMillis(...)` mengubah jam dinding yang diketik
  ke UTC sebelum disimpan; `toLocal(...)` mengembalikannya ke zona untuk tampilan.
- Home mengelompokkan chart harian memakai zona pilihan (bukan zona HP), dan
  riwayat menampilkan waktu pesanan per zona. `date_text` di form tetap teks
  tampilan; sumber urutan dan waktu riwayat adalah `created_at`.
- `core:database` versi 9 -> 10 (`MIGRATION_9_10`): `ALTER TABLE store_settings
  ADD COLUMN time_zone TEXT NOT NULL DEFAULT 'Asia/Makassar'`; baris lama otomatis
  menjadi WITA. Schema `10.json` diekspor.

Bukti: `:core:database:testDebugUnitTest`, `:feature:order:testDebugUnitTest`
(`TimeZoneSettingTest` 4, `HomeStatsTest` 6 termasuk kasus pesanan dekat tengah
malam), dan `:app:assembleDebug` hijau.

## 14. Share struk dari riwayat (2026-12-15)

Setiap baris transaksi punya tombol share, di daftar riwayat Home maupun di
halaman "Riwayat pesanan":

- `OrderShareHelper.shareSavedOrder(context, saved, store)` membangun ulang
  state form dari baris Room (`OrderMapper.toReceiptState`) lalu memakai jalur
  share yang sama dengan form: teks WhatsApp + PNG struk.
- Format struk tetap mengikuti revisi Gemini (§5): judul toko, TikTok/no HP
  sesuai switch, nama pelanggan, no HP, tanggal, pembayaran, produk + qty,
  ongkir/diskon/pajak, total, catatan, lalu ucapan terima kasih.
- Tanggal struk yang dibagikan dari riwayat ditampilkan menurut zona waktu
  pengaturan toko (`created_at` UTC -> zona pilihan), bukan teks tanggal lama.

Bukti: `:feature:order:testDebugUnitTest` hijau (termasuk test
`shared_saved_order_uses_the_receipt_format_and_the_store_zone`) dan
`:app:assembleDebug` hijau.

Hasil share selalu **berupa foto** struk PNG:

- `OrderShareHelper` hanya mengirim `Intent.ACTION_SEND` `image/png` dengan
  `EXTRA_STREAM` + `ClipData` dan `FLAG_GRANT_READ_URI_PERMISSION` (di intent
  maupun chooser). Chooser sistem selalu tampil dengan semua app penerima
  gambar; WhatsApp tidak lagi dipaksa lewat `setPackage`.
- Bila render gambar gagal, pengguna mendapat pesan "Gagal membuat gambar
  struk" dan tidak ada fallback teks; tautan `wa.me` dihapus.
- `ReceiptRenderer` membungkus baris yang terlalu panjang (mis. nama produk)
  memakai `Paint.breakText`, sehingga teks tidak terpotong di lebar 720 px.

## 15. Dua tombol aksi di form order (2026-12-15)

Bottom action bar form order tidak lagi satu tombol "Kirim pesanan". Begitu
ada item terpilih (atau mode charge tanpa katalog aktif), tampil dua tombol
berdampingan dengan rasio sama lebar:

- **Simpan** (`order-save-bar`): tombol sekunder berlatar
  `surfaceElevated`, menyimpan pesanan ke Room lewat jalur yang sama dengan
  ikon simpan di top bar (baru = insert, sudah tersimpan = update baris yang
  sama) lalu menampilkan toast "Pesanan disimpan".
- **Simpan + Share** (`order-send`): tombol utama hijau `accent`, menyimpan
  pesanan lebih dulu (bila repository tersedia) kemudian membuka chooser share
  struk PNG (semua app penerima). Satu aksi tidak menampilkan dua toast;
  umpan baliknya adalah chooser share yang terbuka.
- Keduanya nonaktif saat `canSendOrder` false (belum ada item / nominal charge
  masih 0), memakai warna `disabledContainer`/`disabledContent`.

Katalog masih kosong: yang tampil tetap tombol "Charge tanpa katalog"
full-width (`order-charge`); dua tombol di atas baru muncul setelah item
ditambahkan atau mode charge aktif. Bila `repository` null (mis. preview),
tombol Simpan disembunyikan dan "Simpan + Share" langsung membagikan struk.

Gaya: tinggi 50 dp, `RoundedCornerShape(25.dp)`, jarak antar tombol 10 dp,
teks 16 sp SemiBold, kontainer bar `colors.background` + `navigationBarsPadding()`.
Alasan pemilihan skill: `find-skills` dipakai untuk mencari skill UI/UX
eksternal, tetapi kandidat yang ditemukan ber-install rendah sehingga sesuai
panduan pemakaiannya tidak diadopsi; acuan tampilan memakai aturan repo
(Material 3, palet `OrderColors`, UDF state).

## 16. Share ke semua app, bukan hanya WhatsApp (2026-12-15)

`OrderShareHelper.shareOrder` selalu membuka chooser sistem
(`Intent.createChooser`), tanpa `setPackage`. Sebelumnya intent dipaksa ke
WhatsApp Business/WhatsApp bila terpasang, sehingga aplikasi lain tidak pernah
muncul sebagai pilihan.

- Payload tetap satu: PNG struk via `EXTRA_STREAM` + `ClipData` dan
  `FLAG_GRANT_READ_URI_PERMISSION` di intent maupun chooser.
- App yang dipilih pengguna bebas: WhatsApp, Telegram, email, Drive, dsb.
- Extra `jid` WhatsApp hanya disertakan bila nomor pelanggan ada; app lain
  mengabaikannya.
- `isPackageInstalled` dan pemilihan target paket dihapus; `shareSavedOrder`
  memakai `shareOrder` yang sama.

## 17. Logo baru dan pemeriksaan perangkat tidak ditampilkan (2026-12-15)

- Ikon launcher diganti dari siluet monitor CCTV menjadi struk hijau
  (`#25D366`) di atas latar gelap (`#0B0B0B`), sesuai identitas order/struk.
  File: `res/drawable/ic_launcher_foreground.xml`,
  `res/drawable/ic_launcher_background.xml`, dan ikon status bar
  `res/drawable/ic_stat_monitor.xml`.
- Nama aplikasi (`app_name`) menjadi "shopyoo" (sebelumnya "Warung Order").
- `MainActivity` langsung membuka `OrderRoute` (Home). Pemeriksaan
  kompatibilitas perangkat (`DeviceCheckRoute` di `AppShell`) tidak ditampilkan
  dan kodenya dibiarkan ter-comment untuk alur kamera yang bukan bagian MVP ini.

## 18. Pelanggan: input manual default, pilih kontak opsional (2026-12-15)

Bagian pelanggan di form order tidak lagi berupa baris yang hanya membuka
pemilih kontak:

- Default: dua field teks manual, "Nama pelanggan" dan "No. HP (opsional)",
  langsung bisa diketik (`order-customer-name`, `order-customer-phone`).
- Pilih pelanggan bersifat opsional lewat baris "Pilih dari kontak" di bawah
  field; kontak yang dipilih mengisi nama + no HP, lalu tetap bisa diedit.
- Pelanggan kosong tetap valid; struk menampilkan bagian nama/HP hanya bila
  terisi (perilaku format struk tidak berubah).
- Izin `READ_CONTACTS` diminta saat runtime tepat sebelum membuka pemilih
  kontak (manifest sudah mendeklarasikannya). Bila ditolak, muncul toast
  "Izin kontak ditolak. Isi nama dan no HP manual." dan form tetap dipakai.
- `readContactFromUri` menangkap `SecurityException`/error provider dan
  mengembalikan null, jadi hasil picker yang tidak bisa dibaca menampilkan
  toast, bukan crash (dulu `SecurityException` menutup aplikasi).

## 19. Tombol hapus pengaturan toko (2026-12-15)

- "Hapus pengaturan toko" kini tombol penuh merah destruktif
  (`DeleteRed` `0xFFD32F2F`, teks putih) alih-alih teks abu-abu, dengan
  `testTag("settings-delete")`.
- Menekannya membuka dialog konfirmasi "Hapus pengaturan toko?" yang
  menyebut nama toko, no HP, TikTok, zona waktu, dan pilihan tampil akan
  dihapus serta tidak bisa dibatalkan. Tombol "Hapus" di dialog juga merah
  (`settings-delete-confirm`); "Batal" tetap ada (`settings-delete-cancel`).
- Konfirmasi memanggil `onDelete`, lalu pengaturan kembali ke default.

## 20. Dialog "Kompatibilitas Aplikasi Android" tidak ditampilkan (2026-12-15)

Android 16 di perangkat 16 KB menampilkan dialog peringatan
"Kompatibilitas Aplikasi Android" saat app memakai backcompat 16 KB. Manifest
aplikasi kini menyetel `android:pageSizeCompat="enabled"` pada `<application>`,
sehingga app tetap berjalan dalam mode kompatibilitas tetapi dialog peringatan
itu tidak muncul lagi (sesuai dokumentasi Android "Support 16 KB page sizes").

Dipakai `enabled`, bukan `disabled`: `disabled` mematikan mode kompatibilitas
dan library native 4 KB yang ada (mis. `libdecoder_jni.so`) berisiko gagal
dimuat. Solusi jangka panjangnya tetap menyelaraskan semua `.so` ke 16 KB.

## 21. Pengaturan toko autosave dengan debounce (2026-12-15)

Bug: switch "Tampilkan No HP toko" dan "Tampilkan TikTok" hanya mengubah
state di layar. Baris `store_settings` baru di-upsert saat tombol "Simpan
pengaturan" ditekan, jadi bila switch ditoggle tanpa menekan tombol itu
struk (foto PNG) tetap memakai nilai lama dan database tidak berubah.

- Tombol "Simpan pengaturan" dihapus. Setiap perubahan field nama/no HP/TikTok,
  kedua switch, dan pilihan zona waktu langsung dilaporkan lewat `onChange`.
- `ui/StoreSettingsAutosave.kt`: debounce 400 ms (`StoreSettingsSaveDebounceMs`).
  Setiap edit membatalkan job sebelumnya dan menjadwalkan satu upsert
  `StoreSettingsDao.save` (insert atau replace baris tunggal `id = 1`), jadi
  mengetik tidak menulis satu baris per huruf.
- Nilai yang menunggu ditampilkan langsung dari draft (`pending`), sehingga
  preview, Home, dan struk memakai switch terbaru sebelum database selesai
  menulis. Saat layar Setting ditinggal, edit yang masih dalam jendela debounce
  di-flush segera; saat pengaturan dihapus, job dibatalkan.
- `OrderRoute` memegang satu `StoreSettingsAutosave` per repository, jadi
  pindah tab Home/Setting tidak menghilangkan edit yang belum tersimpan.
- `StoreSettingsScreen` tanpa state lokal: semua field dan switch membaca
  `settings` dari draft dan memanggil `onChange(settings.copy(...))`.

Bukti: `:feature:order:testDebugUnitTest` hijau (`StoreSettingsAutosaveTest`
4 test: simpan setelah debounce, edit cepat digabung ke nilai terakhir, flush
saat keluar, cancel saat hapus; `StoreSettingsScreenTest` 2 test: switch dari
baris tersimpan dibaca ulang dan tiap toggle dilaporkan tanpa tombol simpan),
`:core:database:testDebugUnitTest` hijau, `:app:assembleDebug` dan
`:app:lintDebug` hijau. Belum dijalankan di perangkat (tidak ada perangkat ADB).


## 22. Logo toko di struk: galeri, kamera, dan switch tampil (2026-12-15)

Logo toko opsional tampil di atas judul struk PNG.

- Sumber logo: galeri (`PickVisualMedia`) atau kamera (`TakePicture`).
  Kamera menulis ke `cache/logos` lewat FileProvider yang sama dengan struk,
  lalu file dihapus setelah dibaca.
- `LogoImage.loadPng` memperkecil gambar ke sisi terpanjang 480 px, memutar
  sesuai EXIF (foto kamera sering tersimpan miring), dan menyimpannya sebagai
  PNG maksimal 512 KB di kolom `store_settings.logo` (Room v11).
- Switch "Tampilkan logo di struk" menyimpan `show_logo` (Room v12,
  `MIGRATION_11_12`, default 1). Logo tetap tersimpan saat disembunyikan;
  `ReceiptRenderer` menggambar logo hanya bila `showsLogoOnReceipt`.
- Switch "Tampilkan No HP toko" dan "Tampilkan TikTok" sudah tersimpan lewat
  autosave dan sudah memengaruhi header struk: `buildOrderText` melewati
  baris yang disembunyikan, dan renderer struk memakai fungsi yang sama.

Bukti: `:core:database:testDebugUnitTest` dan `:feature:order:testDebugUnitTest`
hijau (90 test, termasuk migrasi 10->12 dengan logo tetap terlihat dan test
switch logo di layar pengaturan), `:app:lintDebug` dan `:app:assembleDebug`
hijau. Ambil foto dari kamera dan pemilihan file galeri belum diuji di perangkat.
## 23. Halaman CRUD logo toko dari avatar Home (2026-12-15)

Logo toko dipindah keluar dari layar pengaturan ke halaman khusus.

- Home menampilkan avatar bulat 56 dp tepat di atas nama toko
  (`home-logo-avatar`). Tanpa logo, avatar berisi huruf pertama nama toko.
  Avatar membuka `StoreLogoScreen`.
- Baris "Logo toko" di pengaturan kini hanya ringkasan plus pratinjau bulat;
  mengetuknya juga membuka halaman logo.
- `StoreLogoScreen` (`store-logo-screen`) berisi pratinjau besar bulat, tombol
  "Galeri" dan "Kamera", switch "Tampilkan logo di struk", dan tombol
  "Hapus logo". Semua aksi memakai onChange yang sama dengan autosave, jadi
  tetap tersimpan ke `store_settings` di Room dan langsung memengaruhi struk.
- `LogoPickerActions.kt` menyatukan launcher galeri/kamera supaya layar
  pengaturan dan halaman logo memakai alur yang sama.
- Navigasi kembali dari halaman logo mengembalikan ke layar yang membukanya
  (Home atau Setting).

Bukti: `:feature:order:testDebugUnitTest` hijau (46 test, termasuk
`StoreLogoScreenTest` 5 test dan `HomeOrdersScreenTest`), `:app:lintDebug` dan
`:app:assembleDebug` hijau. Belum dijalankan di perangkat (tidak ada perangkat ADB).

## 24. Perbaikan grafik Home, zona waktu dilipat, dan form tanpa bottom bar (2026-12-15)

- Grafik "Transaksi per hari": bar kini tumbuh di dalam tinggi tersisa kolom,
  sehingga angka di atas dan tanggal di bawah tidak lagi tertutup bar hijau.
  Hari kosong tetap punya stub kecil.
- Kartu "Zona waktu tampilan" di pengaturan default tersembunyi. Header kartu
  menampilkan zona aktif dan panah; mengetuknya membuka atau menutup pilihan
  radio zona waktu (`settings-timezone-header`).
- Bottom navigator tidak tampil di halaman form pesanan; form sudah punya top
  bar dan action bar sendiri. Tombol back perangkat kini mengikuti jalur yang
  sama dengan panah kembali: Form -> Home, History -> Form, Setting -> Home,
  Logo -> layar asal.

Bukti: `:feature:order:testDebugUnitTest` hijau (47 test, termasuk test
lipatan zona waktu), `:app:lintDebug` dan `:app:assembleDebug` hijau.
Belum dijalankan di perangkat (tidak ada perangkat ADB).

## 25. Pembungkusan struk PNG per kata (2026-12-15)

- `ReceiptRenderer.wrapLine` membungkus teks per kata, bukan per karakter:
  nama produk panjang turun ke baris berikutnya dengan indentasi dua spasi,
  jadi kelanjutannya terbaca sebagai satu item. Kata yang lebih lebar dari
  halaman baru dipotong sebagai pilihan terakhir.
- Baris qty/harga dipisah tepat sebelum `Rp`, sehingga label qty dan nominal
  tetap utuh di baris masing-masing.
- Pengukuran lebar di-inject sebagai fungsi, karena Paint di Robolectric tidak
  mengukur teks; test `ReceiptWrapTest` memakai pengukur deterministik.

Bukti: `:feature:order:testDebugUnitTest` hijau (51 test, termasuk
`ReceiptWrapTest` 4 test), `:app:lintDebug` dan `:app:assembleDebug` hijau.
Render struk di perangkat belum diverifikasi ulang untuk perubahan ini (ADB
terputus saat akan dipasang).

## 26. Struk PNG proporsional dan berdinding kanan (2026-12-15)

- Tinggi gambar mengikuti teks yang benar-benar digambar
  (`receiptHeight`): padding atas 40 px, blok logo, jarak antarbaris,
  descent baris terakhir, padding bawah 40 px. Cadangan tetap 140 px dan
  tinggi minimum 480 px dihapus, begitu juga baris kosong di akhir teks,
  sehingga tidak ada pita putih di bawah struk pendek.
- Dinding kanan teks (`receiptWall`) adalah lebar garis pemisah
  `====`/`----` terlebar, dibatasi lebar halaman. Nama produk panjang
  dibungkus ke baris berikutnya alih-alih melewati ujung garis, sehingga
  hasil foto simetris terhadap kolom struk.
- Lebar gambar mengikuti isi (`MAX_RECEIPT_WIDTH` 720 px sebagai batas atas,
  minimum 320 px), bukan halaman tetap 720 px. Margin kiri dan kanan jadi
  sama; sebelumnya teks 45 px dari kiri tetapi 213 px dari kanan.
- Nama toko (baris judul, termasuk kelanjutannya bila dibungkus) digambar
  di tengah kolom struk; baris penutup `TERIMA KASIH ...` juga di tengah,
  baris lain tetap rata kiri.
- Tanggal pesanan memakai nama bulan singkat Bahasa Indonesia beserta jam
  dan menit 24 jam (`dd MMM yyyy HH:mm`, mis. `15 Des 2026 14:30`) di form,
  struk teks, dan struk PNG. Struk yang dibagikan dari riwayat membangun
  ulang waktu dari `created_at` UTC menurut zona waktu toko.
- `renderBitmap` dipisah dari penulisan file + `FileProvider` di `render`,
  sehingga bitmap struk bisa diuji tanpa provider.
- Tombol simpan di header form order diganti tombol hapus untuk pesanan yang
  sudah tersimpan (dengan toast "Pesanan dihapus" dan kembali ke Home);
  pesanan baru tetap disimpan lewat bilah bawah.

Bukti: `:feature:order:testDebugUnitTest` hijau (68 test, termasuk
`ReceiptWrapTest` 8 test), `:app:lintDebug` 0 error, dan struk di perangkat
`RRCY8074D3M` diverifikasi ulang: tepi kanan maksimum x=506 sama dengan ujung
garis pemisah (sebelumnya nama panjang mencapai x=624), margin kiri 45 px dan
kanan 46 px pada lebar gambar 553 px (sebelumnya 720 px dengan kanan 213 px),
dan judul toko berada di tengah (99 px kiri / 95 px kanan).

## 27. Katalog produk yang bisa di-CRUD (2026-12-15)

- Katalog pindah dari daftar bawaan di kode ke tabel Room `catalog_products`
  (Room v13, `CatalogDao`). `CatalogRepository` menyediakan observe, upsert,
  dan delete; form pesanan memakai katalog tersimpan begitu Room mengirimkannya.
- Seeder katalog bawaan hanya berjalan di dev (`BuildConfig.DEV_MODE`).
  Penanda `catalog_meta` memastikan seed sekali saja: katalog yang sudah
  dikosongkan kasir tidak diisi ulang. Di produksi tidak ada baris katalog
  yang disisipkan; kasir mengisi katalog sendiri.
- Halaman `Katalog produk` (dari Pengaturan) bergaya WA Business: pencarian,
  baris produk dengan thumbnail gradien dan harga, tombol `+` melayang,
  bottom sheet tambah/ubah (nama, keterangan opsional, harga), dan dialog
  konfirmasi hapus. Halaman ini menyembunyikan bottom navigator dan kembali
  ke Pengaturan.
- Item yang dibuat lewat `Buat item sendiri` di form order ikut disimpan ke
  `catalog_products`, sehingga langsung muncul di halaman Katalog produk
  Pengaturan dan di daftar katalog pesanan berikutnya.

Bukti: `:core:database:testDebugUnitTest` dan `:feature:order:testDebugUnitTest`
hijau (termasuk `CatalogDaoTest` 4 test, `CatalogRepositoryTest` 5 test, dan
`CatalogScreenTest` 7 test), `:app:lintDebug` dan `:app:assembleDebug` hijau.
Belum dijalankan di perangkat (tidak ada perangkat ADB).

## 28. Format qty struk dan baris Subtotal (2026-12-18)

- Baris item di struk berformat `<n>x <harga satuan>` di kiri dan total item
  rata kanan tanpa `Rp`, misalnya `2x 30.000              60.000`. Harga
  satuan yang berdampingan dengan qty mencocokkan harga katalog, sedangkan
  total rata kanan mengembalikan posisi awal yang sejajar dengan kolom
  nominal. Baris qty menjorok dua spasi dari nama produk supaya tidak
  sejajar dan nama produk tetap terbaca sebagai judul item. Bila baris
  tidak muat, pembungkus PNG memindahkan bagian kanan utuh ke baris
  berikutnya.
- Struk mencetak `Subtotal` di atas `Ongkir`, `Diskon`, dan `Pajak` hanya bila
  ada lebih dari satu item atau saat mode tagih tanpa katalog; nilainya
  `activeSubtotal`. Untuk satu item nominalnya sudah ada di baris qty.
- Ringkasan di form order menampilkan `Subtotal` di atas `Diskon`, `Ongkir`,
  dan `Pajak`. Total akhir tetap di bottom action bar, tidak diulang di
  ringkasan.

Bukti: `:feature:order:testDebugUnitTest` hijau lewat wrapper Gradle.
Belum dijalankan di perangkat.

## 29. Lookup harga picker per jendela terlihat + bersih-bersih lint (2026-12-30)

- Sheet "Pilih dari katalog" sebelumnya menjalankan satu `LaunchedEffect` per
  baris. Di `LazyColumn` efek itu ikut dibuat untuk baris yang diprekomposisi di
  luar layar, sehingga setiap baris mengalokasikan node efek + coroutine sendiri.
  Kini satu efek di level sheet mengamati `snapshotFlow { listState.layoutInfo
  .visibleItemsInfo }`, lalu hanya baris yang benar-benar ter-layout yang masuk
  antrean lookup. Kontrak lama tetap: jendela batch 120 ms, tutup cepat di 8
  baris, kegagalan menandai baris `null`, kunci `pickerPriceKey` tidak berubah.
- Test baru `scrolling_requests_each_row_at_most_once` menjaga dua hal sekaligus:
  baris jauh di luar layar tidak diminta sebelum ter-layout, dan setelah scroll
  bolak-balik setiap baris tetap diminta tepat sekali per sheet.
- Rentang lookup terukur di emulator `KartaTablet_API34` (renderer software):
  lookup tunggal p50 1,09-2,18 ms, 200 pasangan satu per satu 505-698 ms, batch
  12-13 ms (hemat 96-97 %). Picker 200 baris memicu 10 lookup dalam 2 panggilan
  batch. FPS/jank scroll pada perangkat fisik **belum diverifikasi**.
- Lint `:app:lintDebug` kini 0 error dan **0 warning kode**: guard
  `SDK_INT < Q` yang usang di `AndroidHeartbeatFacts` dihapus, `Uri`/`Bitmap`
  pindah ke ekstensi KTX, ikon launcher adaptive memakai tag `monochrome`, dan
  bitmap `ic_launcher.png` per densitas dihapus. Sisa 42 warning hanya pin versi
  dependensi (`NewerVersionAvailable`, `GradleDependency`,
  `AndroidGradlePluginVersion`).

Bukti: `:feature:order:testDebugUnitTest` (413 test), `:app:testDebugUnitTest`
(423 test), `:app:lintDebug`, dan `:app:assembleDebug` (APK 102 MiB, versi 74 /
0.2.68) hijau pada 2026-12-30.

## 30. Guard lifecycle, batas impor, sampel logo, dan state OAuth (2026-12-30)

- Koleksi Flow di `AndroidOrderRoute`, `HomeOrdersScreen`, dan
  `OrderHistoryScreen` pindah dari `collectAsState` ke
  `collectAsStateWithLifecycle`, jadi query Room berhenti saat layar tidak
  aktif. Modul `feature:order` kini mendeklarasikan
  `androidx.lifecycle:lifecycle-runtime-compose` secara eksplisit.
- Impor dari pemilih file dibatasi 2 GiB sambil menyalin, bukan setelah file
  masuk cache: `copyImportTo` di `data/ImportFileCopy.kt` menghentikan stream
  yang melebihi `MAX_IMPORT_BYTES` (batas yang sama dengan
  `report-engine::transfer`), sehingga provider dokumen yang tidak pernah
  selesai tidak bisa memenuhi disk. Lima test di `ImportFileCopyTest`.
- Logo toko di-decode dengan `inSampleSize` setelah membaca bounds
  (`LogoImage.decodeSampled`), bukan decode penuh lalu diperkecil. Foto 12 MP
  tidak lagi mengalokasikan puluhan MB sebelum turun ke 480 px.
- Alur OAuth Google Drive kini mengirim `state` acak 256-bit dan menolak
  respons yang tidak mengembalikan nilai yang sama
  (`authorizationStateMatches`), menutup CSRF/penyuntikan intent pada callback
  Authorization Code + PKCE. AppAuth 0.11.1 tidak menyediakan generator state,
  jadi nilainya dibuat sendiri dengan `SecureRandom`.

Bukti: `./gradlew test` (debug + release) 0 gagal; `:app:testDebugUnitTest`
423 test; `:feature:order:testDebugUnitTest` 418 test; `:app:lintDebug` 0 error
/ 42 warning (semua pin versi dependensi); `:app:assembleDebug` hijau (versi 76
/ 0.2.70). Jank scroll picker dan perilaku impor/logo pada perangkat fisik
**belum diverifikasi**: emulator sedang dipakai proses lain, dan tidak ada
perangkat ADB lain.

## 31. Pindahkan data antar HP lewat Wi-Fi lokal (2026-12-30)

- Fitur baru: Settings > Sinkronisasi > "Pindahkan data ke HP lain" membuka
  layar dua tab Kirim/Terima. Kedua HP harus di satu Wi-Fi; tidak butuh
  internet. Rincian desain dan keputusan ada di
  `docs/lan-transfer-plan.md`, implementasi Fase 1–6 selesai di sesi ini.
- Penerima membuka server Ktor di port acak selama layar Terima terbuka,
  menampilkan kode 6 digit (berlaku 2 menit, 3 percobaan) dan alamat
  `ip:port` sebagai fallback manual bila mDNS diblokir router. Pengirim
  menemukan penerima lewat NSD atau alamat manual, memasangkan kode, mengekspor
  JSONL ke cache, lalu mengalirkannya dari disk (`LocalFileContent`, tanpa
  memuat ke memori, timeout 15 menit).
- Berkas diverifikasi di Rust `report-engine` (footer `lines` + sha256) sebelum
  pratinjau; Kotlin tidak menghitung hash ulang. Kasir memilih kebijakan
  konflik, melihat jumlah baru/diubah/dilewati/ditolak, lalu menekan "Impor".
  Kebijakan timpa meminta konfirmasi kedua karena menimpa baris lokal yang
  lebih baru; baris yang tidak ada di kiriman tetap, tidak dihapus.
- `android:usesCleartextTraffic="true"` dipakai karena tujuan transfer adalah
  alamat privat sembarang di LAN; TLS + pinning ditunda (lihat §9 rencana).

Bukti: `:feature:order:testDebugUnitTest` 490 test, `:app:testDebugUnitTest`
hijau, `:app:lintDebug` 0 error (45 warning pin versi dependensi), termasuk
round-trip pengirim<->penerima di loopback. Uji dua HP nyata (router, hotspot,
AP isolation) **belum diverifikasi**: sesi ini hanya punya satu emulator yang
dipakai bersama thread lain.
