package id.warung.monitor.feature.order.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferEntry
import id.warung.monitor.feature.order.domain.TransferPurchase
import id.warung.monitor.feature.order.domain.TransferPurchaseItem
import id.warung.monitor.feature.order.domain.TransferRow
import id.warung.monitor.feature.order.domain.TransferTombstone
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
class TransferWriterPurchaseTest {

    private lateinit var database: MonitorDatabase
    private lateinit var writer: TransferWriter

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
        writer = TransferWriter(
            database = database,
            localDeviceId = { "android-local" },
            now = { 9_000L },
            uidFactory = { "generated-uid" },
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun purchase(
        uid: String = "purchase-uid-1",
        id: Long = 0L,
        supplier: String = "  Toko Sinar  ",
        total: Long = 42_500L,
        updatedAt: Long = 1_000L,
    ) = TransferPurchase(
        id = id,
        uid = uid,
        supplierName = supplier,
        purchasedAt = 500L,
        itemsTotal = total,
        shippingIdr = 1_000L,
        discountIdr = 500L,
        totalIdr = total + 500L,
        paidIdr = 20_000L,
        note = "Gula",
        createdAt = 400L,
        updatedAt = updatedAt,
        deviceId = "android-remote",
    )

    private fun item(
        purchaseUid: String = "purchase-uid-1",
        name: String = "Gula pasir",
        unitPrice: Long = 17_000L,
        position: Long = 0L,
    ) = TransferPurchaseItem(
        id = 77L,
        purchaseId = 12L,
        purchaseUid = purchaseUid,
        productId = "p1",
        name = name,
        unit = "kg",
        qtyMilli = 2_500L,
        unitPrice = unitPrice,
        subtotal = 42_500L,
        position = position,
    )

    private fun batch(vararg entries: TransferEntry) = TransferBatch(
        entries = entries.toList(),
        skipped = 0,
        lastLine = entries.size,
        finished = true,
    )

    private fun count(table: String): Int =
        database.openHelper.readableDatabase.query("SELECT COUNT(*) FROM $table").use { cursor ->
            cursor.moveToFirst()
            cursor.getInt(0)
        }

    @Test
    fun writes_purchase_and_items_and_recomputes_supplier_key() = runTest {
        val written = writer.write(
            batch(
                TransferEntry.Insert(TransferRow.Purchase(purchase())),
                TransferEntry.Insert(TransferRow.PurchaseItem(item(position = 1L))),
                TransferEntry.Insert(
                    TransferRow.PurchaseItem(item(name = "Telur", unitPrice = 20_000L, position = 0L)),
                ),
            ),
        )

        assertEquals(3, written)
        val saved = database.purchases().findByUid("purchase-uid-1")
        assertNotNull(saved)
        assertEquals("toko-sinar", saved!!.purchase.supplierKey)
        assertEquals("  Toko Sinar  ", saved.purchase.supplierName)
        assertEquals("android-remote", saved.purchase.updatedBy)
        assertEquals(2, saved.items.size)
        assertEquals(listOf("Telur", "Gula pasir"), saved.items.sortedBy { it.position }.map { it.name })
        assertEquals(setOf(saved.purchase.id), saved.items.map { it.purchaseId }.toSet())
    }

    @Test
    fun replacing_a_purchase_clears_old_items_and_resolves_the_local_parent() = runTest {
        writer.write(
            batch(
                TransferEntry.Insert(TransferRow.Purchase(purchase())),
                TransferEntry.Insert(TransferRow.PurchaseItem(item(name = "Gula lama"))),
            ),
        )
        val localId = database.purchases().findByUid("purchase-uid-1")!!.purchase.id

        writer.write(
            batch(
                TransferEntry.Replace(
                    TransferRow.Purchase(
                        purchase(
                            id = 0L,
                            supplier = "Pasar Pagi",
                            total = 20_000L,
                            updatedAt = 2_000L,
                        ),
                    ),
                ),
                TransferEntry.Insert(
                    TransferRow.PurchaseItem(
                        item(name = "Telur baru", unitPrice = 20_000L)
                            .copy(subtotal = 20_000L),
                    ),
                ),
            ),
        )

        val saved = database.purchases().findByUid("purchase-uid-1")
        assertNotNull(saved)
        assertEquals(localId, saved!!.purchase.id)
        assertEquals("pasar-pagi", saved.purchase.supplierKey)
        assertEquals("Pasar Pagi", saved.purchase.supplierName)
        assertEquals(20_500L, saved.purchase.totalIdr)
        assertEquals(listOf("Telur baru"), saved.items.map { it.name })
        assertEquals(1, count("purchase_items"))
    }

    @Test
    fun purchase_tombstone_removes_parent_children_and_records_the_delete() = runTest {
        writer.write(
            batch(
                TransferEntry.Insert(TransferRow.Purchase(purchase())),
                TransferEntry.Insert(TransferRow.PurchaseItem(item())),
            ),
        )
        assertEquals(1, count("purchases"))
        assertEquals(1, count("purchase_items"))

        writer.write(
            batch(
                TransferEntry.Delete(
                    TransferRow.Tombstone(
                        TransferTombstone(
                            table = "purchases",
                            key = "purchase-uid-1",
                            deletedAt = 5_000L,
                            deviceId = "android-remote",
                        ),
                    ),
                ),
            ),
        )

        assertNull(database.purchases().findByUid("purchase-uid-1"))
        assertEquals(0, count("purchases"))
        assertEquals(0, count("purchase_items"))
        val tombstone = database.sync().tombstone("purchases", "purchase-uid-1")
        assertNotNull(tombstone)
        assertEquals(5_000L, tombstone!!.deletedAt)
        assertEquals("android-remote", tombstone.deviceId)
    }
}
