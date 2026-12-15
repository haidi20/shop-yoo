package id.warung.monitor.feature.order.data

import org.junit.Assert.assertEquals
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
    fun qty_line_moves_the_whole_price_to_the_next_line() {
        val lines = wrapLine("Qty 2              IDR 160.000", 120f, measure)

        assertEquals(listOf("Qty 2", "IDR 160.000"), lines)
    }

    @Test
    fun a_word_wider_than_the_page_is_cut_as_a_last_resort() {
        val lines = wrapLine("AAAAAAAAAAAAAAAAAAAA", 50f, measure)

        assertTrue(lines.size > 1)
        assertTrue(lines.all { measure(it) <= 50f })
        // Only spaces were dropped; every character survives.
        assertEquals("AAAAAAAAAAAAAAAAAAAA", lines.joinToString("") { it.trim() })
    }
}
