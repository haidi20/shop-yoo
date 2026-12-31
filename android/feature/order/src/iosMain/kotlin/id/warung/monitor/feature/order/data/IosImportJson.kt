package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferCameraProfile
import id.warung.monitor.feature.order.domain.TransferCatalogMeta
import id.warung.monitor.feature.order.domain.TransferCatalogProduct
import id.warung.monitor.feature.order.domain.TransferConflict
import id.warung.monitor.feature.order.domain.TransferConflictWinner
import id.warung.monitor.feature.order.domain.TransferCounts
import id.warung.monitor.feature.order.domain.TransferDeviceSettings
import id.warung.monitor.feature.order.domain.TransferEntry
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferLineError
import id.warung.monitor.feature.order.domain.TransferOrder
import id.warung.monitor.feature.order.domain.TransferOrderItem
import id.warung.monitor.feature.order.domain.TransferPaymentMethod
import id.warung.monitor.feature.order.domain.TransferPaymentMethodMeta
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferPurchase
import id.warung.monitor.feature.order.domain.TransferPurchaseItem
import id.warung.monitor.feature.order.domain.TransferRow
import id.warung.monitor.feature.order.domain.TransferStoreSettings
import id.warung.monitor.feature.order.domain.TransferSummary
import id.warung.monitor.feature.order.domain.TransferTableRevision
import id.warung.monitor.feature.order.domain.TransferTombstone
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/**
 * DTOs for the JSON the Rust import ABI returns.
 *
 * The alternative — one C struct per Room table — would duplicate twelve
 * layouts in a header. JSON keeps the contract in `report-ffi`, and these DTOs
 * fail loudly when a field moves instead of silently reading the next field's
 * bytes. Unknown keys are ignored so a newer Rust build can add a column
 * without breaking an older app; missing keys fall back to the Room defaults.
 */
internal val iosImportJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

@Serializable
private data class ImportCountsDto(
    val insert: Int = 0,
    val update: Int = 0,
    val skip: Int = 0,
    val error: Int = 0,
)

@Serializable
private data class ImportLineErrorDto(val line: Int = 0, val reason: String = "")

@Serializable
private data class ImportConflictDto(
    val table: String = "",
    val rowKey: String = "",
    val localUpdatedAt: Long = 0,
    val remoteUpdatedAt: Long = 0,
    val remoteDeviceId: String = "",
    val winner: String = "local",
)

@Serializable
private data class ImportPreviewDto(
    val counts: ImportCountsDto = ImportCountsDto(),
    val orders: Int = 0,
    val items: Int = 0,
    val purchases: Int = 0,
    val purchaseItems: Int = 0,
    val catalog: Int = 0,
    val paymentMethods: Int = 0,
    val hasStore: Boolean = false,
    val errors: List<ImportLineErrorDto> = emptyList(),
    val errorsTruncated: Boolean = false,
    val version: Int = 0,
    val dbSchema: Int = 0,
    val appVersion: String = "",
    val exportedAt: String = "",
    val firstOrderAt: Long? = null,
    val lastOrderAt: Long? = null,
    val conflicts: List<ImportConflictDto> = emptyList(),
)

@Serializable
private data class ImportSummaryDto(
    val insert: Int = 0,
    val update: Int = 0,
    val skip: Int = 0,
    val error: Int = 0,
)

@Serializable
private data class ImportBatchDto(
    val entries: List<ImportEntryDto> = emptyList(),
    val skipped: Int = 0,
    val lastLine: Int = 0,
    val finished: Boolean = false,
)

@Serializable
private data class ImportEntryDto(
    val action: String = "",
    val row: ImportRowDto,
)

@Serializable
private data class ImportRowDto(
    val type: String = "",
    val row: JsonObject = JsonObject(emptyMap()),
)

@Serializable
private data class OrderItemDto(
    val id: Long = 0,
    val orderId: Long = 0,
    val productId: String = "",
    val name: String = "",
    val subtitle: String? = null,
    val price: Long = 0,
    val qty: Long = 0,
    val badgeLabel: String = "",
    val position: Long = 0,
)

@Serializable
private data class OrderDto(
    val id: Long = 0,
    val uid: String = "",
    val customerName: String = "",
    val customerPhone: String = "",
    val dateText: String = "",
    val mode: String = "",
    val paymentMethod: String = "",
    val instructions: String = "",
    val discountIdr: String = "0",
    val shippingIdr: String = "0",
    val taxPercent: String = "0",
    val customChargeAmount: String = "0",
    val customChargeDesc: String = "",
    val grandTotal: Long = 0,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val deviceId: String = "",
    val items: List<OrderItemDto> = emptyList(),
)

@Serializable
private data class CatalogProductDto(
    val id: String = "",
    val name: String = "",
    val subtitle: String? = null,
    val price: Long = 0,
    val badgeLabel: String = "",
    val badgeColor1: Long = 0,
    val badgeColor2: Long = 0,
    val position: Long = 0,
    val showInReport: Boolean = false,
    val visibleInOrder: Boolean = true,
    val purchaseUnit: String = "pcs",
    val updatedAt: Long = 0,
    val deviceId: String = "",
)

@Serializable
private data class PurchaseDto(
    val id: Long = 0,
    val uid: String = "",
    val supplierName: String = "",
    val purchasedAt: Long = 0,
    val itemsTotal: Long = 0,
    val shippingIdr: Long = 0,
    val discountIdr: Long = 0,
    val totalIdr: Long = 0,
    val paidIdr: Long = 0,
    val note: String = "",
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val deviceId: String = "",
)

@Serializable
private data class PurchaseItemDto(
    val id: Long = 0,
    val purchaseId: Long = 0,
    val purchaseUid: String = "",
    val productId: String = "",
    val name: String = "",
    val unit: String = "pcs",
    val qtyMilli: Long = 0,
    val unitPrice: Long = 0,
    val subtotal: Long = 0,
    val position: Long = 0,
)

@Serializable
private data class MetaDto(val id: Long = 0, val seeded: Boolean = false)

@Serializable
private data class PaymentMethodDto(
    val id: String = "",
    val name: String = "",
    val position: Long = 0,
    val updatedAt: Long = 0,
    val deviceId: String = "",
)

@Serializable
private data class StoreSettingsDto(
    val id: Long = 0,
    val name: String = "",
    val phone: String = "",
    val tiktok: String = "",
    val showPhone: Boolean = false,
    val showTiktok: Boolean = false,
    val timeZone: String = "",
    val logo: String? = null,
    val showLogo: Boolean = false,
    val updatedAt: Long = 0,
    val deviceId: String = "",
)

@Serializable
private data class DeviceSettingsDto(
    val id: Long = 0,
    val inferenceFps: Double = 0.0,
    val intraThreads: Long = 0,
    val p95InferenceMs: Long? = null,
    val updatedAt: Long = 0,
)

@Serializable
private data class CameraProfileDto(
    val id: String = "",
    val label: String = "",
    val sourceType: String = "",
    val host: String? = null,
    val port: Long? = null,
    val streamPath: String? = null,
    val username: String? = null,
    val createdAt: Long = 0,
    val updatedAt: Long = 0,
    val lastOpenedAt: Long? = null,
    val monitoringEnabled: Boolean = false,
    val deviceId: String? = null,
)

@Serializable
private data class TableRevisionDto(
    val id: Long = 0,
    val cameraId: String = "",
    val revision: Long = 0,
    val configJson: String = "",
    val frameWidth: Long = 0,
    val frameHeight: Long = 0,
    val aspectRatio: String = "",
    val createdAt: Long = 0,
)

@Serializable
private data class TombstoneDto(
    val table: String = "",
    val key: String = "",
    val deletedAt: Long = 0,
    val deviceId: String = "",
)

internal fun parseImportPreview(json: String): TransferPreview {
    val dto = iosImportJson.decodeFromString(ImportPreviewDto.serializer(), json)
    return TransferPreview(
        counts = TransferCounts(
            insert = dto.counts.insert,
            update = dto.counts.update,
            skip = dto.counts.skip,
            error = dto.counts.error,
        ),
        orders = dto.orders,
        items = dto.items,
        purchases = dto.purchases,
        purchaseItems = dto.purchaseItems,
        catalog = dto.catalog,
        paymentMethods = dto.paymentMethods,
        hasStore = dto.hasStore,
        errors = dto.errors.map { TransferLineError(line = it.line, reason = it.reason) },
        errorsTruncated = dto.errorsTruncated,
        version = dto.version,
        dbSchema = dto.dbSchema,
        appVersion = dto.appVersion,
        exportedAt = dto.exportedAt,
        firstOrderAt = dto.firstOrderAt,
        lastOrderAt = dto.lastOrderAt,
        conflicts = dto.conflicts.map {
            TransferConflict(
                table = it.table,
                rowKey = it.rowKey,
                localUpdatedAt = it.localUpdatedAt,
                remoteUpdatedAt = it.remoteUpdatedAt,
                remoteDeviceId = it.remoteDeviceId,
                winner = if (it.winner == "remote") {
                    TransferConflictWinner.Remote
                } else {
                    TransferConflictWinner.Local
                },
            )
        },
    )
}

internal fun parseImportBatch(json: String): TransferBatch {
    val dto = iosImportJson.decodeFromString(ImportBatchDto.serializer(), json)
    return TransferBatch(
        entries = dto.entries.map { entry ->
            val row = entry.row.toDomain()
            when (entry.action) {
                "replace" -> TransferEntry.Replace(row)
                "delete" -> TransferEntry.Delete(row)
                else -> TransferEntry.Insert(row)
            }
        },
        skipped = dto.skipped,
        lastLine = dto.lastLine,
        finished = dto.finished,
    )
}

internal fun parseImportSummary(json: String): TransferSummary {
    val dto = iosImportJson.decodeFromString(ImportSummaryDto.serializer(), json)
    return TransferSummary(
        insert = dto.insert,
        update = dto.update,
        skip = dto.skip,
        error = dto.error,
    )
}

private fun ImportRowDto.toDomain(): TransferRow = when (type) {
    "order" -> row.toOrder()
    "purchase" -> row.toPurchase()
    "purchaseItem" -> row.toPurchaseItem()
    "catalogProduct" -> row.toCatalogProduct()
    "catalogMeta" -> row.decode(MetaDto.serializer()).let {
        TransferRow.CatalogMeta(TransferCatalogMeta(id = it.id, seeded = it.seeded))
    }
    "paymentMethod" -> row.decode(PaymentMethodDto.serializer()).let {
        TransferRow.PaymentMethod(
            TransferPaymentMethod(
                id = it.id,
                name = it.name,
                position = it.position,
                updatedAt = it.updatedAt,
                deviceId = it.deviceId,
            ),
        )
    }
    "paymentMethodMeta" -> row.decode(MetaDto.serializer()).let {
        TransferRow.PaymentMethodMeta(TransferPaymentMethodMeta(id = it.id, seeded = it.seeded))
    }
    "storeSettings" -> row.toStoreSettings()
    "deviceSettings" -> row.decode(DeviceSettingsDto.serializer()).let {
        TransferRow.DeviceSettings(
            TransferDeviceSettings(
                id = it.id,
                inferenceFps = it.inferenceFps,
                intraThreads = it.intraThreads,
                p95InferenceMs = it.p95InferenceMs,
                updatedAt = it.updatedAt,
            ),
        )
    }
    "cameraProfile" -> row.decode(CameraProfileDto.serializer()).let {
        TransferRow.CameraProfile(
            TransferCameraProfile(
                id = it.id,
                label = it.label,
                sourceType = it.sourceType,
                host = it.host,
                port = it.port,
                streamPath = it.streamPath,
                username = it.username,
                createdAt = it.createdAt,
                updatedAt = it.updatedAt,
                lastOpenedAt = it.lastOpenedAt,
                monitoringEnabled = it.monitoringEnabled,
                deviceId = it.deviceId,
            ),
        )
    }
    "tableRevision" -> row.decode(TableRevisionDto.serializer()).let {
        TransferRow.TableRevision(
            TransferTableRevision(
                id = it.id,
                cameraId = it.cameraId,
                revision = it.revision,
                configJson = it.configJson,
                frameWidth = it.frameWidth,
                frameHeight = it.frameHeight,
                aspectRatio = it.aspectRatio,
                createdAt = it.createdAt,
            ),
        )
    }
    "tombstone" -> row.decode(TombstoneDto.serializer()).let {
        TransferRow.Tombstone(
            TransferTombstone(
                table = it.table,
                key = it.key,
                deletedAt = it.deletedAt,
                deviceId = it.deviceId,
            ),
        )
    }
    else -> throw TransferFailure("Jenis baris tidak dikenal: $type")
}

private fun <T> JsonObject.decode(serializer: kotlinx.serialization.DeserializationStrategy<T>): T =
    iosImportJson.decodeFromJsonElement(serializer, this)

private fun JsonObject.toOrder(): TransferRow.Order {
    val dto = decode(OrderDto.serializer())
    return TransferRow.Order(
        TransferOrder(
            id = dto.id,
            uid = dto.uid,
            customerName = dto.customerName,
            customerPhone = dto.customerPhone,
            dateText = dto.dateText,
            mode = dto.mode,
            paymentMethod = dto.paymentMethod,
            instructions = dto.instructions,
            discountIdr = dto.discountIdr,
            shippingIdr = dto.shippingIdr,
            taxPercent = dto.taxPercent,
            customChargeAmount = dto.customChargeAmount,
            customChargeDesc = dto.customChargeDesc,
            grandTotal = dto.grandTotal,
            createdAt = dto.createdAt,
            updatedAt = dto.updatedAt,
            items = dto.items.map {
                TransferOrderItem(
                    id = it.id,
                    orderId = it.orderId,
                    productId = it.productId,
                    name = it.name,
                    subtitle = it.subtitle,
                    price = it.price,
                    qty = it.qty,
                    badgeLabel = it.badgeLabel,
                    position = it.position,
                )
            },
            deviceId = dto.deviceId,
        ),
    )
}

private fun JsonObject.toCatalogProduct(): TransferRow.CatalogProduct {
    val dto = decode(CatalogProductDto.serializer())
    return TransferRow.CatalogProduct(
        TransferCatalogProduct(
            id = dto.id,
            name = dto.name,
            subtitle = dto.subtitle,
            price = dto.price,
            badgeLabel = dto.badgeLabel,
            badgeColor1 = dto.badgeColor1,
            badgeColor2 = dto.badgeColor2,
            position = dto.position,
            showInReport = dto.showInReport,
            visibleInOrder = dto.visibleInOrder,
            purchaseUnit = dto.purchaseUnit,
            updatedAt = dto.updatedAt,
            deviceId = dto.deviceId,
        ),
    )
}

private fun JsonObject.toPurchase(): TransferRow.Purchase {
    val dto = decode(PurchaseDto.serializer())
    return TransferRow.Purchase(
        TransferPurchase(
            id = dto.id,
            uid = dto.uid,
            supplierName = dto.supplierName,
            purchasedAt = dto.purchasedAt,
            itemsTotal = dto.itemsTotal,
            shippingIdr = dto.shippingIdr,
            discountIdr = dto.discountIdr,
            totalIdr = dto.totalIdr,
            paidIdr = dto.paidIdr,
            note = dto.note,
            createdAt = dto.createdAt,
            updatedAt = dto.updatedAt,
            deviceId = dto.deviceId,
        ),
    )
}

private fun JsonObject.toPurchaseItem(): TransferRow.PurchaseItem {
    val dto = decode(PurchaseItemDto.serializer())
    return TransferRow.PurchaseItem(
        TransferPurchaseItem(
            id = dto.id,
            purchaseId = dto.purchaseId,
            purchaseUid = dto.purchaseUid,
            productId = dto.productId,
            name = dto.name,
            unit = dto.unit,
            qtyMilli = dto.qtyMilli,
            unitPrice = dto.unitPrice,
            subtotal = dto.subtotal,
            position = dto.position,
        ),
    )
}

@OptIn(ExperimentalEncodingApi::class)
private fun JsonObject.toStoreSettings(): TransferRow.StoreSettings {
    val dto = decode(StoreSettingsDto.serializer())
    return TransferRow.StoreSettings(
        TransferStoreSettings(
            id = dto.id,
            name = dto.name,
            phone = dto.phone,
            tiktok = dto.tiktok,
            showPhone = dto.showPhone,
            showTiktok = dto.showTiktok,
            timeZone = dto.timeZone,
            logo = dto.logo?.let(Base64::decode),
            showLogo = dto.showLogo,
            updatedAt = dto.updatedAt,
            deviceId = dto.deviceId,
        ),
    )
}
