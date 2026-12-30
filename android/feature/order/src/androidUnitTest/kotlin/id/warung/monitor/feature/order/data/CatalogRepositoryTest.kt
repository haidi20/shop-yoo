package id.warung.monitor.feature.order.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.RoomSyncTombstoneRecorder
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Dev builds seed the sample catalog once; production never inserts it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class CatalogRepositoryTest {

    private lateinit var database: MonitorDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun dev_mode_seeds_the_default_catalog_once_on_the_first_emission() = runTest {
        val repository = RoomCatalogRepository(database.catalog(), seedDefaults = true)

        val emitted = repository.observeAll().first()

        assertEquals(defaultPempekCatalog().map { it.name }, emitted.map { it.name })
        assertEquals(defaultPempekCatalog().map { it.price }, emitted.map { it.price })
        assertEquals(true, database.catalog().seeded())
    }

    @Test
    fun production_mode_never_seeds_even_when_the_table_is_empty() = runTest {
        val repository = RoomCatalogRepository(database.catalog(), seedDefaults = false)

        assertTrue(repository.observeAll().first().isEmpty())
        assertTrue(repository.all().isEmpty())
        assertEquals(0, database.catalog().count())
        assertEquals(null, database.catalog().seeded())
    }

    @Test
    fun dev_seed_is_not_repeated_after_the_catalog_is_emptied() = runTest {
        val repository = RoomCatalogRepository(database.catalog(), seedDefaults = true)
        val first = repository.observeAll().first()

        first.forEach { repository.delete(it.id) }

        assertTrue(repository.observeAll().first().isEmpty())
    }

    @Test
    fun upsert_adds_at_the_end_and_updates_in_place() = runTest {
        val repository = RoomCatalogRepository(database.catalog(), seedDefaults = false)
        val product = defaultPempekCatalog().first().copy(id = "p1")

        repository.upsert(product)
        repository.upsert(product.copy(name = "Nama baru", price = 12_000L))

        val stored = repository.all()
        assertEquals(1, stored.size)
        assertEquals("Nama baru", stored.single().name)
        assertEquals(12_000L, stored.single().price)
        assertEquals(1, database.catalog().all().single().position)
    }

    @Test
    fun repeated_upsert_in_one_millisecond_gets_a_newer_lww_version() = runTest {
        val repository = RoomCatalogRepository(
            dao = database.catalog(),
            seedDefaults = false,
            now = { 1_000L },
        )
        val product = defaultPempekCatalog().first().copy(id = "p1")

        repository.upsert(product)
        repository.upsert(product.copy(name = "Nama baru"))

        assertEquals(1_001L, database.catalog().find("p1")?.updatedAt)
    }

    @Test
    fun recreating_same_product_in_one_millisecond_is_newer_than_its_tombstone() = runTest {
        val repository = RoomCatalogRepository(
            dao = database.catalog(),
            seedDefaults = false,
            syncTombstones = RoomSyncTombstoneRecorder(database.sync()),
            now = { 1_000L },
        )
        val product = defaultPempekCatalog().first().copy(id = "p1")

        repository.upsert(product)
        assertTrue(repository.delete("p1"))
        repository.upsert(product.copy(name = "Dibuat ulang"))

        assertEquals(1_001L, database.sync().tombstone("catalog", "p1")?.deletedAt)
        assertEquals(1_002L, database.catalog().find("p1")?.updatedAt)
    }

    @Test
    fun delete_removes_one_product_and_reports_it() = runTest {
        val repository = RoomCatalogRepository(database.catalog(), seedDefaults = false)
        val product = defaultPempekCatalog().first().copy(id = "p1")
        repository.upsert(product)

        assertTrue(repository.delete("p1"))
        assertFalse(repository.delete("p1"))
        assertTrue(repository.all().isEmpty())
    }

    @Test
    fun materials_stay_in_catalog_and_out_of_the_order_picker() = runTest {
        val repository = RoomCatalogRepository(database.catalog(), seedDefaults = false)
        val sellable = defaultPempekCatalog().first().copy(id = "jual")
        val material = defaultPempekCatalog().first().copy(
            id = "bahan",
            name = "Gula pasir",
            price = 0L,
            visibleInOrder = false,
            purchaseUnit = "kg",
        )

        repository.upsert(sellable)
        repository.upsert(material)

        assertEquals(listOf("jual", "bahan"), repository.all().map { it.id })
        assertEquals(listOf("jual", "bahan"), repository.observeAll().first().map { it.id })
        assertEquals(listOf("jual"), repository.allOrderCatalog().map { it.id })
        assertEquals(listOf("jual"), repository.observeOrderCatalog().first().map { it.id })
        assertEquals("kg", repository.all().first { it.id == "bahan" }.purchaseUnit)
    }
}
