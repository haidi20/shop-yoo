package id.warung.monitor.feature.order.domain

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime

/**
 * Deterministic property test (no shrinking) for the Home date windows.
 *
 * The oracle is written independently with [LocalDateTime], then compared
 * against [HistoryFilter.window] across random zones, years, and DST dates.
 */
class HistoryFilterPropertyTest {

    @Test
    fun half_open_windows_match_an_independent_calendar_oracle() {
        val random = Random(0x1A2B_3C4D)
        val zones = listOf(
            "UTC",
            "Asia/Makassar",
            "America/New_York",
            "Europe/London",
            "Australia/Lord_Howe",
        ).map(TimeZone::of)

        repeat(PROPERTY_CASES) { case ->
            val zone = zones[random.nextInt(zones.size)]
            val year = 2024 + random.nextInt(0, 7)
            val month = 1 + random.nextInt(0, 12)
            val daysInMonth = LocalDate(year, month, 1)
                .plus(1, DateTimeUnit.MONTH)
                .minus(1, DateTimeUnit.DAY)
                .day
            val day = 1 + random.nextInt(0, daysInMonth)
            val localNow = LocalDateTime(
                year,
                month,
                day,
                random.nextInt(0, 24),
                random.nextInt(0, 60),
                random.nextInt(0, 60),
            ).toInstant(zone)
            val now = localNow.toEpochMilliseconds()
            val filter = HistoryFilter.entries[random.nextInt(HistoryFilter.entries.size)]
            val picked = if (filter == HistoryFilter.Date) {
                if (random.nextInt(8) == 0) {
                    null
                } else {
                    LocalDate.fromEpochDays(
                        localNow.toLocalDateTime(zone).date.toEpochDays() +
                            random.nextInt(-400, 401),
                    )
                }
            } else {
                null
            }

            val actual = filter.window(zone, now, picked)
            val expected = oracleWindow(zone, now, filter, picked)
            val context = "case=$case filter=$filter zone=$zone now=$now picked=$picked"

            if (expected == null) {
                assertNull(actual, "$context must have no window")
                return@repeat
            }

            assertEquals(expected.start, actual?.start, "$context start")
            assertEquals(expected.end, actual?.end, "$context end")
            val window = actual!!
            assertTrue(window.start < window.end, "$context empty window")
            assertFalse((window.start - 1) in window, "$context start-1 excluded")
            assertTrue(window.start in window, "$context start included")
            assertTrue((window.end - 1) in window, "$context end-1 included")
            assertFalse(window.end in window, "$context end excluded")
        }
    }

    private fun oracleWindow(
        zone: TimeZone,
        now: Long,
        filter: HistoryFilter,
        picked: LocalDate?,
    ): HistoryWindow? {
        val today = Instant.fromEpochMilliseconds(now).toLocalDateTime(zone).date
        val (firstDay, nextDay) = when (filter) {
            HistoryFilter.Today -> today to today.plus(1, DateTimeUnit.DAY)
            HistoryFilter.Week -> {
                val monday = today.minus(today.dayOfWeek.ordinal, DateTimeUnit.DAY)
                monday to monday.plus(7, DateTimeUnit.DAY)
            }
            HistoryFilter.Month -> {
                val first = LocalDate(today.year, today.month.number, 1)
                first to first.plus(1, DateTimeUnit.MONTH)
            }
            HistoryFilter.Date -> {
                val date = picked ?: return null
                date to date.plus(1, DateTimeUnit.DAY)
            }
        }
        return HistoryWindow(
            start = firstDay.atStartOfDayIn(zone).toEpochMilliseconds(),
            end = nextDay.atStartOfDayIn(zone).toEpochMilliseconds(),
        )
    }

    private companion object {
        const val PROPERTY_CASES = 1_000
    }
}
