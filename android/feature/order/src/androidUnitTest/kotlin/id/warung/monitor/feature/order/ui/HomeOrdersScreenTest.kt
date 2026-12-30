package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import id.warung.monitor.core.database.OrderChartPoint
import id.warung.monitor.core.database.OrderCursor
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderRevision
import id.warung.monitor.core.database.OrderTotals
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.HistoryFilter
import id.warung.monitor.feature.order.domain.HistoryWindow
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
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

/** The round Home avatar is the entry point to the logo CRUD page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class HomeOrdersScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun avatar_is_shown_above_the_store_name_and_opens_the_logo_page() {
        var opened = 0
        composeRule.setContent {
            HomeOrdersScreen(
                store = StoreSettings(name = "Cemilin"),
                onOpenOrder = {},
                onOpenLogo = { opened += 1 },
            )
        }

        composeRule.onNodeWithTag("home-logo-avatar").performClick()

        assertEquals(1, opened)
    }

    @Test
    fun purchases_icon_in_the_header_opens_the_purchase_screen() {
        var opened = 0
        composeRule.setContent {
            HomeOrdersScreen(
                store = StoreSettings(name = "Cemilin"),
                onOpenOrder = {},
                onOpenPurchases = { opened += 1 },
            )
        }

        composeRule.onNodeWithTag("home-purchases").performClick()

        assertEquals(1, opened)
    }

    @Test
    fun totals_and_today_orders_come_from_sql_then_week_requeries_the_window() {
        val zone = TimeZoneSetting.Wita.zone
        val now = LocalDateTime(2026, 12, 15, 10, 0).toInstant(zone).toEpochMilliseconds()
        val yesterday = LocalDate(2026, 12, 14).atTime(9, 0)
            .toInstant(zone).toEpochMilliseconds()
        val repository = RecordingOrderRepository(
            rows = listOf(savedOrder(1, now), savedOrder(2, yesterday)),
            totals = OrderTotals(
                orderCount = 7,
                revenue = 70_000L,
                distinctPhones = 2,
                anonymousOrders = 1,
            ),
        )
        composeRule.setContent {
            HomeOrdersScreen(
                repository = repository,
                revision = OrderRevision(2L, now),
                store = StoreSettings(name = "Cemilin", timeZone = TimeZoneSetting.Wita),
                now = { now },
                onOpenOrder = {},
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("7").assertIsDisplayed()
        composeRule.onNodeWithText("3").assertIsDisplayed()
        composeRule.onNodeWithTag("home-order-1").assertIsDisplayed()
        composeRule.onNodeWithTag("home-order-2").assertDoesNotExist()
        assertEquals(HistoryFilter.Today.window(zone, now), repository.windows.last())

        composeRule.onNodeWithTag("history-filter-Week").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("home-order-2").assertIsDisplayed()
        assertEquals(HistoryFilter.Week.window(zone, now), repository.windows.last())
    }
}

internal fun savedOrder(id: Long, createdAt: Long) = OrderWithItems(
    order = OrderEntity(
        id = id,
        customerName = "Pelanggan $id",
        customerPhone = "",
        dateText = "",
        mode = "CatalogOrder",
        paymentMethod = "QRIS",
        instructions = "",
        discountIdr = "",
        shippingIdr = "",
        taxPercent = "",
        customChargeAmount = "",
        customChargeDesc = "",
        grandTotal = id * 1_000L,
        createdAt = createdAt,
        updatedAt = createdAt,
    ),
    items = emptyList(),
)

internal class RecordingOrderRepository(
    var rows: List<OrderWithItems> = emptyList(),
    var totals: OrderTotals = OrderTotals(),
    var revision: OrderRevision = OrderRevision(0, 0),
) : OrderRepository {
    val windows = mutableListOf<HistoryWindow?>()

    override fun observeRevision(): Flow<OrderRevision> = flowOf(revision)

    override fun observeTotals(): Flow<OrderTotals> = flowOf(totals)

    override fun observeChart(start: Long, end: Long): Flow<List<OrderChartPoint>> = flowOf(
        rows.filter { it.order.createdAt in start until end }
            .map { OrderChartPoint(it.order.createdAt, it.order.grandTotal) },
    )

    override suspend fun countOrders(start: Long, end: Long): Int {
        windows += HistoryWindow(start, end)
        return rows.count { it.order.createdAt in start until end }
    }

    override suspend fun pageOrders(
        start: Long,
        end: Long,
        cursor: OrderCursor?,
        limit: Int,
    ): List<OrderWithItems> = rows
        .filter { it.order.createdAt in start until end }
        .sortedWith(
            compareByDescending<OrderWithItems> { it.order.createdAt }
                .thenByDescending { it.order.id },
        )
        .filter { row ->
            cursor == null ||
                row.order.createdAt < cursor.createdAt ||
                (row.order.createdAt == cursor.createdAt && row.order.id < cursor.id)
        }
        .take(limit)

    override suspend fun load(id: Long): Pair<Long, CreateOrderUiState>? = null
    override suspend fun save(state: CreateOrderUiState, id: Long?): Long = 0L
    override suspend fun delete(id: Long): Boolean = false
    override fun observeStoreSettings(): Flow<StoreSettings> = flowOf(StoreSettings())
    override suspend fun storeSettings(): StoreSettings = StoreSettings()
    override suspend fun saveStoreSettings(settings: StoreSettings) = Unit
    override suspend fun deleteStoreSettings(): Boolean = false
}
