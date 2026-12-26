package id.warung.monitor.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OrderDaoTest {

    private lateinit var database: MonitorDatabase
    private lateinit var dao: OrderDao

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

    private fun order(total: Long, updatedAt: Long = 1L) = OrderEntity(
        customerName = "Ahmad",
        customerPhone = "628111",
        dateText = "15 Desember 2026",
        mode = "CatalogOrder",
        paymentMethod = "QRIS",
        instructions = "",
        discountIdr = "",
        shippingIdr = "",
        taxPercent = "",
        customChargeAmount = "",
        customChargeDesc = "",
        grandTotal = total,
        createdAt = updatedAt,
        updatedAt = updatedAt,
    )

    private fun item(name: String, qty: Int, position: Int = 0) = OrderItemEntity(
        orderId = 0,
        productId = "p-$name",
        name = name,
        subtitle = null,
        price = 10_000L,
        qty = qty,
        badgeLabel = name.take(2),
        position = position,
    )

    @Test
    fun insert_stores_the_order_with_its_lines() = runTest {
        val id = dao.insert(order(20_000L), listOf(item("Pempek", 2)))

        val saved = dao.find(id)
        assertNotNull(saved)
        assertEquals(20_000L, saved?.order?.grandTotal)
        assertEquals(1, saved?.items?.size)
        assertEquals(id, saved?.items?.single()?.orderId)
        assertEquals(2, saved?.items?.single()?.qty)
    }

    @Test
    fun upsert_imported_replaces_the_same_id_and_rewrites_lines() = runTest {
        val id = dao.insert(order(20_000L), listOf(item("Pempek", 2)))

        // The file carries the exported id and older line ids; both are
        // written as-is for the order and dropped for the lines.
        dao.upsertImported(
            order(30_000L, updatedAt = 5L).copy(id = id),
            listOf(item("Pempek", 3).copy(id = 99, orderId = id)),
        )

        val saved = dao.find(id)
        assertEquals(30_000L, saved?.order?.grandTotal)
        assertEquals(1, saved?.items?.size)
        assertEquals(3, saved?.items?.single()?.qty)
        assertEquals(id, saved?.items?.single()?.orderId)
        assertEquals("the import must not add a second row", 1, dao.count())
    }

    @Test
    fun upsert_imported_keeps_the_file_id_for_a_new_row() = runTest {
        dao.upsertImported(
            order(5_000L).copy(id = 42),
            listOf(item("Kerupuk", 1).copy(orderId = 42)),
        )

        assertNotNull(dao.find(42))
        assertEquals(1, dao.find(42)?.items?.size)
    }

    @Test
    fun all_returns_newest_update_first() = runTest {
        dao.insert(order(1_000L, updatedAt = 10L), emptyList())
        dao.insert(order(2_000L, updatedAt = 20L), emptyList())

        val all = dao.all()
        assertEquals(listOf(2_000L, 1_000L), all.map { it.order.grandTotal })
    }

    @Test
    fun revision_is_one_row_with_count_and_newest_update() = runTest {
        val empty = dao.observeRevision().first()
        assertEquals(0L, empty.count)
        assertEquals(0L, empty.newest)

        dao.insert(order(1_000L, updatedAt = 10L), listOf(item("Pempek", 1)))
        dao.insert(order(2_000L, updatedAt = 30L), listOf(item("Kerupuk", 2)))
        dao.insert(order(3_000L, updatedAt = 20L), emptyList())

        val revision = dao.observeRevision().first()
        assertEquals(3L, revision.count)
        assertEquals(30L, revision.newest)
    }

    @Test
    fun totals_count_revenue_distinct_phones_and_anonymous_orders() = runTest {
        dao.insert(order(10_000L).copy(customerPhone = "628111"), emptyList())
        dao.insert(order(20_000L).copy(customerPhone = " 628111 "), emptyList())
        dao.insert(order(5_000L).copy(customerPhone = "628222"), emptyList())
        dao.insert(order(7_000L).copy(customerPhone = ""), emptyList())
        dao.insert(order(3_000L).copy(customerPhone = "   "), emptyList())

        val totals = dao.observeTotals().first()

        assertEquals(5, totals.orderCount)
        assertEquals(45_000L, totals.revenue)
        assertEquals(2, totals.distinctPhones)
        assertEquals(2, totals.anonymousOrders)
    }

    @Test
    fun totals_on_empty_table_are_zero() = runTest {
        val totals = dao.observeTotals().first()

        assertEquals(0, totals.orderCount)
        assertEquals(0L, totals.revenue)
        assertEquals(0, totals.distinctPhones)
        assertEquals(0, totals.anonymousOrders)
    }

    @Test
    fun chart_returns_points_inside_the_half_open_range_oldest_first() = runTest {
        dao.insert(order(1_000L).copy(createdAt = 100L), emptyList())
        dao.insert(order(2_000L).copy(createdAt = 200L), emptyList())
        dao.insert(order(3_000L).copy(createdAt = 300L), emptyList())

        val chart = dao.observeChart(100L, 300L).first()

        assertEquals(
            listOf(100L to 1_000L, 200L to 2_000L),
            chart.map { it.createdAt to it.grandTotal },
        )
    }

    @Test
    fun keyset_paging_walks_created_at_desc_then_id_desc_without_gaps_or_repeats() = runTest {
        val first = dao.insert(order(1_000L).copy(createdAt = 100L), emptyList())
        val second = dao.insert(order(2_000L).copy(createdAt = 200L), emptyList())
        val third = dao.insert(order(3_000L).copy(createdAt = 200L), emptyList())
        val fourth = dao.insert(
            order(4_000L).copy(createdAt = 300L),
            listOf(item("Pempek", 1)),
        )
        dao.insert(order(5_000L).copy(createdAt = 400L), emptyList())
        dao.insert(order(6_000L).copy(createdAt = 50L), emptyList())

        val pageOne = dao.pageFirst(100L, 400L, limit = 2)
        assertEquals(listOf(fourth, third), pageOne.map { it.order.id })
        assertEquals(1, pageOne.first().items.size)

        val pageTwo = dao.pageAfter(
            start = 100L,
            end = 400L,
            cursorCreatedAt = 200L,
            cursorId = third,
            limit = 2,
        )
        assertEquals(listOf(second, first), pageTwo.map { it.order.id })

        val pageThree = dao.pageAfter(
            start = 100L,
            end = 400L,
            cursorCreatedAt = 100L,
            cursorId = first,
            limit = 2,
        )
        assertEquals(emptyList<Long>(), pageThree.map { it.order.id })
    }

    @Test
    fun count_in_range_matches_the_same_half_open_window() = runTest {
        dao.insert(order(1_000L).copy(createdAt = 100L), emptyList())
        dao.insert(order(2_000L).copy(createdAt = 300L), emptyList())
        dao.insert(order(3_000L).copy(createdAt = 300L), emptyList())
        dao.insert(order(4_000L).copy(createdAt = 400L), emptyList())

        assertEquals(3, dao.countInRange(100L, 400L))
    }

    @Test
    fun replace_rewrites_lines_and_keeps_the_order_id() = runTest {
        val id = dao.insert(order(10_000L), listOf(item("Lama", 1)))

        val updated = dao.replace(
            order(15_000L, updatedAt = 5L).copy(id = id),
            listOf(item("Baru", 3)),
        )

        assertEquals(1, updated)
        val saved = dao.find(id)
        assertEquals(15_000L, saved?.order?.grandTotal)
        assertEquals(listOf("Baru"), saved?.items?.map { it.name })
        assertEquals(3, saved?.items?.single()?.qty)
    }

    @Test
    fun delete_removes_the_order_and_cascades_to_lines() = runTest {
        val id = dao.insert(order(10_000L), listOf(item("Pempek", 1)))

        assertEquals(1, dao.delete(id))
        assertNull(dao.find(id))
        assertEquals(0, dao.count())
        assertEquals(0, database.openHelper.readableDatabase.query(
            "SELECT COUNT(*) FROM order_items",
        ).use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        })
    }

    @Test
    fun replace_on_missing_order_changes_nothing() = runTest {
        val id = dao.insert(order(10_000L), listOf(item("Pempek", 1)))
        dao.delete(id)

        assertEquals(0, dao.replace(order(99_000L).copy(id = id), listOf(item("X", 1))))
        assertNull(dao.find(id))
    }
}
