package id.warung.monitor.feature.order.data

/**
 * Indonesian sentence for a `SHOPYOO_*` status.
 *
 * The codes mirror `TransferError` on Android so both platforms show the same
 * wording: the user only ever sees a sentence, never a Rust error name.
 */
internal fun shopYooStatusMessage(code: Int): String = when (code) {
    1 -> "Data warung tidak bisa dibaca"
    2 -> "Data sedang dipakai, coba lagi"
    3 -> "Perbarui aplikasi"
    4 -> "Data warung rusak"
    5 -> "Lokasi simpan tidak bisa dibuka"
    6 -> "Rentang terlalu panjang, perkecil rentangnya"
    7 -> "Terlalu banyak pesanan, perkecil rentangnya"
    9 -> "File tidak bisa dibaca"
    10 -> "Bukan file cadangan aplikasi ini"
    11 -> "File dari versi aplikasi lebih baru, perbarui aplikasi"
    12 -> "File rusak atau tidak lengkap"
    13 -> "File cadangan tidak lengkap"
    14 -> "Ada baris yang tidak valid"
    15 -> "Urutan proses import salah"
    16 -> "Sesi impor sudah ditutup"
    else -> "Terjadi kesalahan internal"
}
