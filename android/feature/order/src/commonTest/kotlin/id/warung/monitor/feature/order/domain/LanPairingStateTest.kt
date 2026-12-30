package id.warung.monitor.feature.order.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class LanPairingStateTest {

    private var clock = 1_000_000L
    private var codeCounter = 0
    private var tokenCounter = 0

    private fun state() = LanPairingState(
        now = { clock },
        newCode = { "10000${codeCounter++ % 10}" },
        newToken = { "token-${tokenCounter++}" },
    )

    @Test
    fun issuing_a_code_resets_the_attempt_counter() {
        val state = state()
        val first = state.issueCode()

        assertTrue(LanTransferProtocol.isValidPairingCode(first.code))
        assertEquals(LanTransferProtocol.MAX_PAIR_ATTEMPTS, first.attemptsLeft)
        assertEquals(clock + LanTransferProtocol.CODE_TTL_MILLIS, first.expiresAtMillis)

        assertIs<LanPairingState.PairResult.Wrong>(state.pair("000000"))
        state.issueCode()

        assertEquals(LanTransferProtocol.MAX_PAIR_ATTEMPTS, state.snapshot().attemptsLeft)
    }

    @Test
    fun a_matching_code_returns_a_fresh_token_once() {
        val state = state()
        val issued = state.issueCode()

        val result = assertIs<LanPairingState.PairResult.Paired>(state.pair(issued.code))

        assertEquals("token-0", result.token)
        assertEquals(clock + LanTransferProtocol.CODE_TTL_MILLIS, result.expiresAtMillis)
        assertTrue(state.authorize("Bearer token-0"))
        assertTrue(state.authorize("bearer token-0"))
        assertFalse(state.authorize("Bearer token-1"))
        assertFalse(state.authorize("token-0"))
        assertFalse(state.authorize(null))
    }

    @Test
    fun the_third_wrong_code_closes_the_listener() {
        val state = state()
        val issued = state.issueCode()

        assertEquals(
            2,
            assertIs<LanPairingState.PairResult.Wrong>(state.pair("000000")).attemptsLeft,
        )
        assertEquals(
            1,
            assertIs<LanPairingState.PairResult.Wrong>(state.pair("000000")).attemptsLeft,
        )
        assertIs<LanPairingState.PairResult.Closed>(state.pair("000000"))
        assertTrue(state.isClosed)
        assertIs<LanPairingState.PairResult.Closed>(state.pair(issued.code))
        assertTrue(state.snapshot().closed)
    }

    @Test
    fun a_code_older_than_the_ttl_is_refused_before_it_is_compared() {
        val state = state()
        val issued = state.issueCode()
        clock += LanTransferProtocol.CODE_TTL_MILLIS

        assertIs<LanPairingState.PairResult.Expired>(state.pair(issued.code))
        assertFalse(state.snapshot().paired)
        assertTrue(state.snapshot().codeExpired)
    }

    @Test
    fun an_upload_slot_accepts_one_claim_until_cleared() {
        val state = state()
        state.pair(state.issueCode().code)

        assertTrue(state.claimUpload())
        assertFalse(state.claimUpload())
        assertTrue(state.snapshot().uploaded)

        state.clearUpload()

        assertTrue(state.claimUpload())
    }

    @Test
    fun a_waiting_upload_keeps_the_token_but_blocks_a_second_claim() {
        val state = state()
        val token = assertIs<LanPairingState.PairResult.Paired>(
            state.pair(state.issueCode().code),
        ).token
        assertTrue(state.claimUpload())

        assertTrue(state.authorize("Bearer $token"))
        assertFalse(state.claimUpload())
    }

    @Test
    fun revoke_and_close_drop_the_token() {
        val state = state()
        val token = assertIs<LanPairingState.PairResult.Paired>(
            state.pair(state.issueCode().code),
        ).token

        state.revoke()

        assertFalse(state.authorize("Bearer $token"))
        assertFalse(state.snapshot().paired)

        state.pair(state.snapshot().code)
        state.close()

        assertFalse(state.snapshot().paired)
        assertTrue(state.snapshot().closed)
    }

    @Test
    fun issuing_a_new_code_reopens_a_session_closed_by_wrong_codes() {
        val state = state()
        state.issueCode()
        repeat(LanTransferProtocol.MAX_PAIR_ATTEMPTS) { state.pair("000000") }
        assertTrue(state.isClosed)

        val reopened = state.issueCode()

        assertFalse(reopened.closed)
        assertEquals(LanTransferProtocol.MAX_PAIR_ATTEMPTS, reopened.attemptsLeft)
        assertIs<LanPairingState.PairResult.Paired>(state.pair(reopened.code))
    }

    @Test
    fun a_pairing_attempt_on_a_closed_session_never_returns_a_token() {
        val state = state()
        val issued = state.issueCode()
        state.close()

        assertIs<LanPairingState.PairResult.Closed>(state.pair(issued.code))
        assertFalse(state.authorize("Bearer token-0"))
    }
}
