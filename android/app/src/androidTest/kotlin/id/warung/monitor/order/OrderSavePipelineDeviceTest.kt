package id.warung.monitor.order

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.feature.order.data.RoomOrderRepository
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.CustomerInfo
import id.warung.monitor.feature.order.domain.HistoryFilter
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
import id.warung.monitor.feature.order.domain.instantOnDay
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Test

/**
 * Device E2E for the order save journey after the KMP date migration.
 *
 * Steps: create a fresh WAL Room file -> save an order on a future day ->
 * close and reopen the database -> read it back -> edit without changing the
 * picker -> edit with a second future day. Assertions cover the persisted
 * `created_at`, `updated_at`, rebuilt Indonesian label, history window, and
 * row count so a duplicate or date clamp cannot pass unnoticed.
 */
class OrderSavePipelineDeviceTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "order-save-e2e.db"
    private var database: MonitorDatabase? = null

    @Before
    fun setUp() {
        closeAndDelete()
    }

    @After
    fun tearDown() {
        closeAndDelete()
    }

    @Test
    fun future_dated_order_survives_room_reopen_and_edit_without_losing_its_clock() = runBlocking {
        val zone: TimeZone = TimeZoneSetting.Wita.zone
        val firstDay = LocalDate(2027, 1, 5)
        val firstInstant = LocalDateTime(2027, 1, 5, 14, 30)
            .toInstant(zone)
            .toEpochMilliseconds()
        val fixedNow = LocalDateTime(2026, 12, 22, 10, 0)
            .toInstant(zone)
            .toEpochMilliseconds()
        val laterNow = fixedNow + 3_600_000L

        var db = openDatabase()
        var repository = RoomOrderRepository(db.orders(), db.storeSettings()) { fixedNow }
        repository.saveStoreSettings(StoreSettings(name = "Warung A", timeZone = TimeZoneSetting.Wita))

        val id = repository.save(
            CreateOrderUiState(
                customer = CustomerInfo(
                    name = "Ahmad",
                    dateText = "label basi",
                    orderInstant = firstInstant,
                ),
                selectedItems = listOf(OrderItem(defaultPempekCatalog().first(), 2)),
                paymentMethod = "QRIS",
            ),
        )

        var row = db.orders().find(id)!!.order
        assertEquals(firstInstant, row.createdAt)
        assertEquals(fixedNow, row.updatedAt)
        assertEquals("05 Jan 2027 14:30", row.dateText)
        db.close()
        database = null

        db = openDatabase()
        repository = RoomOrderRepository(db.orders(), db.storeSettings()) { laterNow }
        val loaded = repository.load(id)
        assertNotNull("the saved order must survive reopening the Room file", loaded)
        val restored = loaded!!.second
        assertEquals(firstInstant, restored.customer.orderInstant)
        assertEquals("05 Jan 2027 14:30", restored.customer.dateText)

        val dayWindow = HistoryFilter.Date.window(zone, laterNow, firstDay)
        assertNotNull("the future day must produce a history window", dayWindow)
        assertEquals(1, repository.countOrders(dayWindow!!.start, dayWindow.end))
        assertEquals(
            listOf(id),
            repository.pageOrders(dayWindow.start, dayWindow.end, cursor = null, limit = 10)
                .map { it.order.id },
        )

        assertEquals(id, repository.save(restored.copy(paymentMethod = "COD"), id))
        row = db.orders().find(id)!!.order
        assertEquals(firstInstant, row.createdAt)
        assertEquals(laterNow, row.updatedAt)
        assertEquals("05 Jan 2027 14:30", row.dateText)

        val secondDay = LocalDate(2027, 2, 10)
        val secondInstant = instantOnDay(secondDay, firstInstant, zone)
        val repicked = restored.copy(
            paymentMethod = "COD",
            customer = restored.customer.copy(orderInstant = secondInstant),
        )
        assertEquals(id, repository.save(repicked, id))

        val repickedLoaded = repository.load(id)!!.second
        assertEquals(secondInstant, repickedLoaded.customer.orderInstant)
        assertEquals("10 Feb 2027 14:30", repickedLoaded.customer.dateText)
        assertEquals(1, db.orders().count())
        assertEquals(id, db.orders().all().single().order.id)
    }

    private fun openDatabase(): MonitorDatabase =
        Room.databaseBuilder(context, MonitorDatabase::class.java, databaseName)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
            .also { database = it }

    private fun closeAndDelete() {
        database?.close()
        database = null
        context.deleteDatabase(databaseName)
    }
}
