# Log Migrasi iOS shop-yoo (Invois)

Dokumen ini mencatat bukti pelaksanaan tahap migrasi iOS. Rencana induk ada di
[`ios-migration-plan.md`](ios-migration-plan.md).

## Tahap 0 — Validasi toolchain dan spike (selesai 2026-12-26)

Status: **selesai untuk simulator**. Akun Apple Developer/team ID, signing
perangkat, dan AppIcon 1024 masih menjadi pekerjaan tahap berikutnya.

### Lingkungan verifikasi

| Komponen | Nilai |
| --- | --- |
| Mesin | macOS Apple Silicon |
| Xcode / Swift | Xcode 27.0, Swift compiler 6.4, bahasa Swift 6.0 |
| Simulator | iPhone 17 Pro, iOS 26.5, `arm64` simulator |
| JDK | OpenJDK 17 di `/opt/homebrew/opt/openjdk@17` |
| Gradle / Kotlin / AGP / KSP | 8.14.3 / 2.3.21 / 8.13.2 / 2.3.14 |
| Rust / UniFFI | 1.96.0 / 0.32.2 |
| Target Rust iOS | `aarch64-apple-ios`, `aarch64-apple-ios-sim` (terpasang) |
| XcodeGen | 2.49.1 |
| Deployment target iOS | 16.0 |
| Bundle id / nama tampilan | `id.warung.monitor` / `Invois` |

### Versi yang dipilih dan alasan

| Komponen | Versi | Catatan |
| --- | --- | --- |
| Compose Multiplatform | 1.12.2 | 1.13.0 ditolak karena klib iOS dibuat dengan Kotlin 2.4.20 (ABI 2.4.0), sedangkan repo memakai Kotlin 2.3.21 (ABI maksimum 2.3.0) |
| Compose Material3 | 1.9.0 | Dipin eksplisit karena plugin CMP 1.12.2 me-resolve versi ini |
| Material Icons Extended | 1.7.3 | Berfungsi di iOS; menambah sekitar 103 MB pada framework debug dan memperlambat link pertama, jadi kandidat untuk dipangkas di produksi |
| Navigation Event Compose | 1.1.0 | Pengganti `BackHandler` yang sudah deprecated |
| Lifecycle KMP | 2.11.0 | ABI klib 2.3.0, cocok dengan Kotlin 2.3.21 |
| Navigation KMP | 2.10.0-beta01 | 2.10.0 stable dan rc01 membutuhkan Kotlin 2.4.20 (ABI 2.4.0); pin ini harus ditinjau ulang setelah Kotlin dinaikkan |
| Room KMP | 2.8.5 | Sama dengan Room Android yang sudah dipakai |
| SQLite Bundled | 2.6.2 | Driver Room KMP di iOS |

Pin berada di `android/gradle/libs.versions.toml`. Versi Android dan iOS saat
log ini ditulis sudah sama: **`versionName 0.2.17` / `versionCode 23`**.

### Implementasi spike

- `android/shared` — modul KMP baru dengan target `androidTarget()`,
  `iosArm64()`, dan `iosSimulatorArm64()`. Framework iOS bernama
  `ShopYooShared` (statis).
- `android/shared/src/commonMain/.../Phase0SpikeScreen.kt` — layar Compose CMP
  yang memakai `rememberSaveable`, `OutlinedTextField`, ikon Material,
  `DatePicker`/`DatePickerDialog`, `ImageBitmap.decodeToImageBitmap` (dipanggil
  aman lewat `runCatching`; decode logo nyata diuji di Tahap 3),
  `rememberNavigationEventState`, dan `NavigationBackHandler`.
- `android/shared/src/commonMain/.../ProbeDatabase.kt` — database Room KMP
  sederhana dengan siklus buka, tulis, tutup, buka ulang, lalu baca.
- `android/shared/src/iosMain/.../DatabasePath.ios.kt` — path database di
  Application Support (`shop-yoo/phase0-probe.db`) dan builder Room dengan
  `BundledSQLiteDriver`.
- `android/shared/src/androidMain/.../DatabasePath.android.kt` — actual Android
  untuk path; builder Room sengaja melempar error sampai `Context` disuntikkan
  lewat DI pada Tahap 2.
- `rust-core/report-ffi` — crate UniFFI ramping yang hanya menarik
  `report-engine`, bukan `ai-engine`/`stream-engine`/`spatial-engine`.
  `report_ffi_probe(zone_id)` dipanggil dari Swift.
- `rust-core/report-engine/Cargo.toml` — feature `bundled-sqlite` dijadikan
  opsional dengan default tetap aktif. Android (`core-ffi`) tetap memakai SQLite
  bundled; iOS (`report-ffi`) memakai `default-features = false` dan menautkan
  `-lsqlite3` sistem.
- `iosApp` — project XcodeGen (`project.yml`), shell SwiftUI, `Info.plist`, dan
  binding Swift UniFFI hasil generate. Build phase memanggil
  `tools/ios-build/build-report-ffi.sh` lalu
  `:shared:embedAndSignAppleFrameworkForXcode`.

### Temuan teknis dan perbaikan

1. **Builder Room berbeda per platform.** `Room.databaseBuilder` di Android
   memerlukan `Context`, sedangkan iOS memakai nama path + driver. Solusinya
   `expect fun openProbeDatabase(path)` / actual per target; Android akan
   memakai `Context` dari composition root di Tahap 2.
2. **`BackHandler` sudah deprecated di CMP 1.12.2.** Penggantinya
   `NavigationBackHandler` + `rememberNavigationEventState` dari
   `navigationevent-compose` 1.1.0.
3. **Compose iOS membutuhkan `CADisableMinimumFrameDurationOnPhone = true`**
   di `Info.plist`. Tanpa key ini runtime Compose gagal saat aplikasi dibuka.
4. **Duplikasi simbol SQLite.** Jika `report-engine` membawa SQLite bundled
   bersamaan dengan `BundledSQLiteDriver` Room, linker mendapat simbol ganda.
   `report-ffi` mematikan fitur bundled dan menautkan `-lsqlite3` sistem; ini
   aman karena `report-engine` tidak menulis DB dan hanya membuka read-only.
5. **Linker warning libicu.** Objek `libicu.icudtl_dat.o` dari Skiko/CMP dibuat
   untuk simulator iOS 18.5, sementara deployment target project 16.0. Build
   tetap sukses dan aplikasi berjalan; deployment target atau versi CMP perlu
   ditinjau sebelum rilis perangkat.
6. **Ukuran ikon Material.** `material-icons-extended` menambah sekitar 103 MB
   pada framework debug. Untuk produksi, ikon yang benar-benar dipakai perlu
   dipilih agar ukuran aplikasi tidak membengkak.
7. **DatePicker mengizinkan tanggal masa depan.** API `DatePicker` dan
   `DatePickerDialog` terkompilasi di `commonMain`; spike tidak memasang
   `selectableDates` yang membatasi masa depan, sesuai kebutuhan order
   pre-order. Interaksi dialog dan perilaku tanggal masa depan harus dikunci
   dengan test UI saat layar order dipindah ke `commonMain` (Tahap 3).
8. **AppIcon belum dibuat.** Phase 0 hanya memvalidasi runtime; ikon 1024×1024
   opaque tanpa alpha tetap dikerjakan di Tahap 4.

### Bukti verifikasi

Perintah dan hasil utama (dijalankan 2026-12-26):

```bash
# Modul KMP Android
cd android
JAVA_HOME=/opt/homebrew/opt/openjdk@17 PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH \\
  ./gradlew :shared:compileDebugKotlinAndroid --console=plain
# => BUILD SUCCESSFUL (hanya warning expect/actual masih Beta)

# Rust iOS
cd rust-core
cargo fmt --all -- --check
cargo test -p report-engine -p report-ffi
cargo clippy -p report-ffi --all-targets -- -D warnings
cargo clippy -p report-engine --all-targets -- -D warnings
# => semua lulus, 0 error

# Xcode simulator
cd iosApp
xcodegen generate
xcodebuild -project ShopYoo.xcodeproj -scheme ShopYoo -configuration Debug \\
  -sdk iphonesimulator -destination 'platform=iOS Simulator,id=72338FCA-E997-442C-A4EA-F41A4E907FB8' \\
  -derivedDataPath build/DerivedData build -quiet
# => BUILD SUCCEEDED (warning libicu non-fatal)
```

Log runtime aplikasi di simulator:

```text
SHOPYOO_PHASE0_RUST Rust report-engine OK: Asia/Makassar
SHOPYOO_PHASE0_DB Room KMP OK: room-kmp-ok
```

Inspeksi database simulator (Application Support/shop-yoo/phase0-probe.db):

```text
PRAGMA user_version = 1
CREATE TABLE probe (id INTEGER NOT NULL, note TEXT NOT NULL, PRIMARY KEY(id))
1|room-kmp-ok
tabel: probe, room_master_table
```

`Info.plist` hasil build terverifikasi berisi:

```text
CFBundleDisplayName = Invois
CFBundleIdentifier = id.warung.monitor
CFBundleShortVersionString = 0.2.17
CFBundleVersion = 23
```

Gate Android:

```bash
./gradlew :core:model:test :core:network:test :core:ui:test \\
  :core:database:testDebugUnitTest :core:sync:test \\
  :feature:cameras:testDebugUnitTest :feature:tables:testDebugUnitTest \\
  :feature:auth:testDebugUnitTest :feature:home:testDebugUnitTest \\
  :feature:onboarding:testDebugUnitTest :feature:order:testDebugUnitTest \\
  :feature:settings:testDebugUnitTest :app:testDebugUnitTest
./gradlew :app:lintDebug
./gradlew :app:assembleDebug
```

Hasil: seluruh test hijau (**1323 test unik; 1334 hasil XML dengan varian
release `core:ui`; 0 gagal**), lint **0 error / 48 warning**, APK debug
universal **99 042 031 byte**. Build `:app:assembleDebug` menaikkan versi
Android dari `22 / 0.2.16` menjadi `23 / 0.2.17`; project iOS lalu disamakan ke
`23 / 0.2.17` pada commit yang sama.

### Risiko dan tindak lanjut

- Sinkronisasi versi iOS masih manual; otomatisasi dari
  `android/version.properties` tetap Tahap 8.
- Deployment target 16.0 menimbulkan warning libicu; uji di perangkat iOS nyata
  sebelum TestFlight, atau naikkan deployment target bila diperlukan.
- Navigation KMP masih `2.10.0-beta01`; tinjau ulang saat Kotlin naik ke
  2.4.x.
- `material-icons-extended` besar; pangkas ikon sebelum rilis.
- Akun Apple Developer/team ID, AppIcon, `PrivacyInfo.xcprivacy`, dan workflow
  CI macOS belum dikerjakan.
- Tahap berikutnya adalah Tahap 1: konversi `core:database`, `core:ui`, dan
  `feature:order` menjadi KMP di tempat, mulai dari domain murni dan test
  `commonTest`.
