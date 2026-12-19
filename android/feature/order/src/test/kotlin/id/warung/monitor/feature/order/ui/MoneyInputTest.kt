package id.warung.monitor.feature.order.ui

import androidx.compose.ui.text.AnnotatedString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MoneyInputTest {

    @Test
    fun normalizes_only_digits_and_drops_leading_zeros() {
        assertEquals("1234", normalizeMoneyDigits("1.234"))
        assertEquals("5", normalizeMoneyDigits("0005"))
        assertEquals("0", normalizeMoneyDigits("000"))
        assertEquals("", normalizeMoneyDigits(""))
        assertEquals("", normalizeMoneyDigits("abc"))
    }

    @Test
    fun formats_digits_with_dot_thousands_separators() {
        assertEquals("", formatMoneyDigits(""))
        assertEquals("100", formatMoneyDigits("100"))
        assertEquals("1.000", formatMoneyDigits("1000"))
        assertEquals("10.000", formatMoneyDigits("10000"))
        assertEquals("1.234.567", formatMoneyDigits("1234567"))
        assertEquals("1.234.567", formatMoneyDigits("1.234.567"))
        assertEquals("5", formatMoneyDigits("0005"))
        assertEquals("0", formatMoneyDigits("000"))
    }

    @Test
    fun formats_a_long_digit_string_without_crashing() {
        val digits = "9".repeat(10_000)
        val formatted = formatMoneyDigits(digits)
        assertEquals(10_000 + (10_000 - 1) / 3, formatted.length)
        assertTrue(formatted.endsWith("999"))
    }

    @Test
    fun visual_transformation_shows_separators_while_value_stays_raw() {
        val transformed = MoneyVisualTransformation().filter(AnnotatedString("1234567"))
        assertEquals("1.234.567", transformed.text.text)
        assertEquals("5", MoneyVisualTransformation().filter(AnnotatedString("0005")).text.text)
        assertEquals("", MoneyVisualTransformation().filter(AnnotatedString("")).text.text)
    }

    @Test
    fun cursor_round_trips_at_every_offset() {
        for (raw in listOf("", "0", "5", "100", "1000", "1234567", "0005", "000")) {
            val formatted = formatMoneyDigits(raw)
            val mapping = MoneyOffsetMapping(raw, formatted)
            for (offset in 0..raw.length) {
                val display = mapping.originalToTransformed(offset)
                assertTrue(display in 0..formatted.length)
                assertTrue(mapping.transformedToOriginal(display) <= raw.length)
            }
            for (offset in 0..formatted.length) {
                val original = mapping.transformedToOriginal(offset)
                assertTrue(original in 0..raw.length)
                assertEquals(
                    "monotonic raw=$raw offset=$offset",
                    original,
                    mapping.transformedToOriginal(offset),
                )
            }
        }
    }

    @Test
    fun mapping_is_monotonic_for_every_offset() {
        val raw = "123456789"
        val formatted = formatMoneyDigits(raw)
        val mapping = MoneyOffsetMapping(raw, formatted)
        var previous = -1
        for (offset in 0..formatted.length) {
            val original = mapping.transformedToOriginal(offset)
            assertTrue("offset=$offset", original >= previous)
            previous = original
        }
        previous = -1
        for (offset in 0..raw.length) {
            val display = mapping.originalToTransformed(offset)
            assertTrue("offset=$offset", display >= previous)
            previous = display
        }
    }

    @Test
    fun cursor_on_a_separator_maps_to_the_neighbouring_digit() {
        val raw = "1234567"
        val formatted = formatMoneyDigits(raw)
        val mapping = MoneyOffsetMapping(raw, formatted)
        val separator = formatted.indexOf('.')
        val before = mapping.transformedToOriginal(separator)
        val after = mapping.transformedToOriginal(separator + 1)
        assertEquals(1, before)
        assertEquals(1, after)
        assertEquals(separator, mapping.originalToTransformed(1))
    }

    @Test
    fun leading_zero_raw_maps_back_to_the_first_kept_digit() {
        val raw = "0005"
        val formatted = formatMoneyDigits(raw)
        val mapping = MoneyOffsetMapping(raw, formatted)
        assertEquals("5", formatted)
        assertEquals(0, mapping.originalToTransformed(0))
        assertEquals(3, mapping.transformedToOriginal(0))
        assertEquals(4, mapping.transformedToOriginal(1))
    }

    /** Mirrors BasicTextField: the caret is in display space, value stays raw. */
    private fun typeAt(raw: String, displayCursor: Int, typed: String): Pair<String, Int> {
        val mapping = MoneyOffsetMapping(raw, formatMoneyDigits(raw))
        val originalCursor = mapping.transformedToOriginal(displayCursor)
        val inserted = normalizeMoneyDigits(typed)
        val newRaw = raw.substring(0, originalCursor) + inserted + raw.substring(originalCursor)
        val newNormalized = normalizeMoneyDigits(newRaw)
        val newCursorRaw = (originalCursor + inserted.length).coerceAtMost(newNormalized.length)
        val newMapping = MoneyOffsetMapping(newNormalized, formatMoneyDigits(newNormalized))
        return newNormalized to newMapping.originalToTransformed(newCursorRaw)
    }

    @Test
    fun typing_at_any_cursor_position_keeps_the_format() {
        var raw = "1234"
        val formatted = formatMoneyDigits(raw)
        for (cursor in 0..formatted.length) {
            val (newRaw, newDisplayCursor) = typeAt(raw, cursor, "9")
            assertTrue("raw after typing at $cursor", newRaw.all { it in '0'..'9' })
            assertEquals(newRaw, normalizeMoneyDigits(newRaw))
            assertTrue(newDisplayCursor in 0..formatMoneyDigits(newRaw).length)
            assertTrue(
                "cursor maps back inside the raw text at $cursor",
                MoneyOffsetMapping(newRaw, formatMoneyDigits(newRaw))
                    .transformedToOriginal(newDisplayCursor) <= newRaw.length,
            )
        }
        assertEquals("91234", typeAt("1234", 0, "9").first)
        assertEquals("12349", typeAt("1234", 5, "9").first)
        assertEquals("19234", typeAt("1234", 2, "9").first)
        assertEquals("12934", typeAt("1234", 3, "9").first)
    }

    @Test
    fun typing_continues_after_each_digit_when_cursor_stays_at_end() {
        var raw = ""
        var cursor = 0
        for (digit in "1234567") {
            val result = typeAt(raw, cursor, digit.toString())
            raw = result.first
            cursor = result.second
        }
        assertEquals("1234567", raw)
        assertEquals("1.234.567", formatMoneyDigits(raw))
        assertEquals("1.234.567".length, cursor)
    }

    @Test
    fun paste_with_separators_is_normalized_and_reformatted() {
        val (raw, cursor) = typeAt("", 0, "1.234.567")
        assertEquals("1234567", raw)
        assertEquals("1.234.567", formatMoneyDigits(raw))
        assertEquals("1.234.567".length, cursor)
    }

    @Test
    fun replacing_the_selection_with_a_paste_keeps_the_format() {
        val raw = "1234567"
        val formatted = formatMoneyDigits(raw)
        val mapping = MoneyOffsetMapping(raw, formatted)
        val start = mapping.transformedToOriginal(2)
        val end = mapping.transformedToOriginal(5)
        val newRaw = normalizeMoneyDigits(raw.substring(0, start) + "99" + raw.substring(end))
        assertEquals("199567", newRaw)
        assertEquals("199.567", formatMoneyDigits(newRaw))
    }

    @Test
    fun deleting_a_digit_near_a_separator_keeps_the_format() {
        val raw = "1234567"
        val formatted = formatMoneyDigits(raw)
        val mapping = MoneyOffsetMapping(raw, formatted)
        val separator = formatted.indexOf('.')
        val originalCursor = mapping.transformedToOriginal(separator + 1)
        val deleted = raw.removeRange(originalCursor - 1, originalCursor)
        assertEquals("234567", deleted)
        assertEquals("234.567", formatMoneyDigits(deleted))
        val newMapping = MoneyOffsetMapping(deleted, formatMoneyDigits(deleted))
        assertEquals(0, newMapping.originalToTransformed(originalCursor - 1))
    }

    @Test
    fun empty_value_maps_to_empty_display() {
        val mapping = MoneyOffsetMapping("", "")
        assertEquals(0, mapping.originalToTransformed(0))
        assertEquals(0, mapping.transformedToOriginal(0))
        assertEquals("", formatMoneyDigits(""))
    }

    @Test
    fun offsets_outside_the_text_are_clamped() {
        val mapping = MoneyOffsetMapping("1234", "1.234")
        assertEquals(0, mapping.originalToTransformed(-5))
        assertEquals("1.234".length, mapping.originalToTransformed(99))
        assertEquals(0, mapping.transformedToOriginal(-5))
        assertEquals("1234".length, mapping.transformedToOriginal(99))
    }
}
