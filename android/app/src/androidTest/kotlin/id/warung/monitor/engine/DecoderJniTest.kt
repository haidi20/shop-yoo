package id.warung.monitor.engine

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * Proves the JNI decoder bridge (R-P1-2 B1) works on a real device/emulator.
 *
 * This is the on-device counterpart to the `clang++ -fsyntax-only` host check:
 * it loads the shipped `libcore_ffi.so` + `libdecoder_jni.so`, calls
 * [DecoderJni.decodeNative] (which resolves `cctv_rust_decode_h264` via
 * dlopen), and converts the returned RGBA frame to a Bitmap. It needs no
 * camera, no model, and no permission - just the packaged native libraries.
 *
 * The fixture is shared with the Rust decoder tests from
 * `contracts/fixtures/media/decoder-160x96.h264`: a 160x96 H.264 access unit
 * produced by OpenH264, with a red-dominant left half and a blue-dominant right
 * half. At 160x96 RGBA it is larger than the former 128x96 mock buffer, so this
 * test also guards the dynamic JNI output buffer.
 */
class DecoderJniTest {

    @Test
    fun decodeNative_decodes_a_real_h264_access_unit_to_rgba() {
        val result = DecoderJni.decodeNative(sharedFixtureBytes())

        assertEquals("decoded width", EXPECTED_WIDTH, result.width)
        assertEquals("decoded height", EXPECTED_HEIGHT, result.height)
        assertEquals("RGBA format code", DecoderJni.FORMAT_RGBA8, result.format)
        assertEquals(
            "RGBA byte count",
            result.width * result.height * 4,
            result.byteBuffer.capacity(),
        )

        val bitmap = DecoderJni.toBitmap(result)
        assertNotNull(bitmap)
        assertEquals(EXPECTED_WIDTH, bitmap.width)
        assertEquals(EXPECTED_HEIGHT, bitmap.height)
        assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)

        // OpenH264 RGBA output is opaque; the fixture also has two colour halves.
        val argb = bitmap.getPixel(0, 0)
        val alpha = (argb ushr 24) and 0xFF
        assertEquals("decoded frame pixels must be opaque", 255, alpha)
        assertTrue(
            "the frame must not be a single flat colour",
            distinctColourCount(bitmap) > 1,
        )
        val left = bitmap.getPixel(20, 48)
        val right = bitmap.getPixel(140, 48)
        assertTrue(
            "left half should stay red-dominant",
            ((left ushr 16) and 0xFF) > (left and 0xFF),
        )
        assertTrue(
            "right half should stay blue-dominant",
            (right and 0xFF) > ((right ushr 16) and 0xFF),
        )
    }

    @Test
    fun decodeNative_rejects_an_empty_access_unit() {
        try {
            DecoderJni.decodeNative(byteArrayOf())
            fail("empty input must not be mistaken for a decoded frame")
        } catch (expected: RuntimeException) {
            assertTrue(
                "expected Rust decode error, got ${expected.message}",
                expected.message.orEmpty().contains("Rust decode failed (code -3)"),
            )
        }
    }

    private fun sharedFixtureBytes(): ByteArray =
        InstrumentationRegistry.getInstrumentation()
            .context
            .assets
            .open(FIXTURE_ASSET)
            .use { it.readBytes() }

    private fun distinctColourCount(bitmap: Bitmap): Int {
        val colours = HashSet<Int>()
        // Sample a sparse grid; the two colour halves guarantee distinct colours.
        var y = 0
        while (y < bitmap.height) {
            var x = 0
            while (x < bitmap.width) {
                colours.add(bitmap.getPixel(x, y))
                x += 8
            }
            y += 8
        }
        return colours.size
    }

    private companion object {
        const val EXPECTED_WIDTH = 160
        const val EXPECTED_HEIGHT = 96
        const val FIXTURE_ASSET = "decoder-160x96.h264"
    }
}
