package id.warung.monitor.feature.order.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PurchaseInputTest {

    @Test
    fun sanitizes_decimal_quantity_and_caps_fraction_to_three_digits() {
        assertEquals("2,5", sanitizeQtyDecimal("2,5"))
        assertEquals("2,555", sanitizeQtyDecimal("2,5555"))
        assertEquals("", sanitizeQtyDecimal(",,,"))
        assertEquals("3", sanitizeQtyDecimal("-3"))
        assertEquals("2,5", sanitizeQtyDecimal("02.5"))
        assertEquals("0,25", sanitizeQtyDecimal(".25"))
        assertEquals("2,57", sanitizeQtyDecimal("2,5,7"))
    }

    @Test
    fun parses_and_formats_thousandths_without_floating_point() {
        assertEquals(2500L, qtyToMilli("2,5"))
        assertEquals(1L, qtyToMilli("0,001"))
        assertNull(qtyToMilli("999999,001"))
        assertNull(qtyToMilli(""))
        assertEquals("2,5", formatQtyMilli(2500L))
        assertEquals("2", formatQtyMilli(2000L))
        assertEquals("0,25", formatQtyMilli(250L))
        assertEquals("999999", formatQtyMilli(MAX_QTY_MILLI))
    }

    @Test
    fun rounds_subtotal_half_up_for_every_required_example() {
        assertEquals(42_500L, purchaseSubtotal(2_500L, 17_000L))
        assertEquals(333L, purchaseSubtotal(333L, 1_000L))
        assertEquals(500L, purchaseSubtotal(1_500L, 333L))
        assertEquals(1L, purchaseSubtotal(1L, 500L))
        assertEquals(Long.MAX_VALUE, purchaseSubtotal(MAX_QTY_MILLI, Long.MAX_VALUE))
    }

    @Test
    fun many_large_lines_saturate_instead_of_wrapping_to_a_negative_total() {
        val draft = PurchaseDraft(
            supplierName = "Toko Sinar",
            purchasedAt = 1L,
            items = List(3) { index ->
                PurchaseDraftItem(
                    "p$index",
                    "Barang $index",
                    "kg",
                    qtyMilli = MAX_QTY_MILLI,
                    unitPrice = Long.MAX_VALUE / 2,
                )
            },
        )

        assertEquals(Long.MAX_VALUE, draft.itemsTotal)
        assertEquals(Long.MAX_VALUE, draft.total)
        val validation = validatePurchaseDraft(draft)
        assertFalse(validation.isValid)
        assertTrue(validation.errors.any { it.message == PURCHASE_TOTAL_TOO_LARGE_MESSAGE })
    }

    @Test
    fun saturating_add_stops_at_long_maximum() {
        assertEquals(Long.MAX_VALUE, saturatingAdd(Long.MAX_VALUE, 1L))
        assertEquals(Long.MAX_VALUE, saturatingAdd(Long.MAX_VALUE - 5L, 6L))
        assertEquals(10L, saturatingAdd(4L, 6L))
    }

    @Test
    fun quantity_round_trip_holds_for_two_thousand_generated_values() {
        var state = 0x5EED_2026L
        repeat(2_000) {
            state = state * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
            val value = (state ushr 1) % (MAX_QTY_MILLI + 1L)
            assertEquals(value, qtyToMilli(formatQtyMilli(value)), "value=$value")
        }
    }

    @Test
    fun sanitizer_is_idempotent_for_two_thousand_generated_dirty_strings() {
        val alphabet = "0123456789,.- abcXYZ"
        var state = 0xC0FFEE_2026L
        repeat(2_000) {
            state = state * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
            val seed = state
            val raw = buildString {
                repeat(12) { index ->
                    val next = seed ushr (index * 5 % 58)
                    append(alphabet[((next and 0x7FFF_FFFFL) % alphabet.length).toInt()])
                }
            }
            val once = sanitizeQtyDecimal(raw)
            assertEquals(once, sanitizeQtyDecimal(once), "raw=$raw")
            assertTrue(once.count { it == ',' } <= 1, "raw=$raw")
            val decimals = once.substringAfter(',', "")
            assertTrue(decimals.length <= 3, "raw=$raw")
            assertFalse(once.any { it.isLetter() }, "raw=$raw")
        }
    }

    @Test
    fun payment_status_is_derived_and_paid_is_clamped_when_building_totals() {
        assertEquals(PurchasePaymentStatus.Unpaid, purchasePaymentStatus(1_000L, 0L))
        assertEquals(PurchasePaymentStatus.Partial, purchasePaymentStatus(1_000L, 500L))
        assertEquals(PurchasePaymentStatus.Paid, purchasePaymentStatus(1_000L, 1_000L))
        assertEquals(PurchasePaymentStatus.Paid, purchasePaymentStatus(1_000L, 1_500L))

        val draft = PurchaseDraft(
            supplierName = "  Toko Sinar  ",
            purchasedAt = 10L,
            items = listOf(
                PurchaseDraftItem("p1", "Gula", "kg", qtyMilli = 2_500L, unitPrice = 17_000L),
            ),
            shippingIdr = 5_000L,
            discountIdr = 2_000L,
            paidIdr = 100_000L,
        )
        assertEquals(42_500L, draft.itemsTotal)
        assertEquals(45_500L, draft.total)
        assertEquals(45_500L, draft.clampedPaid)
        assertEquals(PurchasePaymentStatus.Paid, draft.status)
    }

    @Test
    fun supplier_key_normalizes_spacing_case_and_punctuation() {
        assertEquals("toko-sinar", normalizeSupplierKey("Toko Sinar"))
        assertEquals("toko-sinar", normalizeSupplierKey("toko  sinar"))
        assertEquals("toko-sinar", normalizeSupplierKey("toko-sinar"))
        assertEquals("", normalizeSupplierKey("  ---  "))
    }

    @Test
    fun validation_reports_fields_in_the_documented_order() {
        val missingAll = validatePurchaseDraft(
            PurchaseDraft(supplierName = "   ", purchasedAt = 1L, items = emptyList()),
        )
        assertEquals(PurchaseValidationTarget.Supplier, missingAll.first?.target)
        assertEquals(PURCHASE_SUPPLIER_REQUIRED_MESSAGE, missingAll.first?.message)

        val invalid = validatePurchaseDraft(
            PurchaseDraft(
                supplierName = "Toko Sinar",
                purchasedAt = 1L,
                items = listOf(
                    PurchaseDraftItem("p1", "Gula", "kilo", qtyMilli = 0L, unitPrice = -1L),
                ),
                shippingIdr = 10_000L,
                discountIdr = 11_000L,
                note = "x".repeat(201),
            ),
        )
        assertFalse(invalid.isValid)
        assertEquals(PurchaseValidationTarget.Item, invalid.errors.first().target)
        assertTrue(invalid.errors.any { it.target == PurchaseValidationTarget.Discount })
        assertTrue(invalid.errors.any { it.target == PurchaseValidationTarget.Note })
    }

    @Test
    fun valid_draft_trims_supplier_and_accepts_zero_price_bonus() {
        val draft = PurchaseDraft(
            supplierName = "  Pasar Pagi  ",
            purchasedAt = 1L,
            items = listOf(
                PurchaseDraftItem("p1", "Gula", "kg", qtyMilli = 500L, unitPrice = 0L),
            ),
            note = "  catatan  ",
        )
        val validation = validatePurchaseDraft(draft)
        assertTrue(validation.isValid)
        assertEquals(0L, draft.itemsTotal)
        assertEquals("pasar-pagi", normalizeSupplierKey(draft.supplierName))
    }

    @Test
    fun generated_subtotals_remain_monotonic_and_match_rounded_integer_math() {
        var state = 0xA11CE_2026L
        repeat(2_000) {
            state = state * 6_364_136_223_846_793_005L + 1_442_695_040_888_963_407L
            val qty = (state ushr 1) % (MAX_QTY_MILLI + 1L)
            val price = (state ushr 7) % 1_000_000L
            val blatant = ((qty / 1000L) * price) + (((qty % 1000L) * price + 500L) / 1000L)
            assertEquals(blatant, purchaseSubtotal(qty, price), "qty=$qty price=$price")
            assertNotNull(qtyToMilli(formatQtyMilli(qty)))
        }
    }
}
