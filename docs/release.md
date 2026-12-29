# Rilis APK, model, dan perangkat operasional

Status: **aktif sebagian** (2026-12-29). Workflow rilis APK split ABI dan
keystore rilis sudah ada; APK arm64-v8a bertanda tangan rilis terpasang dan
berjalan di emulator. Model ONNX produksi dan distribusi Play Store belum ada.

## 1. Artefak rilis

| Artefak | Lokasi | Dikelola |
| --- | --- | --- |
| APK/AAB | CI artifact + distribusi terpilih | Gradle + signing key |
| `libcore_ffi.so` | `jniLibs/<abi>` di APK | `tools/android-build/build-rust.{ps1,sh}` |
| Binding Kotlin UniFFI | `app/build/generated/uniffi/kotlin` | Build script; jangan edit tangan |
| Model ONNX | Asset APK atau unduhan terpisah | Checksum + lisensi |
| Symbol native | Crash reporting | Upload tiap rilis |
| Log build | CI artifact | Retensi 30 hari |

## 2. Signing

- Debug APK hanya untuk internal; jangan dibagikan ke warung.
- Release key berada di CI secret/Keystore, tidak di repo dan tidak di mesin developer
  biasa.
- Simpan salinan recovery key di tempat aman di luar repo; kehilangan key berarti
  tidak bisa memperbarui APK yang sudah terpasang.
- `storeFile` di `android/keystore.properties` relatif terhadap folder `android/`
  (misalnya `storeFile=release.jks` berarti `android/release.jks`). Build gagal
  jelas bila file keystore tidak ditemukan; jangan biarkan build jatuh diam-diam
  ke debug key saat konfigurasi rilis salah.
- Aktifkan Play App Signing jika distribusi lewat Play Store.
- Jangan memakai debug key untuk build yang menyimpan kredensial kamera nyata.

### 2.1 Keystore rilis aktif (2026-12-29)

- Alias: `shopyoo`, RSA 4096, valid s.d. 2054-05-16, DN
  `CN=ShopYoo, O=ShopYoo, L=Samarinda, ST=Kalimantan Timur, C=ID`.
- Fingerprint sertifikat (dipakai untuk mendaftarkan OAuth client Android):
  - SHA-256 `84:D8:B6:EE:F2:72:74:05:A9:5C:08:26:6C:4C:C9:29:9E:05:FB:64:B9:86:56:A9:00:48:DE:A1:A7:14:AE:6F`
  - SHA-1 `08:EA:FF:C4:95:73:DF:48:B9:B3:67:DD:36:78:B3:AE:36:BC:50:3B`
- Berkas `release.jks` + password disimpan **di luar repo** di
  `~/.shop-yoo-signing/` (mesin build macOS). Salinan recovery wajib disimpan di
  tempat aman lain; kehilangan file ini berarti APK tidak bisa diperbarui.
- Empat secret Actions (`RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`,
  `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`) sudah terisi untuk
  `haidi20/shop-yoo`; `GOOGLE_OAUTH_CLIENT_ID` dan
  `GOOGLE_OAUTH_REDIRECT_SCHEME` diset sebagai Variables.
- Alur lokal (macOS/Linux):
  1. Jalankan `tools/android-build/build-rust.sh Release` agar `jniLibs/` dan
     binding Kotlin UniFFI dibuat dari source Rust yang sama. Di Windows
     gunakan `tools/android-build/build-rust.ps1`.
  2. `android/keystore.properties` menunjuk
     `../../../.shop-yoo-signing/release.jks` (git-ignored), lalu
     `./gradlew :app:assembleRelease` menghasilkan tiga APK split ABI bertanda
     tangan sertifikat di atas.
  Jangan menjalankan Gradle rilis tanpa langkah 1 setelah source Rust/UniFFI
  berubah: `.so` lama di `jniLibs/` dapat kehilangan simbol baru sehingga layar
  Laporan gagal dengan pesan "Layanan laporan gagal dimuat".
  Gate `:app:verifyCoreFfiStaging` berjalan otomatis sebelum build debug/release
  dan menggagalkan build bila salah satu dari tiga `.so` tidak mengekspor semua
  simbol `uniffi_core_ffi_*` yang dirujuk binding Kotlin.
  APK debug tetap memakai debug key, jadi build debug **tidak** bisa memperbarui
  build rilis atau sebaliknya.

## 3. Strategi update

| Jalur | Kelebihan | Kekurangan | Kapan dipakai |
| --- | --- | --- | --- |
| Play Store | Update otomatis, rollback staged | Butuh akun, review, ukuran | Distribusi umum |
| Sideload terkelola | Kontrol penuh, cepat | Update manual, risiko versi bercampur | Pilot warung |
| MDM/kiosk | Kebijakan perangkat | Biaya dan kompleksitas | Banyak lokasi |

Aturan:

- `versionCode` selalu naik; `versionName` mengikuti semver. Setiap build
  APK/AAB (`assemble*`, `bundle*`, `install*`, `package*`, `build`) menaikkan
  `versionCode` +1 dan patch `versionName` +1 secara otomatis; nilai terakhir
  disimpan di `android/version.properties` dan ditulis ulang oleh
  `android/app/build.gradle.kts`. Override `-PversionCode`/`-PversionName`
  menimpa build itu dan ikut disimpan untuk build berikutnya.
- Update di tempat hanya diterima Android bila `applicationId`, sertifikat
  penanda tangan, dan `versionCode` cocok (sertifikat sama, versi lebih tinggi).
  Sertifikat berbeda menghasilkan `INSTALL_FAILED_UPDATE_INCOMPATIBLE` atau pesan
  "package conflicts with an existing package"; satu-satunya jalan adalah
  uninstall yang menghapus data lokal. Debug keystore juga berbeda per mesin,
  jadi build debug dari mesin lain tidak bisa memperbarui build debug yang sudah
  terpasang. Selalu bandingkan fingerprint sertifikat APK baru dengan aplikasi
  yang terpasang sebelum dibagikan.
- Schema database dan model harus kompatibel dengan satu versi sebelumnya.
- Update tidak boleh menghapus PIN, kamera, atau konfigurasi meja.
- Rollback aplikasi tidak boleh menurunkan schema tanpa migrasi teruji.

## 4. Matriks ABI dan perangkat

| ABI | Paket | Engine AI | Catatan |
| --- | --- | --- | --- |
| `arm64-v8a` | Ya | Ya | Target utama; wajib diuji fisik |
| `armeabi-v7a` | Kompatibilitas paket | Tidak | Jangan janjikan deteksi |
| `x86_64` | Emulator | Terbatas | Hanya untuk test UI/runtime |

`app/build.gradle.kts` memakai `ndk.abiFilters` untuk tepat tiga ABI di atas. Dependensi
`jna` dan `onnxruntime-android` membawa ABI lain (`x86`, `mips`, `mips64`); tanpa filter
APK debug membengkak 186 MB tanpa perangkat target. Setelah filter: 143 MB. Jangan
menambah ABI tanpa memperbarui tabel ini dan menguji perangkat nyata.

Build rilis memakai ABI split: `:app:assembleRelease` menghasilkan satu APK per ABI
(`app-<abi>-release.apk`) tanpa APK universal, jadi perangkat warung hanya memasang
library native untuk ABI-nya sendiri. Build debug tetap satu APK universal
(`app-universal-debug.apk`) untuk instalasi cepat saat pengembangan. APK rilis harus
di-sign sebelum dipasang.

Setiap split ABI harus dibangun dari commit yang sama dengan binding Kotlin
(`core_ffi.kt`) di APK itu. Bila APK diperbarui saat aplikasi masih berjalan, proses
lama bisa tetap memegang `libcore_ffi.so` versi sebelumnya dan laporan menolak dibuka
dengan pesan "Restart aplikasi". Tutup paksa aplikasi setelah update; bila pesan tetap
muncul, instal ulang paket yang konsisten (uninstall menghapus data lokal, jadi ekspor
cadangan dulu).

Perangkat minimum mengikuti [`device-compatibility.md`](device-compatibility.md):
Android 10, RAM 3 GB, storage 1 GB, dan warm-up model lulus. Untuk operasional,
disarankan tablet 4 GB+ dengan charger permanen dan ventilasi.

## 5. R8/ProGuard dan JNI

- UniFFI/JNA membutuhkan keep rule untuk kelas binding dan nama method native.
- Jangan mengandalkan `-keep class *`; tambahkan rule spesifik dan jalankan
  `assembleRelease` di CI.
- Verifikasi `System.loadLibrary("core_ffi")` pada build release, bukan hanya debug.
- Simpan mapping file dan native symbol agar crash report bisa dibaca.
- Uji release build di perangkat fisik sebelum distribusi.

## 6. Model ONNX

Model yang dipakai adalah YOLOv11n pra-latih (COCO, kelas `person`). Model bukan
hasil pelatihan ulang kecuali ada keputusan produk baru.

Persyaratan distribusi:

- checksum SHA-256 dicatat di manifest rilis;
- lisensi model dan ONNX Runtime disertakan;
- ukuran model dan kebutuhan RAM dicatat;
- model diverifikasi saat start (checksum) dan gagal ke `ERR_MODEL_CHECKSUM` bila beda;
- update model memicu warm-up ulang dan test akurasi;
- rollback model tersedia tanpa perlu downgrade APK.

FP16/INT8 hanya boleh dikirim setelah prosedur di [`performance.md`](performance.md)
§6.2 lulus. Model sintetis untuk test runtime tidak boleh masuk APK produksi.

## 7. Perangkat operasional

- Dokumentasikan langkah battery optimization/autostart untuk merek tablet yang dipakai.
  Jangan mengandalkan satu merek sebagai representasi semua OEM.
- Gunakan charger permanen dan kabel yang aman; pantau suhu baterai.
- Kiosk/dedicated device adalah pilihan, bukan default; pastikan cara keluar darurat
  tersedia untuk pemilik.
- Setelah reboot atau pemadaman listrik, service hanya menyala otomatis bila opsi itu
  dipilih. Jika tidak, aplikasi harus meminta PIN dan menampilkan status jujur.
- Uji minimal: reboot, doze, layar mati 8 jam, Wi-Fi putus, kamera restart, dan storage
  hampir penuh.

## 8. Checklist rilis

- [ ] `versionCode` naik dan changelog ditulis.
- [ ] Unit test, lint, dan build release hijau.
- [ ] APK release diuji di perangkat fisik `arm64-v8a`.
- [ ] `libcore_ffi.so` untuk semua ABI yang dikirim termuat.
- [ ] Model + checksum + lisensi tersedia.
- [ ] Symbol native dan mapping file diunggah.
- [ ] Backup key dan prosedur rollback diuji.
- [ ] Tidak ada kredensial, token, atau URL RTSP di artefak/log.
- [ ] Diagnostik perangkat dan warning/unsupported tampil benar.

## 9. Workflow release APK (GitHub Actions)

File: `.github/workflows/release-apk.yml`. Dijalankan **manual** dari
Actions -> `Release APK` -> `Run workflow` (tidak otomatis saat push).

Input:

- `version_name` - opsional, menimpa `versionName` (lewat `-PversionName`);
  kosong berarti patch naik otomatis dari `android/version.properties`.
- `publish_release` - default `true`, membuat GitHub Release dengan APK sebagai
  asset sehingga bisa diunduh langsung dari halaman Releases.

Langkah workflow:

1. Checkout, JDK 17, Gradle cache, Rust 1.96 + target tiga ABI, cache Rust.
2. `cargo install cargo-ndk 4.1.2`, SDK Android + NDK `28.2.13676358` + CMake.
3. `tools/android-build/build-rust.ps1` (PowerShell di runner) - mengisi
   `jniLibs/` dan binding UniFFI.
4. Menulis `android/release.jks` dan `android/keystore.properties` dari secret,
   lalu `:app:assembleRelease` (split ABI).
5. Menyimpan kenaikan `android/version.properties` kembali ke branch sebagai
   commit `[Chore]` sebelum Release dibuat, supaya build berikutnya selalu
   memakai `versionCode` yang lebih tinggi.
6. Mengunggah APK sebagai artifact dan (bila dipilih) GitHub Release.
7. Menghapus material signing dari runner.

Secret yang harus dibuat di repo (Settings -> Secrets and variables ->
Actions):

| Secret | Isi |
| --- | --- |
| `RELEASE_KEYSTORE_BASE64` | file `.jks` di-encode base64 |
| `RELEASE_KEYSTORE_PASSWORD` | password keystore |
| `RELEASE_KEY_ALIAS` | alias key |
| `RELEASE_KEY_PASSWORD` | password key |

Variabel (Settings -> Secrets and variables -> Actions -> Variables):

| Variable | Isi |
| --- | --- |
| `GOOGLE_OAUTH_CLIENT_ID` | client ID OAuth Android untuk Google Drive; boleh juga disimpan sebagai secret dengan nama sama |
| `GOOGLE_OAUTH_REDIRECT_SCHEME` | opsional, default `id.warung.monitor` |

Cara membuat base64 di PowerShell:

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes("android\release.jks"))
```

Bila `RELEASE_KEYSTORE_BASE64` kosong, workflow tetap jalan tapi APK ditandatangani
debug key (muncul warning) dan **tidak boleh dibagikan**. `versionCode` dan
`versionName` naik otomatis saat `:app:assembleRelease`; bila perlu workflow
menerima `-PversionCode` dan `-PversionName` untuk menimpa nilai otomatis.
Kenaikan versi itu di-commit otomatis ke branch oleh langkah `Persist version
bump`. Bila `GOOGLE_OAUTH_CLIENT_ID` kosong, workflow mencetak warning dan APK
tetap bisa dipakai offline, tetapi menu login/backup Google Drive menampilkan
status "belum dikonfigurasi".
