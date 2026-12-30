package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.CameraProfileDao
import id.warung.monitor.core.database.CameraProfileEntity
import id.warung.monitor.core.database.CatalogDao
import id.warung.monitor.core.database.CatalogMetaEntity
import id.warung.monitor.core.database.CatalogProductEntity
import id.warung.monitor.core.database.DeviceSettingsDao
import id.warung.monitor.core.database.DeviceSettingsEntity
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.OrderDao
import id.warung.monitor.core.database.OrderEntity
import id.warung.monitor.core.database.OrderItemEntity
import id.warung.monitor.core.database.PaymentMethodDao
import id.warung.monitor.core.database.PaymentMethodEntity
import id.warung.monitor.core.database.PaymentMethodMetaEntity
import id.warung.monitor.core.database.PurchaseDao
import id.warung.monitor.core.database.PurchaseEntity
import id.warung.monitor.core.database.PurchaseItemEntity
import id.warung.monitor.core.database.StoreSettingsDao
import id.warung.monitor.core.database.StoreSettingsEntity
import id.warung.monitor.core.database.SyncDao
import id.warung.monitor.core.database.SyncTombstoneEntity
import id.warung.monitor.core.database.TableConfigRevisionDao
import id.warung.monitor.core.database.TableConfigRevisionEntity
import id.warung.monitor.core.database.newSyncUid
import id.warung.monitor.core.database.withRoomTransaction
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferEntry
import id.warung.monitor.feature.order.domain.TransferPurchase
import id.warung.monitor.feature.order.domain.TransferPurchaseItem
import id.warung.monitor.feature.order.domain.TransferRow
import id.warung.monitor.feature.order.domain.TransferTombstone
import id.warung.monitor.feature.order.domain.normalizeSupplierKey
import kotlin.time.Clock

/**
 * Executes the batches Rust already decided, in Room transactions.
 *
 * This is the only write path of an import, and Room stays the only writer of
 * the database (AGENTS.md section 4 point 6). There is no business logic here:
 * every entry arrives with its action, and a failure rolls the batch back so
 * the caller can resume from the last acknowledged batch.
 */
class TransferWriter(
    private val database: MonitorDatabase,
    private val orders: OrderDao = database.orders(),
    private val purchases: PurchaseDao = database.purchases(),
    private val catalog: CatalogDao = database.catalog(),
    private val paymentMethods: PaymentMethodDao = database.paymentMethods(),
    private val storeSettings: StoreSettingsDao = database.storeSettings(),
    private val deviceSettings: DeviceSettingsDao = database.deviceSettings(),
    private val cameraProfiles: CameraProfileDao = database.cameraProfiles(),
    private val tableRevisions: TableConfigRevisionDao = database.tableConfigRevisions(),
    private val sync: SyncDao = database.sync(),
    private val localDeviceId: suspend () -> String = { "" },
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val uidFactory: () -> String = { newSyncUid() },
) {

    /**
     * Runs [block] in one database transaction.
     *
     * Used by the "Ganti semua" import so a cancel rolls back everything
     * instead of leaving a prefix. Nested transactions are safe in Room: the
     * per-batch [write] joins this outer transaction.
     */
    suspend fun <T> inTransaction(block: suspend () -> T): T =
        database.withRoomTransaction { block() }

    /**
     * Writes one batch atomically.
     *
     * Returns the number of entries written. Throws when Room rejects a row;
     * the transaction is rolled back and nothing of the batch is kept.
     */
    suspend fun write(batch: TransferBatch): Int = database.withRoomTransaction {
        for (entry in batch.entries) {
            when (entry) {
                is TransferEntry.Delete -> deleteRow(entry.row)
                is TransferEntry.Insert, is TransferEntry.Replace -> writeRow(entry.row)
            }
        }
        batch.entries.size
    }

    private suspend fun writeRow(row: TransferRow) {
        when (row) {
            is TransferRow.Order -> writeOrder(row.row)
            is TransferRow.Purchase -> writePurchase(row.row)
            is TransferRow.PurchaseItem -> writePurchaseItem(row.row)
            is TransferRow.CatalogProduct -> {
                catalog.upsertAll(listOf(row.row.toEntity()))
                sync.deleteTombstone("catalog", row.row.id)
            }
            is TransferRow.CatalogMeta -> catalog.saveMeta(
                CatalogMetaEntity(id = row.row.id.toInt(), seeded = row.row.seeded),
            )
            is TransferRow.PaymentMethod -> {
                paymentMethods.upsertAll(listOf(row.row.toEntity()))
                sync.deleteTombstone("payment_methods", row.row.id)
            }
            is TransferRow.PaymentMethodMeta -> paymentMethods.saveMeta(
                PaymentMethodMetaEntity(id = row.row.id.toInt(), seeded = row.row.seeded),
            )
            is TransferRow.StoreSettings -> {
                storeSettings.save(row.row.toEntity())
                sync.deleteTombstone("store", "1")
            }
            is TransferRow.DeviceSettings -> deviceSettings.save(row.row.toEntity())
            is TransferRow.CameraProfile -> cameraProfiles.upsertAll(listOf(row.row.toEntity()))
            is TransferRow.TableRevision ->
                tableRevisions.insertImported(listOf(row.row.toEntity()))
            is TransferRow.Tombstone -> saveTombstone(row.row)
        }
    }

    private suspend fun deleteRow(row: TransferRow) {
        val tombstone = (row as? TransferRow.Tombstone)?.row
            ?: error("aksi hapus hanya berlaku untuk tombstone")
        when (tombstone.table) {
            "orders" -> orders.deleteByUid(tombstone.key)
            "purchases" -> {
                val existing = purchases.findByUid(tombstone.key)?.purchase
                if (existing != null) purchases.deleteItems(existing.id)
                purchases.deleteByUid(tombstone.key)
            }
            "catalog" -> catalog.delete(tombstone.key)
            "payment_methods" -> paymentMethods.delete(tombstone.key)
            "store" -> storeSettings.clear()
            else -> error("tabel tombstone tidak dikenal: ${tombstone.table}")
        }
        saveTombstone(tombstone)
    }

    private suspend fun saveTombstone(tombstone: TransferTombstone) {
        sync.saveTombstone(
            SyncTombstoneEntity(
                tableName = tombstone.table,
                rowKey = tombstone.key,
                deletedAt = tombstone.deletedAt,
                deviceId = tombstone.deviceId.ifBlank { localDeviceId() },
            ),
        )
    }

    private suspend fun writeOrder(order: id.warung.monitor.feature.order.domain.TransferOrder) {
        val existing = when {
            order.id > 0 -> orders.find(order.id)?.order
            order.uid.isNotBlank() -> orders.findByUid(order.uid)?.order
            else -> null
        }
        val uid = order.uid.ifBlank { existing?.uid ?: uidFactory() }
        val timestamp = order.updatedAt.takeIf { it > 0 } ?: now()
        val device = order.deviceId.ifBlank { localDeviceId() }
        val entity = order.toEntity(uid = uid, updatedAt = timestamp, updatedBy = device)
        val items = order.items.map { it.toEntity() }
        if (order.id == 0L && existing == null) {
            orders.insert(entity.copy(id = 0), items)
        } else {
            val localId = existing?.id ?: order.id
            orders.upsertImported(entity.copy(id = localId), items)
        }
        sync.deleteTombstone("orders", uid)
    }

    private suspend fun writePurchase(purchase: TransferPurchase) {
        val existing = when {
            purchase.id > 0 -> purchases.find(purchase.id)?.purchase
            purchase.uid.isNotBlank() -> purchases.findByUid(purchase.uid)?.purchase
            else -> null
        }
        val uid = purchase.uid.ifBlank { existing?.uid ?: uidFactory() }
        val timestamp = purchase.updatedAt.takeIf { it > 0 } ?: now()
        val device = purchase.deviceId.ifBlank { localDeviceId() }
        val entity = purchase.toEntity(
            uid = uid,
            supplierKey = normalizeSupplierKey(purchase.supplierName),
            updatedAt = timestamp,
            updatedBy = device,
        )
        val localId = existing?.id ?: purchase.id
        if (localId == 0L) {
            purchases.insertPurchase(entity.copy(id = 0))
        } else {
            val updated = purchases.replace(entity.copy(id = localId), emptyList())
            if (updated == 0) purchases.insertPurchase(entity.copy(id = 0))
        }
        sync.deleteTombstone("purchases", uid)
    }

    private suspend fun writePurchaseItem(item: TransferPurchaseItem) {
        val parentId = when {
            item.purchaseUid.isNotBlank() ->
                purchases.findByUid(item.purchaseUid)?.purchase?.id
            item.purchaseId > 0 -> purchases.find(item.purchaseId)?.purchase?.id
            else -> null
        } ?: error("pembelian induk tidak ditemukan untuk barang ${item.name}")
        purchases.insertItems(
            listOf(item.toEntity(purchaseId = parentId).copy(id = 0)),
        )
    }
}

private fun id.warung.monitor.feature.order.domain.TransferOrder.toEntity(
    uid: String,
    updatedAt: Long,
    updatedBy: String,
): OrderEntity =
    OrderEntity(
        id = id,
        uid = uid,
        customerName = customerName,
        customerPhone = customerPhone,
        dateText = dateText,
        mode = mode,
        paymentMethod = paymentMethod,
        instructions = instructions,
        discountIdr = discountIdr,
        shippingIdr = shippingIdr,
        taxPercent = taxPercent,
        customChargeAmount = customChargeAmount,
        customChargeDesc = customChargeDesc,
        grandTotal = grandTotal,
        createdAt = createdAt,
        updatedAt = updatedAt,
        updatedBy = updatedBy,
    )

private fun id.warung.monitor.feature.order.domain.TransferOrderItem.toEntity(): OrderItemEntity =
    OrderItemEntity(
        id = id,
        orderId = orderId,
        productId = productId,
        name = name,
        subtitle = subtitle,
        price = price,
        qty = qty.toInt(),
        badgeLabel = badgeLabel,
        position = position.toInt(),
    )

private fun id.warung.monitor.feature.order.domain.TransferCatalogProduct.toEntity():
    CatalogProductEntity =
    CatalogProductEntity(
        id = id,
        name = name,
        subtitle = subtitle,
        price = price,
        badgeLabel = badgeLabel,
        badgeColor1 = badgeColor1.toInt(),
        badgeColor2 = badgeColor2.toInt(),
        position = position.toInt(),
        showInReport = showInReport,
        visibleInOrder = visibleInOrder,
        purchaseUnit = purchaseUnit,
        updatedAt = updatedAt,
        updatedBy = deviceId,
    )

private fun TransferPurchase.toEntity(
    uid: String,
    supplierKey: String,
    updatedAt: Long,
    updatedBy: String,
): PurchaseEntity = PurchaseEntity(
    id = id,
    uid = uid,
    supplierName = supplierName,
    supplierKey = supplierKey,
    purchasedAt = purchasedAt,
    itemsTotal = itemsTotal,
    shippingIdr = shippingIdr,
    discountIdr = discountIdr,
    totalIdr = totalIdr,
    paidIdr = paidIdr,
    note = note,
    createdAt = createdAt,
    updatedAt = updatedAt,
    updatedBy = updatedBy,
)

private fun TransferPurchaseItem.toEntity(purchaseId: Long): PurchaseItemEntity =
    PurchaseItemEntity(
        id = id,
        purchaseId = purchaseId,
        productId = productId,
        name = name,
        unit = unit,
        qtyMilli = qtyMilli,
        unitPrice = unitPrice,
        subtotal = subtotal,
        position = position.toInt(),
    )

private fun id.warung.monitor.feature.order.domain.TransferPaymentMethod.toEntity():
    PaymentMethodEntity = PaymentMethodEntity(
    id = id,
    name = name,
    position = position.toInt(),
    updatedAt = updatedAt,
    updatedBy = deviceId,
)

private fun id.warung.monitor.feature.order.domain.TransferStoreSettings.toEntity():
    StoreSettingsEntity =
    StoreSettingsEntity(
        id = id.toInt(),
        name = name,
        phone = phone,
        tiktok = tiktok,
        showPhone = showPhone,
        showTiktok = showTiktok,
        timeZone = timeZone,
        logo = logo,
        showLogo = showLogo,
        updatedAt = updatedAt,
        updatedBy = deviceId,
    )

private fun id.warung.monitor.feature.order.domain.TransferDeviceSettings.toEntity():
    DeviceSettingsEntity =
    DeviceSettingsEntity(
        id = id.toInt(),
        inferenceFps = inferenceFps,
        intraThreads = intraThreads.toInt(),
        p95InferenceMs = p95InferenceMs,
        updatedAt = updatedAt,
    )

private fun id.warung.monitor.feature.order.domain.TransferCameraProfile.toEntity():
    CameraProfileEntity =
    CameraProfileEntity(
        id = id,
        label = label,
        sourceType = sourceType,
        host = host,
        port = port?.toInt(),
        streamPath = streamPath,
        username = username,
        createdAt = createdAt,
        updatedAt = updatedAt,
        lastOpenedAt = lastOpenedAt,
        monitoringEnabled = monitoringEnabled,
        deviceId = deviceId,
    )

private fun id.warung.monitor.feature.order.domain.TransferTableRevision.toEntity():
    TableConfigRevisionEntity =
    TableConfigRevisionEntity(
        id = 0,
        cameraId = cameraId,
        revision = revision,
        configJson = configJson,
        frameWidth = frameWidth.toInt(),
        frameHeight = frameHeight.toInt(),
        aspectRatio = aspectRatio,
        createdAt = createdAt,
    )
