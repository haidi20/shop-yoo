package id.warung.monitor.feature.order.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSData
import platform.Foundation.dataWithBytes
import platform.UIKit.UIColor
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIRectFill

/**
 * The logo downscale on the simulator.
 *
 * A camera photo is stored as a small opaque PNG so the BLOB stays cheap to
 * read on every settings emission; this proves the long edge really shrinks,
 * the output is a real PNG, and unreadable bytes yield null instead of a crash.
 */
@OptIn(ExperimentalForeignApi::class)
class IosLogoImageTest {

    @Test
    fun a_large_photo_is_downscaled_to_the_stored_edge() {
        val png = IosLogoImage.png(solidImage(width = 1200, height = 600))
        assertNotNull(png)
        assertTrue(png.size <= IosLogoImage.MAX_BYTES, "stored PNG is ${png.size} bytes")
        val stored = UIImage.imageWithData(png.toNSData())
        assertNotNull(stored)
        val size = stored.size.useContents { width to height }
        assertEquals(IosLogoImage.MAX_EDGE_PX.toDouble(), size.first, 0.5)
        // The aspect ratio survives, so a wide logo does not turn square.
        assertEquals(IosLogoImage.MAX_EDGE_PX / 2.0, size.second, 0.5)
    }

    @Test
    fun a_small_logo_is_kept_at_its_own_size() {
        val png = IosLogoImage.png(solidImage(width = 64, height = 32))
        assertNotNull(png)
        val stored = UIImage.imageWithData(png.toNSData())
        assertNotNull(stored)
        val size = stored.size.useContents { width to height }
        assertEquals(64.0, size.first, 0.5)
        assertEquals(32.0, size.second, 0.5)
    }

    @Test
    fun stored_bytes_are_a_png_a_backup_can_carry() {
        val png = IosLogoImage.png(solidImage(width = 40, height = 40))
        assertNotNull(png)
        // PNG signature: a JPEG or raw bitmap would fail here.
        assertEquals(0x89.toByte(), png[0])
        assertEquals('P'.code.toByte(), png[1])
        assertEquals('N'.code.toByte(), png[2])
    }

    @Test
    fun unreadable_bytes_and_an_undecodable_image_report_null() {
        assertNull(IosLogoImage.png(NSData()))
        assertNull(IosLogoImage.png(byteArrayOf(1, 2, 3).toNSData()))
    }

    /** Copies the PNG bytes into `NSData`, as the picker callback would. */
    private fun ByteArray.toNSData(): NSData = usePinned { pinned ->
        NSData.dataWithBytes(
            bytes = pinned.addressOf(0),
            length = size.toULong(),
        )
    }

    /** A solid green image of the requested size, standing in for a photo. */
    private fun solidImage(width: Int, height: Int): UIImage {
        val format = UIGraphicsImageRendererFormat.defaultFormat().apply {
            setScale(1.0)
            setOpaque(true)
        }
        val renderer = UIGraphicsImageRenderer(
            size = CGSizeMake(width.toDouble(), height.toDouble()),
            format = format,
        )
        return renderer.imageWithActions {
            UIColor.colorWithRed(0.15, 0.55, 0.35, 1.0).setFill()
            UIRectFill(CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()))
        }
    }
}
