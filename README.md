# ShopYoo / shopyoo

> Bagian atas Bahasa Indonesia, bagian bawah English (struktur sama, nomor sama).

---

## Bahasa Indonesia

### 1. Apa itu ShopYoo

ShopYoo (`shopyoo`) adalah aplikasi Android offline-first untuk warung kecil,
dibangun untuk Cemilin Pempek Samarinda: mencatat order, mencetak/membagikan
struk, mengelola katalog, dan membaca laporan penjualan. Semua data tersimpan
lokal di HP; internet hanya dipakai untuk fitur opsional (sinkronisasi server
dan share struk).

- Nama aplikasi: `shopyoo`
- Package: `id.warung.monitor`
- Versi: lihat `android/app/build.gradle.kts` (`versionName`)
- Tanpa login/PIN: akses pertama langsung ke halaman utama
- Bahasa tampilan: Bahasa Indonesia; tema gelap sebagai default

### 2. Fitur

- **Order**: buat order dari katalog atau nominal bebas, pilih pelanggan dari
  kontak (opsional) atau ketik manual, qty lewat tombol `-`/`+` atau keyboard,
  diskon dalam nominal rupiah dengan format otomatis (`1.000.000`).
- **Struk**: format WhatsApp Business, share ke semua aplikasi (WhatsApp,
  Telegram, email, dll.).
- **Riwayat**: daftar order tersimpan, buka untuk edit, hapus dengan konfirmasi,
  share struk ulang.
- **Katalog**: tambah/ubah produk, tandai produk muncul atau tidak di laporan.
- **Metode pembayaran**: kelola daftar metode (Tunai, QRIS, dll.).
- **Laporan**: tab Transaksi dan Per Produk, filter periode (hari ini, minggu
  ini, bulan ini, rentang tanggal), ringkasan omset, item terjual, produk unik.
  Pemrosesan data laporan dikerjakan di Rust dari DB Room read-only.
- **Import/Export**: cadangkan dan pulihkan data warung lewat file; logika di
  Rust, Kotlin hanya UI dan penulis transaksi Room.
- **Pengaturan toko**: identitas warung, logo, zona waktu, tema terang/gelap,
  retensi riwayat, deteksi, sinkronisasi server opsional.
- **Backup ke Google Drive** (perencanaan): otomatis harian/mingguan/bulanan,
  default bulanan.

### 3. Cara pakai

1. Pasang APK (`:app:assembleDebug` / `assembleRelease`).
2. Buka aplikasi - langsung masuk Home tanpa login.
3. Atur identitas warung dan logo di Pengaturan.
4. Isi katalog produk dan metode pembayaran.
5. Tekan `+` untuk order baru, simpan, lalu share struk.
6. Lihat ringkasan di Home dan laporan lengkap di menu Laporan.
7. Atur retensi dan (nanti) backup di Pengaturan.

### 4. Arsitektur singkat

```
Android (Kotlin + Compose)  ->  UI saja
        |                       memanggil Rust lewat FFI (UniFFI)
        v
rust-core/report-engine     ->  baca DB Room read-only, hitung laporan,
                                export/import, semua logika data
        ^
        |
Room (Kotlin)               ->  satu-satunya penulis dan pemigrasi DB
```

- Aturan utama: **DB -> Rust -> Kotlin**. Rust mengolah data; Kotlin hanya
  menampilkan hasil dan menulis batch ke Room.
- Rust membuka DB read-only dengan `busy_timeout` dan cek `PRAGMA user_version`.

### 4.1 Aplikasi desktop laporan (Rust + egui)

Aplikasi desktop di `desktop/` membaca laporan dari HP lewat Wi-Fi lokal.
Tidak ada input alamat atau port: pengguna cukup menekan tombol.

Alur menghubungkan:

1. Di HP, buka layar **Hubungkan desktop**. Layar ini mendaftarkan service
   mDNS `_shopyoo._tcp.local` (Android membatasi service di background, jadi
   service hanya aktif selama layar itu terbuka).
2. Pastikan HP dan desktop berada di Wi-Fi yang sama (Wi-Fi router atau
   hotspot HP).
3. Di desktop, klik **Scan HP**. Desktop mencari service mDNS selama 3 detik
   dan menampilkan daftar HP yang ditemukan.
4. Pilih HP, lalu klik **Hubungkan**. HP menampilkan dialog izin
   (`Izinkan`/`Tolak`); setelah diizinkan, desktop menarik data laporan ke
   salinan SQLite lokal dan laporannya tetap bisa dibaca walau HP nanti
   terputus.
5. Tombol **Tema** menukar mode gelap (default) dan terang.

Catatan: server mDNS di sisi HP belum dibangun di repo Android, dan alur ini
baru teruji di desktop dengan service mDNS palsu, belum di perangkat nyata.

### 5. Struktur folder

| Folder | Isi |
| --- | --- |
| `android/` | Aplikasi Kotlin + Compose (`app`, `core:*`, `feature:*`) |
| `rust-core/` | Workspace Cargo: `report-engine`, `core-ffi`, serta engine kamera lama |
| `contracts/` | JSON Schema bersama |
| `server/` | Server metadata opsional (Axum + SQLite) |
| `desktop/` | Aplikasi desktop Rust (egui) pembaca laporan lewat Wi-Fi lokal |
| `docs/` | Perencanaan dan keputusan desain |
| `tools/` | Skrip build dan verifikasi |
| `testdata/` | Data uji |

### 6. Build dan test

```powershell
# Rust
cd rust-core
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace

# Android
cd ..\android
.\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Butuh JDK 17, Android SDK, NDK, dan Rust MSRV 1.96.

### 6.1 Lokasi hasil build

APK Android (setelah `assembleDebug` / `assembleRelease`):

| Build | Lokasi |
| --- | --- |
| Debug (universal) | `android/app/build/outputs/apk/debug/app-universal-debug.apk` |
| Release per ABI | `android/app/build/outputs/apk/release/app-arm64-v8a-release.apk`, `app-armeabi-v7a-release.apk`, `app-x86_64-release.apk` |
| Android test | `android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

Untuk memasang: `adb install -r android/app/build/outputs/apk/debug/app-universal-debug.apk`.

APK release juga bisa diunduh dari GitHub: jalankan workflow `Release APK`
(Actions, manual), lalu unduh dari halaman Releases atau artifact Actions.

Desktop (pembaca laporan, lihat `docs/desktop-report-reader-plan.md`):
binary Rust hasil `cargo build --release` ada di `desktop/target/release/`;
hasil build yang dibagikan ada di `desktop/release/`.

### 7. Hak akses

- Internet: hanya untuk fitur opsional (server, share). Aplikasi tetap jalan
  offline.
- Kamera/waktu: hanya bila fitur kamera dan deteksi meja dipakai.
- Tidak ada video yang dikirim keluar perangkat.

### 8. Dokumentasi

- `docs/mvp-order-struk.md` - fitur order/struk
- `docs/laporan-ux.md` - rancangan laporan
- `docs/report-rust-db-plan.md` dan `report-rust-db-test-plan.md` - DB -> Rust
- `docs/laporan-import-export.md` - backup/restore
- `docs/backup-google-drive-plan.md` - rencana backup Google Drive
- `docs/laporan-feedback-plan.md` - rencana fitur laporkan masalah/masukan
- `docs/desktop-report-reader-plan.md` - rencana aplikasi desktop pembaca laporan
- `docs/android-app-plan.md` - rencana aplikasi
- `docs/status.md` - status implementasi

### 9. Status

Lihat `docs/status.md`. Fitur order, katalog, riwayat, laporan, dan
import/export sudah ada di kode; backup Google Drive masih perencanaan.

---

## English

### 1. What ShopYoo is

ShopYoo (`shopyoo`) is an offline-first Android app for small shops, built for
Cemilin Pempek Samarinda: take orders, print/share receipts, manage the
catalog, and read sales reports. All data stays on the phone; the internet is
only used for optional features (server sync, sharing receipts).

- App name: `shopyoo`
- Package: `id.warung.monitor`
- Version: see `android/app/build.gradle.kts` (`versionName`)
- No login/PIN: first launch goes straight to Home
- UI language: Indonesian; dark theme by default

### 2. Features

- **Orders**: create from the catalog or a free amount, pick a customer from
  contacts (optional) or type one, qty via `-`/`+` or keyboard, discount in
  rupiah with automatic money formatting (`1.000.000`).
- **Receipts**: WhatsApp-Business style text, shared to any app (WhatsApp,
  Telegram, email, ...).
- **History**: saved orders, open to edit, delete with confirmation, share
  again.
- **Catalog**: add/edit products, mark whether a product shows in reports.
- **Payment methods**: manage the list (Cash, QRIS, ...).
- **Reports**: Transactions and Per Product tabs, period filter (today, this
  week, this month, date range), totals for revenue, items sold, unique
  products. Report data is computed in Rust from the Room DB read-only.
- **Import/Export**: back up and restore shop data from a file; logic in Rust,
  Kotlin only renders UI and writes batches into Room.
- **Store settings**: shop identity, logo, time zone, light/dark theme, history
  retention, detection, optional server sync.
- **Google Drive backup** (planned): automatic daily/weekly/monthly, monthly by
  default.

### 3. How to use

1. Install the APK (`:app:assembleDebug` / `assembleRelease`).
2. Open the app - Home opens without login.
3. Set shop identity and logo in Settings.
4. Fill the product catalog and payment methods.
5. Tap `+` for a new order, save, then share the receipt.
6. Check Home totals and the full report under Reports.
7. Set retention and (later) backup in Settings.

### 4. Short architecture

```
Android (Kotlin + Compose)  ->  UI only
        |                       calls Rust through FFI (UniFFI)
        v
rust-core/report-engine     ->  reads the Room DB read-only, computes reports,
                                export/import, all data logic
        ^
        |
Room (Kotlin)               ->  the only DB writer and migrator
```

- Core rule: **DB -> Rust -> Kotlin**. Rust processes data; Kotlin shows the
  result and writes batches into Room.
- Rust opens the DB read-only with `busy_timeout` and a `PRAGMA user_version`
  check.

### 4.1 Desktop report app (Rust + egui)

The desktop app in `desktop/` reads reports from the phone over the local
Wi-Fi. There is no address or port to type: the user only presses buttons.

1. On the phone, open the **Connect desktop** screen. It advertises the mDNS
   service `_shopyoo._tcp.local` (Android restricts background services, so it
   is only active while that screen is open).
2. Make sure the phone and the desktop are on the same Wi-Fi.
3. On the desktop, press **Scan HP**; it browses mDNS for 3 seconds and lists
   the phones it finds.
4. Pick a phone, press **Connect**, and approve the dialog on the phone.
   The desktop then pulls the report data into a local SQLite copy, so reports
   stay readable after the phone disconnects.
5. The **Theme** button toggles dark (default) and light mode.

Note: the phone-side mDNS server is not built in the Android app yet, and this
flow has only been tested on the desktop against a fake mDNS service, not on a
real device.

### 5. Folder layout

| Folder | Content |
| --- | --- |
| `android/` | Kotlin + Compose app (`app`, `core:*`, `feature:*`) |
| `rust-core/` | Cargo workspace: `report-engine`, `core-ffi`, legacy camera engines |
| `contracts/` | Shared JSON Schemas |
| `server/` | Optional metadata server (Axum + SQLite) |
| `desktop/` | Rust desktop app (egui) that reads reports over the local Wi-Fi |
| `docs/` | Plans and design decisions |
| `tools/` | Build and verification scripts |
| `testdata/` | Test data |

### 6. Build and test

Same commands as section 6 above (Rust: fmt, clippy, test; Android:
`gradlew.bat` test, lint, assemble). Requires JDK 17, Android SDK, NDK, and
Rust 1.96.

### 6.1 Build output locations

Android APKs (after `assembleDebug` / `assembleRelease`):

| Build | Location |
| --- | --- |
| Debug (universal) | `android/app/build/outputs/apk/debug/app-universal-debug.apk` |
| Release per ABI | `android/app/build/outputs/apk/release/app-arm64-v8a-release.apk`, `app-armeabi-v7a-release.apk`, `app-x86_64-release.apk` |
| Android test | `android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk` |

Install with: `adb install -r android/app/build/outputs/apk/debug/app-universal-debug.apk`.

Release APKs can also be downloaded from GitHub: run the `Release APK`
workflow (Actions, manual), then download from the Releases page or the
Actions artifact.

Desktop (report reader, see `docs/desktop-report-reader-plan.md`): the Rust
binary from `cargo build --release` lands in `desktop/target/release/`;
shared builds live in `desktop/release/`.

### 7. Permissions

- Internet: optional features only (server, sharing). The app works offline.
- Camera/time: only for the camera and table-detection features.
- No video ever leaves the device.

### 8. Documentation

Same list as section 8 above; all docs are written in Indonesian.

### 9. Status

See `docs/status.md`. Orders, catalog, history, reports, and import/export
already exist in code; Google Drive backup is still a plan.
