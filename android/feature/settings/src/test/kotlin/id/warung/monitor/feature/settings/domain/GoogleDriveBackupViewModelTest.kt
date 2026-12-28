package id.warung.monitor.feature.settings.domain

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GoogleDriveBackupViewModelTest {

    @get:Rule
    val mainDispatcher = MainDispatcherRule()

    private val connected = GoogleDriveBackupState(
        loading = false,
        configured = true,
        connected = true,
        email = "pemilik@contoh.id",
    )

    @Test
    fun opening_the_screen_refreshes_the_controller() = runTest {
        val fake = FakeGoogleDriveBackupController(connected)
        val viewModel = GoogleDriveBackupViewModel(fake)
        advanceUntilIdle()

        assertEquals(1, fake.refreshCount)
        assertEquals("pemilik@contoh.id", viewModel.state.value.email)
    }

    @Test
    fun a_refresh_failure_keeps_the_last_state_without_crashing() = runTest {
        val fake = FakeGoogleDriveBackupController(connected).apply { refreshThrows = true }
        val viewModel = GoogleDriveBackupViewModel(fake)
        advanceUntilIdle()
        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(2, fake.refreshCount)
        assertEquals("pemilik@contoh.id", viewModel.state.value.email)
    }

    @Test
    fun a_busy_state_blocks_a_second_manual_sync() = runTest {
        val fake = FakeGoogleDriveBackupController(connected.copy(syncing = true))
        val viewModel = GoogleDriveBackupViewModel(fake)
        advanceUntilIdle()

        viewModel.syncNow()
        advanceUntilIdle()

        assertEquals(0, fake.syncCalls)
    }

    @Test
    fun sync_now_and_backup_now_reach_the_controller() = runTest {
        val fake = FakeGoogleDriveBackupController(connected)
        val viewModel = GoogleDriveBackupViewModel(fake)
        advanceUntilIdle()

        viewModel.syncNow()
        viewModel.backupNow()
        advanceUntilIdle()

        assertEquals(1, fake.syncCalls)
        assertEquals(1, fake.backupCalls)
        assertEquals(1, fake.rescheduleCalls)
    }

    @Test
    fun a_failed_backup_does_not_schedule_the_next_backup() = runTest {
        val fake = FakeGoogleDriveBackupController(connected).apply {
            backupOutcome = GoogleDriveSyncOutcome.Retryable
        }
        val viewModel = GoogleDriveBackupViewModel(fake)
        advanceUntilIdle()

        viewModel.backupNow()
        advanceUntilIdle()

        assertEquals(0, fake.rescheduleCalls)
    }

    @Test
    fun a_backup_that_throws_does_not_schedule_the_next_backup() = runTest {
        val fake = FakeGoogleDriveBackupController(connected).apply { backupThrows = true }
        val viewModel = GoogleDriveBackupViewModel(fake)
        advanceUntilIdle()

        viewModel.backupNow()
        advanceUntilIdle()

        assertEquals(1, fake.backupCalls)
        assertEquals(0, fake.rescheduleCalls)
    }

    @Test
    fun settings_changes_are_forwarded() = runTest {
        val fake = FakeGoogleDriveBackupController(connected)
        val viewModel = GoogleDriveBackupViewModel(fake)
        advanceUntilIdle()

        viewModel.setBackupFrequency(BackupFrequency.Weekly)
        viewModel.setBackupEnabled(false)
        viewModel.setWifiOnly(false)
        viewModel.setDeviceLabel("  HP Kasir  ")
        advanceUntilIdle()

        assertEquals(listOf(BackupFrequency.Weekly), fake.frequencies)
        assertEquals(listOf(false), fake.enabledChanges)
        assertEquals(listOf(false), fake.wifiChanges)
        assertEquals(listOf("HP Kasir"), fake.labels)
    }

    @Test
    fun authorization_and_disconnect_are_forwarded() = runTest {
        val fake = FakeGoogleDriveBackupController(connected)
        val viewModel = GoogleDriveBackupViewModel(fake)
        advanceUntilIdle()

        assertNull(viewModel.authorizationIntent())
        viewModel.completeAuthorization(0, null)
        viewModel.disconnectAccount()
        viewModel.dismissMessage()
        advanceUntilIdle()

        assertEquals(1, fake.authorizationIntentCalls)
        assertEquals(listOf<Pair<Int, android.content.Intent?>>(0 to null), fake.completed)
        assertEquals(1, fake.disconnectCalls)
        assertEquals(1, fake.dismissCalls)
    }
}
