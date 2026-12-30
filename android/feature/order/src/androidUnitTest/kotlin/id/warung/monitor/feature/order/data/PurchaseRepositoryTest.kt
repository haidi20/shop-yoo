package id.warung.monitor.feature.order.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.PurchaseEntity
import id.warung.monitor.core.database.RoomSyncTombstoneRecorder
import id.warung.monitor.feature.order.domain.PurchaseDraft
import id.warung.monitor.feature.order.domain.PurchaseDraftItem
import id.warung.monitor.feature.order.domain.PurchasePaymentStatus
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PurchaseRepositoryTest {

    private lateinit var database: MonitorDatabase
    private lateinit var repository: RoomPurchaseRepository
    private var clock = 1_000L
    private var localChanges = 0

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = RoomPurchaseRepository(
            dao = database.purchases(),
            syncTombstones = RoomSyncTombstoneRecorder(database.sync()),
            deviceId = { "device-a" },
            onLocalChange = { localChanges++ },
            now = { clock },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun draft(
        supplier: String = "  Toko Sinar  ",
        paid: Long = 100_000L,
    ) = PurchaseDraft(
        supplierName = supplier,
        purchasedAt = 1_750_000_000_000L,
        items = listOf(
            PurchaseDraftItem("p1", "Gula", "kg", qtyMilli = 2_500L, unitPrice = 17_000L),
            PurchaseDraftItem("p2", "Telur", "dus", qtyMilli = 1_000L, unitPrice = 52_000L),
        ),
        shippingIdr = 5_000L,
        discountIdr = 2_000L,
        paidIdr = paid,
        note = "  catatan  ",
    )

    @Test
    fun save_then_load_round_trips_supplier_items_totals_and_clamped_paid() = runTest {
        val id = repository.save(draft())

        val loaded = repository.load(id)
        assertEquals(id, loaded?.id)
        assertEquals("Toko Sinar", loaded?.supplierName)
        assertEquals("toko-sinar", loaded?.supplierKey)
        assertEquals(94_500L, loaded?.itemsTotal)
        assertEquals(97_500L, loaded?.totalIdr)
        assertEquals(97_500L, loaded?.paidIdr)
        assertEquals(PurchasePaymentStatus.Paid, loaded?.status)
        assertEquals("catatan", loaded?.note)
        assertEquals(listOf("Gula", "Telur"), loaded?.items?.map { it.name })
        assertEquals(listOf(42_500L, 52_000L), loaded?.items?.map { it.subtotal })
        assertEquals("device-a", database.purchases().find(id)?.purchase?.updatedBy)
        assertEquals(1, localChanges)
    }

    @Test
    fun update_keeps_id_uid_and_created_at_while_bumping_lww_timestamp() = runTest {
        val id = repository.save(draft())
        val original = database.purchases().find(id)!!.purchase
        clock = 2_000L

        val same = repository.save(draft(supplier = "Pasar Pagi", paid = 10_000L), id)

        assertEquals(id, same)
        val updated = database.purchases().find(id)!!.purchase
        assertEquals(original.uid, updated.uid)
        assertEquals(original.createdAt, updated.createdAt)
        assertEquals(2_000L, updated.updatedAt)
        assertEquals("pasar-pagi", updated.supplierKey)
        assertEquals(PurchasePaymentStatus.Partial, repository.load(id)?.status)
        assertEquals(1, database.purchases().count())
        assertEquals(2, localChanges)
    }

    @Test
    fun resaving_in_the_same_millisecond_advances_updated_at() = runTest {
        val id = repository.save(draft())
        repository.save(draft(supplier = "Pasar Pagi"), id)

        assertEquals(1_001L, database.purchases().find(id)?.purchase?.updatedAt)
    }

    @Test
    fun blank_supplier_is_rejected_before_any_write() = runTest {
        val failures = listOf("", "   ", "---").map { supplier ->
            runCatching { repository.save(draft(supplier = supplier)) }.exceptionOrNull()
        }

        assertTrue(failures.all { it is IllegalArgumentException })
        assertEquals(0, database.purchases().count())
        assertEquals(0, localChanges)
    }

    @Test
    fun delete_removes_purchase_and_writes_a_strictly_newer_tombstone() = runTest {
        val id = repository.save(draft())
        val uid = database.purchases().find(id)!!.purchase.uid

        assertTrue(repository.delete(id))
        assertFalse(repository.delete(id))

        assertNull(repository.load(id))
        assertEquals(1_001L, database.sync().tombstone("purchases", uid)?.deletedAt)
        assertEquals(2, localChanges)
    }

    @Test
    fun saving_with_a_deleted_id_inserts_a_fresh_purchase() = runTest {
        val id = repository.save(draft())
        repository.delete(id)

        val fresh = repository.save(draft(), id)

        assertTrue(fresh != id)
        assertEquals(1, database.purchases().count())
    }

    @Test
    fun recent_suppliers_are_limited_and_legacy_blank_rows_are_counted_only() = runTest {
        repository.save(draft(supplier = "Toko Sinar"))
        clock = 2_000L
        repository.save(draft(supplier = "Pasar Pagi"))
        database.purchases().insertPurchase(
            PurchaseEntity(
                uid = "legacy",
                supplierName = "",
                supplierKey = "",
                purchasedAt = 1L,
                itemsTotal = 0L,
                shippingIdr = 0L,
                discountIdr = 0L,
                totalIdr = 0L,
                paidIdr = 0L,
                note = "",
                createdAt = 1L,
                updatedAt = 1L,
            ),
        )

        assertEquals(listOf("Pasar Pagi", "Toko Sinar"), repository.recentSuppliers(20).map { it.name })
        assertEquals(1, repository.recentSuppliers(1).size)
        assertTrue(repository.recentSuppliers(0).isEmpty())
        assertEquals(1, repository.countWithoutSupplier())
        assertEquals(3, repository.observeAll().first().size)
    }
}
