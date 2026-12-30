package id.warung.monitor.feature.order.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class LanWireTest {

    @Test
    fun writes_every_envelope_as_flat_json_that_reads_back() {
        val hello = LanWire.helloJson(
            LanWire.Hello(name = "Warung \"A\"", model = "SM-A176B", appVersion = "0.2.71"),
        )
        val pair = LanWire.pairResponseJson(LanWire.PairResponse("tok", expiresAt = 42))
        val error = LanWire.errorJson(LanWire.ErrorResponse("busy", "Masih ada berkas"))
        val preview = LanWire.previewJson(
            LanWire.PreviewResponse(
                insert = 3,
                update = 1,
                skip = 0,
                error = 0,
                orders = 4,
                items = 9,
                catalog = 2,
                paymentMethods = 1,
                purchases = 0,
                purchaseItems = 0,
                hasStore = true,
                version = 3,
                dbSchema = 19,
                appVersion = "0.2.71",
                exportedAt = "2026-12-30T10:00:00Z",
                firstOrderAt = null,
                lastOrderAt = 1_797_681_600_000,
                conflicts = 2,
                errorsTruncated = false,
            ),
        )

        assertEquals("Warung \"A\"", LanWire.readStringField(hello, "name"))
        assertEquals("tok", LanWire.readStringField(pair, "token"))
        assertEquals("busy", LanWire.readStringField(error, "error"))
        assertTrue(preview.startsWith("{\"insert\":3,\"update\":1"))
        assertTrue(preview.endsWith("\"conflicts\":2,\"errorsTruncated\":false}"))
        assertTrue(preview.contains("\"firstOrderAt\":null"))
        assertTrue(preview.contains("\"lastOrderAt\":1797681600000"))
    }

    @Test
    fun escapes_control_characters_and_backslashes() {
        val text = LanWire.writeJsonString("a\\b\nc\td\"e\u0001f")

        assertEquals("\"a\\\\b\\nc\\td\\\"e\\u0001f\"", text)
    }

    @Test
    fun reads_back_a_string_that_contains_escapes() {
        val json = """{"code":"12\"34\u0035"}"""

        assertEquals("12\"345", LanWire.readStringField(json, "code"))
    }

    @Test
    fun rejects_a_field_that_is_missing_or_not_a_string() {
        assertNull(LanWire.readStringField("""{"code":123}""", "code"))
        assertNull(LanWire.readStringField("""{"code":}""", "code"))
        assertNull(LanWire.readStringField("""{"other":"x"}""", "code"))
        assertNull(LanWire.readStringField("""{"code":"unterminated}""", "code"))
        assertNull(LanWire.readStringField("""{"code":"bad \q"}""", "code"))
    }

    @Test
    fun a_rust_preview_is_projected_without_losing_the_counts() {
        val preview = TransferPreview(
            counts = TransferCounts(insert = 5, update = 2, skip = 1, error = 0),
            orders = 7,
            items = 12,
            catalog = 3,
            paymentMethods = 2,
            hasStore = true,
            errors = emptyList(),
            errorsTruncated = false,
            version = 3,
            dbSchema = 19,
            appVersion = "0.2.71",
            exportedAt = "2026-12-30T10:00:00Z",
            conflicts = listOf(
                TransferConflict(
                    table = "orders",
                    rowKey = "1",
                    localUpdatedAt = 1,
                    remoteUpdatedAt = 2,
                    remoteDeviceId = "dev",
                    winner = TransferConflictWinner.Remote,
                ),
            ),
        )

        val wire = LanWire.previewOf(preview)

        assertEquals(5, wire.insert)
        assertEquals(2, wire.update)
        assertEquals(1, wire.skip)
        assertEquals(7, wire.orders)
        assertEquals(1, wire.conflicts)
        assertEquals(19, wire.dbSchema)
    }
}
