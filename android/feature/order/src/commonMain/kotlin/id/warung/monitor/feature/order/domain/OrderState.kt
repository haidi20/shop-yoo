package id.warung.monitor.feature.order.domain

import androidx.compose.ui.graphics.Color
import kotlin.time.Clock
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Customer picked from contacts or typed manually.
 *
 * [dateText] is the label on the form and on the receipt. [orderInstant] is
 * only set when the cashier picked a day on the date row; null keeps the usual
 * instant ("now" for a new order, `created_at` for an edit), so the form
 * behaves exactly as before until the row is tapped.
 */
data class CustomerInfo(
    val name: String = "",
    val phone: String = "",
    val dateText: String = defaultDateText(),
    /** Instant the cashier picked; null keeps the stored instant untouched. */
    val orderInstant: Long? = null,
)

/** One product in the catalog; thumbnails are drawn, never loaded from disk. */
data class CatalogProduct(
    val id: String,
    val name: String,
    val subtitle: String? = null,
    val price: Long,
    val badgeColor1: Color,
    val badgeColor2: Color,
    val badgeLabel: String,
    /**
     * Whether the Products report counts this product. Off hides it from that
     * tab only; ordering and the receipt are unaffected.
     */
    val showInReport: Boolean = true,
    /** Materials stay available for purchases but not on the order form. */
    val visibleInOrder: Boolean = true,
    /** Default purchasing unit selected when this product is added. */
    val purchaseUnit: String = "pcs",
)

data class OrderItem(
    val product: CatalogProduct,
    val qty: Int,
)

enum class OrderScreenMode { CatalogOrder, ChargeWithoutCatalog }

/**
 * Whole screen state for the Create order feature.
 *
 * Totals are computed here, never inside a composable, so the receipt text,
 * the bottom bar and the tests all read the same numbers.
 */
data class CreateOrderUiState(
    val customer: CustomerInfo = CustomerInfo(),
    val mode: OrderScreenMode = OrderScreenMode.CatalogOrder,
    val catalog: List<CatalogProduct> = defaultPempekCatalog(),
    val selectedItems: List<OrderItem> = emptyList(),
    val customChargeAmount: String = "",
    val customChargeDesc: String = "",
    val discountIdr: String = "",
    val shippingIdr: String = "",
    val taxPercent: String = "",
    val paymentMethod: String = "",
    val customInstructions: String = "",
    val showAddItemsModal: Boolean = false,
    val showCustomItemModal: Boolean = false,
    val showAdditionalChargesModal: Boolean = false,
    val showPaymentModal: Boolean = false,
) {
    val itemsSubtotal: Long
        get() = selectedItems.fold(0L) { total, item ->
            saturatingAdd(total, saturatingMultiply(item.product.price, item.qty.toLong()))
        }

    val activeSubtotal: Long
        get() = if (mode == OrderScreenMode.ChargeWithoutCatalog) {
            customChargeAmount.toLongOrNull() ?: 0L
        } else {
            itemsSubtotal
        }

    val discountValue: Long
        get() = discountIdr.toLongOrNull() ?: 0L

    val shippingValue: Long
        get() = shippingIdr.toLongOrNull() ?: 0L

    val taxValue: Long
        get() {
            val afterDiscount = saturatingSub(activeSubtotal, discountValue)
            val percent = taxPercent.replace(",", ".").toDoubleOrNull() ?: 0.0
            if (!percent.isFinite() || percent <= 0.0) return 0L
            val fraction = (percent / 100.0).takeIf { it.isFinite() } ?: return Long.MAX_VALUE
            val raw = afterDiscount.toDouble() * fraction
            return when {
                raw >= Long.MAX_VALUE.toDouble() -> Long.MAX_VALUE
                raw <= 0.0 -> 0L
                else -> raw.toLong()
            }
        }

    val grandTotal: Long
        get() {
            val afterDiscount = saturatingSub(activeSubtotal, discountValue)
            return saturatingAdd(saturatingAdd(afterDiscount, shippingValue), taxValue)
        }

    val canSendOrder: Boolean
        get() = if (mode == OrderScreenMode.ChargeWithoutCatalog) {
            (customChargeAmount.toLongOrNull() ?: 0L) > 0L
        } else {
            selectedItems.isNotEmpty()
        }

    fun increase(productId: String): CreateOrderUiState {
        val current = selectedItems.firstOrNull { it.product.id == productId }?.qty ?: 0
        return setQty(productId, current + 1)
    }

    fun decrease(productId: String): CreateOrderUiState {
        val current = selectedItems.firstOrNull { it.product.id == productId }?.qty ?: return this
        return setQty(productId, current - 1)
    }

    /**
     * Single path for every qty change (stepper or keyboard). 0 removes the
     * line, values are clamped to [MAX_QTY], and an unknown product is added
     * from the catalog when its qty is positive.
     */
    fun setQty(productId: String, qty: Int): CreateOrderUiState {
        val clamped = qty.coerceIn(0, MAX_QTY)
        val without = selectedItems.filterNot { it.product.id == productId }
        if (clamped == 0) return copy(selectedItems = without)
        val existing = selectedItems.firstOrNull { it.product.id == productId }
        val updated = if (existing != null) {
            existing.copy(qty = clamped)
        } else {
            val product = catalog.firstOrNull { it.id == productId } ?: return this
            OrderItem(product, clamped)
        }
        return copy(selectedItems = without + updated)
    }

    fun addCustomItem(product: CatalogProduct): CreateOrderUiState = copy(
        catalog = listOf(product) + catalog,
        selectedItems = selectedItems + OrderItem(product, 1),
    )

    /**
     * Replaces the available catalog with the saved one.
     *
     * Selected lines are kept: an item already added to the order stays even
     * when its product was renamed or deleted from the catalog meanwhile.
     */
    fun replaceCatalog(products: List<CatalogProduct>): CreateOrderUiState = copy(
        catalog = products + selectedItems.map { it.product }.filter { selected ->
            products.none { it.id == selected.id }
        },
    )
}

/**
 * Today's date and time label. It is display text only; the stored timestamp
 * (`created_at`) is the UTC instant used for sorting and the time zone aware
 * history.
 */
fun defaultDateText(
    dateTime: LocalDateTime = Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()),
): String = formatIndonesianDayAndClock(dateTime)

/** Default Cemilin Pempek Samarinda catalog. */
fun defaultPempekCatalog(): List<CatalogProduct> = listOf(
    CatalogProduct(
        id = "1",
        name = "Pempek bulat",
        price = 80_000L,
        badgeColor1 = Color(0xFFD6A874),
        badgeColor2 = Color(0xFF7D5836),
        badgeLabel = "PB",
    ),
    CatalogProduct(
        id = "2",
        name = "Pempek siomay (pemsoy)",
        price = 50_000L,
        badgeColor1 = Color(0xFFC29B6B),
        badgeColor2 = Color(0xFF5D432C),
        badgeLabel = "PS",
    ),
    CatalogProduct(
        id = "3",
        name = "Extra cuko 250ml (bulat, selam, lenjer)",
        price = 15_000L,
        badgeColor1 = Color(0xFF5A2D18),
        badgeColor2 = Color(0xFF2B1309),
        badgeLabel = "250ml",
    ),
    CatalogProduct(
        id = "4",
        name = "Extra cuko 150ml (pemsoy)",
        price = 9_000L,
        badgeColor1 = Color(0xFF6B371E),
        badgeColor2 = Color(0xFF34180B),
        badgeLabel = "150ml",
    ),
    CatalogProduct(
        id = "5",
        name = "Kentang Mustofa (PESAN DULU)",
        subtitle = "2 varian",
        price = 87_000L,
        badgeColor1 = Color(0xFFE0A952),
        badgeColor2 = Color(0xFF8C5A19),
        badgeLabel = "KM",
    ),
    CatalogProduct(
        id = "6",
        name = "Kapal selam (isi telur)",
        subtitle = "± 900 gram",
        price = 87_000L,
        badgeColor1 = Color(0xFFD9C3A3),
        badgeColor2 = Color(0xFF7A6852),
        badgeLabel = "KS",
    ),
    CatalogProduct(
        id = "7",
        name = "Pempek lenjer",
        subtitle = "±900 gram",
        price = 85_000L,
        badgeColor1 = Color(0xFFCBB18B),
        badgeColor2 = Color(0xFF6E5B41),
        badgeLabel = "PL",
    ),
)

/** `0` prefix becomes `62`; an existing `62` prefix is kept. */
fun normalizePhoneTo62(raw: String): String {
    val digits = raw.filter { it.isDigit() }
    return when {
        digits.startsWith("0") -> "62" + digits.substring(1)
        digits.startsWith("62") -> digits
        digits.isNotEmpty() -> "62$digits"
        else -> ""
    }
}
