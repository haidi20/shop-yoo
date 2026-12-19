package id.warung.monitor.feature.order.domain

import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderStateTest {

    private val bulat = defaultPempekCatalog().first { it.id == "1" }
    private val siomay = defaultPempekCatalog().first { it.id == "2" }
    private val cuko = defaultPempekCatalog().first { it.id == "3" }

    @Test
    fun default_date_text_has_the_date_and_clock() {
        val dateTime = LocalDateTime.of(2026, 12, 15, 14, 30)

        assertEquals("15 Des 2026 14:30", defaultDateText(dateTime))
    }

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
            discountIdr = "8000",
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
    fun set_qty_updates_adds_and_removes_lines() {
        val state = CreateOrderUiState(
            catalog = listOf(bulat),
            selectedItems = listOf(OrderItem(bulat, 1)),
        )
        assertEquals(20, state.setQty(bulat.id, 20).selectedItems.single().qty)
        assertEquals(20 * bulat.price, state.setQty(bulat.id, 20).itemsSubtotal)
        assertTrue(state.setQty(bulat.id, 0).selectedItems.isEmpty())
        assertTrue(state.setQty(bulat.id, -5).selectedItems.isEmpty())
        assertEquals(2, CreateOrderUiState(catalog = listOf(bulat))
            .setQty(bulat.id, 2).selectedItems.single().qty)
    }

    @Test
    fun set_qty_clamps_to_the_maximum() {
        val state = CreateOrderUiState(selectedItems = listOf(OrderItem(bulat, 1)))
        assertEquals(MAX_QTY, state.setQty(bulat.id, 5_000).selectedItems.single().qty)
        val atMax = state.setQty(bulat.id, MAX_QTY)
        assertEquals(MAX_QTY, atMax.increase(bulat.id).selectedItems.single().qty)
    }

    @Test
    fun set_qty_on_an_unknown_product_is_a_no_op() {
        val state = CreateOrderUiState(selectedItems = listOf(OrderItem(bulat, 1)))
        assertEquals(state, state.setQty("tidak-ada", 4))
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
        // The unit price follows the qty and the item total sits at the right
        // edge, both without `Rp`.
        val qtyLine = text.lines().single { it.trimStart().startsWith("2x") }
        assertTrue(qtyLine.startsWith("  2x 80.000 "))
        assertTrue(qtyLine.endsWith("160.000"))
        assertEquals(31, qtyLine.length)
        assertTrue(text.contains("Pembayaran  : QRIS"))
        // One item already shows its amount on the qty line, so Subtotal is
        // not repeated.
        assertFalse(text.contains("Subtotal"))
        assertTrue(text.contains("Ongkir      : Rp 10.000"))
        assertTrue(text.contains("*Total Harga : Rp 170.000*"))
        assertTrue(text.endsWith("TERIMA KASIH SUDAH ORDER\n"))
        assertFalse(text.contains("(2)"))
    }

    @Test
    fun subtotal_sits_above_ongkir_for_several_items() {
        val state = CreateOrderUiState(
            selectedItems = listOf(OrderItem(bulat, 2), OrderItem(siomay, 1)),
            shippingIdr = "10000",
        )
        val lines = buildOrderText(state).lines()
        val subtotalAt = lines.indexOfFirst { it.startsWith("Subtotal") }
        val ongkirAt = lines.indexOfFirst { it.startsWith("Ongkir") }

        assertTrue(subtotalAt >= 0)
        assertEquals(subtotalAt + 1, ongkirAt)
        assertEquals("Subtotal    : Rp 210.000", lines[subtotalAt])
    }

    @Test
    fun item_line_shows_the_unit_price_next_to_the_qty_and_the_total_on_the_right() {
        val line = itemReceiptLine(qty = 2, unitPrice = 30_000L, total = 60_000L)
        val left = "  2x 30.000"
        val right = "60.000"

        assertEquals(31, line.length)
        // The qty is indented so it does not line up with the product name.
        assertTrue(line.startsWith("  "))
        assertTrue(line.startsWith("$left "))
        assertTrue(line.endsWith(right))
        // The gap between the two amounts is only spaces.
        assertTrue(line.removePrefix(left).removeSuffix(right).all { it == ' ' })
    }

    @Test
    fun qty_and_amount_stay_separated_when_the_line_is_too_long() {
        val right = "1.234.567.890.123"
        // Exactly fills the 31-character column, so the gap is 0 and the
        // documented fallback is a single space.
        val left = "123456x" + " ".repeat(31 - 7 - right.length)

        val line = alignedReceiptLine(left, right)

        assertEquals(32, line.length)
        assertEquals("$left $right", line)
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

        val line = alignedReceiptLine("9x", right)

        assertEquals(31, line.length)
        assertTrue(line.startsWith("9x"))
        assertTrue(line.endsWith(right))
    }

    @Test
    fun amount_format_has_thousands_separators_without_the_currency() {
        assertEquals("160.000", formatAmount(160_000L))
        assertEquals("0", formatAmount(0L))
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
