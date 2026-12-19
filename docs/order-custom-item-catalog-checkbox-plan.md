# Perencanaan UI/UX: Checkbox "Tambahkan ke Master Katalog" di Form Item Order

Status: diimplementasikan (2026-12-19). Checkbox default mati, keputusan simpan
ada di `CustomItemSave.kt`, dan test mock lulus tanpa Gradle.

## 1. Latar belakang

Di form order, "Tambah item" -> "Buat item sendiri" membuka
`CreateCustomItemSheetContent` (`OrdersScreen.kt`) dengan dua field: Nama item
dan Harga (Rp).

Saat ini menekan Simpan **selalu** menyimpan produk ke master katalog:

```kotlin
onCatalogProductSaved(customProduct)   // selalu
uiState = uiState.addCustomItem(customProduct)
```

Akibatnya item sekali pakai (mis. "Plastik", "Extra cuko", item uji coba) ikut
mengotori katalog dan sheet "Tambah item" di pesanan berikutnya. Belum ada
cara memesan item khusus tanpa menambahkannya ke katalog.

## 2. Tujuan

Tambahkan checkbox di form item sendiri untuk memilih apakah produk itu ikut
masuk ke master katalog. **Default tidak tercentang** (tidak masuk katalog),
agar katalog tetap bersih dan perilaku default aman.

## 3. UI/UX

```
Buat item sendiri

Nama item
[ Contoh: Pempek Kapal Selam ]
Harga (Rp)
[ 25.000                    ]

[ ] Tambahkan ke master katalog
    Nanti bisa dipakai lagi di pesanan berikutnya.

[ Batal ]  [ Simpan ]
```

Detail:

- Komponen: `Checkbox` Material 3 + teks label, satu baris yang bisa diketuk
  seluruhnya (label dan checkbox), tinggi area sentuh minimal 48dp.
- Label: **"Tambahkan ke master katalog"**.
- Subteks: "Nanti bisa dipakai lagi di pesanan berikutnya." tetap sama saat
  dicentang atau tidak, agar teks tidak berkedip.
- Posisi: di bawah field Harga, dengan jarak 4dp ekstra sebelum tombol.
- Warna: centang memakai `colors.accent`; label `colors.textPrimary`, subteks
  `colors.textSecondary`; kotak tidak tercentang memakai `colors.textSecondary`.
- Test tag: `custom-item-save-to-catalog`.
- Default: `rememberSaveable { mutableStateOf(false) }`, jadi tetap tidak
  tercentang saat rotasi dan dibuka ulang.
- Tanpa dialog konfirmasi.

## 4. Perilaku simpan

| Checkbox | Efek |
| --- | --- |
| Tidak dicentang (default) | Item hanya masuk pesanan aktif. Tidak ada `onCatalogProductSaved`, tidak muncul di sheet tambah item berikutnya. |
| Dicentang | Perilaku lama: `onCatalogProductSaved(customProduct)` lalu item masuk pesanan. |

- Item yang tidak masuk katalog tetap tampil di baris pesanan dan struk, dengan
  id `custom_<timestamp>`.
- Tidak ada perubahan pada master katalog bila checkbox tidak dicentang.
- Nama boleh sama dengan produk katalog yang sudah ada; tidak ada pengecekan
  duplikat di MVP. Bila dicentang, katalog bisa berisi dua produk bernama sama -
  catat sebagai risiko, bukan blocker.
- Tombol Simpan tetap aktif hanya bila nama tidak kosong dan harga > 0.

## 5. Perubahan teknis

1. `CreateCustomItemSheetContent` (`OrdersScreen.kt`)
   - Tambah state `saveToCatalog`.
   - Tambah baris `Checkbox` + label.
   - Ubah callback `onSaveCustomItem: (String, Long) -> Unit` menjadi
     `onSaveCustomItem: (String, Long, Boolean) -> Unit`.
   - Panggil `onSaveCustomItem(itemName, price, saveToCatalog)`.
2. Call site di `OrdersScreen`
   - `if (saveToCatalog) onCatalogProductSaved(customProduct)`.
   - `uiState = uiState.addCustomItem(customProduct)` tetap selalu.
3. `CreateOrderUiState.addCustomItem`
   - Rekomendasi: item non-katalog **tidak** dimasukkan ke `catalog` lokal sesi,
     cukup `selectedItems`, agar sheet berikutnya tidak penuh item sekali pakai.
   - `setQty` tetap bekerja untuk item itu: produk hanya dicari dari katalog
     ketika item belum ada di `selectedItems`; item yang sudah ada diubah langsung.
   - Bila ingin item tetap bisa ditambah lagi dalam sesi yang sama, masukkan ke
     `catalog` lokal tetapi jangan simpan ke database.

## 6. Dampak ke test yang ada

`OrdersScreenCustomItemTest` saat ini
(`saving_a_custom_item_reports_it_to_the_catalog`) menganggap katalog selalu
terisi. Dengan default tidak tercentang, test itu dipecah menjadi dua kasus:

- default: `saved == null`, tetapi baris item tetap muncul di pesanan.
- setelah `onNodeWithTag("custom-item-save-to-catalog").performClick()`:
  `saved?.name == "Es teh"` dan `saved?.price == 5_000L`.

## 7. Rencana test tambahan

Konsep: **mock** untuk dependensi luar, test perilaku untuk logika kita sendiri,
dan dijalankan **tanpa Gradle** (lihat 7b untuk perintahnya).

Mock yang dipakai:

- `CatalogSink` (interface baru pembungkus `onCatalogProductSaved`) dengan
  implementasi palsu yang hanya mencatat panggilan, sehingga test bisa
  memastikan kapan produk masuk katalog dan kapan tidak.
- Tidak ada database, Room, jaringan, atau Rust di test ini - semua diganti
  objek palsu.

Test yang direncanakan:

- Unit test keputusan simpan (fungsi murni, tanpa Compose):
  - `decideCustomItemSave(saveToCatalog = false)` -> `null` (tidak dikirim ke katalog).
  - `decideCustomItemSave(saveToCatalog = true)` -> produk dengan nama/harga yang sama.
- Compose test dengan mock sink:
  - checkbox default tidak tercentang (`assertIsOff`).
  - tanpa centang lalu Simpan -> mock sink **tidak** dipanggil, item tetap
    masuk pesanan (`selectedItems` bertambah).
  - centang lalu Simpan -> mock sink dipanggil tepat sekali dengan nama dan
    harga yang diketik.
- Unit test state: `addCustomItem` tetap menambah item ke `selectedItems` dan
  subtotal bertambah sesuai qty x harga.

## 7b. Menjalankan test tanpa Gradle

Mesin ini punya `kotlin-compiler-embeddable` dan `junit` di cache Gradle
(`E:\flutter_cache\gradle\caches\modules-2\files-2.1`), jadi test JVM murni
(tanpa Compose) bisa dikompilasi dan dijalankan dengan `java -jar`.

Contoh script PowerShell (`tools\kotlin-test\run.ps1`):

```powershell
$cache = 'E:\flutter_cache\gradle\caches\modules-2\files-2.1'
$find = { param($pattern) (Get-ChildItem $cache -Recurse -Filter $pattern |
    Where-Object { $_.FullName -notmatch 'sources|javadoc' } |
    Select-Object -First 1).FullName }

$compiler = & $find 'kotlin-compiler-embeddable-2.3.21.jar'
$script   = & $find 'kotlin-script-runtime-2.3.21.jar'
$reflect  = & $find 'kotlin-reflect-*.jar'
$trove    = & $find 'trove4j-*.jar'
$annot    = & $find 'annotations-23.0.0.jar'
$stdlib   = & $find 'kotlin-stdlib-2.3.21.jar'
$junit    = & $find 'junit-4.13.2.jar'
$hamcrest = & $find 'hamcrest-core-1.3.jar'
$cp = @($compiler, $script, $reflect, $trove, $annot) -join ';'

$out = 'build\kotlin-test-out'
New-Item -ItemType Directory -Force $out | Out-Null
$sources = @(
  'android\feature\order\src\main\kotlin\...\domain\QtyInput.kt',
  'android\feature\order\src\test\kotlin\...\domain\QtyInputTest.kt'
)
java -cp $cp org.jetbrains.kotlin.cli.jvm.K2JVMCompiler `
  -no-stdlib -cp "$stdlib;$junit;$hamcrest" -d $out $sources
java -cp "$out;$stdlib;$junit;$hamcrest" org.junit.runner.JUnitCore `
  id.warung.monitor.feature.order.domain.QtyInputTest
```

Catatan:

- Script di atas untuk test JVM murni (domain). Compose test tetap butuh
  Robolectric dan artefak Android, jadi belum bisa dijalankan lewat cara ini -
  tulis sebagai verifikasi tertunda.
- Jalur jar ditentukan dari cache mesin ini; bila cache berbeda, `$find` tetap
  menemukan jar berdasarkan nama.

## 8. Risiko

- Pengguna lama terbiasa item custom otomatis masuk katalog; perubahan default
  bisa terasa "hilang". Mitigasi: subteks jelas dan checkbox mudah ditemukan.
- Checkbox yang tidak tercentang meninggalkan item tanpa entri katalog, sehingga
  tidak bisa dipakai ulang di pesanan berikutnya. Ini konsekuensi yang dipilih
  user; subteks menjelaskannya.
- Duplikat nama di katalog bila user mencentang produk yang namanya sama.
