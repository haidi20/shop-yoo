package id.warung.monitor.core.ui.format

import java.time.Instant as JavaInstant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.datetime.TimeZone

/** Differential test for the java.time -> kotlinx-datetime migration in TimeFormat. */
class TimeFormatDifferentialTest {

    private data class ZonePair(
        val id: String,
        val java: ZoneId,
        val kotlin: TimeZone,
    )

    private val zones = listOf(
        "UTC",
        "Asia/Makassar",
        "Asia/Jakarta",
        "Asia/Jayapura",
        "America/New_York",
        "Australia/Lord_Howe",
    ).map { id -> ZonePair(id, ZoneId.of(id), TimeZone.of(id)) }
    private val minEpochMillis = LocalDate.of(1900, 1, 1)
        .atStartOfDay(ZoneOffset.UTC)
        .toInstant()
        .toEpochMilli()
    private val maxEpochMillis = LocalDate.of(2200, 1, 1)
        .atStartOfDay(ZoneOffset.UTC)
        .toInstant()
        .toEpochMilli()

    @Test
    fun date_time_and_clock_match_the_legacy_java_time_formatters() {
        val random = Random(PROPERTY_SEED)
        repeat(PROPERTY_CASES) { case ->
            val epochMillis = random.nextLong(minEpochMillis, maxEpochMillis)
            val zone = zones[random.nextInt(zones.size)]
            val context = "case=$case zone=${zone.id} epoch=$epochMillis"

            assertEquals(
                legacyDateTime(epochMillis, zone.java),
                TimeFormat.dateTime(epochMillis, zone.kotlin),
                "$context dateTime",
            )
            assertEquals(
                legacyClock(epochMillis, zone.java),
                TimeFormat.clock(epochMillis, zone.kotlin),
                "$context clock",
            )
        }
    }

    @Test
    fun age_matches_the_legacy_branching_for_all_boundaries() {
        val random = Random(PROPERTY_SEED)
        repeat(PROPERTY_CASES) { case ->
            val epochMillis = random.nextLong(minEpochMillis, maxEpochMillis)
            val zone = zones[random.nextInt(zones.size)]
            val deltaMillis = when (random.nextInt(5)) {
                0 -> random.nextLong(-60_000L, 1_000L)
                1 -> random.nextLong(1_000L, 60_000L)
                2 -> random.nextLong(60_000L, 3_600_000L)
                else -> random.nextLong(3_600_000L, 10_000_000L)
            }
            val nowMillis = epochMillis + deltaMillis
            val context = "case=$case zone=${zone.id} epoch=$epochMillis now=$nowMillis"

            assertEquals(
                legacyAge(epochMillis, nowMillis, zone.java),
                TimeFormat.age(epochMillis, nowMillis, zone.kotlin),
                context,
            )
        }
    }

    private fun legacyDateTime(epochMillis: Long, zone: ZoneId): String =
        LEGACY_DATE_TIME.format(JavaInstant.ofEpochMilli(epochMillis).atZone(zone))

    private fun legacyClock(epochMillis: Long, zone: ZoneId): String =
        LEGACY_CLOCK.format(JavaInstant.ofEpochMilli(epochMillis).atZone(zone))

    private fun legacyAge(epochMillis: Long, nowMillis: Long, zone: ZoneId): String {
        val ageSeconds = (nowMillis - epochMillis) / 1_000L
        return when {
            ageSeconds < 1L -> "baru saja"
            ageSeconds < 60L -> "$ageSeconds detik lalu"
            ageSeconds < 3_600L -> "${ageSeconds / 60L} menit lalu"
            else -> legacyClock(epochMillis, zone)
        }
    }

    private companion object {
        const val PROPERTY_SEED = 0x71FE_2026
        const val PROPERTY_CASES = 1_000

        val LEGACY_DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
        val LEGACY_CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    }
}
