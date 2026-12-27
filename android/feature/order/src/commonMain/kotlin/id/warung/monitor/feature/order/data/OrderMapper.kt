package id.warung.monitor.feature.order.data

import androidx.compose.ui.graphics.Color
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderItemEntity
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.CustomerInfo
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.OrderScreenMode
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
import id.warung.monitor.feature.order.domain.formatDayAndClock
import kotlinx.datetime.TimeZone

/**
 * Maps the screen state to Room rows and back.
 *
 * Colors are not stored: a badge is rebuilt from the product id when the item
 * still exists in the default catalog, otherwise from a neutral gradient, so
 * reopening an old order never depends on a deleted custom item.
 */
object OrderMapper {

    fun toEntity(state: CreateOrderUiState, id: Long, now: Long, createdAt: Long = now): OrderEntity =
        OrderEntity(
            id = id,
            customerName = state.customer.name,
            customerPhone = state.customer.phone,
            dateText = state.customer.dateText,
            mode = state.mode.name,
            paymentMethod = state.paymentMethod,
            instructions = state.customInstructions,
            discountIdr = state.discountIdr,
            shippingIdr = state.shippingIdr,
            taxPercent = state.taxPercent,
            customChargeAmount = state.customChargeAmount,
            customChargeDesc = state.customChargeDesc,
            grandTotal = state.grandTotal,
            createdAt = createdAt,
            updatedAt = now,
        )

    fun toItemEntities(state: CreateOrderUiState): List<OrderItemEntity> =
        state.selectedItems.mapIndexed { index, item ->
            OrderItemEntity(
                orderId = 0,
                productId = item.product.id,
                name = item.product.name,
                subtitle = item.product.subtitle,
                price = item.product.price,
                qty = item.qty,
                badgeLabel = item.product.badgeLabel,
                position = index,
            )
        }

    /**
     * Rebuilds the screen state; the saved order id is returned separately.
     *
     * [catalog] is the saved product catalog when the caller has it. A line
     * whose product was renamed or deleted since the order was saved still
     * keeps its own stored name, subtitle, price and badge label.
     */
    fun toState(
        saved: OrderWithItems,
        catalog: List<CatalogProduct> = defaultPempekCatalog(),
        zone: TimeZone = TimeZoneSetting.DEFAULT.zone,
    ): Pair<Long, CreateOrderUiState> {
        val order = saved.order
        val byId = catalog.associateBy { it.id }
        val items = saved.items.sortedBy { it.position }.map { line ->
            OrderItem(
                product = byId[line.productId]?.let { base ->
                    base.copy(name = line.name, subtitle = line.subtitle, price = line.price)
                } ?: CatalogProduct(
                    id = line.productId,
                    name = line.name,
                    subtitle = line.subtitle,
                    price = line.price,
                    badgeColor1 = Color(0xFF4CAF50),
                    badgeColor2 = Color(0xFF1B5E20),
                    badgeLabel = line.badgeLabel,
                ),
                qty = line.qty,
            )
        }
        val state = CreateOrderUiState(
            customer = CustomerInfo(
                name = order.customerName,
                phone = order.customerPhone,
                // The stored instant is the truth. Rebuilding the label in the
                // store's zone keeps an edited order's clock time, so picking
                // another day moves the day only.
                dateText = formatDayAndClock(order.createdAt, zone),
                orderInstant = order.createdAt,
            ),
            mode = OrderScreenMode.entries.firstOrNull { it.name == order.mode }
                ?: OrderScreenMode.CatalogOrder,
            catalog = items.map { it.product } + catalog.filter { base ->
                items.none { it.product.id == base.id }
            },
            selectedItems = items,
            customChargeAmount = order.customChargeAmount,
            customChargeDesc = order.customChargeDesc,
            discountIdr = order.discountIdr,
            shippingIdr = order.shippingIdr,
            taxPercent = order.taxPercent,
            paymentMethod = order.paymentMethod,
            customInstructions = order.instructions,
        )
        return order.id to state
    }

    /**
     * State used when a saved order is shared again.
     *
     * The stored instant is UTC; the receipt date is shown in the store's zone
     * instead of the text captured when the order was typed.
     */
    fun toReceiptState(
        saved: OrderWithItems,
        store: StoreSettings,
        catalog: List<CatalogProduct> = defaultPempekCatalog(),
    ): CreateOrderUiState = toState(saved, catalog, store.timeZone.zone).second
}
