package id.warung.monitor.order

import android.content.Context
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderItemEntity
import id.warung.monitor.data.ErrorMappingReportEngine
import id.warung.monitor.data.RustReportEngine
import id.warung.monitor.feature.order.data.ReportRepository
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import java.io.File
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * Device E2E for the real data path: Room writes the file, UniFFI calls Rust,
 * and the Kotlin domain records are compared with the expected report.
 *
 * Steps: open a fresh Room database in WAL mode -> insert orders before, at,
 * inside, and after a WITA day window -> call the production report engine and
 * repository -> assert totals, rows, daily buckets, and product visibility.
 */
class ReportPipelineDeviceTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val databaseName = "report-pipeline-e2e.db"
    private lateinit var database: MonitorDatabase

    @Before
    fun setUp() {
        deleteDatabase()
        database = Room.databaseBuilder(context, MonitorDatabase::class.java, databaseName)
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
    }

    @After
    fun tearDown() {
        database.close()
        deleteDatabase()
    }

    @Test
    fun room_orders_reach_rust_and_return_as_kotlin_report_domain() = runBlocking {
        val zone = ZoneId.of("Asia/Makassar")
        val day = LocalDate.of(2026, 12, 27)
        val period = ReportPeriod(
            preset = ReportPreset.Range,
            startEpochDay = day.toEpochDay(),
            endEpochDay = day.toEpochDay(),
            zoneId = zone.id,
            nowMillis = day.atTime(12, 0).atZone(zone).toInstant().toEpochMilli(),
        )
        val repository = ReportRepository(
            ErrorMappingReportEngine(RustReportEngine()),
        )
        val bounds = repository.periodBounds(period)
        assertNotNull("Rust periodBounds must return a window", bounds)
        val window = bounds!!

        val dao = database.orders()
        dao.insert(
            order(bounds.startMillis - 1, 999_000, "628111", "Sebelum"),
            emptyList(),
        )
        val firstId = dao.insert(
            order(bounds.startMillis, 85_000, "628111", " Ani "),
            listOf(
                item("p-1", "Pempek bulat", 40_000, 2, 0),
                item("p-2", "Pemsoy", 5_000, 1, 1),
            ),
        )
        val secondId = dao.insert(
            order(bounds.endMillis - 1, 40_000, "", "Budi"),
            listOf(item("p-1", "Pempek bulat", 40_000, 1, 0)),
        )
        dao.insert(
            order(bounds.endMillis, 999_000, "628999", "Sesudah"),
            emptyList(),
        )

        val journal = database.openHelper.readableDatabase
            .query("PRAGMA journal_mode")
            .use { cursor ->
                cursor.moveToFirst()
                cursor.getString(0)
            }
        assertEquals("Room production path must be WAL", "wal", journal.lowercase())

        val dbPath = context.getDatabasePath(databaseName).absolutePath
        val result = repository.summarizeFromDbBounds(
            dbPath = dbPath,
            bounds = window,
            hiddenProductIds = setOf("p-2"),
        )
        assertNotNull("FFI report must return a result", result)
        val report = result!!
        val contextMessage = "report=$report"

        assertEquals(contextMessage, 2L, report.scannedOrders)
        assertEquals(contextMessage, 2, report.transactions.orderCount)
        assertEquals(contextMessage, 125_000L, report.transactions.revenue)
        assertEquals(contextMessage, 62_500L, report.transactions.average)
        assertEquals(contextMessage, listOf(secondId, firstId), report.transactions.rows.map { it.id })
        assertEquals(contextMessage, listOf(1, 3), report.transactions.rows.map { it.itemCount })
        assertEquals(contextMessage, listOf("Budi", "Ani"), report.transactions.rows.map { it.customerName })
        val daily = report.transactions.daily.single()
        assertEquals(contextMessage, "2026-12-27", daily.date)
        assertEquals(contextMessage, 2, daily.orderCount)
        assertEquals(contextMessage, 125_000L, daily.revenue)

        assertEquals(contextMessage, 3L, report.products.totalQty)
        assertEquals(contextMessage, 120_000L, report.products.revenue)
        assertEquals(contextMessage, 1, report.products.uniqueProducts)
        val product = report.products.rows.single()
        assertEquals(contextMessage, "id:p-1", product.key)
        assertEquals(contextMessage, "Pempek bulat", product.name)
        assertEquals(contextMessage, 3L, product.qty)
        assertEquals(contextMessage, 120_000L, product.revenue)
        assertTrue(contextMessage, report.products.rows.none { it.key == "id:p-2" })
    }

    private fun order(
        createdAt: Long,
        total: Long,
        phone: String,
        name: String,
    ) = OrderEntity(
        customerName = name,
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
        updatedAt = createdAt,
    )

    private fun item(
        productId: String,
        name: String,
        price: Long,
        qty: Int,
        position: Int,
    ) = OrderItemEntity(
        orderId = 0,
        productId = productId,
        name = name,
        subtitle = null,
        price = price,
        qty = qty,
        badgeLabel = name.take(2),
        position = position,
    )

    private fun deleteDatabase() {
        context.deleteDatabase(databaseName)
        val base = context.getDatabasePath(databaseName).path
        listOf("", "-wal", "-shm").forEach { suffix -> File(base + suffix).delete() }
    }
}
