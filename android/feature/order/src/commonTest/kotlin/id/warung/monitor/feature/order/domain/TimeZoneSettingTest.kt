package id.warung.monitor.feature.order.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class TimeZoneSettingTest {

    // 2026-12-15 01:30 UTC.
    private val instant = Instant.parse("2026-12-15T01:30:00Z").toEpochMilliseconds()

    @Test
    fun default_is_wita() {
        assertEquals(TimeZoneSetting.Wita, TimeZoneSetting.DEFAULT)
        assertEquals("Asia/Makassar", TimeZoneSetting.DEFAULT.zoneId)
    }

    @Test
    fun unknown_or_missing_saved_value_falls_back_to_wita() {
        assertEquals(TimeZoneSetting.Wita, TimeZoneSetting.fromSaved(null))
        assertEquals(TimeZoneSetting.Wita, TimeZoneSetting.fromSaved("Mars/Olympus"))
        assertEquals(TimeZoneSetting.Wib, TimeZoneSetting.fromSaved("Asia/Jakarta"))
    }

    @Test
    fun one_utc_instant_is_shown_in_each_zone() {
        assertEquals("15 Des 2026 09:30", TimeZoneSetting.Wita.format(instant))
        assertEquals("15 Des 2026 08:30", TimeZoneSetting.Wib.format(instant))
        assertEquals("15 Des 2026 10:30", TimeZoneSetting.Wit.format(instant))
        assertEquals("15 Des 2026 01:30", TimeZoneSetting.Utc.format(instant))
    }

    @Test
    fun typed_wall_clock_is_stored_as_utc() {
        val millis = UtcStorage.toEpochMillis(
            year = 2026,
            month = 12,
            day = 15,
            hour = 9,
            minute = 30,
            zone = TimeZoneSetting.Wita.zone,
        )

        assertEquals(instant, millis)
        assertEquals(9, UtcStorage.toLocal(millis, TimeZoneSetting.Wita.zone).hour)
        assertEquals(1, UtcStorage.toLocal(millis, TimeZoneSetting.Utc.zone).hour)
    }
}
