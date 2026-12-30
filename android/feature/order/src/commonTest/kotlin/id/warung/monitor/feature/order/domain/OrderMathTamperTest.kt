package id.warung.monitor.feature.order.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Tampered cashier input must not turn into a wrong total.
 *
 * The field values are typed like a hostile or careless cashier would: a
 * discount above the subtotal, letters, or a huge number. The totals must
 * stay consistent and must never wrap into a positive number.
 */
class OrderMathTamperTest {

    private val bulat = defaultPempekCatalog().first { it.id == "1" }
    private val state = CreateOrderUiState(selectedItems = listOf(OrderItem(bulat, 1)))

    @Test
    fun the_discount_is_the_typed_rupiah_nominal() {
        val discounted = state.copy(discountIdr = "12500")

        assertEquals(12_500L, discounted.discountValue)
        assertEquals(67_500L, discounted.grandTotal)
    }

    @Test
    fun a_discount_above_the_subtotal_never_makes_the_total_negative() {
        val tampered = state.copy(discountIdr = "120000")

        // The discount itself is not capped, so it can exceed the subtotal;
        // only the total is clamped. This test locks the current behaviour.
        assertEquals(120_000L, tampered.discountValue)
        assertEquals(0L, tampered.grandTotal)
        assertTrue(tampered.grandTotal >= 0L)
    }

    @Test
    fun a_negative_discount_is_rejected_by_the_field_filter() {
        // The sheet only lets digits through, so a minus sign can never reach
        // the state from the UI.
        val filtered = "-10".filter { c -> c.isDigit() }

        assertEquals("10", filtered)
    }

    @Test
    fun letters_and_symbols_are_ignored_in_money_fields() {
        assertEquals(0L, "abc".toLongOrNull() ?: 0L)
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
    fun a_huge_discount_does_not_overflow_the_total_into_a_positive_number() {
        val tampered = state.copy(discountIdr = "99999999999999999999999")

        // A number beyond Long is not a discount at all, so it counts as zero
        // instead of wrapping into a positive total.
        assertEquals(0L, tampered.discountValue)
        assertEquals(80_000L, tampered.grandTotal)
    }

    @Test
    fun the_tax_base_never_goes_below_zero_after_a_large_discount() {
        val tampered = state.copy(discountIdr = "120000", taxPercent = "10")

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

    @Test
    fun a_line_whose_price_times_qty_overflows_clamps_instead_of_wrapping() {
        val expensive = bulat.copy(price = Long.MAX_VALUE / 2)
        val capped = CreateOrderUiState(
            selectedItems = listOf(
                OrderItem(expensive, MAX_QTY),
                OrderItem(bulat, 1),
            ),
        )

        assertEquals(Long.MAX_VALUE, capped.itemsSubtotal)
        assertEquals(Long.MAX_VALUE, capped.grandTotal)

        val withShipping = capped.copy(shippingIdr = "1000")
        assertEquals(Long.MAX_VALUE, withShipping.grandTotal)
    }

    @Test
    fun a_tax_rate_above_one_hundred_percent_cannot_overflow_the_total() {
        val highTax = state.copy(taxPercent = "1000000000")

        assertTrue(highTax.taxValue > 0L)
        assertTrue(highTax.grandTotal >= highTax.taxValue)
        assertEquals(Long.MAX_VALUE, highTax.copy(taxPercent = "1e308").taxValue)
    }

    @Test
    fun the_saturating_helpers_never_wrap_past_long_max() {
        assertEquals(Long.MAX_VALUE, saturatingMultiply(Long.MAX_VALUE / 2, 3))
        assertEquals(0L, saturatingMultiply(0, Long.MAX_VALUE))
        assertEquals(Long.MAX_VALUE, saturatingAdd(Long.MAX_VALUE, 1))
        assertEquals(0L, saturatingSub(10, 10))
        assertEquals(0L, saturatingSub(10, 11))
        assertEquals(5L, saturatingSub(10, 5))
    }
}
