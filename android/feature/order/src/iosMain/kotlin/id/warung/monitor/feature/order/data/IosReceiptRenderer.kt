package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.buildOrderText
import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readBytes
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import platform.CoreGraphics.CGPointMake
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSAttributedString
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Foundation.dataWithBytes
import platform.Foundation.writeToFile
import platform.UIKit.NSFontAttributeName
import platform.UIKit.NSForegroundColorAttributeName
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UIFontWeightBold
import platform.UIKit.UIFontWeightRegular
import platform.UIKit.UIImage
import platform.UIKit.UIImagePNGRepresentation
import platform.UIKit.UIRectFill
import platform.UIKit.UIGraphicsImageRenderer
import platform.UIKit.UIGraphicsImageRendererFormat
import platform.UIKit.drawAtPoint
import platform.UIKit.size

/**
 * Draws the receipt into a PNG for the iOS share sheet.
 *
 * The layout is the one Android draws: `ReceiptLayout.kt` decides where a name
 * wraps, where the store contact row is cut, and how tall the page is, so both
 * platforms produce the same receipt. Only measuring and drawing differ
 * (`NSString`/`UIFont` here, `Paint` on Android); the numbers come from
 * [ReceiptSpec].
 *
 * The page is light on purpose (thermal receipt look) even in dark mode, so
 * the customer receives a readable invoice in WhatsApp.
 */
@OptIn(ExperimentalForeignApi::class)
internal class IosReceiptRenderer {

    /** Renders the receipt and writes it to [path]; false on any failure. */
    fun write(state: CreateOrderUiState, store: StoreSettings, path: String): Boolean {
        val data = png(state, store) ?: return false
        return data.writeToFile(path, atomically = true)
    }

    /** Renders the receipt and offers the image for tests and screenshots. */
    fun image(state: CreateOrderUiState, store: StoreSettings): UIImage? =
        runCatching { renderImage(state, store) }.getOrNull()

    /** Renders the receipt to PNG bytes; null when Core Graphics cannot. */
    fun png(state: CreateOrderUiState, store: StoreSettings): NSData? {
        val image = image(state, store) ?: return null
        return UIImagePNGRepresentation(image)
    }

    private fun renderImage(state: CreateOrderUiState, store: StoreSettings): UIImage {
        val scale = ReceiptSpec.SCALE
        val padding = ReceiptSpec.PADDING * scale
        val lineHeight = ReceiptSpec.LINE_HEIGHT * scale
        val textSize = (ReceiptSpec.TEXT_SIZE * scale).toDouble()
        val contactTextSize = (ReceiptSpec.CONTACT_TEXT_SIZE * scale).toDouble()

        // buildOrderText wraps the totals in `*`; the renderer draws them bold
        // by position instead, so the markers must not reach the page.
        val lines = buildOrderText(state, store).replace("*", "").lines()
            .dropWhile { it.isBlank() }
            .dropLastWhile { it.isEmpty() }

        val regular = UIFont.monospacedSystemFontOfSize(textSize, UIFontWeightRegular)
        val bold = UIFont.monospacedSystemFontOfSize(textSize, UIFontWeightBold)
        val contact = UIFont.monospacedSystemFontOfSize(contactTextSize, UIFontWeightRegular)
        val ink = UIColor.colorWithRed(0x1A / 255.0, 0x1A / 255.0, 0x1A / 255.0, 1.0)
        val paper = UIColor.colorWithRed(0xF8 / 255.0, 0xF8 / 255.0, 0xF6 / 255.0, 1.0)

        val measureRegular: (String) -> Float = { text -> text.width(regular, ink) }
        val measureContact: (String) -> Float = { text -> text.width(contact, ink) }

        // The separator lines define the receipt column, so no line may pass
        // their right end; a long name wraps instead of widening the photo.
        val wall = receiptWall(
            lines = lines,
            maxWidth = ReceiptSpec.MAX_WIDTH * scale - padding * 2,
            measure = measureRegular,
        )
        // The contact row never wraps: splitting it would put TikTok and the
        // store phone on separate lines. A product name (the line above its
        // qty line) is bold, and the flag rides along when the name wraps.
        val wrapped = lines.flatMapIndexed { index, line ->
            val heading = isItemHeading(lines, index)
            val pieces =
                if (isStoreContact(line)) listOf(line) else wrapLine(line, wall, measureRegular)
            pieces.map { piece -> piece to heading }
        }
        val firstLine = lines.firstOrNull().orEmpty()
        val hasTitle = firstLine.isNotEmpty() &&
            firstLine.any { it != '=' && it != '-' } &&
            !isStoreContact(firstLine)
        val titleLineCount = if (hasTitle) wrapLine(firstLine, wall, measureRegular).size else 0

        // The page is exactly the content plus equal side margins, so the
        // receipt is symmetric instead of left-aligned inside a fixed page.
        val contentWidth = wrapped.maxOfOrNull { (line, _) ->
            if (isStoreContact(line)) {
                measureContact(line).coerceAtMost(wall)
            } else {
                measureRegular(line)
            }
        } ?: 0f
        val width = (contentWidth + padding * 2).toInt().coerceAtLeast(1)

        // The logo sits above the title, centered and capped so a square or
        // wide image never pushes the text off the page. iOS only reads the
        // logo here; picking one stays a Tahap 5 item.
        val logo = if (store.showsLogoOnReceipt) decode(store.logo) else null
        val logoRatio = logo?.let { image ->
            val size = image.size.useContents { width to height }
            minOf(
                (width - padding * 2) / size.first.toFloat(),
                ReceiptSpec.MAX_LOGO_HEIGHT * scale / size.second.toFloat(),
                1f,
            )
        }
        val logoWidth = logo?.let { image ->
            (image.size.useContents { width }.toFloat() * (logoRatio ?: 1f)).toInt()
        } ?: 0
        val logoHeight = logo?.let { image ->
            (image.size.useContents { height }.toFloat() * (logoRatio ?: 1f)).toInt()
        } ?: 0
        val logoBlock = if (logo != null) logoHeight + ReceiptSpec.LOGO_GAP * scale else 0f

        // `receiptHeight` uses the Android sign convention: ascent negative,
        // descent positive. UIKit reports ascender positive and descender
        // negative, so both are flipped here.
        val ascent = -regular.ascender.toFloat()
        val descent = -regular.descender.toFloat()
        val height = receiptHeight(
            lineCount = wrapped.size,
            logoBlock = logoBlock,
            ascent = ascent,
            descent = descent,
            lineHeight = lineHeight,
            topPadding = ReceiptSpec.TOP_PADDING * scale,
            bottomPadding = ReceiptSpec.BOTTOM_PADDING * scale,
        )

        // Scale 1 keeps one layout unit equal to one PNG pixel, mirroring the
        // Android bitmap; the font sizes already carry [ReceiptSpec.SCALE].
        val format = UIGraphicsImageRendererFormat.defaultFormat().apply {
            setScale(1.0)
            setOpaque(true)
        }
        val renderer = UIGraphicsImageRenderer(
            size = CGSizeMake(width.toDouble(), height.toDouble()),
            format = format,
        )
        val image = renderer.imageWithActions {
            paper.setFill()
            UIRectFill(CGRectMake(0.0, 0.0, width.toDouble(), height.toDouble()))

            var y = ReceiptSpec.TOP_PADDING * scale
            if (logo != null) {
                val left = (width - logoWidth) / 2f
                logo.drawInRect(
                    CGRectMake(
                        x = left.toDouble(),
                        y = y.toDouble(),
                        width = logoWidth.toDouble(),
                        height = logoHeight.toDouble(),
                    ),
                )
                y += logoBlock
            }
            wrapped.forEachIndexed { index, (line, heading) ->
                val title = index < titleLineCount
                if (isStoreContact(line)) {
                    drawContactRow(
                        line = line,
                        ink = ink,
                        wall = wall,
                        padding = padding,
                        pageWidth = width,
                        top = y,
                        textSize = contactTextSize,
                    )
                } else {
                    val font = if (title || heading || line.startsWith("Total Harga")) {
                        bold
                    } else {
                        regular
                    }
                    val x = if (title || line.startsWith(THANK_YOU)) {
                        (width - line.width(font, ink)) / 2f
                    } else {
                        padding
                    }
                    line.draw(font, ink, x, y)
                }
                y += lineHeight
            }
        }
        return image
    }

    /**
     * Draws TikTok on the left and the store phone on the right wall.
     *
     * The row shrinks a step before any text is cut, and the phone is placed
     * from the right edge, mirroring the Android renderer.
     */
    private fun drawContactRow(
        line: String,
        ink: UIColor,
        wall: Float,
        padding: Float,
        pageWidth: Int,
        top: Float,
        textSize: Double,
    ) {
        val (leftRaw, phone) = splitContactRow(line)
        val base = textSize.toFloat()
        val min = (ReceiptSpec.MIN_CONTACT_TEXT_SIZE * ReceiptSpec.SCALE)
        val gap = ReceiptSpec.CONTACT_GAP * ReceiptSpec.SCALE
        val rowGap = if (leftRaw.isEmpty() || phone.isEmpty()) 0f else gap
        val baseFont = UIFont.monospacedSystemFontOfSize(textSize, UIFontWeightRegular)
        val size = contactTextSize(
            tiktok = leftRaw,
            phone = phone,
            wall = wall,
            gap = rowGap,
            measure = { text -> text.width(baseFont, ink) },
            base = base,
            min = min,
        )
        val font = UIFont.monospacedSystemFontOfSize(size.toDouble(), UIFontWeightRegular)
        val measure: (String) -> Float = { text -> text.width(font, ink) }
        val (left, right) = storeContactColumns(leftRaw, phone, wall, rowGap, measure)
        if (left.isNotEmpty()) left.draw(font, ink, padding, top)
        if (right.isNotEmpty()) {
            val x = storeContactX(
                left = left,
                right = right,
                wall = wall,
                gap = rowGap,
                padding = padding,
                pageWidth = pageWidth,
                measure = measure,
            )
            right.draw(font, ink, x.coerceAtLeast(padding), top)
        }
    }

    /** Decodes the stored logo PNG; null when the bytes are not an image. */
    private fun decode(bytes: ByteArray?): UIImage? {
        val data = bytes?.takeIf { it.isNotEmpty() }?.toNSData() ?: return null
        return UIImage.imageWithData(data)
    }
}

/**
 * Wraps this text in the font/color pair used for measuring and drawing.
 *
 * An attributed string instead of `String as NSString`: Kotlin/Native cannot
 * cast a Kotlin string to an Objective-C string (the compiler says the cast
 * can never succeed), while `NSAttributedString.create` is a clean factory.
 */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
private fun String.asAttributed(font: UIFont, ink: UIColor): NSAttributedString =
    NSAttributedString.create(
        string = this,
        attributes = mapOf(
            NSFontAttributeName to font,
            NSForegroundColorAttributeName to ink,
        ),
    )

/** Width of this text at [font], in layout units. */
@OptIn(ExperimentalForeignApi::class)
private fun String.width(font: UIFont, ink: UIColor): Float =
    asAttributed(font, ink).size().useContents { width.toFloat() }

/** Draws this text with its top-left corner at ([x], [y]). */
@OptIn(ExperimentalForeignApi::class)
private fun String.draw(font: UIFont, ink: UIColor, x: Float, y: Float) {
    asAttributed(font, ink).drawAtPoint(CGPointMake(x.toDouble(), y.toDouble()))
}

/** Copies the bytes into an `NSData`; the array may not outlive the call. */
@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.toNSData(): NSData = usePinned { pinned ->
    NSData.dataWithBytes(
        bytes = pinned.addressOf(0),
        length = size.toULong(),
    )
}

/** Reads the rendered PNG bytes back for tests. */
@OptIn(ExperimentalForeignApi::class)
internal fun NSData.toByteArray(): ByteArray {
    val length = length.toInt()
    if (length == 0) return ByteArray(0)
    val source = bytes ?: return ByteArray(0)
    return source.reinterpret<ByteVar>().readBytes(length)
}
