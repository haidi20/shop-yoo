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
| Compose Multiplatform | 1.11.1 | Sempat dipin 1.12.2 pada Tahap 0, lalu diturunkan di Tahap 1 karena CMP 1.12.2 menarik AndroidX Compose 1.12.1 yang menuntut compileSdk 37/AGP 9.1. CMP 1.11.1 memakai AndroidX Compose 1.11.2 (minCompileSdk 35, AGP 8.6). CMP 1.13.0 tetap ditolak karena klib iOS dibuat dengan Kotlin 2.4.20 (ABI 2.4.0), sedangkan repo memakai Kotlin 2.3.21 (ABI maksimum 2.3.0) |
| Compose Material3 | 1.9.0 | Dipin eksplisit dan tetap kompatibel dengan CMP 1.11.1 |
| Material Icons Extended | 1.7.3 | Berfungsi di iOS; menambah sekitar 103 MB pada framework debug dan memperlambat link pertama, jadi kandidat untuk dipangkas di produksi |
| Navigation Event Compose | 1.1.0 | Pengganti `BackHandler` yang sudah deprecated |
| Lifecycle KMP | 2.11.0 | ABI klib 2.3.0, cocok dengan Kotlin 2.3.21 |
| Navigation KMP | 2.10.0-beta01 | 2.10.0 stable dan rc01 membutuhkan Kotlin 2.4.20 (ABI 2.4.0); pin ini harus ditinjau ulang setelah Kotlin dinaikkan |
| Room KMP | 2.8.5 | Sama dengan Room Android yang sudah dipakai |
| SQLite Bundled | 2.6.2 | Driver Room KMP di iOS |

Pin berada di `android/gradle/libs.versions.toml`. Pada build spike Tahap 0,
versi Android dan iOS sama: **`versionName 0.2.17` / `versionCode 23`**. Setelah
hard test dan perbaikan test 2026-12-26, keduanya sama di **`versionName
0.2.19` / `versionCode 25`** (lihat bagian Hard test dan Perbaikan test di
bawah).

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

## Hard test Android + iOS (2026-12-26)

Tugas ini menjalankan hard test nyata di emulator Android dan simulator iOS,
bukan hanya unit test host. Pencarian skill memakai `find-skills`; tidak ada
skill pihak ketiga yang dipasang.

### Pencarian skill dengan `find-skills`

Skill `find-skills` dimuat dari `~/.agents/skills/find-skills/SKILL.md`, lalu
pencarian dijalankan dengan `npx --yes skills find` untuk kueri `android ios
testing`, `kotlin multiplatform testing`, `android instrumentation test`, `ios
xctest`, `mobile e2e testing`, dan `stress testing`.

Kandidat yang muncul:

| Kandidat | Instalasi | Alasan tidak dipakai |
| --- | --- | --- |
| `skydoves/android-testing-skills@running-instrumented-tests-via-adb` | ±155 | Hanya Android/adb, bukan KMP+iOS |
| `dpearson2699/swift-ios-skills@swift-testing` | ±5K | Umum Swift, bukan hard test KMP lintas platform |
| `limrun-inc/skills@limrun-xcode` | ±49K | Bergantung layanan cloud iOS |
| Kandidat KMP lain | <100 | Kualitas/pemeliharaan belum meyakinkan |

Karena `find-skills` melarang instalasi tanpa konfirmasi eksplisit pengguna dan
tidak ada kandidat yang mencakup hard test KMP + Android + iOS sekaligus,
harness repo langsung yang dipakai. Ini sesuai aturan repo: test tetap ditambah
di dekat kode yang diuji.

### Lingkungan dan versi

| Komponen | Nilai |
| --- | --- |
| Android | Emulator `sdk_gphone64_arm64`, API 34, RAM ±6 GB, `/data` bebas ±4,5 GB |
| Android terpasang | `versionCode 24`, `versionName 0.2.18-dev`; update dengan `adb install -r` tanpa uninstall |
| iOS | Simulator iPhone 17 Pro, iOS 26.5, `arm64` |
| iOS terpasang | `CFBundleShortVersionString 0.2.18`, `CFBundleVersion 24` |
| Versi build | Naik dari `23 / 0.2.17` menjadi `24 / 0.2.18` |

Build Android dijalankan sekali (`:app:assembleDebug
:app:assembleDebugAndroidTest`) dan menaikkan versi sesuai aturan repo.
Aplikasi terpasang di emulator ter-update di tempat: `firstInstallTime` tetap
`2026-12-23 11:05:05`, tidak ada uninstall.

Tabel di atas adalah run hard test pertama. Setelah perbaikan dua test yang
gagal, build ulang menaikkan versi ke `25 / 0.2.19` (lihat bagian Perbaikan
test Android di bawah).

### Android instrumentation

| Test | Hasil | Bukti |
| --- | --- | --- |
| `ReportScaleDeviceTest` (`scaleOrders=100000`) | **Lulus** | 1 test, 6,687 dtk; `scanned=100000`, `orders=100000`, `revenue=1300000000`, puncak <500 MB |
| `ReceiptWallDeviceTest` | **Lulus** | 4/4 test |
| `EngineAbiTest` | **Lulus** | 3/3 test |

Logcat `ReportScaleDevice` dari emulator ARM64:

```text
orders=100000 items_per_order=3 file_mb=23.5
cold: rss_before_mb=267.6 rss_after_mb=269.9 hwm_mb=310.6 delta_mb=2.3 wall_ms=257 cpu_ms=250 scanned=100000 orders=100000 revenue=1300000000
warm: rss_before_mb=269.9 rss_after_mb=270.1 hwm_mb=310.6 delta_mb=0.2 wall_ms=246 cpu_ms=240
device-cpu: cold=2500 ns/order, warm=2400 ns/order
```

Dua test gagal pada run hard test pertama. Keduanya sudah diperbaiki pada
2026-12-26 (lihat bagian Perbaikan test Android di bawah); catatan error
awalnya:

1. `EngineListenerPanicTest` — `AssertionError: the next listener must still
   receive events`. Rust `set_tables` saat engine berhenti tidak lagi
   mem-publish event `Stream`, sedangkan test masih mengharapkan event lama.
2. `DecoderJniTest` — `RuntimeException: decodeNative: Rust decode failed (code
   -3)`. Test mengirim NAL kosong dan mengharapkan mock frame, tetapi decoder
   OpenH264 mengembalikan `CCTV_DECODE_ERR_DECODE` sebelum fallback mock.

Tiga test perangkat **skipped**, bukan lulus: `DevVideoPipelineTest`,
`DeviceInferenceBenchmarkTest`, dan `DeviceSoakTest` berhenti di `Assume` karena
model ONNX/ONNX runtime/video clip belum didorong ke perangkat
(`assumption failed: push the model first (tools/device-soak.ps1)`).

### iOS simulator

1. Room KMP hard test lewat Gradle:

```bash
cd android
JAVA_HOME=/opt/homebrew/opt/openjdk@17 PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH \
  ./gradlew :shared:iosSimulatorArm64Test --console=plain
# => BUILD SUCCESSFUL
```

`ProbeDatabaseHardTest`: 50.000 baris × 3 siklus, buka ulang database, cek
baris awal/akhir. XML test: `tests=1, failures=0, errors=0, time=1.365s`.
Stdout: `SHOPYOO_HARD_IOS room rows=50000 cycles=3 elapsed_ms=1372`.

2. XCTest Swift + UniFFI lewat Xcode:

```bash
cd iosApp
xcodegen generate
xcodebuild test -project ShopYoo.xcodeproj -scheme ShopYoo \
  -configuration Debug -sdk iphonesimulator \
  -destination 'platform=iOS Simulator,id=72338FCA-E997-442C-A4EA-F41A4E907FB8' \
  -derivedDataPath build/DerivedData
# => TEST SUCCEEDED
```

Target baru `ShopYooTests` menjalankan `ReportFfiHardTests`:

- `testReportFfiProbeSurvivesABurstOfFiftyThousandCalls` lulus (0,103 dtk),
  stdout `SHOPYOO_HARD_IOS rust_ffi iterations=50000 elapsed_ms=101`.
- `testReportFfiProbeRejectsAnUnknownZone` lulus (0,005 dtk).

Info.plist hasil build terverifikasi: `CFBundleIdentifier = id.warung.monitor`,
`CFBundleShortVersionString = 0.2.18`, `CFBundleVersion = 24`.

### Rust host hard test

Dijalankan dari `rust-core/` pada macOS Apple Silicon:

| Harness | Hasil | Angka utama |
| --- | --- | --- |
| `cargo test --release -p report-engine --test hard -- --ignored --test-threads=1` | **Lulus** | 5 passed, 0 failed, 62,31 dtk |
| `REPORT_SCALE_ORDERS=1000000 ... real_database` | **Lulus** | `orders=1000000`, `file_mb=254.7`, `wall_s=2.29`, `peak_mb=0.36`, `orders_per_s=437467` |
| `REPORT_SCALE_BILLION=10000000 ... one_billion` | **Lulus** | `orders=10000000`, `pages=20000`, `wall_s=8.08`, `peak_mb=0.30`, live 0,10 MB; proyeksi 1e9 = 13,5 menit wall |

Catatan akurasi: di macOS, `cpu_s`/`cpu_per_order_ns`/`cores_used` terbaca
0,00 karena keterbatasan pengukuran `getrusage` di harness. Angka wall time dan
heap tetap valid; klaim CPU dari run macOS ini tidak dipakai.

### Batasan yang belum diverifikasi

- Belum ada layar order/laporan penuh di iOS; hard test iOS baru mencakup Room
  KMP dan FFI `report-engine`.
- HP 4 GB fisik dan ABI 32-bit (`armeabi-v7a`) belum diuji; yang dipakai adalah
  emulator ARM64 API 34 dengan RAM ±6 GB.
- Tiga test video/ONNX di Android masih skipped sampai model dan video clip
  tersedia di perangkat.
- Dua kegagalan awal (`EngineListenerPanicTest`, `DecoderJniTest`) sudah
  diperbaiki; lihat bagian Perbaikan test Android di bawah.

## Perbaikan test Android yang gagal (2026-12-26)

Pencarian skill diulang dengan `find-skills` untuk `rust android jni testing`
dan `android instrumentation test kotlin`. Tidak ada kandidat dengan instalasi
1K+ yang mencakup Rust/JNI + Android instrumentation; kandidat terdekat
(`po4yka/rust-skills@rust-jni` 32, `aeondave/malskill@android-jni-ndk` 27,
`skydoves/android-testing-skills@running-instrumented-tests-via-adb` 155)
tidak dipasang karena `find-skills` melarang instalasi tanpa konfirmasi dan
kualitasnya belum memenuhi ambang. Perbaikan dikerjakan langsung di repo.

### `EngineListenerPanicTest`

Akar masalah: test mengandalkan event `Stream` dari `Engine.set_tables` saat
engine berhenti, sedangkan Rust setelah perbaikan G-11 tidak mem-publish event
apa pun saat `running == false`. Perbaikannya di Rust:

- `rust-core/core-ffi/src/api.rs` — `set_tables` saat engine berhenti sekarang
  mempublikasikan `EngineEvent::Stream { status: Idle }` (status yang memang
  tersimpan di `health()`), tetap diserialisasi lewat lock `emit` dan dicek
  ulang agar tidak mengirim `idle` basi setelah `start` bersamaan.
- Test Rust baru: `saving_a_map_on_a_stopped_engine_announces_idle`.
- `EngineListenerPanicTest` sekarang juga memastikan listener kedua menerima
  event `IDLE` setelah listener pertama melempar exception.

### `DecoderJniTest`

Akar masalah: test masih mengirim NAL kosong dan menunggu frame mock 128x96,
padahal `decoder_bridge.rs` sudah memakai OpenH264 dan input kosong memang
harus mengembalikan `CCTV_DECODE_ERR_DECODE (-3)`.

- `DecoderJniTest` kini memakai fixture H.264 32x32 valid (118 byte, SPS + PPS
  + IDR dari encoder OpenH264 yang sama dengan test `stream-engine`) yang
  berisi setengah merah dan setengah biru; test memverifikasi ukuran 32x32,
  format RGBA8, alpha 255, dan warna kiri/kanan.
- Test kedua memastikan input kosong melempar error `Rust decode failed (code
  -3)` dan tidak dianggap frame.
- Komentar `DecoderJni.kt` diperbarui: jalur aktif adalah OpenH264, bukan mock.

### Verifikasi ulang

- Android build: `:app:assembleDebug :app:assembleDebugAndroidTest` sukses,
  versi naik `24 / 0.2.18` → `25 / 0.2.19`. APK dipasang dengan `adb install -r`
  tanpa uninstall (`firstInstallTime` tetap `2026-12-23 11:05:05`).
- Instrumentation penuh: `OK (14 tests)`, 0 failed, 0 error. Tiga test yang
  membutuhkan model/video tetap assumption-skipped (`DevVideoPipelineTest`,
  `DeviceInferenceBenchmarkTest`, `DeviceSoakTest`), bukan gagal.
- `ReportScaleDeviceTest` run baru: `cold wall_ms=712`, `warm wall_ms=540`,
  `hwm_mb=343.1`, delta RSS hangat `0.3 MB`, `4800/5100 ns/order`.
- Unit test Kotlin seluruh modul: `BUILD SUCCESSFUL`, 1312 test, 0 gagal.
- `:app:lintDebug`: 0 error, 48 warning (baseline sama).
- Rust: `cargo fmt --all -- --check`, `cargo clippy --workspace --all-targets
  -- -D warnings`, `cargo test --workspace` semuanya exit 0; `core-ffi` lib
  129 test lulus.
- iOS: `iosApp/project.yml` disamakan ke `0.2.19 / 25`; `xcodegen generate`;
  `:shared:iosSimulatorArm64Test` sukses; `xcodebuild test` `TEST SUCCEEDED`
  (50.000 panggilan FFI lulus, 100 ms); Info.plist hasil build berisi
  `0.2.19 / 25`.

## Tahap 1 — Fondasi KMP dan domain bersama (selesai 2026-12-27)

Status: **selesai untuk fondasi KMP dan domain bersama**. UI order penuh belum
dijalankan di iOS; layar tersebut tetap menjadi pekerjaan Tahap 2-4.

### Versi dan dependensi

- Compose Multiplatform diturunkan dari `1.12.2` ke **`1.11.1`**. CMP 1.12.2
  menarik AndroidX Compose 1.12.1 yang menuntut `compileSdk 37`/AGP 9.1,
  sedangkan repo tetap memakai `compileSdk 36`/AGP 8.13.2. CMP 1.11.1 memakai
  AndroidX Compose 1.11.2 (`minCompileSdk 35`, AGP 8.6) dan memenuhi syarat
  Navigation `2.10.0-beta01`.
- Pin eksplisit `androidx-compose-ui-tooling`, `ui-test-junit4`, dan
  `ui-test-manifest` disamakan ke **`1.11.2`** agar metadata Android tidak
  menarik Compose 1.12.x.
- `kotlinx-datetime` **`0.7.1`** ditambahkan untuk kode tanggal lintas platform.
- Build `connectedDebugAndroidTest` untuk E2E menaikkan otomatis versi Android
  dari `27 / 0.2.21` menjadi **`28 / 0.2.22`** sesuai aturan build di
  `AGENTS.md`; project iOS disamakan ke **`28 / 0.2.22`** (`project.yml` dan
  `ShopYoo.xcodeproj/project.pbxproj`).

### Modul KMP

- **`core:ui`** — target `androidTarget()`, `iosArm64()`,
  `iosSimulatorArm64()`; `TimeFormat` dan `Theme` pindah ke `commonMain`.
  `platformColorScheme` menjadi `expect/actual`: dynamic color Android 12+ di
  `androidMain`, palet tetap di `iosMain`. `TimeFormatTest` dan
  `ThemeChoiceTest` pindah ke `commonTest`.
- **`core:database`** — target Android + iOS; entity, DAO, migrasi, dan Room
  tetap di `androidMain` sampai Tahap 2. Dependensi `core:database ->
  core:model` dihapus; `OrderTotals` dan `OrderChartPoint` pindah ke
  `commonMain`, test lama ke `androidUnitTest`, dan `OrderTotalsTest` (2 test)
  ditambahkan di `commonTest` supaya test iOS benar-benar berjalan.
- **`feature:order`** — target Android + iOS; domain murni, helper input uang,
  layout struk, dan test murni pindah ke `commonMain`/`commonTest`.
  `TimeZoneSetting`, `OrderDate`, `HistoryFilter`, `HomeStats`, dan
  `OrderState` memakai tipe `kotlinx.datetime`; `IndonesianDateTime` menjadi
  satu sumber format/parse bulan Indonesia dan helper date picker.
- `OrderShare.formatNumberOnly` memakai formatter common; `UserMessage`
  memakai `expect/actual` untuk `Throwable.isLinkageFailure()`;
  `ReportTransferRepository.openImport` menerima `cachePath: String` alih-alih
  `java.io.File`; layout struk murni dipisahkan ke `ReceiptLayout`.
- Entry `OrderRoute` common membungkus `MonitorTheme` dan menyediakan layar
  fondasi lintas platform; `MainActivity` Android tetap memakai layar order
  Android melalui `AndroidOrderRoute` (file Android di-rename agar tidak
  bentrok dengan entry common). File UI Android yang terdampak ikut migrasi ke
  `kotlinx.datetime`.

### Verifikasi tiga pilar

Verifikasi mengikuti skill `testing-universal-agent-verification` untuk
migrasi tanggal `java.time`/`Locale` ke `kotlinx-datetime`. Ekosistem yang
dipakai adalah Kotlin Multiplatform (JUnit Android + `iosSimulatorArm64Test`),
Room/SQLite di Android, dan Swift/XCTest untuk shell iOS. Tidak ada framework
property-based baru yang ditambahkan: `jqwik` tidak tersedia di source set
bersama dan test harus ikut berjalan di iOS, sehingga loop deterministik dengan
seed tetap dipakai sebagai property test tanpa shrinking.

1. **E2E — alur simpan order.** `OrderSavePipelineDeviceTest` membuat file Room
   WAL baru, menyimpan order bertanggal masa depan `2027-01-05 14:30`, menutup
   dan membuka ulang database, membaca order serta jendela riwayat, mengedit
   tanpa mengganti tanggal, lalu memilih ulang `2027-02-10 14:30`. Assertion
   memeriksa `created_at`, `updated_at`, label tanggal, jumlah baris, dan tidak
   adanya duplikat. Perintah:

   ```bash
   cd android
   JAVA_HOME=/opt/homebrew/opt/openjdk@17 PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH \
     ./gradlew :app:connectedDebugAndroidTest \
       -Pandroid.testInstrumentationRunnerArguments.class=id.warung.monitor.order.OrderSavePipelineDeviceTest \
       --console=plain
   # => BUILD SUCCESSFUL
   ```

   Hasil: emulator `KartaTablet_API34(AVD) - 14` (API 34, `arm64-v8a`),
   **1 test lulus, 0 gagal/skip**, XML 0,949 dtk. Build ini menaikkan versi
   Android ke `28 / 0.2.22`.

   Celah UI ke Room ditutup oleh `OrderSaveUiRoomE2ETest` di Robolectric:
   `OrdersScreen` nyata -> picker masa depan -> tombol simpan+bahagi ->
   `RoomOrderRepository` -> Room in-memory -> reload. Hasil: **1 test lulus,
   0 gagal/skip**, XML 0,214 dtk. `adb devices` kosong pada audit terakhir,
   jadi run perangkat tidak diulang; bukti perangkat sebelumnya tetap berlaku.

2. **Property-based — invariant kalender dan tanggal.** `OrderCalendarPropertyTest`
   di `commonTest` menjalankan tiga invariant utama masing-masing 1.000 kasus
   dengan seed tetap `0x47E20261` yang dibuat ulang per-test (round-trip date
   picker dan nama hari, kontrak UTC-midnight Material DatePicker, konsistensi
   label/`instantOnDay` untuk semua zona warung, dan prioritas
   `resolveCreatedAt`), ditambah penolakan tanggal/jam mustahil. Test ini
   berjalan di Android dan simulator iOS. Audit ulang juga memastikan seed
   tidak dibagi antar-test sehingga hasil tidak bergantung urutan eksekusi.
   Test property lama
   `HistoryFilterPropertyTest` (1.000 kasus) dan `HomeStatsPropertyTest` (500
   kasus) tetap hijau.

3. **Differential — parity terhadap implementasi lama.**
   `DateTimeMigrationDifferentialTest` (7 test) dan `TimeFormatDifferentialTest`
   (2 test) di Android membandingkan `kotlinx-datetime` dan formatter manual
   dengan baseline `java.time`/`NumberFormat`. Test parity utama memakai 1.000
   input acak untuk tanggal/waktu dan 1.000 angka acak; kasus tambahan mencakup
   label rusak, batas angka, dan DST gap/overlap di New York, London, dan Lord
   Howe. Test tambahan mengunci `datePickerMillis` terhadap UTC-midnight
   `java.time`, bukan hanya round-trip terhadap dirinya sendiri. Perbedaan yang
   ditemukan: resolver
   `SMART` lama diam-diam mengubah `29 Feb 2025 10:00` menjadi `28 Feb` dan
   `15 Des 2026 24:00` menjadi hari berikutnya; parser bersama sekarang menolak
   keduanya. Kedua kasus disimpan sebagai regression test permanen.

### Verifikasi

1. Test unit Android dan simulator iOS untuk perubahan ini:

   ```bash
   cd android
   JAVA_HOME=/opt/homebrew/opt/openjdk@17 PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH \
     ./gradlew :core:ui:testDebugUnitTest :core:ui:iosSimulatorArm64Test \
       :feature:order:testDebugUnitTest :feature:order:iosSimulatorArm64Test \
       --console=plain
   # => BUILD SUCCESSFUL
   ```

   Hasil XML, semua 0 failure/error/skip:

   | Modul | Android | iOS simulator |
   | --- | ---: | ---: |
   | `core:ui` | 13 | 11 |
   | `core:database` | 78 | 2 |
   | `feature:order` | 307 | 142 |

   `core:database` tidak dijalankan ulang pada verifikasi tambahan ini karena
   tidak ada perubahan kode database; angkanya berasal dari gate Tahap 1
   sebelumnya. `:app:compileDebugAndroidTestKotlin` juga lulus.

2. Gate aplikasi dan hard test:

   ```bash
   cd android
   JAVA_HOME=/opt/homebrew/opt/openjdk@17 PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH \
     ./gradlew :app:testDebugUnitTest :app:lintDebug \
       :shared:checkDebugAarMetadata :shared:iosSimulatorArm64Test \
       --console=plain
   # => BUILD SUCCESSFUL
   ```

   Hasil: `app:testDebugUnitTest` 358 test (0 gagal), `:app:lintDebug`
   0 error dengan 52 warning versi dependensi/deprecation, metadata AAR
   `:shared` lulus, dan `ProbeDatabaseHardTest` iOS 1 test lulus.

3. XCTest shell iOS:

   ```bash
   cd iosApp
   JAVA_HOME=/opt/homebrew/opt/openjdk@17 PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH \
     xcodebuild test -project ShopYoo.xcodeproj -scheme ShopYoo \
       -configuration Debug -sdk iphonesimulator \
       -destination 'platform=iOS Simulator,id=72338FCA-E997-442C-A4EA-F41A4E907FB8' \
       -derivedDataPath build/DerivedData
   # => TEST SUCCEEDED
   ```

   `ShopYooTests` menjalankan 2 test `ReportFfiHardTests` (0 gagal); burst
   50.000 panggilan UniFFI selesai dalam 58 ms. `Info.plist` hasil build memuat
   `CFBundleIdentifier = id.warung.monitor`,
   `CFBundleShortVersionString = 0.2.22`, dan `CFBundleVersion = 28`.

4. Pemeriksaan source: `commonMain`/`commonTest` pada ketiga modul tidak
   memuat import `java.*` atau `android.*`.

5. Compile Android `:feature:order:compileDebugUnitTestKotlinAndroid` +
   `:app:compileDebugKotlin` dan compile iOS
   `:feature:order:compileTestKotlinIosSimulatorArm64` lulus.

6. Test yang tidak dijalankan pada verifikasi tambahan: suite Rust/Cargo (tidak
   ada perubahan Rust), `:core:database` (tidak ada perubahan database),
   `connectedDebugAndroidTest` (ADB kosong; E2E UI ke Room berjalan lewat
   Robolectric), dan E2E UI iOS (UI order/Room KMP penuh belum ada di Tahap 1;
   shell iOS diverifikasi lewat XCTest).

Batasan: belum ada UI order/room/laporan penuh di iOS, Room masih Android-only
di `androidMain`, dan adapter platform iOS untuk share/kontak/logo/file belum
dibuat. Semua itu tetap dijadwalkan pada Tahap 2-4.

## Tahap 2 — Room KMP dan lapisan data (selesai 2026-12-27)

Status: **selesai untuk host dan simulator iOS**. UI Compose, implementasi
`ReportEngine` Kotlin iOS, dan fitur platform iOS tetap di Tahap 3-6.

### Implementasi

- 19 file entity, DAO, dan `MonitorDatabase` dipindah dari `androidMain` ke
  `commonMain`. `MonitorDatabase` memakai `@ConstructedBy` +
  `expect object MonitorDatabaseConstructor`; builder Android (`Context`) dan
  iOS (`BundledSQLiteDriver`) menjadi actual per platform.
- `monitorDatabasePath()` di `iosMain` mengembalikan
  `Application Support/shop-yoo/monitor.db` dan membuat direktori lebih dulu,
  sehingga Room dan Rust membaca file yang sama.
- Migrasi 1..17 memakai `sqlMigration(start, end, statements)`: Android
  meng-override `migrate(SupportSQLiteDatabase)` dan `migrate(SQLiteConnection)`,
  iOS memakai `SQLiteConnection` + `execSQL`. Urutan/versi skema tidak berubah;
  `MonitorDatabase.MIGRATIONS` tetap satu-satunya daftar.
- WAL eksplisit (`JournalMode.WRITE_AHEAD_LOGGING`) di kedua platform karena
  reader Rust membuka file yang sama dari thread lain.
- `withRoomTransaction` (KMP) memakai `useWriterConnection` +
  `Transactor.SQLiteTransactionType.IMMEDIATE`; dipakai `TransferWriter` dan
  test transaksi.
- `RoomOrderRepository` (`OrderRepository.kt`), `OrderMapper`, `OrderPager`,
  `CatalogRepository`, `PaymentMethodRepository`, `ReportRepository`,
  `ReportTransferRepository`, dan `TransferWriter` pindah ke `commonMain`;
  penggantian waktu memakai `kotlin.time.Clock.System`.
- `report-ffi` mengekspor `reportDbSummary(dbPath, startMillis, endMillis,
  zoneId)` yang memanggil `report_engine::summarize_from_db_bounds` read-only,
  memetakan seluruh `ReportError`, dan membungkus panic dengan
  `ReportFfiError::Internal`. Binding Swift digenerate ulang ke
  `iosApp/Generated/ReportFFI`.
- Audit Rust menemukan `max_schema_matches_the_room_version` masih membaca path
  lama `src/main/kotlin/.../MonitorDatabase.kt`; setelah file pindah ke
  `commonMain`, test gagal. Path diperbaiki dan test kembali hijau.

### Verifikasi tiga pilar

Verifikasi mengikuti skill `testing-universal-agent-verification`. Ekosistem
yang dipakai adalah Kotlin Multiplatform (JUnit Android + `iosSimulatorArm64Test`),
Room/SQLite di Android dan iOS, Rust `report-engine`/`report-ffi`, dan
Swift/XCTest.

1. **E2E — Room iOS -> repository -> reopen -> Rust.**

   `MonitorDatabaseIosTest` (`kotlin.test`, `iosSimulatorArm64Test`) membuat DB
   v1, membuka lewat Room KMP (migrasi 1..17), menyimpan order lewat
   `withRoomTransaction`, menutup, membuka ulang, membaca order, lalu memaksa
   rollback dan memastikan jumlah order tetap 1. Test yang sama memverifikasi
   `PRAGMA user_version = 17` dan `PRAGMA journal_mode = wal`.

   `OrderDataIosTest` menyimpan order bertanggal masa depan
   (`1_893_456_000_000` = 2030-01-01 UTC), menutup dan membuka ulang DB, lalu
   memastikan `orderInstant`, `dateText` WITA, dan qty terbaca sama.

   `ReportFfiHardTests` (XCTest) membuat file SQLite dengan DDL Room 17
   (`orders`, `order_items`, indeks) dalam mode WAL, menahan koneksi penulis
   tetap terbuka, lalu memanggil `reportDbSummary` dari Rust. Hasil: 2 order,
   revenue 45.000, `scannedOrders = 2`, journal tetap `wal`. Order bertanggal
   masa depan juga terbaca tanpa cap. Kasus error dipetakan: DB hilang ->
   `DatabaseUnavailable`, zona tidak dikenal -> `InvalidZone`.

2. **Property/invariant — rollback, migrasi, dan batas rentang.**

   - Migrasi 1..17 mempertahankan data kamera/revisi (`revision = 7`,
     `createdAt = 42`), menulis `user_version = 17`, dan tetap WAL.
   - `TransferWriter` membatalkan transaksi bertingkat dan batch gagal secara
     atomik: produk yang ditulis di dalam transaksi gagal tidak tersisa dan
     revisi tidak terduplikasi.
   - Rust `report-ffi` menjalankan 9 unit test deterministik, termasuk window
     kosong, urutan dalam/luar batas, rentang 367 hari ditolak
     (`RangeTooLong`), skema lama (`UnsupportedSchema`), dan qty negatif
     (`MalformedRow`).
   - Property parity `report-engine` (`proptest`, `property_db_parity`) tetap
     hijau untuk data acak.

3. **Differential — perilaku Android vs iOS.**

   Tidak ada perubahan query, urutan migrasi, atau bentuk skema: `core:database`
   Android tetap 78 test dan `feature:order` Android tetap 307 test, seluruhnya
   hijau. Di iOS, `commonMain` menjalankan SQL, repository, dan transaksi yang
   sama; `MonitorDatabaseIosTest` membuktikan hasil skema 17 dan WAL identik.
   Rust membaca DDL Room 17 yang sama lewat `room_schema_e2e` (host) dan lewat
   fixture XCTest (simulator). Tidak ada framework property baru yang
   ditambahkan karena `core:database`/`feature:order` harus berjalan di iOS;
   invarian memakai loop deterministik dan `proptest` yang sudah ada.

### Gate verifikasi

1. Kotlin Android + lint:

   ```bash
   cd android
   JAVA_HOME=/opt/homebrew/opt/openjdk@17 PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH \
     ./gradlew :feature:order:testDebugUnitTest :app:testDebugUnitTest \
       :app:lintDebug --console=plain
   # => BUILD SUCCESSFUL
   ```

   Hasil: `feature:order` 307 test, `app` 358 test, 0 gagal; `:app:lintDebug`
   0 error, 52 warning versi dependensi/deprecation.

2. Kotlin iOS simulator:

   ```bash
   cd android
   JAVA_HOME=/opt/homebrew/opt/openjdk@17 PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH \
     ./gradlew :core:database:iosSimulatorArm64Test \
       :feature:order:iosSimulatorArm64Test --console=plain
   # => BUILD SUCCESSFUL
   ```

   Hasil: `core:database` 4 test (2 migrasi/transaksi + 2 `OrderTotalsTest`),
   `feature:order` 144 test, 0 gagal.

3. Rust (`report-engine` + `report-ffi`):

   ```bash
   cd rust-core
   cargo fmt --all -- --check
   cargo clippy -p report-engine -p report-ffi --all-targets -- -D warnings
   cargo test -p report-engine -p report-ffi
   # => ok
   ```

   Hasil: 103 test lulus, 0 gagal, 7 di-ignore (hard test yang memang manual);
   termasuk 9 test `report-ffi` dan path test `MonitorDatabase.kt` yang sudah
   diperbaiki. `cargo fmt` dan `clippy -D warnings` bersih.

4. XCTest shell iOS:

   ```bash
   cd iosApp
   JAVA_HOME=/opt/homebrew/opt/openjdk@17 PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH \
     xcodebuild test -project ShopYoo.xcodeproj -scheme ShopYoo \
       -configuration Debug -sdk iphonesimulator \
       -destination 'platform=iOS Simulator,id=72338FCA-E997-442C-A4EA-F41A4E907FB8' \
       -derivedDataPath build/DerivedData
   # => TEST SUCCEEDED
   ```

   Hasil: 5 test `ReportFfiHardTests` lulus, 0 gagal; burst 50.000 panggilan
   UniFFI selesai dalam 98 ms.

### Batasan

- Implementasi `ReportEngine`/`TransferEngine` Kotlin iOS (pemetaan hasil
  lengkap transaksi/produk/harian dan cancel token) serta UI Compose tetap di
  Tahap 3-6; Tahap 2 baru mengekspor ringkasan read-only dari Rust dan
  membuktikan Rust bisa membaca DB Room iOS.
- Tidak ada perangkat iOS/Android fisik yang diuji pada tahap ini
  (`adb devices` kosong); verifikasi berjalan di simulator iOS dan host.
- Tidak ada build APK/AAB pada task ini, sehingga `versionCode`/`versionName`
  tidak berubah (tetap `28 / 0.2.22`).

## Tahap 2b — Transfer LAN dua arah (selesai 2026-12-31)

Tahap ini menggeser fitur "Pindahkan data" dari Android-only ke kode bersama,
supaya iOS bukan lagi penerima setengah jadi.

### Yang dipindah ke `commonMain`

| Berkas | Seam platform |
| --- | --- |
| `LanReceiveEnvelope`, `LanReceiveServer` | Ktor CIO (sudah ada di klib iOS) |
| `LanReceiveCacheFiles` | `kotlinx-io` `SystemFileSystem` |
| `LanSendController`, `LanExportCache` | `LanPeerDiscovery`, `LanExportWriter`, `lanSendHttpClient()` |
| `PathUploadContent` | body unggahan 64 KiB per potong, progres per potong |

`LocalFileContent`, `BodyProgress`, dan `java.io.File` tidak bisa dipakai di
Kotlin/Native, jadi diganti body `WriteChannelContent` yang membaca dari
`SystemFileSystem` dan melaporkan byte sendiri. Perilaku unggahan (streaming
dari disk, tidak pernah memuat seluruh berkas ke memori) tetap sama.

### Ekspor di Rust

`report-ffi::export_changes(options, out_path)` menulis JSONL v3 langsung ke
path. iOS tidak punya descriptor yang bisa diserahkan ke UniFFI, jadi file
dibuat/dipotong di Rust; database tetap `SQLITE_OPEN_READ_ONLY`. Ringkasan
(`bytes`, `lines`, `orders`, `sha256`) dikembalikan sebagai `ExportSummary`.

### Verifikasi

1. Kotlin Android:

   ```bash
   cd android
   ./gradlew :feature:order:testDebugUnitTest :app:testDebugUnitTest :app:lintDebug
   # => BUILD SUCCESSFUL
   ```

   Hasil: `feature:order` 514 test (1 skip lama), `app` 425 test, 0 gagal;
   `:app:lintDebug` 0 error (47 warning versi dependensi).

2. Kotlin iOS simulator:

   ```bash
   cd android
   ./gradlew :feature:order:iosSimulatorArm64Test
   # => BUILD SUCCESSFUL
   ```

   Termasuk `LanSendControllerIosTest`: pengirim iOS asli (CIO + file nyata)
   mem-pair, mengunggah, dan menerima pratinjau dari `LanReceiveServer` asli
   di loopback; kode salah tetap di layar kode, bukan berubah jadi gagal.

3. Rust:

   ```bash
   cd rust-core
   cargo test -p report-engine -p report-ffi
   cargo clippy -p report-ffi --all-targets -- -D warnings
   cargo fmt --all -- --check
   # => ok
   ```

4. XCTest iOS:

   ```bash
   cd iosApp
   xcodebuild test -project ShopYoo.xcodeproj -scheme ShopYoo \
     -configuration Debug -sdk iphonesimulator \
     -destination 'platform=iOS Simulator,name=iPhone 17 Pro' \
     -derivedDataPath build/DerivedData
   # => TEST SUCCEEDED, 12 test
   ```

## Tahap 2b lanjutan — Ekspor Kotlin/Native lewat ABI C (selesai 2026-12-31)

Pengirim iOS sebelumnya hanya punya seam `LanExportWriter` tanpa implementasi:
UniFFI 0.32 tidak menghasilkan binding Kotlin/Native, dan `RustBuffer` tidak
bisa didekode dengan aman dari Kotlin tanpa generator. Jalur yang dipilih
adalah ABI C polos, bukan generator baru.

### Yang ditambah

- `rust-core/report-ffi/src/shim.rs` + `include/shopyoo_export.h`:
  `shop_yoo_export(const ShopYooExportRequest*, ShopYooExportResult*) -> int`.
  String masuk sebagai `const char*`, ringkasan keluar sebagai struct
  fixed-layout; kode status `SHOPYOO_*` dipetakan dari `TransferError` supaya
  kedua platform memakai kalimat Indonesia yang sama. Panic ditangkap di batas
  (`catch_unwind`) dan dilaporkan sebagai `SHOPYOO_INTERNAL`.
- Test Rust `report-ffi/tests/shim_export.rs`: snapshot, periode dengan batas
  366 hari, database hilang, target tak bisa ditulis, dan argumen null. Semua
  memakai DDL Room asli dari skema 19 + `PRAGMA user_version = 19`.
- `IosLanExportWriter` (`feature/order/src/iosMain`): membangun struct lewat
  `memScoped`, memanggil `shop_yoo_export`, dan mengembalikan
  `TransferExportResult`. Writer ini adalah implementasi `LanExportWriter`
  yang sudah dipakai `LanExportCache` di commonMain.
- Gradle: cinterop `shopyooExport` per target iOS, task `buildReportFfi<Name>`
  yang menjalankan `cargo build -p report-ffi --target <triple>`, dan
  `linkerOpts` ke arsip Rust debug. Arsip hanya di-link ke binary test karena
  aplikasi iOS sudah menautkan `report-ffi` dari Swift; dua salinan simbol
  yang sama akan gagal di link aplikasi.
  `kotlin.mpp.enableCInteropCommonization=true` wajib agar cinterop terlihat
  dari `iosMain` yang dipakai bersama `iosArm64` dan `iosSimulatorArm64`.
- `IosLanExportWriterTest`: snapshot nyata dari Room ke JSONL lewat
  `LanExportCache` (memastikan rename `.part` -> `.jsonl`, ukuran cocok, meta
  memuat `device_id`, footer ada) dan periode 0..20000 hari yang harus gagal
  dengan pesan Indonesia serta tidak meninggalkan berkas.

### Verifikasi

```bash
cd rust-core
cargo test -p report-ffi        # 16 unit + 5 shim, 0 gagal
cargo clippy -p report-engine -p report-ffi --all-targets -- -D warnings

cd ../android
./gradlew :feature:order:iosSimulatorArm64Test   # 255 test, 0 gagal
./gradlew :feature:order:testDebugUnitTest
./gradlew :app:lintDebug                          # 0 error
```

### Sisa pekerjaan

- Layar "Pindahkan data" iOS belum di-wire ke Compose, jadi fitur ini belum
  bisa dipakai dari UI iOS.
- Transfer dua perangkat fisik (Android↔Android, Android↔iOS) belum diuji.

## Tahap 2b lanjutan — Impor Kotlin/Native lewat JSON + ABI C (selesai 2026-12-31)

Penerima iOS butuh kebalikan dari pengirim: baris yang sudah diputuskan Rust
harus sampai ke Room. `RustBuffer` UniFFI tetap tidak bisa didekode dari
Kotlin/Native, jadi jalurnya ABI C dengan **JSON** sebagai bentuk baris, bukan
satu struct C per tabel.

### Yang ditambah

- `rust-core/report-ffi/src/shim_import.rs` + `include/shopyoo_import.h`:
  sesi impor disimpan di registry `i64`, jadi `close` ganda atau handle asing
  dilaporkan sebagai `SHOPYOO_UNKNOWN_HANDLE` alih-alih crash.
  Fungsi: `shop_yoo_import_open`, `_preview`, `_next_batch`, `_acknowledge`,
  `_summary`, `_close`, dan `_free`. JSON keluar sebagai `char *`
  (NUL-terminated, tanpa NUL di dalam) supaya cinterop tidak bertabrakan dengan
  nama anggota struct.
- `report-ffi/src/transfer.rs`: 23 record/enum diberi `serde::Serialize` dan
  `rename_all = "camelCase"`; `TransferRow` bertag `type` dan `TransferEntry`
  bertag `action`. Logotype di-encode base64 lewat `encode_logo`, jadi JSON
  tetap teks murni. `report-engine::transfer::base64` menjadi `pub` untuk itu.
- Test Rust `report-ffi/tests/shim_import.rs` (5 test): snapshot -> batch JSON
  -> ack -> summary, `SKIP_EXISTING` terhadap DB sumber, berkas hilang, handle
  tak dikenal, dan batch wajib di-ack sebelum batch berikutnya.
- `IosImportJson.kt` (`iosMain`): DTO eksplisit per tabel plus decoder per tag
  `row.type`; `ignoreUnknownKeys` mati supaya kolom baru gagal di test, bukan
  diam-diam mengisi field lain.
- `IosImportSession.kt` (`iosMain`): implementasi `ImportSession`. String JSON
  disalin dulu, lalu `shop_yoo_import_free` di `finally`. `close` idempoten
  untuk teardown layar yang berjalan dua kali.
- `IosTransferEngine.kt` (`iosMain`): engine `TransferEngine` untuk iOS.
  `openImport` meneruskan path; `openImportBytes` menulis salinan ke
  `NSTemporaryDirectory()/shop-yoo-import` dan sesi menghapusnya saat
  `close`. `export`/`exportChanges` sengaja gagal dengan pesan Indonesia
  karena iOS tidak punya `ParcelFileDescriptor` dan jalur kirim memakai
  `IosLanExportWriter`.
- `IosStatusMessage.kt`: pemetaan kode status Rust ke kalimat Indonesia,
  dipakai bersama `IosLanExportWriter` dan `IosImportSession` supaya pesan
  tidak bercabang.
- Gradle: cinterop kedua `shopyooImport` (`shopyoo_import.def`), plus
  `kotlinx-serialization-json` di `iosMain`. Nama file `.def` sengaja berbeda
  dari nama cinterop.
- `LanTransferTwoWayIosTest` (simulator): pengirim dan penerima nyata di dua
  Room database berbeda, dihubungkan socket loopback. Membuktikan alur
  "Semua data" dari UI (`onlyCurrentPeriod = false`) memakai
  `export_changes(0)` dan hasil impornya satu update + satu insert tanpa
  menghapus hari yang tidak dikirim.
- `IosTransferRoundTripTest` (simulator): snapshot nyata -> `LanExportCache`
  -> `IosImportSession` -> pratinjau terhadap DB kedua -> `TransferWriter`.
  Skenario yang diuji persis pertanyaan pemilik: penerima punya hari 1, 2, 3,
  pengirim hanya membawa hari 2 (lebih baru) dan 3. Hasilnya hari 1 **tetap**,
  hari 2 diganti, hari 3 disisipkan; total tiga order. Test kedua memastikan
  salinan `openImportBytes` hilang setelah sesi ditutup.

### Verifikasi

```bash
cd rust-core
cargo test -p report-engine -p report-ffi     # lulus, termasuk 5 shim_import
cargo clippy -p report-engine -p report-ffi --all-targets -- -D warnings
cargo fmt --all -- --check

cd ../android
./gradlew :feature:order:iosSimulatorArm64Test   # 258 test, 0 gagal
./gradlew :feature:order:testDebugUnitTest       # 517 test
./gradlew :app:testDebugUnitTest                 # 425 test
./gradlew :app:lintDebug                         # 0 error (47 warning versi dependensi)
```

### Sisa pekerjaan

- Layar "Pindahkan data" iOS masih belum di-wire ke Compose; `IosTransferEngine`
  dan server belum dipasang dari `iosApp`.
- Transfer dua perangkat fisik (Android↔Android, Android↔iOS, iOS↔iOS) belum
  diverifikasi.
- Desktop tetap pembaca read-only (`FORMAT_VERSION = 1`), belum peer upsert.

## Tahap 2b lanjutan — Layar "Pindahkan data" di iOS (selesai 2026-12-31)

Sampai titik ini pengirim dan penerima iOS hanya ada sebagai kode dan test;
belum ada jalan dari UI. Ronde ini memasang layarnya di shell iOS.

### Yang ditambah

- `feature/order/src/iosMain/.../ui/LanTransferRoute.ios.kt`: shell iOS untuk
  layar yang sama dengan Android. Seam platform yang berbeda hanya discovery
  (`IosLanDiscovery` + Bonjour), penulis ekspor (`IosLanExportWriter`),
  engine impor (`IosTransferEngine`), dan cache
  (`NSTemporaryDirectory()/lan-out`, `.../lan-in`). Aturan tombol, kode
  pairing, kebijakan konflik, dan "Timpa" identik karena layoutnya
  `LanTransferScreen` di `commonMain`.
- `IosLanDiscovery.localIpv4()`: alamat manual dari `getifaddrs`, memilih
  `en0` lebih dulu dan melewati `lo0`. Nilainya hanya untuk ditampilkan;
  Bonjour yang menemukan penerima.
- `IosDeviceId`: id per-install di `NSUserDefaults`, dipakai sebagai
  `device_id` setiap baris ekspor. Tanpa ini tie-break LWW jatuh ke string
  kosong.
- `Phase0SpikeScreen` menerima `onOpenTransfer` (null = shell belum punya
  layar itu), dan `MainViewController` sekarang memanggil `IosAppRoot`:
  tombol "Pindahkan data" membuka `TransferShell`, yang membuka DB Room
  produksi sekali, menyusun `ReportTransferRepository` + `IosTransferEngine`
  + `TransferWriter`, lalu menutup DB saat layar ditinggalkan.
- `ReplaceAllImportDialog` dipindah ke `commonMain`, jadi Android dan iOS
  menanyakan konfirmasi "Timpa" dengan kalimat yang sama.
- `android/shared` sekarang bergantung pada `:feature:order`; framework iOS
  tetap satu, hanya isinya bertambah.
- `IosDeviceIdTest`: id stabil antar-baca dan berubah setelah store dibersihkan
  (reinstall tidak boleh memakai id lama); `localIpv4()` hanya boleh null atau
  dotted quad.

### Verifikasi

```bash
cd android
./gradlew :feature:order:iosSimulatorArm64Test   # 261 test, 0 gagal
./gradlew :feature:order:testDebugUnitTest       # 517 test
./gradlew :app:testDebugUnitTest                 # 425 test
./gradlew :app:lintDebug                         # 0 error
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64

cd ../iosApp
xcodebuild test -project ShopYoo.xcodeproj -scheme ShopYoo \
  -sdk iphonesimulator -destination 'platform=iOS Simulator,name=iPhone 17 Pro' \
  -derivedDataPath build/DerivedData              # 12 test, 0 gagal
```

Aplikasi juga dipasang dan diluncurkan di simulator (`simctl install/launch`),
tetap hidup setelah 10 detik dan tidak menghasilkan laporan crash baru.

### Sisa pekerjaan

- Layar order/katalog/laporan lain belum pindah ke `commonMain`, jadi iOS baru
  bisa mengirim dan menerima; membuat order dari iOS belum ada.
- Transfer dua perangkat fisik (Android↔iOS) belum diverifikasi; simulator
  hanya membuktikan kode, bukan radio Wi-Fi dan Bonjour di jaringan nyata.
- `TransferShell` membuka DB di composition; saat layar order lain masuk,
  container bersama (Tahap 4) harus menggantikannya.

## Tahap 3 — Layar order ke `commonMain` (selesai 2026-12-31)

Semua layar fitur order kini ada di `commonMain`; `androidMain` hanya menyimpan
shell stateful dan adapter platform. File yang dipindah, satu commit per
kelompok:

| Kelompok | File |
| --- | --- |
| Komponen filter/tanggal | `PeriodFilterRow`, `HistoryFilterRow`, `OrderBottomBar`, `OrderDatePicker`, `PurchaseUiSupport`, `ReportPeriodStateSaver` |
| Katalog & pembayaran | `CatalogScreen`, `PaymentMethodsScreen` |
| Beranda & riwayat | `HomeOrdersScreen`, `OrderHistoryScreen` |
| Pembelian | `PurchasesScreen`, `PurchaseItemPickerSheet`, `ReportLoad`, `StoreSettingsAutosave`, `PurchaseFormScreen` |
| Logo & pengaturan | `StoreLogoScreen`, `StoreSettingsScreen` |
| Laporan & transfer | `ReportScreen`, `ReportTransferSheet` |
| Pesanan | `OrdersScreen` |

`ReportPeriodState`, `rangeTooLong`, dan `toPeriod` dipisah ke
`ReportPeriodState.kt` karena `PeriodFilterRow` memakainya; jam defaultnya
sekarang `Clock.System` (bukan `System.currentTimeMillis`).

### Seam platform

Satu `CompositionLocal` (`LocalOrderPlatformUi`, default
`NoopOrderPlatformUi`) menggantikan `Context`, `BitmapFactory`, `Toast`,
`BackHandler`, dan Activity Result launcher di UI bersama:

| Anggota | Android | No-op |
| --- | --- | --- |
| `decodeLogo` | `LogoImage.decode` + `asImageBitmap` | `null` |
| `shareSavedOrder` / `shareOrder` | `OrderShareHelper` | tidak berbagi |
| `showMessage` | `Toast` | diam |
| `rememberLogoPicker` | galeri + kamera via FileProvider | tombol tidak bereaksi |
| `rememberContactPicker` | `PickContact` + `READ_CONTACTS` | pesan "isi manual" |
| `BackHandler` | `androidx.activity.compose.BackHandler` | `Unit` (iOS tanpa tombol fisik) |

`AndroidOrderRoute` tetap di `androidMain` sebagai shell stateful (navigasi,
SAF export/import, buka-tutup sesi impor, laporan, autosave) dan membungkus
dirinya dengan provider seam, jadi pemanggil di `MainActivity` tidak berubah.
Test Robolectric yang memeriksa logo memakai `WithAndroidPlatformUi` supaya
decode berjalan seperti di perangkat.

### Verifikasi

```bash
cd android
./gradlew :feature:order:testDebugUnitTest        # 517 test, 0 gagal
./gradlew :feature:order:iosSimulatorArm64Test    # 261 test, 0 gagal
./gradlew :app:testDebugUnitTest                  # 425 test, 0 gagal
./gradlew :app:lintDebug                          # 0 error, 47 warning versi pin
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
```

### Sisa pekerjaan

- Shell order iOS (`OrderRoute.ios`) belum ada; Tahap 4 (container bersama)
  harus menyusun database + repository supaya layar bersama bisa dibuka dari
  iOS tanpa membuka DB di composition.
- `LanTransferRoute` masih dua salinan (Android/iOS) karena bergantung pada
  discovery dan cache per platform; layoutnya sudah bersama.
- Transfer dua perangkat fisik dan verifikasi simulator penuh setelah shell
  order iOS masuk.

## Tahap 4 (sebagian) — Shell order iOS dan engine laporan (2026-12-31)

Shell iOS kini membuka seluruh alur order, bukan hanya transfer. Container
bersama (Tahap 4 penuh) belum dibuat: Hilt Android tetap jadi root Android,
dan iOS memakai `IosOrdersShell` sebagai composition root manual.

### Yang dibangun

| Bagian | File | Isi |
| --- | --- | --- |
| Composition root iOS | `android/shared/src/iosMain/.../OrdersShell.ios.kt` | Membuka `MonitorDatabase` sekali, menyusun `RoomOrderRepository`, `RoomCatalogRepository`, `RoomPaymentMethodRepository`, `RoomPurchaseRepository`, `ReportTransferRepository`, dan `IosReportEngine`; DB ditutup saat composition berakhir |
| Seam UI iOS | `feature:order/src/iosMain/.../IosOrderPlatformUi.kt` | Share struk PNG lewat `UIActivityViewController` (fallback teks), alert untuk pesan |
| Seam berkas iOS | `feature:order/src/iosMain/.../IosOrderTransferFiles.kt` | Impor lewat `UIDocumentPickerViewController` (salin ke `tmp/`, cap 2 GB); ekspor lewat `tmp/` + share sheet (lihat Tahap 4b) |
| ABI C laporan | `rust-core/report-ffi/src/shim_report.rs`, `include/shopyoo_report.h` | `bounds`, ringkasan dua tab, ringkasan pembelian, saran harga, cancel handle; struct tetap + JSON, aturan tetap di `report-engine` |
| Adapter Kotlin/Native | `feature:order/src/iosMain/.../IosReportEngine.kt`, `IosReportJson.kt` | `ReportEngine` + `PurchaseEngine` di atas ABI C, DTO JSON eksplisit, pesan gagal sama dengan Android |

Entry iOS: `-shopYooStartScreen Orders` (atau tombol "Buka Invois" di probe)
langsung membuka layar order; ini seam QA untuk cek instalasi tanpa menelusuri
probe.

### Verifikasi

```bash
cd android
./gradlew :feature:order:testDebugUnitTest        # 517 test, 0 gagal
./gradlew :feature:order:iosSimulatorArm64Test    # 265 test, 0 gagal (4 baru)
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
cd ../iosApp
xcodebuild test -project ShopYoo.xcodeproj -scheme ShopYoo \
  -sdk iphonesimulator -destination 'platform=iOS Simulator,name=iPhone 17 Pro' \
  -derivedDataPath build/DerivedData              # 12 test, 0 gagal
```

`IosReportEngineTest` menjalankan Room nyata: dua tab hanya menghitung order
di dalam jendela, produk tersembunyi mengosongkan tab Produk tanpa mengubah
Transaksi, pembatalan menghasilkan `ReportCancelled` (bukan periode kosong),
rentang >366 hari ditolak, dan ringkasan pembelian + saran harga membaca
tabel pembelian. Aplikasi dipasang dan diluncurkan dengan layar order; proses
tetap hidup dan tangkapan layar menunjukkan bar bawah bertema gelap.

### Sisa pekerjaan

- Meja `ReportEngine` iOS belum memakai cancel handle dari UI: `ReportRepository`
  mengabaikan `ReportCancelHandle.free()` setelah satu kali baca, yang aman
  karena Rust tidak pernah memakai ulang handle.
- Container bersama (Tahap 4 penuh) masih terbuka: Android tetap lewat Hilt dan
  iOS membuka DB di composition.
- Ekspor berkas iOS memakai `tmp/` + share sheet, bukan `UIDocumentPicker` mode
  ekspor: binding Kotlin/Native tidak mengekspos delegate-nya. Anchor popover
  iPad sudah ada (lihat "Anchor popover iPad"), tetapi presentasi nyata di
  perangkat iPad belum dicoba.
- Transfer dua perangkat fisik Android↔iOS belum diverifikasi.

## Tahap 4b — Pratinjau dan ekspor berkas iOS (2026-12-31)

"Simpan berkas" di iOS tidak lagi ditolak. Dari UI, pratinjau menghitung dulu
isinya; setelah itu Rust menulis ke `tmp/` dan iOS menawarkan berkasnya lewat
share sheet.

### Kenapa arahnya dibalik

Android menyerahkan `ParcelFileDescriptor` dari SAF, sehingga Rust menulis ke
dokumen yang dipilih kasir. iOS tidak memberi deskriptor apa pun ke proses
Kotlin/Native, jadi alurnya: shell membuat target dengan `exportPath`,
`report-ffi` membuat dan memotong berkas itu sendiri, lalu `publish()` membuka
`UIActivityViewController` untuk berkas yang sudah lengkap. Nama berkas
di-`toSafeName()` (buang `/` dan `\`, kosong → `data`, maks 80 karakter)
supaya saran nama dari layar tidak bisa keluar dari `tmp/`. Berkas asli dihapus
saat share sheet selesai (`completionWithItemsHandler`), karena sheet sudah
menyalinnya ke tujuan.

### Yang dibangun

| Bagian | File | Isi |
| --- | --- | --- |
| ABI pratinjau | `rust-core/report-ffi/include/shopyoo_export.h`, `src/shim.rs` | `shop_yoo_export_preview` + `ShopYooPreviewResult`; `format` di request (`SHOPYOO_FORMAT_JSONL=0`, `SHOPYOO_FORMAT_CSV=1`); snapshot selalu JSONL |
| Seam ekspor | `domain/Transfer.kt`, `data/ReportTransferRepository.kt` | `TransferEngine.exportToPath` (default gagal) dan `ReportTransferRepository.exportToPath` |
| Target berkas | `ui/OrderTransferFiles.kt`, `ui/OrderRouteHost.kt` | `OrderExportTarget.exportPath` dan `publish()`; shell memilih path dulu, descriptor tetap jalur Android |
| Adapter iOS | `iosMain/.../IosTransferEngine.kt`, `IosLanExportWriter.kt`, `ui/IosOrderTransferFiles.kt` | `previewExport` dan `exportToPath` lewat C ABI; pengirim LAN dan "Simpan berkas" memakai penulis yang sama, termasuk pilihan CSV/JSONL |

### Verifikasi

```bash
cd rust-core
cargo clippy -p report-ffi --all-targets -- -D warnings
cargo test -p report-ffi                            # 8 shim_export + 5 shim_import

cd ../android
./gradlew :feature:order:testDebugUnitTest          # 517 test, 0 gagal
./gradlew :feature:order:iosSimulatorArm64Test      # 272 test, 0 gagal (7 baru)
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
cd ../iosApp
xcodebuild test -project ShopYoo.xcodeproj -scheme ShopYoo \
  -sdk iphonesimulator -destination 'platform=iOS Simulator,name=iPhone 17 Pro' \
  -derivedDataPath build/DerivedData                 # 12 test, 0 gagal
```

Test baru: `IosTransferEngineTest` (pratinjau tidak membuat berkas, CSV punya
header `id;tanggal;pelanggan;metode_bayar;jumlah_item;total`, JSONL masih
diawali `meta` dan ditutup `footer`) dan `IosExportTargetTest` (path selalu di
bawah `tmp/`, separator tidak lolos, nama kosong tetap aman, `open()` tidak
dipakai). Aplikasi dipasang dan diluncurkan di simulator dengan
`-shopYooStartScreen Orders`; proses tetap hidup dan tidak ada crash log baru.

### Sisa pekerjaan

- Share sheet belum diuji di iPad (butuh `popoverPresentationController`
  anchor) — risiko yang sama dengan menu Bagikan lain di iOS.
- Belum ada verifikasi end-to-end "Simpan berkas lalu impor balik" lewat UI
  simulator; jalur impor sudah punya test round-trip sendiri.
- Ekspor CSV tetap tidak bisa diimpor balik; UI harus tetap menyebut JSONL
  untuk berkas cadangan.

## Tahap 4c — Share struk PNG di iOS (2026-12-31)

Struk iOS sekarang dikirim sebagai gambar, bukan teks biasa, sehingga
pelanggan melihat tata letak yang sama dengan versi Android.

### Yang dibangun

| Bagian | File | Isi |
| --- | --- | --- |
| Angka tata letak bersama | `feature:order/src/commonMain/.../data/ReceiptLayout.kt` | `ReceiptSpec`: skala 4x, lebar maksimum 720, ukuran teks, jarak baris, padding, batas logo; renderer Android memakai alias ke objek ini |
| Renderer iOS | `feature:order/src/iosMain/.../data/IosReceiptRenderer.kt` | `UIGraphicsImageRenderer` + `NSAttributedString`; memakai `receiptWall`, `wrapLine`, `isItemHeading`, `receiptHeight`, `storeContactColumns`, dan `storeContactX` yang sama dengan Android |
| Seam UI | `feature:order/src/iosMain/.../ui/IosOrderPlatformUi.kt` | `shareSavedOrder`/`shareOrder` menulis `tmp/struk-<id>.png` lalu membuka share sheet; bila render gagal, teks dibagikan agar order tidak terblokir |

Keputusan teknis yang perlu diingat:

- `String as NSString` tidak bisa dipakai di Kotlin/Native (compiler: "cast can
  never succeed"); teks dibungkus `NSAttributedString.create(string, attributes)`
  untuk mengukur (`size()`) dan menggambar (`drawAtPoint`), dengan opt-in
  `BetaInteropApi`.
- Renderer berjalan pada `scale = 1`, sedangkan ukuran font sudah dikali
  `ReceiptSpec.SCALE` — jadi satu unit tata letak tetap satu piksel PNG, sama
  seperti bitmap Android.
- `receiptHeight` memakai konvensi Android (ascent negatif, descent positif);
  UIKit memberi `ascender > 0` dan `descender < 0`, jadi keduanya dibalik.
- Logo hanya digambar bila `showsLogoOnReceipt`; byte rusak diabaikan (halaman
  tetap dirender), bukan menggagalkan struk.

### Verifikasi

```bash
cd android
./gradlew :feature:order:testDebugUnitTest        # 517 test, 0 gagal
./gradlew :feature:order:iosSimulatorArm64Test    # 279 test, 0 gagal (7 baru)
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
cd ../iosApp
xcodebuild test -project ShopYoo.xcodeproj -scheme ShopYoo \
  -sdk iphonesimulator -destination 'platform=iOS Simulator,name=iPhone 17 Pro' \
  -derivedDataPath build/DerivedData                 # 12 test, 0 gagal
```

`IosReceiptRendererTest` merender di simulator lalu membaca piksel lewat
`CGBitmapContextCreate`: latar `#F8F8F6`, ada tinta gelap, nama panjang menambah
tinggi tanpa menambah lebar, logo menambah tinggi dan `showLogo = false`
mengembalikannya, logo rusak diabaikan, berkas PNG berawalan `89 50`, dan tinta
tidak menyentuh tepi kanan (tidak terpotong). Aplikasi dipasang dan diluncurkan
dengan `-shopYooStartScreen Orders`; proses hidup tanpa crash log baru.

### Sisa pekerjaan

- **Selesai 2026-12-31:** share sheet struk memasang
  `completionWithItemsHandler` dan menghapus PNG/TXT `tmp/` setelah ditutup
  (lihat entri "Ekspor iOS lewat document picker dan cleanup berkas").
- Belum ada verifikasi share PNG ke WhatsApp nyata di perangkat fisik; yang
  terbukti baru render dan share sheet di simulator.
- Font monospace iOS (`UIFont.monospacedSystemFontOfSize`) bukan font yang sama
  dengan `Typeface.MONOSPACE` Android; lebar baris bisa berbeda beberapa piksel,
  walau pembungkusan memakai pengukuran platform masing-masing.

## Tahap 5a — Pickers logo dan kontak di iOS (2026-12-31)

Tombol logo dan kontak tidak lagi hanya menampilkan pesan "belum tersedia".

### Yang dibangun

| Bagian | File | Isi |
| --- | --- | --- |
| Pemilih logo | `feature:order/src/iosMain/.../ui/IosOrderPickers.kt` | `PHPickerViewController` (galeri, satu foto) + `UIImagePickerController` (kamera, hanya bila `isSourceTypeAvailable`) |
| Downscale logo | `feature:order/src/iosMain/.../data/IosLogoImage.kt` | Redraw ke `MAX_EDGE_PX = 480`, PNG opaque, cap `512 KB`; orientasi EXIF ikut dibakar oleh renderer |
| Pemilih kontak | `IosOrderPickers.kt` | `CNContactPickerViewController` dengan `displayedPropertyKeys` terbatas; nama: nickname → organisasi → given+family, nomor lewat `normalizePhoneTo62` |
| Info.plist | `iosApp/ShopYoo/Info.plist` | `NSCameraUsageDescription` (satu-satunya capability yang butuh izin; galeri dan kontak memakai picker out-of-process) |

Keputusan teknis:

- Tidak ada permintaan izin untuk galeri dan kontak: `PHPicker` dan
  `CNContactPicker` berjalan di proses sistem, jadi aplikasi hanya menerima
  satu foto/kontak yang dipilih.
- Callback delegate disimpan mutable dan diperbarui tiap recomposition;
  delegate di-`remember` agar hidup lebih lama dari modal, tetapi lambda yang
  dipanggil selalu versi terbaru (state form tidak basi).
- `NSItemProvider.loadDataRepresentationForTypeIdentifier` selesai di thread
  latar; hasilnya di-`dispatch_async` ke main queue sebelum UIKit menggambar.
- Kamera di simulator melaporkan "Kamera tidak tersedia di perangkat ini"
  alih-alih membuka picker kosong.

### Verifikasi

```bash
cd android
./gradlew :feature:order:testDebugUnitTest        # 517 test, 0 gagal
./gradlew :feature:order:iosSimulatorArm64Test    # 290 test, 0 gagal (11 baru)
./gradlew :shared:linkDebugFrameworkIosSimulatorArm64
cd ../iosApp
xcodebuild test -project ShopYoo.xcodeproj -scheme ShopYoo \
  -sdk iphonesimulator -destination 'platform=iOS Simulator,name=iPhone 17 Pro' \
  -derivedDataPath build/DerivedData                 # 12 test, 0 gagal
plutil -lint ShopYoo/Info.plist                      # OK
```

Test baru: `IosLogoImageTest` (1200x600 → 480x240, logo kecil tidak diubah,
keluaran PNG, byte rusak → null), `IosContactMappingTest` (nickname menang,
organisasi sebagai fallback, `+62`/`08` dinormalisasi, kontak tanpa nomor
tetap aman), dan `IosLogoPickerTest` (tanpa kamera → pesan, bukan crash).
Aplikasi dipasang dan diluncurkan dengan `-shopYooStartScreen Orders`; proses
hidup.

### Sisa pekerjaan

- Galeri dan kamera belum diuji di perangkat fisik; simulator tidak punya
  kamera dan picker galeri butuh interaksi manual.
- Logo yang dipilih belum diuji end-to-end sampai struk PNG; jalur simpan ke
  Room sudah ada dari layar bersama, tetapi belum diverifikasi di simulator.
- Pemilih kontak belum diuji dengan address book nyata (izin dan data
  pengguna); yang terbukti baru pemetaan `CNContact` → nama/nomor.

## 2026-12-31 — Paritas laporan Android vs iOS

Satu fixture SQL (`testdata/parity/room19_parity.sql`) dipakai dua sisi: Rust
membacanya lewat `include_str!`, modul `feature:order` men-generate konstanta
Kotlin dari file yang sama saat build, sehingga tidak ada salinan yang bisa
menyimpang.

- `rust-core/report-ffi/tests/report_parity.rs` (5 test) membuktikan C ABI yang
  dipakai iOS menghasilkan angka dan byte yang sama dengan jalur engine yang
  dipakai Android: 3 transaksi/65.000, 3 produk/57.000, pembelian 2/80.000,
  saran harga `sameSupplier`/`otherSupplier`, ekspor JSONL dan CSV identik
  byte-per-byte, serta snapshot `export_changes(since = 0)` yang bisa dibuka
  sesi impor dengan 6 order, 8 baris, dan 3 pembelian.
- `IosReportParityTest` (4 test) menjalankan `IosReportEngine` di simulator
  dengan fixture yang sama dan mengunci angka emas, produk tersembunyi yang
  tidak mengubah tab transaksi, pembelian + saran harga, dan jendela
  setengah-terbuka di kedua tepi.

Temuan yang sekaligus diperbaiki di test: `epoch_day` untuk 19 Desember 2026
adalah 20.806 (bukan 20.805), dan kunci baris produk berbentuk `id:<product>`.
Tidak ada perubahan produksi; kedua hal itu hanya salah hitung di draf test.

### Verifikasi

```bash
cd rust-core
cargo clippy -p report-ffi --all-targets -- -D warnings   # bersih
cargo test -p report-ffi                                  # 41 test, 0 gagal
cd ../android
./gradlew :feature:order:testDebugUnitTest                # 517 test, 0 gagal
./gradlew :feature:order:iosSimulatorArm64Test            # 294 test, 0 gagal
```

## 2026-12-31 — Anchor popover iPad untuk share sheet

iPad sudah masuk `TARGETED_DEVICE_FAMILY`, dan di sana `UIActivityViewController`
tampil sebagai popover. Popover tanpa `sourceView`/`sourceRect` bukan bubble
kosong: UIKit melempar pengecualian saat presentasi. Komentar lama yang
menyebut binding Kotlin/Native tidak punya `popoverPresentationController`
ternyata salah; `klib dump-metadata` menunjukkan `sourceView`, `sourceRect`,
dan `permittedArrowDirections` semuanya tersedia.

| Bagian | File | Isi |
| --- | --- | --- |
| Helper anchor | `feature:order/src/iosMain/.../ui/IosPopover.kt` | `anchorPopover` mengisi `sourceView`, `sourceRect` titik tengah view (lebar/tinggi 0), dan `permittedArrowDirections = Any`; `UIViewController.anchorSheet` memakai `view` milik controller; `presentSheet` menganchor lalu memanggil `presentViewController` |
| Pemakai | `ui/IosOrderPlatformUi.kt`, `ui/IosOrderTransferFiles.kt` | Share struk PNG dan share berkas ekspor sama-sama lewat `presentSheet`, jadi keduanya aman di iPad |
| Test | `feature:order/src/iosTest/.../ui/IosPopoverTest.kt` | 2 test: rect dan arah panah setelah `anchorPopover`, serta `anchorSheet` memakai view controller |

`anchorSheet` dipisah dari `presentSheet` supaya test berhenti sebelum
presentasi: `presentViewController` butuh window aktif dan membuat proses test
simulator mati dengan `EXC_BAD_ACCESS`. Yang diuji karena itu semua field yang
dibaca UIKit, bukan presentasinya.

Test juga menemukan bahwa `assertSame` tidak bisa dipakai untuk objek ObjC:
dua pembungkus Kotlin berbeda bisa menunjuk pointer ObjC yang sama. Perbandingan
identitas memakai `objcPtr()`.

### Verifikasi

```bash
cd android
./gradlew :feature:order:iosSimulatorArm64Test   # 296 test, 0 gagal (2 baru)
```

Belum terverifikasi: tampilan popover sebenarnya di perangkat/simulator iPad
(tidak ada test UI yang menekan tombol share).

## 2026-12-31 — CI iOS dan skrip gate bersama

Tahap 8 butuh CI, dan CI butuh cara yang sama dengan mesin lokal. Satu skrip
`tools/ios-build/ci-test.sh` memegang urutannya supaya keduanya tidak
menyimpang:

1. `sync-version.sh --check` — build dengan versi basi berhenti sebelum
   kompilasi.
2. Pilih simulator iPhone lewat **UDID** dari `simctl`, bukan nama. Image
   hosted berganti nama per Xcode ("iPhone 16" → "iPhone 17"); nama yang tidak
   ada menghasilkan error `xcodebuild` yang terbaca seperti kegagalan build.
   `IOS_SIMULATOR` bisa menimpa pilihan itu.
3. `JAVA_HOME` hanya diisi bila belum ada. Sebelumnya build phase di
   `project.yml` menulis path Homebrew secara hard-coded, yang tidak ada di
   runner Linux/macOS hosted.
4. `xcodebuild test` dengan `-resultBundlePath` yang dihapus lebih dulu,
   karena `xcresult` lama membuat `xcodebuild` menolak mulai.

`.github/workflows/ios.yml` menjalankan skrip itu di `macos-15` pada dispatch
dan PR yang menyentuh `iosApp/`, `android/`, `rust-core/report-engine/`,
`rust-core/report-ffi/`, atau `tools/ios-build/`. Cache Cargo memakai kunci
terpisah (`rust-ios-*`) agar target Apple tidak mencampur cache Android.
Sertifikat, provisioning profile, dan `archive`/export IPA belum ada; itu
tetap di butir signing.

### Verifikasi

```bash
actionlint .github/workflows/ios.yml       # bersih
tools/ios-build/ci-test.sh                 # 12 test, 0 gagal, TEST SUCCEEDED
```

Job GitHub Actions sendiri belum pernah jalan (butuh push ke remote yang
mengaktifkan Actions); yang terbukti baru skrip dan workflow-nya di mesin ini.

## 2026-12-31 — Toast iOS untuk pesan konfirmasi

`showMessage` di iOS sebelumnya membuka `UIAlertController` berjudul "Invois"
untuk semua hal, termasuk "Pesanan disimpan". Alert memblokir kasir sampai
"Mengerti" ditekan dan pesan sukses bisa tertinggal di layar saat order
berikutnya diketik.

Sekarang pesan konfirmasi memakai bubble sementara di atas layar
(`IosToast.kt`): label putih di kotak gelap membulat, muncul 0,18 dtk,
bertahan 1,8 dtk, lalu memudar 0,25 dtk dan melepas dirinya. Tidak menangkap
sentuhan, jadi tombol di bawahnya tetap bisa ditekan. Alert tetap ada untuk
pesan yang memang butuh perhatian (mis. cadangan Drive belum tersedia).

Posisi dihitung fungsi murni `toastLayout` supaya bisa diuji tanpa window:
toast ditengahkan, diberi jarak 72 pt dari bawah, dan lebarnya dipotong
`containerWidth - 48` agar pesan panjang membungkus, bukan meluber.

### Verifikasi

```bash
cd android
./gradlew :feature:order:iosSimulatorArm64Test   # 299 test, 0 gagal (3 baru)
./gradlew :feature:order:testDebugUnitTest       # 517 test, 0 gagal
```

Belum terverifikasi: tampilan toast di perangkat/simulator (tidak ada test UI
yang memicu `showMessage`); yang terbukti baru hitungan layout dan kompilasi.

## 2026-12-31 — ReportFFI.xcframework untuk device dan simulator

Build harian menautkan `libreport_ffi.a` dari build phase dengan `SDK_NAME`,
yang cepat tetapi hanya punya satu slice. Archive dan distribusi butuh satu
artefak berisi dua slice, jadi
`tools/ios-build/build-report-ffi-xcframework.sh` membangun
`aarch64-apple-ios` + `aarch64-apple-ios-sim`, menyiapkan header dan module
map, lalu memanggil `xcodebuild -create-xcframework`.

Hasil: `iosApp/build/ReportFFI/ReportFFI.xcframework` berisi `ios-arm64` dan
`ios-arm64-simulator`, masing-masing dengan `libreport_ffi.a`, header, dan
`module.modulemap` (nama modul tetap `report_ffiFFI`, sama dengan yang
di-import binding Swift). Direktori `build/` di-`.gitignore`, jadi artefaknya
tidak ikut commit; CI menghasilkan ulang.

### Verifikasi

```bash
tools/ios-build/build-report-ffi-xcframework.sh   # kedua slice selesai
find iosApp/build/ReportFFI/ReportFFI.xcframework -maxdepth 1 -mindepth 1 -type d
#   /ios-arm64-simulator
#   /ios-arm64
```

Belum terverifikasi: `archive`/export IPA memakai xcframework ini (menunggu
signing).

## 2026-12-31 — Bindings Swift diregenerasi lewat skrip

`report_ffi.swift` di-commit karena Xcode mengompilasinya sebagai sumber, dan
tidak ada yang memaksa file itu ikut berubah saat `report-ffi` berubah.
`tools/ios-build/generate-bindings.sh` menutup celah itu: ia menjalankan
`uniffi-bindgen` dari `rust-core/` (generator memanggil `cargo metadata` di
direktori kerja, bukan memakai `--manifest-path`), menulis ke
`iosApp/Generated/ReportFFI`, dan mencetak apakah hash file berubah.

Dijalankan sekarang, binding memang tertinggal: dua komentar
`TransferStoreSettings.logo` masih berbunyi "only when exported" sementara
sumber Rust sudah "only when exported, base64 in JSON". Tidak ada perubahan
API, tetapi ini bukti bahwa file bisa menyimpang tanpa disadari.

### Verifikasi

```bash
tools/ios-build/build-report-ffi.sh      # staticlib simulator
tools/ios-build/generate-bindings.sh     # "Binding Swift diperbarui"
git diff iosApp/Generated/ReportFFI/     # hanya dua komentar
```

## 2026-12-31 — Kinerja awal laporan setahun di iOS

Tahap 7 meminta angka, bukan perkiraan. `IosReportPerformanceTest` menanam
2 976 order (12 bulan × 31 hari × 8 order, dua baris per order) lewat Room,
menutup database, membukanya lagi, lalu meminta laporan satu tahun melalui
`IosReportEngine` (C ABI → `report-engine`).

Hasil di simulator iPhone 17 Pro (Kotlin debug, Rust release):

| Ukuran | Angka |
| --- | --- |
| Seed 2 976 order | 2 586 ms |
| Buka ulang + baca semua order | 0 ms |
| Laporan setahun (2 976 order) | 48 ms |
| Order terpindai | 2 976, 2 produk |

Pembanding host pada data setara (`report-engine` scale harness, release):
0,01 dtk, 358 378 order/dtk, puncak heap 0,36 MB. Selisih besar itu wajar:
simulator menjalankan Kotlin debug dan satu panggilan FFI, host hanya Rust
release. Keduanya sepakat bahwa laporan setahun bukan beban berat.

Test tidak mengunci angka simulator (CPU meja kerja ≠ iPhone). Yang dijaga:
jumlah order/produk harus benar dan laporan setahun selesai di bawah 30 dtk,
supaya regresi "satu panggilan FFI per baris" langsung gagal.

### Verifikasi

```bash
cd android
./gradlew :feature:order:iosSimulatorArm64Test \
  --tests 'id.warung.monitor.feature.order.data.IosReportPerformanceTest'
# SHOPYOO_IOS_PERF orders=2976 seed_ms=2586 open_ms=0 report_ms=48 scanned=2976

cd ../rust-core
REPORT_SCALE_ORDERS=2976 cargo test -p report-engine --release --test scale \
  real_database_run_stays_under_budget -- --ignored --nocapture --test-threads=1
# real-db: orders=2976 pages=6 wall_s=0.01 peak_mb=0.36
```

Belum terverifikasi: startup aplikasi sampai Home dan laporan setahun di
perangkat iPhone fisik.

## 2026-12-31 — Privacy manifest iOS

`PrivacyInfo.xcprivacy` sekarang ada dan ikut target aplikasi. Isinya jujur
untuk build iOS v1: tidak ada tracking, tidak ada tipe data yang dikumpulkan,
dan tidak ada SDK analytics/crash reporter. Order, katalog, pembelian, dan
pengaturan hanya tinggal di SQLite perangkat; transfer LAN adalah unggahan
langsung yang dimulai kasir, bukan pengumpulan otomatis.

Satu kategori API "required reason" dipakai: `UserDefaults` (`CA92.1`) untuk
id perangkat per-install dan layar terakhir. `FileTimestamp` sengaja tidak
dicantumkan karena kode produksi tidak membaca timestamp berkas (hanya satu
assertion ukuran di test).

### Verifikasi

```bash
plutil -lint iosApp/ShopYoo/PrivacyInfo.xcprivacy    # OK
grep -c PrivacyInfo.xcprivacy iosApp/ShopYoo.xcodeproj/project.pbxproj  # 4
tools/ios-build/ci-test.sh                           # 12 test, 0 gagal
```

## 2026-12-31 — XCUITest smoke untuk shell order

Test Kotlin sudah menutup logika layar, tetapi tidak ada yang membuktikan
aplikasi benar-benar **boot** dengan window nyata dan bahwa `testTag` Compose
sampai ke pohon aksesibilitas UIKit. Target `ShopYooUITests` menjalankan itu:

1. `launchArguments = ["-shopYooStartScreen", "Orders"]` — probe diagnostik
   dilewati, aplikasi langsung ke Home.
2. Tunggu `home-screen` (testTag Compose) sampai 30 dtk.
3. Tekan `nav-create-order`, pastikan `order-charge` atau `order-send` muncul.
4. Tekan `order-back`, pastikan kembali ke `home-screen`.

Yang sengaja tidak diuji di sini: mengetik nominal, memilih tanggal, menyimpan,
dan export/import. Langkah-langkah itu sudah dikunci test Robolectric/Kotlin
dan mengulanginya di XCUITest hanya menambah waktu tanpa cakupan baru.

### Verifikasi

```bash
cd iosApp
xcodebuild test -project ShopYoo.xcodeproj -scheme ShopYoo \
  -destination 'id=72338FCA-E997-442C-A4EA-F41A4E907FB8' \
  -only-testing:ShopYooUITests        # 1 test, 0 gagal (12,4 dtk)
tools/ios-build/ci-test.sh            # 12 unit + 1 UI, TEST SUCCEEDED
```

## 2026-12-31 — Satu container untuk Android dan iOS

Wiring repository order/report dulu ada dua: Hilt di `AppModule` (Android) dan
salinan di `IosOrdersShell`. Setiap repository baru harus ditambahkan di dua
tempat, dan iOS tidak punya test yang menangkap DAO salah pasang.

`OrdersContainer` di `feature:order/commonMain` kini memegang grafik itu:
`RoomCatalogRepository`, `RoomPaymentMethodRepository`, `RoomOrderRepository`,
`RoomPurchaseRepository`, `TransferWriter`, `ReportTransferRepository`,
`ReportRepository`, dan `PurchaseAnalyticsRepository`, semuanya di atas satu
`MonitorDatabase`. Yang tetap platform-specific hanya tiga engine (UniFFI vs C
ABI), device id (DataStore vs `NSUserDefaults`), trigger sync (Android), dan
kepemilikan database (`ownsDatabase` untuk shell iOS yang menutup file saat
composition berakhir).

`AppModule` sekarang hanya menyediakan `OrdersContainer` lalu mengekspos tiap
repository sebagai binding Hilt, jadi layar Android tidak berubah.
`IosOrdersShell` memakai container yang sama; `IosReportEngine` dipakai
sekaligus sebagai `reportEngine` dan `purchaseEngine` karena ABI C tidak
menyimpan state antar panggilan.

### Verifikasi

```bash
cd android
./gradlew :app:assembleDebug                 # BUILD SUCCESSFUL (versi 0.2.73/79)
./gradlew :app:testDebugUnitTest :feature:order:testDebugUnitTest
./gradlew :feature:order:iosSimulatorArm64Test   # 302 test, 0 gagal (2 baru)
tools/ios-build/ci-test.sh                   # 12 unit + 1 UI, TEST SUCCEEDED
```

`OrdersContainerIosTest` menyimpan satu order lewat container, membacanya
kembali, menjalankan laporan dari file yang sama, dan memastikan repository
transfer benar-benar punya engine (bukan fallback `null` yang hanya menampilkan
"mesin laporan tidak tersedia").

## 2026-12-31 — Test murni pindah ke commonTest

Enam file test tidak menyentuh Android sama sekali, tetapi hanya berjalan di
JVM: `ReportRangeCapTest`, `ReportExportFormatTest`,
`ReportPeriodStateSaverTest`, `ReportTransferStateTest`,
`StoreSettingsAutosaveTest`, dan `UserMessageTest`. Semuanya dipindah ke
`commonTest`; import `org.junit.*` diganti `kotlin.test.*` dan urutan argumen
pesan disesuaikan (`assertTrue(cond, message)` di `kotlin.test`, kebalikan
`org.junit`).

Dua kasus `UserMessageTest` memakai `UnsatisfiedLinkError` dan
`ExceptionInInitializerError`, yang tidak ada di Kotlin/Native (library yang
gagal dimuat membuat proses berhenti, bukan melempar). Keduanya dipindah ke
`UserMessageLinkageTest` di `androidUnitTest` dengan komentar alasannya.

Test Compose/Robolectric tetap di `androidUnitTest`: `createComposeRule` dan
`Context` tidak tersedia di target native.

### Verifikasi

```bash
cd android
./gradlew :feature:order:testDebugUnitTest        # 517 test, 0 gagal
./gradlew :feature:order:iosSimulatorArm64Test    # 347 test, 0 gagal (45 baru)
```

## 2026-12-31 — Regression penuh Android dan Rust

Setelah container bersama dan pemindahan test ke `commonTest`, gate Android
dan Rust dijalankan ulang dari awal, bukan hanya modul yang berubah.

| Gate | Hasil |
| --- | --- |
| `:app:testDebugUnitTest` | 425 test, 0 gagal |
| `:core:database:testDebugUnitTest` | 88 test, 0 gagal |
| `:feature:order:testDebugUnitTest` | 517 test, 0 gagal |
| `:app:lintDebug` | 0 error, 47 warning (versi dependensi yang dipin) |
| `:app:assembleDebug` | BUILD SUCCESSFUL, versi 0.2.73 (79) |
| `cargo fmt --all -- --check` | bersih |
| `cargo clippy -p report-engine -p report-ffi --all-targets -D warnings` | bersih |
| `cargo test -p report-engine -p report-ffi` | 101 test, 0 gagal |

Simulator iOS pada commit ini: `:feature:order:iosSimulatorArm64Test` 347
test, `:shared` hard test, XCTest 12 unit + 1 XCUITest, semuanya 0 gagal.

Belum dijalankan pada sesi ini: `cargo ndk` tiga ABI, `cargo audit`,
`cargo deny`, `tools/ci/verify.ps1` (skrip Windows), dan lint per modul
selain `:app`.

## 2026-12-31 — Audit dependensi Rust dan advisory keamanan

`cargo audit` (cargo-audit 0.23.0) dijalankan ulang setelah `serde_json`
dinaikkan. Hasil bertahap:

| Temuan | Tindakan |
| --- | --- |
| `serde_json` 1.0.154 kena RUSTSEC-2026-0650/0649/0659 | Naik ke 1.0.157 (commit `60833b3`) |
| `openh264-sys2` 0.5.0 kena RUSTSEC-2025-0008 (heap overflow decode) | `openh264` 0.5 → 0.9.10; `decoder.rs` disesuaikan ke API baru |
| `serde`/`serde_core`/`serde_derive` 1.0.229 yanked | Naik ke 1.0.230 |
| `pin-project-lite` 0.2.18 yanked | Naik ke 0.2.19 |
| `chrono` 0.4.46 unmaintained (RUSTSEC-2026-0543) | Ditunda: hanya peringatan, belum ada pengganti tanpa risiko. Dicatat di `docs/rust-scaffold.md` |
| `chrono-tz` 0.10.4 unmaintained (RUSTSEC-2026-0555) | Sama, ditunda dengan alasan yang sama |

Hasil akhir: `cargo audit` **0 vulnerability**, 2 peringatan *unmaintained*
(`chrono`, `chrono-tz`). Perubahan API `openh264` 0.9 yang dipakai:

- `Decoder::new()` tidak lagi menerima `OpenH264API`; gunakan `with_api_config`
  bila butuh API kustom.
- `YUVSource::dimensions()` menggantikan `width()`/`height()`; lebar/tinggi
  diambil dari satu panggilan.
- `EncoderConfig::new()` tanpa dimensi; resolusi mengikuti frame yang di-encode,
  dan `Encoder::with_config` menjadi `with_api_config`.
- Konversi RGB uji memakai `RgbSliceU8` (implementasi `RGB8Source`), bukan
  `read_rgb(&Vec<u8>)`.

Gate setelah perubahan: `cargo fmt --all` bersih,
`cargo clippy --workspace --all-targets -D warnings` bersih,
`cargo test --workspace` **591 test lulus, 0 gagal**,
`cargo test -p stream-engine --features rtsp` 81 test lulus, dan
`cargo clippy -p stream-engine --all-targets --features rtsp -D warnings` bersih.
Test dekoder yang menyentuh fixture H.264 bersama tetap lulus, termasuk
`shared_h264_fixture_decodes_to_rgba_with_expected_colours` dan
`decoded_h264_is_rgb8_that_the_ai_pipeline_accepts` — jadi penggantian
dekoder tidak mengubah warna atau ukuran frame.

Cross-compile Android diverifikasi dengan NDK 28.2.13676358 (API 26) untuk
`arm64-v8a`, `armeabi-v7a`, dan `x86_64`:

- `cargo ndk ... build -p report-ffi --release` → tiga `libreport_ffi.a`.
- `cargo ndk ... build -p core-ffi --release` → tiga `libcore_ffi.so`
  (5,6 MB / 4,4 MB / 5,8 MB). Ini juga membuktikan `openh264` 0.9 yang
  membangun sumber C ikut ter-cross-compile ke ketiga ABI, termasuk
  `x86_64` — sebelumnya `openh264-sys2` 0.5 belum pernah diuji dengan NDK
  baru.

`cargo-deny` 0.22.3 dipasang (binary rilis resmi, checksum SHA-256 cocok) dan
`cargo deny check` dijalankan untuk kedua workspace:

| Workspace | advisories | bans | licenses | sources |
| --- | --- | --- | --- | --- |
| `rust-core/` | ok (setelah ignore terdokumentasi) | ok | ok | ok |
| `contracts/` | ok | ok | ok | ok |

`rust-core/deny.toml` mendapat dua ignore dengan alasan tertulis:
RUSTSEC-2026-0543 (`chrono`) dan RUSTSEC-2026-0555 (`chrono-tz`) berstatus
*unmaintained*, bukan vulnerability, dan tidak punya upgrade aman. Keduanya
memikul matematika kalender serta zona WITA/WIB/WIT yang dipakai semua laporan
dan struk; penggantian ke `jiff` dicatat sebagai tugas tersendiri dengan
differential test, bukan dikerjakan sambil lalu saat migrasi iOS.

`contracts/` ternyata punya `Cargo.lock` sendiri yang masih memegang
`serde_json` 1.0.154 (tiga advisory yang sama) dan `serde` 1.0.229 yang
yanked. Keduanya dinaikkan ke 1.0.157 / 1.0.230; setelah itu
`cargo audit` di `contracts/` bersih (`exit 0`) dan `cargo deny check` ok.
Gate `contracts/`: `cargo fmt --check` bersih, `cargo clippy --all-targets -D
warnings` bersih, `cargo test` **28 test lulus**.

Sisa gate yang belum dijalankan di mesin macOS ini hanya
`tools/ci/verify.ps1` (skrip Windows).

## 2026-12-31 — Ekspor iOS lewat document picker dan cleanup berkas

Jalur ekspor berkas iOS sebelumnya memakai `UIActivityViewController`; menu
"Simpan ke File" memang ada di share sheet, tetapi itu bukan pemilih dokumen
yang diminta rencana dan tidak memberi kesempatan memilih lokasi secara
langsung. Binding Kotlin/Native ternyata mengekspos
`UIDocumentPickerViewController(forExportingURLs:asCopy:)` beserta
`UIDocumentPickerDelegateProtocol`, jadi jalur itu sekarang dipakai.

- `IosExportTarget.publish()` membuka document picker dengan `asCopy = true`.
  Delegate disimpan di `activeExportDelegates` selama picker tampil karena
  UIKit memegang delegate secara lemah. Setelah pengguna menyimpan atau
  membatalkan, salinan `tmp/` dihapus lewat helper `deleteTemporaryFile`.
- Share struk PNG tetap memakai `UIActivityViewController`, tetapi sekarang
  memasang `completionWithItemsHandler` untuk menghapus PNG/TXT sementara
  setelah sheet ditutup. Berkas parsial dari renderer atau fallback yang gagal
  juga dibersihkan.
- `IosExportTargetTest` menambah test tulis-hapus-idempoten untuk berkas ekspor;
  `deleteTemporaryFile` dipakai bersama oleh ekspor, impor gagal, dan struk.

### Verifikasi

```bash
cd android
python3 <skill>/scripts/gradle_run.py run --scope targeted \
  --question "Does :feature:order:iosSimulatorArm64Test pass?" -- \
  ./gradlew :feature:order:iosSimulatorArm64Test       # 348 test, 0 gagal
python3 <skill>/scripts/gradle_run.py run --scope targeted \
  --question "Does the shared iOS framework still link?" -- \
  ./gradlew :shared:linkDebugFrameworkIosSimulatorArm64

cd ../iosApp
../tools/ios-build/ci-test.sh                           # 12 unit + 1 UI, TEST SUCCEEDED
```

Belum diverifikasi: pemilih lokasi Files di perangkat fisik dan iPad. XCTest
menjalankan build simulator; pemilih sistem baru bisa diuji dengan interaksi
manual di sana.
