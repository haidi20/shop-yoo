package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.open
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferSendSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readByteArray
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

/**
 * The whole iOS receive path on the simulator: a real snapshot written by
 * [IosLanExportWriter], opened by the C-ABI import bridge, previewed against a
 * second Room file, and written row by row by [TransferWriter].
 *
 * The scenario is the one the cashier asked about: the receiving device has
 * day 1, 2, and 3; the sending device only carries day 2 and 3. Day 1 must
 * survive, day 2 must take the newer copy, and day 3 must be inserted. No stub
 * sits between the two databases; only the engine object is real.
 */
class IosTransferRoundTripTest {

    private val noCancel = object : TransferCancelHandle {
        override fun cancel() = Unit
    }

    @Test
    fun sending_two_of_three_days_keeps_the_untouched_day() = runBlocking<Unit> {
        val sourcePath = testDatabasePath()
        val targetPath = testDatabasePath()
        val root = Path(NSTemporaryDirectory() + "ios-round-trip-" + NSUUID().UUIDString)
        SystemFileSystem.createDirectories(root)
        val source = MonitorDatabase.open(sourcePath)
        val target = MonitorDatabase.open(targetPath)
        try {
            // Day 2 exists on both sides, but the sender edited it later.
            source.orders().insertOrder(order("uid-day-2", "Hari 2 (baru)", updatedAt = DAY_2 + 60_000))
            source.orders().insertOrder(order("uid-day-3", "Hari 3", updatedAt = DAY_3))

            target.orders().insertOrder(order("uid-day-1", "Hari 1", updatedAt = DAY_1))
            target.orders().insertOrder(order("uid-day-2", "Hari 2 (lama)", updatedAt = DAY_2))
            // Day 3 is missing on the receiver, so it must be inserted.

            val file = LanExportCache(root, IosLanExportWriter()).prepare(
                TransferSendSource.FullBackup(
                    TransferChangeExportRequest(
                        dbPath = sourcePath,
                        deviceId = "ios-sender",
                        sinceMillis = 0,
                        appVersion = "0.2.71",
                        nowMillis = NOW,
                    ),
                ),
                noCancel,
            )

            val engine = IosTransferEngine()
            val repository = ReportTransferRepository(
                engine = engine,
                writer = TransferWriter(target, localDeviceId = { "android-receiver" }),
            )
            val session = repository.openImport(file.path.toString())
            assertNotNull(session)
            session.use { open ->
                val preview = repository.preview(
                    open,
                    targetPath,
                    TransferConflictPolicy.UpdateIfNewer,
                )
                // Day 2 replaced, day 3 inserted, nothing deleted.
                assertEquals(1, preview.counts.insert, preview.toString())
                assertEquals(1, preview.counts.update, preview.toString())
                assertEquals(0, preview.counts.error, preview.toString())
                assertTrue(preview.errors.isEmpty(), preview.errors.toString())

                val outcome = repository.import(open)
                assertTrue(outcome is ImportOutcome.Finished, outcome.toString())
                assertEquals(1, outcome.summary.insert)
                assertEquals(1, outcome.summary.update)
            }

            val orders = target.orders().all().map { it.order }
            assertEquals(3, orders.size, "day 1 must survive the import")
            val byUid = orders.associateBy { it.uid }
            assertEquals("Hari 1", byUid["uid-day-1"]?.customerName)
            assertEquals("Hari 2 (baru)", byUid["uid-day-2"]?.customerName)
            assertEquals(DAY_2 + 60_000, byUid["uid-day-2"]?.updatedAt)
            assertEquals("Hari 3", byUid["uid-day-3"]?.customerName)
            assertEquals("ios-sender", byUid["uid-day-3"]?.updatedBy)

            // The snapshot copy is the sender's; the receiver only owns cache
            // files it created itself, so this one is still on disk and the
            // test removes it.
            file.delete()
        } finally {
            source.close()
            target.close()
            deleteRecursively(root)
            removeDatabase(sourcePath)
            removeDatabase(targetPath)
        }
    }

    @Test
    fun an_in_memory_file_is_deleted_when_the_session_closes() = runBlocking<Unit> {
        val sourcePath = testDatabasePath()
        val targetPath = testDatabasePath()
        val root = Path(NSTemporaryDirectory() + "ios-round-trip-bytes-" + NSUUID().UUIDString)
        SystemFileSystem.createDirectories(root)
        val source = MonitorDatabase.open(sourcePath)
        val target = MonitorDatabase.open(targetPath)
        try {
            source.orders().insertOrder(order("uid-only", "Hanya satu", updatedAt = DAY_1))
            val file = LanExportCache(root, IosLanExportWriter()).prepare(
                TransferSendSource.FullBackup(
                    TransferChangeExportRequest(
                        dbPath = sourcePath,
                        deviceId = "ios-sender",
                        sinceMillis = 0,
                        appVersion = "0.2.71",
                        nowMillis = NOW,
                    ),
                ),
                noCancel,
            )
            val bytes = SystemFileSystem.source(file.path).buffered().use {
                it.readByteArray()
            }
            file.delete()

            val session = IosTransferEngine().openImportBytes(bytes) as IosImportSession
            val pathBeforeClose = session.ownedCachePath
            assertNotNull(pathBeforeClose)
            assertTrue(SystemFileSystem.exists(Path(pathBeforeClose)))

            session.close()
            assertTrue(
                !SystemFileSystem.exists(Path(pathBeforeClose)),
                "the temporary copy must not outlive the session",
            )
        } finally {
            source.close()
            target.close()
            deleteRecursively(root)
            removeDatabase(sourcePath)
            removeDatabase(targetPath)
        }
    }

    private fun order(uid: String, name: String, updatedAt: Long) = OrderEntity(
        uid = uid,
        customerName = name,
        customerPhone = "",
        dateText = "31/12/2026",
        mode = "Dine-in",
        paymentMethod = "Tunai",
        instructions = "",
        discountIdr = "0",
        shippingIdr = "0",
        taxPercent = "0",
        customChargeAmount = "0",
        customChargeDesc = "",
        grandTotal = 10_000,
        createdAt = updatedAt,
        updatedAt = updatedAt,
        updatedBy = "ios-sender",
    )

    @OptIn(ExperimentalForeignApi::class)
    private fun testDatabasePath(): String =
        "${NSTemporaryDirectory()}shop-yoo-round-trip-${NSUUID().UUIDString}.db"

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
        }
    }

    private fun deleteRecursively(path: Path) {
        SystemFileSystem.list(path).forEach { child ->
            if (SystemFileSystem.metadataOrNull(child)?.isDirectory == true) {
                deleteRecursively(child)
            } else {
                SystemFileSystem.delete(child)
            }
        }
        SystemFileSystem.delete(path)
    }

    private companion object {
        const val NOW = 1_797_600_000_000L
        const val DAY_1 = 1_797_512_400_000L
        const val DAY_2 = DAY_1 + 86_400_000L
        const val DAY_3 = DAY_2 + 86_400_000L
    }
}
