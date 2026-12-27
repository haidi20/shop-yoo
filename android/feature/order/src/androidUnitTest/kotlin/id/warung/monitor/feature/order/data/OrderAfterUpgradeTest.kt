package id.warung.monitor.feature.order.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.create
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import java.io.File
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * An order saved by the previous release must survive the app update and stay
 * on its own day when the cashier edits it.
 *
 * The database file is written exactly as schema 16 left it, then opened
 * through [MonitorDatabase.create] - the same builder `AppModule` uses - so the
 * real migration runs before the repository touches a row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class OrderAfterUpgradeTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var database: MonitorDatabase
    private lateinit var repository: RoomOrderRepository
    private var clock = EDIT_CLOCK

    @Before
    fun setUp() {
        writeVersionSixteenDatabase()
        database = MonitorDatabase.create(context)
        repository = RoomOrderRepository(database.orders(), database.storeSettings()) { clock }
    }

    @After
    fun tearDown() {
        database.close()
        context.deleteDatabase(MonitorDatabase.NAME)
    }

    @Test
    fun a_saved_order_keeps_its_day_after_the_update() = runTest {
        val loaded = repository.load(ORDER_ID)

        assertEquals(ORDER_ID, loaded?.first)
        val state = loaded!!.second
        assertEquals("Ahmad", state.customer.name)
        assertEquals(TimeZoneSetting.Wita.format(SAVED_INSTANT), state.customer.dateText)
        assertEquals(SAVED_INSTANT, state.customer.orderInstant)
    }

    @Test
    fun editing_an_upgraded_order_moves_only_the_touch_time() = runTest {
        val state = repository.load(ORDER_ID)!!.second

        clock = EDIT_CLOCK + 60_000L
        val same = repository.save(state.copy(paymentMethod = "Transfer"), ORDER_ID)

        assertEquals(ORDER_ID, same)
        assertEquals(1, database.orders().count())
        val row = database.orders().find(ORDER_ID)!!.order
        assertEquals(SAVED_INSTANT, row.createdAt)
        assertEquals(EDIT_CLOCK + 60_000L, row.updatedAt)
        assertEquals("Transfer", row.paymentMethod)
        // The label still follows `created_at`, not the day of the edit.
        assertEquals(TimeZoneSetting.Wita.format(SAVED_INSTANT), row.dateText)
    }

    @Test
    fun the_report_index_exists_so_the_period_read_uses_it() {
        val cursor = database.openHelper.readableDatabase.query(
            "SELECT `name` FROM sqlite_master WHERE `type` = 'index' " +
                "AND `tbl_name` = 'orders' AND `name` = 'index_orders_created_at_id'",
        )
        cursor.use { assertTrue(it.moveToNext()) }
    }

    /** Writes `monitor.db` as schema 16 left it, with one saved order. */
    private fun writeVersionSixteenDatabase() {
        val path = context.getDatabasePath(MonitorDatabase.NAME)
        path.parentFile?.mkdirs()
        if (path.exists()) path.delete()
        val schema = exportedSchema(16)
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            val entities = schema.getJSONArray("entities")
            for (index in 0 until entities.length()) {
                val entity = entities.getJSONObject(index)
                val table = entity.getString("tableName")
                raw.execSQL(entity.getString("createSql").replace("\${TABLE_NAME}", table))
                val indices = entity.optJSONArray("indices") ?: continue
                for (i in 0 until indices.length()) {
                    raw.execSQL(
                        indices.getJSONObject(i).getString("createSql")
                            .replace("\${TABLE_NAME}", table),
                    )
                }
            }
            val setup = schema.getJSONArray("setupQueries")
            for (i in 0 until setup.length()) raw.execSQL(setup.getString(i))

            raw.execSQL(
                """
                INSERT INTO `store_settings` (`id`, `name`, `phone`, `tiktok`,
                    `show_phone`, `show_tiktok`, `time_zone`, `logo`, `show_logo`)
                VALUES (1, 'Warung A', '0812', '', 1, 1, 'Asia/Makassar', NULL, 1)
                """.trimIndent(),
            )
            raw.execSQL(
                """
                INSERT INTO `orders` (`id`, `customer_name`, `customer_phone`, `date_text`,
                    `mode`, `payment_method`, `instructions`, `discount_percent`,
                    `shipping_idr`, `tax_percent`, `custom_charge_amount`,
                    `custom_charge_desc`, `grand_total`, `created_at`, `updated_at`)
                VALUES ($ORDER_ID, 'Ahmad', '628111', '15 Des 2026 14:30',
                    'CatalogOrder', 'QRIS', '', '', '', '', '', '', 160000,
                    $SAVED_INSTANT, $SAVED_INSTANT)
                """.trimIndent(),
            )
            raw.execSQL(
                """
                INSERT INTO `order_items` (`order_id`, `product_id`, `name`, `subtitle`,
                    `price`, `qty`, `badge_label`, `position`)
                VALUES ($ORDER_ID, 'cat_1', 'Pempek bulat', NULL, 80000, 2, 'PB', 0)
                """.trimIndent(),
            )
            raw.version = 16
        } finally {
            raw.close()
        }
    }

    private fun exportedSchema(version: Int): JSONObject {
        val relative = "schemas/id.warung.monitor.core.database.MonitorDatabase/$version.json"
        val groups = listOf(
            "core/database/$relative",
            relative,
            "android/core/database/$relative",
        )
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            groups.forEach { group ->
                val candidate = File(dir, group)
                if (candidate.isFile) return JSONObject(candidate.readText()).getJSONObject("database")
            }
            dir = dir.parentFile
        }
        throw AssertionError("schema $version not found from ${System.getProperty("user.dir")}")
    }

    private companion object {
        const val ORDER_ID = 4L

        /** 15 Des 2026 14:30 WITA. */
        const val SAVED_INSTANT = 1_797_316_200_000L

        /** A later moment, still the same day in WITA. */
        const val EDIT_CLOCK = 1_797_319_200_000L
    }
}
