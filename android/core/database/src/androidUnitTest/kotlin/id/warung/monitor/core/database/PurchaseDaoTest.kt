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
class PurchaseDaoTest {

    private lateinit var database: MonitorDatabase
    private lateinit var dao: PurchaseDao
    private var uidCounter = 0L

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = database.purchases()
        uidCounter = 0L
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun purchase(
        supplier: String = "Toko Sinar",
        supplierKey: String = "toko-sinar",
        purchasedAt: Long = 100L,
        total: Long = 20_000L,
        paid: Long = 15_000L,
        updatedAt: Long = 10L,
    ) = PurchaseEntity(
        uid = "uid-${uidCounter++}-$purchasedAt",
        supplierName = supplier,
        supplierKey = supplierKey,
        purchasedAt = purchasedAt,
        itemsTotal = total,
        shippingIdr = 0,
        discountIdr = 0,
        totalIdr = total,
        paidIdr = paid,
        note = "",
        createdAt = purchasedAt,
        updatedAt = updatedAt,
        updatedBy = "device-a",
    )

    private fun item(
        name: String,
        unit: String = "kg",
        qtyMilli: Long = 2_500L,
        unitPrice: Long = 8_000L,
        position: Int = 0,
    ) = PurchaseItemEntity(
        purchaseId = 0,
        productId = "p-$name",
        name = name,
        unit = unit,
        qtyMilli = qtyMilli,
        unitPrice = unitPrice,
        subtotal = 20_000L,
        position = position,
    )

    @Test
    fun insert_stores_the_purchase_with_sorted_lines() = runTest {
        val id = dao.insert(
            purchase(),
            listOf(item("Gula", position = 1), item("Telur", unit = "dus", position = 0)),
        )

        val saved = dao.find(id)
        assertNotNull(saved)
        assertEquals("Toko Sinar", saved?.purchase?.supplierName)
        assertEquals(listOf("Telur", "Gula"), saved?.items?.sortedBy { it.position }?.map { it.name })
        assertEquals(id, saved?.items?.single { it.name == "Gula" }?.purchaseId)
    }

    @Test
    fun replace_rewrites_lines_and_keeps_the_purchase_id() = runTest {
        val id = dao.insert(purchase(), listOf(item("Lama")))

        val updated = dao.replace(
            purchase(total = 30_000L, updatedAt = 20L).copy(id = id),
            listOf(item("Baru", unit = "pcs"), item("Kedua", unit = "dus", position = 1)),
        )

        assertEquals(1, updated)
        val saved = dao.find(id)
        assertEquals(30_000L, saved?.purchase?.totalIdr)
        assertEquals(listOf("Baru", "Kedua"), saved?.items?.map { it.name })
    }

    @Test
    fun upsert_imported_keeps_the_file_id_and_remaps_line_parents() = runTest {
        dao.upsertImported(
            purchase(total = 30_000L, updatedAt = 5L).copy(id = 42),
            listOf(item("Gula").copy(id = 99, purchaseId = 42)),
        )

        val saved = dao.find(42)
        assertNotNull(saved)
        assertEquals(1, saved?.items?.size)
        assertEquals(42L, saved?.items?.single()?.purchaseId)
        assertEquals(1, dao.count())
    }

    @Test
    fun all_is_sorted_newest_purchase_first() = runTest {
        dao.insert(purchase(purchasedAt = 100L), emptyList())
        dao.insert(purchase(purchasedAt = 300L), emptyList())
        dao.insert(purchase(purchasedAt = 200L), emptyList())

        assertEquals(
            listOf(300L, 200L, 100L),
            dao.observeAll().first().map { it.purchase.purchasedAt },
        )
        assertEquals(listOf(300L, 200L, 100L), dao.all().map { it.purchase.purchasedAt })
    }

    @Test
    fun recent_suppliers_are_grouped_by_key_and_ignore_legacy_blank_names() = runTest {
        dao.insert(purchase(supplier = "Toko Sinar", supplierKey = "toko-sinar", updatedAt = 10L), emptyList())
        dao.insert(purchase(supplier = "TOKO SINAR", supplierKey = "toko-sinar", updatedAt = 30L), emptyList())
        dao.insert(purchase(supplier = "Pasar Pagi", supplierKey = "pasar-pagi", updatedAt = 20L), emptyList())
        dao.insert(purchase(supplier = "", supplierKey = "", updatedAt = 50L), emptyList())

        val recent = dao.recentSuppliers(20)

        assertEquals(listOf("toko-sinar", "pasar-pagi"), recent.map { it.supplierKey })
        assertEquals(1, dao.countWithoutSupplier())
    }

    @Test
    fun price_history_returns_newest_matching_product_and_unit() = runTest {
        val first = dao.insert(
            purchase(purchasedAt = 100L),
            listOf(item("Gula", unit = "kg", unitPrice = 16_000L)),
        )
        val second = dao.insert(
            purchase(purchasedAt = 200L),
            listOf(item("Gula", unit = "kg", unitPrice = 17_000L)),
        )
        dao.insert(
            purchase(purchasedAt = 300L),
            listOf(item("Gula", unit = "gram", unitPrice = 18L)),
        )
        assertNotNull(first)
        assertNotNull(second)

        val history = dao.priceHistory("p-Gula", "kg", limit = 8)

        assertEquals(listOf(17_000L, 16_000L), history.map { it.unitPrice })
        assertEquals(listOf("kg", "kg"), history.map { it.unit })
    }

    @Test
    fun sync_changes_since_is_ordered_by_update_and_uid_lookup_works() = runTest {
        val id = dao.insert(
            purchase(purchasedAt = 100L, updatedAt = 20L).copy(uid = "uid-a"),
            emptyList(),
        )
        dao.insert(purchase(purchasedAt = 200L, updatedAt = 10L).copy(uid = "uid-b"), emptyList())

        assertEquals("uid-a", dao.findByUid("uid-a")?.purchase?.uid)
        assertEquals(listOf("uid-a"), dao.syncChangesSince(15L).map { it.purchase.uid })
        assertEquals(1, dao.setUpdatedBy("uid-a", "device-b"))
        assertEquals("device-b", dao.find(id)?.purchase?.updatedBy)
        assertNull(dao.findByUid("missing"))
    }
}
