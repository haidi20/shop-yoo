package id.warung.monitor.feature.order.ui

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIPopoverArrowDirectionAny
import platform.UIKit.UIPopoverPresentationController
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController

/**
 * Gives an iPad popover a place to point at.
 *
 * On iPad every `UIActivityViewController` is presented as a popover, and a
 * popover without a `sourceView`/`sourceRect` (or a bar button item) is a
 * runtime exception, not an empty bubble. On iPhone the same call is a no-op
 * because `popoverPresentationController` is null. `TARGETED_DEVICE_FAMILY`
 * includes iPad, so both share paths must anchor.
 *
 * The anchor is the centre of the presenting view with an empty rect: the
 * sheet still appears next to the button the cashier tapped closely enough,
 * and no layout measurement is needed here.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun anchorPopover(popover: UIPopoverPresentationController, source: UIView) {
    popover.sourceView = source
    val (width, height) = source.bounds.useContents { size.width to size.height }
    popover.sourceRect = CGRectMake(width / 2, height / 2, 0.0, 0.0)
    popover.permittedArrowDirections = UIPopoverArrowDirectionAny
}

/**
 * Anchors `sheet` on the controller's view before UIKit presents it.
 *
 * Split from [presentSheet] so the anchor can be asserted without driving a
 * real presentation, which needs a window and would fail in a unit test.
 */
@OptIn(ExperimentalForeignApi::class)
internal fun UIViewController.anchorSheet(sheet: UIActivityViewController) {
    sheet.popoverPresentationController?.let { popover ->
        anchorPopover(popover, view)
    }
}

/** Presents `sheet` on `controller`, anchored when iPad asks for a popover. */
@OptIn(ExperimentalForeignApi::class)
internal fun UIViewController.presentSheet(sheet: UIActivityViewController) {
    anchorSheet(sheet)
    presentViewController(sheet, animated = true, completion = null)
}
