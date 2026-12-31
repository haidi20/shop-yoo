package id.warung.monitor.feature.order.ui

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.CoreGraphics.CGSizeMake
import platform.UIKit.NSTextAlignmentCenter
import platform.UIKit.UIColor
import platform.UIKit.UIFont
import platform.UIKit.UILabel
import platform.UIKit.UIView
import platform.UIKit.UIViewAnimationOptionAllowUserInteraction
import platform.UIKit.UIViewController

/**
 * Placement of a toast inside a container, in points.
 *
 * Split from UIKit so the arithmetic is testable: a headless test cannot
 * present a view, but it can check that the bubble stays inside the screen.
 */
internal data class ToastLayout(
    val x: Double,
    val y: Double,
    val width: Double,
    val height: Double,
)

/**
 * Centres a toast horizontally and keeps it above the bottom edge.
 *
 * [textWidth] is what the text measures on one line; anything wider than the
 * container minus the margins is wrapped, so the layout is capped instead of
 * spilling over the edges.
 */
internal fun toastLayout(
    containerWidth: Double,
    containerHeight: Double,
    textWidth: Double,
    textHeight: Double,
    horizontalMargin: Double = 24.0,
    bottomInset: Double = 72.0,
    paddingX: Double = 16.0,
    paddingY: Double = 10.0,
): ToastLayout {
    val maxBubbleWidth = (containerWidth - horizontalMargin * 2).coerceAtLeast(0.0)
    val width = (textWidth + paddingX * 2).coerceAtMost(maxBubbleWidth)
    val height = textHeight + paddingY * 2
    val x = ((containerWidth - width) / 2).coerceAtLeast(0.0)
    val y = (containerHeight - height - bottomInset).coerceAtLeast(0.0)
    return ToastLayout(x = x, y = y, width = width, height = height)
}

/**
 * Shows `message` as a transient bubble over `controller`, like Android's
 * Toast.
 *
 * `showMessage` is feedback ("Pesanan disimpan"), not a question: an alert
 * would block the cashier until "Mengerti" is tapped and would keep the last
 * success message on screen while they type the next order. Errors that need a
 * decision still use [IosOrderPlatformUi]'s alert.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun showToast(message: String, controller: UIViewController) {
    val container = controller.view
    val (containerWidth, containerHeight) = container.bounds.useContents {
        size.width to size.height
    }
    if (containerWidth <= 0.0 || containerHeight <= 0.0) return

    val label = UILabel()
    label.text = message
    label.font = UIFont.systemFontOfSize(15.0)
    label.textColor = UIColor.whiteColor
    label.textAlignment = NSTextAlignmentCenter
    label.setNumberOfLines(0)
    val measured = label.sizeThatFits(
        CGSizeMake((containerWidth - 80.0).coerceAtLeast(40.0), 10_000.0),
    ).useContents { width to height }

    val layout = toastLayout(
        containerWidth = containerWidth,
        containerHeight = containerHeight,
        textWidth = measured.first,
        textHeight = measured.second,
    )

    val bubble = UIView(frame = CGRectMake(layout.x, layout.y, layout.width, layout.height))
    bubble.backgroundColor = UIColor.colorWithWhite(0.1, alpha = 0.92)
    bubble.layer.setCornerRadius(12.0)
    bubble.clipsToBounds = true
    // Feedback must never swallow a tap meant for the form underneath.
    bubble.setUserInteractionEnabled(false)
    bubble.setAlpha(0.0)

    label.setFrame(CGRectMake(0.0, 0.0, layout.width, layout.height))
    bubble.addSubview(label)
    container.addSubview(bubble)

    UIView.animateWithDuration(
        duration = 0.18,
        animations = { bubble.setAlpha(1.0) },
        completion = null,
    )
    // The delay lives in the animation call so no timer has to be retained
    // and cancelled when the screen goes away first.
    UIView.animateWithDuration(
        duration = 0.25,
        delay = 1.8,
        options = UIViewAnimationOptionAllowUserInteraction,
        animations = { bubble.setAlpha(0.0) },
        completion = { _ -> bubble.removeFromSuperview() },
    )
}
