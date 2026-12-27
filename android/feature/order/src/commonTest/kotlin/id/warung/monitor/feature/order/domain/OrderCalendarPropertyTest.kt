package id.warung.monitor.feature.order.domain

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * Deterministic property tests for the KMP date helpers (no shrinking).
 *
 * The helpers are shared by Android and iOS, so these tests run in commonTest
 * on both targets. Dates remain unclamped: future days must survive the same
 * picker and formatter round trips as past days.
 */
class OrderCalendarPropertyTest {

    private val storeZones = TimeZoneSetting.entries.map { it.zone }.distinct()

    @Test
    fun picker_millis_and_indonesian_day_round_trip() {
        val random = Random(PROPERTY_SEED)
        repeat(PROPERTY_CASES) { case ->
            val date = randomDate(random)
            val millis = datePickerMillis(date)
            val context = "case=$case date=$date millis=$millis"

            val expectedUtcMidnight = LocalDateTime(
                date.year,
                date.month.number,
                date.day,
                0,
                0,
            ).toInstant(TimeZone.UTC).toEpochMilliseconds()
            assertEquals(
                expectedUtcMidnight,
                millis,
                "$context Material picker expects UTC midnight",
            )
            assertEquals(
                date,
                dateFromPickerMillis(millis),
                "$context picker round trip",
            )
            val text = formatIndonesianDay(date)
            assertEquals(date, parseOrderDay(text), "$context parse $text")
        }
    }

    @Test
    fun minute_labels_and_instant_on_day_agree_for_store_zones() {
        val random = Random(PROPERTY_SEED)
        repeat(PROPERTY_CASES) { case ->
            val zone = storeZones[random.nextInt(storeZones.size)]
            val date = randomDate(random)
            val hour = random.nextInt(0, 24)
            val minute = random.nextInt(0, 60)
            val local = LocalDateTime(date.year, date.month.number, date.day, hour, minute)
            val instant = local.toInstant(zone).toEpochMilliseconds()
            val text = formatDayAndClock(instant, zone)
            val context = "case=$case zone=$zone local=$local instant=$instant"

            assertEquals(date, dayOf(instant, zone), "$context day")
            assertEquals(date, parseOrderDay(text), "$context parse day $text")
            val parsed = parseOrderInstant(text, zone)
            assertNotNull(parsed, "$context parse instant $text")
            assertEquals(text, formatDayAndClock(parsed, zone), "$context label round trip")

            val source = LocalDateTime(2026, 12, 22, 14, 30)
                .toInstant(zone)
                .toEpochMilliseconds()
            val moved = instantOnDay(date, source, zone)
            val movedLocal = Instant.fromEpochMilliseconds(moved).toLocalDateTime(zone)
            assertEquals(date, movedLocal.date, "$context picked day")
            assertEquals(14, movedLocal.hour, "$context picked hour")
            assertEquals(30, movedLocal.minute, "$context picked minute")
        }
    }

    @Test
    fun created_at_prefers_picked_then_stored_then_now() {
        val random = Random(PROPERTY_SEED)
        repeat(PROPERTY_CASES) { case ->
            val now = random.nextLong()
            val stored = if (random.nextBoolean()) null else random.nextLong()
            val picked = if (random.nextBoolean()) null else random.nextLong()

            assertEquals(
                picked ?: stored ?: now,
                resolveCreatedAt(picked, stored, now),
                "case=$case picked=$picked stored=$stored now=$now",
            )
        }
    }

    @Test
    fun impossible_calendar_and_clock_values_are_not_clamped_to_a_neighbour() {
        assertNull(parseOrderDay("29 Feb 2025 10:00"))
        assertNull(parseOrderInstant("29 Feb 2025 10:00", TimeZone.of("Asia/Makassar")))
        assertNull(parseOrderDay("31 Apr 2026 10:00"))
        assertNull(parseOrderInstant("15 Des 2026 24:00", TimeZone.of("Asia/Makassar")))
    }

    private fun randomDate(random: Random): LocalDate {
        val year = 1900 + random.nextInt(0, 301)
        val month = 1 + random.nextInt(0, 12)
        val first = LocalDate(year, month, 1)
        val daysInMonth = first.plus(1, DateTimeUnit.MONTH)
            .minus(1, DateTimeUnit.DAY)
            .day
        return first.plus(random.nextInt(0, daysInMonth), DateTimeUnit.DAY)
    }

    private companion object {
        const val PROPERTY_SEED = 0x47E2_0261
        const val PROPERTY_CASES = 1_000
    }
}
