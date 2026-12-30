package id.warung.monitor.feature.order.ui

import id.warung.monitor.feature.order.domain.formatNumberOnly

/**
 * `12345` as `12.345`, the Indonesian grouping the rest of the app uses.
 *
 * Kept free of `String.format`/`Locale` so the transfer screen can render on
 * iOS from `commonMain`, not only on Android.
 */
fun formatCount(value: Int): String = formatNumberOnly(value.toLong())

/** `2048` as `2 KB`, `1_500_000` as `1,4 MB`. */
fun formatBytes(bytes: Long): String = when {
    bytes >= ONE_MB -> {
        val tenths = (bytes * 10 + ONE_MB / 2) / ONE_MB
        "${tenths / 10},${tenths % 10} MB"
    }

    bytes >= ONE_KB -> "${(bytes + ONE_KB / 2) / ONE_KB} KB"

    else -> "$bytes B"
}

private const val ONE_KB = 1024L
private const val ONE_MB = ONE_KB * 1024L
