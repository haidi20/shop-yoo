package id.warung.monitor.feature.order.domain

import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Where the unit price in one purchase-form line came from. */
enum class PurchasePriceSource { Empty, Auto, Manual, Existing }

/** One editable product line in the supplier purchase form. */
data class PurchaseFormItem(
    val productId: String,
    val name: String,
    val unit: String,
    val qtyText: String = "",
    val priceDigits: String = "",
    val priceSource: PurchasePriceSource = PurchasePriceSource.Empty,
    val suggestion: PriceSuggestion? = null,
    val alternateSuggestion: PriceSuggestion? = null,
) {
    val qtyMilli: Long? get() = qtyToMilli(qtyText)
    val unitPrice: Long get() = moneyDigitsToLong(priceDigits)
    val subtotal: Long
        get() = qtyMilli?.takeIf { it > 0L }?.let { purchaseSubtotal(it, unitPrice) } ?: 0L
}

/** Pure state of the purchase form; Compose only renders and forwards events. */
data class PurchaseFormState(
    val purchasedDate: LocalDate,
    val supplierName: String = "",
    val items: List<PurchaseFormItem> = emptyList(),
    val shippingDigits: String = "",
    val discountDigits: String = "",
    val paidDigits: String = "",
    val note: String = "",
    val supplierTouched: Boolean = false,
    val submitted: Boolean = false,
) {
    val itemsTotal: Long
        get() = items.fold(0L) { total, item -> saturatingAdd(total, item.subtotal) }
    val shippingIdr: Long get() = moneyDigitsToLong(shippingDigits)
    val discountIdr: Long get() = moneyDigitsToLong(discountDigits)
    val paidIdr: Long get() = moneyDigitsToLong(paidDigits)
    val totalIdr: Long
        get() = (saturatingAdd(itemsTotal, shippingIdr) - discountIdr).coerceAtLeast(0L)
    val clampedPaid: Long get() = paidIdr.coerceIn(0L, totalIdr)
    val status: PurchasePaymentStatus get() = purchasePaymentStatus(totalIdr, clampedPaid)

    val supplierError: String?
        get() = if (
            (supplierTouched || submitted) && normalizeSupplierKey(supplierName).isEmpty()
        ) {
            PURCHASE_SUPPLIER_REQUIRED_MESSAGE
        } else {
            null
        }

    val discountError: String?
        get() = if (discountIdr > saturatingAdd(itemsTotal, shippingIdr)) {
            PURCHASE_DISCOUNT_INVALID_MESSAGE
        } else {
            null
        }

    fun addProducts(products: List<CatalogProduct>): PurchaseFormState {
        val existing = items.mapTo(mutableSetOf(), PurchaseFormItem::productId)
        val added = mutableListOf<PurchaseFormItem>()
        for (product in products) {
            if (!existing.add(product.id)) continue
            added +=
                PurchaseFormItem(
                    productId = product.id,
                    name = product.name,
                    unit = product.purchaseUnit.takeIf(::isCanonicalPurchaseUnit) ?: "pcs",
                )
        }
        return copy(items = items + added)
    }

    fun updateSupplier(value: String): PurchaseFormState = copy(
        supplierName = value,
        supplierTouched = true,
        items = items.map { it.copy(alternateSuggestion = null) },
    )

    fun updateQty(productId: String, raw: String): PurchaseFormState = replaceItem(productId) {
        it.copy(qtyText = sanitizeQtyDecimal(raw))
    }

    /** Blank and zero lines disappear when the field loses focus. */
    fun commitQty(productId: String): PurchaseFormState {
        val item = items.firstOrNull { it.productId == productId } ?: return this
        if (item.qtyText.isBlank()) return copy(items = items.filterNot { it.productId == productId })
        val milli = qtyToMilli(item.qtyText)
        return when {
            milli == 0L -> copy(items = items.filterNot { it.productId == productId })
            milli != null -> replaceItem(productId) { it.copy(qtyText = formatQtyMilli(milli)) }
            else -> this
        }
    }

    fun updatePrice(productId: String, raw: String): PurchaseFormState = replaceItem(productId) {
        it.copy(
            priceDigits = normalizeMoneyDigits(raw),
            priceSource = PurchasePriceSource.Manual,
            suggestion = null,
            alternateSuggestion = null,
        )
    }

    fun updateUnit(productId: String, unit: String): PurchaseFormState {
        if (!isCanonicalPurchaseUnit(unit)) return this
        return replaceItem(productId) { item ->
            if (item.priceSource == PurchasePriceSource.Empty ||
                item.priceSource == PurchasePriceSource.Auto
            ) {
                item.copy(
                    unit = unit,
                    priceDigits = "",
                    priceSource = PurchasePriceSource.Empty,
                    suggestion = null,
                    alternateSuggestion = null,
                )
            } else {
                item.copy(unit = unit, alternateSuggestion = null)
            }
        }
    }

    /**
     * Applies a lookup only while the field is still empty or auto-filled.
     * A price typed by the cashier is never replaced by this method.
     */
    fun applyAutoSuggestion(
        productId: String,
        unit: String,
        suggestion: PriceSuggestion?,
    ): PurchaseFormState {
        val item = items.firstOrNull { it.productId == productId } ?: return this
        if (item.unit != unit) return this
        if (item.priceSource != PurchasePriceSource.Empty &&
            item.priceSource != PurchasePriceSource.Auto
        ) {
            return this
        }
        if (suggestion == null) {
            return if (item.priceSource == PurchasePriceSource.Auto) {
                replaceItem(productId) {
                    it.copy(
                        priceDigits = "",
                        priceSource = PurchasePriceSource.Empty,
                        suggestion = null,
                    )
                }
            } else {
                this
            }
        }
        return replaceItem(productId) {
            it.copy(
                priceDigits = suggestion.priceIdr.toString(),
                priceSource = PurchasePriceSource.Auto,
                suggestion = suggestion,
                alternateSuggestion = null,
            )
        }
    }

    fun setAlternateSuggestion(productId: String, suggestion: PriceSuggestion?): PurchaseFormState =
        replaceItem(productId) { item ->
            if (item.priceSource != PurchasePriceSource.Manual) return@replaceItem item
            val value = suggestion?.takeIf { it.priceIdr != item.unitPrice }
            item.copy(alternateSuggestion = value)
        }

    fun applyAlternateSuggestion(productId: String): PurchaseFormState = replaceItem(productId) {
        val suggestion = it.alternateSuggestion ?: return@replaceItem it
        it.copy(
            priceDigits = suggestion.priceIdr.toString(),
            priceSource = PurchasePriceSource.Manual,
            suggestion = null,
            alternateSuggestion = null,
        )
    }

    fun updateShipping(raw: String): PurchaseFormState =
        copy(shippingDigits = normalizeMoneyDigits(raw))

    fun updateDiscount(raw: String): PurchaseFormState =
        copy(discountDigits = normalizeMoneyDigits(raw))

    fun updatePaid(raw: String): PurchaseFormState =
        copy(paidDigits = normalizeMoneyDigits(raw))

    fun updateNote(value: String): PurchaseFormState = copy(note = value.take(200))

    fun removeItem(productId: String): PurchaseFormState =
        copy(items = items.filterNot { it.productId == productId })

    fun markSubmitted(): PurchaseFormState = copy(submitted = true)

    fun toDraft(purchasedAt: Long): PurchaseDraft = PurchaseDraft(
        supplierName = supplierName.trim(),
        purchasedAt = purchasedAt,
        items = items.map { item ->
            PurchaseDraftItem(
                productId = item.productId,
                name = item.name,
                unit = item.unit,
                qtyMilli = item.qtyMilli ?: 0L,
                unitPrice = item.unitPrice,
            )
        },
        shippingIdr = shippingIdr,
        discountIdr = discountIdr,
        paidIdr = paidIdr,
        note = note,
    )

    fun validate(purchasedAt: Long): PurchaseValidation = validatePurchaseDraft(toDraft(purchasedAt))

    fun sameUserInput(other: PurchaseFormState): Boolean =
        supplierName == other.supplierName &&
            purchasedDate == other.purchasedDate &&
            shippingDigits == other.shippingDigits &&
            discountDigits == other.discountDigits &&
            paidDigits == other.paidDigits &&
            note == other.note &&
            items.map(PurchaseFormItem::userInputKey) == other.items.map(PurchaseFormItem::userInputKey)

    private fun replaceItem(
        productId: String,
        transform: (PurchaseFormItem) -> PurchaseFormItem,
    ): PurchaseFormState = copy(
        items = items.map { item -> if (item.productId == productId) transform(item) else item },
    )
}

private data class PurchaseItemInputKey(
    val productId: String,
    val unit: String,
    val qtyText: String,
    val priceDigits: String,
    val priceSource: PurchasePriceSource,
)

private fun PurchaseFormItem.userInputKey(): PurchaseItemInputKey = PurchaseItemInputKey(
    productId = productId,
    unit = unit,
    qtyText = qtyText,
    priceDigits = priceDigits,
    priceSource = priceSource,
)

/** Builds the form state for a new purchase or an existing row ready to edit. */
fun purchaseFormStateFor(
    purchase: Purchase?,
    today: LocalDate,
    zone: TimeZone,
): PurchaseFormState {
    if (purchase == null) return PurchaseFormState(purchasedDate = today)
    return PurchaseFormState(
        purchasedDate = Instant.fromEpochMilliseconds(purchase.purchasedAt)
            .toLocalDateTime(zone)
            .date,
        supplierName = purchase.supplierName,
        items = purchase.items.map { item ->
            PurchaseFormItem(
                productId = item.productId,
                name = item.name,
                unit = item.unit,
                qtyText = formatQtyMilli(item.qtyMilli),
                priceDigits = item.unitPrice.toString(),
                priceSource = PurchasePriceSource.Existing,
            )
        },
        shippingDigits = purchase.shippingIdr.takeIf { it > 0L }?.toString().orEmpty(),
        discountDigits = purchase.discountIdr.takeIf { it > 0L }?.toString().orEmpty(),
        paidDigits = purchase.paidIdr.takeIf { it > 0L }?.toString().orEmpty(),
        note = purchase.note,
    )
}
