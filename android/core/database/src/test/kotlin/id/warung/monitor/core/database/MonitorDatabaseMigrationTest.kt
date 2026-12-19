package id.warung.monitor.core.database

import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Proves version 1 maps survive the upgrade.
 *
 * `MigrationTestHelper` cannot open its file through Robolectric's SQLite path
 * mapping in this setup, so the version-1 file is written directly with the
 * exported schema and the identity hash from `schemas/.../1.json`. Room then
 * runs the real [MonitorDatabase.MIGRATION_1_2] when the database is opened.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MonitorDatabaseMigrationTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @After
    fun tearDown() {
        context.deleteDatabase(TEST_DB)
    }

    @Test
    fun version_one_revisions_survive_and_are_owned_by_the_seeded_camera() {
        createVersionOneDatabase()

        val database = database()
        try {
            runBlocking {
                val revision = database.tableConfigRevisions().active(CameraProfileEntity.DEFAULT_ID)
                assertNotNull(revision)
                assertEquals(7L, revision?.revision)
                assertEquals(42L, revision?.createdAt)

                val seeded = database.cameraProfiles().find(CameraProfileEntity.DEFAULT_ID)
                assertNotNull(seeded)
                assertEquals("Kamera Utama", seeded?.label)
                assertEquals(CameraProfileEntity.SOURCE_DEMO, seeded?.sourceType)
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun migration_is_idempotent_when_the_seeded_camera_already_exists() {
        createVersionOneDatabase()
        val raw = SQLiteDatabase.openDatabase(
            context.getDatabasePath(TEST_DB).absolutePath,
            null,
            SQLiteDatabase.OPEN_READWRITE,
        )
        try {
            raw.execSQL(
                """
                CREATE TABLE `camera_profiles` (
                    `id` TEXT NOT NULL,
                    `label` TEXT NOT NULL,
                    `source_type` TEXT NOT NULL,
                    `host` TEXT,
                    `port` INTEGER,
                    `stream_path` TEXT,
                    `username` TEXT,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    `last_opened_at` INTEGER,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            raw.execSQL(
                "INSERT INTO camera_profiles VALUES " +
                    "('camera-default', 'Sudah Ada', 'rtsp', '192.168.1.64', 554, " +
                    "'/stream', 'viewer', 1, 1, NULL)",
            )
        } finally {
            raw.close()
        }

        val database = database()
        try {
            runBlocking {
                assertEquals(1, database.cameraProfiles().count())
                assertEquals("Sudah Ada", database.cameraProfiles().find("camera-default")?.label)
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun version_two_profiles_and_maps_survive_the_outbox_migration() {
        createVersionTwoDatabase()

        val database = database()
        try {
            runBlocking {
                val profile = database.cameraProfiles().find("cam-dapur")
                assertNotNull(profile)
                assertEquals("Dapur", profile?.label)

                val revision = database.tableConfigRevisions().active("cam-dapur")
                assertNotNull(revision)
                assertEquals(3L, revision?.revision)

                // The new table exists and starts empty for an upgraded install.
                assertEquals(0, database.outbox().pendingCount())
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun version_four_defaults_every_existing_camera_to_monitoring_on() {
        createVersionThreeDatabase()

        val database = database()
        try {
            runBlocking {
                val profile = database.cameraProfiles().find("cam-teras")
                assertNotNull(profile)
                assertEquals("Teras", profile?.label)
                assertEquals(true, profile?.monitoringEnabled)
                assertEquals(3L, database.tableConfigRevisions().active("cam-teras")?.revision)
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun version_four_profiles_survive_with_an_empty_device_id() {
        createVersionFourDatabase()

        val database = database()
        try {
            runBlocking {
                val profile = database.cameraProfiles().find("cam-dapur")
                assertNotNull(profile)
                assertEquals("Dapur", profile?.label)
                assertEquals(null, profile?.deviceId)
                assertEquals(3L, database.tableConfigRevisions().active("cam-dapur")?.revision)
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun version_five_data_survives_the_history_migration_with_an_empty_log() {
        createVersionFiveDatabase()

        val database = database()
        try {
            runBlocking {
                val profile = database.cameraProfiles().find("cam-dapur")
                assertNotNull(profile)
                assertEquals("Dapur", profile?.label)
                assertEquals("onvif-123", profile?.deviceId)
                assertEquals(3L, database.tableConfigRevisions().active("cam-dapur")?.revision)
                // History is additive: the upgrade must not invent rows.
                assertEquals(0, database.tableLogs().count())
                assertEquals(1, database.outbox().pendingCount())
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun version_six_data_survives_the_device_settings_migration_with_no_row() {
        createVersionSixDatabase()

        val database = database()
        try {
            runBlocking {
                val profile = database.cameraProfiles().find("cam-dapur")
                assertNotNull(profile)
                assertEquals("Dapur", profile?.label)
                assertEquals("onvif-123", profile?.deviceId)
                assertEquals(3L, database.tableConfigRevisions().active("cam-dapur")?.revision)
                assertEquals(1, database.outbox().pendingCount())
                assertEquals(1, database.tableLogs().count())
                // Additive only: an upgraded install has not measured anything
                // yet, so the planner keeps its documented defaults.
                assertNull(database.deviceSettings().settings())
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun version_ten_store_settings_survive_the_logo_migration_without_a_logo() {
        createVersionTenDatabase()

        val database = database()
        try {
            runBlocking {
                val settings = database.storeSettings().settings()
                assertNotNull(settings)
                assertEquals("Cemilin Pempek Samarinda", settings?.name)
                assertEquals("0812", settings?.phone)
                assertEquals(false, settings?.showPhone)
                // Additive only: an upgraded install keeps its identity and has no logo.
                assertNull(settings?.logo)
                // Version 12: a saved logo is visible until the cashier hides it.
                assertEquals(true, settings?.showLogo)
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun version_thirteen_orders_survive_the_payment_method_migration() {
        createVersionThirteenDatabase()

        val database = database()
        try {
            runBlocking {
                // The saved order is untouched; only two empty tables were added.
                assertEquals(1, database.orders().count())
                assertEquals("QRIS", database.orders().all().first().order.paymentMethod)
                assertEquals(0, database.paymentMethods().all().size)
                assertNull(database.paymentMethods().seeded())
            }
        } finally {
            database.close()
        }
    }

    @Test
    fun version_eleven_rows_keep_their_logo_visible_after_the_show_logo_migration() {
        // Version 10 runs through MIGRATION_10_11 and MIGRATION_11_12; the row is
        // saved again as version 11 would have left it (logo present, no switch).
        createVersionTenDatabase()

        val database = database()
        try {
            runBlocking {
                val dao = database.storeSettings()
                val existing = dao.settings()
                assertNotNull(existing)
                val logo = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
                dao.save(existing!!.copy(logo = logo))
                val reopened = dao.settings()
                assertNotNull(reopened)
                assertTrue(logo.contentEquals(reopened?.logo))
                assertEquals(true, reopened?.showLogo)
            }
        } finally {
            database.close()
        }
    }

    /** Writes the version-5 schema with a real profile, map, and pending event. */
    private fun createVersionFiveDatabase() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `camera_profiles` (
                    `id` TEXT NOT NULL,
                    `label` TEXT NOT NULL,
                    `source_type` TEXT NOT NULL,
                    `host` TEXT,
                    `port` INTEGER,
                    `stream_path` TEXT,
                    `username` TEXT,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    `last_opened_at` INTEGER,
                    `monitoring_enabled` INTEGER NOT NULL DEFAULT 1,
                    `device_id` TEXT,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_camera_profiles_label` " +
                    "ON `camera_profiles` (`label`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `table_config_revisions` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`camera_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, " +
                    "`config_json` TEXT NOT NULL, `frame_width` INTEGER NOT NULL, " +
                    "`frame_height` INTEGER NOT NULL, `aspect_ratio` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_revision` " +
                    "ON `table_config_revisions` (`camera_id`, `revision`)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_created_at` " +
                    "ON `table_config_revisions` (`camera_id`, `created_at`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `outbox` (" +
                    "`seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`device_id` TEXT NOT NULL, `payload` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, " +
                    "`last_error` TEXT, `is_synced` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_outbox_pending` " +
                    "ON `outbox` (`is_synced`, `seq`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table " +
                    "(id INTEGER PRIMARY KEY, identity_hash TEXT)",
            )
            raw.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES " +
                    "(42, '$VERSION_FIVE_IDENTITY')",
            )
            raw.execSQL(
                "INSERT INTO camera_profiles VALUES " +
                    "('cam-dapur', 'Dapur', 'rtsp', '10.0.0.5', 554, '/live', " +
                    "'viewer', 10, 20, NULL, 1, 'onvif-123')",
            )
            raw.execSQL(
                "INSERT INTO table_config_revisions " +
                    "(camera_id, revision, config_json, frame_width, frame_height, " +
                    "aspect_ratio, created_at) " +
                    "VALUES ('cam-dapur', 3, '{\"version\":2}', 1280, 720, '16:9', 30)",
            )
            raw.execSQL(
                "INSERT INTO outbox (device_id, payload, created_at, attempts, last_error, " +
                    "is_synced) VALUES ('android-warung-01', '{}', 40, 0, NULL, 0)",
            )
            raw.version = 5
        } finally {
            raw.close()
        }
    }

    /** Writes the version-6 schema, including the prunable history table. */
    private fun createVersionSixDatabase() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `camera_profiles` (" +
                    "`id` TEXT NOT NULL, `label` TEXT NOT NULL, " +
                    "`source_type` TEXT NOT NULL, `host` TEXT, `port` INTEGER, " +
                    "`stream_path` TEXT, `username` TEXT, " +
                    "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, " +
                    "`last_opened_at` INTEGER, " +
                    "`monitoring_enabled` INTEGER NOT NULL DEFAULT 1, `device_id` TEXT, " +
                    "PRIMARY KEY(`id`))",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_camera_profiles_label` " +
                    "ON `camera_profiles` (`label`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `table_config_revisions` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`camera_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, " +
                    "`config_json` TEXT NOT NULL, `frame_width` INTEGER NOT NULL, " +
                    "`frame_height` INTEGER NOT NULL, `aspect_ratio` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_revision` " +
                    "ON `table_config_revisions` (`camera_id`, `revision`)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_created_at` " +
                    "ON `table_config_revisions` (`camera_id`, `created_at`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `outbox` (" +
                    "`seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`device_id` TEXT NOT NULL, `payload` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, " +
                    "`last_error` TEXT, `is_synced` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_outbox_pending` " +
                    "ON `outbox` (`is_synced`, `seq`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `table_logs` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`table_id` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                    "`event_at` INTEGER NOT NULL, `sync_status` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_table_logs_prune` " +
                    "ON `table_logs` (`sync_status`, `event_at`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table " +
                    "(id INTEGER PRIMARY KEY, identity_hash TEXT)",
            )
            raw.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES " +
                    "(42, '$VERSION_SIX_IDENTITY')",
            )
            raw.execSQL(
                "INSERT INTO camera_profiles VALUES " +
                    "('cam-dapur', 'Dapur', 'rtsp', '10.0.0.5', 554, '/live', " +
                    "'viewer', 10, 20, NULL, 1, 'onvif-123')",
            )
            raw.execSQL(
                "INSERT INTO table_config_revisions " +
                    "(camera_id, revision, config_json, frame_width, frame_height, " +
                    "aspect_ratio, created_at) " +
                    "VALUES ('cam-dapur', 3, '{\"version\":2}', 1280, 720, '16:9', 30)",
            )
            raw.execSQL(
                "INSERT INTO outbox (device_id, payload, created_at, attempts, last_error, " +
                    "is_synced) VALUES ('android-warung-01', '{}', 40, 0, NULL, 0)",
            )
            raw.execSQL(
                "INSERT INTO table_logs (table_id, status, event_at, sync_status) " +
                    "VALUES ('meja-01', 'OCCUPIED', 50, 0)",
            )
            raw.version = 6
        } finally {
            raw.close()
        }
    }

    /** Writes the version-4 schema with a real profile and one table map. */
    private fun createVersionFourDatabase() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `camera_profiles` (
                    `id` TEXT NOT NULL,
                    `label` TEXT NOT NULL,
                    `source_type` TEXT NOT NULL,
                    `host` TEXT,
                    `port` INTEGER,
                    `stream_path` TEXT,
                    `username` TEXT,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    `last_opened_at` INTEGER,
                    `monitoring_enabled` INTEGER NOT NULL DEFAULT 1,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_camera_profiles_label` " +
                    "ON `camera_profiles` (`label`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `table_config_revisions` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`camera_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, " +
                    "`config_json` TEXT NOT NULL, `frame_width` INTEGER NOT NULL, " +
                    "`frame_height` INTEGER NOT NULL, `aspect_ratio` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_revision` " +
                    "ON `table_config_revisions` (`camera_id`, `revision`)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_created_at` " +
                    "ON `table_config_revisions` (`camera_id`, `created_at`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `outbox` (" +
                    "`seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`device_id` TEXT NOT NULL, `payload` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, " +
                    "`last_error` TEXT, `is_synced` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_outbox_pending` " +
                    "ON `outbox` (`is_synced`, `seq`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table " +
                    "(id INTEGER PRIMARY KEY, identity_hash TEXT)",
            )
            raw.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES " +
                    "(42, '$VERSION_FOUR_IDENTITY')",
            )
            raw.execSQL(
                "INSERT INTO camera_profiles VALUES " +
                    "('cam-dapur', 'Dapur', 'rtsp', '10.0.0.5', 554, '/live', " +
                    "'viewer', 10, 20, NULL, 1)",
            )
            raw.execSQL(
                "INSERT INTO table_config_revisions " +
                    "(camera_id, revision, config_json, frame_width, frame_height, " +
                    "aspect_ratio, created_at) " +
                    "VALUES ('cam-dapur', 3, '{\"version\":2}', 1280, 720, '16:9', 30)",
            )
            raw.version = 4
        } finally {
            raw.close()
        }
    }

    private fun database(): MonitorDatabase =
        Room.databaseBuilder(context, MonitorDatabase::class.java, TEST_DB)
            .addMigrations(
                MonitorDatabase.MIGRATION_1_2,
                MonitorDatabase.MIGRATION_2_3,
                MonitorDatabase.MIGRATION_3_4,
                MonitorDatabase.MIGRATION_4_5,
                MonitorDatabase.MIGRATION_5_6,
                MonitorDatabase.MIGRATION_6_7,
                MonitorDatabase.MIGRATION_7_8,
                MonitorDatabase.MIGRATION_8_9,
                MonitorDatabase.MIGRATION_9_10,
                MonitorDatabase.MIGRATION_10_11,
                MonitorDatabase.MIGRATION_11_12,
                MonitorDatabase.MIGRATION_12_13,
                MonitorDatabase.MIGRATION_13_14,
                MonitorDatabase.MIGRATION_14_15,
                MonitorDatabase.MIGRATION_15_16,
                MonitorDatabase.MIGRATION_16_17,
            )
            .allowMainThreadQueries()
            .build()

    @Test
    fun percent_discounts_become_rupiah_and_unrecoverable_ones_are_cleared() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
                "CREATE TABLE `orders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT " +
                    "NOT NULL, `mode` TEXT NOT NULL, `discount_percent` TEXT NOT NULL, " +
                    "`custom_charge_amount` TEXT NOT NULL)",
            )
            raw.execSQL(
                "CREATE TABLE `order_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT " +
                    "NOT NULL, `order_id` INTEGER NOT NULL, `price` INTEGER NOT NULL, " +
                    "`qty` INTEGER NOT NULL)",
            )
            // 10 % of (80.000 x 2) = 16.000
            raw.execSQL(
                "INSERT INTO `orders` VALUES (1, 'CatalogOrder', '10', '')",
            )
            raw.execSQL(
                "INSERT INTO `order_items` (`order_id`, `price`, `qty`) VALUES (1, 80000, 2)",
            )
            // A comma decimal is still accepted: 12,5 % of 20.000 = 2.500
            raw.execSQL(
                "INSERT INTO `orders` VALUES (2, 'ChargeWithoutCatalog', '12,5', '20000')",
            )
            // No items and no charge: the base is unknown, so the old percent
            // must not be read as Rp 10.
            raw.execSQL(
                "INSERT INTO `orders` VALUES (3, 'CatalogOrder', '10', '')",
            )
            raw.execSQL(MonitorDatabase.DISCOUNT_TO_IDR_SQL)

            val cursor = raw.rawQuery(
                "SELECT `id`, `discount_percent` FROM `orders` ORDER BY `id`",
                null,
            )
            val values = mutableMapOf<Long, String>()
            cursor.use {
                while (it.moveToNext()) values[it.getLong(0)] = it.getString(1)
            }
            assertEquals("16000", values[1])
            assertEquals("2500", values[2])
            assertEquals("", values[3])
        } finally {
            raw.close()
        }
    }

    @Test
    fun report_visibility_column_is_added_and_existing_products_stay_visible() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
                "CREATE TABLE `catalog_products` (`id` TEXT NOT NULL PRIMARY KEY, " +
                    "`name` TEXT NOT NULL, `price` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "INSERT INTO `catalog_products` (`id`, `name`, `price`) " +
                    "VALUES ('p1', 'Pempek bulat', 80000)",
            )

            raw.execSQL(MonitorDatabase.SHOW_IN_REPORT_SQL)

            val cursor = raw.rawQuery(
                "SELECT `show_in_report` FROM `catalog_products` WHERE `id` = 'p1'",
                null,
            )
            cursor.use {
                assertTrue(it.moveToNext())
                assertEquals(1, it.getInt(0))
            }
        } finally {
            raw.close()
        }
    }

    @Test
    fun report_index_is_added_without_touching_saved_orders() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
                "CREATE TABLE `orders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`grand_total` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, " +
                    "`updated_at` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "INSERT INTO `orders` (`grand_total`, `created_at`, `updated_at`) " +
                    "VALUES (50000, 10, 20)",
            )

            raw.execSQL(MonitorDatabase.REPORT_INDEX_SQL)

            val cursor = raw.rawQuery(
                "SELECT `name` FROM `sqlite_master` WHERE `type` = 'index' " +
                    "AND `tbl_name` = 'orders' AND `name` = 'index_orders_created_at_id'",
                null,
            )
            cursor.use {
                assertTrue(it.moveToNext())
            }
            val row = raw.rawQuery("SELECT `grand_total` FROM `orders`", null)
            row.use {
                assertTrue(it.moveToNext())
                assertEquals(50000, it.getInt(0))
            }
        } finally {
            raw.close()
        }
    }

    /** Writes the version-10 schema with one saved store identity. */
    private fun createVersionTenDatabase() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `table_config_revisions` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`camera_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, " +
                    "`config_json` TEXT NOT NULL, `frame_width` INTEGER NOT NULL, " +
                    "`frame_height` INTEGER NOT NULL, `aspect_ratio` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_revision` " +
                    "ON `table_config_revisions` (`camera_id`, `revision`)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_created_at` " +
                    "ON `table_config_revisions` (`camera_id`, `created_at`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `camera_profiles` (" +
                    "`id` TEXT NOT NULL, `label` TEXT NOT NULL, " +
                    "`source_type` TEXT NOT NULL, `host` TEXT, `port` INTEGER, " +
                    "`stream_path` TEXT, `username` TEXT, " +
                    "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, " +
                    "`last_opened_at` INTEGER, " +
                    "`monitoring_enabled` INTEGER NOT NULL DEFAULT 1, " +
                    "`device_id` TEXT, PRIMARY KEY(`id`))",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_camera_profiles_label` " +
                    "ON `camera_profiles` (`label`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `outbox` (" +
                    "`seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`device_id` TEXT NOT NULL, `payload` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, " +
                    "`last_error` TEXT, `is_synced` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_outbox_pending` " +
                    "ON `outbox` (`is_synced`, `seq`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `table_logs` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`table_id` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                    "`event_at` INTEGER NOT NULL, `sync_status` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_table_logs_prune` " +
                    "ON `table_logs` (`sync_status`, `event_at`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `device_settings` (" +
                    "`id` INTEGER NOT NULL, `inference_fps` REAL NOT NULL, " +
                    "`intra_threads` INTEGER NOT NULL, `p95_inference_ms` INTEGER, " +
                    "`updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `orders` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`customer_name` TEXT NOT NULL, `customer_phone` TEXT NOT NULL, " +
                    "`date_text` TEXT NOT NULL, `mode` TEXT NOT NULL, " +
                    "`payment_method` TEXT NOT NULL, `instructions` TEXT NOT NULL, " +
                    "`discount_percent` TEXT NOT NULL, `shipping_idr` TEXT NOT NULL, " +
                    "`tax_percent` TEXT NOT NULL, " +
                    "`custom_charge_amount` TEXT NOT NULL, " +
                    "`custom_charge_desc` TEXT NOT NULL, " +
                    "`grand_total` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, " +
                    "`updated_at` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_orders_updated_at` " +
                    "ON `orders` (`updated_at`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `order_items` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`order_id` INTEGER NOT NULL, `product_id` TEXT NOT NULL, " +
                    "`name` TEXT NOT NULL, `subtitle` TEXT, `price` INTEGER NOT NULL, " +
                    "`qty` INTEGER NOT NULL, `badge_label` TEXT NOT NULL, " +
                    "`position` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`order_id`) REFERENCES `orders`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE )",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_order_items_order_id` " +
                    "ON `order_items` (`order_id`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `store_settings` (" +
                    "`id` INTEGER NOT NULL, `name` TEXT NOT NULL, " +
                    "`phone` TEXT NOT NULL, `tiktok` TEXT NOT NULL, " +
                    "`show_phone` INTEGER NOT NULL, `show_tiktok` INTEGER NOT NULL, " +
                    "`time_zone` TEXT NOT NULL DEFAULT 'Asia/Makassar', " +
                    "PRIMARY KEY(`id`))",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table " +
                    "(id INTEGER PRIMARY KEY, identity_hash TEXT)",
            )
            raw.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES " +
                    "(42, '$VERSION_TEN_IDENTITY')",
            )
            raw.execSQL(
                "INSERT INTO store_settings VALUES " +
                    "(1, 'Cemilin Pempek Samarinda', '0812', 'cemilin', 0, 1, " +
                    "'Asia/Makassar')",
            )
            raw.version = 10
        } finally {
            raw.close()
        }
    }

    /** Writes the version-13 schema with one saved order, then opens it at 14. */
    private fun createVersionThirteenDatabase() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `table_config_revisions` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`camera_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, " +
                    "`config_json` TEXT NOT NULL, `frame_width` INTEGER NOT NULL, " +
                    "`frame_height` INTEGER NOT NULL, `aspect_ratio` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_revision` " +
                    "ON `table_config_revisions` (`camera_id`, `revision`)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_created_at` " +
                    "ON `table_config_revisions` (`camera_id`, `created_at`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `camera_profiles` (" +
                    "`id` TEXT NOT NULL, `label` TEXT NOT NULL, " +
                    "`source_type` TEXT NOT NULL, `host` TEXT, `port` INTEGER, " +
                    "`stream_path` TEXT, `username` TEXT, " +
                    "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, " +
                    "`last_opened_at` INTEGER, " +
                    "`monitoring_enabled` INTEGER NOT NULL DEFAULT 1, " +
                    "`device_id` TEXT, PRIMARY KEY(`id`))",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_camera_profiles_label` " +
                    "ON `camera_profiles` (`label`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `outbox` (" +
                    "`seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`device_id` TEXT NOT NULL, `payload` TEXT NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, " +
                    "`last_error` TEXT, `is_synced` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_outbox_pending` " +
                    "ON `outbox` (`is_synced`, `seq`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `table_logs` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`table_id` TEXT NOT NULL, `status` TEXT NOT NULL, " +
                    "`event_at` INTEGER NOT NULL, `sync_status` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_table_logs_prune` " +
                    "ON `table_logs` (`sync_status`, `event_at`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `device_settings` (" +
                    "`id` INTEGER NOT NULL, `inference_fps` REAL NOT NULL, " +
                    "`intra_threads` INTEGER NOT NULL, `p95_inference_ms` INTEGER, " +
                    "`updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `orders` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`customer_name` TEXT NOT NULL, `customer_phone` TEXT NOT NULL, " +
                    "`date_text` TEXT NOT NULL, `mode` TEXT NOT NULL, " +
                    "`payment_method` TEXT NOT NULL, `instructions` TEXT NOT NULL, " +
                    "`discount_percent` TEXT NOT NULL, `shipping_idr` TEXT NOT NULL, " +
                    "`tax_percent` TEXT NOT NULL, `custom_charge_amount` TEXT NOT NULL, " +
                    "`custom_charge_desc` TEXT NOT NULL, `grand_total` INTEGER NOT NULL, " +
                    "`created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_orders_updated_at` " +
                    "ON `orders` (`updated_at`)",
            )
            raw.execSQL(
                "INSERT INTO `orders` (`customer_name`, `customer_phone`, `date_text`, " +
                    "`mode`, `payment_method`, `instructions`, `discount_percent`, " +
                    "`shipping_idr`, `tax_percent`, `custom_charge_amount`, " +
                    "`custom_charge_desc`, `grand_total`, `created_at`, `updated_at`) " +
                    "VALUES ('Ahmad', '628111', '15 Des 2026', 'CatalogOrder', 'QRIS', " +
                    "'', '', '', '', '', '', 50000, 1, 1)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `order_items` (" +
                    "`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, " +
                    "`order_id` INTEGER NOT NULL, `product_id` TEXT NOT NULL, " +
                    "`name` TEXT NOT NULL, `subtitle` TEXT, `price` INTEGER NOT NULL, " +
                    "`qty` INTEGER NOT NULL, `badge_label` TEXT NOT NULL, " +
                    "`position` INTEGER NOT NULL, " +
                    "FOREIGN KEY(`order_id`) REFERENCES `orders`(`id`) " +
                    "ON UPDATE NO ACTION ON DELETE CASCADE)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_order_items_order_id` " +
                    "ON `order_items` (`order_id`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `store_settings` (" +
                    "`id` INTEGER NOT NULL, `name` TEXT NOT NULL, `phone` TEXT NOT NULL, " +
                    "`tiktok` TEXT NOT NULL, `show_phone` INTEGER NOT NULL, " +
                    "`show_tiktok` INTEGER NOT NULL, " +
                    "`time_zone` TEXT NOT NULL DEFAULT 'Asia/Makassar', " +
                    "`logo` BLOB, `show_logo` INTEGER NOT NULL DEFAULT 1, PRIMARY KEY(`id`))",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `catalog_products` (" +
                    "`id` TEXT NOT NULL, `name` TEXT NOT NULL, `subtitle` TEXT, " +
                    "`price` INTEGER NOT NULL, `badge_label` TEXT NOT NULL, " +
                    "`badge_color1` INTEGER NOT NULL, `badge_color2` INTEGER NOT NULL, " +
                    "`position` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `catalog_meta` (" +
                    "`id` INTEGER NOT NULL, `seeded` INTEGER NOT NULL, PRIMARY KEY(`id`))",
            )
            // Room stores the installed schema's identity hash in room_master_table;
            // without a matching hash the open is rejected before any migration.
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS `room_master_table` (" +
                    "`id` INTEGER PRIMARY KEY, `identity_hash` TEXT NOT NULL)",
            )
            raw.execSQL(
                "INSERT INTO `room_master_table` (`id`, `identity_hash`) " +
                    "VALUES (42, '$VERSION_THIRTEEN_IDENTITY')",
            )
            raw.version = 13
        } finally {
            raw.close()
        }
    }

    /** Writes the version-1 schema exactly as Room exported it. */
    private fun createVersionOneDatabase() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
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
            raw.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_revision` " +
                    "ON `table_config_revisions` (`camera_id`, `revision`)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_table_config_revisions_camera_id_created_at` " +
                    "ON `table_config_revisions` (`camera_id`, `created_at`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table " +
                    "(id INTEGER PRIMARY KEY, identity_hash TEXT)",
            )
            raw.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES " +
                    "(42, '$VERSION_ONE_IDENTITY')",
            )
            raw.execSQL(
                """
                INSERT INTO table_config_revisions
                    (camera_id, revision, config_json, frame_width, frame_height,
                     aspect_ratio, created_at)
                VALUES ('camera-default', 7, '{"version":2}', 1280, 720, '16:9', 42)
                """.trimIndent(),
            )
            raw.version = 1
        } finally {
            raw.close()
        }
    }

    /** Writes the version-2 schema exactly as Room exported it, with real rows. */
    private fun createVersionTwoDatabase() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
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
            raw.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_revision` " +
                    "ON `table_config_revisions` (`camera_id`, `revision`)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_created_at` " +
                    "ON `table_config_revisions` (`camera_id`, `created_at`)",
            )
            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `camera_profiles` (
                    `id` TEXT NOT NULL,
                    `label` TEXT NOT NULL,
                    `source_type` TEXT NOT NULL,
                    `host` TEXT,
                    `port` INTEGER,
                    `stream_path` TEXT,
                    `username` TEXT,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    `last_opened_at` INTEGER,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_camera_profiles_label` " +
                    "ON `camera_profiles` (`label`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table " +
                    "(id INTEGER PRIMARY KEY, identity_hash TEXT)",
            )
            raw.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES " +
                    "(42, '$VERSION_TWO_IDENTITY')",
            )
            raw.execSQL(
                "INSERT INTO camera_profiles VALUES " +
                    "('cam-dapur', 'Dapur', 'rtsp', '10.0.0.5', 554, '/live', " +
                    "'viewer', 10, 20, NULL)",
            )
            raw.execSQL(
                "INSERT INTO table_config_revisions " +
                    "(camera_id, revision, config_json, frame_width, frame_height, " +
                    "aspect_ratio, created_at) " +
                    "VALUES ('cam-dapur', 3, '{\"version\":2}', 1280, 720, '16:9', 30)",
            )
            raw.version = 2
        } finally {
            raw.close()
        }
    }

    /** Writes the version-3 schema exactly as Room exported it, with real rows. */
    private fun createVersionThreeDatabase() {
        val path = context.getDatabasePath(TEST_DB)
        path.parentFile?.mkdirs()
        val raw = SQLiteDatabase.openOrCreateDatabase(path, null)
        try {
            raw.execSQL(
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
            raw.execSQL(
                "CREATE UNIQUE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_revision` " +
                    "ON `table_config_revisions` (`camera_id`, `revision`)",
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS " +
                    "`index_table_config_revisions_camera_id_created_at` " +
                    "ON `table_config_revisions` (`camera_id`, `created_at`)",
            )
            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `camera_profiles` (
                    `id` TEXT NOT NULL,
                    `label` TEXT NOT NULL,
                    `source_type` TEXT NOT NULL,
                    `host` TEXT,
                    `port` INTEGER,
                    `stream_path` TEXT,
                    `username` TEXT,
                    `created_at` INTEGER NOT NULL,
                    `updated_at` INTEGER NOT NULL,
                    `last_opened_at` INTEGER,
                    PRIMARY KEY(`id`)
                )
                """.trimIndent(),
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_camera_profiles_label` " +
                    "ON `camera_profiles` (`label`)",
            )
            raw.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `outbox` (
                    `seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `device_id` TEXT NOT NULL,
                    `payload` TEXT NOT NULL,
                    `created_at` INTEGER NOT NULL,
                    `attempts` INTEGER NOT NULL,
                    `last_error` TEXT,
                    `is_synced` INTEGER NOT NULL
                )
                """.trimIndent(),
            )
            raw.execSQL(
                "CREATE INDEX IF NOT EXISTS `index_outbox_pending` " +
                    "ON `outbox` (`is_synced`, `seq`)",
            )
            raw.execSQL(
                "CREATE TABLE IF NOT EXISTS room_master_table " +
                    "(id INTEGER PRIMARY KEY, identity_hash TEXT)",
            )
            raw.execSQL(
                "INSERT OR REPLACE INTO room_master_table (id, identity_hash) VALUES " +
                    "(42, '$VERSION_THREE_IDENTITY')",
            )
            raw.execSQL(
                "INSERT INTO camera_profiles VALUES " +
                    "('cam-teras', 'Teras', 'rtsp', '10.0.0.9', 554, '/live', " +
                    "'viewer', 10, 20, NULL)",
            )
            raw.execSQL(
                "INSERT INTO table_config_revisions " +
                    "(camera_id, revision, config_json, frame_width, frame_height, " +
                    "aspect_ratio, created_at) " +
                    "VALUES ('cam-teras', 3, '{\"version\":2}', 1280, 720, '16:9', 30)",
            )
            raw.version = 3
        } finally {
            raw.close()
        }
    }

    private companion object {
        const val TEST_DB = "migration-test.db"

        /** `identityHash` from `schemas/.../1.json`. */
        const val VERSION_ONE_IDENTITY = "2b49c56b286715fc6c3fc6e3047154ab"

        /** `identityHash` from `schemas/.../2.json`. */
        const val VERSION_TWO_IDENTITY = "3790572467de5967a2e2613443736c9a"

        /** `identityHash` from schema 13, so Room accepts the pre-upgrade file. */
        const val VERSION_THIRTEEN_IDENTITY = "9d0c3e17cdd593ce3edff36d1b9bb009"

        /** `identityHash` from `schemas/.../3.json`. */
        const val VERSION_THREE_IDENTITY = "98b8664672f9c68382f8618a739611ad"

        /** `identityHash` from `schemas/.../4.json`. */
        const val VERSION_FOUR_IDENTITY = "65cbf2b76b3579a9f830b5f8bce7169d"

        /** `identityHash` from `schemas/.../5.json`. */
        const val VERSION_FIVE_IDENTITY = "77b501dea50578277568708b22de9139"

        /** `identityHash` from `schemas/.../6.json`. */
        const val VERSION_SIX_IDENTITY = "ca8829955181d0ee66e8a82c6491f444"

        /** `identityHash` from `schemas/.../10.json`. */
        const val VERSION_TEN_IDENTITY = "e9b69a90a58b5ddd903112ee74156f38"
    }
}
