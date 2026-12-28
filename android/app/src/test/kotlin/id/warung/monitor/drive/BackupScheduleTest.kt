package id.warung.monitor.drive

import id.warung.monitor.feature.settings.domain.BackupFrequency
import java.time.Duration
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BackupScheduleTest {

    private val zone = ZoneId.of("Asia/Makassar")

    private fun nowMillis(local: String): Long =
        LocalDateTime.parse(local).atZone(zone).toInstant().toEpochMilli()

    private fun delay(frequency: BackupFrequency, local: String): Long =
        BackupSchedule.nextDelayMillis(frequency, nowMillis(local), zone)

    @Test
    fun dailyRunsAtTwoTodayWhenStillAhead() {
        assertEquals(
            Duration.ofHours(1).toMillis(),
            delay(BackupFrequency.Daily, "2026-12-28T01:00:00"),
        )
    }

    @Test
    fun dailyWaitsForTomorrowAfterTwo() {
        assertEquals(
            Duration.ofHours(23).toMillis(),
            delay(BackupFrequency.Daily, "2026-12-28T03:00:00"),
        )
    }

    @Test
    fun dailyExactlyAtTwoWaitsForTheNextDay() {
        assertEquals(
            Duration.ofHours(24).toMillis(),
            delay(BackupFrequency.Daily, "2026-12-28T02:00:00"),
        )
    }

    @Test
    fun weeklyRunsAtTwoOnMondayWhenStillAhead() {
        // 2026-12-28 is a Monday.
        assertEquals(
            Duration.ofHours(1).toMillis(),
            delay(BackupFrequency.Weekly, "2026-12-28T01:00:00"),
        )
    }

    @Test
    fun weeklyWaitsForNextMondayAfterTwoOnMonday() {
        assertEquals(
            Duration.ofDays(7).minusHours(1).toMillis(),
            delay(BackupFrequency.Weekly, "2026-12-28T03:00:00"),
        )
    }

    @Test
    fun weeklyFromWednesdayTargetsNextMonday() {
        // Wednesday 2026-12-30 10:00 -> Monday 2027-01-04 02:00 = 4 days 16 hours.
        assertEquals(
            Duration.ofHours(112).toMillis(),
            delay(BackupFrequency.Weekly, "2026-12-30T10:00:00"),
        )
    }

    @Test
    fun monthlyTargetsTheFirstOfNextMonth() {
        // 2026-12-28 03:00 -> 2027-01-01 02:00 = 3 days 23 hours.
        assertEquals(
            Duration.ofDays(3).plusHours(23).toMillis(),
            delay(BackupFrequency.Monthly, "2026-12-28T03:00:00"),
        )
    }

    @Test
    fun monthlyOnTheFirstBeforeTwoRunsToday() {
        assertEquals(
            Duration.ofHours(1).toMillis(),
            delay(BackupFrequency.Monthly, "2026-12-01T01:00:00"),
        )
    }

    @Test
    fun monthlyOnTheFirstAtOrAfterTwoWaitsForNextMonth() {
        assertEquals(
            Duration.ofDays(31).toMillis(),
            delay(BackupFrequency.Monthly, "2026-12-01T02:00:00"),
        )
    }

    @Test
    fun delayIsAlwaysPositive() {
        for (frequency in BackupFrequency.entries) {
            assertTrue(
                BackupSchedule.nextDelayMillis(frequency, nowMillis("2026-12-28T02:00:00"), zone) > 0L,
            )
        }
    }
}
