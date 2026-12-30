package id.warung.monitor.feature.order.data

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import java.io.ByteArrayOutputStream

/**
 * Loads a picked logo and stores it as a small PNG.
 *
 * The logo goes into one Room row and is drawn at most 120 px wide on the
 * receipt, so the picker result is decoded with a sample size that keeps the
 * long edge near [MAX_EDGE_PX]. A 12 MP phone photo therefore becomes a few
 * kilobytes instead of tens of megabytes, and the BLOB stays cheap to read on
 * every store-settings emission.
 */
object LogoImage {

    /** Longest edge kept in the database. */
    const val MAX_EDGE_PX: Int = 480

    /** Hard cap after compression; anything larger is rejected. */
    const val MAX_BYTES: Int = 512 * 1024

    /** Decodes [uri] and returns a downscaled PNG, or null when unreadable. */
    fun loadPng(context: Context, uri: Uri): ByteArray? = try {
        decodeSampled(context, uri)?.let { decoded ->
            // Camera apps often save in display orientation; the receipt
            // ignores EXIF, so the pixels are rotated once here instead.
            val source = applyExifRotation(context, uri, decoded)
            val scaled = downscale(source)
            ByteArrayOutputStream().use { out ->
                scaled.compress(Bitmap.CompressFormat.PNG, 100, out)
                if (scaled !== source) scaled.recycle()
                source.recycle()
                out.toByteArray().takeIf { it.size <= MAX_BYTES }
            }
        }
    } catch (_: Exception) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }

    /**
     * Reads the bounds first, then decodes with a power-of-two sample size.
     *
     * Decoding a 12 MP photo at full size allocates ~48 MB before any
     * downscaling; sampling during decode keeps the peak allocation near the
     * stored size instead of relying on the OOM fallback.
     */
    private fun decodeSampled(context: Context, uri: Uri): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        } ?: return null
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, MAX_EDGE_PX)
        }
        return context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, options)
        }
    }

    /** Decodes a stored PNG for preview or receipt drawing; null when invalid. */
    fun decode(bytes: ByteArray?): Bitmap? {
        if (bytes == null || bytes.isEmpty()) return null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val options = BitmapFactory.Options().apply {
                inSampleSize = sampleSizeFor(bounds.outWidth, bounds.outHeight, MAX_EDGE_PX)
            }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        } catch (_: OutOfMemoryError) {
            null
        }
    }

    /** Power-of-two sample that keeps the decoded long edge at or under [maxEdge]. */
    private fun sampleSizeFor(width: Int, height: Int, maxEdge: Int): Int {
        var sample = 1
        while (maxOf(width, height) / (sample * 2) >= maxEdge) {
            sample *= 2
        }
        return sample
    }

    private fun downscale(source: Bitmap): Bitmap {
        val longest = maxOf(source.width, source.height)
        if (longest <= MAX_EDGE_PX) return source
        val ratio = MAX_EDGE_PX.toFloat() / longest
        return Bitmap.createScaledBitmap(
            source,
            (source.width * ratio).toInt().coerceAtLeast(1),
            (source.height * ratio).toInt().coerceAtLeast(1),
            true,
        )
    }

    /** Rotates [bitmap] per EXIF; returns it unchanged when there is no rotation. */
    private fun applyExifRotation(context: Context, uri: Uri, bitmap: Bitmap): Bitmap {
        val degrees = try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                when (androidx.exifinterface.media.ExifInterface(input)
                    .getAttributeInt(
                        androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION,
                        androidx.exifinterface.media.ExifInterface.ORIENTATION_NORMAL,
                    )) {
                    androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    androidx.exifinterface.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) {
            0f
        }
        if (degrees == 0f) return bitmap
        val rotated = Bitmap.createBitmap(
            bitmap,
            0,
            0,
            bitmap.width,
            bitmap.height,
            Matrix().apply { postRotate(degrees) },
            true,
        )
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }
}
