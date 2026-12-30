package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.PurchaseDao
import id.warung.monitor.core.database.PurchaseEntity
import id.warung.monitor.core.database.PurchaseItemEntity
import id.warung.monitor.core.database.PurchasePriceRow
import id.warung.monitor.core.database.PurchaseWithItems
import id.warung.monitor.core.database.RecentSupplier
import id.warung.monitor.core.database.SyncTombstoneRecorder
import id.warung.monitor.core.database.newSyncUid
import id.warung.monitor.core.database.nextSyncTimestamp
import id.warung.monitor.feature.order.domain.Purchase
import id.warung.monitor.feature.order.domain.PurchaseDraft
import id.warung.monitor.feature.order.domain.PurchaseItem
import id.warung.monitor.feature.order.domain.normalizeSupplierKey
import id.warung.monitor.feature.order.domain.purchaseSubtotal
import id.warung.monitor.feature.order.domain.validatePurchaseDraft
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlin.time.Clock

data class SupplierSuggestion(
    val name: String,
    val key: String,
    val newestAt: Long,
)

interface PurchaseRepository {
    fun observeAll(): Flow<List<Purchase>>
    suspend fun load(id: Long): Purchase?
    suspend fun save(draft: PurchaseDraft, id: Long? = null): Long
    suspend fun delete(id: Long): Boolean
    suspend fun recentSuppliers(limit: Int = 20): List<SupplierSuggestion>
    suspend fun priceHistory(productId: String, unit: String, limit: Int = 8): List<PurchasePriceRow>
    suspend fun countWithoutSupplier(): Int
}

class RoomPurchaseRepository(
    private val dao: PurchaseDao,
    private val syncTombstones: SyncTombstoneRecorder? = null,
    private val uidFactory: () -> String = { newSyncUid() },
    private val deviceId: suspend () -> String = { "" },
    private val onLocalChange: suspend () -> Unit = {},
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : PurchaseRepository {

    override fun observeAll(): Flow<List<Purchase>> =
        dao.observeAll().map { rows -> rows.map(PurchaseWithItems::toDomain) }

    override suspend fun load(id: Long): Purchase? = dao.find(id)?.toDomain()

    override suspend fun save(draft: PurchaseDraft, id: Long?): Long {
        val normalized = draft.copy(
            supplierName = draft.supplierName.trim(),
            note = draft.note.trim(),
        )
        val validation = validatePurchaseDraft(normalized)
        require(validation.isValid) { validation.first?.message ?: "Pembelian tidak valid" }
        val supplierKey = normalizeSupplierKey(normalized.supplierName)
        require(supplierKey.isNotEmpty()) { "Pemasok wajib diisi" }

        val existing = id?.let { dao.find(it)?.purchase }
        val uid = existing?.uid ?: uidFactory()
        val timestamp = nextSyncTimestamp(
            now = now(),
            existing = existing?.updatedAt ?: 0L,
            tombstones = syncTombstones,
            tableName = "purchases",
            rowKey = uid,
        )
        val itemsTotal = normalized.itemsTotal
        val total = (itemsTotal + normalized.shippingIdr - normalized.discountIdr)
            .coerceAtLeast(0L)
        val entity = PurchaseEntity(
            id = id ?: 0L,
            uid = uid,
            supplierName = normalized.supplierName,
            supplierKey = supplierKey,
            purchasedAt = normalized.purchasedAt,
            itemsTotal = itemsTotal,
            shippingIdr = normalized.shippingIdr,
            discountIdr = normalized.discountIdr,
            totalIdr = total,
            paidIdr = normalized.paidIdr.coerceIn(0L, total),
            note = normalized.note,
            createdAt = existing?.createdAt ?: timestamp,
            updatedAt = timestamp,
            updatedBy = deviceId(),
        )
        val items = normalized.items.mapIndexed { index, item ->
            PurchaseItemEntity(
                purchaseId = id ?: 0L,
                productId = item.productId,
                name = item.name.trim(),
                unit = item.unit,
                qtyMilli = item.qtyMilli,
                unitPrice = item.unitPrice,
                subtotal = purchaseSubtotal(item.qtyMilli, item.unitPrice),
                position = index,
            )
        }
        val savedId = if (id == null) {
            dao.insert(entity, items)
        } else if (existing != null && dao.replace(entity, items) > 0) {
            id
        } else {
            dao.insert(entity.copy(id = 0L), items)
        }
        onLocalChange()
        return savedId
    }

    override suspend fun delete(id: Long): Boolean {
        val existing = dao.find(id)?.purchase
        if (dao.delete(id) <= 0) return false
        if (existing != null) {
            syncTombstones?.record(
                tableName = "purchases",
                rowKey = existing.uid,
                deletedAt = nextSyncTimestamp(now(), existing.updatedAt),
                deviceId = deviceId(),
            )
        }
        onLocalChange()
        return true
    }

    override suspend fun recentSuppliers(limit: Int): List<SupplierSuggestion> =
        if (limit <= 0) emptyList() else dao.recentSuppliers(limit).map(RecentSupplier::toDomain)

    override suspend fun priceHistory(
        productId: String,
        unit: String,
        limit: Int,
    ): List<PurchasePriceRow> = if (limit <= 0) emptyList() else dao.priceHistory(productId, unit, limit)

    override suspend fun countWithoutSupplier(): Int = dao.countWithoutSupplier()
}

private fun PurchaseWithItems.toDomain(): Purchase = Purchase(
    id = purchase.id,
    uid = purchase.uid,
    supplierName = purchase.supplierName,
    supplierKey = purchase.supplierKey,
    purchasedAt = purchase.purchasedAt,
    itemsTotal = purchase.itemsTotal,
    shippingIdr = purchase.shippingIdr,
    discountIdr = purchase.discountIdr,
    totalIdr = purchase.totalIdr,
    paidIdr = purchase.paidIdr,
    note = purchase.note,
    createdAt = purchase.createdAt,
    updatedAt = purchase.updatedAt,
    updatedBy = purchase.updatedBy,
    items = items.sortedBy { it.position }.map { item ->
        PurchaseItem(
            id = item.id,
            productId = item.productId,
            name = item.name,
            unit = item.unit,
            qtyMilli = item.qtyMilli,
            unitPrice = item.unitPrice,
            subtotal = item.subtotal,
            position = item.position,
        )
    },
)

private fun RecentSupplier.toDomain(): SupplierSuggestion = SupplierSuggestion(
    name = supplierName,
    key = supplierKey,
    newestAt = newest,
)
