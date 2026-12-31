# Rencana lengkap build iOS shop-yoo (Invois)

Status: **Tahap 3 selesai dan Tahap 4 sebagian** (shell order iOS + engine
laporan), 2026-12-31. Bukti
pelaksanaan dan versi terpin ada di
[`ios-migration-log.md`](ios-migration-log.md). Dokumen ini menggantikan
rencana iOS awal (commit `6129a56`) dan disesuaikan dengan kondisi repo saat
ini: aplikasi order dan laporan sudah menjadi layar utama Android, database
sudah Room v17, dan laporan/export-import sudah dijalankan oleh Rust.

Acuan produk: [`mvp-order-struk.md`](mvp-order-struk.md),
[`android-app-plan.md`](android-app-plan.md), [`release.md`](release.md),
[`report-rust-db-plan.md`](report-rust-db-plan.md),
[`laporan-import-export.md`](laporan-import-export.md).

Tujuan akhir: satu repositori menghasilkan aplikasi Android dan iOS dari sumber
yang sama, dengan build iOS yang bisa dijalankan di simulator, dipasang di
perangkat, lalu dirilis lewat TestFlight/App Store.

## 1. Ringkasan keputusan

| Keputusan | Pilihan | Alasan |
| --- | --- | --- |
| Strategi kode | Kotlin Multiplatform (KMP) + Compose Multiplatform (CMP) | Domain, data, dan UI Compose dipakai ulang; Android dan iOS memakai satu codebase layar order |
| UI iOS | CMP di dalam `UIViewController`; `iosApp` hanya shell SwiftUI | Layar order sudah ~90% Compose murni; tidak perlu menulis ulang UI di SwiftUI |
| Modul lintas platform | Konversi `core:database`, `core:ui`, dan `feature:order` menjadi KMP **di tempat** | Ketiganya hampir bebas Android; paket, test, dan batas modul tetap dipertahankan |
| Database | Room KMP + `BundledSQLiteDriver` di iOS | Skema dan 17 migrasi dipakai bersama; Rust `report-engine` membaca file SQLite yang sama |
| DI | Composition root manual di `commonMain`; Hilt tetap Android-only | Hilt tidak mendukung iOS; `OrderRoute` sudah menerima repository lewat parameter |
| Laporan & export/import | Rust `report-engine` lewat crate FFI ramping + UniFFI Swift | Logika laporan tetap satu sumber; crate iOS tidak menarik ONNX/RTSP/OpenH264 |
| Integrasi Xcode | Direct integration (`embedAndSignAppleFrameworkForXcode`), framework statis | CocoaPods belum terpasang dan tidak diperlukan untuk KMP |
| Kontak pelanggan | `CNContactPickerViewController` di iOS, fallback input manual/daftar tersimpan | Picker kontak iOS tidak memerlukan akses penuh ke Contacts |
| Bagikan struk | PNG + `UIActivityViewController` di iOS; Android tetap Intent/FileProvider | Share sheet sistem adalah padanan paling dekat dengan alur WhatsApp saat ini |
| Kamera/CCTV/AI | Tidak ikut iOS v1 | Media3 RTSP, JNI, dan ONNX Android tidak punya padanan langsung; fitur ini juga tidak dipanggil di entry Android saat ini |
| CI iOS | Runner macOS dengan Xcode; signing lewat GitHub Secrets | Archive dan signing iOS wajib macOS |

Versi pustaka yang dipakai repo saat ini: Kotlin **2.3.21**, AGP **8.13.2**,
KSP **2.3.14**, Compose BOM **2025.06.01**, Room **2.8.5**, Coroutines
**1.10.2**, Serialization **1.9.0**, Ktor **3.5.2**, Hilt **2.58**, DataStore
**1.3.0**, WorkManager **2.12.0**, Media3 **1.9.4**, Rust **1.96.0**, UniFFI
**0.32.2**, `minSdk 29`, `compileSdk/targetSdk 36`.

Versi KMP/CMP yang sudah diverifikasi dan dipin di
`android/gradle/libs.versions.toml` pada Tahap 1: Compose Multiplatform
**1.11.1**, Material3 **1.9.0**, Material Icons Extended **1.7.3**,
NavigationEvent Compose **1.1.0**, Lifecycle KMP **2.11.0**, Navigation KMP
**2.10.0-beta01**, Room **2.8.5**, dan `sqlite-bundled` **2.6.2**. CMP 1.13.0
dan Navigation 2.10.0 stable/rc01 ditolak karena klib iOS-nya dibuat dengan
Kotlin 2.4.20 (ABI 2.4.0), sedangkan repo masih memakai Kotlin 2.3.21. CMP
1.12.2 sempat lulus spike Tahap 0, tetapi menarik AndroidX Compose 1.12.1 yang
menuntut `compileSdk 37`/AGP 9.1; repo tetap memakai `compileSdk 36`/AGP
8.13.2. CMP 1.11.1 memakai AndroidX Compose 1.11.2 (`minCompileSdk 35`, AGP
8.6) dan memenuhi syarat Navigation 2.10.0-beta01. Pin tooling/test Compose
Android eksplisit ke 1.11.2. DataStore KMP belum dipilih karena belum dipakai
di spike Tahap 0.

## 2. Kondisi repo saat ini (fakta)

### 2.1 Aplikasi Android

- Ada 13 modul Gradle di `android/`: `app`, lima `core:*`, dan tujuh
  `feature:*`. Test Kotlin tercatat di 173 file.
- Entry Android aktif ada di
  [`MainActivity.kt`](../android/app/src/main/kotlin/id/warung/monitor/MainActivity.kt):
  `setContent` langsung memanggil `OrderRoute(...)` (order/struk, katalog,
  riwayat, pengaturan, laporan, export/import). `AppShell(...)` untuk alur
  CCTV masih ada di file yang sama, tetapi **tidak dipanggil**.
- `OrderRoute` sudah menerima repository sebagai parameter, sehingga menjadi
  seam alami untuk composition root lintas platform.
- `feature/order` berisi 33 file test; test murni (order state, tanggal, total,
  filter, receipt wrap, report state) bisa dipindah ke `commonTest`. Test
  Compose/Robolectric tetap di Android.
- Database adalah `MonitorDatabase` Room **versi 17** dengan 17 migrasi.
  Tabel order (`orders`, `order_items`, `store_settings`, `catalog_products`,
  `catalog_meta`, `payment_methods`, `payment_method_meta`) ditambah tabel
  CCTV lama agar skema tetap satu. Rust `report-engine` membuka file ini
  read-only dengan `MIN_SCHEMA = 8`, `MAX_SCHEMA = 17`, dan `busy_timeout`.
- Laporan, preview export, export JSONL/CSV, dan import dijalankan Rust
  `report-engine`; Android memanggilnya lewat UniFFI (`RustReportEngine`,
  `RustTransferEngine`).

### 2.2 Bagian yang sudah siap lintas platform

Pemeriksaan import menunjukkan tiga modul yang dibutuhkan aplikasi order sangat
dekat dengan KMP:

| Modul | Kondisi | Ketergantungan Android |
| --- | --- | --- |
| `core:database` | Entity, DAO, dan migrasi Room | Hanya `MonitorDatabase.kt`: `Context`, `Room.databaseBuilder`, `SupportSQLiteDatabase` |
| `core:ui` | Tema Material 3 | Hanya `Theme.kt`: `Build.VERSION.SDK_INT` dan dynamic color Android 12+ |
| `feature:order` | Domain, repository, layar Compose | Terbatas pada file platform (lihat §2.4) dan `java.time`/`java.io.File` |

`feature/order` **tidak** memakai `core:model` maupun `core:network`,
`core:sync`, Hilt, atau WorkManager. Ini membuat irisan iOS v1 kecil dan
terisolasi.

### 2.3 Rust dan desktop

- `rust-core/` berisi `stream-engine`, `ai-engine`, `spatial-engine`,
  `report-engine`, dan `core-ffi`.
- `report-engine` hanya memakai `chrono`, `chrono-tz`, `rusqlite` (bundled),
  dan `thiserror`; tidak ada dependensi Android.
- `core-ffi` saat ini juga menarik `ai-engine` (ONNX/`ort`) dan
  `stream-engine` (`openh264` 0.9, opsional `retina`). Untuk iOS order sebaiknya
  dibuat crate FFI baru yang hanya mengekspor `report-engine`, atau feature
  gate `report` di `core-ffi`, agar binary iOS tidak membawa engine kamera.
- `desktop/` adalah pembaca laporan Rust/egui (`eframe` + `rusqlite`). Desktop
  tetap target terpisah dan **tidak** menjadi bagian build iOS.

### 2.4 Titik platform yang harus dipisahkan di `feature/order`

| File | API Android saat ini | Padanan iOS |
| --- | --- | --- |
| `data/ReceiptRenderer.kt` | `Bitmap`, `Canvas`, `Paint`, `FileProvider` | Renderer CoreGraphics/`UIGraphicsImageRenderer`; layout & wrap dibagi di `commonMain` |
| `data/OrderShareHelper.kt` | `Intent.ACTION_SEND`, `ClipData`, `Toast` | `UIActivityViewController`, file PNG sementara |
| `data/LogoImage.kt` | `BitmapFactory`, `Matrix`, `ExifInterface`, `Context`, `Uri` | `UIImage`/`CGImage`, `PHPicker`, normalisasi rotasi & downscale |
| `ui/LogoPickerActions.kt` | `PickVisualMedia`, `TakePicture`, `FileProvider` | `PHPickerViewController`, `UIImagePickerController` |
| `ui/OrdersScreen.kt` | `ContactsContract`, `READ_CONTACTS`, `PickContact`, `Toast` | `CNContactPickerViewController`; fallback input manual/daftar tersimpan |
| `ui/OrderRoute.kt` | `ActivityResultContracts`, `CreateDocument`/`OpenDocument`, `OpenableColumns`, `BackHandler`, `Uri` | `UIDocumentPickerViewController`, navigasi/gesture back, path file |
| `ui/OrderDatePicker.kt` | `androidx.compose.material3.DatePicker` | Verifikasi dukungan DatePicker di CMP; bila belum stabil, dialog tanggal custom/native |
| `ui/StoreSettingsScreen.kt` | `Bitmap.asImageBitmap()` dari `LogoImage` | Decode byte PNG ke `ImageBitmap` CMP/Skia |
| ±18 file domain/ui (termasuk `TimeFormat`) | `java.time.*`, `java.util.Locale` | `kotlinx-datetime` + helper nama bulan Indonesia |
| `data/ReportTransferRepository.kt` | `java.io.File`, export lewat file descriptor SAF | File/path API KMP; tambah API export berbasis path di Rust |
| `data/TransferWriter.kt` | `androidx.room.withTransaction` | Transaksi Room KMP (verifikasi API di Tahap 0) |

### 2.5 Lingkungan kerja yang tersedia (2026-12-26)

| Komponen | Status |
| --- | --- |
| Mesin | macOS Apple Silicon (M5) |
| Xcode / Swift | Xcode **27.0**, Swift **6.4** |
| Simulator | iOS **26.5** tersedia (iPhone 17 Pro/Pro Max/e/Air/17, iPad Pro/Air/mini) |
| JDK | JDK 17 di `/opt/homebrew/opt/openjdk@17`; default `java` mesin adalah 21 → Gradle wajib memakai `JAVA_HOME` JDK 17 |
| Rust | 1.96.0; target terpasang baru `aarch64-apple-darwin`; target iOS belum dipasang |
| CocoaPods | Belum terpasang (tidak dipakai bila memilih direct integration) |
| CI | `.github/workflows/release-apk.yml` hanya Android (`ubuntu-latest`, manual dispatch) |
| Versi aplikasi | `android/version.properties`: `versionCode=22`, `versionName=0.2.16` |

## 3. Arsitektur target

```text
shop-yoo/
  android/
    app/                         # shell Android, Hilt, service, engine kamera
    core/database/               # KMP: entity, DAO, migrasi, builder per platform
    core/ui/                     # KMP: tema & komponen Compose
    feature/order/               # KMP: domain, data, UI order/report + expect/actual
      src/commonMain/kotlin/     # kode lintas platform
      src/androidMain/kotlin/    # share, kontak, picker, renderer Android
      src/iosMain/kotlin/        # implementasi iOS + MainViewController
      src/commonTest/kotlin/     # test murni
    core/model, core/network, core/sync, feature/{auth,cameras,home,onboarding,settings,tables}/
                                 # tetap Android-only untuk alur CCTV/engine
  iosApp/                        # Xcode project tipis
    iosApp/App.swift             # UIViewControllerRepresentable -> MainViewController()
    iosApp/Info.plist
    iosApp/Assets.xcassets/      # AppIcon 1024x1024 opaque, AccentColor
    iosApp/PrivacyInfo.xcprivacy
  rust-core/
    report-engine/               # tetap; inti laporan & transfer
    report-ffi/                  # BARU: crate UniFFI ramping khusus report-engine
    stream-engine/, ai-engine/, spatial-engine/, core-ffi/
                                 # tetap untuk Android; tidak masuk iOS v1
  tools/ios-build/               # skrip build Rust iOS + XCFramework (bila perlu)
```

### 3.1 Alur runtime iOS

```text
iosApp (SwiftUI)
  -> MainViewController() [iosMain]
     -> AppContainer [commonMain] (repository + ReportEngine + TransferEngine)
        -> OrderRoute [commonMain]
           -> Room KMP (BundledSQLiteDriver) ---> monitor.db
           -> Rust report-engine (read-only) ---> laporan & preview transfer
           -> Rust transfer import/export ---> JSONL / CSV
           -> expect/actual iOS ---> share sheet, kontak, foto, dokumen
```

- **Satu penulis DB tetap Room (Kotlin).** Rust hanya membaca DB laporan dan
  menyiapkan/mem-parse file transfer; tidak pernah menulis skema/tabel.
- **File DB yang sama** dipakai Room dan Rust. Path DB diekspos oleh
  `expect/actual` (Android: `context.getDatabasePath(NAME)`; iOS: path
  Application Support/Documents milik Room).
- **Android↔iOS tidak sinkron otomatis di v1.** Perpindahan data antardevice
  memakai export/import JSONL yang sudah ada (dan tetap offline-first).

### 3.2 Batas modul

1. `commonMain` tidak boleh mengimpor `android.*`, `androidx.*` non-KMP,
   `java.*`, atau API Hilt/WorkManager/Media3.
2. `androidMain` memegang implementasi Android; `iosMain` memegang implementasi
   iOS. Kode Android-only CCTV tidak dipindah ke modul KMP.
3. Framework iOS dihasilkan dari modul `feature:order` (atau modul `shared`
   tipis bila nanti diperlukan) dengan `baseName = "ShopYooShared"`; Swift
   hanya perlu memanggil `MainViewController()` dan menerima `AppContainer`.
4. `core:database` tetap menjadi satu-satunya pemilik skema Room; perubahan
   skema wajib menaikkan `MonitorDatabase.VERSION` dan `MAX_SCHEMA` di
   `rust-core/report-engine/src/db.rs` pada task yang sama (aturan AGENTS).

## 4. Pemetaan fitur iOS v1

| Fitur | Android saat ini | iOS v1 | Catatan |
| --- | --- | --- | --- |
| Home + statistik + grafik harian | Compose + Room Flow | Ya | Data lokal, tanpa login |
| Form order + katalog + custom item + qty | Compose | Ya | Termasuk pilih tanggal (masa depan boleh) |
| Diskon, ongkir, pajak, pembayaran, instruksi | Compose | Ya | Perhitungan tetap di state bersama |
| Riwayat + edit/hapus + filter | Compose + Room | Ya | Paging/keyset tetap ditangani Room |
| Pengaturan toko + zona waktu + logo | Compose + Room BLOB | Ya | Logo berasal dari galeri/kamera |
| Katalog & metode pembayaran | Compose + Room | Ya | Seed production tetap kosong; dev seed boleh |
| Laporan transaksi & produk | Rust `report-engine` | Ya | Baca DB read-only; angka harus identik dengan Android |
| Export CSV/JSONL & import/upsert | Rust + SAF | Ya | iOS memakai document picker + path file |
| Share struk PNG | Android Canvas + Intent | Ya | iOS CoreGraphics + `UIActivityViewController` |
| Pilih kontak pelanggan | `ContactsContract` + `PickContact` | Ya | `CNContactPickerViewController` + fallback manual |
| Tema gelap/terang (default gelap) | Compose Material 3 | Ya | iOS memakai palet tetap; dynamic color Android tetap Android-only |
| Kamera CCTV, mapping meja, onboarding, PIN, sync server, heartbeat, desktop pairing | Ada di kode Android (tidak aktif di entry order) | Tidak | Ditunda; lihat Tahap 10 |

## 5. Kontrak `expect/actual`

Definisikan interface di `commonMain` dan implementasi di `androidMain`/
`iosMain`; jangan menaruh tipe platform di signature UI.

| Kapabilitas | Kontrak usulan | Android | iOS |
| --- | --- | --- | --- |
| Bagikan struk | `suspend fun shareReceiptPng(bytes: ByteArray, fileName: String): Boolean` | FileProvider + Intent chooser | File sementara + `UIActivityViewController` |
| Pilih logo | `suspend fun pickLogo(): ByteArray?` | PickVisualMedia / TakePicture + downscale | PHPicker / UIImagePicker + downscale |
| Pilih kontak | `suspend fun pickContact(): ContactInfo?` | PickContact + ContactsContract | `CNContactPickerViewController` (nama + nomor) |
| Pilih file import | `suspend fun openDocument(mime: String): PickedFile?` | `OpenDocument` + salin ke cache | `UIDocumentPickerViewController` + salin ke temp |
| Simpan file export | `suspend fun saveDocument(name: String, mime: String, bytes: ByteArray): Boolean` | `CreateDocument` + `ParcelFileDescriptor` | `UIDocumentPickerViewController(forExporting:asCopy:)` + path temp |
| Path DB | `fun databasePath(): String` | `getDatabasePath(NAME)` | Path Room iOS |
| Renderer struk | `expect fun renderReceiptPng(layout: ReceiptLayout, logo: ByteArray?): ByteArray?` | Canvas/Bitmap Android | CoreGraphics/`UIGraphicsImageRenderer` |
| Info aplikasi | `expect fun appVersion(): String` / `devMode(): Boolean` | `BuildConfig` | `Info.plist` (versi dibaca dari build setting) |
| Back | callback/route back di `commonMain` | `BackHandler` Android | tombol back UI + gesture; tidak bergantung `BackHandler` Android |
| Tema | `MonitorTheme(darkTheme)` | dynamic color Android 12+ | palet `LightColors`/`DarkColors` |
| Jam | `expect fun nowMillis(): Long` | `System.currentTimeMillis()` | `NSDate`/`kotlin.time` |
| Token server (nanti) | `TokenStore` | Keystore Android | Keychain iOS |

### 5.1 Tanggal dan teks Indonesia

- Ganti `java.time` di kode bersama dengan `kotlinx-datetime` (atau waktu
  epoch millis + helper `kotlinx-datetime`).
- Format `dd MMM yyyy HH:mm` dengan locale `id-ID` harus menghasilkan teks
  yang sama di kedua platform (`Jan`, `Feb`, ..., `Des`, `Agu`). Jangan
  bergantung pada locale sistem; sediakan helper nama bulan Indonesia di
  `commonMain` dan uji di `commonTest`.
- Picker tanggal harus tetap mengizinkan **hari masa depan** (pre-order) dan
  mempertahankan jam order lama saat mengedit; test `OrderDateTest` dan
  `OrderDateRowTest` dipindah ke `commonTest`/test UI yang sesuai.

### 5.2 Ikon dan aset iOS

- iOS memakai AppIcon **1024×1024 PNG opaque tanpa alpha** dan tanpa sudut
  membulat (iOS yang memotong). Sumber `desktop/assets/icon.png` saat ini
  256×256 dengan sudut transparan; buat master 1024×1024 full-bleed dengan
  warna/logo yang sama, bukan sekadar upscale transparan.
- Jangan menambah blur/background baru yang tidak terlihat di Android; ikuti
  keputusan ikon terbaru di [`app-icon-plan.md`](app-icon-plan.md).
- Nama aplikasi iOS default `Invois` (sesuai nama produk), bundle id diusulkan
  `id.warung.monitor` (atau `id.warung.monitor.ios` bila sudah dipakai).

## 6. Tahapan implementasi

Setiap tahap wajib menjaga gate Android yang ada tetap hijau. Estimasi
berasumsi satu developer yang sudah mengenal repo; tambahkan buffer untuk
ketergantungan Apple.

### Tahap 0 — Validasi toolchain dan spike (2–4 hari)

Tujuan: membuktikan kombinasi versi yang dipilih benar-benar bisa membangun
Compose + Room KMP + Rust di simulator sebelum memindahkan kode produksi.

- [ ] Pastikan akun Apple Developer/team ID tersedia (minimal untuk device
      test; TestFlight butuh program berbayar).
- [x] Tentukan bundle id final untuk implementasi: `id.warung.monitor`.
- [x] Pasang target Rust iOS:
      `rustup target add aarch64-apple-ios aarch64-apple-ios-sim`.
- [x] Pastikan Gradle memakai JDK 17:
      `JAVA_HOME=/opt/homebrew/opt/openjdk@17` (default mesin JDK 21).
- [x] Buat branch/worktree spike KMP kecil di luar perubahan produksi: satu
      layar Compose CMP berjalan di iPhone 17 Pro simulator iOS 26.5.
- [x] Verifikasi Room KMP + `BundledSQLiteDriver` di simulator: buat DB, tulis
      satu baris, buka ulang, baca kembali.
- [x] Verifikasi `report-engine` dapat dikompilasi untuk
      `aarch64-apple-ios-sim`, menghasilkan staticlib, dan fungsi sederhana
      bisa dipanggil dari Swift lewat UniFFI.
- [x] Cek API CMP yang dipakai UI order: `DatePicker`/`DatePickerDialog`,
      `rememberSaveable`, ikon Material, `ImageBitmap`, input teks, dan
      navigasi back. Catat hasilnya.
- [x] Pin versi CMP, Room KMP, Lifecycle/Navigation KMP, dan SQLite ke
      `libs.versions.toml`; catat di `docs/ios-migration-log.md` (dibuat di
      tahap ini).
- [x] Putuskan: lanjut CMP, atau fallback KMP data + SwiftUI bila ada blocker
      yang tidak bisa diatasi dalam 1 hari kerja.

Gate: aplikasi spike tampil di simulator iOS; build Rust iOS sukses; versi
terpin; `./gradlew :app:assembleDebug` Android tetap hijau.

Hasil: keputusan **lanjut CMP**. Bukti lengkap ada di
[`ios-migration-log.md`](ios-migration-log.md). Ringkasnya: CMP 1.12.2 + Room
2.8.5 + `BundledSQLiteDriver` + `report-ffi` UniFFI berjalan di simulator;
`BackHandler` diganti `NavigationBackHandler`; builder Room memakai
`expect/actual`; `report-ffi` memakai SQLite sistem agar tidak bentrok dengan
SQLite bundled Room; warning linker libicu iOS 16.0 masih terbuka.

Harness hard test awal sudah tersedia sejak 2026-12-26:
`android/shared/src/iosTest/.../ProbeDatabaseHardTest.kt` (Room KMP 50.000
baris × 3 siklus lewat `:shared:iosSimulatorArm64Test`) dan target Xcode
`ShopYooTests` dengan `ReportFfiHardTests.swift` (50.000 panggilan UniFFI).
Keduanya lulus di simulator; angka dan batasannya ada di
[`ios-migration-log.md`](ios-migration-log.md).

### Tahap 1 — Fondasi KMP dan domain bersama (3–5 hari)

- [x] Ubah `core:database`, `core:ui`, dan `feature:order` menjadi modul KMP
      dengan target `androidTarget()`, `iosArm64()`, `iosSimulatorArm64()`
      (tambahkan `iosX64()` hanya bila simulator Intel diperlukan).
- [x] Tambahkan source set `commonMain`, `androidMain`, `iosMain`,
      `commonTest`; biarkan modul Android-only memakai target Android.
- [x] Hapus dependensi `core:database -> core:model` yang tidak dipakai, agar
      modul database tidak menarik tipe CCTV yang belum KMP.
- [x] Pindahkan domain murni `feature/order/domain` dan test murni ke
      `commonMain`/`commonTest`.
- [x] Ganti `java.time`/`Locale` dengan `kotlinx-datetime` + helper bulan
      Indonesia; ganti `java.io.File` di repository dengan API file KMP.
- [x] Pisahkan `MonitorTheme`: palet tetap di `commonMain`, dynamic color
      Android di `androidMain`.
- [x] Tambahkan `OrderRoute` entry yang bisa dipanggil dari Android dan iOS.

Gate: test domain (`OrderStateTest`, `OrderMathTamperTest`, `HomeStatsTest`,
`OrderDateTest`, `TimeZoneSettingTest`, `StoreSettingsTest`, `QtyInputTest`,
`MoneyInputTest`, `ReceiptWrapTest`) hijau di `commonTest` dan simulator iOS;
semua test Android tetap hijau.

Hasil: ketujuh langkah selesai 2026-12-27. `core:ui`, `core:database`, dan
`feature:order` sudah KMP untuk Android + `iosArm64` + `iosSimulatorArm64`;
domain murni dan test murni berada di `commonMain`/`commonTest`, tanggal
memakai `kotlinx-datetime 0.7.1`, dan `OrderRoute` common menjadi entry
lintas platform (layar penuh menyusul Tahap 2-4). Bukti: `core:ui` 13 test
Android + 11 iOS, `core:database` 78 Android + 2 iOS, `feature:order` 307
Android + 142 iOS, `app` 358, `shared` hard test 1, E2E future-date Room 1/1 di
emulator API 34, E2E UI ke Room 1/1 di Robolectric, `ShopYooTests` 2/2
(50.000 panggilan UniFFI), dan
`:app:lintDebug` 0 error. Verifikasi tiga pilar
(`testing-universal-agent-verification`) mencakup E2E
`OrderSavePipelineDeviceTest`, property `OrderCalendarPropertyTest` (3 invarian
× 1.000 kasus di Android + iOS), dan differential
`DateTimeMigrationDifferentialTest`/`TimeFormatDifferentialTest` terhadap
baseline `java.time`. Build E2E menaikkan versi ke `28 / 0.2.22` dan project iOS
disamakan. Detail ada di [`ios-migration-log.md`](ios-migration-log.md).

### Tahap 2 — Room KMP dan lapisan data (4–7 hari)

- [x] Pindahkan entity, DAO, dan `MonitorDatabase` ke `commonMain`; buat
      builder `expect/actual` (Android `Context`/Room builder; iOS
      `BundledSQLiteDriver` + path).
- [x] Port 17 migrasi dari `SupportSQLiteDatabase` ke API migrasi Room KMP
      (`SQLiteConnection`/`execSQL` sesuai versi terpin). Jangan mengubah
      urutan/versi skema.
- [x] Jalankan `MonitorDatabaseMigrationTest` dan upgrade test 1..17 di
      Android **dan** simulator iOS; verifikasi `PRAGMA user_version = 17`
      dan file skema Room.
- [x] Pindahkan `RoomOrderRepository`, `OrderMapper`, `CatalogRepository`,
      `PaymentMethodRepository`, `StoreSettingsDao`, dan `TransferWriter` ke
      `commonMain`; verifikasi transaksi/`withTransaction` KMP.
- [x] Ekspos path DB yang sama ke `ReportEngine` dan pastikan Rust bisa
      membaca DB Room iOS (uji read-only + WAL/`busy_timeout`).

Gate: order tersimpan dan terbaca ulang setelah app ditutup di simulator iOS;
migrasi 1..17 lulus di kedua platform; Rust bisa membaca DB dan menemukan
order.

Hasil: kelima langkah selesai 2026-12-27. Entity, DAO, dan `MonitorDatabase`
berada di `commonMain`; Android memakai builder `Context`, iOS memakai
`BundledSQLiteDriver` dengan path `Application Support/shop-yoo/monitor.db`
yang sama untuk Room dan Rust. Migrasi 1..17 berjalan lewat `sqlMigration`
(`SupportSQLiteDatabase` di Android, `SQLiteConnection` di iOS), WAL eksplisit,
dan transaksi KMP `withRoomTransaction`. Lapisan data `feature:order` pindah
ke `commonMain`; `report-ffi` mengekspor `reportDbSummary` read-only untuk DB
Room. Bukti: `core:database` 78 test Android + 4 iOS, `feature:order` 307
Android + 144 iOS, `app` 358 test, XCTest `ShopYooTests` 5/5 (termasuk DB
skema Room 17 mode WAL dan order bertanggal masa depan dibaca Rust), Rust
`report-engine` + `report-ffi` 103 test lulus (7 di-ignore), dan
`:app:lintDebug` 0 error. Detail ada di
[`ios-migration-log.md`](ios-migration-log.md).

### Tahap 3 — UI Compose Multiplatform (5–8 hari)

- [ ] Pertahankan import `androidx.compose.*`; CMP menyediakan API tersebut di
      `commonMain`—yang berubah hanya plugin/dependensi Gradle, bukan package
      import. Verifikasi API yang belum tersedia di CMP pada spike Tahap 0.
- [x] Pindahkan layar order: `HomeOrdersScreen`, `OrdersScreen`,
      `OrderHistoryScreen`, `CatalogScreen`, `StoreSettingsScreen`,
      `PaymentMethodsScreen`, `StoreLogoScreen`, `ReportScreen`,
      `ReportTransferSheet`, `PurchasesScreen`, `PurchaseFormScreen`,
      komponen, dan `OrderColors` (2026-12-31; lihat `ios-migration-log.md`).
- [x] Ganti `Context`/`LocalContext`/`Uri`/`BackHandler`/`Bitmap` di UI
      bersama dengan parameter/callback platform (`LocalOrderPlatformUi`).
- [x] Tangani `ImageBitmap` logo (decode byte) dan `DatePickerDialog` sesuai
      hasil spike; `testTag` lama dipertahankan.
- [x] Pertahankan tampilan gelap default dan mode terang; cek safe area iOS,
      keyboard, dan ukuran teks. Bukti 2026-12-31: layar bersama memakai
      `OrderColors` yang sama dan `IosAppRoot` menyimpan pilihan tema;
      jendela iOS memakai `ignoresSafeArea()` di tepi Compose dan padding
      `statusBarsPadding`/`navigationBarsPadding` per layar. Belum
      terverifikasi: keyboard menutup field di simulator dan ukuran teks
      aksesibilitas terbesar (belum ada test UI).

Gate: alur order lengkap berjalan di simulator iOS: Home, buat order, pilih
tanggal (termasuk masa depan), simpan, edit, riwayat, pengaturan, katalog,
pembayaran, dan layar laporan (dengan stub platform untuk share/kontak/file).

### Tahap 4 — Xcode shell, entry point, DI, dan ikon (2–4 hari)

- [x] Buat `AppContainer` manual di `commonMain` yang menyusun database, DAO,
      repository, `ReportEngine`, dan `TransferEngine`. Bukti 2026-12-31:
      `OrdersContainer` (`feature/order/.../data/OrdersContainer.kt`) menyusun
      katalog, metode bayar, order, pembelian, `TransferWriter`,
      `ReportTransferRepository`, `ReportRepository`, dan
      `PurchaseAnalyticsRepository`. Android memakainya lewat
      `AppModule.provideOrdersContainer` (Hilt hanya menyediakan database,
      device id, sync trigger, dan tiga engine UniFFI); iOS menyusunnya di
      `IosOrdersShell` dengan engine C ABI dan `ownsDatabase = true`.
- [x] Tambahkan `iosMain/MainViewController.kt`:
      `fun MainViewController(container: AppContainer) = ComposeUIViewController { ... }`
      (sudah ada sejak Tahap 0–2; shell-nya kini `IosAppRoot`).
- [x] Buat `iosApp/ShopYoo.xcodeproj` dengan `App.swift`
      (`UIViewControllerRepresentable`), `Info.plist`, dan build phase yang
      memanggil `./gradlew :feature:order:embedAndSignAppleFrameworkForXcode`
      (atau task framework yang disepakati). Bukti 2026-12-31: proyek
      di-generate `xcodegen` dari `iosApp/project.yml`; `ShopYooApp.swift`
      memakai `ComposeView: UIViewControllerRepresentable`; build phase
      memanggil `:shared:embedAndSignAppleFrameworkForXcode` dan
      `tools/ios-build/build-report-ffi.sh`.
- [x] Atur deployment target iOS (pilih dan catat setelah verifikasi CMP;
      jangan mengarang minimum), bundle id, orientasi, nama aplikasi, dan
      launch screen. Bukti 2026-12-31: minimum **iOS 16.0** (dipilih karena
      CMP 1.11 menargetkan 15+ dan simulator yang diuji 26.5; belum diuji di
      iOS 16 fisik), bundle id `id.warung.monitor`, nama tampilan "Invois",
      orientasi portrait+landscape (iPad juga upside-down), dan
      `UILaunchScreen` kosong.
- [ ] Buat `Assets.xcassets/AppIcon.appiconset` 1024×1024 opaque; cek tidak
      ada alpha/transparansi.
- [x] Samakan sumber versi dengan `android/version.properties` (lihat §7).
      Bukti 2026-12-31: `tools/ios-build/sync-version.sh` menyalin
      `versionName`/`versionCode` ke `iosApp/project.yml` lalu me-regenerate
      proyek lewat `xcodegen` (fallback menulis `pbxproj` bila `xcodegen`
      tidak ada); `--check` dipasang sebagai build phase "Check version
      parity", jadi build dengan versi basi gagal sebelum kompilasi.

Gate: aplikasi iOS terbuka di simulator, semua layar bisa dinavigasi, data
tersimpan setelah relaunch, ikon tampil benar.

### Tahap 5 — Kapabilitas platform iOS (4–7 hari)

- [x] Pisahkan layout/word-wrap struk ke `commonMain`; implementasikan
      `ReceiptRenderer` iOS dengan CoreGraphics/`UIGraphicsImageRenderer`
      (font monospace, logo, warna `#F8F8F6`, lebar yang sama). Bukti:
      `ReceiptSpec` + `IosReceiptRendererTest` (2026-12-31).
- [x] Implementasikan share PNG lewat `UIActivityViewController`; pastikan
      nama file dan MIME benar. Bukti: `IosOrderPlatformUi` menulis
      `struk-<id>.png` di `tmp/`, fallback teks bila render gagal.
- [x] Implementasikan logo picker (PHPicker + UIImagePicker, downscale,
      koreksi orientasi EXIF) dan penyimpanan PNG BLOB. Bukti:
      `IosLogoPicker` + `IosLogoImage` + `IosLogoImageTest` (2026-12-31).
- [x] Implementasikan pemilih kontak (`CNContactPickerViewController`) atau
      fallback input manual; normalisasi nomor ke `62...` sama seperti
      Android. Bukti: `IosOrderPickers` + `IosContactMappingTest` (2026-12-31).
- [x] Implementasikan import/export dokumen (`UIDocumentPickerViewController`
      + path temp) dan sesuaikan Rust FFI: tambahkan **export berbasis path**
      atau file handle KMP; Android tetap memakai SAF fd. Bukti:
      `shop_yoo_export_preview` + `exportToPath` (2026-12-31); impor tetap
      `UIDocumentPickerViewController`; ekspor menulis ke `tmp/`, lalu
      `UIDocumentPickerViewController(forExporting:asCopy:)` membuka pemilih
      lokasi dan menghapus salinan `tmp/` setelah selesai/batal.
- [x] Tambahkan `Info.plist` usage description yang benar (Photos/Camera/
      Contacts hanya bila fitur memakainya), permission ditolak harus
      menghasilkan pesan jelas tanpa crash. Bukti: hanya
      `NSCameraUsageDescription` yang ditambahkan; galeri/kontak memakai
      picker out-of-process sehingga tidak butuh izin.
- [x] Ganti Toast Android dengan snackbar/alert iOS. Bukti 2026-12-31:
      `showMessage` iOS memakai toast overlay non-blocking (`IosToast.kt`,
      fade 1,8 dtk) untuk konfirmasi seperti "Pesanan disimpan"; alert tetap
      dipakai untuk pesan yang butuh perhatian ("belum tersedia"). Hitungan
      posisi (`toastLayout`) diuji headless 3 kasus.

Gate: share struk PNG ke WhatsApp/aktivitas lain; pilih kontak; pilih logo
galeri/kamera; export JSONL/CSV lalu import ulang dengan hasil sama; semua
skenario batal/izin ditolak aman.

### Tahap 6 — Rust laporan dan transfer di iOS (3–5 hari)

- [x] Buat crate baru `rust-core/report-ffi` yang hanya mengekspor
      `report-engine` lewat UniFFI (tanpa `ai-engine`, `stream-engine`,
      `spatial-engine`). Alternatif: feature `report` di `core-ffi`. Bukti
      2026-12-31: `cargo tree -p report-ffi -e normal --depth 1` hanya
      memuat `report-engine`, `serde`, `serde_json`, `thiserror`, `uniffi`
      0.32.2; `cargo build -p report-ffi --release` hijau. Bindings Swift
      dibuat dari crate ini, sementara `core-ffi` tetap Android-only.
- [x] Build staticlib untuk `aarch64-apple-ios` (device) dan
      `aarch64-apple-ios-sim` (simulator), lalu gabungkan menjadi
      `ReportFFI.xcframework` (`xcodebuild -create-xcframework`). Bukti
      2026-12-31: `tools/ios-build/build-report-ffi-xcframework.sh` menghasilkan
      `iosApp/build/ReportFFI/ReportFFI.xcframework` dengan slice `ios-arm64`
      dan `ios-arm64-simulator`; aplikasi tetap menautkan staticlib lewat build
      phase, xcframework dipakai untuk archive/distribusi.
- [x] Generate binding Swift dengan `uniffi-bindgen` 0.32.2, masukkan ke
      target Xcode, dan hubungkan framework ke `iosApp`. Bukti 2026-12-31:
      `Generated/ReportFFI/report_ffi.swift` adalah hasil generator (target
      `ShopYoo` mengompilasinya bersama shell), `uniffi-bindgen` dijalankan
      lewat `tools/ios-build/generate-bindings.sh`; jalankan ulang setiap
      `report-ffi` berubah. Binding yang ter-commit ternyata tertinggal dua
      baris komentar dari sumber Rust dan diperbarui di task ini.
- [x] Implementasikan `ReportEngine`/`TransferEngine` iOS di `iosMain`;
      versi sekarang memakai ABI C tetap + JSON di `report-ffi` (bukan binding
      Swift) karena Kotlin/Native tidak bisa membaca `RustBuffer` UniFFI.
      Pesan gagal sama dengan Android dan cancel token dihormati (2026-12-31).
- [x] Uji paritas: pakai DB fixture yang sama (skema 19, sesuai
      `MonitorDatabase.VERSION`) di Android dan iOS, bandingkan hasil
      `summarizeFromDb`/`summarizeFromDbBounds` (transaksi, produk, total
      harian) dan hasil export JSONL/CSV. Bukti 2026-12-31:
      `testdata/parity/room19_parity.sql` di-seed oleh
      `report-ffi/tests/report_parity.rs` (jalur engine = Android vs C ABI =
      iOS; angka emas, pembelian, saran harga, dan byte JSONL/CSV identik)
      dan `IosReportParityTest` (simulator, angka emas yang sama). Fixture
      Kotlin dihasilkan dari SQL yang sama saat build, jadi kedua sisi tidak
      bisa memakai salinan yang berbeda.
- [x] Pastikan guard `MIN_SCHEMA`/`MAX_SCHEMA` di `report-engine` tetap
      sinkron dengan `MonitorDatabase.VERSION`. Bukti 2026-12-31:
      `report-engine/tests/hard.rs::max_schema_matches_the_room_version`
      membaca `MonitorDatabase.kt` dan membandingkannya dengan `MAX_SCHEMA`
      (19); test hijau, jadi menaikkan Room tanpa menaikkan `db.rs` gagal di
      `cargo test`.

Gate: angka laporan Android = iOS untuk fixture yang sama; export/import
round-trip lulus; build Rust iOS masuk Xcode tanpa error.

### Tahap 7 — Test, paritas, dan QA (4–6 hari)

- [~] Pindahkan test murni ke `commonTest`; pertahankan test
      Robolectric/Compose Android. Bukti 2026-12-31 (sebagian): enam file
      murni dipindah dan kini ikut berjalan di simulator —
      `ReportRangeCapTest`, `ReportExportFormatTest`,
      `ReportPeriodStateSaverTest`, `ReportTransferStateTest`,
      `StoreSettingsAutosaveTest`, dan `UserMessageTest` (10 dari 12 kasusnya;
      dua kasus `LinkageError` tetap di `UserMessageLinkageTest` karena tipe
      itu tidak ada di Kotlin/Native). Suite Robolectric/Compose tetap di
      `androidUnitTest` karena butuh `Context` dan Compose test rule.
      `ReportLoadTest`, `OrderPagerTest`, dan `DateTimeMigrationDifferentialTest`
      belum dipindah: masih memakai `org.junit`.
- [x] Tambahkan test iOS simulator untuk migration, domain, report, dan
      receipt layout. Bukti 2026-12-31: migration —
      `MonitorDatabaseIosTest` (Room v1 → v19, data bertahan, WAL);
      domain — 20 file `commonTest` (termasuk enam yang baru dipindah dari
      `androidUnitTest`); report — `IosReportEngineTest`,
      `IosReportParityTest`, `IosReportPerformanceTest`; receipt —
      `IosReceiptRendererTest` + `ReceiptWrapTest` (layout dipakai bersama).
- [~] Tambahkan XCUITest smoke: buat order, pilih tanggal (termasuk masa
      depan), simpan, buka riwayat, buka laporan, export/import. Bukti
      2026-12-31 (sebagian): `ShopYooUITests/OrderShellSmokeTests` meluncurkan
      aplikasi langsung ke Home (`-shopYooStartScreen Orders`), menekan
      "buat pesanan", memastikan form terbuka (tombol "Tagih tanpa katalog"
      atau "Simpan + Bagikan"), lalu kembali ke Home. Langkah tanggal, simpan,
      riwayat, laporan, dan export/import belum ada di XCUITest; logikanya
      sudah diuji di test Kotlin.
- [ ] Uji manual: mode gelap/terang, WITA/WIB/WIT, format bulan Indonesia,
      teks panjang/wrap, order lama diedit tanpa menggeser tanggal, katalog
      besar, data besar, rotasi/perangkat kecil, offline.
- [x] Uji kinerja awal (startup, buka DB, laporan 1 tahun) dan bandingkan
      dengan Android; catat angka apa adanya. Bukti 2026-12-31 (simulator
      iPhone 17 Pro, debug Kotlin, release Rust): `IosReportPerformanceTest`
      menanam 2 976 order (2 baris/order) lalu mengukur seed 2 586 ms, buka
      ulang + baca semua order 0 ms, dan laporan setahun 48 ms untuk 2 976
      order. Host `report-engine` pada data setara: 0,01 dtk, 358 ribu
      order/dtk, puncak 0,36 MB. Angka simulator bukan patokan perangkat;
      yang dijaga test: laporan setahun < 30 dtk (menangkap FFI per baris).
- [x] Regression penuh gate Android. Bukti 2026-12-31 (lokal, setelah
      container dan pemindahan test): `:app:testDebugUnitTest` 425,
      `:core:database:testDebugUnitTest` 88, `:feature:order:testDebugUnitTest`
      517 — semuanya 0 gagal; `:app:lintDebug` **0 error, 47 warning** (semua
      versi dependensi yang sengaja dipin); `:app:assembleDebug` menghasilkan
      APK. Rust: `cargo fmt --check` bersih,
      `clippy -p report-engine -p report-ffi --all-targets -D warnings`
      bersih, `cargo test -p report-engine -p report-ffi` 101 test lulus.

Gate: checklist QA lulus; tidak ada bug P0/P1; test Android dan iOS hijau.

### Tahap 8 — CI macOS dan kebijakan versi (2–4 hari)

- [x] Tambah `.github/workflows/ios.yml` (manual dispatch + PR check) di
      runner macOS dengan Xcode yang mendukung project; bila image hosted
      belum memuat Xcode 27, pakai self-hosted Mac. Bukti 2026-12-31: job
      `test` di `macos-15`, dipicu dispatch dan PR yang menyentuh `iosApp/`,
      `android/`, `rust-core/report-*`, atau `tools/ios-build/`;
      `actionlint` bersih.
- [x] Langkah CI: checkout, JDK 17, Rust 1.96 + target iOS, cache Cargo/
      Gradle, `xcodegen`, lalu `xcodebuild` untuk simulator test. Bukti
      2026-12-31: `tools/ios-build/ci-test.sh` memilih simulator iPhone lewat
      UDID (nama berbeda antar image), menjalankan `sync-version.sh --check`
      lebih dulu, dan mengunggah `ShopYooTests.xcresult`; dijalankan lokal
      dengan hasil 12 test, 0 gagal. `archive`/export IPA tetap terbuka
      (menunggu signing).
- [ ] Simpan signing iOS di GitHub Secrets: sertifikat `.p12` base64 +
      password, provisioning profile base64, Apple Team ID, dan App Store
      Connect API key. Jangan commit file signing.
- [x] Sinkronkan versi: `android/version.properties` menjadi sumber tunggal;
      `CFBundleShortVersionString = versionName`,
      `CFBundleVersion = versionCode` (atau build number monoton yang
      dijamin naik). Setiap build iOS/Android wajib menaikkan keduanya
      (AGENTS §4 butir 19). Bukti 2026-12-31: `tools/ios-build/sync-version.sh`
      + build phase "Check version parity"; iOS kini `0.2.72 (78)` sama
      dengan `version.properties`.
- [ ] Tambahkan langkah cleanup material signing di CI (`if: always()`).

Gate: job Android dan iOS hijau di CI; archive simulator/device berhasil;
versi Android dan iOS sama; tidak ada secret bocor di log/artifact.

### Tahap 9 — TestFlight dan rilis pertama (2–4 hari + review Apple)

- [ ] Daftarkan App ID/bundle id dan aktifkan kapabilitas yang diperlukan di
      Apple Developer/App Store Connect.
- [ ] Siapkan signing distribution + provisioning profile; archive dan
      upload ke TestFlight.
- [ ] Isi metadata App Store: nama, deskripsi, kategori, screenshot
      (iPhone 6.7"/6.1", iPad bila didukung), kebijakan privasi, dukungan,
      usia, export compliance.
- [x] Isi `PrivacyInfo.xcprivacy` dengan jujur (data lokal; tidak ada
      analytics/tracking; kontak/foto hanya bila dipakai). Bukti 2026-12-31:
      `iosApp/ShopYoo/PrivacyInfo.xcprivacy` menyatakan `NSPrivacyTracking =
      false`, tanpa tipe data terkumpul, dan satu API beralasan
      (`UserDefaults` `CA92.1` untuk id perangkat + layar terakhir);
      `plutil -lint` OK dan file ikut target (4 rujukan di `pbxproj`).
- [ ] Uji build TestFlight di perangkat fisik: order, laporan, share PNG,
      export/import, dark/light, tanggal.
- [ ] Catat batasan iOS v1 (tanpa CCTV/sync) di catatan rilis.

Gate: build TestFlight terpasang dan alur inti lulus di perangkat; siap
submit App Store bila diminta.

### Tahap 10 — Opsional: kamera/CCTV di iOS (di luar v1, estimasi 3–6 minggu)

Jangan mulai sebelum order/report iOS stabil. Prasyarat:

- [ ] `stream-engine`, `spatial-engine`, `ai-engine` bisa dikompilasi untuk
      iOS (Core ML atau `ort` Rust) dan `core-ffi` dipecah per fitur.
- [ ] Pilih transport RTSP/HLS yang didukung iOS; tangani background/foreground
      service sesuai aturan Apple.
- [ ] Verifikasi ulang kontrak event dan schema `table_logs`/`outbox`.
- [ ] UI kamera/mapping memakai CMP atau native; uji di perangkat nyata.

Gate: fitur CCTV iOS tidak mengubah kontrak Android/Rust dan tidak
menurunkan kualitas order/report.

## 7. Versi, signing, dan rahasia

| Aspek | Android | iOS |
| --- | --- | --- |
| Identitas | `applicationId id.warung.monitor` | `id.warung.monitor` (pendaftaran App ID di Tahap 9) |
| Sumber versi | `android/version.properties` (auto-bump per build) | `CFBundleShortVersionString` = `versionName`; `CFBundleVersion` = `versionCode` (disamakan manual di Tahap 0; sinkronisasi otomatis di Tahap 8) |
| Signing lokal | `android/keystore.properties` (git-ignored) | Xcode automatic signing / Development Team |
| Signing CI | `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD` | `IOS_CERT_P12_BASE64`, `IOS_CERT_PASSWORD`, `IOS_PROVISIONING_PROFILE_BASE64`, `IOS_TEAM_ID`, App Store Connect API key |
| Aturan | Jangan commit keystore/secret | Jangan commit `.p12`, profile, atau API key; keystore Android tidak bisa/dipakai untuk iOS |

Kebijakan versi: setiap build APK/AAB **dan** build iOS wajib menaikkan versi
keduanya (AGENTS §4 butir 19). Build iOS tidak boleh mempertahankan
`CFBundleVersion` dari build sebelumnya; Apple juga menolak upload dengan
build number yang sudah dipakai.

Alurnya: `android/version.properties` adalah satu-satunya sumber. Setelah
Gradle menaikkannya, jalankan `tools/ios-build/sync-version.sh` (atau biarkan
build phase "Check version parity" menolak build sampai skrip dijalankan).
`--check` cocok untuk CI karena keluar dengan kode 1 tanpa menulis apa pun.

## 8. Risiko dan mitigasi

| Risiko | Dampak | Mitigasi |
| --- | --- | --- |
| CMP 1.13.0/Navigation 2.10.0 stable menuntut Kotlin 2.4.20; CMP 1.12.2 menuntut compileSdk 37/AGP 9.1 | Build iOS/Android tidak cocok | Dipin ke CMP 1.11.1 dan Navigation `2.10.0-beta01`; tinjau ulang saat Kotlin, AGP, dan compileSdk dinaikkan |
| Warning linker libicu (objek 18.5 vs deployment target 16.0) | Berisiko saat rilis perangkat | Uji di perangkat nyata; naikkan deployment target bila diperlukan; tinjau versi CMP |
| Migrasi Room KMP berbeda dari `SupportSQLiteDatabase` | Data/migrasi rusak | Port 17 migrasi + test 1..17 di dua platform; jangan pakai destructive migration |
| Rust membaca DB Room iOS saat WAL/busy | Laporan gagal/timeout | `busy_timeout`, buka read-only, test DB nyata di simulator; tidak menulis dari Rust |
| `java.time`/locale Indonesia berbeda hasil | Tanggal/laporan selisih | Satu helper format di `commonMain`; test bulan Indonesia dan WITA/WIB/WIT |
| Renderer struk Android vs CoreGraphics berbeda | Share PNG terlihat beda | Pisahkan layout ke commonMain; golden test teks/ukuran; QA visual |
| API export Rust memakai file descriptor Android | Export iOS tidak bisa | Tambah export berbasis path/file KMP; Android tetap wrapper SAF |
| Kontak/permission iOS berbeda | Fitur pelanggan hilang | `CNContactPickerViewController` + fallback manual; uji izin ditolak |
| `core-ffi` menarik ONNX/RTSP ke iOS | Binary besar/gagal compile | Crate `report-ffi` ramping atau feature gate; build XCFramework khusus |
| Apple Developer/TestFlight lambat | Rilis tertunda | Daftar akun dan App ID di Tahap 0; CI signing disiapkan paralel |
| App Review menolak (privacy/icon/metadata) | Rilis ditunda | `PrivacyInfo.xcprivacy`, usage description jujur, ikon 1024 opaque, catatan review yang jelas |
| CI macOS mahal/tidak tersedia | Build otomatis terhambat | Cache Cargo/Gradle; fallback self-hosted Mac; release manual bila perlu |
| Modul Android CCTV ikut berubah | Regression Android | Batas modul ketat; gate Android di setiap tahap; tidak memindahkan kode CCTV |

## 9. Definition of Done iOS v1

1. `xcodebuild` untuk simulator iOS sukses dari repo bersih, dan
   `./gradlew :app:assembleDebug` Android tetap hijau.
2. Aplikasi iOS berjalan di simulator dan perangkat fisik (atau TestFlight)
   dengan alur inti: Home, buat order, pilih tanggal termasuk masa depan,
   simpan, edit, riwayat, pengaturan toko/logo, katalog, pembayaran, laporan.
3. Laporan dan export/import di iOS memakai Rust `report-engine` dan
   menghasilkan angka yang sama dengan Android untuk fixture yang sama.
4. Share struk PNG, pilih kontak, pilih logo, export/import file bekerja di
   iOS; batal/izin ditolak tidak menyebabkan crash.
5. Migrasi Room 1..17 lulus di Android dan iOS; `PRAGMA user_version = 17`.
6. Tidak ada kode `android.*`/`java.*` di source set `commonMain`.
7. CI Android dan iOS hijau; versi `versionName`/`versionCode` Android dan
   iOS sama dan naik setiap build; tidak ada secret di repo/artifact.
8. Build TestFlight (atau archive IPA) tersedia dan lolos smoke test di
   perangkat; batasan iOS v1 (tanpa CCTV/sync) terdokumentasi.

## 10. Estimasi dan urutan eksekusi

| Milestone | Tahap | Estimasi | Hasil minimum |
| --- | --- | --- | --- |
| M0 | 0 | Selesai 2026-12-26 | Keputusan CMP/SwiftUI + versi terpin + spike simulator |
| M1 | 1 | Selesai 2026-12-27 | Domain & test bersama jalan di iOS |
| M2 | 2 | 4–7 hari | Room KMP + migrasi 1..17 lulus dua platform |
| M3 | 3 | 5–8 hari | UI order tampil di simulator dengan stub platform |
| M4 | 4 | 2–4 hari | App iOS utuh + Xcode shell + ikon |
| M5 | 5 | 4–7 hari | Share/kontak/logo/file/export-import berfungsi |
| M6 | 6 | 3–5 hari | Rust report/transfer iOS + paritas angka |
| M7 | 7 | 4–6 hari | QA, test, parity, regression |
| M8 | 8 | 2–4 hari | CI macOS + versioning |
| M9 | 9 | 2–4 hari (+ review) | TestFlight/rilis pertama |
| Total v1 | 0–9 | **±6–8 minggu** (1 developer) | Buildable → feature parity → TestFlight |

Jalur cepat untuk sekadar **bisa build dan tampil di simulator** (Tahap 0–4):
sekitar **2–3 minggu**. Untuk **siap dipakai internal/TestFlight** (Tahap
0–9): sekitar **6–8 minggu** di luar waktu review Apple. Tahap 10 (CCTV)
adalah proyek terpisah dan tidak dihitung.

## 11. Keputusan yang dibutuhkan dari pemilik produk

1. Akun Apple Developer/team ID dan apakah rilis lewat TestFlight/App Store
   atau hanya internal/ad-hoc.
2. Bundle id final (`id.warung.monitor` atau varian).
3. Versi iOS minimum yang boleh dikorbankan (usul: pilih setelah cek CMP;
   jangan mengarang).
4. Apakah iPad perlu didukung sejak v1 atau iPhone saja.
5. Apakah pemilih kontak iOS wajib, atau daftar pelanggan tersimpan + input
   manual sudah cukup.
6. Apakah data Android perlu dipindahkan ke iOS lewat export/import JSONL
   (tidak ada sync otomatis di v1).
7. Apakah fitur CCTV/kamera pernah direncanakan di iOS (menentukan apakah
   Tahap 10 dibuka).
8. Apakah perlu dukungan tema mengikuti sistem iOS atau tetap default gelap
   seperti Android.

## 12. Referensi resmi dan kesiapan mesin

- Kotlin Multiplatform: <https://kotlinlang.org/docs/multiplatform.html>
- Compose Multiplatform: <https://www.jetbrains.com/compose-multiplatform/>
- Integrasi iOS + Xcode:
  <https://kotlinlang.org/docs/multiplatform-ios-integration-overview.html>
- Room KMP: <https://developer.android.com/kotlin/multiplatform/room>
- DataStore KMP: <https://developer.android.com/kotlin/multiplatform/datastore>
- Navigation KMP: <https://developer.android.com/jetpack/androidx/releases/navigation>
- UniFFI: <https://mozilla.github.io/uniffi-rs/>
- Apple App Store Connect / TestFlight:
  <https://developer.apple.com/testflight/>

Kesiapan mesin ini (sudah diverifikasi 2026-12-26): Xcode 27.0, Swift 6.4,
simulator iOS 26.5, Rust 1.96.0, target Rust iOS terpasang, XcodeGen 2.49.1,
JDK 17 di `/opt/homebrew/opt/openjdk@17`. Sudah ada di repo: `android/shared`
(spike KMP), `iosApp` (project XcodeGen + shell SwiftUI), `rust-core/report-ffi`,
dan `tools/ios-build/build-report-ffi.sh`. Yang belum: akun/signing Apple,
AppIcon 1024, `PrivacyInfo.xcprivacy`, dan workflow CI macOS.

Perintah verifikasi ulang Tahap 0:

```bash
rustup target add aarch64-apple-ios aarch64-apple-ios-sim
xcodebuild -version
xcrun simctl list devices available | grep -i iphone
cd android && JAVA_HOME=/opt/homebrew/opt/openjdk@17 PATH=/opt/homebrew/opt/openjdk@17/bin:$PATH ./gradlew --version
```

Jangan menaruh kredensial Apple, file `.p12`, provisioning profile, atau API
key di repo. Semua itu hanya boleh masuk GitHub Secrets atau keychain lokal.
