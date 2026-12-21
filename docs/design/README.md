# Desain FigCraft: Fitur Pembelian

Mockup UI/UX fitur **Pembelian** (belanja warung ke pemasok) sebagai file desain
FigCraft. Isinya menerjemahkan `docs/pembelian-ux-plan.md` menjadi 15 layar
siap-lihat, memakai token warna asli aplikasi (`DarkOrderColors`).

## File

| File | Isi |
| --- | --- |
| `pembelian-ux.figcraft` | File desain (15 frame layar + label judul) sekaligus prototipe interaktif. Buka di FigCraft |
| `build-pembelian-design.ps1` | Generator: menulis ulang file desain dari nol (reproducible) |
| `verify-pembelian-design.ps1` | Verifikasi struktural: batas frame, tabrakan teks, kalimat kunci |
| `build/pembelian-ux-prototype.html` | Hasil ekspor prototipe HTML (generated, tidak di-commit) |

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

## Prototipe interaktif

File `.figcraft` ini bukan cuma gambar diam: setiap layar punya **hotspot** yang
bisa diketuk di mode present, sehingga alur pembelian bisa dicoba seperti
aplikasi asli.

Isi prototipe:

- 1 flow bernama **Alur pembelian** (`Home -> Pembelian -> Form -> Sheet ->
  Simpan`); `start` di frame **01 Home** (id 2), jadi presentasi dibuka dari
  layar Home dan ikon Pembelian diketuk untuk masuk.
- 35 hotspot (`hot-*`) dengan 35 interaksi `navigate`. Semua tujuan menunjuk ke
  frame yang benar-benar ada (diperiksa oleh skrip build tahap 3).
- Transisi per hotspot disetel manual: `push left/right` untuk maju/kembali,
  `moveIn`/`moveOut` arah bawah untuk sheet, `dissolve` untuk layar keadaan dan
  lompatan dari frame alur (13).

Daftar lengkap hotspot (semua 35, sesuai isi file):

| Dari | Hotspot | Ke | Transisi |
| --- | --- | --- | --- |
| 01 Home | `hot-home-purchases` | 02 Pembelian | push kiri |
| 02 Pembelian | `hot-purchases-back` | 01 Home | push kanan |
| 02 Pembelian | `hot-purchases-new`, `hot-purchases-row` | 03 Form | push kiri |
| 03 Form | `hot-form-back`, `hot-form-save` | 02 Pembelian | push kanan |
| 03 Form | `hot-form-picker` | 04 Sheet pilih katalog | moveIn bawah |
| 03 Form | `hot-form-costs` | 05 Sheet biaya/diskon | moveIn bawah |
| 03 Form | `hot-form-history` | 09 Sheet riwayat harga | moveIn bawah |
| 04 Sheet katalog | `hot-picker-cancel`, `hot-picker-confirm` | 03 Form | moveOut bawah |
| 05 Sheet biaya | `hot-cost-close`, `hot-cost-apply` | 03 Form | moveOut bawah |
| 06 Pengaturan | `hot-settings-back` | 01 Home | push kanan |
| 06 Pengaturan | `hot-settings-purchases` | 02 Pembelian | push kiri |
| 07 Katalog jualan | `hot-cat-sale-save`, `hot-cat-sale-cancel` | 11 Katalog daftar | moveOut bawah |
| 08 Katalog bahan | `hot-cat-mat-save`, `hot-cat-mat-cancel` | 11 Katalog daftar | moveOut bawah |
| 09 Sheet riwayat | `hot-hist-x`, `hot-hist-close` | 03 Form | moveOut bawah |
| 10 Keadaan | `hot-state-empty-cta` | 03 Form | push kiri |
| 10 Keadaan | `hot-state-catalog-cta` | 11 Katalog daftar | push kiri |
| 10 Keadaan | `hot-state-period-cta`, `hot-state-retry` | 02 Pembelian | dissolve |
| 11 Katalog daftar | `hot-catalog-back` | 02 Pembelian | push kanan |
| 11 Katalog daftar | `hot-catalog-newproduct` | 07 Katalog jualan | moveIn bawah |
| 12 Tablet | `hot-tablet-back`, `hot-tablet-save` | 02 Pembelian | push kanan |
| 13 Alur navigasi | `hot-flow-home` | 01 Home | dissolve |
| 13 Alur navigasi | `hot-flow-purchases` | 02 Pembelian | dissolve |
| 13 Alur navigasi | `hot-flow-form` | 03 Form | dissolve |
| 13 Alur navigasi | `hot-flow-picker` | 04 Sheet katalog | dissolve |
| 13 Alur navigasi | `hot-flow-costs` | 05 Sheet biaya | dissolve |
| 13 Alur navigasi | `hot-flow-history` | 09 Sheet riwayat | dissolve |

Cara present:

```powershell
D:\app\FigCraft\figcraft.exe D:\projects\shop-yoo\docs\design\pembelian-ux.figcraft
```

Lalu tekan **Alt+Ctrl+Enter** (FigCraft menyebutnya Alt+Cmd+Enter; di Windows
`Cmd` = `Ctrl`). Presentasi mulai dari flow **Alur pembelian**, yaitu layar 01
Home. `Shift+Space` membuka preview mengambang yang ikut berubah saat desain
diedit.

Link present untuk frame Home (id 2), dari perintah `proto.link`:

```text
figcraft://present/2
```

Buka file desain dulu, lalu tempel link itu (atau `proto.present {link}` lewat
`figcraft-cli`). Skema ini memakai **id frame**, bukan path file, jadi link
hanya berlaku untuk file yang sama.

Skrip build mengekspor HTML sendiri di tahap 2 lewat perintah
`file.exportPrototypeHtml` (path keluarannya parameter `-PrototypeHtml`, default
`docs/design/build/pembelian-ux-prototype.html`). Untuk melewatinya, jalankan
build dengan `-NoPrototypeHtml`. Ekspor manual setara dengan skrip satu baris:

```powershell
# PowerShell 5.1: jangan pakai Set-Content -Encoding utf8 (menulis BOM dan
# membuat figcraft-cli gagal parse). Tulis UTF-8 tanpa BOM.
$json = '{"command":"file.exportPrototypeHtml","params":{"path":"docs/design/build/pembelian-ux-prototype.html"}}' + "`n"
[System.IO.File]::WriteAllText("$env:TEMP\export.jsonl", $json, (New-Object System.Text.UTF8Encoding($false)))
figcraft-cli run "$env:TEMP\export.jsonl" --in docs\design\pembelian-ux.figcraft
```

HTML hasil ekspor ada di `docs/design/build/pembelian-ux-prototype.html`
(~1,3 MB, mandiri tanpa server). Direktori `build/` sudah masuk `.gitignore`,
jadi hasil ekspor tidak ikut ter-commit - jalankan skrip build untuk
menghasilkannya lagi.

Aturan saat mengubah prototipe:

1. Hotspot harus dibuat **paling akhir** di dalam frame layar (sesudah semua
   isi), supaya tidak tertutup layer lain.
2. Kabel pertama antara dua layar yang belum terhubung otomatis memulai flow
   baru. Karena itu `hot-catalog-back` (layar 11) harus dipasang **sebelum**
   sheet 07/08; kalau dibalik akan muncul `Flow 2`.
3. `proto.flow.rename` dijalankan sekali di akhir supaya tetap 1 flow bernama
   "Alur pembelian".
4. Tahap 3 skrip build memeriksa jumlah flow, jumlah hotspot, dan bahwa setiap
   `dest` menunjuk frame valid; exit 1 bila ada yang melenceng.

Build ulang selalu menghasilkan GUID node baru, jadi diff `pembelian-ux.figcraft`
selalu terlihat berubah walau isinya sama. Struktur hasilnya deterministik:
setelah semua `guid` dinormalisasi, dua hasil build identik (693 node, 1 flow,
`next_id` sama).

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
