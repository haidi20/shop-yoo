package id.warung.monitor.feature.order.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class QtyInputTest {

    @Test
    fun keeps_only_digits() {
        assertEquals("1234", sanitizeQtyInput("1.234"))
        assertEquals("12", sanitizeQtyInput("1-2 abc"))
        assertEquals("", sanitizeQtyInput(""))
        assertEquals("", sanitizeQtyInput("abc"))
    }

    @Test
    fun drops_leading_zeros() {
        assertEquals("5", sanitizeQtyInput("05"))
        assertEquals("0", sanitizeQtyInput("000"))
        assertEquals("10", sanitizeQtyInput("010"))
    }

    @Test
    fun clamps_to_the_maximum() {
        assertEquals("999", sanitizeQtyInput("1200"))
        assertEquals("999", sanitizeQtyInput("999"))
        assertEquals("999", sanitizeQtyInput("9".repeat(50)))
    }

    @Test
    fun commit_keeps_the_previous_value_for_empty_or_invalid_text() {
        assertEquals(3, commitQty("", 3))
        assertEquals(3, commitQty("abc", 3))
        assertEquals(0, commitQty("0", 3))
        assertEquals(20, commitQty("20", 1))
        assertEquals(999, commitQty("1200", 1))
    }
}
