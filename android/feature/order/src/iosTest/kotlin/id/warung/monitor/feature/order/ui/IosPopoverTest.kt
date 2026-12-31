package id.warung.monitor.feature.order.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.objcPtr
import kotlinx.cinterop.useContents
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSURL
import platform.UIKit.UIActivityViewController
import platform.UIKit.UIPopoverArrowDirectionAny
import platform.UIKit.UIPopoverPresentationController
import platform.UIKit.UIView
import platform.UIKit.UIViewController
import platform.UIKit.popoverPresentationController

/**
 * The iPad anchor for share sheets.
 *
 * `TARGETED_DEVICE_FAMILY` ships the app to iPad, where an activity sheet is a
 * popover and UIKit throws "UIPopoverPresentationController should have a
 * non-nil sourceView or barButtonItem" when no anchor is set. Presenting needs
 * a key window, so the tests stop at the anchor and check every field UIKit
 * reads instead of driving a real presentation.
 */
@OptIn(ExperimentalForeignApi::class)
class IosPopoverTest {

    @Test
    fun anchoring_fills_the_view_rect_and_arrow_direction() {
        val source = UIView(frame = CGRectMake(0.0, 0.0, 200.0, 100.0))
        val sheet = UIActivityViewController(
            activityItems = listOf(NSURL.fileURLWithPath("/tmp/struk.txt")),
            applicationActivities = null,
        )
        val popover: UIPopoverPresentationController = assertNotNull(
            sheet.popoverPresentationController,
            "UIKit always exposes the popover controller before presentation",
        )

        anchorPopover(popover, source)

        val anchored: UIView? = popover.sourceView
        assertTrue(
            anchored != null && anchored.objcPtr() == source.objcPtr(),
            "the anchor view must be the one on screen",
        )
        popover.sourceRect.useContents {
            // Centre of the view, zero-sized: a point, not the whole view.
            assertEquals(100.0, origin.x)
            assertEquals(50.0, origin.y)
            assertEquals(0.0, size.width)
            assertEquals(0.0, size.height)
        }
        assertEquals(UIPopoverArrowDirectionAny, popover.permittedArrowDirections)
    }

    @Test
    fun anchor_sheet_points_the_popover_at_the_controller_view() {
        val root = UIViewController()
        val rootView = UIView(frame = CGRectMake(0.0, 0.0, 390.0, 844.0))
        root.view = rootView
        val sheet = UIActivityViewController(
            activityItems = listOf(NSURL.fileURLWithPath("/tmp/struk.txt")),
            applicationActivities = null,
        )

        root.anchorSheet(sheet)

        val popover = assertNotNull(sheet.popoverPresentationController)
        assertTrue(
            popover.sourceView?.objcPtr() == rootView.objcPtr(),
            "anchorSheet must use the presenting controller's own view",
        )
        popover.sourceRect.useContents {
            assertEquals(195.0, origin.x)
            assertEquals(422.0, origin.y)
        }
    }
}
