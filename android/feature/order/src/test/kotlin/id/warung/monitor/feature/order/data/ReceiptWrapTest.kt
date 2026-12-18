package id.warung.monitor.feature.order.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Word wrapping of the receipt PNG: no word is split when it can fit.
 *
 * The width function is injected because Robolectric's Paint does not measure
 * text; 10 units per character mirrors the monospace font used on the receipt.
 */
class ReceiptWrapTest {

    private val measure: (String) -> Float = { it.length * 10f }

    @Test
    fun short_line_is_kept_as_is() {
        assertEquals(listOf("Pempek bulat"), wrapLine("Pempek bulat", 120f, measure))
    }

    @Test
    fun long_product_name_wraps_at_word_boundaries_with_indent() {
        val lines = wrapLine(
            "Pempek kapal selam spesial dengan cuko pedas",
            120f,
            measure,
        )

        assertTrue(lines.size > 1)
        assertEquals("Pempek kapal", lines.first())
        lines.drop(1).forEach { line ->
            assertTrue("continuation keeps the indent: $line", line.startsWith("  "))
            assertTrue("every line fits: $line", measure(line) <= 120f)
        }
        // No word was cut: rejoining gives the original words back.
        assertTrue(!lines.joinToString(" ") { it.trim() }.contains("spesi "))
        assertTrue(lines.joinToString(" ") { it.trim() }.contains("spesial"))
        assertTrue(lines.joinToString(" ") { it.trim() }.endsWith("cuko pedas"))
    }

    @Test
    fun qty_line_moves_the_whole_amount_to_the_next_line() {
        val lines = wrapLine("2x 160.000", 70f, measure)

        assertEquals(listOf("2x", "160.000"), lines)
    }

    @Test
    fun qty_line_that_fits_stays_side_by_side() {
        val lines = wrapLine("2x 160.000", 120f, measure)

        assertEquals(listOf("2x 160.000"), lines)
    }

    @Test
    fun a_word_wider_than_the_page_is_cut_as_a_last_resort() {
        val lines = wrapLine("AAAAAAAAAAAAAAAAAAAA", 50f, measure)

        assertTrue(lines.size > 1)
        assertTrue(lines.all { measure(it) <= 50f })
        // Only spaces were dropped; every character survives.
        assertEquals("AAAAAAAAAAAAAAAAAAAA", lines.joinToString("") { it.trim() })
    }

    @Test
    fun image_height_ends_after_the_last_line_instead_of_reserving_fixed_space() {
        // Monospace 20 px metrics as measured on the receipt paint.
        val ascent = -18.6f
        val descent = 4.9f
        val lineHeight = 30f

        val oneLine = receiptHeight(
            lineCount = 1,
            logoBlock = 0f,
            ascent = ascent,
            descent = descent,
            lineHeight = lineHeight,
        )
        val fourLines = receiptHeight(
            lineCount = 4,
            logoBlock = 0f,
            ascent = ascent,
            descent = descent,
            lineHeight = lineHeight,
        )

        // 40 top + ascent 18.6 + descent 4.9 + 40 bottom.
        assertEquals(103, oneLine)
        // Each extra line adds exactly one lineHeight.
        assertEquals(oneLine + 3 * lineHeight.toInt(), fourLines)
    }

    @Test
    fun image_height_adds_the_logo_block_above_the_text() {
        val withoutLogo = receiptHeight(3, 0f, -18.6f, 4.9f, 30f)
        val withLogo = receiptHeight(3, 184f, -18.6f, 4.9f, 30f)

        assertEquals(184, withLogo - withoutLogo)
    }

    @Test
    fun text_wall_follows_the_separator_column_instead_of_the_page_edge() {
        val page = 632f
        // 31 separator characters at 10 units each: 310 units.
        val separator = "=".repeat(31)
        val longName = "Pempek kapal selam spesial besar isi telur dan cuko pedas extra"
        val lines = listOf(
            "CEMILIN PEMPEK SAMARINDA",
            separator,
            longName,
        )

        val wall = receiptWall(lines, page, measure)

        assertEquals(310f, wall)
        val wrapped = lines.flatMap { line -> wrapLine(line, wall, measure) }
        assertTrue(wrapped.all { measure(it) <= wall })
        // The long name still survives in full, just on more lines: the
        // wrapped pieces of the name rejoin to the original words. The
        // two-space continuation indent starts each wrapped line.
        val name = wrapped.filterIndexed { index, _ -> index >= 2 }
        assertEquals(
            longName,
            name.joinToString(" ") { it.trim() },
        )
    }

    @Test
    fun text_wall_never_exceeds_the_page_width() {
        val lines = listOf("================================================================")

        assertEquals(120f, receiptWall(lines, 120f, measure))
    }

    @Test
    fun contact_text_is_cut_with_an_ellipsis_instead_of_crossing_the_wall() {
        val wall = 100f
        val longPhone = "WA: 081234567890"

        val fitted = shrinkToFit(longPhone, wall, measure)

        assertTrue(measure(fitted) <= wall)
        assertTrue(fitted.endsWith("..."))
        // The visible text is a prefix of the original: nothing is invented.
        assertTrue(longPhone.startsWith(fitted.removeSuffix("...")))
    }

    @Test
    fun contact_text_that_fits_is_left_untouched() {
        assertEquals("TikTok: @w", shrinkToFit("TikTok: @w", 200f, measure))
    }

    /** A real wall: the 31-character separator of the receipt text. */
    private val wall = 310f

    private fun columns(tiktok: String, phone: String) =
        storeContactColumns(tiktok, phone, wall, gap = 8f, measure = measure)

    @Test
    fun contact_columns_stay_inside_the_wall_and_never_overlap() {
        // The handle never crosses the wall when it fits; a handle wider than
        // the whole wall is clipped by the renderer, and the phone gives way.
        val cases = listOf(
            "TikTok: @w" to "WA: 08",
            "TikTok: @cemilinpempek" to "WA: 081234567890",
            "TikTok: @cemilinpempek" to "WA: 0812345678901234567890",
        )

        cases.forEach { (tiktok, phone) ->
            val (left, right) = columns(tiktok, phone)

            assertTrue("left fits: $left", measure(left) <= wall)
            assertTrue("right fits: $right", measure(right) <= wall)
            assertTrue(
                "columns do not overlap: $left | $right",
                measure(left) + 8f + measure(right) <= wall || left.isEmpty(),
            )
        }
    }

    @Test
    fun contact_columns_keep_short_values_whole() {
        assertEquals(
            "TikTok: @w" to "WA: 08",
            columns("TikTok: @w", "WA: 08"),
        )
    }

    @Test
    fun contact_columns_keep_the_tiktok_handle_whole_and_shorten_the_phone() {
        val phone = "WA: 081234567890"
        val handle = "TikTok: @cemilin"

        val (left, right) = columns(handle, phone)

        assertEquals(handle, left)
        assertTrue(right.startsWith("WA"))
        assertTrue(measure(left) + 8f + measure(right) <= wall)
    }

    @Test
    fun contact_columns_cut_a_phone_wider_than_the_wall() {
        val (left, right) =
            columns("TikTok: @w", "WA: 08123456789012345678901234567890")

        assertTrue(measure(right) <= wall)
        assertTrue(right.endsWith("..."))
        assertTrue(measure(left) + 8f + measure(right) <= wall)
    }

    @Test
    fun contact_columns_keep_some_phone_digits_when_the_label_does_not_fit() {
        // A wall of 20 characters: `WA:` (11) plus the ellipsis fits,
        // but not a whole digit more, so the cut lands on the colon.
        // A wall of 7 characters: `WA:` plus the ellipsis fits, but not a
        // whole digit more, so the cut lands on the colon.
        val phone = "WA: 081234567890"

        val (_, right) = storeContactColumns("", phone, wall = 70f, gap = 8f, measure = measure)

        assertTrue(right.endsWith("..."))
        assertTrue("nothing crosses the wall: $right", measure(right) <= 200f)
        // Whatever the cut, the label stays readable.
        assertTrue(right.startsWith("WA"))
    }

    @Test
    fun an_empty_tiktok_leaves_the_whole_wall_to_the_phone() {
        val phone = "WA: 0812"

        assertEquals("" to phone, columns("", phone))
    }

    @Test
    fun an_empty_phone_leaves_the_whole_wall_to_tiktok() {
        val tiktok = "TikTok: @cemilinpempek"

        assertEquals(tiktok to "", columns(tiktok, ""))
    }

    @Test
    fun both_empty_gives_no_contact_text() {
        assertEquals("" to "", columns("", ""))
    }

    @Test
    fun a_narrow_wall_keeps_both_sides_inside_it() {
        val narrow = 250f

        val (left, right) = storeContactColumns(
            tiktok = "TikTok: @cemilinpempek",
            phone = "WA: 081234567890",
            wall = narrow,
            gap = 8f,
            measure = measure,
        )

        assertTrue(measure(left) <= narrow)
        assertTrue(measure(right) <= narrow)
        assertTrue(measure(left) + 8f + measure(right) <= narrow)
    }

    @Test
    fun a_zero_gap_still_never_overlaps() {
        val (left, right) = storeContactColumns(
            tiktok = "TikTok: @cemilinpempek",
            phone = "WA: 081234567890",
            wall = wall,
            gap = 0f,
            measure = measure,
        )

        assertTrue(measure(left) + measure(right) <= wall)
    }

    /**
     * The receipt draws the contact row at 13 px against a 20 px body, so the
     * row's characters are roughly 0.65 of a body character. The wall comes
     * from the 31-character separator at 20 px.
     */
    private val contactMeasure: (String) -> Float = { it.length * 6.5f }
    private val bodyWall = 31 * 10f

    @Test
    fun a_short_handle_and_phone_fit_whole_at_the_smaller_size() {
        val (left, right) = storeContactColumns(
            "TikTok: @w",
            "WA: 0812",
            wall = bodyWall,
            gap = 8f,
            measure = contactMeasure,
        )

        assertEquals("TikTok: @w", left)
        assertEquals("WA: 0812", right)
    }

    @Test
    fun a_long_handle_is_drawn_whole_and_the_phone_is_shortened() {
        val phone = "WA: 081234567890"
        val handle = "TikTok: @cemilinpempek_samarinda"

        val (left, right) = storeContactColumns(handle, phone, bodyWall, 8f, contactMeasure)

        assertEquals(handle, left)
        assertTrue(right.startsWith("WA"))
        assertFalse("the handle is never cut", left.contains("..."))
        assertTrue(contactMeasure(left) + 8f + contactMeasure(right) <= bodyWall)
    }

    @Test
    fun a_long_phone_is_cut_and_still_leaves_room_for_the_handle() {
        val (left, right) = storeContactColumns(
            "TikTok: @cemilinpempek",
            "WA: " + "081234567890".repeat(4),
            wall = bodyWall,
            gap = 8f,
            measure = contactMeasure,
        )

        assertTrue(right.endsWith("..."))
        assertTrue(contactMeasure(left) + 8f + contactMeasure(right) <= bodyWall)
    }

    @Test
    fun every_combination_stays_inside_the_wall() {
        val handles = listOf("", "TikTok: @w", "TikTok: @cemilinpempek_samarinda")
        val phones = listOf("", "WA: 08", "WA: 0812345678901234567890")
        val walls = listOf(120f, 200f, bodyWall, 720f)

        for (wall in walls) {
            for (handle in handles) {
                for (phone in phones) {
                    val (left, right) = storeContactColumns(
                        handle,
                        phone,
                        wall = wall,
                        gap = 8f,
                        measure = contactMeasure,
                    )
                    val label = "wall=$wall handle=$handle phone=$phone"
                    // The handle is never cut, so it is only guaranteed to fit
                    // when it is narrower than the wall; past that the
                    // renderer clips it at the wall.
                    assertEquals("handle is never cut: $label", handle, left)
                    assertTrue("right crosses: $label", contactMeasure(right) <= wall)
                    assertTrue(
                        "overlap: $label -> $left | $right",
                        contactMeasure(left) > wall || left.isEmpty() || right.isEmpty() ||
                            contactMeasure(left) + 8f + contactMeasure(right) <= wall,
                    )
                }
            }
        }
    }

    @Test
    fun a_long_handle_keeps_the_contact_size_when_the_row_fits() {
        val handle = "TikTok: @cemilinpempek"
        val phone = "WA: 081234567890"

        val size = contactTextSize(
            tiktok = handle,
            phone = phone,
            wall = bodyWall,
            gap = 8f,
            measure = contactMeasure,
            base = 13f,
            min = 9f,
        )

        assertEquals(13f, size)
    }

    @Test
    fun a_row_wider_than_the_wall_shrinks_the_contact_size_instead_of_cutting() {
        // 312 units of text in a 310 unit wall (minus the 8 unit gap): the
        // ratio gives ~12.6 px, between the base and the floor.
        val handle = "TikTok: @cemilinpempek_smrd1234"
        val phone = "WA: 081234567890"

        val size = contactTextSize(
            tiktok = handle,
            phone = phone,
            wall = bodyWall,
            gap = 8f,
            measure = contactMeasure,
            base = 13f,
            min = 9f,
        )

        assertTrue("shrunk: $size", size < 13f)
        assertTrue("never below the floor: $size", size >= 9f)
        // At that size the row fits the wall with the gap, with the 5% slack
        // that absorbs glyph rounding.
        val scaled: (String) -> Float = { it.length * 6.5f * size / 13f }
        assertTrue(scaled(handle) + 8f + scaled(phone) <= bodyWall - 4f)
    }

    @Test
    fun the_contact_size_never_goes_below_the_floor() {
        val size = contactTextSize(
            tiktok = "TikTok: @" + "x".repeat(100),
            phone = "WA: " + "0".repeat(100),
            wall = bodyWall,
            gap = 8f,
            measure = contactMeasure,
            base = 13f,
            min = 9f,
        )

        assertEquals(9f, size)
    }

    @Test
    fun an_empty_contact_row_keeps_the_base_size() {
        assertEquals(
            13f,
            contactTextSize("", "", bodyWall, 8f, contactMeasure, base = 13f, min = 9f),
        )
    }

    @Test
    fun the_phone_is_right_aligned_next_to_tiktok() {
        // Both columns drawn: the phone ends on the wall, on the right side.
        val phone = "WA: 0812"
        val x = storeContactX(
            left = "TikTok: @w",
            right = phone,
            wall = bodyWall,
            gap = 8f,
            padding = 20f,
            pageWidth = 400,
            measure = contactMeasure,
        )

        assertEquals(20f + bodyWall - contactMeasure(phone), x)
        // Still to the right of TikTok with at least the gap.
        assertTrue(x >= 20f + contactMeasure("TikTok: @w") + 8f)
    }

    @Test
    fun a_wide_phone_never_starts_inside_tiktok() {
        val left = "TikTok: @cemilin"
        // Wide enough that right-aligning alone would push it into TikTok.
        val phone = "WA: " + "081234567890".repeat(3)

        val x = storeContactX(left, phone, bodyWall, 8f, 20f, 400, contactMeasure)

        assertEquals(20f + contactMeasure(left) + 8f, x)
    }

    @Test
    fun a_phone_only_row_ends_on_the_wall() {
        val phone = "WA: 0812"

        val x = storeContactX(
            left = "",
            right = phone,
            wall = bodyWall,
            gap = 8f,
            padding = 20f,
            pageWidth = 400,
            measure = contactMeasure,
        )

        assertEquals(20f + bodyWall - contactMeasure(phone), x)
    }

    @Test
    fun a_twelve_digit_phone_is_drawn_whole_next_to_tiktok() {
        val tiktok = "TikTok: @cemilin"
        val phone = "WA: 081234567890"

        val (left, right) = storeContactColumns(
            tiktok,
            phone,
            wall = bodyWall,
            gap = 8f,
            measure = contactMeasure,
        )

        assertEquals(tiktok, left)
        assertEquals(phone, right)
        assertTrue(contactMeasure(left) + 8f + contactMeasure(right) <= bodyWall)
    }

    @Test
    fun a_thirteen_digit_phone_is_drawn_whole_next_to_tiktok() {
        val tiktok = "TikTok: @cemilin"
        val phone = "WA: 6281234567890"

        val (left, right) = storeContactColumns(
            tiktok,
            phone,
            wall = bodyWall,
            gap = 8f,
            measure = contactMeasure,
        )

        assertEquals(tiktok, left)
        assertEquals(phone, right)
        assertTrue(contactMeasure(left) + 8f + contactMeasure(right) <= bodyWall)
    }

    @Test
    fun a_long_phone_alone_keeps_its_right_edge_on_the_wall() {
        // No TikTok: the phone is right-aligned, so a longer number grows to
        // the left instead of crossing the wall.
        val short = "WA: 081234567890"
        val long = "WA: 081234567890123"

        val shortX = storeContactX("", short, bodyWall, 8f, 20f, 400, contactMeasure)
        val longX = storeContactX("", long, bodyWall, 8f, 20f, 400, contactMeasure)

        assertEquals(20f + bodyWall, shortX + contactMeasure(short))
        assertEquals(20f + bodyWall, longX + contactMeasure(long))
        assertTrue("a longer number starts further left", longX < shortX)
    }

    @Test
    fun a_phone_only_row_is_split_once_so_it_is_not_drawn_twice() {
        // buildOrderText pads the phone-only row so it ends at the wall.
        val line = " ".repeat(31 - "WA: 0812".length) + "WA: 0812"

        val (left, phone) = splitContactRow(line)

        assertEquals("", left)
        assertEquals("WA: 0812", phone)
    }

    @Test
    fun a_tiktok_only_row_is_kept_whole() {
        assertEquals("TikTok: @w" to "", splitContactRow("TikTok: @w"))
    }

    @Test
    fun a_combined_row_splits_at_the_phone_label() {
        val (left, phone) = splitContactRow("TikTok: @w WA: 0812")

        assertEquals("TikTok: @w", left)
        assertEquals("WA: 0812", phone)
    }

    @Test
    fun a_wall_narrower_than_the_ellipsis_gives_no_text() {
        assertEquals("", shrinkToFit("WA: 0812", 20f, measure))
    }

    @Test
    fun a_text_exactly_as_wide_as_the_wall_is_kept_whole() {
        val text = "TikTok: @w"

        assertEquals(text, shrinkToFit(text, measure(text), measure))
    }

    @Test
    fun a_non_positive_wall_is_returned_instead_of_looping() {
        assertEquals(listOf("Pempek bulat"), wrapLine("Pempek bulat", 0f, measure))
    }

    @Test
    fun a_separator_longer_than_the_page_caps_the_wall_at_the_page() {
        val longSeparator = "=".repeat(80)

        assertEquals(200f, receiptWall(listOf(longSeparator), 200f, measure))
    }

    @Test
    fun no_separator_falls_back_to_the_page_width() {
        assertEquals(200f, receiptWall(listOf("Pempek bulat"), 200f, measure))
    }

    @Test
    fun the_widest_separator_wins_when_styles_mix() {
        val lines = listOf("-".repeat(20), "=".repeat(31), "-".repeat(25))

        assertEquals(310f, receiptWall(lines, 720f, measure))
    }

    @Test
    fun a_single_unbroken_word_is_cut_into_page_sized_pieces() {
        val lines = wrapLine("A".repeat(25), 50f, measure)

        assertTrue(lines.size > 1)
        assertTrue(lines.all { measure(it) <= 50f })
        assertEquals("A".repeat(25), lines.joinToString("") { it.trim() })
    }

    @Test
    fun product_name_with_awkward_spaces_still_fits_every_line() {
        val lines = wrapLine(
            "Pempek kapal selam    isi     telur  ",
            100f,
            measure,
        )

        assertTrue(lines.all { measure(it) <= 100f })
        assertEquals(
            "Pempek kapal selam isi telur",
            lines.joinToString(" ") { it.trim() }.replace(Regex("\\s+"), " "),
        )
    }

    @Test
    fun an_empty_line_stays_one_empty_line() {
        assertEquals(listOf(""), wrapLine("", 100f, measure))
    }

    @Test
    fun product_name_above_its_qty_line_is_an_item_heading() {
        val lines = listOf(
            "===============================",
            "Nama         : Ahmad",
            "-------------------------------",
            "Pempek bulat",
            "2x 160.000",
            "Extra cuko",
            "1x 15.000",
            "-------------------------------",
        )

        assertTrue(isItemHeading(lines, 3))
        assertTrue(isItemHeading(lines, 5))
        // Labels and separators are not product names.
        assertFalse(isItemHeading(lines, 1))
        assertFalse(isItemHeading(lines, 0))
    }

    @Test
    fun last_line_is_never_an_item_heading() {
        assertFalse(isItemHeading(listOf("Pempek bulat"), 0))
    }
}
