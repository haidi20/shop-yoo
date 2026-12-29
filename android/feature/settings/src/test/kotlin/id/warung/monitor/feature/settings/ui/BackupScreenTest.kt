package id.warung.monitor.feature.settings.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import id.warung.monitor.feature.settings.domain.BackupFrequency
import id.warung.monitor.feature.settings.domain.GoogleDriveBackupState
import id.warung.monitor.feature.settings.domain.GoogleDriveConflict
import id.warung.monitor.feature.settings.domain.GoogleDriveDevice
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class BackupScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val connected = GoogleDriveBackupState(
        loading = false,
        configured = true,
        connected = true,
        email = "pemilik@contoh.id",
        lastSyncAt = 1_767_000_000_000L,
        lastBackupAt = 0L,
    )

    private fun render(
        state: GoogleDriveBackupState,
        onBack: () -> Unit = {},
        onConnect: () -> Unit = {},
        onDisconnect: () -> Unit = {},
        onSyncNow: () -> Unit = {},
        onBackupNow: () -> Unit = {},
        onSetFrequency: (BackupFrequency) -> Unit = {},
        onSetEnabled: (Boolean) -> Unit = {},
        onSetWifiOnly: (Boolean) -> Unit = {},
        onSetDeviceLabel: (String) -> Unit = {},
        onCopyError: (String) -> Unit = {},
        onDismissMessage: () -> Unit = {},
        mutateState: Boolean = false,
    ) {
        var current by mutableStateOf(state)
        composeRule.setContent {
            BackupScreen(
                state = current,
                onBack = onBack,
                onConnect = onConnect,
                onDisconnect = onDisconnect,
                onSyncNow = onSyncNow,
                onBackupNow = onBackupNow,
                onSetFrequency = { frequency ->
                    onSetFrequency(frequency)
                    if (mutateState) current = current.copy(backupFrequency = frequency)
                },
                onSetEnabled = { enabled ->
                    onSetEnabled(enabled)
                    if (mutateState) current = current.copy(backupEnabled = enabled)
                },
                onSetWifiOnly = { wifiOnly ->
                    onSetWifiOnly(wifiOnly)
                    if (mutateState) current = current.copy(wifiOnly = wifiOnly)
                },
                onSetDeviceLabel = { label ->
                    onSetDeviceLabel(label)
                    if (mutateState) current = current.copy(deviceLabel = label)
                },
                onCopyError = onCopyError,
                onDismissMessage = {
                    onDismissMessage()
                    if (mutateState) {
                        current = current.copy(message = null, lastError = null)
                    }
                },
            )
        }
    }

    @Test
    fun loading_shows_a_progress_indicator() {
        render(GoogleDriveBackupState())

        composeRule.onNodeWithTag("backup-loading").assertIsDisplayed()
    }

    @Test
    fun an_unconfigured_build_explains_why_login_is_missing() {
        render(GoogleDriveBackupState(loading = false, configured = false))

        composeRule.onNodeWithTag("backup-not-configured").assertIsDisplayed()
        composeRule.onNodeWithTag("backup-connect").assertDoesNotExist()
        composeRule.onNodeWithTag("backup-account-status").assertTextEquals("Belum dikonfigurasi")
    }

    @Test
    fun a_disconnected_account_offers_login_and_disables_sync_buttons() {
        var connects = 0
        render(
            GoogleDriveBackupState(loading = false, configured = true, connected = false),
            onConnect = { connects += 1 },
        )

        composeRule.onNodeWithTag("backup-connect").assertIsDisplayed().performClick()
        composeRule.onNodeWithTag("backup-sync-now").assertIsNotEnabled()
        composeRule.onNodeWithTag("backup-backup-now").assertIsNotEnabled()
        composeRule.onNodeWithTag("backup-disconnect").assertDoesNotExist()
        assertEquals(1, connects)
    }

    @Test
    fun a_connected_account_shows_the_email_and_disconnects_only_after_confirmation() {
        var disconnects = 0
        render(connected, onDisconnect = { disconnects += 1 })

        composeRule.onNodeWithTag("backup-account-status").assertTextEquals("pemilik@contoh.id")
        composeRule.onNodeWithTag("backup-sync-now").assertIsEnabled()
        composeRule.onNodeWithTag("backup-backup-now").assertIsEnabled()
        composeRule.onNodeWithTag("backup-disconnect").performClick()

        composeRule.onNodeWithTag("backup-disconnect-confirm").assertIsDisplayed()
        assertEquals(0, disconnects)

        composeRule.onNodeWithTag("backup-disconnect-confirm").performClick()
        assertEquals(1, disconnects)
    }

    @Test
    fun an_expired_session_asks_to_reconnect() {
        var connects = 0
        render(
            connected.copy(needsReauth = true),
            onConnect = { connects += 1 },
        )

        composeRule.onNodeWithTag("backup-account-status").assertTextEquals("Perlu hubungkan ulang")
        composeRule.onNodeWithTag("backup-connect").performClick()
        assertEquals(1, connects)
    }

    @Test
    fun manual_sync_and_backup_reach_their_callbacks() {
        var syncs = 0
        var backups = 0
        render(connected, onSyncNow = { syncs += 1 }, onBackupNow = { backups += 1 })

        composeRule.onNodeWithTag("backup-sync-now").performClick()
        composeRule.onNodeWithTag("backup-backup-now").performClick()

        assertEquals(1, syncs)
        assertEquals(1, backups)
    }

    @Test
    fun backup_schedule_controls_forward_changes() {
        val frequencies = mutableListOf<BackupFrequency>()
        val enabledChanges = mutableListOf<Boolean>()
        val wifiChanges = mutableListOf<Boolean>()
        render(
            connected.copy(backupFrequency = BackupFrequency.Monthly, backupEnabled = true, wifiOnly = true),
            onSetFrequency = frequencies::add,
            onSetEnabled = enabledChanges::add,
            onSetWifiOnly = wifiChanges::add,
            mutateState = true,
        )

        composeRule.onNodeWithTag("backup-frequency-weekly").performScrollTo().performClick()
        composeRule.onNodeWithTag("backup-enabled").performScrollTo().performClick()
        composeRule.onNodeWithTag("backup-wifi-only").performScrollTo().performClick()

        assertEquals(listOf(BackupFrequency.Weekly), frequencies)
        assertEquals(listOf(false), enabledChanges)
        assertEquals(listOf(false), wifiChanges)
    }

    @Test
    fun the_device_label_is_trimmed_before_it_is_saved() {
        val labels = mutableListOf<String>()
        render(
            connected.copy(deviceLabel = "HP Lama"),
            onSetDeviceLabel = labels::add,
            mutateState = true,
        )

        composeRule.onNodeWithTag("backup-device-label").performScrollTo()
        composeRule.onNodeWithTag("backup-device-label").performTextClearance()
        composeRule.onNodeWithTag("backup-device-label").performTextInput("  HP Kasir  ")
        composeRule.onNodeWithTag("backup-device-label-save").performClick()

        assertEquals(listOf("HP Kasir"), labels)
    }

    @Test
    fun devices_and_conflicts_are_listed_read_only() {
        render(
            connected.copy(
                currentDeviceId = "android-this",
                devices = listOf(
                    GoogleDriveDevice(
                        id = "android-this",
                        label = "HP Kasir",
                        isCurrent = true,
                        lastSyncedAt = 1_767_000_000_000L,
                    ),
                    GoogleDriveDevice(
                        id = "android-other",
                        label = "android-other",
                        isCurrent = false,
                        lastSyncedAt = 0L,
                    ),
                ),
                conflicts = listOf(
                    GoogleDriveConflict(
                        tableName = "orders",
                        rowKey = "order-1",
                        localUpdatedAt = 1_767_000_000_000L,
                        remoteUpdatedAt = 1_767_000_100_000L,
                        remoteDeviceId = "android-other",
                        winner = "remote",
                        detectedAt = 1_767_000_200_000L,
                    ),
                ),
            ),
        )

        composeRule.onNodeWithTag("backup-device-android-this").performScrollTo().assertExists()
        composeRule.onNodeWithTag("backup-device-android-other").performScrollTo().assertExists()
        composeRule.onNodeWithTag("backup-conflict-count").performScrollTo()
            .assertTextEquals("Konflik 60 hari terakhir • 1")
        composeRule.onNodeWithText("Pesanan • order-1").assertExists()
        composeRule.onNodeWithText("Menang: Data remote", substring = true).assertExists()
    }

    @Test
    fun no_conflicts_shows_an_empty_state() {
        render(connected.copy(conflicts = emptyList()))

        composeRule.onNodeWithTag("backup-conflicts-empty").performScrollTo().assertExists()
        composeRule.onNodeWithTag("backup-privacy-warning").performScrollTo().assertExists()
    }

    @Test
    fun an_error_is_visible_and_can_be_copied_or_dismissed() {
        val error = "Tidak dapat menghubungi Google"
        var copied = ""
        var dismissed = 0
        render(
            connected.copy(lastError = error),
            onCopyError = { copied = it },
            onDismissMessage = { dismissed += 1 },
            mutateState = true,
        )

        composeRule.onNodeWithTag("backup-error").assertTextEquals(error)
        composeRule.onNodeWithContentDescription("Salin pesan error").performClick()
        assertEquals(error, copied)
        composeRule.onNodeWithContentDescription("Error disalin").assertIsDisplayed()
        composeRule.onNodeWithTag("backup-error-dismiss").performClick()
        assertEquals(1, dismissed)
    }

    @Test
    fun the_back_button_reaches_the_callback() {
        var backs = 0
        render(connected, onBack = { backs += 1 })

        composeRule.onNodeWithTag("backup-back").performClick()

        assertEquals(1, backs)
    }
}
