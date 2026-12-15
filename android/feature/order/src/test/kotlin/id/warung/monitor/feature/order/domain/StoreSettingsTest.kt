package id.warung.monitor.feature.order.domain

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StoreSettingsTest {

    @Test
    fun receipt_title_is_uppercase_and_empty_when_the_store_has_no_name() {
        assertEquals("WARUNG SEDERHANA", StoreSettings(name = " warung sederhana ").receiptTitle)
        assertEquals("", StoreSettings().receiptTitle)
        assertEquals("", StoreSettings(name = "   ").receiptTitle)
    }

    @Test
    fun tiktok_handle_adds_one_at_sign() {
        assertEquals("@cemilin", StoreSettings(tiktok = "cemilin").tiktokHandle)
        assertEquals("@cemilin", StoreSettings(tiktok = "@cemilin").tiktokHandle)
        assertEquals("", StoreSettings(tiktok = " ").tiktokHandle)
    }

    @Test
    fun receipt_shows_phone_and_tiktok_when_enabled() {
        val text = buildOrderText(
            CreateOrderUiState(customer = CustomerInfo(name = "Ahmad")),
            StoreSettings(name = "Warung A", phone = "0812", tiktok = "warunga"),
        )
        assertTrue(text.startsWith("*WARUNG A*"))
        // One line: TikTok on the left, the store phone on the right edge.
        val contactLine = text.lines().single { it.contains("TikTok:") }
        assertTrue(contactLine.startsWith("TikTok: @warunga"))
        assertTrue(contactLine.endsWith("No HP Toko: 0812"))
        // Long pairs fall back to a single space; the PNG still draws the
        // phone at the right edge of the wall.
        assertTrue(contactLine.length >= 31)
        assertFalse(text.lines().any { it.trimStart().startsWith("No HP Toko:") })
    }

    @Test
    fun a_short_contact_pair_fills_the_separator_width() {
        val text = buildOrderText(
            CreateOrderUiState(),
            StoreSettings(name = "Warung A", phone = "08", tiktok = "w"),
        )
        val contactLine = text.lines().single { it.contains("TikTok:") }

        assertEquals(31, contactLine.length)
        assertTrue(contactLine.startsWith("TikTok: @w"))
        assertTrue(contactLine.endsWith("No HP Toko: 08"))
    }

    @Test
    fun a_phone_only_contact_row_is_right_aligned() {
        val text = buildOrderText(
            CreateOrderUiState(),
            StoreSettings(name = "Warung A", phone = "0812", showTiktok = false),
        )
        val line = text.lines().single { it.contains("No HP Toko:") }

        assertEquals(31, line.length)
        assertTrue(line.endsWith("0812"))
        assertTrue(line.startsWith(" "))
    }

    @Test
    fun colons_line_up_in_the_customer_and_totals_blocks() {
        val state = CreateOrderUiState(
            customer = CustomerInfo(
                name = "Ahmad",
                phone = "628111",
                dateText = "15 Des 2026",
            ),
            selectedItems = listOf(OrderItem(defaultPempekCatalog().first(), 1)),
            paymentMethod = "QRIS",
            shippingIdr = "10000",
            discountPercent = "10",
            taxPercent = "5",
        )
        val lines = buildOrderText(state, StoreSettings(name = "Warung A")).lines()
        val colonAt: (String) -> Int = { line -> line.indexOf(':') }

        val customerColons = listOf("Nama", "No. HP", "Tgl Pesanan", "Pembayaran")
            .map { label -> colonAt(lines.single { it.startsWith(label) }) }
        assertEquals(1, customerColons.distinct().size)

        // The total line carries bold markers; the renderer drops them, so the
        // column is compared on the text without the surrounding `*`.
        val totalsColons = listOf("Ongkir", "Diskon", "Pajak", "Total Harga")
            .map { label ->
                colonAt(lines.single { it.trim('*').startsWith(label) }.trim('*'))
            }
        assertEquals(1, totalsColons.distinct().size)
        // Both blocks share the same column, so the receipt reads as one grid.
        assertEquals(customerColons.first(), totalsColons.first())
    }

    @Test
    fun receipt_hides_rows_but_keeps_the_saved_value() {
        val hidden = StoreSettings(
            name = "Warung A",
            phone = "0812",
            tiktok = "warunga",
            showPhone = false,
            showTiktok = false,
        )
        val text = buildOrderText(CreateOrderUiState(), hidden)
        assertFalse(text.contains("TikTok:"))
        assertFalse(text.contains("No HP Toko:"))
        assertEquals("0812", hidden.phone)
        assertEquals("warunga", hidden.tiktok)
    }

    @Test
    fun the_customer_phone_is_printed_as_typed_without_a_plus() {
        val state = CreateOrderUiState(customer = CustomerInfo(name = "Ahmad", phone = "081234"))
        val line = buildOrderText(state).lines().single { it.startsWith("No. HP") }

        assertEquals("No. HP      : 081234", line)
        assertFalse(line.contains("+"))
    }

    @Test
    fun logo_is_compared_by_content_and_reports_when_present() {
        val png = byteArrayOf(1, 2, 3)
        val withLogo = StoreSettings(logo = png)

        assertTrue(withLogo.hasLogo)
        assertFalse(StoreSettings().hasLogo)
        assertFalse(StoreSettings(logo = byteArrayOf()).hasLogo)
        // A Room round trip yields a new array with the same bytes.
        assertEquals(withLogo, StoreSettings(logo = png.copyOf()))
        assertEquals(withLogo.hashCode(), StoreSettings(logo = png.copyOf()).hashCode())
        assertNotEquals(withLogo, StoreSettings(logo = byteArrayOf(1, 2)))
    }

    @Test
    fun hidden_logo_stays_saved_but_is_not_shown_on_the_receipt() {
        val png = byteArrayOf(1, 2, 3)
        val hidden = StoreSettings(logo = png, showLogo = false)

        assertTrue(hidden.hasLogo)
        assertFalse(hidden.showsLogoOnReceipt)
        assertTrue(StoreSettings(logo = png).showsLogoOnReceipt)
        assertFalse(StoreSettings().showsLogoOnReceipt)
        // The switch is part of the value, so a change reaches the database.
        assertNotEquals(StoreSettings(logo = png), hidden)
    }
}
