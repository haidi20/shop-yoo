package id.warung.monitor.feature.order.ui

import kotlinx.datetime.LocalDate
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The picker cap matches `report-engine`'s `MAX_RANGE_DAYS`.
 *
 * The count is inclusive, so a leap year of 366 days is still allowed; one day
 * more is refused before the read starts instead of after a slow scan.
 */
class ReportRangeCapTest {

    private fun day(year: Int, month: Int, dayOfMonth: Int): LocalDate =
        LocalDate(year, month, dayOfMonth)

    @Test
    fun one_day_and_a_week_are_well_inside_the_cap() {
        assertFalse(rangeTooLong(day(2026, 12, 1), day(2026, 12, 1)))
        assertFalse(rangeTooLong(day(2026, 12, 1), day(2026, 12, 7)))
    }

    @Test
    fun a_leap_year_of_366_days_is_exactly_the_limit() {
        // 2024 is a leap year: 1 Jan..31 Dec inclusive is 366 days.
        assertFalse(rangeTooLong(day(2024, 1, 1), day(2024, 12, 31)))
    }

    @Test
    fun one_day_more_than_a_leap_year_is_refused() {
        assertTrue(rangeTooLong(day(2024, 1, 1), day(2025, 1, 1)))
    }

    @Test
    fun an_inverted_range_is_not_treated_as_a_long_one() {
        // The picker never sends start > end; the guard must not turn that
        // into a confusing "too long" message if it ever does.
        assertFalse(rangeTooLong(day(2026, 12, 7), day(2026, 12, 1)))
    }
}
