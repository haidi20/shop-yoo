package id.warung.monitor.feature.order.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderStateTest {

    private val bulat = defaultPempekCatalog().first { it.id == "1" }
    private val cuko = defaultPempekCatalog().first { it.id == "3" }

    @Test
    fun items_subtotal_multiplies_price_by_qty() {
        val state = CreateOrderUiState(
            selectedItems = listOf(OrderItem(bulat, 2), OrderItem(cuko, 3)),
        )
        assertEquals(80_000L * 2 + 15_000L * 3, state.itemsSubtotal)
    }

    @Test
    fun discount_then_tax_then_shipping_feed_grand_total() {
        val state = CreateOrderUiState(
            selectedItems = listOf(OrderItem(bulat, 1)),
            discountPercent = "10",
            shippingIdr = "20000",
            taxPercent = "5",
        )
        assertEquals(8_000L, state.discountValue)
        assertEquals(3_600L, state.taxValue)
        assertEquals(80_000L - 8_000L + 20_000L + 3_600L, state.grandTotal)
    }

    @Test
    fun charge_mode_uses_the_free_amount_instead_of_items() {
        val state = CreateOrderUiState(
            mode = OrderScreenMode.ChargeWithoutCatalog,
            selectedItems = listOf(OrderItem(bulat, 1)),
            customChargeAmount = "50000",
        )
        assertEquals(50_000L, state.activeSubtotal)
        assertEquals(50_000L, state.grandTotal)
        assertTrue(state.canSendOrder)
    }

    @Test
    fun decrease_removes_the_item_at_one() {
        val state = CreateOrderUiState(selectedItems = listOf(OrderItem(bulat, 1)))
        assertTrue(state.decrease(bulat.id).selectedItems.isEmpty())
        assertFalse(state.decrease(bulat.id).canSendOrder)
    }

    @Test
    fun increase_adds_one_to_the_matching_item() {
        val state = CreateOrderUiState(selectedItems = listOf(OrderItem(bulat, 1)))
        assertEquals(2, state.increase(bulat.id).selectedItems.single().qty)
    }

    @Test
    fun receipt_has_title_totals_and_thank_you_without_parentheses() {
        val state = CreateOrderUiState(
            customer = CustomerInfo(name = "Ahmad", phone = "628111"),
            selectedItems = listOf(OrderItem(bulat, 2)),
            paymentMethod = "QRIS",
            shippingIdr = "10000",
        )
        val text = buildOrderText(state, StoreSettings(name = "Cemilin Pempek Samarinda"))
        assertTrue(text.startsWith("*CEMILIN PEMPEK SAMARINDA*"))
        // Without a store name the receipt starts with the separator, not a
        // placeholder title.
        assertTrue(buildOrderText(state).startsWith("=================="))
        assertTrue(text.contains("Pempek bulat"))
        // The price is right-aligned on the qty line, not appended after it.
        val qtyLine = text.lines().single { it.startsWith("Qty 2") }
        assertEquals(31, qtyLine.length)
        assertTrue(qtyLine.endsWith("Rp 160.000"))
        assertTrue(text.contains("Pembayaran  : QRIS"))
        assertTrue(text.contains("Ongkir      : Rp 10.000"))
        assertTrue(text.contains("*Total Harga : Rp 170.000*"))
        assertTrue(text.endsWith("TERIMA KASIH SUDAH ORDER\n"))
        assertFalse(text.contains("(2)"))
    }

    @Test
    fun qty_and_price_stay_separated_when_the_line_is_too_long() {
        val line = alignedReceiptLine("Qty 123456", "Rp 1.234.567.890.123")
        assertEquals("Qty 123456 Rp 1.234.567.890.123", line)
    }

    @Test
    fun aligned_line_with_one_free_space_keeps_the_price_at_the_wall() {
        val left = "Qty 2"
        val right = "Rp 160.000"
        val filler = 31 - left.length - right.length - 1
        val shortLeft = left + " ".repeat(filler)

        val exact = alignedReceiptLine(shortLeft, right)

        assertEquals(31, exact.length)
        assertEquals(right, exact.takeLast(right.length))
        assertEquals(shortLeft, exact.take(shortLeft.length))
    }

    @Test
    fun a_completely_full_column_falls_back_to_one_space() {
        // gap == 0 is not "room left": the documented fallback is one space,
        // so the price is still separated even though the line grows to 32.
        val left = "Qty 2" + " ".repeat(31 - 5 - "Rp 160.000".length)

        val line = alignedReceiptLine(left, "Rp 160.000")

        assertEquals(32, line.length)
        assertEquals("$left Rp 160.000", line)
    }

    @Test
    fun a_left_value_alone_wider_than_the_column_keeps_a_single_space() {
        val line = alignedReceiptLine("A".repeat(40), "Rp 1.000")

        assertEquals("A".repeat(40) + " Rp 1.000", line)
    }

    @Test
    fun a_very_long_price_is_still_right_aligned_when_room_exists() {
        val right = "Rp 9.999.999.999"

        val line = alignedReceiptLine("Qty 9", right)

        assertEquals(31, line.length)
        assertTrue(line.startsWith("Qty 9"))
        assertTrue(line.endsWith(right))
    }

    @Test
    fun phone_normalization_handles_zero_and_62_prefixes() {
        assertEquals("6281234", normalizePhoneTo62("081234"))
        assertEquals("6281234", normalizePhoneTo62("6281234"))
        assertEquals("6281234", normalizePhoneTo62("81234"))
        assertEquals("", normalizePhoneTo62(""))
    }

    @Test
    fun idr_format_uses_indonesian_thousands_separator() {
        assertEquals("Rp 1.250.000", formatIdr(1_250_000L))
    }
}
