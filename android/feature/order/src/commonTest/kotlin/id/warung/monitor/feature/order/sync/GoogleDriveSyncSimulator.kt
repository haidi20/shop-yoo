package id.warung.monitor.feature.order.sync

import kotlin.random.Random
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private val SIM_TABLES = listOf("orders", "order_items", "purchases", "purchase_items", "catalog")
private val SIM_KEYS = listOf("k0", "k1", "k2", "k3", "k4", "k5", "k6", "k7")

private data class ExpectedSync(
    val fullResync: Boolean,
    val uploadedSnapshot: Boolean,
    val uploadedChanges: Int,
    val downloadedChanges: Int,
)

/**
 * Deterministic simulation of 2-4 devices sharing one fake Google Drive.
 *
 * Every run mixes writes, deletes, same-timestamp ties, syncs, backups,
 * clock jumps beyond the 60-day retention, reinstalls, Drive faults and
 * corrupt change files. The independent [ReferenceModel] is the oracle for
 * the final state.
 */
internal class SyncSimulation(
    val seed: Int,
    private val stepsRange: IntRange = 28..45,
) {
    private val random = Random(seed)
    private val drive = FakeDriveClient()
    private val reference = ReferenceModel()
    private val devices = mutableListOf<Device>()
    private val log = mutableListOf<String>()
    private var now = 1_000_000L
    private var deviceCounter = 0
    private var valueCounter = 0
    private var lastWriteComposite: String? = null
    private var lastWriteDeviceId: String? = null
    private var lastWriteAt: Long = Long.MIN_VALUE

    fun eventLog(): List<String> = log.toList()

    suspend fun run() {
        val initialCount = random.nextInt(2, 5)
        repeat(initialCount) { newDevice() }
        repeat(random.nextInt(3, 10)) { writeOnRandomDevice(step = 0) }
        if (random.nextBoolean()) syncRandomDevice(step = 0)
        if (random.nextInt(3) == 0) backupRandomDevice(step = 0)

        val steps = random.nextInt(stepsRange.first, stepsRange.last + 1)
        repeat(steps) { index -> randomEvent(index + 1) }
        converge()
    }

    private fun newDevice(): Device {
        val device = Device("android-${deviceCounter++}", drive, clock = now)
        devices += device
        return device
    }

    private fun randomDevice(): Device = devices[random.nextInt(devices.size)]

    private fun record(step: Int, text: String) {
        log += "[$step] t=$now $text"
    }

    private suspend fun randomEvent(step: Int) {
        when (val roll = random.nextInt(100)) {
            in 0..29 -> writeOnRandomDevice(step)
            in 30..39 -> deleteEvent(step)
            in 40..65 -> syncRandomDevice(step)
            in 66..73 -> backupRandomDevice(step)
            in 74..78 -> clockJumpEvent(step)
            in 79..81 -> reinstallEvent(step)
            in 82..85 -> failureEvent(step)
            in 86..87 -> corruptFileEvent(step)
            else -> tieWriteEvent(step, roll)
        }
    }

    private fun writeOnRandomDevice(step: Int) {
        val device = randomDevice()
        val table = SIM_TABLES[random.nextInt(SIM_TABLES.size)]
        val key = SIM_KEYS[random.nextInt(SIM_KEYS.size)]
        now += random.nextLong(1, 5_000)
        device.clock = now
        val value = "v${valueCounter++}-${device.id}"
        device.db.write(table, key, value, updatedAt = now, deviceId = device.id)
        reference.write(table, key, value, updatedAt = now, deviceId = device.id)
        rememberWrite("$table/$key", device.id)
        record(step, "write ${device.id} $table/$key=$value")
    }

    private fun deleteEvent(step: Int) {
        val device = randomDevice()
        val table = SIM_TABLES[random.nextInt(SIM_TABLES.size)]
        val existing = reference.keysFor(table)
        if (existing.isEmpty()) {
            writeOnRandomDevice(step)
            return
        }
        val key = existing[random.nextInt(existing.size)]
        now += random.nextLong(1, 5_000)
        device.clock = now
        device.db.delete(table, key, deletedAt = now, deviceId = device.id)
        reference.delete(table, key, deletedAt = now, deviceId = device.id)
        rememberWrite("$table/$key", device.id)
        record(step, "delete ${device.id} $table/$key")
    }

    private fun tieWriteEvent(step: Int, roll: Int) {
        val composite = lastWriteComposite
        val previousDevice = lastWriteDeviceId
        if (composite == null || previousDevice == null || lastWriteAt != now) {
            writeOnRandomDevice(step)
            return
        }
        val (table, key) = composite.split("/", limit = 2)
        // A device never emits two different values for the same version
        // tuple. Keep same-millisecond ties strictly cross-device.
        val candidates = devices.filter { device ->
            device.id != previousDevice && device.db.read(table, key)?.updatedAt != now
        }
        if (candidates.isEmpty()) {
            writeOnRandomDevice(step)
            return
        }
        val device = candidates[random.nextInt(candidates.size)]
        device.clock = now
        val value = "v${valueCounter++}-${device.id}"
        device.db.write(table, key, value, updatedAt = now, deviceId = device.id)
        reference.write(table, key, value, updatedAt = now, deviceId = device.id)
        rememberWrite(composite, device.id)
        record(step, "tie-write ${device.id} $composite=$value roll=$roll")
    }

    private fun rememberWrite(composite: String, deviceId: String) {
        lastWriteComposite = composite
        lastWriteDeviceId = deviceId
        lastWriteAt = now
    }

    private suspend fun syncRandomDevice(step: Int) {
        val device = randomDevice()
        val delta = if (random.nextInt(10) == 0) 0L else random.nextLong(1, 4 * 60 * 60 * 1000L)
        now += delta
        device.clock = now
        syncDevice(device, step)
    }

    private suspend fun syncDevice(device: Device, step: Int) {
        val expected = expectedSync(device)
        val report = device.engine.sync()
        record(
            step,
            "sync ${device.id} up=${report.uploadedChanges} down=${report.downloadedChanges} " +
                "applied=${report.appliedRows} full=${report.fullResync} snap=${report.uploadedSnapshot}",
        )
        assertReportInvariants(device, report, expected)
    }

    private suspend fun backupRandomDevice(step: Int) {
        val device = randomDevice()
        now += random.nextLong(1, 60_000)
        device.clock = now
        backupDevice(device, step)
    }

    private suspend fun backupDevice(device: Device, step: Int) {
        val before = drive.backupFiles().size
        val report = device.engine.backup()
        val after = drive.backupFiles()
        record(step, "backup ${device.id} ${report.fileName} pruned=${report.prunedBackups}")
        assertTrue(after.size <= device.maxBackups, "seed=$seed backups=${after.size} > ${device.maxBackups}")
        assertTrue(after.any { it.name == report.fileName }, "seed=$seed snapshot ${report.fileName} missing")
        assertEquals(
            maxOf(0, before + 1 - device.maxBackups),
            report.prunedBackups,
            "seed=$seed prunedBackups",
        )
        val cutoff = now - device.retentionMillis
        assertTrue(
            device.sync.conflicts.none { it.detectedAt < cutoff },
            "seed=$seed stale conflicts after backup",
        )
    }

    private fun clockJumpEvent(step: Int) {
        val days = random.nextLong(55, 71)
        now += days * DAY_MILLIS + random.nextLong(0, DAY_MILLIS)
        record(step, "clock jump +$days days")
    }

    private suspend fun reinstallEvent(step: Int) {
        val index = random.nextInt(devices.size)
        val old = devices[index]
        now += random.nextLong(1, 10_000)
        old.clock = now
        drive.clearFailures()
        val backup = old.engine.backup()
        record(step, "reinstall ${old.id} backup=${backup.fileName}")
        devices[index] = Device("android-${deviceCounter++}", drive, clock = now)
    }

    private suspend fun failureEvent(step: Int) {
        val device = randomDevice()
        val operation = DriveOperation.entries[random.nextInt(DriveOperation.entries.size)]
        now += random.nextLong(1, 10_000)
        device.clock = now
        val expected = expectedSync(device)
        drive.failNext(operation, 1)
        record(step, "inject $operation failure on ${device.id}")
        val report = try {
            device.engine.sync()
        } catch (error: FakeDriveException) {
            log += "  -> failed with ${error.operation}"
            drive.clearFailures()
            now += random.nextLong(1, 10_000)
            device.clock = now
            syncDevice(device, step)
            return
        }
        drive.clearFailures()
        assertReportInvariants(device, report, expected)
    }

    private suspend fun corruptFileEvent(step: Int) {
        val root = drive.folderByName(GoogleDriveSyncEngine.ROOT_ID, GoogleDriveSyncEngine.ROOT_FOLDER)
        val syncFolder = root?.let { drive.folderByName(it.id, GoogleDriveSyncEngine.SYNC_FOLDER) }
        if (syncFolder == null) {
            writeOnRandomDevice(step)
            return
        }
        val target = randomDevice()
        val targetFolder = drive.ensureFolder(syncFolder.id, target.id)
        val file = drive.putFile(
            parentId = targetFolder.id,
            name = "999999.jsonl",
            bytes = FakeTransferGateway.CORRUPT_MARKER + "garbage".encodeToByteArray(),
            createdAt = now,
        )
        val reader = devices.firstOrNull { it.id != target.id } ?: target
        record(step, "corrupt file ${file.id} in ${target.id}, reader ${reader.id}")
        now += 1
        reader.clock = now
        val rejected = try {
            reader.engine.sync()
            false
        } catch (error: GoogleDriveSyncException) {
            log += "  -> rejected: ${error.message}"
            true
        }
        drive.removeFile(file.id)
        if (rejected) {
            now += 1
            reader.clock = now
            syncDevice(reader, step)
        }
    }

    private suspend fun expectedSync(device: Device): ExpectedSync {
        val own = device.sync.checkpoint(device.id)
        val lastSyncReference = maxOf(own?.lastSyncedAt ?: 0L, own?.lastPulledAt ?: 0L)
        val stale = lastSyncReference > 0L && now - lastSyncReference > device.retentionMillis
        val hasBackup = drive.backupFiles().isNotEmpty()
        val hasExpiredChanges = drive.allFiles().any { file ->
            GoogleDriveSyncEngine.parseSeq(file.name) != null &&
                file.createdAt > 0 &&
                file.createdAt < now - device.retentionMillis
        }
        val uploads = if (device.db.exportLines(device.id, own?.lastUploadedAt ?: 0L).isNotEmpty()) 1 else 0
        return ExpectedSync(
            fullResync = stale || (lastSyncReference == 0L && hasBackup),
            uploadedSnapshot = (stale && !hasBackup) || (hasBackup && hasExpiredChanges),
            uploadedChanges = uploads,
            downloadedChanges = expectedDownloads(device),
        )
    }

    private suspend fun expectedDownloads(device: Device): Int {
        val root = drive.folderByName(GoogleDriveSyncEngine.ROOT_ID, GoogleDriveSyncEngine.ROOT_FOLDER)
            ?: return 0
        val syncFolder = drive.folderByName(root.id, GoogleDriveSyncEngine.SYNC_FOLDER)
            ?: return 0
        var total = 0
        for (folder in drive.foldersIn(syncFolder.id)) {
            if (folder.name == device.id) continue
            val files = drive.filesIn(folder.id)
                .mapNotNull { file ->
                    GoogleDriveSyncEngine.parseSeq(file.name)?.let { seq -> seq to file }
                }
                .sortedBy { it.first }
            var lastSeq = device.sync.checkpoint(folder.name)?.lastSeq ?: 0L
            for ((seq, _) in files) {
                if (seq <= lastSeq) continue
                total += 1
                lastSeq = seq
            }
        }
        return total
    }

    private fun assertReportInvariants(
        device: Device,
        report: GoogleDriveSyncReport,
        expected: ExpectedSync,
    ) {
        assertEquals(expected.uploadedChanges, report.uploadedChanges, "seed=$seed uploadedChanges ${device.id}")
        assertEquals(expected.downloadedChanges, report.downloadedChanges, "seed=$seed downloadedChanges ${device.id}")
        assertEquals(expected.fullResync, report.fullResync, "seed=$seed fullResync ${device.id}")
        assertEquals(expected.uploadedSnapshot, report.uploadedSnapshot, "seed=$seed uploadedSnapshot ${device.id}")
        assertTrue(report.appliedRows >= 0, "seed=$seed appliedRows negative")
        if (!expected.fullResync && expected.downloadedChanges == 0) {
            assertEquals(0, report.appliedRows, "seed=$seed appliedRows without input ${device.id}")
        }
        val cutoff = now - device.retentionMillis
        assertTrue(
            device.sync.conflicts.none { it.detectedAt < cutoff },
            "seed=$seed stale conflicts after sync ${device.id}",
        )
    }

    private suspend fun converge() {
        repeat(4) {
            for (device in devices) {
                now += 1
                device.clock = now
                device.engine.sync()
            }
        }
        assertConvergence(devices, reference, seed, log)
        for (device in devices) {
            now += 1
            device.clock = now
            val report = device.engine.sync()
            assertEquals(0, report.uploadedChanges, "seed=$seed idempotent upload ${device.id}")
            assertEquals(0, report.downloadedChanges, "seed=$seed idempotent download ${device.id}")
            assertEquals(0, report.appliedRows, "seed=$seed idempotent applied ${device.id}")
            assertFalse(report.fullResync, "seed=$seed idempotent fullResync ${device.id}")
            assertFalse(report.uploadedSnapshot, "seed=$seed idempotent uploadedSnapshot ${device.id}")
        }
        val backups = drive.backupFiles()
        for (device in devices) {
            assertTrue(
                backups.size <= device.maxBackups,
                "seed=$seed backups=${backups.size} > ${device.maxBackups}",
            )
        }
        if (backups.isNotEmpty()) {
            val cutoff = now - devices.first().retentionMillis
            val staleRemote = drive.allFiles().filter { file ->
                GoogleDriveSyncEngine.parseSeq(file.name) != null &&
                    file.createdAt > 0 &&
                    file.createdAt < cutoff
            }
            assertTrue(
                staleRemote.isEmpty(),
                "seed=$seed remote changes older than retention remain with snapshot: ${staleRemote.map { it.name }}",
            )
        }
    }
}

internal fun assertConvergence(
    devices: List<Device>,
    reference: ReferenceModel,
    seed: Int,
    events: List<String>,
) {
    val expected = reference.rows()
    for (device in devices) {
        val actual = device.db.snapshot()
        for ((composite, row) in expected) {
            val found = actual[composite]
                ?: error("seed=$seed device=${device.id} missing $composite\n${events.joinToString("\n")}")
            assertEquals(row.value, found.value, "seed=$seed device=${device.id} value $composite")
            assertEquals(row.deleted, found.deleted, "seed=$seed device=${device.id} deleted $composite")
            assertEquals(row.updatedAt, found.updatedAt, "seed=$seed device=${device.id} updatedAt $composite")
            assertEquals(row.deviceId, found.deviceId, "seed=$seed device=${device.id} deviceId $composite")
        }
        val extras = actual.keys - expected.keys
        assertTrue(extras.isEmpty(), "seed=$seed device=${device.id} unexpected rows $extras")
    }
}

internal suspend fun runSyncSimulation(seed: Int) {
    val simulation = SyncSimulation(seed)
    try {
        simulation.run()
    } catch (error: Throwable) {
        throw AssertionError(
            "Google Drive sync simulation failed (seed=$seed)\n" +
                simulation.eventLog().joinToString("\n") +
                "\nCause: ${error.message}",
            error,
        )
    }
}

/**
 * Exact user journey: old device(s) hold data, back up, local data is cleared,
 * fresh devices log in and sync. Every row must reappear.
 */
internal suspend fun runFreshRestoreSimulation(seed: Int) {
    val random = Random(seed)
    val log = mutableListOf<String>()
    try {
        val drive = FakeDriveClient()
        var now = 10_000L + random.nextLong(0, 10_000)
        val oldDevices = mutableListOf<Device>()
        val reference = ReferenceModel()
        repeat(random.nextInt(1, 4)) { index ->
            val device = Device("old-$index", drive, clock = now)
            oldDevices += device
            repeat(random.nextInt(1, 8)) { writeIndex ->
                now += random.nextLong(1, 1_000)
                device.clock = now
                val table = SIM_TABLES[random.nextInt(SIM_TABLES.size)]
                val key = SIM_KEYS[random.nextInt(SIM_KEYS.size)]
                val value = "v$writeIndex-${device.id}"
                device.db.write(table, key, value, updatedAt = now, deviceId = device.id)
                reference.write(table, key, value, updatedAt = now, deviceId = device.id)
                log += "write ${device.id} $table/$key=$value"
            }
        }
        // Push all old devices so the backup device holds the full state.
        repeat(2) {
            for (device in oldDevices) {
                now += 1
                device.clock = now
                device.engine.sync()
            }
        }
        val backupDevice = oldDevices[random.nextInt(oldDevices.size)]
        now += random.nextLong(1, 1_000)
        backupDevice.clock = now
        val backup = backupDevice.engine.backup()
        log += "backup ${backupDevice.id} -> ${backup.fileName}"

        val freshDevices = oldDevices.mapIndexed { index, old ->
            val fresh = Device("fresh-$index-${random.nextInt(1_000)}", drive, clock = now)
            log += "clear local ${old.id} -> ${fresh.id}"
            fresh
        }
        for (fresh in freshDevices) {
            now += random.nextLong(1, 1_000)
            fresh.clock = now
            val report = fresh.engine.sync()
            log += "fresh sync ${fresh.id} applied=${report.appliedRows} full=${report.fullResync}"
            assertTrue(report.fullResync, "seed=$seed fresh device ${fresh.id} must restore snapshot")
            assertFalse(report.uploadedSnapshot, "seed=$seed fresh device ${fresh.id} must not upload snapshot")
            assertEquals(
                reference.rows().size,
                fresh.db.snapshot().size,
                "seed=$seed fresh device ${fresh.id} row count after restore",
            )
            assertConvergence(listOf(fresh), reference, seed, log)
        }
    } catch (error: Throwable) {
        throw AssertionError(
            "fresh restore simulation failed (seed=$seed)\n${log.joinToString("\n")}\nCause: ${error.message}",
            error,
        )
    }
}

/**
 * Shows that a one-shot Drive failure never loses data and the next sync
 * (without an explicit repair) converges all devices.
 */
internal suspend fun runFaultSimulation(seed: Int) {
    val random = Random(seed)
    val log = mutableListOf<String>()
    try {
        val drive = FakeDriveClient()
        val reference = ReferenceModel()
        var now = 2_000_000L + random.nextLong(0, 100_000)
        val devices = List(3) { Device("fault-$it", drive, clock = now) }
        repeat(8) { index ->
            val device = devices[random.nextInt(devices.size)]
            now += random.nextLong(1, 5_000)
            device.clock = now
            val table = SIM_TABLES[random.nextInt(SIM_TABLES.size)]
            val key = SIM_KEYS[random.nextInt(SIM_KEYS.size)]
            val value = "v$index-${device.id}"
            device.db.write(table, key, value, updatedAt = now, deviceId = device.id)
            reference.write(table, key, value, updatedAt = now, deviceId = device.id)
        }
        for (device in devices) {
            now += 1
            device.clock = now
            device.engine.sync()
        }
        now += 100
        devices.first().engine.backup()
        now += 100

        val operation = DriveOperation.entries[random.nextInt(DriveOperation.entries.size)]
        val target = devices[random.nextInt(devices.size)]
        now += random.nextLong(1, 5_000)
        target.clock = now
        drive.failNext(operation, 1)
        log += "inject $operation failure on ${target.id}"
        try {
            target.engine.sync()
        } catch (error: FakeDriveException) {
            log += "caught ${error.operation}"
        } finally {
            drive.clearFailures()
        }
        now += 100
        target.clock = now
        target.engine.sync()

        repeat(3) {
            for (device in devices) {
                now += 1
                device.clock = now
                device.engine.sync()
            }
        }
        assertConvergence(devices, reference, seed, log)
    } catch (error: Throwable) {
        throw AssertionError(
            "fault simulation failed (seed=$seed)\n${log.joinToString("\n")}\nCause: ${error.message}",
            error,
        )
    }
}
