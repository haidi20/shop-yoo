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
import id.warung.monitor.core.database.StoreSettingsDao
import id.warung.monitor.core.database.StoreSettingsEntity
import id.warung.monitor.core.database.TableConfigRevisionDao
import id.warung.monitor.core.database.TableConfigRevisionEntity
import id.warung.monitor.core.database.withRoomTransaction
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferRow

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
    private val catalog: CatalogDao = database.catalog(),
    private val paymentMethods: PaymentMethodDao = database.paymentMethods(),
    private val storeSettings: StoreSettingsDao = database.storeSettings(),
    private val deviceSettings: DeviceSettingsDao = database.deviceSettings(),
    private val cameraProfiles: CameraProfileDao = database.cameraProfiles(),
    private val tableRevisions: TableConfigRevisionDao = database.tableConfigRevisions(),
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
            when (val row = entry.row) {
                is TransferRow.Order -> orders.upsertImported(
                    order = row.row.toEntity(),
                    items = row.row.items.map { it.toEntity() },
                )
                is TransferRow.CatalogProduct -> catalog.upsertAll(listOf(row.row.toEntity()))
                is TransferRow.CatalogMeta -> catalog.saveMeta(
                    CatalogMetaEntity(id = row.row.id.toInt(), seeded = row.row.seeded),
                )
                is TransferRow.PaymentMethod ->
                    paymentMethods.upsertAll(listOf(row.row.toEntity()))
                is TransferRow.PaymentMethodMeta -> paymentMethods.saveMeta(
                    PaymentMethodMetaEntity(id = row.row.id.toInt(), seeded = row.row.seeded),
                )
                is TransferRow.StoreSettings -> storeSettings.save(row.row.toEntity())
                is TransferRow.DeviceSettings -> deviceSettings.save(row.row.toEntity())
                is TransferRow.CameraProfile -> cameraProfiles.upsertAll(listOf(row.row.toEntity()))
                is TransferRow.TableRevision ->
                    tableRevisions.insertImported(listOf(row.row.toEntity()))
            }
        }
        batch.entries.size
    }
}

private fun id.warung.monitor.feature.order.domain.TransferOrder.toEntity(): OrderEntity =
    OrderEntity(
        id = id,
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
    )

private fun id.warung.monitor.feature.order.domain.TransferPaymentMethod.toEntity():
    PaymentMethodEntity =
    PaymentMethodEntity(id = id, name = name, position = position.toInt())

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
