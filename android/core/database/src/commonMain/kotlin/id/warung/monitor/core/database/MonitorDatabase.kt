package id.warung.monitor.core.database

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.migration.Migration

/**
 * The app's single Room database.
 *
 * Any later schema change must bump [VERSION] and add a [Migration];
 * `fallbackToDestructiveMigration` is deliberately not used because a table map
 * is the only copy of a user's calibration. Version 2 adds camera profiles and
 * keeps every revision written by version 1 under `camera-default`. Version 3
 * adds the sync outbox; it is additive and never rewrites existing rows.
 * Version 4 adds the per-camera `monitoring_enabled` switch; it preserves
 * every profile and map and defaults existing cameras to on.
 * Version 5 adds a nullable `device_id` so a camera can keep its ONVIF UUID
 * when DHCP changes its IP. Existing profiles stay null and keep working.
 * Version 6 adds prunable `table_logs` history, kept apart from the outbox so
 * dropping old history can never delete an event the server has not ACKed.
 * Version 7 adds the single-row `device_settings` table that remembers what
 * this phone measured, so the next session starts tuned instead of guessing.
 * Version 8 adds local order storage (`orders` + `order_items`) for the
 * Create order screen; it is additive and old tables are untouched.
 * Version 9 adds the single-row `store_settings` table used by the receipt
 * header and the store settings screen. Version 10 adds its `time_zone`
 * column; existing rows default to WITA. Version 11 adds the optional store
 * `logo` PNG to the same row; version 12 adds `show_logo`, which hides the
 * logo on the receipt without deleting it (existing rows keep it visible).
 * Version 13 adds the editable `catalog_products` table and a one-row
 * `catalog_meta` marker. The migration only creates them: the default
 * catalog is seeded at runtime by dev builds, never in production.
 * Version 14 adds the editable `payment_methods` table and a one-row
 * `payment_method_meta` marker, created empty and seeded at runtime.
 * Version 15 turns the discount into a rupiah nominal: the column keeps its
 * historical `discount_percent` name, but its values are converted from
 * percent to rupiah using the saved item subtotal (see [MIGRATION_14_15]).
 * Version 16 adds `show_in_report` to `catalog_products` so a product can be
 * hidden from the Products report tab; existing rows stay visible.
 * Version 17 adds `orders(created_at, id)` so the Rust report reader walks a
 * period with a keyset cursor instead of scanning or sorting the table.
 * Version 18 adds Google Drive sync identity/bookkeeping: `orders.uid`,
 * `updated_at`/`updated_by` for syncable tables, and the `sync_tombstones`,
 * `sync_checkpoints`, and `sync_conflicts` tables.
 * Version 19 adds supplier purchases (`purchases` + `purchase_items`) and the
 * catalog flags `visible_in_order`/`purchase_unit`.
 */
@Database(
    entities = [
        TableConfigRevisionEntity::class,
        CameraProfileEntity::class,
        OutboxEntity::class,
        TableLogEntity::class,
        DeviceSettingsEntity::class,
        OrderEntity::class,
        OrderItemEntity::class,
        PurchaseEntity::class,
        PurchaseItemEntity::class,
        StoreSettingsEntity::class,
        CatalogProductEntity::class,
        CatalogMetaEntity::class,
        PaymentMethodEntity::class,
        PaymentMethodMetaEntity::class,
        SyncTombstoneEntity::class,
        SyncCheckpointEntity::class,
        SyncConflictEntity::class,
    ],
    version = MonitorDatabase.VERSION,
    exportSchema = true,
)
@ConstructedBy(MonitorDatabaseConstructor::class)
abstract class MonitorDatabase : RoomDatabase() {

    abstract fun tableConfigRevisions(): TableConfigRevisionDao

    abstract fun cameraProfiles(): CameraProfileDao

    abstract fun outbox(): OutboxDao

    abstract fun tableLogs(): TableLogDao

    abstract fun deviceSettings(): DeviceSettingsDao

    abstract fun orders(): OrderDao

    abstract fun purchases(): PurchaseDao

    abstract fun storeSettings(): StoreSettingsDao

    abstract fun catalog(): CatalogDao

    abstract fun paymentMethods(): PaymentMethodDao

    abstract fun sync(): SyncDao

    companion object {
        const val VERSION: Int = 19
        const val NAME: String = "monitor.db"

        /**
         * SQL of [MIGRATION_14_15], exposed so a test can run it directly.
         *
         * `discount_percent` holds the text the cashier typed, so a comma
         * decimal is still accepted while converting.
         */
        internal val DISCOUNT_TO_IDR_SQL: String =
            """
            WITH base AS (
                SELECT o.`id` AS id,
                    COALESCE(
                        (SELECT SUM(i.`price` * i.`qty`) FROM `order_items` i
                            WHERE i.`order_id` = o.`id`),
                        CASE WHEN o.`mode` = 'ChargeWithoutCatalog'
                            THEN CAST(o.`custom_charge_amount` AS INTEGER) END,
                        0
                    ) AS subtotal
                FROM `orders` o
            )
            UPDATE `orders` SET `discount_percent` = CASE
                WHEN TRIM(`discount_percent`) = '' THEN ''
                WHEN (SELECT subtotal FROM base b WHERE b.id = `orders`.`id`) <= 0 THEN ''
                ELSE CAST(ROUND(
                    (SELECT subtotal FROM base b WHERE b.id = `orders`.`id`)
                    * CAST(REPLACE(`discount_percent`, ',', '.') AS REAL) / 100.0
                ) AS INTEGER)
            END
            """.trimIndent()

        /** SQL of [MIGRATION_15_16], exposed so a test can run it directly. */
        internal val SHOW_IN_REPORT_SQL: String =
            "ALTER TABLE `catalog_products` ADD COLUMN " +
                "`show_in_report` INTEGER NOT NULL DEFAULT 1"

        /** SQL of [MIGRATION_16_17], exposed so a test can run it directly. */
        internal val REPORT_INDEX_SQL: String =
            "CREATE INDEX IF NOT EXISTS `index_orders_created_at_id` " +
                "ON `orders` (`created_at`, `id`)"

        /** SQL of [MIGRATION_17_18], exposed so tests can inspect the upgrade. */
        internal val SYNC_V18_SQL: String =
            """
            ALTER TABLE `orders` ADD COLUMN `uid` TEXT NOT NULL DEFAULT '';
            ALTER TABLE `orders` ADD COLUMN `updated_by` TEXT NOT NULL DEFAULT '';
            UPDATE `orders` SET `uid` = lower(
                hex(randomblob(4)) || '-' ||
                hex(randomblob(2)) || '-4' ||
                substr(hex(randomblob(2)), 2) || '-' ||
                substr('89ab', 1 + (abs(random()) % 4), 1) ||
                substr(hex(randomblob(2)), 2) || '-' ||
                hex(randomblob(6))
            ) WHERE `uid` = '';
            CREATE UNIQUE INDEX IF NOT EXISTS `index_orders_uid`
                ON `orders` (`uid`);
            ALTER TABLE `catalog_products` ADD COLUMN `updated_at` INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE `catalog_products` ADD COLUMN `updated_by` TEXT NOT NULL DEFAULT '';
            ALTER TABLE `payment_methods` ADD COLUMN `updated_at` INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE `payment_methods` ADD COLUMN `updated_by` TEXT NOT NULL DEFAULT '';
            ALTER TABLE `store_settings` ADD COLUMN `updated_at` INTEGER NOT NULL DEFAULT 0;
            ALTER TABLE `store_settings` ADD COLUMN `updated_by` TEXT NOT NULL DEFAULT '';
            CREATE TABLE IF NOT EXISTS `sync_tombstones` (
                `table_name` TEXT NOT NULL,
                `row_key` TEXT NOT NULL,
                `deleted_at` INTEGER NOT NULL,
                `device_id` TEXT NOT NULL DEFAULT '',
                PRIMARY KEY(`table_name`, `row_key`)
            );
            CREATE TABLE IF NOT EXISTS `sync_checkpoints` (
                `device_id` TEXT NOT NULL,
                `last_seq` INTEGER NOT NULL,
                `last_synced_at` INTEGER NOT NULL,
                `last_pulled_at` INTEGER NOT NULL,
                `last_uploaded_at` INTEGER NOT NULL,
                PRIMARY KEY(`device_id`)
            );
            CREATE TABLE IF NOT EXISTS `sync_conflicts` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `table_name` TEXT NOT NULL,
                `row_key` TEXT NOT NULL,
                `local_updated_at` INTEGER NOT NULL,
                `remote_updated_at` INTEGER NOT NULL,
                `remote_device_id` TEXT NOT NULL,
                `winner` TEXT NOT NULL,
                `detected_at` INTEGER NOT NULL
            );
            CREATE INDEX IF NOT EXISTS `index_sync_conflicts_detected_at`
                ON `sync_conflicts` (`detected_at`);
            """.trimIndent()

        /** SQL of [MIGRATION_18_19], exposed so tests can inspect the upgrade. */
        internal val PURCHASES_V19_SQL: String =
            """
            ALTER TABLE `catalog_products` ADD COLUMN `visible_in_order` INTEGER NOT NULL DEFAULT 1;
            ALTER TABLE `catalog_products` ADD COLUMN `purchase_unit` TEXT NOT NULL DEFAULT 'pcs';
            CREATE TABLE IF NOT EXISTS `purchases` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `uid` TEXT NOT NULL DEFAULT '',
                `supplier_name` TEXT NOT NULL,
                `supplier_key` TEXT NOT NULL,
                `purchased_at` INTEGER NOT NULL,
                `items_total` INTEGER NOT NULL,
                `shipping_idr` INTEGER NOT NULL,
                `discount_idr` INTEGER NOT NULL,
                `total_idr` INTEGER NOT NULL,
                `paid_idr` INTEGER NOT NULL,
                `note` TEXT NOT NULL,
                `created_at` INTEGER NOT NULL,
                `updated_at` INTEGER NOT NULL,
                `updated_by` TEXT NOT NULL DEFAULT ''
            );
            CREATE INDEX IF NOT EXISTS `index_purchases_updated_at`
                ON `purchases` (`updated_at`);
            CREATE INDEX IF NOT EXISTS `index_purchases_purchased_at_id`
                ON `purchases` (`purchased_at`, `id`);
            CREATE INDEX IF NOT EXISTS `index_purchases_supplier_key`
                ON `purchases` (`supplier_key`, `purchased_at`);
            CREATE UNIQUE INDEX IF NOT EXISTS `index_purchases_uid`
                ON `purchases` (`uid`);
            CREATE TABLE IF NOT EXISTS `purchase_items` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `purchase_id` INTEGER NOT NULL,
                `product_id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `unit` TEXT NOT NULL,
                `qty_milli` INTEGER NOT NULL,
                `unit_price` INTEGER NOT NULL,
                `subtotal` INTEGER NOT NULL,
                `position` INTEGER NOT NULL,
                FOREIGN KEY(`purchase_id`) REFERENCES `purchases`(`id`)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            );
            CREATE INDEX IF NOT EXISTS `index_purchase_items_purchase_id`
                ON `purchase_items` (`purchase_id`);
            CREATE INDEX IF NOT EXISTS `index_purchase_items_product_unit`
                ON `purchase_items` (`product_id`, `unit`);
            """.trimIndent()

        /** Seeds the MVP camera so version-1 maps stay reachable after upgrade. */
        val MIGRATION_1_2: Migration = migration(
            1,
            2,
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
            "CREATE INDEX IF NOT EXISTS `index_camera_profiles_label` " +
                "ON `camera_profiles` (`label`)",
            """
            INSERT OR IGNORE INTO `camera_profiles`
                (`id`, `label`, `source_type`, `host`, `port`, `stream_path`,
                 `username`, `created_at`, `updated_at`, `last_opened_at`)
            VALUES
                ('camera-default', 'Kamera Utama', 'demo', NULL, NULL, NULL,
                 NULL, 0, 0, NULL)
            """.trimIndent(),
        )

        /** Adds the sync queue without touching camera profiles or table maps. */
        val MIGRATION_2_3: Migration = migration(
            2,
            3,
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
            "CREATE INDEX IF NOT EXISTS `index_outbox_pending` " +
                "ON `outbox` (`is_synced`, `seq`)",
        )

        /**
         * Adds `monitoring_enabled` without touching existing data.
         *
         * `DEFAULT 1` backfills every saved camera as on, so an upgrade never
         * silently stops monitoring a warung that was already running.
         */
        val MIGRATION_3_4: Migration = migration(
            3,
            4,
            "ALTER TABLE `camera_profiles` ADD COLUMN " +
                "`monitoring_enabled` INTEGER NOT NULL DEFAULT 1",
        )

        /** Version 5 is the newest before history; nothing to rewrite. */
        val MIGRATION_4_5: Migration = migration(
            4,
            5,
            "ALTER TABLE `camera_profiles` ADD COLUMN `device_id` TEXT",
        )

        /**
         * Adds prunable history. Additive only: an upgraded install starts with
         * an empty `table_logs`, because history written before the upgrade was
         * never recorded and inferring it from the outbox would invent events.
         */
        val MIGRATION_5_6: Migration = migration(
            5,
            6,
            """
            CREATE TABLE IF NOT EXISTS `table_logs` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `table_id` TEXT NOT NULL,
                `status` TEXT NOT NULL,
                `event_at` INTEGER NOT NULL,
                `sync_status` INTEGER NOT NULL
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS `index_table_logs_prune` " +
                "ON `table_logs` (`sync_status`, `event_at`)",
        )

        /**
         * Adds the measured-tuning row. Additive and empty: an upgraded install
         * has no measurement yet, so the planner keeps its documented defaults
         * until a session reports a p95.
         */
        val MIGRATION_6_7: Migration = migration(
            6,
            7,
            """
            CREATE TABLE IF NOT EXISTS `device_settings` (
                `id` INTEGER NOT NULL,
                `inference_fps` REAL NOT NULL,
                `intra_threads` INTEGER NOT NULL,
                `p95_inference_ms` INTEGER,
                `updated_at` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent(),
        )

        /**
         * Adds local order storage. Additive and empty: an upgraded install has
         * no saved orders, so history starts blank instead of inventing rows.
         */
        val MIGRATION_7_8: Migration = migration(
            7,
            8,
            """
            CREATE TABLE IF NOT EXISTS `orders` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `customer_name` TEXT NOT NULL,
                `customer_phone` TEXT NOT NULL,
                `date_text` TEXT NOT NULL,
                `mode` TEXT NOT NULL,
                `payment_method` TEXT NOT NULL,
                `instructions` TEXT NOT NULL,
                `discount_percent` TEXT NOT NULL,
                `shipping_idr` TEXT NOT NULL,
                `tax_percent` TEXT NOT NULL,
                `custom_charge_amount` TEXT NOT NULL,
                `custom_charge_desc` TEXT NOT NULL,
                `grand_total` INTEGER NOT NULL,
                `created_at` INTEGER NOT NULL,
                `updated_at` INTEGER NOT NULL
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS `index_orders_updated_at` " +
                "ON `orders` (`updated_at`)",
            """
            CREATE TABLE IF NOT EXISTS `order_items` (
                `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                `order_id` INTEGER NOT NULL,
                `product_id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `subtitle` TEXT,
                `price` INTEGER NOT NULL,
                `qty` INTEGER NOT NULL,
                `badge_label` TEXT NOT NULL,
                `position` INTEGER NOT NULL,
                FOREIGN KEY(`order_id`) REFERENCES `orders`(`id`)
                    ON UPDATE NO ACTION ON DELETE CASCADE
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS `index_order_items_order_id` " +
                "ON `order_items` (`order_id`)",
        )

        /**
         * Adds the store identity row. Additive and empty: the app falls back
         * to its default store name until the cashier saves a setting.
         */
        val MIGRATION_8_9: Migration = migration(
            8,
            9,
            """
            CREATE TABLE IF NOT EXISTS `store_settings` (
                `id` INTEGER NOT NULL,
                `name` TEXT NOT NULL,
                `phone` TEXT NOT NULL,
                `tiktok` TEXT NOT NULL,
                `show_phone` INTEGER NOT NULL,
                `show_tiktok` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent(),
        )

        /** Adds the display zone; existing rows keep working as WITA. */
        val MIGRATION_9_10: Migration = migration(
            9,
            10,
            "ALTER TABLE `store_settings` ADD COLUMN " +
                "`time_zone` TEXT NOT NULL DEFAULT 'Asia/Makassar'",
        )

        /** Adds the optional receipt logo; existing rows simply have none. */
        val MIGRATION_10_11: Migration = migration(
            10,
            11,
            "ALTER TABLE `store_settings` ADD COLUMN `logo` BLOB",
        )

        /** Adds the logo on/off switch; a saved logo stays visible by default. */
        val MIGRATION_11_12: Migration = migration(
            11,
            12,
            "ALTER TABLE `store_settings` ADD COLUMN " +
                "`show_logo` INTEGER NOT NULL DEFAULT 1",
        )

        /**
         * Adds the editable catalog and its seed marker, both empty.
         *
         * Nothing is inserted here: migrations also run on production
         * installs, and the sample catalog must only appear in dev builds.
         * The dev-only seeder in the order feature fills the table once and
         * saves the marker, so deleting every product stays deleted.
         */
        val MIGRATION_12_13: Migration = migration(
            12,
            13,
            """
            CREATE TABLE IF NOT EXISTS `catalog_products` (
                `id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `subtitle` TEXT,
                `price` INTEGER NOT NULL,
                `badge_label` TEXT NOT NULL,
                `badge_color1` INTEGER NOT NULL,
                `badge_color2` INTEGER NOT NULL,
                `position` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS `catalog_meta` (
                `id` INTEGER NOT NULL,
                `seeded` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent(),
        )

        /**
         * Adds the editable payment methods and their seed marker, both empty.
         *
         * Nothing is inserted here: the list is seeded at runtime, so a
         * production install starts with an empty list the cashier fills from
         * Settings, and deleting every method stays deleted.
         */
        val MIGRATION_13_14: Migration = migration(
            13,
            14,
            """
            CREATE TABLE IF NOT EXISTS `payment_methods` (
                `id` TEXT NOT NULL,
                `name` TEXT NOT NULL,
                `position` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS `payment_method_meta` (
                `id` INTEGER NOT NULL,
                `seeded` INTEGER NOT NULL,
                PRIMARY KEY(`id`)
            )
            """.trimIndent(),
        )

        /**
         * Converts a saved percent discount into a rupiah nominal.
         *
         * The column name is kept so no table is recreated on old devices
         * (SQLite before 3.25 cannot rename a column safely with the
         * `order_items` foreign key). The base is the saved item subtotal,
         * or the free charge amount for charge-without-catalog orders.
         * When no base can be recovered the discount is cleared instead of
         * being read as `Rp 10` for an old `10 %`; `grand_total` is stored
         * and stays untouched.
         */
        val MIGRATION_14_15: Migration = migration(14, 15, DISCOUNT_TO_IDR_SQL)

        /**
         * Adds the report visibility flag. Additive and defaulted to 1, so
         * every product a cashier already had keeps showing in the report.
         */
        val MIGRATION_15_16: Migration = migration(15, 16, SHOW_IN_REPORT_SQL)

        /**
         * Adds the report keyset index. Additive: no row is rewritten, and the
         * index only speeds up period reads ordered by `(created_at, id)`.
         */
        val MIGRATION_16_17: Migration = migration(16, 17, REPORT_INDEX_SQL)

        /**
         * Adds sync identity and bookkeeping. Existing rows keep their local
         * ids and get fresh UUIDs/timestamps; no user data is replaced.
         */
        val MIGRATION_17_18: Migration = migration(
            17,
            18,
            *SYNC_V18_SQL.split(";\n").map { it.trim() }.filter { it.isNotEmpty() }
                .map { "$it;" }.toTypedArray(),
        )

        /** Adds supplier purchases and the two catalog flags; existing data stays intact. */
        val MIGRATION_18_19: Migration = migration(
            18,
            19,
            *PURCHASES_V19_SQL.split(";\n").map { it.trim() }.filter { it.isNotEmpty() }
                .map { "$it;" }.toTypedArray(),
        )

        /**
         * Every step an installed copy must pass to reach [VERSION].
         *
         * The upgrade-path test builds a database for each released schema and
         * opens it through the platform factory, so a version bumped without
         * its step fails the suite instead of crashing on a cashier's phone.
         * Production and tests therefore read the same list.
         */
        internal val MIGRATIONS: Array<Migration> = arrayOf(
            MIGRATION_1_2,
            MIGRATION_2_3,
            MIGRATION_3_4,
            MIGRATION_4_5,
            MIGRATION_5_6,
            MIGRATION_6_7,
            MIGRATION_7_8,
            MIGRATION_8_9,
            MIGRATION_9_10,
            MIGRATION_10_11,
            MIGRATION_11_12,
            MIGRATION_12_13,
            MIGRATION_13_14,
            MIGRATION_14_15,
            MIGRATION_15_16,
            MIGRATION_16_17,
            MIGRATION_17_18,
            MIGRATION_18_19,
        )
    }
}

@Suppress("KotlinNoActualForExpect")
expect object MonitorDatabaseConstructor : RoomDatabaseConstructor<MonitorDatabase> {
    override fun initialize(): MonitorDatabase
}

/**
 * Runs one SQLite migration statement list for the concrete driver.
 *
 * Android keeps the framework SQLite open helper so existing files and
 * Robolectric tests stay on their established path; iOS uses Room KMP's
 * bundled driver. Both adapters execute the same SQL strings.
 */
internal expect fun sqlMigration(
    startVersion: Int,
    endVersion: Int,
    statements: List<String>,
): Migration

private fun migration(startVersion: Int, endVersion: Int, vararg statements: String): Migration =
    sqlMigration(startVersion, endVersion, statements.toList())

/**
 * Applies the shared schema policy to a platform-created Room builder.
 *
 * The Rust report reader opens the file read-only from another thread on
 * both platforms, so WAL is explicit instead of relying on Android's
 * framework default or a platform-specific automatic choice.
 */
internal fun RoomDatabase.Builder<MonitorDatabase>.configureMonitorDatabase():
    RoomDatabase.Builder<MonitorDatabase> =
    addMigrations(*MonitorDatabase.MIGRATIONS)
        .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
