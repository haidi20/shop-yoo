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
        assertTrue(text.contains("TikTok : @warunga"))
        assertTrue(text.contains("No HP Toko : 0812"))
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
        assertFalse(text.contains("TikTok :"))
        assertFalse(text.contains("No HP Toko :"))
        assertEquals("0812", hidden.phone)
        assertEquals("warunga", hidden.tiktok)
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
