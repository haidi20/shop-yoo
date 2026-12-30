package id.warung.monitor.feature.order.domain

import androidx.compose.ui.graphics.Color
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlin.time.Instant

class PurchaseFormStateTest {

    private val today = LocalDate(2026, 12, 30)
    private val base = PurchaseFormState(purchasedDate = today)

    private fun product(
        id: String,
        name: String = "Gula pasir",
        unit: String = "kg",
        visibleInOrder: Boolean = true,
    ) = CatalogProduct(
        id = id,
        name = name,
        price = 1_000L,
        badgeColor1 = Color(0xFF25D366),
        badgeColor2 = Color(0xFF0B6B33),
        badgeLabel = "GP",
        visibleInOrder = visibleInOrder,
        purchaseUnit = unit,
    )

    private fun suggestion(price: Long, supplier: String = "Toko Sinar") = PriceSuggestion(
        priceIdr = price,
        supplierName = supplier,
        purchasedAt = 1_797_681_600_000L,
        matchKind = PriceSuggestionMatch.SameSupplier,
    )

    private fun stateWithItem(): PurchaseFormState =
        base.addProducts(listOf(product("p1")))
            .updateQty("p1", "2,5")
            .updateSupplier("Toko Sinar")

    @Test
    fun auto_suggestion_fills_empty_lines_but_never_overrides_a_manual_price() {
        val empty = stateWithItem()
        val auto = empty.applyAutoSuggestion("p1", "kg", suggestion(17_000L))

        assertEquals("17000", auto.items.single().priceDigits)
        assertEquals(PurchasePriceSource.Auto, auto.items.single().priceSource)
        assertEquals(42_500L, auto.items.single().subtotal)

        val manual = auto.updatePrice("p1", "15500")
        assertEquals(PurchasePriceSource.Manual, manual.items.single().priceSource)
        assertNull(manual.items.single().suggestion)

        val afterLookup = manual.applyAutoSuggestion("p1", "kg", suggestion(12_000L))
        assertEquals("15500", afterLookup.items.single().priceDigits)
        assertEquals(PurchasePriceSource.Manual, afterLookup.items.single().priceSource)
    }

    @Test
    fun changing_supplier_clears_an_old_alternate_but_preserves_manual_price() {
        val manual = stateWithItem()
            .updatePrice("p1", "15500")
            .setAlternateSuggestion("p1", suggestion(16_000L, "Pasar Pagi"))
        assertEquals(16_000L, manual.items.single().alternateSuggestion?.priceIdr)

        val moved = manual.updateSupplier("Pasar Pagi")

        assertEquals("15500", moved.items.single().priceDigits)
        assertEquals(PurchasePriceSource.Manual, moved.items.single().priceSource)
        assertNull(moved.items.single().alternateSuggestion)
        assertTrue(moved.supplierTouched)
    }

    @Test
    fun changing_unit_only_reruns_lookup_for_empty_or_auto_prices() {
        var state = base.addProducts(
            listOf(
                product("empty", "Telur", "kg"),
                product("auto", "Gula", "kg"),
                product("manual", "Kopi", "kg"),
            ),
        )
        state = state.applyAutoSuggestion("auto", "kg", suggestion(17_000L))
        state = state.updatePrice("manual", "15500")

        val updated = state
            .updateUnit("empty", "liter")
            .updateUnit("auto", "liter")
            .updateUnit("manual", "liter")

        val empty = updated.items.single { it.productId == "empty" }
        assertEquals("liter", empty.unit)
        assertEquals(PurchasePriceSource.Empty, empty.priceSource)
        assertEquals("", empty.priceDigits)

        val auto = updated.items.single { it.productId == "auto" }
        assertEquals("liter", auto.unit)
        assertEquals(PurchasePriceSource.Empty, auto.priceSource)
        assertEquals("", auto.priceDigits)
        assertNull(auto.suggestion)

        val manual = updated.items.single { it.productId == "manual" }
        assertEquals("liter", manual.unit)
        assertEquals(PurchasePriceSource.Manual, manual.priceSource)
        assertEquals("15500", manual.priceDigits)
    }

    @Test
    fun invalid_unit_is_ignored_instead_of_creating_a_new_spelling() {
        val state = stateWithItem()
        assertSame(state, state.updateUnit("p1", "kilo"))
    }

    @Test
    fun alternate_suggestion_applies_only_to_a_different_manual_price() {
        val auto = stateWithItem().applyAutoSuggestion("p1", "kg", suggestion(17_000L))
        assertNull(auto.setAlternateSuggestion("p1", suggestion(16_000L)).items.single().alternateSuggestion)

        val manualSame = auto.updatePrice("p1", "16000")
        assertNull(
            manualSame.setAlternateSuggestion("p1", suggestion(16_000L))
                .items.single().alternateSuggestion,
        )

        val manual = manualSame.setAlternateSuggestion("p1", suggestion(15_500L, "Pasar Pagi"))
        val applied = manual.applyAlternateSuggestion("p1")
        assertEquals("15500", applied.items.single().priceDigits)
        assertEquals(PurchasePriceSource.Manual, applied.items.single().priceSource)
        assertNull(applied.items.single().alternateSuggestion)
        assertNull(applied.items.single().suggestion)
    }

    @Test
    fun edit_mode_keeps_existing_prices_and_formats_saved_quantity() {
        val purchase = Purchase(
            id = 9L,
            uid = "purchase-9",
            supplierName = "Toko Sinar",
            supplierKey = "toko-sinar",
            purchasedAt = Instant.parse("2026-12-29T03:15:00Z").toEpochMilliseconds(),
            itemsTotal = 42_500L,
            shippingIdr = 1_000L,
            discountIdr = 500L,
            totalIdr = 43_000L,
            paidIdr = 20_000L,
            note = "Gula",
            createdAt = 100L,
            updatedAt = 200L,
            updatedBy = "android-a",
            items = listOf(
                PurchaseItem(
                    id = 1L,
                    productId = "p1",
                    name = "Gula pasir",
                    unit = "kg",
                    qtyMilli = 2_500L,
                    unitPrice = 17_000L,
                    subtotal = 42_500L,
                    position = 0,
                ),
            ),
        )

        val form = purchaseFormStateFor(purchase, today, TimeZone.UTC)

        assertEquals(LocalDate(2026, 12, 29), form.purchasedDate)
        assertEquals("2,5", form.items.single().qtyText)
        assertEquals("17000", form.items.single().priceDigits)
        assertEquals(PurchasePriceSource.Existing, form.items.single().priceSource)
        assertEquals("1000", form.shippingDigits)
        assertEquals("500", form.discountDigits)
        assertEquals("20000", form.paidDigits)

        val afterLookup = form.applyAutoSuggestion("p1", "kg", suggestion(15_000L))
        assertEquals("17000", afterLookup.items.single().priceDigits)
        assertEquals(PurchasePriceSource.Existing, afterLookup.items.single().priceSource)
    }

    @Test
    fun add_products_dedupes_and_falls_back_to_pcs_for_unknown_units() {
        val state = base.addProducts(
            listOf(
                product("p1", unit = "kg"),
                product("p1", unit = "liter"),
                product("p2", unit = "kilo"),
                product("p3", visibleInOrder = false).copy(purchaseUnit = "dus"),
            ),
        )

        assertEquals(listOf("p1", "p2", "p3"), state.items.map { it.productId })
        assertEquals(listOf("kg", "pcs", "dus"), state.items.map { it.unit })
    }

    @Test
    fun commit_qty_drops_blank_or_zero_lines_and_formats_valid_values() {
        val state = base.addProducts(
            listOf(product("blank"), product("zero"), product("valid")),
        ).updateQty("blank", "  ").updateQty("zero", "0").updateQty("valid", "2.500")

        var next = state.commitQty("blank")
        next = next.commitQty("zero")
        next = next.commitQty("valid")

        assertEquals(listOf("valid"), next.items.map { it.productId })
        assertEquals("2,5", next.items.single().qtyText)
    }

    @Test
    fun validation_stops_at_the_first_field_and_dirty_state_ignores_ui_flags() {
        val blank = base
        assertTrue(blank.sameUserInput(blank.copy(submitted = true)))

        val submitted = blank.markSubmitted()
        assertEquals(PURCHASE_SUPPLIER_REQUIRED_MESSAGE, submitted.supplierError)
        assertEquals(PurchaseValidationTarget.Supplier, submitted.validate(100L).first?.target)

        val withSupplier = submitted.updateSupplier("Toko Sinar")
        assertFalse(withSupplier.supplierTouched.not())
        assertEquals(PurchaseValidationTarget.Items, withSupplier.validate(100L).first?.target)

        val withItem = withSupplier.addProducts(listOf(product("p1"))).updateQty("p1", "0")
        assertEquals(PurchaseValidationTarget.Item, withItem.validate(100L).first?.target)
        assertEquals("Qty harus lebih dari 0", withItem.validate(100L).first?.message)

        val priced = withItem.updateQty("p1", "2,5").updatePrice("p1", "17000")
        assertTrue(priced.validate(100L).isValid)
        assertEquals(42_500L, priced.itemsTotal)

        val tooMuchDiscount = priced.updateDiscount("50000")
        assertEquals(PurchaseValidationTarget.Discount, tooMuchDiscount.validate(100L).first?.target)
        assertEquals(PURCHASE_DISCOUNT_INVALID_MESSAGE, tooMuchDiscount.discountError)

        assertEquals(200, base.updateNote("x".repeat(250)).note.length)
        assertTrue(priced.sameUserInput(priced.copy(submitted = false)))
        assertFalse(priced.sameUserInput(priced.updatePrice("p1", "18000")))
    }
}
