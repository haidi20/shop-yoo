package id.warung.monitor.feature.order.data

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSData
import platform.Foundation.NSItemProvider
import platform.UIKit.UIColor
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.UIImage
import platform.UIKit.UIImagePNGRepresentation
import platform.UIKit.UIRectFill
import platform.UniformTypeIdentifiers.UTTypeImage

/**
 * Turns a picked photo into the small PNG stored in Room.
 *
 * The logo is drawn at most 120 px wide on the receipt, so the image is
 * re-drawn at [MAX_EDGE_PX] instead of stored as shot: a 12 MP camera photo
 * becomes a few kilobytes, and every settings emission does not re-read a
 * multi-megabyte BLOB. Drawing through `UIGraphicsImageRenderer` also applies
 * the image orientation, so an EXIF-rotated camera photo lands upright.
 */
@OptIn(ExperimentalForeignApi::class)
internal object IosLogoImage {

    /** Longest edge kept in the database; matches the Android picker. */
    const val MAX_EDGE_PX = 480

    /** Hard cap after compression; anything larger is rejected. */
    const val MAX_BYTES = 512 * 1024

    /** Decodes [data] and returns a downscaled PNG, or null when unreadable. */
    fun png(data: NSData?): ByteArray? {
        val image = data?.let { UIImage.imageWithData(it) } ?: return null
        return png(image)
    }

    /** Downscales [image] and encodes it as PNG; null when the sizes fail. */
    fun png(image: UIImage): ByteArray? = runCatching {
        val scaled = downscale(image)
        val encoded = UIImagePNGRepresentation(scaled)
        val bytes = encoded?.toByteArray()
        bytes?.takeIf { it.size <= MAX_BYTES }
    }.getOrNull()

    /**
     * Redraws [image] so its long edge is at most [MAX_EDGE_PX].
     *
     * An image already small enough is returned unchanged; otherwise the
     * renderer draws it into a smaller page, which also bakes the orientation
     * into the pixels.
     */
    private fun downscale(image: UIImage): UIImage {
        val size = image.size.useContents { width to height }
        val longest = maxOf(size.first, size.second)
        if (longest <= MAX_EDGE_PX || longest <= 0.0) return image
        val ratio = MAX_EDGE_PX / longest
        val width = (size.first * ratio).coerceAtLeast(1.0)
        val height = (size.second * ratio).coerceAtLeast(1.0)
        val format = UIGraphicsImageRendererFormat.defaultFormat().apply {
            setScale(1.0)
            setOpaque(true)
        }
        val renderer = UIGraphicsImageRenderer(
            size = platform.CoreGraphics.CGSizeMake(width, height),
            format = format,
        )
        return renderer.imageWithActions {
            // A transparent logo would show the receipt paper through it, so
            // the page is filled white first; the stored PNG is opaque.
            UIColor.whiteColor.setFill()
            UIRectFill(CGRectMake(0.0, 0.0, width, height))
            image.drawInRect(CGRectMake(0.0, 0.0, width, height))
        }
    }
}

/**
 * Loads the image bytes a `PHPickerResult` carries.
 *
 * The picker hands an `NSItemProvider` instead of a URL, so the bytes are
 * requested as `public.image`; the completion runs off the main thread and
 * hops back to it before touching UIKit.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun NSItemProvider.loadImageData(onResult: (NSData?) -> Unit) {
    loadDataRepresentationForTypeIdentifier(UTTypeImage.identifier) { data, _ ->
        onResult(data)
    }
}

/** Runs [block] on the main queue; UIKit drawing is main-thread only. */
@OptIn(ExperimentalForeignApi::class)
internal fun dispatchOnMain(block: () -> Unit) {
    platform.darwin.dispatch_async(platform.darwin.dispatch_get_main_queue(), block)
}
