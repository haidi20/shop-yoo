package id.warung.monitor.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CatalogDaoTest {

    private lateinit var database: MonitorDatabase
    private lateinit var dao: CatalogDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = database.catalog()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun product(id: String, position: Int) = CatalogProductEntity(
        id = id,
        name = "Produk $id",
        subtitle = null,
        price = 10_000L,
        badgeLabel = "P$id",
        badgeColor1 = 0xFF25D366.toInt(),
        badgeColor2 = 0xFF0B6B33.toInt(),
        position = position,
    )

    @Test
    fun seed_runs_once_and_is_marked() = runTest {
        val defaults = listOf(product("1", 1), product("2", 2))

        dao.seedIfUnseeded(defaults)
        dao.seedIfUnseeded(defaults)

        assertEquals(2, dao.all().size)
        assertEquals(true, dao.seeded())
    }

    @Test
    fun an_emptied_catalog_is_not_seeded_again() = runTest {
        dao.seedIfUnseeded(listOf(product("1", 1)))

        assertEquals(1, dao.delete("1"))
        dao.seedIfUnseeded(listOf(product("1", 1)))

        assertEquals(0, dao.all().size)
        assertEquals(true, dao.seeded())
    }

    @Test
    fun flow_orders_by_position_and_upsert_replaces_the_row() = runTest {
        dao.upsert(product("b", 2))
        dao.upsert(product("a", 1))

        assertEquals(listOf("a", "b"), dao.observeAll().first().map { it.id })

        dao.upsert(product("a", 1).copy(name = "Nama baru", price = 99_000L))

        val renamed = dao.observeAll().first().first { it.id == "a" }
        assertEquals("Nama baru", renamed.name)
        assertEquals(99_000L, renamed.price)
        assertEquals(2, dao.maxPosition())
    }

    @Test
    fun delete_reports_whether_a_row_existed() = runTest {
        dao.upsert(product("a", 1))

        assertEquals(1, dao.delete("a"))
        assertEquals(0, dao.delete("a"))
        assertNull(dao.seeded())
        assertFalse(dao.all().isNotEmpty())
    }

    @Test
    fun report_visibility_defaults_on_and_can_be_toggled() = runTest {
        dao.upsert(product("a", 1))
        assertEquals(true, dao.all().first().showInReport)

        assertEquals(1, dao.setShowInReport("a", false))
        assertEquals(false, dao.all().first().showInReport)

        assertEquals(1, dao.setShowInReport("a", true))
        assertEquals(true, dao.all().first().showInReport)
        assertEquals(0, dao.setShowInReport("missing", false))
    }

    @Test
    fun purchase_fields_default_safely_and_order_visibility_filters_materials() = runTest {
        dao.upsert(product("jual", 1))
        dao.upsert(product("bahan", 2).copy(visibleInOrder = false, purchaseUnit = "kg"))

        val all = dao.all()
        assertEquals(true, all.first { it.id == "jual" }.visibleInOrder)
        assertEquals("pcs", all.first { it.id == "jual" }.purchaseUnit)
        assertEquals(false, all.first { it.id == "bahan" }.visibleInOrder)
        assertEquals("kg", all.first { it.id == "bahan" }.purchaseUnit)
        assertEquals(listOf("jual"), dao.orderVisible().map { it.id })
    }
}
