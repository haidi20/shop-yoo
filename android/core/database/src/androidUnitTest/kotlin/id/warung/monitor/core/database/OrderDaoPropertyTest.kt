package id.warung.monitor.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.util.Locale
import kotlin.random.Random
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Property/differential test for the Room queries used by Home and history.
 *
 * A fixed seed makes the run reproducible. The SQL results are compared with
 * an independent in-memory oracle for totals, the chart, count, and complete
 * keyset pagination over hundreds of randomized half-open windows.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OrderDaoPropertyTest {

    private lateinit var database: MonitorDatabase
    private lateinit var dao: OrderDao

    private data class SeedOrder(
        val id: Long,
        val createdAt: Long,
        val total: Long,
        val phone: String,
        val itemCount: Int,
    )

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = database.orders()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun sql_totals_chart_and_keyset_paging_match_an_in_memory_oracle() = runTest {
        val random = Random(0x5EED_2026)
        val orders = seedOrders(random)

        assertGlobalTotalsMatchOracle(orders)

        repeat(PROPERTY_CASES) { case ->
            val start = BASE_MILLIS + random.nextInt(-2, 32) * DAY_MILLIS +
                random.nextInt(0, 24) * HOUR_MILLIS
            val spanDays = if (random.nextInt(10) == 0) 35 else random.nextInt(0, 12)
            val end = start + spanDays * DAY_MILLIS + random.nextInt(0, 24) * HOUR_MILLIS
            val pageSize = random.nextInt(1, 17)

            val expected = orders
                .filter { it.createdAt >= start && it.createdAt < end }
                .sortedWith(
                    compareByDescending<SeedOrder> { it.createdAt }
                        .thenByDescending { it.id },
                )
            val context = "case=$case window=[$start,$end) pageSize=$pageSize"

            assertEquals(
                "$context count mismatch",
                expected.size,
                dao.countInRange(start, end),
            )

            val expectedChart = expected
                .sortedWith(compareBy<SeedOrder> { it.createdAt }.thenBy { it.id })
                .map { it.createdAt to it.total }
            val actualChart = dao.observeChart(start, end).first()
                .map { it.createdAt to it.grandTotal }
            assertEquals("$context chart mismatch", expectedChart, actualChart)

            val walked = mutableListOf<OrderWithItems>()
            var page = dao.pageFirst(start, end, pageSize)
            var pageGuard = 0
            while (page.isNotEmpty()) {
                assertTrue(
                    "$context keyset did not advance after ${walked.size} rows",
                    pageGuard <= orders.size,
                )
                walked += page
                pageGuard += 1
                if (page.size < pageSize) break
                val cursor = page.last().order
                page = dao.pageAfter(
                    start = start,
                    end = end,
                    cursorCreatedAt = cursor.createdAt,
                    cursorId = cursor.id,
                    limit = pageSize,
                )
            }

            assertEquals(
                "$context keyset order mismatch",
                expected.map { it.id },
                walked.map { it.order.id },
            )
            assertEquals(
                "$context keyset returned duplicate ids",
                walked.size,
                walked.map { it.order.id }.toSet().size,
            )
            val expectedItems = expected.associate { it.id to it.itemCount }
            walked.forEach { row ->
                assertEquals(
                    "$context item count for order ${row.order.id}",
                    expectedItems.getValue(row.order.id),
                    row.items.size,
                )
            }
        }
    }

    private suspend fun seedOrders(random: Random): List<SeedOrder> {
        val phones = listOf(
            "",
            "   ",
            "\t",
            "\n",
            "628111",
            " 628111 ",
            "628222",
            "AbC",
            " abc ",
        )
        val products = listOf("Pempek", "Pemsoy", "Kerupuk")
        val seeds = mutableListOf<SeedOrder>()

        repeat(SEEDED_ORDERS) { index ->
            val createdAt = BASE_MILLIS + (index % 30) * DAY_MILLIS +
                (index % 5) * HOUR_MILLIS
            val total = random.nextInt(0, 1_000_001).toLong()
            val phone = phones[random.nextInt(phones.size)]
            val itemCount = random.nextInt(0, 3)
            val items = List(itemCount) { position ->
                val name = products[random.nextInt(products.size)]
                OrderItemEntity(
                    orderId = 0,
                    productId = "p-$name",
                    name = name,
                    subtitle = null,
                    price = random.nextInt(1_000, 50_001).toLong(),
                    qty = random.nextInt(0, 5),
                    badgeLabel = name.take(2),
                    position = position,
                )
            }
            val id = dao.insert(
                OrderEntity(
                    customerName = "Pelanggan $index",
                    customerPhone = phone,
                    dateText = "",
                    mode = "CatalogOrder",
                    paymentMethod = "Tunai",
                    instructions = "",
                    discountIdr = "",
                    shippingIdr = "",
                    taxPercent = "",
                    customChargeAmount = "",
                    customChargeDesc = "",
                    grandTotal = total,
                    createdAt = createdAt,
                    updatedAt = createdAt + index,
                ),
                items,
            )
            seeds += SeedOrder(id, createdAt, total, phone, itemCount)
        }
        return seeds
    }

    private suspend fun assertGlobalTotalsMatchOracle(orders: List<SeedOrder>) {
        val normalizedPhones = orders.map { normalizePhone(it.phone) }
        val distinctPhones = normalizedPhones.filter { it.isNotEmpty() }.toSet().size
        val anonymousOrders = normalizedPhones.count { it.isEmpty() }
        val totals = dao.observeTotals().first()

        assertEquals("order count", orders.size, totals.orderCount)
        assertEquals("revenue", orders.sumOf { it.total }, totals.revenue)
        assertEquals("distinct phone count", distinctPhones, totals.distinctPhones)
        assertEquals("anonymous order count", anonymousOrders, totals.anonymousOrders)
    }

    private fun normalizePhone(raw: String): String = raw
        .trim { it == ' ' || it == '\t' || it == '\n' || it == '\r' }
        .lowercase(Locale.ROOT)

    private companion object {
        const val PROPERTY_CASES = 300
        const val SEEDED_ORDERS = 220
        const val BASE_MILLIS = 1_797_681_600_000L
        const val HOUR_MILLIS = 3_600_000L
        const val DAY_MILLIS = 86_400_000L
    }
}
