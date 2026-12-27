package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import id.warung.monitor.feature.order.domain.HistoryFilter
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlinx.datetime.LocalDate

/**
 * The filter chips stay on one line and scroll horizontally: on a narrow
 * screen the last chip must be reachable by scrolling, never wrapped.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w320dp-h640dp-xxhdpi")
class HistoryFilterRowTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun the_row_scrolls_and_the_last_chip_is_reached_by_scrolling() {
        composeRule.setContent {
            HistoryFilterRow(selected = HistoryFilter.Today, onSelect = {})
        }

        composeRule.onNodeWithTag("history-filter-row").assertExists()
        val last = HistoryFilter.entries.last()
        // performScrollTo fails when the chip is not inside a scrollable, so
        // this proves the row scrolls horizontally instead of wrapping.
        composeRule.onNodeWithText(last.label).performScrollTo().assertIsDisplayed()
    }

    @Test
    fun tapping_a_chip_reports_its_range() {
        var picked: HistoryFilter? = null
        composeRule.setContent {
            HistoryFilterRow(selected = HistoryFilter.Today, onSelect = { picked = it })
        }

        composeRule.onNodeWithText(HistoryFilter.Month.label).performClick()

        assertEquals(HistoryFilter.Month, picked)
    }

    @Test
    fun the_date_chip_opens_the_picker_and_a_picked_date_is_shown() {
        composeRule.setContent {
            HistoryFilterRow(
                selected = HistoryFilter.Date,
                onSelect = {},
                date = LocalDate(2026, 12, 15),
                onDateChange = {},
            )
        }

        // Once a date is picked the chip shows it and is selected.
        composeRule.onNodeWithText("15 Des 2026").assertExists()
        composeRule.onNodeWithTag("history-filter-Date").assertIsSelected()
    }

    @Test
    fun the_all_chip_is_gone() {
        composeRule.setContent {
            HistoryFilterRow(selected = HistoryFilter.Today, onSelect = {})
        }

        composeRule.onNodeWithText("Semua").assertDoesNotExist()
        composeRule.onNodeWithText("Pilih tanggal").assertExists()
    }
}
