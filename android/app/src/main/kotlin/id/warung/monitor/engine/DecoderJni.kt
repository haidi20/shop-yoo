package id.warung.monitor.engine

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.media.ImageReader

/**
 * JNI bridge for Rust-side video decoder (R-P1-2 B1).
 *
 * Decodes H.264 NAL bytes via the Rust OpenH264 decoder and returns a
 * [DecodeResult] containing width, height, format, and the RGBA frame pixels.
 *
 * The native side (decoder_jni.cpp) resolves `cctv_rust_decode_h264` from
 * libcore_ffi.so with dlopen. Both native libraries are required; there is
 * no mock fallback, so a missing library or symbol fails loudly.
 */
object DecoderJni {

    init {
        // Load the Rust cdylib first (so dlopen in decoder_jni finds it already
        // mapped), then the JNI wrapper. Both must be present in jniLibs; if
        // core_ffi is missing, loadLibrary throws here and callers see it early.
        System.loadLibrary("core_ffi")
        System.loadLibrary("decoder_jni")
    }

    /** Result returned from decoding one NAL unit / access unit. */
    data class DecodeResult(
        /** Video width in pixels. */
        val width: Int,
        /** Video height in pixels. */
        val height: Int,
        /** Pixel format emitted by the decoder: 2 = Rgba8. */
        val format: Int,
        /** Pixel bytes (row-major, stride = width * 4 for RGBA). */
        val bytes: ByteArray,
    ) {
        /** ByteBuffer view over [bytes]. */
        val byteBuffer: java.nio.ByteBuffer
            get() = java.nio.ByteBuffer.wrap(bytes)
    }

    /**
     * Decode a single H.264 NAL unit / access unit with Rust OpenH264.
     *
     * @param nalBytes raw NAL unit bytes (start code included if applicable)
     * @return [DecodeResult] with frame dimensions and RGBA pixels. Throws
     *   [RuntimeException] if the native decoder is unavailable or reports an error.
     */
    external fun decodeNative(nalBytes: ByteArray): DecodeResult

    /**
     * Convert a decoded frame to an ARGB_8888 [Bitmap] for verification/preview.
     *
     * The decoder emits RGBA bytes; this packs them into Android's ARGB_8888
     * (`(a<<24)|(r<<16)|(g<<8)|b`). Only [Rgba8] (format 2) is supported; other
     * formats throw so a planar frame is never silently misread as RGBA.
     */
    @JvmStatic
    fun toBitmap(result: DecodeResult): Bitmap {
        require(result.format == FORMAT_RGBA8) {
            "toBitmap expects Rgba8 (format=2), got format=${result.format}"
        }
        val w = result.width
        val h = result.height
        val bitmap = createBitmap(w, h)
        val pixels = IntArray(w * h)
        val bytes = result.bytes
        require(bytes.size >= w * h * 4) {
            "DecodeResult has ${bytes.size} bytes, expected ${w * h * 4}"
        }
        for (i in pixels.indices) {
            val offset = i * 4
            val r = bytes[offset].toInt() and 0xFF
            val g = bytes[offset + 1].toInt() and 0xFF
            val b = bytes[offset + 2].toInt() and 0xFF
            val a = bytes[offset + 3].toInt() and 0xFF
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
        return bitmap
    }

    /**
     * Container for a preview [ImageReader] and its producer [android.view.Surface].
     * The caller must keep a reference to [imageReader] (or the [PreviewSurface])
     * so it is not garbage-collected while the surface is in use.
     */
    data class PreviewSurface(
        val surface: android.view.Surface,
        val imageReader: ImageReader,
        val width: Int,
        val height: Int,
    )

    /**
     * Creates an [ImageReader] backed surface sized to the current decode result.
     *
     * Use the returned [PreviewSurface.surface] as a producer surface handle where needed,
 * and keep [PreviewSurface.imageReader] alive. For the current RGBA decode path,
 * the simplest preview is to convert each decoded frame to a [Bitmap] via
     * [renderDecodedFrameToBitmap] and display it (e.g. in an ImageView). A fully native
     * ANativeWindow writer that fills the ImageReader surface is a future step.
     */
    @JvmStatic
    fun createPreviewSurface(result: DecodeResult): PreviewSurface {
        val reader = ImageReader.newInstance(
            result.width,
            result.height,
            android.graphics.PixelFormat.RGBA_8888,
            2,
        )
        return PreviewSurface(
            surface = reader.surface,
            imageReader = reader,
            width = result.width,
            height = result.height,
        )
    }

    /**
     * Backwards-compatible alias: returns only the producer [android.view.Surface].
     * Important: the underlying [ImageReader] is not returned; keep it alive by holding
     * a reference elsewhere (prefer [createPreviewSurface]).
     */
    @JvmStatic
    fun toNativeWindow(result: DecodeResult): android.view.Surface {
        return createPreviewSurface(result).surface
    }

    /**
     * Convenience helper that converts a decoded frame to an [android.graphics.Bitmap]
     * for easy display in views. Equivalent to [toBitmap].
     */
    @JvmStatic
    fun renderDecodedFrameToBitmap(result: DecodeResult): android.graphics.Bitmap {
        return toBitmap(result)
    }

    /**
     * Posts the decoded RGBA frame into the given [PreviewSurface.imageReader] by
     * rendering to a [Bitmap] and notifying via [onFrame].
     *
     * This is a convenience bridge for the current Kotlin-side decode pipeline
     * (where pixels are in [DecodeResult.bytes]). For true zero-copy into an
     * ANativeWindow owned by the ImageReader, a native implementation that writes
     * directly to the Surface buffer would be required.
     *
     * The [onFrame] callback runs on the current thread.
     *
     * @param result  decoded frame data from [decodeNative].
     * @param preview the [PreviewSurface] created via [createPreviewSurface].
     * @param onFrame invoked once with the rendered [Bitmap].
     */
    @JvmStatic
    fun postFrameToImageReader(
        result: DecodeResult,
        preview: PreviewSurface,
        onFrame: (android.graphics.Bitmap) -> Unit,
    ) {
        val bitmap = toBitmap(result)
        onFrame(bitmap)
    }

    /**
     * Posts the decoded RGBA frame by converting to a [Bitmap] and invoking [onFrame].
     * Kept for compatibility with earlier design notes that referenced an [ImageReader].
     */
    @JvmStatic
    fun postFrameToImageReader(
        result: DecodeResult,
        imageReader: ImageReader,
        onFrame: (android.graphics.Bitmap) -> Unit,
    ) {
        val bitmap = toBitmap(result)
        onFrame(bitmap)
    }

    /** Pixel format value emitted by the decoder for RGBA frames. */
    const val FORMAT_RGBA8: Int = 2

    /** Pixel format value emitted by the decoder for planar I420 frames. */
    const val FORMAT_I420: Int = 1
}
