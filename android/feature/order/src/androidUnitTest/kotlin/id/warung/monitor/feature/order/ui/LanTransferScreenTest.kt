package id.warung.monitor.feature.order.ui

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import id.warung.monitor.feature.order.domain.LanDiscovery
import id.warung.monitor.feature.order.domain.LanSendState
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferCounts
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.LanReceiveState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], qualifiers = "w411dp-h891dp-xxhdpi")
class LanTransferScreenTest {

    @get:Rule
    val composeRule = createComposeRule()

    private val peer = LanDiscovery.Peer(
        name = "Warung A - SM-A176B 7f3c",
        host = "192.168.1.24",
        port = 51234,
    )

    private fun setScreen(
        tab: LanTab = LanTab.Kirim,
        send: LanSendState = LanSendState.Idle(),
        receive: LanReceiveState = LanReceiveState.Closed,
        importing: Boolean = false,
        policyBusy: Boolean = false,
        receivePolicy: TransferConflictPolicy = TransferConflictPolicy.UpdateIfNewer,
        onSearch: () -> Unit = {},
        onSelectPeer: (LanDiscovery.Peer) -> Unit = {},
        onManualAddress: (String) -> Unit = {},
        onCodeChange: (String) -> Unit = {},
        onConnect: () -> Unit = {},
        onImport: () -> Unit = {},
        onTabChange: (LanTab) -> Unit = {},
        onOnlyCurrentPeriodChange: (Boolean) -> Unit = {},
    ) {
        composeRule.setContent {
            LanTransferScreen(
                tab = tab,
                send = send,
                receive = receive,
                receiveAddress = "192.168.1.24:51234",
                receivePolicy = receivePolicy,
                importing = importing,
                policyBusy = policyBusy,
                onlyCurrentPeriod = false,
                darkTheme = true,
                onTabChange = onTabChange,
                onBack = {},
                onSearch = onSearch,
                onSelectPeer = onSelectPeer,
                onManualAddress = onManualAddress,
                onCodeChange = onCodeChange,
                onConnect = onConnect,
                onOnlyCurrentPeriodChange = onOnlyCurrentPeriodChange,
                onCancelSend = {},
                onReceiveNewCode = {},
                onPolicyChange = {},
                onImport = onImport,
            )
        }
    }

    @Test
    fun the_receive_tab_tag_switches_tabs() {
        var selected: LanTab? = null
        setScreen(onTabChange = { selected = it })

        composeRule.onNodeWithTag("lan-receive-tab").performClick()

        assertEquals(LanTab.Terima, selected)
    }

    @Test
    fun the_connect_button_is_disabled_until_six_digits_are_typed() {
        setScreen(send = LanSendState.Paired(peer = peer, typedCode = "12345"))

        composeRule.onNodeWithTag("lan-send-button").assertIsNotEnabled()
    }

    @Test
    fun a_complete_code_enables_connecting() {
        var connected = 0
        setScreen(
            send = LanSendState.Paired(peer = peer, typedCode = "123456"),
            onConnect = { connected += 1 },
        )

        composeRule.onNodeWithTag("lan-send-button").assertIsEnabled().performClick()

        assertEquals(1, connected)
    }

    @Test
    fun an_upload_shows_the_progress_bar_and_a_cancel_button() {
        setScreen(
            send = LanSendState.Uploading(
                peer = peer,
                fileName = "lan-export-1.jsonl",
                sent = 512,
                total = 1_024,
            ),
        )

        composeRule.onNodeWithTag("lan-progress").assertExists()
        composeRule.onNodeWithTag("lan-cancel").assertExists()
        composeRule.onNodeWithText("50%", substring = true).assertExists()
    }

    @Test
    fun the_receiver_code_is_shown_and_import_is_enabled_for_a_clean_preview() {
        var imported = 0
        setScreen(
            tab = LanTab.Terima,
            receive = LanReceiveState.Ready(
                preview = preview(insert = 3, update = 1, error = 0),
                policy = TransferConflictPolicy.UpdateIfNewer,
                source = "kirim",
            ),
            onImport = { imported += 1 },
        )

        composeRule.onNodeWithTag("lan-preview-counts").assertExists()
        composeRule.onNodeWithTag("lan-import-button").assertIsEnabled().performClick()

        assertEquals(1, imported)
    }

    @Test
    fun a_failed_write_keeps_the_import_button_available_with_the_message() {
        var imported = 0
        setScreen(
            tab = LanTab.Terima,
            receive = LanReceiveState.Ready(
                preview = preview(insert = 3, update = 1, error = 0),
                policy = TransferConflictPolicy.UpdateIfNewer,
                source = "kirim",
                importError = "Gagal menyimpan data",
            ),
            onImport = { imported += 1 },
        )

        composeRule.onNodeWithText("Gagal menyimpan data").assertExists()
        composeRule.onNodeWithTag("lan-import-button").assertIsEnabled().performClick()

        assertEquals(1, imported)
    }

    @Test
    fun the_import_button_waits_while_the_new_policy_is_being_previewed() {
        var imported = 0
        setScreen(
            tab = LanTab.Terima,
            receive = LanReceiveState.Ready(
                preview = preview(insert = 3, update = 1, error = 0),
                policy = TransferConflictPolicy.UpdateIfNewer,
                source = "kirim",
            ),
            receivePolicy = TransferConflictPolicy.ReplaceAll,
            onImport = { imported += 1 },
        )

        // The preview still belongs to newer-policy rules, so importing now
        // would write under a policy the cashier has not seen yet.
        composeRule.onNodeWithTag("lan-import-button").assertIsNotEnabled()
        composeRule.onNodeWithText("Menyiapkan pratinjau...").assertExists()

        assertEquals(0, imported)
    }

    @Test
    fun the_import_button_waits_while_a_repreview_coroutine_runs() {
        setScreen(
            tab = LanTab.Terima,
            receive = LanReceiveState.Ready(
                preview = preview(insert = 3, update = 1, error = 0),
                policy = TransferConflictPolicy.ReplaceAll,
                source = "kirim",
            ),
            receivePolicy = TransferConflictPolicy.ReplaceAll,
            policyBusy = true,
        )

        composeRule.onNodeWithTag("lan-import-button").assertIsNotEnabled()
    }

    @Test
    fun the_import_button_is_disabled_when_the_file_has_invalid_rows() {
        setScreen(
            tab = LanTab.Terima,
            receive = LanReceiveState.Ready(
                preview = preview(insert = 3, update = 0, error = 2),
                policy = TransferConflictPolicy.UpdateIfNewer,
                source = "kirim",
            ),
        )

        composeRule.onNodeWithTag("lan-import-button").assertIsNotEnabled()
    }

    @Test
    fun the_waiting_state_shows_the_code_and_the_manual_address() {
        setScreen(
            tab = LanTab.Terima,
            receive = LanReceiveState.Waiting(code = "482913", expiresAtMillis = 0),
        )

        composeRule.onNodeWithText("482913").assertExists()
        composeRule.onNodeWithText("192.168.1.24:51234").assertExists()
    }

    @Test
    fun a_refused_discovery_shows_a_notice_above_the_still_usable_code() {
        composeRule.setContent {
            LanTransferScreen(
                tab = LanTab.Terima,
                send = LanSendState.Idle(),
                receive = LanReceiveState.Waiting(
                    code = "654321",
                    expiresAtMillis = 1_797_681_600_000,
                ),
                receiveAddress = "192.168.1.24:51234",
                receiveNotice = "Penemuan otomatis tidak aktif. Ketik alamat manual.",
                receivePolicy = TransferConflictPolicy.UpdateIfNewer,
                importing = false,
                onlyCurrentPeriod = false,
                darkTheme = true,
                onTabChange = {},
                onBack = {},
                onSearch = {},
                onSelectPeer = {},
                onManualAddress = {},
                onCodeChange = {},
                onConnect = {},
                onOnlyCurrentPeriodChange = {},
                onCancelSend = {},
                onReceiveNewCode = {},
                onPolicyChange = {},
                onImport = {},
            )
        }

        composeRule.onNodeWithText("Penemuan otomatis tidak aktif. Ketik alamat manual.")
            .assertExists()
        composeRule.onNodeWithTag("lan-receive-code").assertExists()
    }

    @Test
    fun a_failed_receive_offers_a_new_code_button() {
        var newCode = 0
        composeRule.setContent {
            LanTransferScreen(
                tab = LanTab.Terima,
                send = LanSendState.Idle(),
                receive = LanReceiveState.Failed("Kiriman terputus, ulangi dari HP pengirim"),
                receiveAddress = "192.168.1.24:51234",
                receivePolicy = TransferConflictPolicy.UpdateIfNewer,
                importing = false,
                onlyCurrentPeriod = false,
                darkTheme = true,
                onTabChange = {},
                onBack = {},
                onSearch = {},
                onSelectPeer = {},
                onManualAddress = {},
                onCodeChange = {},
                onConnect = {},
                onOnlyCurrentPeriodChange = {},
                onCancelSend = {},
                onReceiveNewCode = { newCode += 1 },
                onPolicyChange = {},
                onImport = {},
            )
        }

        composeRule.onNodeWithTag("lan-new-code").performClick()

        assertEquals(1, newCode)
    }

    @Test
    fun a_done_import_reports_every_count_in_indonesian() {
        setScreen(
            tab = LanTab.Terima,
            receive = LanReceiveState.Done(insert = 1_250, update = 3, skip = 2, error = 0),
        )

        composeRule.onNodeWithText("Impor selesai").assertExists()
        composeRule.onNodeWithText("1.250", substring = true).assertExists()
    }

    private fun preview(insert: Int, update: Int, error: Int) = TransferPreview(
        counts = TransferCounts(insert = insert, update = update, error = error),
        orders = 4,
        items = 8,
        catalog = 2,
        paymentMethods = 1,
        hasStore = true,
        errors = emptyList(),
        errorsTruncated = false,
        version = 3,
        dbSchema = 19,
        appVersion = "0.2.71",
        exportedAt = "2026-12-30T10:00:00Z",
    )
}
