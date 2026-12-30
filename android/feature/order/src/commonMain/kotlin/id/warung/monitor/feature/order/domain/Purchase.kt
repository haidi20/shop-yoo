package id.warung.monitor.feature.order.domain

enum class PurchasePaymentStatus { Paid, Partial, Unpaid }

/** One day of the purchase summary. */
data class PurchaseDailyTotal(
    val date: String,
    val purchaseCount: Int,
    val spend: Long,
)

/** Totals for the purchase screen, computed by Rust. */
data class PurchaseReport(
    val purchaseCount: Int,
    val totalSpend: Long,
    val totalPaid: Long,
    val outstanding: Long,
    val daily: List<PurchaseDailyTotal>,
)

/** Where a suggested purchase price came from. */
enum class PriceSuggestionMatch { SameSupplier, OtherSupplier }

/** Newest paid price for one catalog product and unit. */
data class PriceSuggestion(
    val priceIdr: Long,
    val supplierName: String,
    val purchasedAt: Long,
    val matchKind: PriceSuggestionMatch,
)

/** One product/unit pair whose last paid price is wanted. */
data class PriceLookup(
    val productId: String,
    val unit: String,
)

/** Rust-backed purchase summary and supplier price suggestion. */
interface PurchaseEngine {
    fun summarizeFromDb(dbPath: String, period: ReportPeriod): PurchaseReport

    fun suggestPriceFromDb(
        dbPath: String,
        productId: String,
        unit: String,
        supplierKey: String,
    ): PriceSuggestion?

    /**
     * Resolves several product/unit pairs with one database open.
     *
     * The result is aligned with [lookups]; `null` means that pair has no paid
     * history. Engines that only implement the single lookup still work
     * through this default, but they pay one open per pair.
     */
    fun suggestPricesFromDb(
        dbPath: String,
        lookups: List<PriceLookup>,
        supplierKey: String,
    ): List<PriceSuggestion?> = lookups.map {
        suggestPriceFromDb(dbPath, it.productId, it.unit, supplierKey)
    }
}

fun purchasePaymentStatus(total: Long, paid: Long): PurchasePaymentStatus = when {
    paid >= total -> PurchasePaymentStatus.Paid
    paid <= 0L -> PurchasePaymentStatus.Unpaid
    else -> PurchasePaymentStatus.Partial
}

data class PurchaseItem(
    val id: Long = 0,
    val productId: String,
    val name: String,
    val unit: String,
    val qtyMilli: Long,
    val unitPrice: Long,
    val subtotal: Long,
    val position: Int,
)

data class PurchaseDraftItem(
    val productId: String,
    val name: String,
    val unit: String,
    val qtyMilli: Long,
    val unitPrice: Long,
)

data class Purchase(
    val id: Long,
    val uid: String,
    val supplierName: String,
    val supplierKey: String,
    val purchasedAt: Long,
    val itemsTotal: Long,
    val shippingIdr: Long,
    val discountIdr: Long,
    val totalIdr: Long,
    val paidIdr: Long,
    val note: String,
    val createdAt: Long,
    val updatedAt: Long,
    val updatedBy: String,
    val items: List<PurchaseItem>,
) {
    val status: PurchasePaymentStatus get() = purchasePaymentStatus(totalIdr, paidIdr)
    val outstanding: Long get() = (totalIdr - paidIdr).coerceAtLeast(0L)
}

data class PurchaseDraft(
    val supplierName: String,
    val purchasedAt: Long,
    val items: List<PurchaseDraftItem>,
    val shippingIdr: Long = 0L,
    val discountIdr: Long = 0L,
    val paidIdr: Long = 0L,
    val note: String = "",
) {
    val itemsTotal: Long
        get() = items.fold(0L) { total, item ->
            saturatingAdd(total, purchaseSubtotal(item.qtyMilli, item.unitPrice))
        }
    val total: Long
        get() = (saturatingAdd(itemsTotal, shippingIdr) - discountIdr).coerceAtLeast(0L)
    val clampedPaid: Long get() = paidIdr.coerceIn(0L, total)
    val status: PurchasePaymentStatus get() = purchasePaymentStatus(total, clampedPaid)
}

enum class PurchaseValidationTarget { Supplier, Items, Item, Discount, Note }

data class PurchaseFieldError(
    val target: PurchaseValidationTarget,
    val message: String,
    val itemIndex: Int? = null,
)

data class PurchaseValidation(
    val errors: List<PurchaseFieldError>,
) {
    val isValid: Boolean get() = errors.isEmpty()
    val first: PurchaseFieldError? get() = errors.firstOrNull()
}

const val PURCHASE_SUPPLIER_REQUIRED_MESSAGE: String = "Pemasok wajib diisi"
const val PURCHASE_ITEMS_REQUIRED_MESSAGE: String = "Tambahkan minimal satu barang"
const val PURCHASE_DISCOUNT_INVALID_MESSAGE: String =
    "Diskon tidak boleh melebihi subtotal dan ongkir"
const val PURCHASE_NOTE_TOO_LONG_MESSAGE: String = "Catatan maksimal 200 karakter"
const val PURCHASE_TOTAL_TOO_LARGE_MESSAGE: String = "Total belanja terlalu besar"

fun validatePurchaseDraft(draft: PurchaseDraft): PurchaseValidation {
    val errors = mutableListOf<PurchaseFieldError>()
    if (draft.supplierName.trim().isEmpty() || normalizeSupplierKey(draft.supplierName).isEmpty()) {
        errors += PurchaseFieldError(
            PurchaseValidationTarget.Supplier,
            PURCHASE_SUPPLIER_REQUIRED_MESSAGE,
        )
    }
    if (draft.items.isEmpty()) {
        errors += PurchaseFieldError(PurchaseValidationTarget.Items, PURCHASE_ITEMS_REQUIRED_MESSAGE)
    }
    draft.items.forEachIndexed { index, item ->
        when {
            item.qtyMilli !in 1..MAX_QTY_MILLI -> errors += PurchaseFieldError(
                PurchaseValidationTarget.Item,
                "Qty harus lebih dari 0",
                index,
            )
            !isCanonicalPurchaseUnit(item.unit) -> errors += PurchaseFieldError(
                PurchaseValidationTarget.Item,
                "Satuan tidak dikenal",
                index,
            )
            item.unitPrice < 0L -> errors += PurchaseFieldError(
                PurchaseValidationTarget.Item,
                "Harga tidak valid",
                index,
            )
            purchaseSubtotal(item.qtyMilli, item.unitPrice) == Long.MAX_VALUE -> errors +=
                PurchaseFieldError(
                    PurchaseValidationTarget.Item,
                    "Subtotal terlalu besar",
                    index,
                )
        }
    }
    val itemsAndShipping = saturatingAdd(draft.itemsTotal, draft.shippingIdr)
    if (draft.shippingIdr < 0L || draft.discountIdr < 0L) {
        errors += PurchaseFieldError(
            PurchaseValidationTarget.Discount,
            "Biaya tidak valid",
        )
    } else if (draft.itemsTotal == Long.MAX_VALUE || itemsAndShipping == Long.MAX_VALUE) {
        errors += PurchaseFieldError(
            PurchaseValidationTarget.Items,
            PURCHASE_TOTAL_TOO_LARGE_MESSAGE,
        )
    } else if (draft.discountIdr > itemsAndShipping) {
        errors += PurchaseFieldError(
            PurchaseValidationTarget.Discount,
            PURCHASE_DISCOUNT_INVALID_MESSAGE,
        )
    }
    if (draft.note.length > 200) {
        errors += PurchaseFieldError(PurchaseValidationTarget.Note, PURCHASE_NOTE_TOO_LONG_MESSAGE)
    }
    return PurchaseValidation(errors)
}
