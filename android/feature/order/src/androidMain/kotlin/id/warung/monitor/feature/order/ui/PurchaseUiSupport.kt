package id.warung.monitor.feature.order.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

internal fun purchaseDayMonth(epochMillis: Long, zone: TimeZone): String {
    val date = Instant.fromEpochMilliseconds(epochMillis)
        .toLocalDateTime(zone)
        .date
    val day = date.day.toString().padStart(2, '0')
    val month = date.month.number.toString().padStart(2, '0')
    return "$day/$month"
}

internal fun purchaseErrorColor(colors: OrderColors): Color =
    if (colors.background.luminance() > 0.5f) Color(0xFFB3261E) else Color(0xFFFF8A80)
