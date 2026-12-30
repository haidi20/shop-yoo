package id.warung.monitor.core.database

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Every schema this app has ever shipped must open on today's build.
 *
 * `MonitorDatabaseMigrationTest` checks hand-written rows for a few versions.
 * This test does the general case: for each exported schema (1..[VERSION]) a
 * database file is written exactly as that release left it, a saved order is
 * planted when the version already had one, and the file is reopened through
 * the production migration list. Room then validates every table, column and
 * index against the entity definitions, so a version bumped without its
 * `Migration` fails here instead of throwing at a cashier's first launch after
 * an update.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MonitorDatabaseUpgradeTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun tearDown() {
        context.deleteDatabase(TEST_DB)
    }

    @Test
    fun every_released_schema_upgrades_to_the_current_version_without_losing_orders() {
        val versions = 1..MonitorDatabase.VERSION
        for (version in versions) {
            val schema = exportedSchema(version)
            writeDatabaseAt(version, schema)

            val database = openWithProductionMigrations()
            try {
                val saved = runBlocking {
                    database.orders().all().map { it.order }
                }
                assertEquals(
                    "orders after upgrading from v$version",
                    if (version >= ORDERS_ADDED_IN) 1 else 0,
                    saved.size,
                )
                saved.forEach { order ->
                    assertEquals(PLANTED_CREATED_AT, order.createdAt)
                    assertEquals(PLANTED_CREATED_AT, order.updatedAt)
                    assertEquals(PLANTED_TOTAL, order.grandTotal)
                    assertEquals("Ahmad", order.customerName)
                }
                val items = runBlocking { database.orders().all() }.flatMap { it.items }
                if (version >= ORDERS_ADDED_IN) {
                    assertEquals("lines after upgrading from v$version", 1, items.size)
                    assertEquals("cat_1", items.single().productId)
                    assertEquals(2, items.single().qty)
                }
            } finally {
                database.close()
            }
            context.deleteDatabase(TEST_DB)
        }
    }

    @Test
    fun the_migration_list_covers_every_step_without_a_gap() {
        val steps = MonitorDatabase.MIGRATIONS.map { it.startVersion to it.endVersion }
        assertEquals(
            (1 until MonitorDatabase.VERSION).map { it to it + 1 },
            steps,
        )
    }

    @Test
    fun every_version_has_an_exported_schema_file() {
        val versions = (1..MonitorDatabase.VERSION).map { exportedSchema(it).getInt("version") }
        assertEquals((1..MonitorDatabase.VERSION).toList(), versions)
    }

    @Test
    fun upgrade_from_18_to_19_creates_purchase_tables_and_supplies_catalog_defaults() {
        writeDatabaseAt(18, exportedSchema(18))
        val path = context.getDatabasePath(TEST_DB)
        SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READWRITE).use { raw ->
            raw.execSQL(
                """
                INSERT INTO `catalog_products` (`id`, `name`, `subtitle`, `price`,
                    `badge_label`, `badge_color1`, `badge_color2`, `position`,
                    `show_in_report`, `updated_at`, `updated_by`)
                VALUES ('legacy-product', 'Gula lama', NULL, 10000, 'GL', 1, 2, 0,
                    1, 100, 'android-a')
                """.trimIndent(),
            )
        }

        val database = openWithProductionMigrations()
        try {
            val product = runBlocking { database.catalog().find("legacy-product") }
            assertNotNull(product)
            assertTrue(product!!.visibleInOrder)
            assertEquals("pcs", product.purchaseUnit)
            assertEquals(0, runBlocking { database.purchases().count() })
        } finally {
            database.close()
        }
        context.deleteDatabase(TEST_DB)
    }

    /** Starts on the same path, migrations and name production uses. */
    private fun openWithProductionMigrations(): MonitorDatabase =
        Room.databaseBuilder(context, MonitorDatabase::class.java, TEST_DB)
            .addMigrations(*MonitorDatabase.MIGRATIONS)
            .allowMainThreadQueries()
            .build()

    /**
     * Writes a database file the way [version] left it, with one saved order
     * (and its line) when that release already had the order table.
     */
    private fun writeDatabaseAt(version: Int, schema: JSONObject) {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            val entities = schema.getJSONArray("entities")
            val tables = mutableSetOf<String>()
            for (index in 0 until entities.length()) {
                val entity = entities.getJSONObject(index)
                val table = entity.getString("tableName")
                tables += table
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

            if ("orders" in tables) plantOrder(raw)
            raw.version = version
        } finally {
            raw.close()
        }
    }

    /**
     * One order as the cashier would have saved it. `discount_percent` is left
     * empty so the v15 percent-to-rupiah step has nothing to convert and the
     * planted total is still the total the user saw.
     */
    private fun plantOrder(raw: SQLiteDatabase) {
        raw.execSQL(
            """
            INSERT INTO `orders` (`customer_name`, `customer_phone`, `date_text`,
                `mode`, `payment_method`, `instructions`, `discount_percent`,
                `shipping_idr`, `tax_percent`, `custom_charge_amount`,
                `custom_charge_desc`, `grand_total`, `created_at`, `updated_at`)
            VALUES ('Ahmad', '628111', '15 Des 2026 14:30', 'CatalogOrder', 'QRIS',
                '', '', '', '', '', '', $PLANTED_TOTAL, $PLANTED_CREATED_AT,
                $PLANTED_CREATED_AT)
            """.trimIndent(),
        )
        // Every version from v8 on has the line table with these columns.
        raw.execSQL(
            """
            INSERT INTO `order_items` (`order_id`, `product_id`, `name`, `subtitle`,
                `price`, `qty`, `badge_label`, `position`)
            VALUES (1, 'cat_1', 'Pempek bulat', NULL, 40000, 2, 'PB', 0)
            """.trimIndent(),
        )
    }

    /** Reads `schemas/.../<version>.json` from the module's schema output. */
    private fun exportedSchema(version: Int): JSONObject {
        val file = schemaDir().resolve("$version.json")
        assertTrue("missing exported schema $file", file.isFile)
        return JSONObject(file.readText()).getJSONObject("database")
    }

    private fun schemaDir(): File {
        val relative = "schemas/id.warung.monitor.core.database.MonitorDatabase"
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, relative)
            if (candidate.isDirectory) return candidate
            dir = dir.parentFile
        }
        throw AssertionError("schema directory '$relative' not found")
    }

    private companion object {
        const val TEST_DB = "upgrade-test.db"

        /** `orders` and `order_items` arrived together in version 8. */
        const val ORDERS_ADDED_IN = 8

        const val PLANTED_CREATED_AT = 1_797_640_200_000L
        const val PLANTED_TOTAL = 50_000L
    }
}
