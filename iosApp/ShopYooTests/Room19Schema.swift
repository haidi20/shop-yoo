import Foundation

/// The Room 19 schema exactly as the APK ships it.
///
/// Copied from `android/core/database/schemas/id.warung.monitor.core.database.MonitorDatabase/19.json`
/// (built from `database.entities[].createSql` and their `indices`). The export
/// path reads store settings, catalog, payment methods, purchases, cameras,
/// revisions, and tombstones, so a fixture with only `orders` would report
/// `DatabaseUnavailable` instead of failing where the column is missing.
enum Room19Schema {
    static let ddl = """
CREATE TABLE IF NOT EXISTS `table_config_revisions` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `camera_id` TEXT NOT NULL, `revision` INTEGER NOT NULL, `config_json` TEXT NOT NULL, `frame_width` INTEGER NOT NULL, `frame_height` INTEGER NOT NULL, `aspect_ratio` TEXT NOT NULL, `created_at` INTEGER NOT NULL);
CREATE UNIQUE INDEX IF NOT EXISTS `index_table_config_revisions_camera_id_revision` ON `table_config_revisions` (`camera_id`, `revision`);
CREATE INDEX IF NOT EXISTS `index_table_config_revisions_camera_id_created_at` ON `table_config_revisions` (`camera_id`, `created_at`);
CREATE TABLE IF NOT EXISTS `camera_profiles` (`id` TEXT NOT NULL, `label` TEXT NOT NULL, `source_type` TEXT NOT NULL, `host` TEXT, `port` INTEGER, `stream_path` TEXT, `username` TEXT, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `last_opened_at` INTEGER, `monitoring_enabled` INTEGER NOT NULL DEFAULT 1, `device_id` TEXT, PRIMARY KEY(`id`));
CREATE INDEX IF NOT EXISTS `index_camera_profiles_label` ON `camera_profiles` (`label`);
CREATE TABLE IF NOT EXISTS `outbox` (`seq` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `device_id` TEXT NOT NULL, `payload` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `attempts` INTEGER NOT NULL, `last_error` TEXT, `is_synced` INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS `index_outbox_pending` ON `outbox` (`is_synced`, `seq`);
CREATE TABLE IF NOT EXISTS `table_logs` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `table_id` TEXT NOT NULL, `status` TEXT NOT NULL, `event_at` INTEGER NOT NULL, `sync_status` INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS `index_table_logs_prune` ON `table_logs` (`sync_status`, `event_at`);
CREATE TABLE IF NOT EXISTS `device_settings` (`id` INTEGER NOT NULL, `inference_fps` REAL NOT NULL, `intra_threads` INTEGER NOT NULL, `p95_inference_ms` INTEGER, `updated_at` INTEGER NOT NULL, PRIMARY KEY(`id`));
CREATE TABLE IF NOT EXISTS `orders` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `customer_name` TEXT NOT NULL, `customer_phone` TEXT NOT NULL, `date_text` TEXT NOT NULL, `mode` TEXT NOT NULL, `payment_method` TEXT NOT NULL, `instructions` TEXT NOT NULL, `discount_percent` TEXT NOT NULL, `shipping_idr` TEXT NOT NULL, `tax_percent` TEXT NOT NULL, `custom_charge_amount` TEXT NOT NULL, `custom_charge_desc` TEXT NOT NULL, `grand_total` INTEGER NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `updated_by` TEXT NOT NULL DEFAULT '');
CREATE INDEX IF NOT EXISTS `index_orders_updated_at` ON `orders` (`updated_at`);
CREATE INDEX IF NOT EXISTS `index_orders_created_at_id` ON `orders` (`created_at`, `id`);
CREATE UNIQUE INDEX IF NOT EXISTS `index_orders_uid` ON `orders` (`uid`);
CREATE TABLE IF NOT EXISTS `order_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `order_id` INTEGER NOT NULL, `product_id` TEXT NOT NULL, `name` TEXT NOT NULL, `subtitle` TEXT, `price` INTEGER NOT NULL, `qty` INTEGER NOT NULL, `badge_label` TEXT NOT NULL, `position` INTEGER NOT NULL, FOREIGN KEY(`order_id`) REFERENCES `orders`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE );
CREATE INDEX IF NOT EXISTS `index_order_items_order_id` ON `order_items` (`order_id`);
CREATE TABLE IF NOT EXISTS `purchases` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `uid` TEXT NOT NULL DEFAULT '', `supplier_name` TEXT NOT NULL, `supplier_key` TEXT NOT NULL, `purchased_at` INTEGER NOT NULL, `items_total` INTEGER NOT NULL, `shipping_idr` INTEGER NOT NULL, `discount_idr` INTEGER NOT NULL, `total_idr` INTEGER NOT NULL, `paid_idr` INTEGER NOT NULL, `note` TEXT NOT NULL, `created_at` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL, `updated_by` TEXT NOT NULL DEFAULT '');
CREATE INDEX IF NOT EXISTS `index_purchases_updated_at` ON `purchases` (`updated_at`);
CREATE INDEX IF NOT EXISTS `index_purchases_purchased_at_id` ON `purchases` (`purchased_at`, `id`);
CREATE INDEX IF NOT EXISTS `index_purchases_supplier_key` ON `purchases` (`supplier_key`, `purchased_at`);
CREATE UNIQUE INDEX IF NOT EXISTS `index_purchases_uid` ON `purchases` (`uid`);
CREATE TABLE IF NOT EXISTS `purchase_items` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `purchase_id` INTEGER NOT NULL, `product_id` TEXT NOT NULL, `name` TEXT NOT NULL, `unit` TEXT NOT NULL, `qty_milli` INTEGER NOT NULL, `unit_price` INTEGER NOT NULL, `subtotal` INTEGER NOT NULL, `position` INTEGER NOT NULL, FOREIGN KEY(`purchase_id`) REFERENCES `purchases`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE );
CREATE INDEX IF NOT EXISTS `index_purchase_items_purchase_id` ON `purchase_items` (`purchase_id`);
CREATE INDEX IF NOT EXISTS `index_purchase_items_product_unit` ON `purchase_items` (`product_id`, `unit`);
CREATE TABLE IF NOT EXISTS `store_settings` (`id` INTEGER NOT NULL, `name` TEXT NOT NULL, `phone` TEXT NOT NULL, `tiktok` TEXT NOT NULL, `show_phone` INTEGER NOT NULL, `show_tiktok` INTEGER NOT NULL, `time_zone` TEXT NOT NULL DEFAULT 'Asia/Makassar', `logo` BLOB, `show_logo` INTEGER NOT NULL DEFAULT 1, `updated_at` INTEGER NOT NULL DEFAULT 0, `updated_by` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`));
CREATE TABLE IF NOT EXISTS `catalog_products` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `subtitle` TEXT, `price` INTEGER NOT NULL, `badge_label` TEXT NOT NULL, `badge_color1` INTEGER NOT NULL, `badge_color2` INTEGER NOT NULL, `position` INTEGER NOT NULL, `show_in_report` INTEGER NOT NULL DEFAULT 1, `visible_in_order` INTEGER NOT NULL DEFAULT 1, `purchase_unit` TEXT NOT NULL DEFAULT 'pcs', `updated_at` INTEGER NOT NULL DEFAULT 0, `updated_by` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`));
CREATE TABLE IF NOT EXISTS `catalog_meta` (`id` INTEGER NOT NULL, `seeded` INTEGER NOT NULL, PRIMARY KEY(`id`));
CREATE TABLE IF NOT EXISTS `payment_methods` (`id` TEXT NOT NULL, `name` TEXT NOT NULL, `position` INTEGER NOT NULL, `updated_at` INTEGER NOT NULL DEFAULT 0, `updated_by` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`id`));
CREATE TABLE IF NOT EXISTS `payment_method_meta` (`id` INTEGER NOT NULL, `seeded` INTEGER NOT NULL, PRIMARY KEY(`id`));
CREATE TABLE IF NOT EXISTS `sync_tombstones` (`table_name` TEXT NOT NULL, `row_key` TEXT NOT NULL, `deleted_at` INTEGER NOT NULL, `device_id` TEXT NOT NULL DEFAULT '', PRIMARY KEY(`table_name`, `row_key`));
CREATE TABLE IF NOT EXISTS `sync_checkpoints` (`device_id` TEXT NOT NULL, `last_seq` INTEGER NOT NULL, `last_synced_at` INTEGER NOT NULL, `last_pulled_at` INTEGER NOT NULL, `last_uploaded_at` INTEGER NOT NULL, PRIMARY KEY(`device_id`));
CREATE TABLE IF NOT EXISTS `sync_conflicts` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `table_name` TEXT NOT NULL, `row_key` TEXT NOT NULL, `local_updated_at` INTEGER NOT NULL, `remote_updated_at` INTEGER NOT NULL, `remote_device_id` TEXT NOT NULL, `winner` TEXT NOT NULL, `detected_at` INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS `index_sync_conflicts_detected_at` ON `sync_conflicts` (`detected_at`);
"""
}
