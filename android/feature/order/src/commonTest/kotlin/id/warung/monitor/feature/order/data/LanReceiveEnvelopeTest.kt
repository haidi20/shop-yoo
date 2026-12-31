package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.LanPairingState
import id.warung.monitor.feature.order.domain.LanReceiveState
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferCounts
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest

/**
 * Rules of the receiver after the bytes are on disk.
 *
 * Runs on both targets, so iOS proves the same envelope as Android: one
 * pending upload, a re-preview under a new policy, and a failed write that
 * keeps the file for a retry.
 */
class LanReceiveEnvelopeTest {

    private var clock = 1_000_000L
    private var codeSeq = 0
    private var tokenSeq = 0

    private val engine = StubReceiverEngine()

    private fun source() = StubImportSource(engine)

    private fun pairing(now: () -> Long = { clock }) = LanPairingState(
        now = now,
        newCode = { "00${++codeSeq}".takeLast(6) },
        newToken = { "token-${++tokenSeq}" },
    )

    private fun envelope(
        pairing: LanPairingState = pairing(),
        deleted: MutableList<String>? = null,
    ) = LanReceiveEnvelope<String>(
        repository = source(),
        dbPath = "/data/monitor.db",
        pairing = pairing,
        pathOf = { it },
        deleteFile = { file -> deleted?.add(file) },
    )

    @Test
    fun a_fresh_code_is_shown_as_waiting() {
        val envelope = envelope()

        envelope.newCode()

        val waiting = envelope.state.value as LanReceiveState.Waiting
        assertTrue(waiting.code.all { it in '0'..'9' })
        assertEquals(clock + 120_000L, waiting.expiresAtMillis)
    }

    @Test
    fun an_upload_becomes_pending_and_the_preview_is_published() = runTest {
        val envelope = envelope()
        envelope.newCode()

        val failure = envelope.acceptUpload("cache/file.jsonl", TransferConflictPolicy.UpdateIfNewer, "kirim")

        assertNull(failure)
        val pending = assertNotNull(envelope.pendingUpload())
        assertEquals("/received/cache/file.jsonl", engine.openedPath)
        assertEquals(TransferConflictPolicy.UpdateIfNewer, pending.policy)
        assertEquals("kirim", pending.source)
        val ready = envelope.state.value as LanReceiveState.Ready
        assertEquals(2, ready.preview.counts.insert)
        assertEquals(1, ready.preview.counts.update)
    }

    @Test
    fun an_unreadable_file_is_reported_and_deleted() = runTest {
        val deleted = mutableListOf<String>()
        val envelope = envelope(deleted = deleted)
        envelope.newCode()
        engine.rejectOpen = TransferFailure("Berkas tidak bisa dibaca")

        val failure = assertNotNull(
            envelope.acceptUpload("cache/bad.jsonl", TransferConflictPolicy.SkipExisting, "kirim"),
        )

        assertEquals(ReceiveUploadFailure.BAD_FILE, failure.code)
        assertEquals(listOf("cache/bad.jsonl"), deleted)
        assertNull(envelope.pendingUpload())
        assertTrue(envelope.state.value is LanReceiveState.Failed)
    }

    @Test
    fun a_repreview_swaps_the_policy_without_touching_the_file() = runTest {
        val deleted = mutableListOf<String>()
        val envelope = envelope(deleted = deleted)
        envelope.newCode()
        envelope.acceptUpload("cache/file.jsonl", TransferConflictPolicy.UpdateIfNewer, "kirim")

        envelope.repreview(TransferConflictPolicy.ReplaceAll)

        assertEquals(TransferConflictPolicy.ReplaceAll, assertNotNull(envelope.pendingUpload()).policy)
        assertEquals(TransferConflictPolicy.ReplaceAll, engine.previewedWith.last())
        assertEquals(2, engine.previewedWith.size)
        assertTrue(deleted.isEmpty(), "re-preview must not release the file")
    }

    @Test
    fun a_failed_import_keeps_the_pending_upload_for_a_retry() = runTest {
        val envelope = envelope()
        envelope.newCode()
        envelope.acceptUpload("cache/file.jsonl", TransferConflictPolicy.UpdateIfNewer, "kirim")
        val pending = assertNotNull(envelope.pendingUpload())

        envelope.markImportFailed("Gagal menyimpan data")

        val ready = envelope.state.value as LanReceiveState.Ready
        assertEquals("Gagal menyimpan data", ready.importError)
        assertEquals(pending, envelope.pendingUpload())
    }

    @Test
    fun mark_done_publishes_the_tally_and_release_deletes_the_file() = runTest {
        val deleted = mutableListOf<String>()
        val envelope = envelope(deleted = deleted)
        envelope.newCode()
        envelope.acceptUpload("cache/file.jsonl", TransferConflictPolicy.UpdateIfNewer, "kirim")
        val pending = assertNotNull(envelope.pendingUpload())

        envelope.markDone(insert = 2, update = 1, skip = 0, error = 0)

        assertEquals(LanReceiveState.Done(2, 1, 0, 0), envelope.state.value)
        assertTrue(deleted.isEmpty(), "done only publishes; the screen releases the file")

        envelope.release(pending)

        assertEquals(listOf("cache/file.jsonl"), deleted)
        assertNull(envelope.pendingUpload())
    }

    @Test
    fun a_new_code_drops_a_file_still_waiting_for_the_previous_one() = runTest {
        val deleted = mutableListOf<String>()
        val envelope = envelope(deleted = deleted)
        envelope.newCode()
        envelope.acceptUpload("cache/file.jsonl", TransferConflictPolicy.UpdateIfNewer, "kirim")

        envelope.newCode(dropPending = true)

        assertNull(envelope.pendingUpload())
        assertTrue(deleted.contains("cache/file.jsonl"))
        assertTrue(envelope.state.value is LanReceiveState.Waiting)
    }

    @Test
    fun pause_closes_the_listener_and_forgets_the_pending_upload() = runTest {
        val deleted = mutableListOf<String>()
        val envelope = envelope(deleted = deleted)
        envelope.newCode()
        envelope.acceptUpload("cache/file.jsonl", TransferConflictPolicy.UpdateIfNewer, "kirim")

        envelope.pause()

        assertEquals(LanReceiveState.Closed, envelope.state.value)
        assertNull(envelope.pendingUpload())
        assertTrue(deleted.contains("cache/file.jsonl"))
    }

    private class StubImportSource(private val engine: StubReceiverEngine) : TransferImportSource {
        override suspend fun openImport(path: String): ImportSession? = engine.open(path)

        override suspend fun preview(
            session: ImportSession,
            dbPath: String,
            policy: TransferConflictPolicy,
        ): TransferPreview = session.preview(dbPath, policy)
    }

    private class StubReceiverEngine {
        var openedPath: String? = null
        var rejectOpen: TransferFailure? = null
        val previewedWith = mutableListOf<TransferConflictPolicy>()

        fun open(path: String): ImportSession {
            rejectOpen?.let { throw it }
            openedPath = "/received/$path"
            return StubSession(this)
        }
    }

    private class StubSession(private val engine: StubReceiverEngine) : ImportSession {
        override fun preview(dbPath: String, policy: TransferConflictPolicy): TransferPreview {
            engine.previewedWith += policy
            return TransferPreview(
                counts = TransferCounts(insert = 2, update = 1),
                orders = 3,
                items = 4,
                catalog = 1,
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

        override fun nextBatch(maxRows: Int): TransferBatch? = null

        override fun acknowledge(rows: Int) = Unit

        override fun summary(): TransferSummary = TransferSummary()

        override fun close() = Unit
    }
}
