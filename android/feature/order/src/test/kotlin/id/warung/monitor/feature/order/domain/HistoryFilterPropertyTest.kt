package id.warung.monitor.feature.order.domain

import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.temporal.TemporalAdjusters
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Deterministic property test (no shrinking) for the Home date windows.
 *
 * The oracle is written independently with [ZonedDateTime], then compared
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
        ).map(ZoneId::of)

        repeat(PROPERTY_CASES) { case ->
            val zone = zones[random.nextInt(zones.size)]
            val year = 2024 + random.nextInt(0, 7)
            val month = 1 + random.nextInt(0, 12)
            val day = 1 + random.nextInt(0, LocalDate.of(year, month, 1).lengthOfMonth())
            val localNow = ZonedDateTime.of(
                year,
                month,
                day,
                random.nextInt(0, 24),
                random.nextInt(0, 60),
                random.nextInt(0, 60),
                0,
                zone,
            ).toInstant()
            val now = localNow.toEpochMilli()
            val filter = HistoryFilter.entries[random.nextInt(HistoryFilter.entries.size)]
            val picked = if (filter == HistoryFilter.Date) {
                if (random.nextInt(8) == 0) {
                    null
                } else {
                    LocalDate.ofEpochDay(
                        localNow.atZone(zone).toLocalDate().toEpochDay() +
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
                assertNull("$context must have no window", actual)
                return@repeat
            }

            assertEquals("$context start", expected.start, actual?.start)
            assertEquals("$context end", expected.end, actual?.end)
            val window = actual!!
            assertTrue("$context empty window", window.start < window.end)
            assertFalse("$context start-1 excluded", (window.start - 1) in window)
            assertTrue("$context start included", window.start in window)
            assertTrue("$context end-1 included", (window.end - 1) in window)
            assertFalse("$context end excluded", window.end in window)
        }
    }

    private fun oracleWindow(
        zone: ZoneId,
        now: Long,
        filter: HistoryFilter,
        picked: LocalDate?,
    ): HistoryWindow? {
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val (firstDay, nextDay) = when (filter) {
            HistoryFilter.Today -> today to today.plusDays(1)
            HistoryFilter.Week -> {
                val monday = today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
                monday to monday.plusDays(7)
            }
            HistoryFilter.Month -> {
                val first = today.withDayOfMonth(1)
                first to first.plusMonths(1)
            }
            HistoryFilter.Date -> {
                val date = picked ?: return null
                date to date.plusDays(1)
            }
        }
        return HistoryWindow(
            start = firstDay.atStartOfDay(zone).toInstant().toEpochMilli(),
            end = nextDay.atStartOfDay(zone).toInstant().toEpochMilli(),
        )
    }

    private companion object {
        const val PROPERTY_CASES = 1_000
    }
}
