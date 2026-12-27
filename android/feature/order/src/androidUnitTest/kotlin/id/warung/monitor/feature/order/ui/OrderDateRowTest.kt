package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import id.warung.monitor.core.database.OrderChartPoint
import id.warung.monitor.core.database.OrderCursor
import id.warung.monitor.core.database.OrderRevision
import id.warung.monitor.core.database.OrderTotals
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import id.warung.monitor.feature.order.domain.formatDayAndClock
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The "Tgl pesanan" row sits under the customer name and opens the day picker;
 * the day it returns must reach the repository as the order's instant.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class OrderDateRowTest {

    @get:Rule
    val composeRule = createComposeRule()

    private class RecordingRepository : OrderRepository {
        var last: CreateOrderUiState? = null
        override fun observeRevision(): Flow<OrderRevision> = flowOf(OrderRevision(0, 0))
        override fun observeTotals(): Flow<OrderTotals> = flowOf(OrderTotals())
        override fun observeChart(
            start: Long,
            end: Long,
        ): Flow<List<OrderChartPoint>> = flowOf(emptyList())
        override suspend fun countOrders(start: Long, end: Long): Int = 0
        override suspend fun pageOrders(
            start: Long,
            end: Long,
            cursor: OrderCursor?,
            limit: Int,
        ): List<OrderWithItems> = emptyList()
        override suspend fun load(id: Long): Pair<Long, CreateOrderUiState>? = null
        override suspend fun save(state: CreateOrderUiState, id: Long?): Long {
            last = state
            return 1L
        }
        override suspend fun delete(id: Long): Boolean = true
        override fun observeStoreSettings(): Flow<StoreSettings> = flowOf(StoreSettings())
        override suspend fun storeSettings(): StoreSettings = StoreSettings()
        override suspend fun saveStoreSettings(settings: StoreSettings) = Unit
        override suspend fun deleteStoreSettings(): Boolean = true
    }

    private val product = CatalogProduct(
        id = "cat_1",
        name = "Pempek bulat",
        price = 10_000,
        badgeColor1 = androidx.compose.ui.graphics.Color(0xFF25D366),
        badgeColor2 = androidx.compose.ui.graphics.Color(0xFF0B6B33),
        badgeLabel = "PB",
    )

    private val initialState = CreateOrderUiState(
        catalog = listOf(product),
        selectedItems = listOf(OrderItem(product, 1)),
        customer = id.warung.monitor.feature.order.domain.CustomerInfo(
            name = "Ahmad",
            dateText = "15 Des 2026 14:30",
        ),
    )

    @Test
    fun the_date_row_lives_in_the_customer_card_and_opens_the_picker() {
        val now = LocalDateTime(2026, 12, 22, 10, 0)
            .toInstant(TimeZone.of("Asia/Makassar")).toEpochMilliseconds()
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                initialState = initialState,
                storeSettings = StoreSettings(timeZone = TimeZoneSetting.Wita),
                now = { now },
            )
        }

        composeRule.onNodeWithTag("order-date-row").assertExists()
        // A new order defaults to today, not to the label it was built with.
        composeRule.onNodeWithText("22 Des 2026 10:00").assertExists()

        composeRule.onNodeWithTag("order-date-row").performClick()
        composeRule.onNodeWithTag("order-date-picker").assertExists()
    }

    @Test
    fun the_picker_opens_on_today_and_keeps_the_clock_time() {
        val repository = RecordingRepository()
        val zone = TimeZone.of("Asia/Makassar")
        // Fixed clock so "today" is 22 Des 2026 whatever the host date is.
        val now = LocalDateTime(2026, 12, 22, 10, 0)
            .toInstant(zone).toEpochMilliseconds()
        val past = initialState.copy(
            customer = initialState.customer.copy(dateText = "15 Des 2020 14:30"),
        )
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                repository = repository,
                initialState = past,
                storeSettings = StoreSettings(timeZone = TimeZoneSetting.Wita),
                now = { now },
            )
        }

        composeRule.onNodeWithTag("order-date-row").performClick()
        // Confirming without changing the day must land on today, not on the
        // label that was on screen.
        composeRule.onNodeWithTag("order-date-confirm").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("order-save-bar").performClick()
        composeRule.waitForIdle()

        val sent = repository.last
        assertNotNull(sent)
        // Today's day with the clock the form was opened at.
        assertEquals("22 Des 2026 10:00", sent?.customer?.dateText)
        assertEquals(
            LocalDateTime(2026, 12, 22, 10, 0)
                .toInstant(zone)
                .toEpochMilliseconds(),
            sent?.customer?.orderInstant,
        )
    }

    @Test
    fun editing_a_saved_order_preselects_its_own_day() {
        val repository = RecordingRepository()
        val zone = TimeZone.of("Asia/Makassar")
        val now = LocalDateTime(2026, 12, 22, 10, 0)
            .toInstant(zone).toEpochMilliseconds()
        val saved = LocalDateTime(2026, 12, 15, 9, 15)
            .toInstant(zone).toEpochMilliseconds()
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                repository = repository,
                initialOrderId = 7L,
                initialState = initialState.copy(
                    customer = initialState.customer.copy(
                        dateText = "15 Des 2026 09:15",
                        orderInstant = saved,
                    ),
                ),
                storeSettings = StoreSettings(timeZone = TimeZoneSetting.Wita),
                now = { now },
            )
        }

        composeRule.onNodeWithTag("order-date-row").performClick()
        composeRule.onNodeWithTag("order-date-confirm").performClick()
        composeRule.onNodeWithTag("order-save-bar").performClick()
        composeRule.waitForIdle()

        // Confirming without touching a day must not move the order to today.
        assertEquals("15 Des 2026 09:15", repository.last?.customer?.dateText)
        assertEquals(saved, repository.last?.customer?.orderInstant)
    }

    @Test
    fun opening_and_confirming_the_picker_on_a_future_dated_order_keeps_its_day() {
        val repository = RecordingRepository()
        val zone = TimeZone.of("Asia/Makassar")
        val now = LocalDateTime(2026, 12, 22, 10, 0)
            .toInstant(zone).toEpochMilliseconds()
        // Future days are allowed, so the picker keeps this imported day
        // selected instead of clamping it to today.
        val future = LocalDateTime(2027, 1, 5, 9, 0)
            .toInstant(zone).toEpochMilliseconds()
        composeRule.setContent {
            OrdersScreen(
                darkTheme = true,
                repository = repository,
                initialOrderId = 9L,
                initialState = initialState.copy(
                    customer = initialState.customer.copy(
                        dateText = formatDayAndClock(future, zone),
                        orderInstant = future,
                    ),
                ),
                storeSettings = StoreSettings(timeZone = TimeZoneSetting.Wita),
                now = { now },
            )
        }

        composeRule.onNodeWithTag("order-date-row").performClick()
        composeRule.onNodeWithTag("order-date-confirm").performClick()
        composeRule.onNodeWithTag("order-save-bar").performClick()
        composeRule.waitForIdle()

        // Opening the picker and confirming must not rewrite the stored day.
        assertEquals(future, repository.last?.customer?.orderInstant)
        assertEquals(formatDayAndClock(future, zone), repository.last?.customer?.dateText)
    }

    @Test
    fun the_picker_opens_on_and_returns_a_day_after_today() {
        val future = LocalDate(2027, 1, 5)
        var picked: LocalDate? = null
        composeRule.setContent {
            OrderDatePickerDialog(
                initialDay = future,
                onDismiss = {},
                onPick = { picked = it },
            )
        }

        // Future days are not clamped, so a day after today is a normal
        // selection and confirming keeps it.
        composeRule.onNodeWithTag("order-date-confirm").performClick()
        composeRule.waitForIdle()

        assertEquals(future, picked)
    }
}
