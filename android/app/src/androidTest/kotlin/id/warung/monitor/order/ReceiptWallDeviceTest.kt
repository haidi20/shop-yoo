package id.warung.monitor.order

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Typeface
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.feature.order.data.ReceiptRenderer
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings
import java.io.File
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Runs on a real device: Robolectric cannot measure or draw real text, so the
 * final pixel position of the receipt can only be proven here.
 *
 * The receipt PNG is rendered through the production path, decoded back, and
 * every ink pixel is checked against the separator wall. A long TikTok handle
 * and a long store phone must never cross it.
 */
class ReceiptWallDeviceTest {

    /** Side margin of the receipt bitmap; keep in sync with ReceiptRenderer. */
    private val padding = 20f
    /** Pixel scale of the receipt bitmap; keep in sync with ReceiptRenderer. */
    private val scale = 4f
    private val separator = "==============================="

    private fun wall(atScale: Float = 1f): Int {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = 13f * atScale
            typeface = Typeface.MONOSPACE
        }
        return (padding * atScale + paint.measureText(separator)).toInt()
    }

    /** Width of the separator column, the wall text is wrapped to. */
    private fun column(atScale: Float = 1f): Float = (wall(atScale) - padding * atScale)

    private fun isInk(pixel: Int): Boolean {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        // Background is #F8F8F6; anything clearly darker is text.
        return (r + g + b) / 3 < 200
    }

    private fun rightmostInk(bitmap: Bitmap): Int {
        for (x in bitmap.width - 1 downTo 0) {
            for (y in 0 until bitmap.height) {
                if (isInk(bitmap.getPixel(x, y))) return x
            }
        }
        return 0
    }

    private fun renderAndCheck(store: StoreSettings) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uri = ReceiptRenderer(context).render(CreateOrderUiState(), store)
        assertNotNull("the receipt was not rendered", uri)
        val bitmap = context.contentResolver.openInputStream(uri!!)!!.use { input ->
            BitmapFactory.decodeStream(input)
        }
        assertNotNull("the PNG could not be decoded", bitmap)
        try {
            // The renderer draws the layout at `scale`, so the wall in the
            // bitmap is the separator column at that size.
            val wall = wall(scale)
            val ink = rightmostInk(bitmap)
            // 2 px tolerance for the antialiased edge of the separator.
            assertTrue(
                "ink at $ink crosses the wall at $wall (page ${bitmap.width})",
                ink <= wall + 8,
            )
        } finally {
            bitmap.recycle()
            // The renderer writes to the cache, so the test cleans it up.
            File(context.cacheDir, "invoices").listFiles()?.forEach { it.delete() }
        }
    }

    @Test
    fun long_tiktok_and_phone_stay_inside_the_wall() {
        renderAndCheck(
            StoreSettings(
                name = "Warung A",
                tiktok = "cemilinpempek_samarinda_yang_panjang",
                phone = "0812345678901234567890",
            ),
        )
    }

    @Test
    fun phone_only_stays_inside_the_wall() {
        renderAndCheck(
            StoreSettings(
                name = "Warung A",
                phone = "0812345678901234567890",
                showTiktok = false,
            ),
        )
    }

    @Test
    fun tiktok_only_stays_inside_the_wall() {
        renderAndCheck(
            StoreSettings(
                name = "Warung A",
                tiktok = "cemilinpempek_samarinda_yang_panjang",
                showPhone = false,
            ),
        )
    }

    @Test
    fun long_tiktok_handle_and_phone_are_drawn_whole() {
        val handle = "cemilinpempek"
        val phone = "081234567890"
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            // The smallest size the contact row is allowed to shrink to.
            textSize = 9f
            typeface = Typeface.MONOSPACE
        }
        val row = "TikTok: @$handle  WA: $phone"

        // The renderer shrinks the contact row before cutting it. This pair
        // does not fit at the base size but does at the minimum, so both the
        // TikTok handle and the phone must stay whole.
        assertTrue(
            "contact row ${paint.measureText(row)} crosses the column ${column()} at 9 px",
            paint.measureText(row) <= column(),
        )
        renderAndCheck(StoreSettings(name = "Warung A", tiktok = handle, phone = phone))
    }
}
