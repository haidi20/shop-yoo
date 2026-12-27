package id.warung.monitor.feature.order.domain

import java.text.NumberFormat
import java.time.Instant as JavaInstant
import java.time.LocalDate as JavaLocalDate
import java.time.LocalDateTime as JavaLocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.number

/**
 * Differential test for the Tahap 1 migration from java.time/Locale to
 * kotlinx-datetime and a manual number formatter.
 *
 * The baseline below is the old Android implementation. The candidate is the
 * production commonMain implementation. Every generated input must produce the
 * same day, label, instant, and formatted number on both paths.
 */
class DateTimeMigrationDifferentialTest {

    private data class ZonePair(
        val id: String,
        val java: ZoneId,
        val kotlin: TimeZone,
    )

    private data class DstCase(
        val day: JavaLocalDate,
        val hour: Int,
        val minute: Int,
        val zone: ZonePair,
    )

    private val zones = listOf(
        "UTC",
        "Asia/Makassar",
        "Asia/Jakarta",
        "Asia/Jayapura",
        "America/New_York",
        "Europe/London",
        "Australia/Lord_Howe",
    ).map { id -> ZonePair(id, ZoneId.of(id), TimeZone.of(id)) }
    private val minEpochMillis = JavaLocalDate.of(1900, 1, 1)
        .atStartOfDay(ZoneOffset.UTC)
        .toInstant()
        .toEpochMilli()
    private val maxEpochMillis = JavaLocalDate.of(2200, 1, 1)
        .atStartOfDay(ZoneOffset.UTC)
        .toInstant()
        .toEpochMilli()

    @Test
    fun date_time_and_parse_helpers_match_the_legacy_java_time_path() {
        val random = Random(PROPERTY_SEED)
        repeat(PROPERTY_CASES) { case ->
            val epochMillis = random.nextLong(minEpochMillis, maxEpochMillis)
            val zone = zones[random.nextInt(zones.size)]
            val context = "case=$case zone=${zone.id} epoch=$epochMillis"

            val expectedDay = legacyDayOf(epochMillis, zone.java)
            assertEquals(
                kotlinDate(expectedDay),
                dayOf(epochMillis, zone.kotlin),
                "$context dayOf",
            )

            val expectedText = legacyFormatDayAndClock(epochMillis, zone.java)
            val actualText = formatDayAndClock(epochMillis, zone.kotlin)
            assertEquals(expectedText, actualText, "$context formatDayAndClock")

            assertEquals(
                kotlinDate(legacyParseOrderDay(actualText)!!),
                parseOrderDay(actualText),
                "$context parseOrderDay",
            )
            assertEquals(
                legacyParseOrderInstant(actualText, zone.java),
                parseOrderInstant(actualText, zone.kotlin),
                "$context parseOrderInstant",
            )

            val hour = random.nextInt(0, 24)
            val minute = random.nextInt(0, 60)
            val pickedDay = kotlinDate(expectedDay)
            val expectedInstant = legacyInstantOnDay(expectedDay, epochMillis, zone.java)
            val actualInstant = instantOnDay(pickedDay, epochMillis, zone.kotlin)
            assertEquals(expectedInstant, actualInstant, "$context instantOnDay $hour:$minute")

            val expectedEpoch = legacyUtcToEpochMillis(
                expectedDay.year,
                expectedDay.monthValue,
                expectedDay.dayOfMonth,
                hour,
                minute,
                zone.java,
            )
            val actualEpoch = UtcStorage.toEpochMillis(
                expectedDay.year,
                expectedDay.monthValue,
                expectedDay.dayOfMonth,
                hour,
                minute,
                zone.kotlin,
            )
            assertEquals(expectedEpoch, actualEpoch, "$context UtcStorage.toEpochMillis")

            val expectedLocal = legacyUtcToLocal(expectedEpoch, zone.java)
            val actualLocal = UtcStorage.toLocal(actualEpoch, zone.kotlin)
            assertEquals(
                LocalDateTime(
                    expectedLocal.year,
                    expectedLocal.monthValue,
                    expectedLocal.dayOfMonth,
                    expectedLocal.hour,
                    expectedLocal.minute,
                    expectedLocal.second,
                ),
                actualLocal,
                "$context UtcStorage.toLocal",
            )
        }
    }

    @Test
    fun store_time_zone_formatting_matches_the_legacy_formatter() {
        val random = Random(PROPERTY_SEED)
        repeat(PROPERTY_CASES) { case ->
            val epochMillis = random.nextLong(minEpochMillis, maxEpochMillis)
            TimeZoneSetting.entries.forEach { setting ->
                val expected = legacyFormatDayAndClock(
                    epochMillis,
                    ZoneId.of(setting.zoneId),
                )
                assertEquals(
                    expected,
                    setting.format(epochMillis),
                    "case=$case zone=${setting.zoneId} epoch=$epochMillis",
                )
            }
        }
    }

    @Test
    fun dst_gap_and_overlap_cases_match_the_legacy_local_date_time_resolution() {
        val cases = listOf(
            DstCase(JavaLocalDate.of(2026, 3, 8), 2, 30, zone("America/New_York")),
            DstCase(JavaLocalDate.of(2026, 11, 1), 1, 30, zone("America/New_York")),
            DstCase(JavaLocalDate.of(2026, 3, 29), 1, 30, zone("Europe/London")),
            DstCase(JavaLocalDate.of(2026, 10, 25), 1, 30, zone("Europe/London")),
            DstCase(JavaLocalDate.of(2026, 10, 4), 2, 15, zone("Australia/Lord_Howe")),
            DstCase(JavaLocalDate.of(2026, 4, 5), 1, 45, zone("Australia/Lord_Howe")),
        )

        cases.forEach { case ->
            val timeSource = case.day
                .atTime(case.hour, case.minute)
                .atZone(case.zone.java)
                .toInstant()
                .toEpochMilli()
            val expected = legacyInstantOnDay(case.day, timeSource, case.zone.java)
            val actual = instantOnDay(kotlinDate(case.day), timeSource, case.zone.kotlin)

            assertEquals(
                expected,
                actual,
                "day=${case.day} time=${case.hour}:${case.minute} zone=${case.zone.id}",
            )
        }
    }

    @Test
    fun malformed_labels_are_rejected_by_both_paths() {
        val inputs = listOf(
            "",
            "bukan tanggal",
            "32 Jan 2026 10:00",
            "15 Des 2026 23:60",
            "15 Agustus 2026 10:00",
            "15 Des 26 14:30",
            "15 Des 2026 14:30 extra",
        )

        inputs.forEach { input ->
            assertEquals(
                legacyParseOrderDay(input),
                parseOrderDay(input)?.let(::javaDate),
                "day input=$input",
            )
            assertEquals(
                legacyParseOrderInstant(input, ZoneId.of("Asia/Makassar")),
                parseOrderInstant(input, TimeZone.of("Asia/Makassar")),
                "instant input=$input",
            )
        }
    }

    @Test
    fun invalid_calendar_and_clock_values_are_rejected_instead_of_smart_clamping() {
        // The old java.time parser used its default SMART resolver and silently
        // turned 29 Feb 2025 into 28 Feb or 24:00 into the next day. The shared
        // parser must refuse the text so an imported label never guesses.
        assertNull(parseOrderDay("29 Feb 2025 10:00"))
        assertNull(parseOrderInstant("29 Feb 2025 10:00", TimeZone.of("Asia/Makassar")))
        assertNull(parseOrderInstant("15 Des 2026 24:00", TimeZone.of("Asia/Makassar")))
    }

    @Test
    fun manual_number_format_matches_the_legacy_indonesian_formatter() {
        val random = Random(PROPERTY_SEED)
        val values = listOf(
            Long.MIN_VALUE,
            Long.MAX_VALUE,
            0L,
            1L,
            -1L,
            999L,
            1_000L,
            -1_000L,
            999_999L,
            1_000_000L,
            123_456_789_012L,
            -123_456_789_012L,
        ) + List(PROPERTY_CASES) { random.nextLong() }

        values.forEach { value ->
            val expected = NumberFormat
                .getInstance(Locale.forLanguageTag("id-ID"))
                .format(value)

            assertEquals(expected, formatNumberOnly(value), "value=$value")
            assertEquals("Rp $expected", formatIdr(value), "idr value=$value")
        }
    }

    @Test
    fun picker_millis_match_the_legacy_utc_midnight_contract() {
        val random = Random(PROPERTY_SEED)
        repeat(PROPERTY_CASES) { case ->
            val epochMillis = random.nextLong(minEpochMillis, maxEpochMillis)
            val legacyDay = JavaInstant.ofEpochMilli(epochMillis)
                .atZone(ZoneOffset.UTC)
                .toLocalDate()
            val day = kotlinDate(legacyDay)
            val expected = legacyDay.atStartOfDay(ZoneOffset.UTC)
                .toInstant()
                .toEpochMilli()
            val actual = datePickerMillis(day)

            assertEquals(expected, actual, "case=$case date=$day")
            assertEquals(day, dateFromPickerMillis(actual), "case=$case round trip date=$day")
        }
    }

    private fun zone(id: String): ZonePair = zones.first { it.id == id }

    private fun kotlinDate(date: JavaLocalDate): LocalDate =
        LocalDate(date.year, date.monthValue, date.dayOfMonth)

    private fun javaDate(date: LocalDate): JavaLocalDate {
        val monthNumber = date.month.number
        return JavaLocalDate.of(date.year, monthNumber, date.day)
    }

    private fun legacyDayOf(instant: Long, zone: ZoneId): JavaLocalDate =
        JavaInstant.ofEpochMilli(instant).atZone(zone).toLocalDate()

    private fun legacyFormatDayAndClock(instant: Long, zone: ZoneId): String =
        LEGACY_DAY_AND_CLOCK.format(JavaInstant.ofEpochMilli(instant).atZone(zone))

    private fun legacyInstantOnDay(day: JavaLocalDate, timeSource: Long, zone: ZoneId): Long =
        day.atTime(JavaInstant.ofEpochMilli(timeSource).atZone(zone).toLocalTime())
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private fun legacyParseOrderDay(text: String): JavaLocalDate? =
        runCatching { JavaLocalDate.parse(text.trim(), LEGACY_DAY_AND_CLOCK) }.getOrNull()
            ?: runCatching { JavaLocalDate.parse(text.trim(), LEGACY_DAY_ONLY) }.getOrNull()

    private fun legacyParseOrderInstant(text: String, zone: ZoneId): Long? =
        runCatching {
            JavaLocalDateTime.parse(text.trim(), LEGACY_DAY_AND_CLOCK)
                .atZone(zone)
                .toInstant()
                .toEpochMilli()
        }.getOrNull()

    private fun legacyUtcToEpochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int,
        zone: ZoneId,
    ): Long = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, zone)
        .toInstant()
        .toEpochMilli()

    private fun legacyUtcToLocal(epochMillis: Long, zone: ZoneId): ZonedDateTime =
        JavaInstant.ofEpochMilli(epochMillis).atZone(zone)

    private companion object {
        const val PROPERTY_SEED = 0x0DA7_E202
        const val PROPERTY_CASES = 1_000

        val LEGACY_DAY_AND_CLOCK: DateTimeFormatter = DateTimeFormatter.ofPattern(
            "dd MMM yyyy HH:mm",
            Locale.forLanguageTag("id-ID"),
        )
        val LEGACY_DAY_ONLY: DateTimeFormatter = DateTimeFormatter.ofPattern(
            "dd MMM yyyy",
            Locale.forLanguageTag("id-ID"),
        )
    }
}
