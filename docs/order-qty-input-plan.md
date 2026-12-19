# Analisa Form Order: Input Qty lewat Keyboard

Status: perencanaan (belum diimplementasikan). Tanggal: 2026-12-19.

## 1. Kondisi saat ini

Qty hanya bisa diubah dengan tombol stepper `-` / `+`. Tidak ada field teks
untuk qty, jadi qty 20 butuh 19 kali tap.

| Lokasi | File | Perilaku sekarang |
| --- | --- | --- |
| Baris item terpilih di layar order | `OrdersScreen.kt` `SelectedOrderItemRow` | `StepperBox` Kurangi/Tambah, qty ditampilkan `Text(item.qty.toString())` |
| Sheet "Tambah item" dari katalog | `OrdersScreen.kt` `AddItemsSheetContent` | `qtyMap[product.id]`, tombol `+` saat 0, lalu `-` / angka / `+` |
| State domain | `OrderState.kt` | `OrderItem(product, qty: Int)`, `increase()`, `decrease()` (qty <= 1 -> item dihapus) |
| Persistensi | `OrderEntity.kt` (`qty` Int), `OrderMapper.kt` | Qty disimpan sebagai `Int` per baris |

Implikasi:

- Qty adalah `Int` positif. Tidak ada batas atas eksplisit saat ini.
- Qty 0 berarti item tidak ada (di `AddItemsSheetContent`, 0 = tombol `+`;
  di `SelectedOrderItemRow`, `decrease` pada 1 menghapus baris).
- Subtotal, struk, dan total dihitung dari `qty`, jadi perubahan qty harus
  melewati jalur state yang sama, bukan mengubah teks struk.

## 2. Tujuan

Qty bisa diketik langsung lewat keyboard di kedua tempat, dengan aturan ketat
supaya angka tidak rusak:

- Hanya digit (`0-9`), tanpa titik/koma/spasi/minus.
- Tanpa nol di depan (`"05"` -> `5`, `"000"` -> `0`).
- Kosong sementara saat mengedit tidak langsung menghapus item.
- Batas atas aman: `MAX_QTY = 999` (cukup untuk warung, mencegah overflow dan
  salah ketik panjang). Nilai di atas batas di-clamp, bukan crash.
- Fokus pada field menyeleksi semua teks, sehingga mengetik langsung
  menggantikan angka lama.
- Qty 0 atau kosong saat field kehilangan fokus -> item dihapus (sama dengan
  perilaku tombol `-` saat qty 1).

## 3. Desain UI/UX

### 3.1 Baris item terpilih

```
[thumbnail]  Pempek bulat                    Rp 80.000
             [ - ]  [ 2 ]  [ + ]
                     ^ field angka, tap untuk edit
```

- Angka qty diganti `BasicTextField` kecil (lebar ~40dp, center) dengan
  `KeyboardType.Number`, `ImeAction.Done`.
- Tombol `-` / `+` tetap ada dan sekarang berfungsi sebagai pintasan; setelah
  ditap, field menampilkan nilai baru.
- Tap pada angka -> fokus + select all.

Spacing (keputusan): beri jarak sedikit lebih lebar antara tombol dan angka.

- `horizontalArrangement = Arrangement.spacedBy(16.dp)` di baris stepper
  (sebelumnya 14dp di baris item terpilih dan 12dp di sheet).
- Field qty lebar ~40dp dengan padding horizontal internal 4dp, rata tengah.
  Jarak visual efektif jadi ~16dp + sisa padding field di tiap sisi.
- Tombol `-`/`+` tetap box 28dp seperti sekarang, tapi area sentuh idealnya
  dinaikkan ke 48dp lewat `Modifier.minimumInteractiveComponentSize()` atau
  padding di luar box visual, supaya tidak salah tap ke field.
- Alasan: mencegah salah tap `-` vs field vs `+`, tetapi tidak membuat baris
  terlalu panjang di layar kecil. Nilai yang sama dipakai di kedua tempat agar
  konsisten.

### 3.2 Sheet "Tambah item"

- Angka qty di antara tombol `-` dan `+` diganti field yang sama.
- Saat qty 0, field tidak ditampilkan (tetap tombol `+`), agar tidak ada field
  kosong yang membingungkan.
- Mengetik `0` lalu blur -> item dihapus dari `qtyMap`.

## 4. Aturan data (fungsi murni yang bisa diuji)

Tambahkan di `OrderState.kt` atau file kecil `QtyInput.kt`:

```kotlin
const val MAX_QTY = 999

fun sanitizeQtyInput(raw: String): String {
    val digits = raw.filter { it in '0'..'9' }
    if (digits.isEmpty()) return ""
    val trimmed = digits.trimStart('0').ifEmpty { "0" }
    return trimmed.take(MAX_QTY.toString().length)
        .toInt().coerceAtMost(MAX_QTY).toString()
}

fun commitQty(typed: String, previous: Int): Int {
    val value = typed.toIntOrNull() ?: return previous
    return value.coerceIn(0, MAX_QTY)
}
```

- `sanitizeQtyInput` dipanggil di `onValueChange`, jadi state selalu digit bersih.
- `commitQty` dipanggil saat Done / blur / IME action.
- Qty `0` diterjemahkan ke `remove(productId)`; qty `> 0` ke `setQty(productId, qty)`.

## 5. Perubahan state

Tambah di `CreateOrderUiState` (menggantikan pemakaian `increase`/`decrease`
langsung dari UI):

```kotlin
fun setQty(productId: String, qty: Int): CreateOrderUiState {
    val clamped = qty.coerceIn(0, MAX_QTY)
    val without = selectedItems.filterNot { it.product.id == productId }
    if (clamped == 0) return copy(selectedItems = without)
    val existing = selectedItems.firstOrNull { it.product.id == productId }
    val updated = if (existing == null) {
        val product = catalog.firstOrNull { it.id == productId } ?: return this
        OrderItem(product, clamped)
    } else {
        existing.copy(qty = clamped)
    }
    return copy(selectedItems = without + updated)
}
```

- `increase` / `decrease` tetap ada sebagai pembungkus (`setQty(id, qty ± 1)`)
  supaya test lama dan pemanggil lain tidak rusak.
- `qtyMap` di sheet diganti `mutableStateMapOf<String, String>` (teks yang
  sedang diketik) + konversi ke `Int` saat menghitung subtotal dan menyimpan.

## 6. Edge case yang wajib diuji

1. Ketik `20` -> qty 20, subtotal `20 x harga`.
2. Ketik `05` -> tampil `5`.
3. Ketik `000` -> tampil `0`, blur -> item dihapus.
4. Hapus semua teks lalu blur -> qty lama dipertahankan (bukan 0), kecuali teks
   memang diisi `0` secara eksplisit.
5. Ketik `1200` -> di-clamp `999`.
6. Paste `"1.200"` -> digit `1200` -> clamp `999`.
7. Paste `"abc"` -> tetap kosong / nilai lama.
8. Kursor di tengah `"12|34"`, ketik `9` -> `"19234"` lalu clamp.
9. Backspace sampai kosong, lalu ketik angka baru.
10. Tombol `-` dari qty 1 -> item dihapus; dari qty 2 -> 1.
11. Tombol `+` dari qty 999 -> tetap 999.
12. Qty berubah -> subtotal, grand total, dan baris struk ikut berubah.
13. Rotasi layar / `rememberSaveable`: teks qty yang sedang diedit tidak hilang.
14. Qty di sheet katalog tersimpan ke `selectedItems` saat "Tambahkan".

## 7. Rencana test

- Unit test murni `QtyInputTest`: `sanitizeQtyInput` dan `commitQty` untuk 14
  kasus di atas (tanpa Compose).
- Unit test domain `OrderStateTest`: `setQty` menambah, mengubah, menghapus,
  clamp 999, dan tidak crash untuk id tidak dikenal.
- Compose test (Robolectric, pola `OrdersScreenCustomItemTest`):
  - `performTextInput("20")` pada field qty -> subtotal memperlihatkan nilai
    untuk 20 item.
  - `performTextClearance()` lalu blur -> item tetap dengan qty lama.
  - `performTextReplacement("0")` lalu blur -> baris item hilang.

## 8. Urutan pengerjaan

1. `QtyInput.kt` + `QtyInputTest` (fungsi murni, tanpa UI).
2. `CreateOrderUiState.setQty` + test domain; `increase`/`decrease` jadi pembungkus.
3. Komponen `QtyInputField` (BasicTextField + select all + IME Done) di
   `OrdersScreen.kt`.
4. Pasang di `SelectedOrderItemRow` dan `AddItemsSheetContent`.
5. Compose test, lalu `:feature:order:testDebugUnitTest`, `:app:testDebugUnitTest`,
   `:app:lintDebug`.

## 9. Risiko

- Fokus keyboard di dalam `LazyColumn` / bottom sheet bisa bergeser saat item
  rekomposisi. Mitigasi: simpan teks per `productId` di state yang stabil
  (`rememberSaveable` atau state map di level sheet).
- Kursor harus tetap benar saat teks disanitasi di `onValueChange`
  (digit dibuang). Karena tidak ada pemisah ribuan untuk qty, pemetaan offset
  sederhana cukup; jangan pakai `MoneyVisualTransformation` untuk qty.
- Qty besar bisa memperlambat struk (baris qty panjang). Clamp 999 membatasi.
