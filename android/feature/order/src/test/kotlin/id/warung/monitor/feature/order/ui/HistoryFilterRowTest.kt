package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.assertIsDisplayed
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
}
