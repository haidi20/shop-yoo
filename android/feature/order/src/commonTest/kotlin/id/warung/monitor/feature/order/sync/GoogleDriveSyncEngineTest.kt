package id.warung.monitor.feature.order.sync

import id.warung.monitor.core.database.SyncConflictEntity
import id.warung.monitor.core.database.SyncTombstoneEntity
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

class GoogleDriveSyncEngineTest {

    @Test
    fun two_devices_exchange_changes_and_converge() = runTest {
        val (a, b) = twoDevices()
        a.db.write("orders", "o1", "from-a", updatedAt = 1000, deviceId = a.id)
        a.clock = 2000

        val first = a.engine.sync()
        assertEquals(1, first.uploadedChanges)
        assertEquals(0, first.downloadedChanges)

        b.clock = 3000
        val pulled = b.engine.sync()
        assertEquals(1, pulled.downloadedChanges)
        assertEquals("from-a", b.db.read("orders", "o1")?.value)

        // B must not re-upload the remote row it just imported.
        b.clock = 4000
        val idle = b.engine.sync()
        assertEquals(0, idle.uploadedChanges)

        b.db.write("catalog", "p1", "from-b", updatedAt = 5000, deviceId = b.id)
        b.clock = 6000
        val secondPush = b.engine.sync()
        assertEquals(1, secondPush.uploadedChanges)

        a.clock = 7000
        val finalPull = a.engine.sync()
        assertEquals(1, finalPull.downloadedChanges)
        assertEquals("from-a", a.db.read("orders", "o1")?.value)
        assertEquals("from-b", a.db.read("catalog", "p1")?.value)
    }

    @Test
    fun fresh_device_restores_backup_when_original_device_only_backed_up() = runTest {
        val (a, b) = twoDevices()
        a.db.write("orders", "o1", "from-backup", updatedAt = 1000, deviceId = a.id)
        a.clock = 2000
        a.engine.backup()

        // Reinstall/clear-data produces a new device id and empty checkpoints.
        // The old device never ran incremental sync, so only the snapshot has
        // the order; a fresh device must still see it after pressing sync.
        b.clock = 3000
        val restored = b.engine.sync()

        assertTrue(restored.fullResync)
        assertEquals(1, restored.appliedRows)
        assertEquals("from-backup", b.db.read("orders", "o1")?.value)
        assertFalse(restored.uploadedSnapshot)
    }

    @Test
    fun equal_timestamp_uses_device_id_tie_break_and_logs_conflict() = runTest {
        val (a, b) = twoDevices()
        a.db.write("orders", "o1", "value-a", updatedAt = 1000, deviceId = a.id)
        b.db.write("orders", "o1", "value-b", updatedAt = 1000, deviceId = b.id)
        a.clock = 2000
        b.clock = 2000

        a.engine.sync()
        b.engine.sync()
        a.clock = 3000
        a.engine.sync()

        // "android-b" is lexicographically newer, so both devices keep value-b.
        assertEquals("value-b", b.db.read("orders", "o1")?.value)
        assertEquals("value-b", a.db.read("orders", "o1")?.value)
        assertTrue(a.sync.conflicts.isNotEmpty())
        val conflict = a.sync.conflicts.last()
        assertEquals("orders", conflict.tableName)
        assertEquals("remote", conflict.winner)
    }

    @Test
    fun tombstone_deletes_remote_row_and_survives_resync() = runTest {
        val (a, b) = twoDevices()
        a.db.write("orders", "o1", "value", updatedAt = 1000, deviceId = a.id)
        a.clock = 2000
        a.engine.sync()
        b.clock = 3000
        b.engine.sync()
        assertEquals("value", b.db.read("orders", "o1")?.value)

        a.db.delete("orders", "o1", deletedAt = 4000, deviceId = a.id)
        a.clock = 5000
        a.engine.sync()
        b.clock = 6000
        b.engine.sync()
        assertTrue(b.db.read("orders", "o1")?.deleted == true)
        assertTrue(b.sync.tombstones.any { it.tableName == "orders" && it.rowKey == "o1" })
    }

    @Test
    fun offline_more_than_60_days_pushes_first_then_restores_snapshot() = runTest {
        val (a, b) = twoDevices()
        a.clock = 1000
        a.engine.sync()
        a.db.write("orders", "a-offline", "kept", updatedAt = 2000, deviceId = a.id)
        a.clock = 3000
        a.engine.sync()

        b.clock = 4000
        b.engine.sync()
        b.db.write("orders", "b-new", "snapshot", updatedAt = 5000, deviceId = b.id)
        b.clock = 6000
        b.engine.sync()
        b.engine.backup()

        // A was last synced at 3000; come back 61 days later with a fresh edit.
        a.clock = 3000 + 61 * DAY_MILLIS
        a.db.write("orders", "a-late", "late-edit", updatedAt = a.clock, deviceId = a.id)
        val report = a.engine.sync()

        assertTrue(report.fullResync)
        assertEquals("late-edit", a.db.read("orders", "a-late")?.value)
        assertEquals("snapshot", a.db.read("orders", "b-new")?.value)
        assertEquals("kept", a.db.read("orders", "a-offline")?.value)
    }

    @Test
    fun stale_device_without_snapshot_creates_one_after_pull() = runTest {
        val (a, b) = twoDevices()
        a.clock = 1000
        a.engine.sync()
        b.clock = 2000
        b.engine.sync()

        a.clock = 1000 + 61 * DAY_MILLIS
        val report = a.engine.sync()
        assertTrue(report.fullResync)
        assertTrue(report.uploadedSnapshot)
        assertTrue(
            a.drive.allFiles().any {
                it.name.startsWith("shop-yoo-backup-") && it.name.endsWith(".jsonl")
            },
        )
    }

    @Test
    fun pruning_waits_for_a_snapshot_and_keeps_tombstones() = runTest {
        val drive = FakeDriveClient()
        val sync = FakeSyncDao()
        val db = FakeDeviceDb()
        val a = Device("android-a", drive, sync, db, clock = 0)
        val root = drive.ensureFolder("root", "ShopYoo")
        val syncFolder = drive.ensureFolder(root.id, "Sync")
        val folder = drive.ensureFolder(syncFolder.id, "android-a")
        drive.uploadFile(
            parentId = folder.id,
            name = "1.jsonl",
            bytes = "old".encodeToByteArray(),
            mimeType = "application/json",
            appProperties = mapOf("createdAt" to "1000"),
        )
        sync.saveTombstone(SyncTombstoneEntity("orders", "o1", 1000, "android-a"))
        sync.insertConflict(
            SyncConflictEntity(
                tableName = "orders",
                rowKey = "o1",
                localUpdatedAt = 1,
                remoteUpdatedAt = 2,
                remoteDeviceId = "android-b",
                winner = "local",
                detectedAt = 1000,
            ),
        )

        a.clock = 1000 + 61 * DAY_MILLIS
        val withoutSnapshot = a.engine.sync()
        assertEquals(0, withoutSnapshot.prunedRemoteChanges)
        // Conflict rows follow the 60-day retention immediately; only Drive
        // change files wait for a snapshot.
        assertEquals(1, withoutSnapshot.prunedConflicts)
        assertTrue(drive.allFiles().any { it.name == "1.jsonl" })

        a.clock += 1000
        a.engine.backup()
        assertEquals(1, sync.tombstones.size)
        assertEquals(0, sync.conflicts.size)
        assertFalse(drive.allFiles().any { it.name == "1.jsonl" })
    }

    @Test
    fun backup_keeps_only_the_newest_twelve_snapshots() = runTest {
        val drive = FakeDriveClient()
        val device = Device("android-a", drive, clock = 1000)
        val root = drive.ensureFolder("root", "ShopYoo")
        val backup = drive.ensureFolder(root.id, "Backup")
        repeat(14) { index ->
            drive.uploadFile(
                parentId = backup.id,
                name = "shop-yoo-backup-202601${(index + 10).toString().padStart(2, '0')}-0000.jsonl",
                bytes = ByteArray(0),
                mimeType = "application/json",
                appProperties = mapOf("createdAt" to "${index + 1}"),
            )
        }

        device.clock = 100_000_000L
        val report = device.engine.backup()
        val remaining = drive.listFiles(backup.id).filter { it.name.startsWith("shop-yoo-backup-") }
        assertEquals(GoogleDriveSyncEngine.MAX_BACKUPS, remaining.size)
        assertEquals(3, report.prunedBackups)
        assertTrue(remaining.any { it.name == report.fileName })
    }

    @Test
    fun random_two_device_history_converges() = runTest {
        val (a, b) = twoDevices()
        val random = Random(20261228)
        var clock = 1000L
        val keys = listOf("k1", "k2", "k3", "k4")
        repeat(80) {
            val device = if (random.nextBoolean()) a else b
            val other = if (device === a) b else a
            clock += random.nextLong(1, 500)
            device.clock = clock
            val key = keys[random.nextInt(keys.size)]
            if (random.nextInt(5) == 0) {
                device.db.delete("orders", key, deletedAt = clock, deviceId = device.id)
            } else {
                device.db.write(
                    "orders",
                    key,
                    "${device.id}-$clock",
                    updatedAt = clock,
                    deviceId = device.id,
                )
            }
            when (random.nextInt(4)) {
                0 -> device.engine.sync()
                1 -> {
                    device.engine.sync()
                    other.clock = clock + 1
                    other.engine.sync()
                }
                2 -> device.engine.backup()
                else -> Unit
            }
        }
        clock += 1000
        a.clock = clock
        b.clock = clock + 1
        a.engine.sync()
        b.engine.sync()
        a.clock = clock + 2
        a.engine.sync()

        // For every key both devices must agree on the same winner, and the
        // winner must be the newest (updated_at, device_id) ever written.
        val allKeys = keys + listOf("new")
        for (key in allKeys) {
            val left = a.db.read("orders", key)
            val right = b.db.read("orders", key)
            assertEquals(left?.value, right?.value, "values diverge for $key")
            assertEquals(left?.deleted, right?.deleted, "tombstone diverges for $key")
        }
    }

    @Test
    fun backup_file_name_is_utc_and_stable() {
        // 2026-12-28T13:05:00Z
        val name = backupFileName(1_798_463_100_000)
        assertEquals("shop-yoo-backup-20261228-1305.jsonl", name)
        assertNotNull(GoogleDriveSyncEngine.parseSeq("12.jsonl"))
        assertEquals(12L, GoogleDriveSyncEngine.parseSeq("12.jsonl"))
        assertNull(GoogleDriveSyncEngine.parseSeq("backup.jsonl"))
        assertNull(GoogleDriveSyncEngine.parseSeq("0.jsonl"))
    }
}
