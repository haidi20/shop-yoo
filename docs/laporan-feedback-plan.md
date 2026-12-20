# Perencanaan fitur "Laporkan masalah / Kirim masukan"

Status: rencana, belum dikerjakan
Target: aplikasi Android ShopYoo (`id.warung.monitor`)

Catatan istilah: dokumen ini memakai "laporan" dalam arti **laporan masalah
atau masukan dari pengguna** (bug report/feedback), bukan laporan penjualan.
Untuk arti kedua, lihat §11.

## 1. Tujuan

Memberi pemilik warung cara mudah melaporkan bug atau memberi saran tanpa
harus tahu istilah teknis, sambil mengumpulkan informasi yang cukup bagi
developer untuk mereproduksi masalah - tanpa membocorkan data pelanggan dan
tanpa menyimpan kredensial email di aplikasi.

## 2. Keputusan awal

- **Tidak mengirim email secara diam-diam dari aplikasi.** Aplikasi menyusun
  isi laporan, lalu membuka aplikasi email pengguna (Gmail, dsb.) dengan
  alamat, subjek, dan isi sudah terisi. Pengguna tetap menekan "Kirim" di
  aplikasi email.
- Alasannya: mengirim langsung butuh kredensial SMTP/OAuth. Menaruh
  password Gmail atau refresh token di APK bisa diekstrak siapa pun;
  scope Gmail untuk mengirim email termasuk *restricted scope* dan butuh
  verifikasi Google yang berat. Ini melanggar prinsip offline-first dan
  keamanan repo.
- Tanpa aplikasi email? Tampilkan dialog: alamat developer, tombol
  `Salin laporan`, dan tombol `Bagikan` (share sheet biasa).
- Semua pengumpulan data berjalan di perangkat. Tidak ada server baru di
  MVP.

## 3. Titik masuk (entry point)

1. `Pengaturan` -> bagian `Bantuan` -> `Laporkan masalah`.
2. Dari banner error di layar Laporan/Impor: tautan `Laporkan` (opsional,
   P1) yang membuka form dengan jenis `Bug` dan deskripsi terisi sebagian.
3. Jangan taruh di menu utama Home agar tidak berisik untuk kasir.

## 4. Rancangan form

Urutan field (hanya 2 yang wajib, sisanya opsional agar cepat):

| No | Field | Tipe | Wajib | Aturan |
| --- | --- | --- | --- | --- |
| 1 | Jenis laporan | chip: `Bug`, `Saran`, `Pertanyaan`, `Data salah` | ya | default `Bug` |
| 2 | Judul | teks satu baris | ya | 5-80 karakter |
| 3 | Ceritakan masalahnya | teks multiline | ya | 10-2000 karakter |
| 4 | Langkah yang dilakukan | teks multiline | tidak | placeholder berurutan (1. buka..., 2. tekan...) |
| 5 | Yang diharapkan / yang terjadi | teks multiline | tidak | dipisah dua kolom di layar lebar |
| 6 | Screenshot | `PickVisualMedia` / `OpenDocument` gambar | tidak | maks 3, masing-masing maks 5 MB, ada pratinjau + tombol hapus |
| 7 | Log aplikasi | switch | tidak | default **mati**; saat dinyalakan tampilkan daftar apa yang akan dikirim dan ukurannya |
| 8 | Info perangkat | kartu read-only | otomatis | lihat §5, bisa dibuka-tutup |
| 9 | Kontak balik | teks email/WhatsApp | tidak | tidak divalidasi ketat; hanya ditampilkan ke developer |
| 10 | Persetujuan | checkbox | ya (bila lampiran/log aktif) | "Saya setuju data teknis di atas dikirim ke developer" |

Tombol aksi: `Kirim` (primary) dan `Batal`. Setelah `Kirim`: status
`Membuka aplikasi email...` lalu kembali ke form dengan snackbar
`Laporan disiapkan. Tekan Kirim di aplikasi email.` File lampiran dibersihkan
setelah 24 jam.

Pencegahan spam sederhana: tombol `Kirim` nonaktif 60 detik setelah kirim
terakhir, dan judul/deskripsi harus lolos panjang minimum.

## 5. Info perangkat otomatis (hanya teknis, tanpa data pelanggan)

- Nama + `versionName` + `versionCode` aplikasi.
- Versi Android (API level), merek/model perangkat, ABI aktif.
- Kelas RAM (mis. `4-6 GB`), bukan jumlah byte mentah.
- Bahasa dan zona waktu perangkat.
- Status engine Rust: termuat/tidak, profil onboarding bila ada.
- Ukuran file DB (MB), jumlah pesanan, jumlah produk katalog - **tanpa**
  nama pelanggan, nomor HP, isi pesanan, atau total omzet.

Kartu ini memakai label ramah, misalnya `Aplikasi: ShopYoo 0.2.10 (15)`.

## 6. Opsi pengiriman email

### 6.1 Opsi A (rekomendasi MVP): intent email pengguna

- Alamat: `developer@gmail.com` (isi alamat asli di konstanta
  `DEVELOPER_EMAIL`, jangan sampai salah platform).
- Subjek: `[ShopYoo] Bug: <judul singkat>` (potong 60 karakter).
- Isi: ringkasan + info perangkat + log (bila dipilih) sebagai teks.
- Lampiran screenshot: `ACTION_SEND` dengan `type = "*/*"`,
  `EXTRA_STREAM` daftar `content://` dari `FileProvider`,
  `FLAG_GRANT_READ_URI_PERMISSION`, plus `EXTRA_EMAIL` dan `EXTRA_SUBJECT`.
  Bila tanpa lampiran, pakai `ACTION_SENDTO` dengan `mailto:` agar hanya
  aplikasi email yang muncul.
- Selalu cek `resolveActivity(packageManager)`; bila null -> fallback §6.3.
- Kelebihan: tanpa kredensial, tanpa jaringan dari aplikasi, tanpa server.
- Kekurangan: bergantung pada aplikasi email di perangkat; pengguna bisa
  membatalkan.

### 6.2 Opsi B (nanti, bila perlu kirim sekali tekan): backend kecil

Aplikasi `POST` laporan (JSON + lampiran) ke server, server yang mengirim
email lewat SMTP/mail API ke Gmail developer. Butuh server, antrean retry,
dan kebijakan privasi. Jangan pernah menaruh API key email di APK. Ini di luar
scope MVP dan bertentangan dengan offline-first bila dijadikan satu-satunya
jalur.

### 6.3 Fallback tanpa aplikasi email

Dialog dengan: alamat developer yang bisa diklik (copy), ringkasan laporan,
tombol `Salin laporan` (ClipboardManager) dan `Bagikan lewat aplikasi lain`
(`ACTION_SEND` teks). Screenshot bisa disimpan ke folder `Unduhan` bila
pengguna ingin melampirkannya manual.

## 7. Privasi dan keamanan

- Log dikumpulkan lalu **diredaksi**: tanpa URL lengkap, token, password,
  nama pelanggan, nomor HP, atau path berisi nama pengguna.
- Screenshot diberi peringatan: bisa memuat nama/HP pelanggan; pengguna
  melihat pratinjau dan bisa menghapus sebelum kirim.
- Data warung (export DB) **tidak** dilampirkan otomatis; hanya bila
  pengguna memilih di §11.
- `FileProvider` dibatasi ke `filesDir/feedback/` via `paths.xml`.
- File lampiran dibuat di cache privat dengan prefix acak dan dihapus
  setelah dikirim/dibatalkan (juga pembersihan saat start bila > 24 jam).
- Tidak ada akses kontak, lokasi, atau nomor IMEI.

## 8. Arsitektur kode (Kotlin UI, data dari perangkat)

```
Pengaturan -> Laporkan masalah
   FeedbackRoute (state holder)
      FeedbackFormState (data class, validasi murni)
         -> FeedbackValidator      (unit test)
         -> FeedbackComposer        (subjek + isi email, murni)
         -> DeviceInfoProvider      (Build, PackageManager)
         -> LogCollector            (baca log aplikasi -> redaksi)
         -> AttachmentStore         (FileProvider, batas ukuran)
         -> EmailLauncher           (intent + fallback)
   FeedbackScreen (stateless composable)
```

- Semua logika penyusunan pesan adalah fungsi murni supaya bisa diuji tanpa
  perangkat dan tanpa gradle (lihat §10).
- Rust tidak dilibatkan kecuali pengguna memilih melampirkan export data
  (§11), yang memakai `export_data` yang sudah ada.
- Modul: taruh di `feature:feedback` baru atau `feature:settings` bila ingin
  lebih kecil; ikuti pola modul order.

## 9. Teks UI

| Keadaan | Teks |
| --- | --- |
| Judul layar | `Laporkan masalah` |
| Jenis | `Jenis laporan` |
| Deskripsi | `Ceritakan masalahnya` |
| Langkah | `Langkah yang dilakukan (opsional)` |
| Screenshot | `Tambah screenshot` |
| Log | `Sertakan log aplikasi` |
| Info | `Info perangkat` |
| Kirim | `Kirim` |
| Siap | `Laporan disiapkan. Tekan Kirim di aplikasi email.` |
| Tanpa email app | `Tidak ada aplikasi email. Salin laporan lalu kirim ke developer@...` |
| Gagal lampiran | `Screenshot terlalu besar (maks 5 MB).` |
| Validasi | `Judul minimal 5 karakter.` / `Ceritakan masalahnya minimal 10 karakter.` |

## 10. Rencana uji (mock, tanpa gradle)

### 10.1 Unit murni

| No | Kasus | Harapan |
| --- | --- | --- |
| F1 | Judul kosong / 4 karakter | Tidak valid, pesan spesifik |
| F2 | Judul 81 karakter | Ditolak atau dipotong sesuai aturan |
| F3 | Deskripsi 9 karakter | Tidak valid |
| F4 | Deskripsi 2001 karakter | Ditolak (batas 2000) |
| F5 | Subjek memuat `[ShopYoo] Bug:` + judul | Prefix benar, potong 60 |
| F6 | Isi memuat jenis, judul, deskripsi, info perangkat | Semua ada berurutan |
| F7 | Log dengan token/password/URL | Tidak ada token/password/URL lengkap di hasil |
| F8 | Log dengan nama pelanggan | Nama diredaksi |
| F9 | Screenshot 0/3/4 file | 4 ditolak |
| F10 | Screenshot 5,1 MB | Ditolak dengan pesan ukuran |
| F11 | Email kosong (tidak diisi) | Field kontak dihilangkan dari isi |
| F12 | Persetujuan tidak dicentang tapi log aktif | Tombol kirim nonaktif |
| F13 | Semua field wajib valid | `canSend = true` |
| F14 | Cooldown 60 dtk | Tombol nonaktif sampai waktu habis |
| F15 | Alamat developer | Persis `DEVELOPER_EMAIL`, tidak ada placeholder |

### 10.2 UI (Compose + Robolectric, pola `ReportScreenVisibilityTest.kt`)

| No | Kasus | Harapan |
| --- | --- | --- |
| U1 | Buka form | Field wajib tampil, tombol kirim nonaktif |
| U2 | Isi valid | Tombol kirim aktif |
| U3 | Tekan `Kirim` | Callback email dipanggil dengan subjek/isi benar |
| U4 | Tambah lalu hapus screenshot | Daftar pratinjau kembali kosong |
| U5 | Nyalakan log | Daftar isi log + ukuran tampil |
| U6 | Rotasi layar | Isi form tetap (rememberSaveable) |
| U7 | Fallback tanpa email app | Dialog salin/bagikan tampil |
| U8 | Kembali dengan isi | Konfirmasi `Buang laporan?` |

### 10.3 Intent (Robolectric)

| No | Kasus | Harapan |
| --- | --- | --- |
| I1 | Dengan lampiran | `ACTION_SEND`, `*/*`, `EXTRA_EMAIL` berisi alamat developer, grant read |
| I2 | Tanpa lampiran | `ACTION_SENDTO` + `mailto:`, hanya app email |
| I3 | `Uri` lampiran | `content://` dari authority `applicationId.fileprovider` |
| I4 | Tidak ada resolver | `null` -> jalur fallback, bukan crash |
| I5 | Subjek panjang | Tetap satu baris, tanpa newline |

### 10.4 Manual di perangkat

| No | Kasus | Harapan |
| --- | --- | --- |
| M1 | Gmail terpasang | Compose terbuka, terisi; kirim manual berhasil |
| M2 | Aplikasi email dihapus/dinonaktifkan | Dialog fallback muncul |
| M3 | Screenshot 1 file | Terlampir di email |
| M4 | Batalkan email | File cache tetap lalu dibersihkan saat berikutnya |
| M5 | Layar kecil 4 GB RAM | Form tidak jank, gambar di-downsample |
| M6 | Tanpa internet | Email tetap disusun (draft), tidak ada crash |

## 11. Jika yang dimaksud "laporan" adalah laporan penjualan

Alternatif singkat, memakai fitur export yang sudah ada:

- Tambah tombol `Kirim laporan` di layar Laporan -> memanggil
  `preview_export`/`export_data` (Rust) ke file sementara `cacheDir`,
  lalu membuka `ACTION_SEND` dengan lampiran `content://` dan isi:
  nama warung, periode, total transaksi, omset.
- Format default CSV untuk dibaca di Excel; JSONL hanya untuk cadangan.
- Peringatan privasi wajib: file berisi nama pelanggan dan nominal.
- Email developer di sini hanya relevan bila pemilik ingin mengirim ke
  developer untuk bantuan; untuk kebutuhan pemilik sendiri, pilih
  penerima saat mengirim.
- Uji memakai export yang sudah ada (round-trip) + intent lampiran.

## 12. Tahapan

| Tahap | Isi | Perkiraan |
| --- | --- | --- |
| P0 | Form + validasi + komposer email + intent tanpa lampiran + fallback salin | 2-3 jam |
| P1 | Screenshot via FileProvider, log + redaksi, info perangkat | 2-3 jam |
| P2 | Test unit/Compose/Robolectric lengkap, aksesibilitas, teks Indonesia | 1-2 jam |
| P3 | (Opsional) lampiran export laporan penjualan (§11) dan tombol dari banner error | 1-2 jam |

## 13. Risiko dan keputusan terbuka

- **Alamat email developer**: isi alamat Gmail yang benar; jangan pakai
  placeholder di build rilis.
- **Ukuran lampiran**: Gmail membatasi sekitar 25 MB per email; form
  membatasi jauh di bawah itu (3 x 5 MB).
- **Data pribadi di screenshot**: hanya peringatan, tidak bisa dideteksi
  otomatis.
- **Tanpa aplikasi email**: fallback salin/bagikan, bukan kegagalan.
- **Kirim sekali tekan tanpa interaksi**: tidak mungkin tanpa backend
  (§6.2); keputusan MVP adalah semi-otomatis.
- **Kebijakan privasi**: bila log dikirim, sebutkan di kebijakan privasi
  aplikasi.
- **Skill untuk pengerjaan**: `compose-state-and-effects`,
  `compose-component-design`, `compose-ui-testing-patterns`,
  `android-intent-security`, `android-permissions-security`,
  `kotlin-api-design`, `kotlin-control-flow`, `adaptive`, `edge-to-edge`,
  `testing-setup`, `gradle-run`, `gitpush`.
