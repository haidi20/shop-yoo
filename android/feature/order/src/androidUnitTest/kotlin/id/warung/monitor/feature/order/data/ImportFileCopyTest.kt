package id.warung.monitor.feature.order.data

import java.io.ByteArrayInputStream
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ImportFileCopyTest {

    @get:Rule
    val temp = TemporaryFolder()

    @Test
    fun copies_every_byte_below_the_cap() {
        val source = ByteArray(4_096) { (it % 251).toByte() }
        val target = temp.newFile("copy.data")

        val copied = copyImportTo(target, ByteArrayInputStream(source))

        assertEquals(source.size.toLong(), copied)
        assertTrue(target.readBytes().contentEquals(source))
    }

    @Test
    fun accepts_a_stream_that_is_exactly_the_cap() {
        val target = temp.newFile("exact.data")
        val source = ByteArray(1_024)

        val copied = copyImportTo(target, ByteArrayInputStream(source), limit = 1_024L)

        assertEquals(1_024L, copied)
    }

    @Test
    fun rejects_a_stream_above_the_cap() {
        val target = temp.newFile("too-large.data")

        assertFailsWith<ImportFileTooLarge> {
            copyImportTo(target, ByteArrayInputStream(ByteArray(2_048)), limit = 1_024L)
        }
    }

    @Test
    fun stops_reading_an_endless_stream_at_the_cap() {
        val target = temp.newFile("endless.data")
        var produced = 0L
        val endless = object : java.io.InputStream() {
            private val chunk = ByteArray(512)
            override fun read(): Int = error("bulk read expected")
            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                produced += length
                buffer.fill(7, offset, offset + length)
                return length
            }
        }

        assertFailsWith<ImportFileTooLarge> {
            copyImportTo(target, endless, limit = 4_096L)
        }
        // At most one extra buffer past the limit is read before the copy aborts.
        assertTrue(produced <= 4_096L + 8_192L, "read $produced bytes before aborting")
    }

    @Test
    fun default_cap_matches_the_rust_parser_limit() {
        assertEquals(2L * 1024L * 1024L * 1024L, MAX_IMPORT_BYTES)
    }
}
