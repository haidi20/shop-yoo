# Desain FigCraft: Fitur Pembelian

Mockup UI/UX fitur **Pembelian** (belanja warung ke pemasok) sebagai file desain
FigCraft. Isinya menerjemahkan `docs/pembelian-ux-plan.md` menjadi 15 layar
siap-lihat, memakai token warna asli aplikasi (`DarkOrderColors`).

## File

| File | Isi |
| --- | --- |
| `pembelian-ux.figcraft` | File desain (15 frame layar + label judul). Buka di FigCraft |
| `build-pembelian-design.ps1` | Generator: menulis ulang file desain dari nol (reproducible) |
| `verify-pembelian-design.ps1` | Verifikasi struktural: batas frame, tabrakan teks, kalimat kunci |

## Cara pakai

Buka file:

```powershell
D:\app\FigCraft\figcraft.exe D:\projects\shop-yoo\docs\design\pembelian-ux.figcraft
```

atau lewat shortcut FigCraft di Desktop/Start Menu, lalu **File → Open**.

Build ulang setelah mengubah skrip:

```powershell
powershell -ExecutionPolicy Bypass -File docs\design\build-pembelian-design.ps1
```

Verifikasi sebelum commit (tanpa Gradle, tanpa membuka gambar):

```powershell
powershell -ExecutionPolicy Bypass -File docs\design\verify-pembelian-design.ps1
```

Skrip verifikasi mengembalikan exit 0 bila bersih, exit 1 bila ada masalah.
Yang diperiksa:

1. Setiap layar punya isi (bukan frame kosong).
2. Tidak ada layer yang keluar dari wadah yang memotongnya (`clip`).
3. Tidak ada dua teks yang kotaknya bertabrakan (>2 px).
4. Tidak ada node teks tanpa isi.
5. Kalimat kunci dari `pembelian-ux-plan.md` benar-benar ada di desain
   (mencegah desain "bergeser" dari rencana tanpa ketahuan).
6. Tidak ada placeholder (`TODO`, `lorem ipsum`).

Wadah bergulir diberi awalan nama `scroll-`; isinya boleh melewati batas
sebagai isyarat "bisa digulir" (mis. chip periode di layar 02).

## Peta layar

| # | Frame | Bagian rencana |
| --- | --- | --- |
| 01 | Home - ikon Pembelian di header kiri | §3.1, §3.2 |
| 02 | Pembelian - daftar dan ringkasan | §6.1, §6.2 |
| 03 | Form Pembelian - baru | §6.3, §6.5, §7 |
| 04 | Sheet Pilih dari katalog | §6.3a |
| 05 | Sheet biaya lain dan diskon | §6.4 |
| 06 | Pengaturan - baris Pembelian | §3.3 |
| 07 | Katalog - produk jualan | §6.3b |
| 08 | Katalog - bahan (tanpa harga jual) | §6.3b (validasi kondisional) |
| 09 | Sheet riwayat harga per pemasok | §2.4, §6.5 |
| 10 | Keadaan kosong, memuat, dan gagal | §6.2 |
| 11 | Katalog - label bahan di daftar | §6.3b (indikator daftar) |
| 12 | Form Pembelian - tablet 840 dp | §6.3 (layar lebar) |
| 13 | Alur navigasi | §4.2 |
| 14 | Token, tipografi, dan penanda | token `OrderColors.kt` |
| 15 | Catatan keputusan | §1, §2.2, §10.3 |

Penanda bernomor (lingkaran hijau) di beberapa layar merujuk ke daftar di
frame **14 Token, tipografi, dan penanda**.

## Token yang dipakai

Diambil dari `android/feature/order/src/main/kotlin/id/warung/monitor/feature/order/ui/OrderColors.kt`
(`DarkOrderColors`), bukan dikarang:

| Peran | Nilai |
| --- | --- |
| `background` | `#0B0B0B` |
| `card` | `#171717` |
| `surfaceElevated` | `#232323` |
| `inputBox` | `#262626` |
| `divider` | `#282828` |
| `textPrimary` | `#F5F5F5` |
| `textSecondary` | `#8E8E93` |
| `accent` | `#25D366` |
| `onAccent` | `#0B0B0B` |

Warna status di luar palet dasar, khusus badge:

| Status | Latar | Teks |
| --- | --- | --- |
| Lunas | `#16281D` | `#25D366` |
| Sebagian | `#3A2E12` | `#FFC53D` |
| Belum bayar | `#3A1C1B` | `#FF7A6E` |

Font: **Inter** (tersedia di FigCraft). Bobot 400/600/700, ukuran 10-26.
Angka uang sebaiknya memakai fitur `tnum` saat diimplementasikan di Compose
(`FontFeatureSetting("tnum")`), tetapi di mockup cukup Inter biasa.

## Yang sengaja tidak ada di desain

- Tab **Pembelian** di Laporan: ditolak untuk v1 (§10.2). Opsi fase 2.
- Kartu ringkasan pembelian di Home: fase 2 (§10.1).
- Stok, jatuh tempo utang, foto nota: fase 2 (§2.2, §14).
- Teks "laba" / "untung" / "profit": dilarang (§10.3).
- Input nama barang bebas di form pembelian dan tombol buat produk di sheet
  katalog: ditolak (§2.1, §6.3a).

## Catatan implementasi untuk Compose

Beberapa hal di mockup adalah representasi visual, bukan spesifikasi presisi:

- Tinggi frame 800 dp = layar 360x800 tanpa status bar. Di Compose, tinggi
  sebenarnya mengikuti window; yang perlu dijaga adalah urutan dan jarak antar
  blok (padding layar 16 dp, jarak kartu 8-14 dp).
- Chip periode digambar terpotong di kanan untuk menandakan `LazyRow` yang bisa
  digulir; di Compose chip terakhir tetap utuh saat digulir.
- Sheet digambar mulai y=112 (92% tinggi), sesuai
  `skipPartiallyExpanded = true` di rencana.
- Baris barang memakai kartu, bukan tabel, supaya tidak ada scroll horizontal
  di layar 5".

## Batasan

- Generator menulis posisi **absolut** (tanpa auto layout) agar hasilnya
  deterministik antar mesin. Mengubah teks lewat GUI bisa membuat lebar kotak
  tidak lagi pas; ubah lewat skrip lalu build ulang.
- Verifikasi memakai `figcraft-cli convert` ke JSON, jadi tidak butuh Gradle,
  emulator, atau perangkat.
