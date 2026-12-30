package id.warung.monitor.feature.order.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanSendStateTest {

    private val peer = LanDiscovery.Peer(name = "Warung A - SM-A176B", host = "192.168.1.9", port = 5000)

    @Test
    fun only_six_digits_enable_the_connect_button() {
        val state = LanSendState.Paired(peer = peer)

        assertFalse(state.canConnect)
        assertFalse(state.withCodeInput("12345").canConnect)
        assertTrue(state.withCodeInput("123456").canConnect)
    }

    @Test
    fun non_digits_are_dropped_and_the_input_is_capped_at_six() {
        val typed = LanSendState.Paired(peer = peer).withCodeInput("1a2-3 456789") as LanSendState.Paired

        assertEquals("123456", typed.typedCode)
    }

    @Test
    fun a_complete_code_clears_a_previous_error_but_typing_again_keeps_it_until_full() {
        val withError = LanSendState.Paired(peer = peer, error = "Kode salah")

        assertNull(withError.withCodeInput("123456").error)
        assertEquals("Kode salah", withError.withCodeInput("1234").error)
    }

    @Test
    fun a_busy_connection_cannot_be_started_twice() {
        val busy = LanSendState.Paired(peer = peer, typedCode = "123456", connecting = true)

        assertFalse(busy.canConnect)
    }

    @Test
    fun upload_progress_is_clamped_to_a_fraction() {
        fun upload(sent: Long, total: Long) = LanSendState.Uploading(
            peer = peer,
            fileName = "lan-export-1.jsonl",
            sent = sent,
            total = total,
        )

        assertEquals(0.5f, upload(50, 100).fraction())
        assertEquals(1f, upload(150, 100).fraction())
        assertEquals(0f, upload(10, 0).fraction())
    }
}
