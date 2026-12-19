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
    fun observe_all_returns_newest_update_first() = runTest {
        dao.insert(order(1_000L, updatedAt = 10L), emptyList())
        dao.insert(order(2_000L, updatedAt = 20L), emptyList())

        val all = dao.observeAll().first()
        assertEquals(listOf(2_000L, 1_000L), all.map { it.order.grandTotal })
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
