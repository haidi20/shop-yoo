package id.warung.monitor.feature.order.domain

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Date arithmetic for the "Tgl pesanan" row on the Create order form.
 *
 * The Material picker only chooses a calendar day, while `created_at` is the
 * single truth Home, history and the report read. So a picked day is turned
 * into an instant once, when the cashier confirms it: the day changes, the
 * clock time stays the one that was already on screen. Nothing in this file
 * reads the clock on its own; [now] is a parameter so tests can pin it.
 */

private val DAY_AND_CLOCK: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd MMM yyyy HH:mm", Locale.forLanguageTag("id-ID"))

private val DAY_ONLY: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.forLanguageTag("id-ID"))

/** Calendar day of [instant] in [zone]. */
fun dayOf(instant: Long, zone: ZoneId): LocalDate =
    Instant.ofEpochMilli(instant).atZone(zone).toLocalDate()

/** `22 Des 2026 14:30` in [zone]; the form and the receipt print this. */
fun formatDayAndClock(instant: Long, zone: ZoneId): String =
    Instant.ofEpochMilli(instant).atZone(zone).format(DAY_AND_CLOCK)

/**
 * Instant for [day], keeping the wall-clock time of [timeSource] in [zone].
 *
 * An order typed at 14:30 stays at 14:30 on the picked day, so the daily
 * chart, the history filter and the printed time all agree.
 */
fun instantOnDay(day: LocalDate, timeSource: Long, zone: ZoneId): Long =
    day.atTime(Instant.ofEpochMilli(timeSource).atZone(zone).toLocalTime())
        .atZone(zone)
        .toInstant()
        .toEpochMilli()

/**
 * Day of a printed label, so the picker opens on the value already shown.
 *
 * Null means the text was not written by this app (imported or hand-edited);
 * the caller then starts the picker on today instead of guessing.
 */
fun parseOrderDay(dateText: String): LocalDate? =
    runCatching { LocalDate.parse(dateText.trim(), DAY_AND_CLOCK) }.getOrNull()
        ?: runCatching { LocalDate.parse(dateText.trim(), DAY_ONLY) }.getOrNull()

/**
 * Instant behind a printed label, so an edit can keep the clock time of the
 * order it is editing. Null when the text did not come from this formatter.
 */
fun parseOrderInstant(dateText: String, zone: ZoneId): Long? =
    runCatching {
        LocalDateTime.parse(dateText.trim(), DAY_AND_CLOCK).atZone(zone)
            .toInstant()
            .toEpochMilli()
    }.getOrNull()

/**
 * `created_at` for one save.
 *
 * A picked date wins over everything else. Without a pick, a new order keeps
 * [now] and an edit keeps the instant it was first saved with, so re-saving a
 * past order never drags it into today's report.
 */
fun resolveCreatedAt(
    pickedInstant: Long?,
    storedCreatedAt: Long?,
    now: Long,
): Long = pickedInstant ?: storedCreatedAt ?: now
