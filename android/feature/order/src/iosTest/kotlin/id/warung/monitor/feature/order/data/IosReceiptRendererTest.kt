package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.CustomerInfo
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGBitmapContextCreate
import platform.CoreGraphics.CGColorSpaceCreateDeviceRGB
import platform.CoreGraphics.CGContextDrawImage
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGImageAlphaInfo
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.create
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID
import platform.UIKit.UIColor
import platform.UIKit.UIImage

/**
 * The PNG receipt on the simulator.
 *
 * Core Graphics and Core Text cannot run in commonTest, so the image is drawn
 * to a bitmap context and inspected pixel by pixel: the page must be the light
 * receipt color and the text must actually be dark ink.
 */
@OptIn(ExperimentalForeignApi::class)
class IosReceiptRendererTest {

    private val bulat = defaultPempekCatalog().first { it.id == "1" }
    private val cuko = defaultPempekCatalog().first { it.id == "3" }

    @Test
    fun a_one_item_receipt_is_light_paper_with_dark_ink() {
        val image = renderer.image(state(), StoreSettings(name = "Cemilin Pempek Samarinda"))
        assertNotNull(image)

        val pixels = image.pixels()
        assertTrue(pixels.width > 100, "page must be wide enough for the receipt")
        assertTrue(pixels.height > 200, "page must grow with the lines")
        // Background #F8F8F6: near-white but not pure white.
        assertEquals(0xF8, pixels.at(1, 1) shr 16 and 0xFF, "paper is the receipt color")
        // At least one clearly dark pixel proves the text was drawn; a blank
        // page would pass a size check alone.
        assertTrue(pixels.hasDarkInk(), "the receipt text must be drawn")
    }

    @Test
    fun ink_stays_inside_the_page_margin() {
        val image = renderer.image(
            state(
                items = listOf(
                    OrderItem(bulat, 1),
                    OrderItem(
                        bulat.copy(
                            name = "Pempek kapal selam isi telur, udang, dan cuko ekstra",
                        ),
                        2,
                    ),
                ),
            ),
            StoreSettings(name = "Cemilin Pempek Samarinda", phone = "0812 5555 7777"),
        )
        assertNotNull(image)
        val pixels = image.pixels()
        val bounds = pixels.inkBounds()
        assertNotNull(bounds, "the page must contain ink")
        // Nothing is clipped: the rightmost glyph ends before the edge, and
        // the first line starts below the top padding.
        assertTrue(bounds.right < pixels.width - 2, "ink at ${bounds.right} of ${pixels.width}")
        assertTrue(bounds.left >= 2, "ink starts at ${bounds.left}")
        assertTrue(bounds.top >= 2, "ink starts at ${bounds.top}")
        assertTrue(bounds.bottom < pixels.height - 2)
    }

    @Test
    fun a_long_product_name_wraps_instead_of_widening_the_page() {
        // Same order shape, only the name differs, so the height difference
        // can only come from wrapping.
        val short = renderer.image(
            state(items = listOf(OrderItem(bulat, 1))),
            StoreSettings(),
        )
        val long = renderer.image(
            state(
                items = listOf(
                    OrderItem(
                        bulat.copy(
                            name = "Pempek kapal selam spesial isi telur dan udang " +
                                "dengan cuko ekstra pedas untuk keluarga",
                        ),
                        1,
                    ),
                ),
            ),
            StoreSettings(),
        )
        assertNotNull(short)
        assertNotNull(long)
        val shortPixels = short.pixels()
        val longPixels = long.pixels()
        // The separator wall, not the product name, fixes the page width; the
        // wrapped name adds lines instead of pixels.
        assertEquals(shortPixels.width, longPixels.width)
        assertTrue(longPixels.height > shortPixels.height)
    }

    @Test
    fun a_selected_logo_is_drawn_above_the_title() {
        val withLogo = renderer.image(
            state(),
            StoreSettings(name = "Cemilin", logo = solidPng(64, 32)),
        )
        val withoutLogo = renderer.image(state(), StoreSettings(name = "Cemilin"))
        assertNotNull(withLogo)
        assertNotNull(withoutLogo)
        assertTrue(withLogo.pixels().height > withoutLogo.pixels().height)
        // Hiding the logo keeps the saved bytes but must not draw them.
        val hidden = renderer.image(
            state(),
            StoreSettings(name = "Cemilin", logo = solidPng(64, 32), showLogo = false),
        )
        assertNotNull(hidden)
        assertEquals(withoutLogo.pixels().height, hidden.pixels().height)
    }

    @Test
    fun a_corrupt_logo_is_ignored_instead_of_failing_the_receipt() {
        val image = renderer.image(
            state(),
            StoreSettings(name = "Cemilin", logo = byteArrayOf(1, 2, 3, 4)),
        )
        assertNotNull(image, "a bad logo must not blank the receipt")
        assertTrue(image.pixels().hasDarkInk())
    }

    @Test
    fun write_creates_a_png_file_and_reports_failure_honestly() {
        val path = "${NSTemporaryDirectory()}struk-${NSUUID().UUIDString}.png"
        try {
            assertTrue(renderer.write(state(), StoreSettings(name = "Cemilin"), path))
            val size = (NSFileManager.defaultManager.attributesOfItemAtPath(path, error = null)
                ?.get("NSFileSize") as? Number)?.toLong() ?: 0L
            assertTrue(size > 1_000, "PNG must carry the whole page, got $size bytes")
            @OptIn(BetaInteropApi::class)
            val head = NSData.create(contentsOfFile = path)?.toByteArray()
            assertNotNull(head)
            // PNG signature; a text file would start with the receipt title.
            assertEquals(0x89.toByte(), head[0])
            assertEquals('P'.code.toByte(), head[1])

            val bad = "${NSTemporaryDirectory()}no-such-dir-${NSUUID().UUIDString}/x.png"
            assertTrue(!renderer.write(state(), StoreSettings(), bad))
        } finally {
            NSFileManager.defaultManager.removeItemAtPath(path, error = null)
        }
    }

    @Test
    fun an_empty_receipt_still_has_the_page_color() {
        val image = renderer.image(CreateOrderUiState(), StoreSettings())
        assertNotNull(image)
        val pixels = image.pixels()
        assertEquals(0xF8, pixels.at(1, 1) shr 16 and 0xFF)
    }

    private val renderer = IosReceiptRenderer()

    private fun state(items: List<OrderItem> = listOf(OrderItem(bulat, 2), OrderItem(cuko, 1))) =
        CreateOrderUiState(
            customer = CustomerInfo(name = "Ani", phone = "628111", dateText = "31 Des 2026 10:15"),
            selectedItems = items,
            paymentMethod = "Tunai",
        )

    /** A solid-color PNG of [width] x [height], used as the store logo. */
    @OptIn(ExperimentalForeignApi::class)
    private fun solidPng(width: Int, height: Int): ByteArray {
        val format = platform.UIKit.UIGraphicsImageRendererFormat.defaultFormat().apply {
            setScale(1.0)
            setOpaque(true)
        }
        val renderer = platform.UIKit.UIGraphicsImageRenderer(
            platform.CoreGraphics.CGSizeMake(width.toDouble(), height.toDouble()),
            format,
        )
        val image = renderer.imageWithActions {
            UIColor.colorWithRed(0.15, 0.55, 0.35, 1.0).setFill()
            platform.UIKit.UIRectFill(
                CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()),
            )
        }
        return platform.UIKit.UIImagePNGRepresentation(image)!!.toByteArray()
    }
}

/** Decoded RGBA pixels of a rendered receipt. */
private class Pixels(val width: Int, val height: Int, val rgba: IntArray) {

    fun at(x: Int, y: Int): Int = rgba[y * width + x]

    fun hasDarkInk(): Boolean = rgba.any(::isInk)

    /** Bounding box of every dark pixel; null when the page is blank. */
    fun inkBounds(): Bounds? {
        var left = width
        var right = -1
        var top = height
        var bottom = -1
        for (y in 0 until height) {
            for (x in 0 until width) {
                if (!isInk(at(x, y))) continue
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        return if (right < 0) null else Bounds(left, top, right, bottom)
    }

    /** Anything clearly darker than the paper counts as receipt ink. */
    private fun isInk(pixel: Int): Boolean {
        val r = pixel shr 16 and 0xFF
        val g = pixel shr 8 and 0xFF
        val b = pixel and 0xFF
        return (r + g + b) / 3 < 200
    }
}

/** Bounding box of the drawn ink, in pixels from the top-left corner. */
private data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int)

/**
 * Draws the UIImage into an RGBA bitmap so the test can read real pixels.
 *
 * `UIImage` has no pixel accessor, and `cgImage` may be backed by a format
 * the test cannot interpret, so the image is re-drawn into a context this
 * test owns.
 */
@OptIn(ExperimentalForeignApi::class)
private fun UIImage.pixels(): Pixels {
    val width = size.useContents { this.width }.toInt()
    val height = size.useContents { this.height }.toInt()
    val rowBytes = width * 4
    val raw = ByteArray(rowBytes * height).also { bytes ->
        bytes.usePinned { pinned ->
            val space = CGColorSpaceCreateDeviceRGB()
            val context = CGBitmapContextCreate(
                data = pinned.addressOf(0),
                width = width.toULong(),
                height = height.toULong(),
                bitsPerComponent = 8u,
                bytesPerRow = rowBytes.toULong(),
                space = space,
                bitmapInfo = CGImageAlphaInfo.kCGImageAlphaPremultipliedLast.value,
            )
            if (context != null) {
                CGContextDrawImage(
                    context,
                    CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()),
                    CGImage,
                )
            }
        }
    }
    val out = IntArray(width * height)
    for (index in out.indices) {
        val base = index * 4
        val r = raw[base].toInt() and 0xFF
        val g = raw[base + 1].toInt() and 0xFF
        val b = raw[base + 2].toInt() and 0xFF
        val a = raw[base + 3].toInt() and 0xFF
        out[index] = (a shl 24) or (r shl 16) or (g shl 8) or b
    }
    return Pixels(width, height, out)
}
