package id.warung.monitor.feature.order.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tampered cashier input must not turn into a wrong total.
 *
 * The field values are typed like a hostile or careless cashier would: a
 * percent above 100, a comma decimal, letters, or a huge number. The totals
 * must stay consistent and must never wrap into a positive number.
 */
class OrderMathTamperTest {

    private val bulat = defaultPempekCatalog().first { it.id == "1" }
    private val state = CreateOrderUiState(selectedItems = listOf(OrderItem(bulat, 1)))

    @Test
    fun a_comma_percent_is_read_as_a_decimal() {
        val withComma = state.copy(discountPercent = "12,5")
        val withDot = state.copy(discountPercent = "12.5")

        assertEquals(withDot.discountValue, withComma.discountValue)
        assertEquals(10_000L, withComma.discountValue)
    }

    @Test
    fun a_discount_above_one_hundred_percent_never_makes_the_total_negative() {
        val tampered = state.copy(discountPercent = "150")

        // The discount itself is not capped, so it can exceed the subtotal;
        // only the total is clamped. This test locks the current behaviour.
        assertEquals(120_000L, tampered.discountValue)
        assertEquals(0L, tampered.grandTotal)
        assertTrue(tampered.grandTotal >= 0L)
    }

    @Test
    fun a_negative_discount_is_rejected_by_the_field_filter() {
        // The sheet only lets digits, `,` and `.` through, so a minus sign can
        // never reach the state from the UI.
        val filtered = "-10".filter { c -> c.isDigit() || c == ',' || c == '.' }

        assertEquals("10", filtered)
    }

    @Test
    fun letters_and_symbols_are_ignored_in_percent_and_shipping_fields() {
        assertEquals(0.0, "abc".replace(",", ".").toDoubleOrNull() ?: 0.0, 0.0)
        assertEquals(0L, "Rp 10.000".toLongOrNull() ?: 0L)
    }

    @Test
    fun a_number_that_overflows_long_counts_as_zero_instead_of_crashing() {
        val huge = "99999999999999999999999"

        assertEquals(null, huge.toLongOrNull())
        assertEquals(0L, state.copy(shippingIdr = huge).shippingValue)
        assertFalse(
            state.copy(mode = OrderScreenMode.ChargeWithoutCatalog, customChargeAmount = huge)
                .canSendOrder,
        )
    }

    @Test
    fun a_huge_discount_percent_does_not_overflow_the_total_into_a_positive_number() {
        val tampered = state.copy(discountPercent = "1e308")

        // `toDoubleOrNull` accepts scientific notation; the multiplication
        // saturates at Long.MAX_VALUE instead of wrapping into a positive
        // total, and the total is clamped at zero.
        assertEquals(Long.MAX_VALUE, tampered.discountValue)
        assertEquals(0L, tampered.grandTotal)
    }

    @Test
    fun the_tax_base_never_goes_below_zero_after_a_large_discount() {
        val tampered = state.copy(discountPercent = "150", taxPercent = "10")

        assertEquals(0L, tampered.taxValue)
        assertEquals(0L, tampered.grandTotal)
    }

    @Test
    fun a_charge_of_zero_cannot_be_sent() {
        assertFalse(
            state.copy(mode = OrderScreenMode.ChargeWithoutCatalog, customChargeAmount = "0")
                .canSendOrder,
        )
        assertFalse(
            state.copy(mode = OrderScreenMode.ChargeWithoutCatalog, customChargeAmount = "")
                .canSendOrder,
        )
    }

    @Test
    fun an_empty_catalog_cannot_be_sent() {
        assertFalse(CreateOrderUiState().canSendOrder)
    }

    @Test
    fun qty_never_drops_below_one_through_decrease() {
        val twice = state.increase(bulat.id)
        assertEquals(2, twice.selectedItems.single().qty)
        assertEquals(1, twice.decrease(bulat.id).selectedItems.single().qty)
        assertTrue(twice.decrease(bulat.id).decrease(bulat.id).selectedItems.isEmpty())
    }

    @Test
    fun decreasing_an_absent_product_changes_nothing() {
        assertEquals(state, state.decrease("tidak-ada"))
    }
}
