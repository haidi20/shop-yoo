package id.warung.monitor.core.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

class MonitorDatabaseIosTest {

    @Test
    fun room_migrates_version_one_to_current_and_preserves_data() = runBlocking {
        val path = testDatabasePath()
        removeDatabase(path)
        try {
            createVersionOneDatabase(path)

            val database = MonitorDatabase.open(path)
            try {
                val revision = database.tableConfigRevisions().active("camera-default")
                assertNotNull(revision)
                assertEquals(7L, revision.revision)
                assertEquals(42L, revision.createdAt)

                val profile = database.cameraProfiles().find("camera-default")
                assertNotNull(profile)
                assertEquals("Kamera Utama", profile.label)
            } finally {
                database.close()
            }

            val raw = BundledSQLiteDriver().open(path)
            try {
                assertEquals(
                    MonitorDatabase.VERSION.toLong(),
                    raw.scalarLong("PRAGMA user_version"),
                )
                assertEquals("wal", raw.scalarText("PRAGMA journal_mode").lowercase())
            } finally {
                raw.close()
            }
        } finally {
            removeDatabase(path)
        }
    }

    @Test
    fun order_survives_close_reopen_and_transaction_rolls_back() = runBlocking {
        val path = testDatabasePath()
        removeDatabase(path)
        try {
            val createdAt = 1_797_640_200_000L
            val first = MonitorDatabase.open(path)
            val orderId = try {
                first.withRoomTransaction {
                    first.orders().insert(
                        savedOrder(createdAt),
                        listOf(savedItem(orderId = 0)),
                    )
                }
            } finally {
                first.close()
            }

            val reopened = MonitorDatabase.open(path)
            try {
                val loaded = reopened.orders().find(orderId)
                assertNotNull(loaded)
                assertEquals("Ahmad", loaded.order.customerName)
                assertEquals(50_000L, loaded.order.grandTotal)
                assertEquals(1, loaded.items.size)
                assertEquals("cat_1", loaded.items.single().productId)

                assertFailsWith<IllegalStateException> {
                    reopened.withRoomTransaction {
                        reopened.orders().insert(
                            savedOrder(createdAt + 60_000L).copy(customerName = "Rollback"),
                            listOf(savedItem(orderId = 0)),
                        )
                        error("force rollback")
                    }
                }
                assertEquals(1, reopened.orders().count())
            } finally {
                reopened.close()
            }
        } finally {
            removeDatabase(path)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun testDatabasePath(): String =
        "${NSTemporaryDirectory()}shop-yoo-monitor-${NSUUID().UUIDString}.db"

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
        }
    }

    private fun createVersionOneDatabase(path: String) {
        val connection = BundledSQLiteDriver().open(path)
        try {
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `table_config_revisions` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `camera_id` TEXT NOT NULL,
                    `revision` INTEGER NOT NULL,
                    `config_json` TEXT NOT NULL,
                    `frame_width` INTEGER NOT NULL,
                    `frame_height` INTEGER NOT NULL,
                    `aspect_ratio` TEXT NOT NULL,
                    `created_at` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            connection.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_revision` " +
                    "ON `table_config_revisions` (`camera_id`, `revision`)",
            )
            connection.execSQL(
                "CREATE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_created_at` " +
                    "ON `table_config_revisions` (`camera_id`, `created_at`)",
            )
            connection.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table " +
                    "(id INTEGER PRIMARY KEY, identity_hash TEXT)",
            )
            connection.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) " +
                    "VALUES (42, '2b49c56b286715fc6c3fc6e3047154ab')",
            )
            connection.execSQL(
                "INSERT INTO `table_config_revisions` " +
                    "(`camera_id`, `revision`, `config_json`, `frame_width`, " +
                    "`frame_height`, `aspect_ratio`, `created_at`) " +
                    "VALUES ('camera-default', 7, '{\"version\":1}', 1280, 720, " +
                    "'16:9', 42)",
            )
            connection.execSQL("PRAGMA user_version = 1")
        } finally {
            connection.close()
        }
    }

    private fun savedOrder(createdAt: Long): OrderEntity = OrderEntity(
        customerName = "Ahmad",
        customerPhone = "",
        dateText = "2026-12-27 10:00",
        mode = "CatalogOrder",
        paymentMethod = "Tunai",
        instructions = "",
        discountIdr = "",
        shippingIdr = "",
        taxPercent = "",
        customChargeAmount = "",
        customChargeDesc = "",
        grandTotal = 50_000L,
        createdAt = createdAt,
        updatedAt = createdAt,
    )

    private fun savedItem(orderId: Long): OrderItemEntity = OrderItemEntity(
        orderId = orderId,
        productId = "cat_1",
        name = "Pempek bulat",
        subtitle = null,
        price = 25_000L,
        qty = 2,
        badgeLabel = "PB",
        position = 0,
    )

    private fun SQLiteConnection.scalarLong(sql: String): Long =
        prepare(sql).use { statement ->
            assertTrue(statement.step())
            statement.getLong(0)
        }

    private fun SQLiteConnection.scalarText(sql: String): String =
        prepare(sql).use { statement ->
            assertTrue(statement.step())
            statement.getText(0)
        }
}
