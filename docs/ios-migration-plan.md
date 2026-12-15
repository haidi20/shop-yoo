# Rencana migrasi shop-yoo ke iOS

Status dokumen: **rencana**. Tujuan: satu project yang menghasilkan APK
Android dan aplikasi iOS dari sumber yang sama, sampai build iOS pertama
berhasil dipasang di simulator dan perangkat.

Acuan arah produk: [`mvp-order-struk.md`](mvp-order-struk.md). Acuan Android:
[`android-app-plan.md`](android-app-plan.md), [`release.md`](release.md).

## 1. Ringkasan keputusan

| Keputusan | Pilihan | Alasan |
| --- | --- | --- |
| Strategi kode | Kotlin Multiplatform (KMP) dengan Compose Multiplatform (CMP) | Kode Kotlin dan UI Compose dipakai ulang, satu sumber untuk dua target |
| UI iOS | Compose Multiplatform di dalam `UIViewController` | Layar yang sudah jadi tidak perlu ditulis ulang di SwiftUI |
| Navigasi | Back stack Compose sendiri | Tidak bergantung pada Activity Android; tombol back iOS dipetakan ke back stack |
| Database | Room KMP dengan driver SQLite | Skema dan migrasi yang sudah ada dipakai di kedua target |
| DI | Manual composition root di `commonMain`; Hilt tetap Android-only | Hilt tidak mendukung iOS; logic tidak boleh bergantung pada Hilt |
| Preferensi | DataStore KMP | API yang sama di Android dan iOS |
| Engine kamera/AI | Tahap akhir, khusus Android | Media3 RTSP, JNI, dan ONNX Android tidak ada padanannya di iOS |
| Kontak pelanggan | Daftar pelanggan tersimpan + input manual di iOS | Pemilih kontak sistem berbeda di tiap platform |
| Bagikan struk | Intent Android; `UIActivityViewController` di iOS | Berbagi adalah API sistem |
| Sinkronisasi server | Ktor + WorkManager di Android; scheduler sendiri di iOS | WorkManager tidak ada di iOS |
| CI iOS | Runner macOS dengan Xcode | Build dan tanda tangan iOS wajib di macOS |

Versi acuan saat dokumen ini ditulis: Kotlin 2.3.21, AGP 8.13.2, KSP 2.3.14,
Compose BOM 2025.06.01, Room 2.8.5, Coroutines 1.10.2, Serialization 1.9.0,
Ktor 3.5.2, minSdk 29. Versi Compose Multiplatform, Lifecycle, Navigation, dan
DataStore KMP dipilih saat migrasi dengan membaca dokumentasi resmi terbaru;
jangan mengarang nomornya.

## 2. Kondisi saat ini

- `android/` berisi 13 modul Gradle: `app` dan `core:*`, `feature:*`.
- UI memakai `androidx.compose` (Jetpack Compose), Material 3, dan
  `material-icons-*`.
- Room 2.8.5 + KSP, DataStore Preferences, WorkManager 2.12.0, Hilt 2.58.
- `libcore_ffi.so` dibangun Rust dengan `cargo-ndk` untuk tiga ABI Android,
  lalu dibungkus JNI/CMake di `app/src/main/cpp`.
- Media3 1.9.4 untuk preview RTSP; ONNX Runtime Android untuk inferensi.
- Seluruh build dan test memakai Gradle di Windows dengan Android SDK.
- Tidak ada target iOS, Swift, atau Kotlin Multiplatform sama sekali.

## 3. Prinsip migrasi

1. **Android tetap hijau di setiap tahap.** Setiap perubahan harus lulus gate
   Android yang ada sebelum lanjut.
2. **Pindahkan kode, bukan tulis ulang.** Domain dan data dipindah apa adanya;
   hanya dependensi platform yang diganti.
3. **Satu concern per commit.** Ikuti aturan repo: satu task = satu commit
   lewat `gitpush`.
4. **Tiada angka tanpa bukti.** Setiap tahap punya gate yang bisa dijalankan;
   tahap yang belum bisa diverifikasi ditulis "belum diverifikasi".
5. **Jangan alienasi Android.** `expect/actual` dipakai hanya untuk API yang
   benar-benar berbeda; sisanya tetap di `commonMain`.

## 4. Arsitektur target

```text
shop-yoo/
  shared/                      # KMP, plugin multiplatform
    src/
      commonMain/kotlin/       # domain, data, UI, navigasi
        domain/                # model, state, perhitungan total, format struk
        data/                  # Room KMP, DAO, repository, renderer struk
        ui/                    # layar Compose + tema
        platform/              # expect: share, contacts, files, notifications
      androidMain/kotlin/      # actual Android + Hilt + WorkManager + engine
      iosMain/kotlin/          # actual iOS + UIActivityViewController + scheduler
  android/                     # modul Android yang tersisa (app shell, engine)
  iosApp/                      # Xcode project tipis
    iosApp/
      App.swift                # UIViewController dari ComposeUIViewController
      Info.plist
  rust-core/                   # tetap; tambah target iOS nanti
```

Batas modul:

- `shared` tidak boleh mengimpor `android.*` di `commonMain`.
- Kode Android-only (kamera, JNI, ONNX, WorkManager, Hilt) tinggal di
  `android/`.
- `iosApp` hanya berisi titik masuk Swift dan konfigurasi Xcode.

## 5. Pemetaan dependensi

| Sekarang (Android) | Target KMP | Catatan |
| --- | --- | --- |
| `androidx.compose.*` (BOM) | `org.jetbrains.compose` + material3 CMP | Material 3 ikut ekosistem CMP |
| `material-icons-core/extended` | ikon CMP atau aset vektor | Cek ketersediaan ikon saat migrasi |
| `androidx.activity:activity-compose` | tetap di `androidMain` | Hanya untuk entry Activity |
| `androidx.lifecycle:*` | lifecycle multiplatform (Compose) | Untuk `ViewModel`/`collectAsStateWithLifecycle` |
| Room 2.8.5 + KSP | Room KMP + SQLite driver per target | Skema dan migrasi dipakai bersama |
| DataStore Preferences | DataStore multiplatform | Path file beda per platform |
| WorkManager + Hilt Work | scheduler `expect/actual` | Android tetap WorkManager; iOS `BGTaskScheduler`/timer saat aktif |
| Hilt | manual DI di `commonMain`; Hilt di `androidMain` | Hilt tidak mendukung iOS |
| Media3 RTSP | tidak dimigrasi | Fitur kamera tetap Android |
| ONNX Runtime Android | tidak dimigrasi | Inferensi tetap Android; iOS nanti `ort` Rust atau Core ML |
| JNI/CMake `decoder_jni` | tidak dimigrasi | Bagian engine Android |
| JUnit4 + Robolectric | `kotlin.test` di `commonTest`; Robolectric tetap Android | Robolectric tidak bisa mengukur teks nyata |

Pustaka KMP yang perlu ditambah ke `libs.versions.toml`: plugin
`kotlin("multiplatform")`, plugin Compose Multiplatform, Compose Multiplatform,
Lifecycle Compose KMP, Navigation Compose KMP, DataStore KMP, Room KMP, dan
`kotlinx-coroutines-test` di `commonTest`.

## 6. Tahapan

### Tahap 0 - Prasyarat dan baseline (tanpa kode)

- [ ] Catat baseline Android hari ini: semua gate Kotlin hijau, daftar test
      per modul, dan ukuran APK per ABI.
- [ ] Siapkan Mac (Apple Silicon direkomendasikan) dengan Xcode versi stabil
      terbaru yang didukung, JDK 17, dan CocoaPods.
- [ ] Daftarkan Apple Developer team untuk build di perangkat fisik.
- [ ] Buat `docs/ios-migration-log.md` untuk catatan progres (dibuat saat
      tahap ini mulai).

Gate: baseline tercatat; Mac bisa membuka simulator.

### Tahap 1 - Scaffold KMP di dalam repo

- [ ] Buat modul `shared` dengan plugin `kotlin("multiplatform")`.
- [ ] Target: `androidTarget()`, `iosArm64()`, `iosSimulatorArm64()`, dan
      `iosX64()` bila simulator Intel masih dipakai.
- [ ] Tambahkan hierarki source set default: `commonMain`, `androidMain`,
      `iosMain`, `commonTest`.
- [ ] Tambahkan plugin Compose Multiplatform pada `shared`.
- [ ] Android tetap build: `:app:assembleDebug` hijau.

Gate: `:shared:allTests` (di Mac) dan `:app:assembleDebug` (Windows) hijau.

### Tahap 2 - Domain ke `commonMain`

- [ ] Pindah `feature/order/domain/*` (OrderState, StoreSettings,
      OrderShare, HistoryFilter, HomeStats, PaymentMethod, TimeZoneSetting,
      UtcStorage) ke `shared/commonMain`.
- [ ] Ganti `java.time` dengan `kotlinx-datetime` di `commonMain`
      (`Instant`, `LocalDate`, `TimeZone`), atau tetap `java.time` di
      `androidMain` dan `expect/actual` untuk iOS.
- [ ] Pindah test domain ke `commonTest` dengan `kotlin.test`.
- [ ] Android tetap memakai kode yang sama dari `shared`.

Gate: `OrderStateTest`, `StoreSettingsTest`, `HomeStatsTest`,
`TimeZoneSettingTest`, `OrderMathTamperTest` hijau di `commonTest`, dan
`:app:testDebugUnitTest` tetap hijau.

### Tahap 3 - UI ke Compose Multiplatform

- [ ] Ganti import `androidx.compose.*` dengan `org.jetbrains.compose.*`
      untuk UI di `shared`.
- [ ] Pindah layar order: `OrdersScreen`, `HomeOrdersScreen`,
      `OrderHistoryScreen`, `CatalogScreen`, `StoreSettingsScreen`,
      `PaymentMethodsScreen`, `StoreLogoScreen`, komponen, dan
      `OrderColors`.
- [ ] Ganti `Icons.Filled/Outlined` ke ikon yang tersedia di CMP, atau
      `painterResource` aset vektor.
- [ ] Ganti `rememberSaveable` dengan versi CMP bila tersedia; bila tidak,
      `remember` + `Saver` manual.
- [ ] Pemilih logo toko lewat `expect pickImage()`: Android
      `ActivityResultContracts`, iOS `PHPickerViewController`.

Gate: layar order tampil di Android lewat modul `shared`; test Compose
Android (`createComposeRule`) tetap hijau.

### Tahap 4 - Entry point iOS dan Xcode

- [ ] Tambahkan `shared/src/iosMain/.../MainViewController.kt`:
      `fun MainViewController() = ComposeUIViewController { App() }`.
- [ ] Buat `iosApp/iosApp.xcodeproj` dengan target aplikasi SwiftUI tipis:
      `App.swift` membungkus `MainViewController` lewat
      `UIViewControllerRepresentable`.
- [ ] Tambahkan run script build phase yang memanggil
      `./gradlew :shared:embedAndSignAppleFrameworkForXcode`.
- [ ] Atur bundle id (`id.warung.monitor`), deployment target iOS (versi
      stabil yang didukung CMP), dan orientation.

Gate: aplikasi kosong dengan tema warung terbuka di simulator iOS.

### Tahap 5 - Database Room KMP

- [ ] Pindahkan entity, DAO, dan `MonitorDatabase` ke `commonMain`.
- [ ] Driver: `AndroidSQLiteDriver` di `androidMain`; driver SQLite Native
      di `iosMain`.
- [ ] Pindah semua migrasi `MIGRATION_*` apa adanya dan uji naik versi 1..14
      di kedua target.
- [ ] Pindah `RoomOrderRepository`, `OrderMapper`, `CatalogRepository`, dan
      `StoreSettingsDao` ke `commonMain`.

Gate: `MonitorDatabaseMigrationTest` jalan di Android dan simulator iOS;
data pesanan tetap terbaca setelah reopen.

### Tahap 5.5 - Navigasi

- [ ] Ganti navigasi berbasis Activity/Intent dengan back stack Compose di
      `commonMain` (Navigation 3 KMP atau sealed route sederhana).
- [ ] Petakan tombol back Android (`BackHandler`) dan back iOS ke back stack
      yang sama.

Gate: semua layar order bisa dibuka dan ditutup di kedua platform tanpa
kehilangan state.

### Tahap 6 - Preferensi dan DI

- [ ] Pindah `StoreSettingsAutosave` dan preferensi lain ke DataStore KMP.
- [ ] Buat composition root `commonMain` (`AppContainer`) yang membuat
      database, repository, dan settings store.
- [ ] Android memasukkan `AppContainer` dari Hilt; iOS membuatnya di
      `App.swift`.
- [ ] Pastikan autosave debounce tidak mengembalikan cursor ke posisi lama
      (regresi kursor yang sudah pernah diperbaiki).

Gate: pengaturan toko tersimpan dan terbaca ulang di kedua platform.

### Tahap 7 - Kapabilitas platform dengan `expect/actual`

| Fungsi | Android (`androidMain`) | iOS (`iosMain`) |
| --- | --- | --- |
| `shareReceipt(uri)` | `Intent.ACTION_SEND` + FileProvider | `UIActivityViewController` |
| `pickImage()` | `ActivityResultContracts.PickVisualMedia` | `PHPickerViewController` |
| `pickContact()` | `ActivityResultContracts.PickContact` | daftar pelanggan tersimpan + input manual |
| `saveReceiptFile()` | cache + FileProvider | dokumen aplikasi + share sheet |
| `notification()` | NotificationCompat | `UNUserNotificationCenter` |
| `backgroundSync()` | WorkManager | `BGTaskScheduler` + timer saat aktif |
| `now()` | `System.currentTimeMillis()` | `NSDate` |

Gate: struk bisa dibagikan dari iOS ke aplikasi lain, dan `ReceiptWrapTest`
(kini pure Kotlin) berjalan di `commonTest`.

### Tahap 8 - Sinkronisasi opsional

- [ ] Pindah `core:sync` (Ktor engine, DTO, backoff) ke `commonMain`.
- [ ] WorkManager hanya di `androidMain`; iOS memakai scheduler sendiri yang
      memanggil `SyncRunner` yang sama.
- [ ] DataStore endpoint/token tetap KMP; token disimpan di Keychain di iOS
      (target berikutnya: Keystore Android).

Gate: test sync (retry ladder, debounce, clamp) hijau di `commonTest`.

### Tahap 9 - Kamera, AI, dan engine (di luar target awal iOS)

Fitur kamera CCTV (Media3 RTSP, JNI, ONNX) tetap Android. Bila nanti
dibutuhkan di iOS:

- [ ] Build `rust-core` untuk `aarch64-apple-ios` dan
      `aarch64-apple-ios-sim` dengan `cargo build --target`.
- [ ] Buat binding UniFFI Swift dan framework statis.
- [ ] Pilih inferensi: `ort` Rust untuk iOS atau Core ML.

Gate: aplikasi iOS tetap berjalan penuh tanpa fitur ini; fitur kamera
ditandai "Android saja" di UI iOS.

### Tahap 10 - Test dan CI

- [ ] Pindah test murni (domain, struk, format) ke `commonTest`.
- [ ] Pertahankan test Robolectric/Compose Android di modul Android.
- [ ] Tambahkan test iOS: `ComposeUiTest` di simulator atau snapshot struk
      bila memungkinkan.
- [ ] Tambahkan workflow CI: Windows untuk Android, `macos-latest` untuk iOS
      (`xcodebuild` ke simulator).

Gate: dua job CI hijau; tidak ada test Android yang dihapus.

### Tahap 11 - Rilis iOS pertama

- [ ] Atur signing Xcode (team + provisioning profile).
- [ ] `xcodebuild -scheme iosApp -destination 'generic/platform=iOS' archive`.
- [ ] Pasang lewat TestFlight atau simulator/perangkat dengan kabel.
- [ ] Catat ukuran aplikasi, versi iOS minimum, dan daftar fitur yang ada.

Gate: aplikasi iOS bisa membuat pesanan, menyimpan ke Room, membuka riwayat,
mengubah pengaturan toko, dan membagikan struk PNG.

## 7. Risiko dan mitigasi

| Risiko | Dampak | Mitigasi |
| --- | --- | --- |
| Toolchain KMP/CMP bergerak cepat | Konfigurasi cepat usang | Ikuti dokumen resmi, pin versi di `libs.versions.toml` |
| API `androidx` terselip di UI | Build iOS gagal di `commonMain` | Gate compile per tahap; grep `androidx.` di `shared/commonMain` |
| Room migrasi berbeda di iOS | Data hilang atau crash | Jalankan `MonitorDatabaseMigrationTest` di kedua target |
| Back stack berbeda Android/iOS | Layar tidak bisa ditutup | Satu back stack di `commonMain`, back platform dipetakan |
| Kontak/berbagi beda API | Fitur hilang di iOS | `expect/actual` dengan fallback yang jelas |
| Tidak ada Mac di lingkungan kerja | Build iOS tidak bisa lokal | CI macOS; Windows hanya Android dan `commonTest` |
| Modul engine Android menarik kode ke Android | `shared` tidak bisa compile iOS | Android-only tetap di `android/`, bukan `shared` |
| Hilt mengikat ke Android | Logic bergantung DI Android | Composition root manual di `commonMain` |

## 8. Urutan eksekusi dan gate ringkas

| Tahap | Hasil | Gate | Bisa dikerjakan dari Windows? |
| --- | --- | --- | --- |
| 0 | Baseline + Mac | Simulator terbuka | Sebagian |
| 1 | Modul `shared` KMP | `:shared:allTests` | Tidak (butuh Mac) |
| 2 | Domain di `commonMain` | Test domain | Ya (compile Android) |
| 3 | UI Compose Multiplatform | Layar order tampil | Ya (Android) |
| 4 | Xcode project | Aplikasi kosong di iOS | Tidak |
| 5 | Room KMP | Migrasi 1..14 kedua target | Tidak |
| 5.5 | Navigasi back stack | Semua layar | Ya |
| 6 | DataStore + DI | Settings persist | Ya |
| 7 | `expect/actual` platform | Share struk iOS | Tidak |
| 8 | Sync KMP | Test sync | Ya |
| 9 | Engine (opsional) | Aplikasi penuh tanpa engine | Ya |
| 10 | CI dua platform | Dua job hijau | Sebagian |
| 11 | Rilis iOS pertama | Archive + instal | Tidak |

## 9. Definition of done

Migrasi dinyatakan berhasil bila:

1. `./gradlew :app:assembleDebug` dan `:app:assembleRelease` Android tetap
   hijau dengan versi yang sama.
2. `./gradlew :shared:allTests` hijau di Mac.
3. `xcodebuild` menghasilkan aplikasi iOS yang terpasang di simulator dan
   perangkat.
4. Alur order inti berjalan di iOS: pilih produk, hitung total, simpan
   pesanan, buka riwayat, ubah pengaturan toko, dan bagikan struk PNG.
5. Struk di iOS memakai tata letak yang sama (satu baris kontak, tidak
   melewati dinding separator).
6. Tidak ada kode `android.*` di `shared/commonMain`.
7. Semua tahap yang tidak bisa diverifikasi di Windows ditandai "belum
   diverifikasi" dengan bukti CI.

## 10. Referensi resmi

- Kotlin Multiplatform: https://kotlinlang.org/docs/multiplatform.html
- Compose Multiplatform: https://www.jetbrains.com/compose-multiplatform/
- Room KMP: https://developer.android.com/kotlin/multiplatform/room
- DataStore KMP: https://developer.android.com/kotlin/multiplatform/datastore
- Navigation Compose KMP: https://developer.android.com/jetpack/androidx/releases/navigation
- Integrasi iOS + Xcode: https://kotlinlang.org/docs/multiplatform-ios-integration-overview.html

