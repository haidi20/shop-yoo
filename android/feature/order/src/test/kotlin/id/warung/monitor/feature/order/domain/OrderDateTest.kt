package id.warung.monitor.feature.order.domain

import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A picked day must become `created_at` without moving the clock time, and an
 * edit without a pick must keep the instant the order was saved with.
 */
class OrderDateTest {

    private val wita: ZoneId = ZoneId.of("Asia/Makassar")
    private val utc: ZoneId = ZoneId.of("UTC")

    @Test
    fun a_new_order_without_a_pick_keeps_now() {
        assertEquals(1_000L, resolveCreatedAt(pickedInstant = null, storedCreatedAt = null, now = 1_000L))
    }

    @Test
    fun an_edit_without_a_pick_keeps_the_stored_instant() {
        assertEquals(
            777L,
            resolveCreatedAt(pickedInstant = null, storedCreatedAt = 777L, now = 1_000L),
        )
    }

    @Test
    fun a_picked_instant_wins_over_the_stored_one() {
        assertEquals(
            555L,
            resolveCreatedAt(pickedInstant = 555L, storedCreatedAt = 777L, now = 1_000L),
        )
    }

    @Test
    fun picking_a_day_keeps_the_clock_time() {
        val typed = LocalDate.of(2026, 12, 22).atTime(14, 30).atZone(wita).toInstant().toEpochMilli()
        val picked = LocalDate.of(2026, 12, 15)

        val instant = instantOnDay(picked, typed, wita)

        assertEquals(picked, dayOf(instant, wita))
        assertEquals("15 Des 2026 14:30", formatDayAndClock(instant, wita))
    }

    @Test
    fun a_future_day_can_be_picked_and_keeps_the_clock_time() {
        val typed = LocalDate.of(2026, 12, 22).atTime(14, 30).atZone(wita).toInstant().toEpochMilli()
        val picked = LocalDate.of(2027, 1, 5)

        val instant = instantOnDay(picked, typed, wita)

        assertEquals(picked, dayOf(instant, wita))
        assertEquals("05 Jan 2027 14:30", formatDayAndClock(instant, wita))
    }

    @Test
    fun the_same_wall_clock_lands_on_a_different_instant_per_zone() {
        val typed = LocalDate.of(2026, 12, 22).atTime(9, 0).atZone(wita).toInstant().toEpochMilli()
        val picked = LocalDate.of(2026, 12, 15)

        // The form always passes the store zone, so the wall clock it keeps is
        // the one printed on screen: 09:00.
        val inWita = instantOnDay(picked, typed, wita)
        assertEquals("15 Des 2026 09:00", formatDayAndClock(inWita, wita))
        assertEquals(picked, dayOf(inWita, wita))

        // The very same instant read in UTC is 01:00 on the same calendar day,
        // so a zone change moves the label but never the picked day.
        assertEquals("15 Des 2026 01:00", formatDayAndClock(inWita, utc))
    }

    @Test
    fun a_printed_label_parses_back_to_its_day() {
        assertEquals(LocalDate.of(2026, 12, 15), parseOrderDay("15 Des 2026 14:30"))
        assertEquals(LocalDate.of(2026, 12, 15), parseOrderDay("15 Des 2026"))
    }

    @Test
    fun text_from_outside_the_form_does_not_guess_a_day() {
        assertNull(parseOrderDay("bukan tanggal"))
        assertNull(parseOrderDay(""))
    }

    @Test
    fun a_printed_label_parses_back_to_its_instant_in_the_store_zone() {
        val instant = parseOrderInstant("15 Des 2026 14:30", wita)

        assertEquals("15 Des 2026 14:30", formatDayAndClock(instant!!, wita))
        assertNull(parseOrderInstant("15 Des 2026", wita))
    }
}
