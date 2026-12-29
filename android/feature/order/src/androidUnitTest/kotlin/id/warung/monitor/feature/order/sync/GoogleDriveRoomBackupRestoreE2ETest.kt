package id.warung.monitor.feature.order.sync

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderItemEntity
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.TransferWriter
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferConflict
import id.warung.monitor.feature.order.domain.TransferConflictWinner
import id.warung.monitor.feature.order.domain.TransferCounts
import id.warung.monitor.feature.order.domain.TransferEntry
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferOrder
import id.warung.monitor.feature.order.domain.TransferOrderItem
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferRow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * End-to-end user journey with the real Room database.
 *
 * Device A saves an order, backs up to Drive, then local data is cleared.
 * A fresh install (new Room database, new device id) logs in and syncs; the
 * order must exist in Room so the Laporan query window can see it.
 *
 * The Rust transfer engine is Android-only on device, so this host test uses a
 * [RoomOrdersGateway] double that reads/writes real Room through the same
 * [TransferWriter] production write path. JSONL fidelity is covered by the
 * Rust transfer tests and the common simulation suite.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GoogleDriveRoomBackupRestoreE2ETest {

    @Test
    fun backup_then_clear_local_then_fresh_sync_restores_order_for_report() = runTest {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val oldDb = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val freshDb = Room.inMemoryDatabaseBuilder(context, MonitorDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val drive = FakeDriveClient()
            val orderUid = "order-e2e-1"
            oldDb.orders().insert(
                OrderEntity(
                    uid = orderUid,
                    customerName = "Bu Sari",
                    customerPhone = "0812",
                    dateText = "29/12/2026",
                    mode = "Dine in",
                    paymentMethod = "Tunai",
                    instructions = "",
                    discountIdr = "0",
                    shippingIdr = "0",
                    taxPercent = "0",
                    customChargeAmount = "0",
                    customChargeDesc = "",
                    grandTotal = 35_000,
                    createdAt = 100_000,
                    updatedAt = 100_000,
                    updatedBy = "android-a",
                ),
                listOf(
                    OrderItemEntity(
                        orderId = 0,
                        productId = "p1",
                        name = "Pempek kapal selam",
                        subtitle = null,
                        price = 20_000,
                        qty = 1,
                        badgeLabel = "",
                        position = 0,
                    ),
                    OrderItemEntity(
                        orderId = 0,
                        productId = "p2",
                        name = "Es teh",
                        subtitle = null,
                        price = 15_000,
                        qty = 1,
                        badgeLabel = "",
                        position = 1,
                    ),
                ),
            )
            val oldEngine = GoogleDriveSyncEngine(
                drive = drive,
                transfer = RoomOrdersGateway(oldDb, deviceId = "android-a"),
                sync = oldDb.sync(),
                dbPath = "unused-a",
                deviceId = { "android-a" },
                appVersion = "test",
                now = { 200_000 },
            )
            val backup = oldEngine.backup()
            assertEquals(3, backup.lines)
            assertTrue(drive.backupFiles().isNotEmpty())

            // Clearing local data removes the database and the device checkpoint.
            val freshEngine = GoogleDriveSyncEngine(
                drive = drive,
                transfer = RoomOrdersGateway(freshDb, deviceId = "android-b"),
                sync = freshDb.sync(),
                dbPath = "unused-b",
                deviceId = { "android-b" },
                appVersion = "test",
                now = { 300_000 },
            )
            val report = freshEngine.sync()

            assertTrue(report.fullResync)
            assertEquals(1, report.appliedRows)
            assertTrue(freshDb.orders().countInRange(90_000, 200_000) == 1)
            val restored = freshDb.orders().findByUid(orderUid)
            assertNotNull(restored)
            assertEquals("Bu Sari", restored!!.order.customerName)
            assertEquals(35_000L, restored.order.grandTotal)
            assertEquals("android-a", restored.order.updatedBy)
            assertEquals(2, restored.items.size)
            assertEquals(setOf("Pempek kapal selam", "Es teh"), restored.items.map { it.name }.toSet())

            // The restored order belongs to Device A; Device B must not re-upload it.
            val second = freshEngine.sync()
            assertEquals(0, second.uploadedChanges)
            assertEquals(0, second.downloadedChanges)
            assertEquals(1, freshDb.orders().count())
        } finally {
            oldDb.close()
            freshDb.close()
        }
    }

    private class DecodedOrder(
        val uid: String,
        val customerName: String,
        val customerPhone: String,
        val dateText: String,
        val mode: String,
        val paymentMethod: String,
        val instructions: String,
        val discountIdr: String,
        val shippingIdr: String,
        val taxPercent: String,
        val customChargeAmount: String,
        val customChargeDesc: String,
        val grandTotal: Long,
        val createdAt: Long,
        val updatedAt: Long,
        val updatedBy: String,
        val items: List<TransferOrderItem>,
    ) {
        fun toTransferOrder(localId: Long): TransferOrder = TransferOrder(
            id = localId,
            uid = uid,
            customerName = customerName,
            customerPhone = customerPhone,
            dateText = dateText,
            mode = mode,
            paymentMethod = paymentMethod,
            instructions = instructions,
            discountIdr = discountIdr,
            shippingIdr = shippingIdr,
            taxPercent = taxPercent,
            customChargeAmount = customChargeAmount,
            customChargeDesc = customChargeDesc,
            grandTotal = grandTotal,
            createdAt = createdAt,
            updatedAt = updatedAt,
            items = items,
            deviceId = updatedBy,
        )
    }

    private class RoomOrdersGateway(
        private val database: MonitorDatabase,
        private val deviceId: String,
    ) : SyncTransferGateway {
        private val writer = TransferWriter(database, localDeviceId = { deviceId })

        override suspend fun exportChanges(request: TransferChangeExportRequest): SyncExport {
            val rows = database.orders().syncChangesSince(request.sinceMillis)
                .filter {
                    request.sinceMillis == 0L ||
                        it.order.updatedBy.isEmpty() ||
                        it.order.updatedBy == request.deviceId
                }
            val lines = rows.map { encode(it) }
            val bytes = if (lines.isEmpty()) {
                ByteArray(0)
            } else {
                (lines.joinToString("\n") + "\n").encodeToByteArray()
            }
            return SyncExport(
                bytes = bytes,
                result = TransferExportResult(
                    bytes = bytes.size.toLong(),
                    lines = GoogleDriveSyncEngine.EMPTY_CHANGE_LINES + rows.size,
                    orders = rows.size,
                    sha256 = "",
                ),
            )
        }

        override suspend fun applyChanges(bytes: ByteArray): TransferPreview {
            if (bytes.isEmpty()) {
                return preview(TransferCounts())
            }
            val incoming = bytes.decodeToString().trimEnd('\n').split('\n').map { decode(it) }
            val entries = mutableListOf<TransferEntry>()
            val conflicts = mutableListOf<TransferConflict>()
            var insert = 0
            var update = 0
            var skip = 0
            for (order in incoming) {
                val existing = database.orders().findByUid(order.uid)
                if (existing == null) {
                    entries += TransferEntry.Insert(TransferRow.Order(order.toTransferOrder(localId = 0)))
                    insert++
                    continue
                }
                val remote = order.updatedAt to order.updatedBy
                val local = existing.order.updatedAt to existing.order.updatedBy
                if (remote == local) {
                    skip++
                    continue
                }
                val remoteWins = remote.first > local.first ||
                    (remote.first == local.first && remote.second > local.second)
                conflicts += TransferConflict(
                    table = "orders",
                    rowKey = order.uid,
                    localUpdatedAt = existing.order.updatedAt,
                    remoteUpdatedAt = order.updatedAt,
                    remoteDeviceId = order.updatedBy,
                    winner = if (remoteWins) TransferConflictWinner.Remote else TransferConflictWinner.Local,
                )
                if (remoteWins) {
                    entries += TransferEntry.Replace(
                        TransferRow.Order(order.toTransferOrder(localId = existing.order.id)),
                    )
                    update++
                } else {
                    skip++
                }
            }
            if (entries.isNotEmpty()) {
                writer.write(
                    TransferBatch(
                        entries = entries,
                        skipped = skip,
                        lastLine = incoming.size,
                        finished = true,
                    ),
                )
            }
            return preview(
                counts = TransferCounts(insert = insert, update = update, skip = skip),
                conflicts = conflicts,
            )
        }

        private fun preview(
            counts: TransferCounts,
            conflicts: List<TransferConflict> = emptyList(),
        ): TransferPreview = TransferPreview(
            counts = counts,
            orders = 0,
            items = 0,
            catalog = 0,
            paymentMethods = 0,
            hasStore = false,
            errors = emptyList(),
            errorsTruncated = false,
            version = 2,
            dbSchema = 18,
            appVersion = "test",
            exportedAt = "",
            conflicts = conflicts,
        )

        private fun encode(row: OrderWithItems): String {
            val order = row.order
            val items = row.items.sortedBy { it.position }.joinToString(ITEM_SEPARATOR.toString()) { item ->
                listOf(
                    item.productId,
                    item.name,
                    item.subtitle.orEmpty(),
                    item.price.toString(),
                    item.qty.toString(),
                    item.badgeLabel,
                    item.position.toString(),
                ).joinToString(ITEM_PART_SEPARATOR.toString())
            }
            return listOf(
                "ORDER",
                order.uid,
                order.customerName,
                order.customerPhone,
                order.dateText,
                order.mode,
                order.paymentMethod,
                order.instructions,
                order.discountIdr,
                order.shippingIdr,
                order.taxPercent,
                order.customChargeAmount,
                order.customChargeDesc,
                order.grandTotal.toString(),
                order.createdAt.toString(),
                order.updatedAt.toString(),
                order.updatedBy,
                items,
            ).joinToString(FIELD_SEPARATOR.toString())
        }

        private fun decode(line: String): DecodedOrder {
            val parts = line.split(FIELD_SEPARATOR)
            require(parts.size == 18 && parts[0] == "ORDER") { "baris order tidak valid" }
            val items = parts[17].split(ITEM_SEPARATOR).filter { it.isNotEmpty() }.mapIndexed { index, raw ->
                val item = raw.split(ITEM_PART_SEPARATOR)
                require(item.size == 7) { "baris item tidak valid" }
                TransferOrderItem(
                    id = 0,
                    orderId = 0,
                    productId = item[0],
                    name = item[1],
                    subtitle = item[2].takeIf { it.isNotEmpty() },
                    price = item[3].toLong(),
                    qty = item[4].toLong(),
                    badgeLabel = item[5],
                    position = item[6].toLong().takeIf { it >= 0 } ?: index.toLong(),
                )
            }
            return DecodedOrder(
                uid = parts[1],
                customerName = parts[2],
                customerPhone = parts[3],
                dateText = parts[4],
                mode = parts[5],
                paymentMethod = parts[6],
                instructions = parts[7],
                discountIdr = parts[8],
                shippingIdr = parts[9],
                taxPercent = parts[10],
                customChargeAmount = parts[11],
                customChargeDesc = parts[12],
                grandTotal = parts[13].toLong(),
                createdAt = parts[14].toLong(),
                updatedAt = parts[15].toLong(),
                updatedBy = parts[16],
                items = items,
            )
        }
    }

    private companion object {
        const val FIELD_SEPARATOR = '\u001F'
        const val ITEM_SEPARATOR = '\u001E'
        const val ITEM_PART_SEPARATOR = '\u001D'
    }
}
