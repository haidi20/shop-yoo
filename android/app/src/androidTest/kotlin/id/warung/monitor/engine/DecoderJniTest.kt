package id.warung.monitor.engine

import android.graphics.Bitmap
import java.util.Base64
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
 * The fixture is a 32x32 H.264 access unit produced by the same OpenH264
 * encoder used in `stream-engine` tests: the left half is red-dominant, the
 * right half blue-dominant, with a horizontal green ramp. The Rust decoder
 * must return that real 32x32 RGBA8 frame instead of the old 128x96 mock.
 */
class DecoderJniTest {

    @Test
    fun decodeNative_decodes_a_real_h264_access_unit_to_rgba() {
        val result = DecoderJni.decodeNative(Base64.getDecoder().decode(H264_FIXTURE_BASE64))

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
        val left = bitmap.getPixel(4, 16)
        val right = bitmap.getPixel(27, 16)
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

    private fun distinctColourCount(bitmap: Bitmap): Int {
        val colours = HashSet<Int>()
        // Sample a sparse grid; the gradient guarantees several distinct colours.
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
        const val EXPECTED_WIDTH = 32
        const val EXPECTED_HEIGHT = 32

        /** 32x32 H.264 access unit from OpenH264 Encoder (SPS + PPS + IDR). */
        const val H264_FIXTURE_BASE64 =
            "AAAAAWdC0AuMjUSkA8IhGoAAAAABaM48gAAAAAFluAAEAAAJ/D4Q/DUHQABAR46C/HQuOgvi" +
                "AAEAABAXiAAFgABBSi4pi4pimKYpin//+Go6APjoL46Fx0F8QAAgAAIQEQAAsAAIZMUxTFMU" +
                "xTFMUxTTI2nN4A=="
    }
}
