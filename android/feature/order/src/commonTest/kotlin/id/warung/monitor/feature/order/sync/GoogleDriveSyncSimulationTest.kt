package id.warung.monitor.feature.order.sync

import id.warung.monitor.core.database.SyncCheckpointEntity
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlinx.coroutines.test.runTest

internal const val SYNC_SIM_RANDOM_SCENARIOS: Int = 1_000
internal const val SYNC_SIM_FRESH_SCENARIOS: Int = 250
internal const val SYNC_SIM_FAULT_SCENARIOS: Int = 250
internal const val SYNC_SIM_PROPERTY_ITERATIONS: Int = 500

/**
 * Seeded simulation matrix for Google Drive sync.
 *
 * The first three tests are deterministic multi-device simulations (seed ->
 * failure log -> exact reproduction). The property tests check invariants that
 * must hold for every input, not just hand-picked cases.
 */
class GoogleDriveSyncSimulationTest {

    @Test
    fun thousand_seeded_multi_device_scenarios_converge() = runTest(timeout = 5.minutes) {
        for (seed in 1..SYNC_SIM_RANDOM_SCENARIOS) {
            runSyncSimulation(seed)
        }
    }

    @Test
    fun fresh_device_restores_backup_after_clear_local_scenarios() = runTest(timeout = 5.minutes) {
        for (index in 0 until SYNC_SIM_FRESH_SCENARIOS) {
            runFreshRestoreSimulation(seed = 100_000 + index)
        }
    }

    @Test
    fun fault_injection_scenarios_recover_without_data_loss() = runTest(timeout = 5.minutes) {
        for (index in 0 until SYNC_SIM_FAULT_SCENARIOS) {
            runFaultSimulation(seed = 200_000 + index)
        }
    }

    @Test
    fun backup_then_clear_local_then_fresh_sync_restores_orders() = runTest {
        val drive = FakeDriveClient()
        val old = Device("android-a", drive, clock = 10_000)
        old.db.write("orders", "o1", "pesan-kopi", updatedAt = 11_000, deviceId = old.id)
        old.db.write("orders", "o2", "pempek", updatedAt = 12_000, deviceId = old.id)
        old.clock = 13_000
        val backup = old.engine.backup()
        assertTrue(backup.lines >= 4)

        // Clearing app data discards the old database, checkpoint and device id.
        val fresh = Device("android-b", drive, clock = 20_000)
        val report = fresh.engine.sync()

        assertTrue(report.fullResync)
        assertFalse(report.uploadedSnapshot)
        assertEquals(2, fresh.db.snapshot().size)
        assertEquals("pesan-kopi", fresh.db.read("orders", "o1")?.value)
        assertEquals("pempek", fresh.db.read("orders", "o2")?.value)
    }

    @Test
    fun backup_pushes_incremental_changes_for_existing_devices() = runTest {
        val drive = FakeDriveClient()
        val a = Device("android-a", drive, clock = 10_000)
        val b = Device("android-b", drive, clock = 10_000)
        a.db.write("orders", "o1", "awal", updatedAt = 11_000, deviceId = a.id)
        a.clock = 12_000
        a.engine.sync()
        b.clock = 13_000
        b.engine.sync()

        // A edits while B is up to date, then only presses Backup.
        a.db.write("orders", "o1", "baru", updatedAt = 20_000, deviceId = a.id)
        a.clock = 21_000
        a.engine.backup()

        // B is neither fresh nor stale, yet must pull A's newer row.
        b.clock = 22_000
        val report = b.engine.sync()
        assertFalse(report.fullResync)
        assertEquals(1, report.downloadedChanges)
        assertEquals("baru", b.db.read("orders", "o1")?.value)
    }

    @Test
    fun backup_from_partial_device_pulls_before_snapshot_and_prune() = runTest {
        val drive = FakeDriveClient()
        val a = Device("android-a", drive, clock = 1_000)
        val b = Device("android-b", drive, clock = 3_000)
        a.db.write("orders", "o1", "dari-a", updatedAt = 1_000, deviceId = a.id)
        a.clock = 2_000
        a.engine.sync()

        // B only has a local row. Its backup must still pull A's change before
        // uploading the snapshot, otherwise a later prune would delete A's row.
        b.db.write("orders", "o2", "dari-b", updatedAt = 3_000, deviceId = b.id)
        b.clock = 4_000
        b.engine.backup()

        a.clock = 4_000 + 61 * DAY_MILLIS
        a.engine.sync()
        val fresh = Device("android-c", drive, clock = a.clock + 1)
        val restored = fresh.engine.sync()

        assertTrue(restored.fullResync)
        assertEquals("dari-a", fresh.db.read("orders", "o1")?.value)
        assertEquals("dari-b", fresh.db.read("orders", "o2")?.value)
    }

    @Test
    fun seed_5_regression_converges_after_retention_prune() = runTest {
        runSyncSimulation(5)
    }

    @Test
    fun seed_35_regression_converges_with_same_millisecond_device_ties() = runTest {
        runSyncSimulation(35)
    }

    @Test
    fun seed_411_regression_converges_with_same_millisecond_device_ties() = runTest {
        runSyncSimulation(411)
    }

    @Test
    fun legacy_snapshot_is_refreshed_before_pruning_expired_changes() = runTest {
        val drive = FakeDriveClient()
        val device = Device("android-a", drive, clock = 10_000)
        val root = drive.putFolder("root", "ShopYoo")
        val syncFolder = drive.putFolder(root.id, "Sync")
        val ownFolder = drive.putFolder(syncFolder.id, device.id)
        val backupFolder = drive.putFolder(root.id, "Backup")
        drive.putFile(
            backupFolder.id,
            "shop-yoo-backup-20200101-0000.jsonl",
            ByteArray(0),
            createdAt = 1,
        )
        val oldChange = drive.putFile(ownFolder.id, "1.jsonl", ByteArray(0), createdAt = 1)
        device.clock = 10_000 + 61 * DAY_MILLIS

        val report = device.engine.sync()

        assertTrue(report.uploadedSnapshot)
        assertEquals(1, report.prunedRemoteChanges)
        assertFalse(drive.allFiles().any { it.id == oldChange.id })
        val latestBackup = drive.backupFiles().maxBy { it.createdAt }
        assertEquals("true", latestBackup.appProperties[GoogleDriveSyncEngine.PROP_COMPLETE])
    }

    @Test
    fun corrupt_change_file_fails_cleanly_and_retry_converges() = runTest {
        val drive = FakeDriveClient()
        val a = Device("android-a", drive, clock = 10_000)
        a.db.write("orders", "o1", "satu", updatedAt = 11_000, deviceId = a.id)
        a.clock = 12_000
        a.engine.sync()
        a.db.write("orders", "o2", "dua", updatedAt = 13_000, deviceId = a.id)
        a.clock = 14_000
        a.engine.sync()

        val root = assertNotNull(drive.folderByName("root", "ShopYoo"))
        val syncFolder = assertNotNull(drive.folderByName(root.id, "Sync"))
        val aFolder = assertNotNull(drive.folderByName(syncFolder.id, a.id))
        val corrupt = drive.putFile(
            parentId = aFolder.id,
            name = "3.jsonl",
            bytes = FakeTransferGateway.CORRUPT_MARKER,
            createdAt = 15_000,
        )

        val b = Device("android-b", drive, clock = 20_000)
        val error = assertFailsWith<GoogleDriveSyncException> { b.engine.sync() }
        assertTrue(error.message.orEmpty().contains("tidak valid"))
        // Files 1 and 2 were applied and checkpointed; the corrupt file was not.
        assertEquals("satu", b.db.read("orders", "o1")?.value)
        assertEquals("dua", b.db.read("orders", "o2")?.value)
        assertEquals(2L, b.sync.checkpoint(a.id)?.lastSeq)

        drive.removeFile(corrupt.id)
        val retry = b.engine.sync()
        assertEquals(0, retry.downloadedChanges)
        assertEquals("satu", b.db.read("orders", "o1")?.value)
        assertEquals("dua", b.db.read("orders", "o2")?.value)
    }

    @Test
    fun every_drive_operation_failure_recovers_on_retry() = runTest {
        for (operation in DriveOperation.entries) {
            val drive = FakeDriveClient()
            val a = Device("android-a", drive, clock = 10_000)
            val b = Device("android-b", drive, clock = 10_000)
            a.db.write("orders", "o1", "dari-a", updatedAt = 11_000, deviceId = a.id)
            a.clock = 12_000
            a.engine.sync()
            b.db.write("orders", "o2", "dari-b", updatedAt = 13_000, deviceId = b.id)
            b.clock = 14_000

            drive.failNext(operation, 1)
            try {
                b.engine.sync()
            } catch (_: FakeDriveException) {
                // Expected for the operations that sync actually reaches.
            } finally {
                drive.clearFailures()
            }
            b.clock = 20_000
            b.engine.sync()
            a.clock = 21_000
            a.engine.sync()

            val reference = ReferenceModel()
            reference.write("orders", "o1", "dari-a", 11_000, "android-a")
            reference.write("orders", "o2", "dari-b", 13_000, "android-b")
            assertConvergence(listOf(a, b), reference, seed = 0, events = listOf("operation=$operation"))
        }
    }

    @Test
    fun duplicate_seq_files_are_applied_once_and_converge() = runTest {
        val drive = FakeDriveClient()
        val a = Device("android-a", drive, clock = 10_000)
        a.db.write("orders", "o1", "dari-a", updatedAt = 11_000, deviceId = a.id)
        a.clock = 12_000
        a.engine.sync()

        val root = assertNotNull(drive.folderByName("root", "ShopYoo"))
        val syncFolder = assertNotNull(drive.folderByName(root.id, "Sync"))
        val aFolder = assertNotNull(drive.folderByName(syncFolder.id, a.id))
        val duplicateDb = FakeDeviceDb()
        duplicateDb.write("orders", "o2", "duplikat", updatedAt = 5_000, deviceId = "android-x")
        drive.putFile(
            parentId = aFolder.id,
            name = "1.jsonl",
            bytes = duplicateDb.encode(duplicateDb.snapshot().values.toList()),
            createdAt = 12_000,
        )

        val b = Device("android-b", drive, clock = 20_000)
        val report = b.engine.sync()
        assertEquals(1, report.downloadedChanges)
        assertEquals("dari-a", b.db.read("orders", "o1")?.value)
        // The second file with the same seq is skipped; no crash or duplicate apply.
        assertEquals(null, b.db.read("orders", "o2"))

        val reference = ReferenceModel()
        reference.write("orders", "o1", "dari-a", 11_000, "android-a")
        assertConvergence(listOf(b), reference, seed = 0, events = listOf("duplicate-seq"))
    }

    @Test
    fun lww_apply_is_order_independent_for_500_random_batches() {
        repeat(SYNC_SIM_PROPERTY_ITERATIONS) { iteration ->
            val random = Random(10_000 + iteration)
            val versionKeys = mutableSetOf<String>()
            val rows = mutableListOf<FakeRow>()
            val target = random.nextInt(5, 40)
            while (rows.size < target) {
                val table = arrayOf("orders", "order_items", "catalog")[random.nextInt(3)]
                val key = "k${random.nextInt(6)}"
                val updatedAt = random.nextLong(0, 12)
                val deviceId = arrayOf("android-a", "android-b", "android-c")[random.nextInt(3)]
                val versionKey = "$table/$key/$updatedAt/$deviceId"
                if (!versionKeys.add(versionKey)) continue
                val deleted = random.nextInt(5) == 0
                rows += FakeRow(
                    table = table,
                    key = key,
                    value = if (deleted) "" else "v${random.nextInt(100)}",
                    updatedAt = updatedAt,
                    deviceId = deviceId,
                    deleted = deleted,
                )
            }

            val left = FakeDeviceDb()
            val right = FakeDeviceDb()
            val model = ReferenceModel()
            rows.forEach { row ->
                left.apply(row)
                model.apply(row)
            }
            rows.shuffled(Random(50_000 + iteration)).forEach { row -> right.apply(row) }

            assertEquals(left.snapshot(), right.snapshot(), "iteration=$iteration order independence")
            assertEquals(model.rows(), left.snapshot(), "iteration=$iteration oracle mismatch")
        }
    }

    @Test
    fun retention_boundary_prunes_only_older_files_after_snapshot() = runTest(timeout = 5.minutes) {
        repeat(SYNC_SIM_PROPERTY_ITERATIONS) { iteration ->
            val random = Random(70_000 + iteration)
            val retention = random.nextLong(10_000, 1_000_000)
            val offset = random.nextLong(-3, 4)
            val snapshotPresent = random.nextBoolean()
            val now = 5_000_000L + iteration * 10_000L
            val cutoff = now - retention
            val drive = FakeDriveClient()
            val device = Device("android-a", drive, clock = now, retentionMillis = retention)
            device.sync.saveCheckpoint(
                SyncCheckpointEntity(
                    deviceId = device.id,
                    lastSyncedAt = now - 1_000,
                    lastPulledAt = now - 1_000,
                    lastUploadedAt = now - 1_000,
                ),
            )
            val root = drive.putFolder("root", "ShopYoo")
            val syncFolder = drive.putFolder(root.id, "Sync")
            val ownFolder = drive.putFolder(syncFolder.id, device.id)
            drive.putFile(ownFolder.id, "1.jsonl", ByteArray(0), createdAt = cutoff + offset)
            if (snapshotPresent) {
                val backup = drive.putFolder(root.id, "Backup")
                drive.putFile(
                    backup.id,
                    "shop-yoo-backup-20200101-0000.jsonl",
                    ByteArray(0),
                    createdAt = 1,
                    extraProperties = mapOf(GoogleDriveSyncEngine.PROP_COMPLETE to "true"),
                )
            }

            device.engine.sync()

            val remains = drive.filesIn(ownFolder.id).any { it.name == "1.jsonl" }
            val expectedRemoved = snapshotPresent && offset < 0
            assertEquals(!expectedRemoved, remains, "iteration=$iteration offset=$offset snapshot=$snapshotPresent")
        }
    }

    @Test
    fun backup_rotation_keeps_exactly_the_newest_max_backups() = runTest(timeout = 5.minutes) {
        repeat(SYNC_SIM_PROPERTY_ITERATIONS) { iteration ->
            val random = Random(90_000 + iteration)
            val maxBackups = random.nextInt(1, 13)
            val existing = random.nextInt(0, 20)
            val now = 100_000_000L + iteration * 100_000L
            val drive = FakeDriveClient()
            val device = Device("android-a", drive, clock = now, maxBackups = maxBackups)
            val root = drive.putFolder("root", "ShopYoo")
            val backupFolder = drive.putFolder(root.id, "Backup")
            repeat(existing) { index ->
                drive.putFile(
                    backupFolder.id,
                    "shop-yoo-backup-20200101-${index.toString().padStart(4, '0')}.jsonl",
                    ByteArray(0),
                    createdAt = 1L + index,
                )
            }

            val report = device.engine.backup()

            val remaining = drive.filesIn(backupFolder.id)
                .filter { it.name.startsWith(GoogleDriveSyncEngine.BACKUP_PREFIX) }
            assertEquals(minOf(existing + 1, maxBackups), remaining.size, "iteration=$iteration")
            assertEquals(maxOf(0, existing + 1 - maxBackups), report.prunedBackups, "iteration=$iteration")
            assertTrue(remaining.any { it.name == report.fileName }, "iteration=$iteration new snapshot")
            val keptExisting = remaining.filter { it.name != report.fileName }.map { it.createdAt }.sorted()
            val expectedKeptExisting = mutableListOf<Long>()
            repeat(minOf(existing, maxBackups - 1)) { index -> expectedKeptExisting += 1L + (existing - 1 - index) }
            assertEquals(expectedKeptExisting.sorted(), keptExisting, "iteration=$iteration newest kept")
        }
    }

    @Test
    fun sync_is_idempotent_and_checkpoints_never_decrease() = runTest(timeout = 5.minutes) {
        repeat(SYNC_SIM_PROPERTY_ITERATIONS) { iteration ->
            val random = Random(110_000 + iteration)
            val drive = FakeDriveClient()
            var now = 1_000_000L + iteration * 10_000L
            val a = Device("android-a", drive, clock = now)
            val b = Device("android-b", drive, clock = now)
            val devices = listOf(a, b)
            repeat(random.nextInt(1, 11)) { writeIndex ->
                now += random.nextLong(1, 1_000)
                val device = devices[random.nextInt(devices.size)]
                device.clock = now
                val table = arrayOf("orders", "order_items", "catalog")[random.nextInt(3)]
                val key = "k${random.nextInt(5)}"
                device.db.write(table, key, "v$writeIndex", updatedAt = now, deviceId = device.id)
            }
            // Converge first; a 1 ms gap avoids re-exporting a row written at
            // the exact same millisecond as the previous sync cutoff.
            now += 10_000
            a.clock = now
            a.engine.sync()
            now += 1
            b.clock = now
            b.engine.sync()
            now += 1
            a.clock = now
            a.engine.sync()

            val before = devices.associate { it.id to it.sync.allCheckpoints().associateBy { cp -> cp.deviceId } }
            repeat(random.nextInt(1, 7)) {
                now += random.nextLong(1, 500)
                val device = devices[random.nextInt(devices.size)]
                device.clock = now
                val report = device.engine.sync()
                assertEquals(0, report.uploadedChanges, "iteration=$iteration uploaded")
                assertEquals(0, report.downloadedChanges, "iteration=$iteration downloaded")
                assertEquals(0, report.appliedRows, "iteration=$iteration applied")
                assertFalse(report.fullResync, "iteration=$iteration fullResync")
                assertFalse(report.uploadedSnapshot, "iteration=$iteration uploadedSnapshot")
            }
            assertCheckpointsMonotonic(before, devices, iteration)
        }
    }

    private suspend fun assertCheckpointsMonotonic(
        before: Map<String, Map<String, SyncCheckpointEntity>>,
        devices: List<Device>,
        iteration: Int,
    ) {
        for (device in devices) {
            val previous = before.getValue(device.id)
            for (checkpoint in device.sync.allCheckpoints()) {
                val old = previous[checkpoint.deviceId]
                if (old == null) {
                    assertTrue(checkpoint.lastSeq >= 0, "iteration=$iteration new cp seq")
                    continue
                }
                assertTrue(checkpoint.lastSeq >= old.lastSeq, "iteration=$iteration seq decreased")
                assertTrue(checkpoint.lastUploadedAt >= old.lastUploadedAt, "iteration=$iteration uploadedAt")
                assertTrue(checkpoint.lastSyncedAt >= old.lastSyncedAt, "iteration=$iteration syncedAt")
                assertTrue(checkpoint.lastPulledAt >= old.lastPulledAt, "iteration=$iteration pulledAt")
            }
        }
    }
}
