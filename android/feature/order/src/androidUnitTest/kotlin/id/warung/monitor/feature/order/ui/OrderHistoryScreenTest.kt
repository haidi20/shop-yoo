package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import id.warung.monitor.core.database.OrderRevision
import id.warung.monitor.core.database.OrderTotals
import id.warung.monitor.feature.order.domain.HistoryFilter
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.atTime
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The history header and rows come from the SQL window, not an in-memory list. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class OrderHistoryScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun header_count_comes_from_sql_and_filter_requeries_the_window() {
        val zone = TimeZoneSetting.Wita.zone
        val now = LocalDateTime(2026, 12, 15, 10, 0).toInstant(zone).toEpochMilliseconds()
        val yesterday = LocalDate(2026, 12, 14).atTime(9, 0)
            .toInstant(zone).toEpochMilliseconds()
        val repository = RecordingOrderRepository(
            rows = listOf(savedOrder(1, now), savedOrder(2, yesterday)),
            totals = OrderTotals(orderCount = 2),
        )
        composeRule.setContent {
            OrderHistoryScreen(
                repository = repository,
                revision = OrderRevision(2L, now),
                timeZone = TimeZoneSetting.Wita,
                now = { now },
                onBack = {},
                onOpen = {},
                onDelete = {},
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("1 pesanan").assertIsDisplayed()
        composeRule.onNodeWithTag("history-row-1").assertIsDisplayed()
        composeRule.onNodeWithTag("history-row-2").assertDoesNotExist()
        assertEquals(HistoryFilter.Today.window(zone, now), repository.windows.last())

        composeRule.onNodeWithTag("history-filter-Week").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("2 pesanan").assertIsDisplayed()
        composeRule.onNodeWithTag("history-row-2").assertIsDisplayed()
        assertEquals(HistoryFilter.Week.window(zone, now), repository.windows.last())
    }
}
