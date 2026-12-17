package id.warung.monitor.feature.order.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.CustomerInfo
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.OrderScreenMode
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import id.warung.monitor.feature.order.domain.buildOrderText
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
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
class OrderRepositoryTest {

    private lateinit var database: MonitorDatabase
    private lateinit var repository: RoomOrderRepository
    private var clock = 1_000L

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
        repository = RoomOrderRepository(database.orders(), database.storeSettings()) { clock }
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun state() = CreateOrderUiState(
        customer = CustomerInfo(name = "Ahmad", phone = "628111"),
        selectedItems = listOf(OrderItem(defaultPempekCatalog().first(), 2)),
        paymentMethod = "QRIS",
        shippingIdr = "10000",
    )

    @Test
    fun save_then_load_round_trips_the_form() = runTest {
        val id = repository.save(state())

        val loaded = repository.load(id)
        assertEquals(id, loaded?.first)
        val restored = loaded?.second
        assertEquals("Ahmad", restored?.customer?.name)
        assertEquals("QRIS", restored?.paymentMethod)
        assertEquals("10000", restored?.shippingIdr)
        assertEquals(2, restored?.selectedItems?.single()?.qty)
        assertEquals(state().grandTotal, restored?.grandTotal)
    }

    @Test
    fun saving_with_an_id_updates_instead_of_duplicating() = runTest {
        val id = repository.save(state())
        clock = 2_000L

        val same = repository.save(state().copy(paymentMethod = "COD"), id)

        assertEquals(id, same)
        assertEquals(1, database.orders().count())
        assertEquals("COD", repository.load(id)?.second?.paymentMethod)
        val row = database.orders().all().single().order
        assertEquals(id, row.id)
        assertEquals(1_000L, row.createdAt)
        assertEquals(2_000L, row.updatedAt)
    }

    @Test
    fun saving_with_a_deleted_id_inserts_a_fresh_order() = runTest {
        val id = repository.save(state())
        repository.delete(id)

        val newId = repository.save(state(), id)

        assertTrue(newId != id)
        assertEquals(1, database.orders().count())
    }

    @Test
    fun delete_removes_the_order_from_the_history_flow() = runTest {
        val id = repository.save(state())

        assertTrue(repository.delete(id))
        assertNull(repository.load(id))
        assertEquals(0, repository.observeAll().first().size)
    }

    @Test
    fun charge_mode_order_keeps_the_free_amount() = runTest {
        val id = repository.save(
            CreateOrderUiState(
                mode = OrderScreenMode.ChargeWithoutCatalog,
                customChargeAmount = "50000",
                customChargeDesc = "Ongkos kirim khusus",
            ),
        )

        val restored = repository.load(id)?.second
        assertEquals(OrderScreenMode.ChargeWithoutCatalog, restored?.mode)
        assertEquals("50000", restored?.customChargeAmount)
        assertEquals(50_000L, restored?.grandTotal)
    }

    @Test
    fun store_settings_default_then_round_trip_through_the_repository() = runTest {
        assertEquals(StoreSettings(), repository.storeSettings())

        val saved = StoreSettings(
            name = "Warung A",
            phone = "0812",
            tiktok = "warunga",
            showPhone = false,
            showTiktok = true,
        )
        repository.saveStoreSettings(saved)

        assertEquals(saved, repository.storeSettings())
        assertEquals(saved, repository.observeStoreSettings().first())
    }

    @Test
    fun deleting_store_settings_falls_back_to_the_default() = runTest {
        repository.saveStoreSettings(StoreSettings(name = "Warung A", phone = "0812"))

        assertTrue(repository.deleteStoreSettings())

        assertEquals(StoreSettings(), repository.storeSettings())
        assertEquals(StoreSettings(), repository.observeStoreSettings().first())
        assertFalse(repository.deleteStoreSettings())
    }

    @Test
    fun shared_saved_order_uses_the_receipt_format_and_the_store_zone() = runTest {
        val id = repository.save(state())
        val saved = database.orders().find(id)!!
        val store = StoreSettings(
            name = "Warung A",
            phone = "0812",
            tiktok = "warunga",
            showTiktok = false,
            timeZone = TimeZoneSetting.Wita,
        )

        val receiptState = OrderMapper.toReceiptState(saved, store)
        val text = buildOrderText(receiptState, store)

        assertTrue(text.startsWith("*WARUNG A*"))
        assertTrue(text.contains("WA: 0812"))
        assertFalse(text.contains("TikTok:"))
        // Date only: the receipt drops the clock from the zone format.
        val dateOnly = store.timeZone.format(1_000L).substringBeforeLast(' ')
        val dateLine = text.lines().single { it.startsWith("Tgl Pesanan") }
        assertTrue(dateLine.endsWith(": $dateOnly"))
        assertFalse(text.contains(": ${store.timeZone.format(1_000L)}"))
        assertTrue(text.contains("Pempek bulat"))
        val qtyLine = text.lines().single { it.startsWith("2x") }
        assertEquals(31, qtyLine.length)
        assertTrue(qtyLine.endsWith("160.000"))
        assertTrue(text.contains("Subtotal    : Rp 160.000"))
        assertTrue(text.contains("*Total Harga : Rp 170.000*"))
        assertTrue(text.endsWith("TERIMA KASIH SUDAH ORDER\n"))
    }
}
