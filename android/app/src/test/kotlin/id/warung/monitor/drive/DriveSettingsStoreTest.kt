package id.warung.monitor.drive

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import id.warung.monitor.feature.settings.domain.BackupFrequency
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class DriveSettingsStoreTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun dataStore(name: String): DataStore<Preferences> =
        PreferenceDataStoreFactory.create(
            produceFile = { File(tempFolder.root, "$name.preferences_pb") },
        )

    @Test
    fun defaultsMatchThePlan() = runTest {
        val settings = DataStoreDriveSettingsStore(dataStore("defaults")).read()

        assertNull(settings.email)
        assertFalse(settings.needsReauth)
        assertNull(settings.lastSyncAt)
        assertNull(settings.lastBackupAt)
        assertEquals(BackupFrequency.Monthly, settings.backupFrequency)
        assertTrue(settings.backupEnabled)
        assertTrue(settings.wifiOnly)
        assertEquals("", settings.deviceLabel)
    }

    @Test
    fun everyFieldRoundTrips() = runTest {
        val store = DataStoreDriveSettingsStore(dataStore("roundtrip"))

        store.setEmail("warung@example.com")
        store.setNeedsReauth(true)
        store.setLastSyncAt(1_700_000_000_000)
        store.setLastBackupAt(1_700_000_100_000)
        store.setBackupFrequency(BackupFrequency.Weekly)
        store.setBackupEnabled(false)
        store.setWifiOnly(false)
        store.setDeviceLabel("Kasir 1")

        val read = store.read()
        assertEquals("warung@example.com", read.email)
        assertTrue(read.needsReauth)
        assertEquals(1_700_000_000_000, read.lastSyncAt)
        assertEquals(1_700_000_100_000, read.lastBackupAt)
        assertEquals(BackupFrequency.Weekly, read.backupFrequency)
        assertFalse(read.backupEnabled)
        assertFalse(read.wifiOnly)
        assertEquals("Kasir 1", read.deviceLabel)
    }

    @Test
    fun clearingTheAccountKeepsScheduleAndDeviceLabel() = runTest {
        val store = DataStoreDriveSettingsStore(dataStore("clear"))
        store.setEmail("warung@example.com")
        store.setNeedsReauth(true)
        store.setLastSyncAt(1_700_000_000_000)
        store.setLastBackupAt(1_700_000_100_000)
        store.setBackupFrequency(BackupFrequency.Daily)
        store.setBackupEnabled(true)
        store.setWifiOnly(false)
        store.setDeviceLabel("Kasir 2")

        store.clearAccount()

        val read = store.read()
        assertNull(read.email)
        assertFalse(read.needsReauth)
        assertNull(read.lastSyncAt)
        assertNull(read.lastBackupAt)
        assertEquals(BackupFrequency.Daily, read.backupFrequency)
        assertTrue(read.backupEnabled)
        assertFalse(read.wifiOnly)
        assertEquals("Kasir 2", read.deviceLabel)
    }

    @Test
    fun anUnknownStoredFrequencyFallsBackToMonthly() = runTest {
        assertEquals(BackupFrequency.Monthly, BackupFrequency.fromStored(null))
        assertEquals(BackupFrequency.Monthly, BackupFrequency.fromStored("yearly"))
        assertEquals(BackupFrequency.Daily, BackupFrequency.fromStored("daily"))
    }
}
