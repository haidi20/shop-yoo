package id.warung.monitor.feature.order.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanTransferProtocolTest {

    @Test
    fun accepts_exactly_six_ascii_digits() {
        assertTrue(LanTransferProtocol.isValidPairingCode("000000"))
        assertTrue(LanTransferProtocol.isValidPairingCode("482913"))
    }

    @Test
    fun rejects_codes_that_the_receiver_can_never_show() {
        assertFalse(LanTransferProtocol.isValidPairingCode(""))
        assertFalse(LanTransferProtocol.isValidPairingCode("12345"))
        assertFalse(LanTransferProtocol.isValidPairingCode("1234567"))
        assertFalse(LanTransferProtocol.isValidPairingCode("12345a"))
        assertFalse(LanTransferProtocol.isValidPairingCode(" 12345"))
        assertFalse(LanTransferProtocol.isValidPairingCode("١٢٣٤٥٦"))
    }

    @Test
    fun a_code_stays_valid_until_the_ttl_is_reached() {
        val issued = 1_000_000L

        assertFalse(LanTransferProtocol.isPairingCodeExpired(issued, issued))
        assertFalse(
            LanTransferProtocol.isPairingCodeExpired(
                issued,
                issued + LanTransferProtocol.CODE_TTL_MILLIS - 1,
            ),
        )
        assertTrue(
            LanTransferProtocol.isPairingCodeExpired(
                issued,
                issued + LanTransferProtocol.CODE_TTL_MILLIS,
            ),
        )
    }

    @Test
    fun a_backward_clock_does_not_expire_a_fresh_code() {
        val issued = 1_000_000L

        assertFalse(LanTransferProtocol.isPairingCodeExpired(issued, issued - 5_000L))
    }

    @Test
    fun the_listener_closes_after_the_third_wrong_code() {
        assertFalse(LanTransferProtocol.isPairAttemptsExhausted(0))
        assertFalse(LanTransferProtocol.isPairAttemptsExhausted(2))
        assertTrue(LanTransferProtocol.isPairAttemptsExhausted(3))
        assertTrue(LanTransferProtocol.isPairAttemptsExhausted(4))
    }

    @Test
    fun every_conflict_policy_round_trips_through_its_header() {
        TransferConflictPolicy.entries.forEach { policy ->
            val header = LanTransferProtocol.conflictPolicyHeader(policy)
            assertEquals(policy, LanTransferProtocol.conflictPolicyFromHeader(header))
        }
    }

    @Test
    fun missing_unknown_or_malformed_policy_headers_default_to_update_if_newer() {
        assertEquals(
            TransferConflictPolicy.UpdateIfNewer,
            LanTransferProtocol.conflictPolicyFromHeader(null),
        )
        assertEquals(
            TransferConflictPolicy.UpdateIfNewer,
            LanTransferProtocol.conflictPolicyFromHeader(""),
        )
        assertEquals(
            TransferConflictPolicy.UpdateIfNewer,
            LanTransferProtocol.conflictPolicyFromHeader("delete-everything"),
        )
    }

    @Test
    fun policy_headers_are_read_case_insensitively_and_trimmed() {
        assertEquals(
            TransferConflictPolicy.ReplaceAll,
            LanTransferProtocol.conflictPolicyFromHeader(" Replace "),
        )
        assertEquals(
            TransferConflictPolicy.SkipExisting,
            LanTransferProtocol.conflictPolicyFromHeader("SKIP"),
        )
    }

    @Test
    fun parses_the_manual_fallback_address() {
        assertEquals(
            LanTransferProtocol.LanEndpoint(host = "192.168.43.1", port = 8080),
            LanTransferProtocol.parseManualAddress("192.168.43.1:8080"),
        )
        assertEquals(
            LanTransferProtocol.LanEndpoint(host = "receiver.local", port = 51234),
            LanTransferProtocol.parseManualAddress(" http://receiver.local:51234/ "),
        )
    }

    @Test
    fun rejects_unusable_manual_addresses() {
        assertNull(LanTransferProtocol.parseManualAddress(""))
        assertNull(LanTransferProtocol.parseManualAddress("192.168.43.1"))
        assertNull(LanTransferProtocol.parseManualAddress("192.168.43.1:"))
        assertNull(LanTransferProtocol.parseManualAddress(":8080"))
        assertNull(LanTransferProtocol.parseManualAddress("192.168.43.1:0"))
        assertNull(LanTransferProtocol.parseManualAddress("192.168.43.1:65536"))
        assertNull(LanTransferProtocol.parseManualAddress("192.168.43.1:80a"))
        assertNull(LanTransferProtocol.parseManualAddress("192.168.43.1/path:8080"))
        assertNull(LanTransferProtocol.parseManualAddress("host name:8080"))
    }
}
