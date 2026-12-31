package id.warung.monitor.feature.order.ui

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Arithmetic behind the iOS toast.
 *
 * Presenting a view needs a window, so the test covers the layout contract:
 * the bubble is centred, stays on screen, and wraps instead of overflowing
 * when the message is longer than the phone is wide.
 */
class IosToastLayoutTest {

    @Test
    fun short_message_is_centred_and_lifted_above_the_bottom_edge() {
        val layout = toastLayout(
            containerWidth = 390.0,
            containerHeight = 844.0,
            textWidth = 120.0,
            textHeight = 18.0,
        )

        // 120 + 2*16 wide, 18 + 2*10 tall; centred: (390 - 152) / 2 = 119.
        assertEquals(119.0, layout.x)
        assertEquals(152.0, layout.width)
        assertEquals(38.0, layout.height)
        // 844 - 38 - 72 = 734.
        assertEquals(734.0, layout.y)
    }

    @Test
    fun a_long_message_is_capped_instead_of_spilling_over_the_edges() {
        val layout = toastLayout(
            containerWidth = 320.0,
            containerHeight = 568.0,
            textWidth = 900.0,
            textHeight = 18.0,
        )

        assertEquals(320.0 - 48.0, layout.width)
        assertEquals(24.0, layout.x)
        assertTrue(layout.x + layout.width <= 320.0)
    }

    @Test
    fun a_tiny_container_still_produces_a_visible_origin() {
        val layout = toastLayout(
            containerWidth = 40.0,
            containerHeight = 40.0,
            textWidth = 300.0,
            textHeight = 18.0,
        )

        assertTrue(layout.x >= 0.0, "x must not go negative")
        assertTrue(layout.y >= 0.0, "y must not go negative")
        assertTrue(layout.width >= 0.0)
        assertEquals(0.0, layout.y)
    }
}
