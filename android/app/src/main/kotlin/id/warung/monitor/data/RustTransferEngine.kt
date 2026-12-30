package id.warung.monitor.data

import id.warung.monitor.core.ConflictPolicy as FfiConflictPolicy
import id.warung.monitor.core.ExportFormat as FfiExportFormat
import id.warung.monitor.core.ImportSession as FfiImportSession
import id.warung.monitor.core.ReportCancelToken as FfiReportCancelToken
import id.warung.monitor.core.TransferBatch as FfiBatch
import id.warung.monitor.core.TransferCatalogMeta as FfiCatalogMeta
import id.warung.monitor.core.TransferCatalogProduct as FfiCatalogProduct
import id.warung.monitor.core.TransferChangeExportOptions as FfiChangeExportOptions
import id.warung.monitor.core.TransferConflict as FfiConflict
import id.warung.monitor.core.ConflictWinner as FfiConflictWinner
import id.warung.monitor.core.TransferCounts as FfiCounts
import id.warung.monitor.core.TransferEntry as FfiEntry
import id.warung.monitor.core.TransferException as FfiTransferError
import id.warung.monitor.core.TransferExportOptions as FfiExportOptions
import id.warung.monitor.core.TransferOrder as FfiOrder
import id.warung.monitor.core.TransferOrderItem as FfiOrderItem
import id.warung.monitor.core.TransferPaymentMethod as FfiPaymentMethod
import id.warung.monitor.core.TransferPaymentMethodMeta as FfiPaymentMethodMeta
import id.warung.monitor.core.TransferPreview as FfiPreview
import id.warung.monitor.core.TransferPurchase as FfiPurchase
import id.warung.monitor.core.TransferPurchaseItem as FfiPurchaseItem
import id.warung.monitor.core.TransferRow as FfiRow
import id.warung.monitor.core.TransferStoreSettings as FfiStoreSettings
import id.warung.monitor.core.TransferSummary as FfiSummary
import id.warung.monitor.core.TransferTableRevision as FfiTableRevision
import id.warung.monitor.core.TransferTombstone as FfiTombstone
import id.warung.monitor.core.TransferCameraProfile as FfiCameraProfile
import id.warung.monitor.core.TransferDeviceSettings as FfiDeviceSettings
import id.warung.monitor.core.exportData
import id.warung.monitor.core.exportChanges as ffiExportChanges
import id.warung.monitor.core.openImportBytes as ffiOpenImportBytes
import id.warung.monitor.core.previewExport
import id.warung.monitor.feature.order.domain.ImportSession
import id.warung.monitor.feature.order.domain.TransferBatch
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferCancelled
import id.warung.monitor.feature.order.domain.TransferCameraProfile
import id.warung.monitor.feature.order.domain.TransferCatalogMeta
import id.warung.monitor.feature.order.domain.TransferCatalogProduct
import id.warung.monitor.feature.order.domain.TransferChangeExportRequest
import id.warung.monitor.feature.order.domain.TransferConflict
import id.warung.monitor.feature.order.domain.TransferConflictWinner
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferCounts
import id.warung.monitor.feature.order.domain.TransferDeviceSettings
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.domain.TransferEntry
import id.warung.monitor.feature.order.domain.TransferExportPreview
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferExportResult
import id.warung.monitor.feature.order.domain.TransferFailure
import id.warung.monitor.feature.order.domain.TransferFormat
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

/**
 * [TransferEngine] backed by the Rust `report-engine` through UniFFI.
 *
 * Only this file knows the generated `id.warung.monitor.core` transfer types;
 * the order feature sees the small domain records in `Transfer.kt`.
 */
class RustTransferEngine : TransferEngine {

    override fun previewExport(request: TransferExportRequest): TransferExportPreview {
        val preview = transferCall { previewExport(request.toFfi()) }
        return TransferExportPreview(
            orders = preview.orders.toInt(),
            items = preview.items.toInt(),
            products = preview.products.toInt(),
            purchases = preview.purchases.toInt(),
            estimatedBytes = preview.estimatedBytes.toLong(),
        )
    }

    override fun newCancelHandle(): TransferCancelHandle =
        RustTransferCancelHandle(FfiReportCancelToken())

    override fun export(
        request: TransferExportRequest,
        outFd: Long,
        cancel: TransferCancelHandle,
    ): TransferExportResult {
        val token = (cancel as? RustTransferCancelHandle)?.token
            ?: throw TransferFailure("Handle pembatalan tidak dikenal")
        val summary = transferCall {
            exportData(options = request.toFfi(), outFd = outFd, cancel = token)
        }
        return TransferExportResult(
            bytes = summary.bytes.toLong(),
            lines = summary.lines.toInt(),
            orders = summary.orders.toInt(),
            sha256 = summary.sha256,
        )
    }

    override fun openImport(path: String): ImportSession = transferCall {
        FfiImportSession.open(path).let(::FfiImportSessionWrapper)
    }

    override fun exportChanges(
        request: TransferChangeExportRequest,
        outFd: Long,
        cancel: TransferCancelHandle,
    ): TransferExportResult {
        val token = (cancel as? RustTransferCancelHandle)?.token
            ?: throw TransferFailure("Handle pembatalan tidak dikenal")
        val summary = transferCall {
            ffiExportChanges(options = request.toFfi(), outFd = outFd, cancel = token)
        }
        return TransferExportResult(
            bytes = summary.bytes.toLong(),
            lines = summary.lines.toInt(),
            orders = summary.orders.toInt(),
            sha256 = summary.sha256,
        )
    }

    override fun openImportBytes(bytes: ByteArray): ImportSession = transferCall {
        ffiOpenImportBytes(bytes).let(::FfiImportSessionWrapper)
    }
}

private class RustTransferCancelHandle(
    val token: FfiReportCancelToken,
) : TransferCancelHandle {
    override fun cancel() {
        token.cancel()
    }
}

/** Message of a transfer failure that is safe to show in the UI. */
fun FfiTransferError.userMessage(): String = when (this) {
    is FfiTransferError.FileUnreadable -> "File tidak bisa dibaca"
    is FfiTransferError.FormatUnsupported -> "Bukan file cadangan aplikasi ini"
    is FfiTransferError.VersionNewer ->
        "File dari versi aplikasi lebih baru, perbarui aplikasi"
    is FfiTransferError.ChecksumMismatch -> "File rusak atau tidak lengkap"
    is FfiTransferError.Incomplete -> "File cadangan tidak lengkap"
    is FfiTransferError.InvalidRows -> "Ada baris yang tidak valid"
    is FfiTransferError.DatabaseUnavailable -> "Data warung tidak bisa dibaca"
    is FfiTransferError.DatabaseBusy -> "Data sedang dipakai, coba lagi"
    is FfiTransferError.UnsupportedSchema -> "Perbarui aplikasi"
    is FfiTransferError.MalformedRow -> "Data warung rusak"
    is FfiTransferError.InvalidState -> "Urutan proses import salah"
    is FfiTransferError.OutputUnavailable -> "Lokasi simpan tidak bisa dibuka"
    is FfiTransferError.RangeTooLong -> "Rentang terlalu panjang, perkecil rentangnya"
    is FfiTransferError.PageLimitReached -> "Terlalu banyak pesanan, perkecil rentangnya"
    is FfiTransferError.Cancelled -> "Proses dibatalkan"
    is FfiTransferError.Internal -> "Terjadi kesalahan internal"
}

/**
 * [ImportSession] over the generated handle.
 *
 * Every call can throw a [FfiTransferError]; it is translated to
 * [TransferFailure] so the UI never depends on the binding.
 */
private class FfiImportSessionWrapper(
    private val session: FfiImportSession,
) : ImportSession {

    override fun preview(dbPath: String, policy: TransferConflictPolicy): TransferPreview =
        transferCall { session.preview(dbPath, policy.toFfi()).toDomain() }

    override fun nextBatch(maxRows: Int): TransferBatch? =
        transferCall { session.nextBatch(maxRows.toUInt())?.toDomain() }

    override fun acknowledge(rows: Int) {
        transferCall { session.acknowledge(rows.toUInt()) }
    }

    override fun summary(): TransferSummary = transferCall { session.summary().toDomain() }

    override fun close() {
        session.close()
    }
}

private inline fun <T> transferCall(block: () -> T): T = try {
    block()
} catch (error: FfiTransferError.Cancelled) {
    throw TransferCancelled()
} catch (error: FfiTransferError) {
    throw TransferFailure(error.userMessage(), error)
} catch (error: Throwable) {
    transferGuard { throw error }
}

private fun TransferExportRequest.toFfi(): FfiExportOptions = FfiExportOptions(
    dbPath = dbPath,
    period = period.toFfi(),
    hiddenProductIds = hiddenProductIds.toList(),
    format = when (format) {
        TransferFormat.Csv -> FfiExportFormat.CSV
        TransferFormat.Jsonl -> FfiExportFormat.JSONL
    },
    includeLogo = includeLogo,
    includeDeviceSettings = includeDeviceSettings,
    includeCameraConfig = includeCameraConfig,
    appVersion = appVersion,
    nowMillis = nowMillis,
    deviceId = deviceId,
)

private fun TransferChangeExportRequest.toFfi(): FfiChangeExportOptions =
    FfiChangeExportOptions(
        dbPath = dbPath,
        deviceId = deviceId,
        sinceMillis = sinceMillis,
        appVersion = appVersion,
        nowMillis = nowMillis,
        includeLogo = includeLogo,
        includeCameraConfig = includeCameraConfig,
    )

private fun TransferConflictPolicy.toFfi(): FfiConflictPolicy = when (this) {
    TransferConflictPolicy.SkipExisting -> FfiConflictPolicy.SKIP_EXISTING
    TransferConflictPolicy.UpdateIfNewer -> FfiConflictPolicy.UPDATE_IF_NEWER
    TransferConflictPolicy.ReplaceAll -> FfiConflictPolicy.REPLACE_ALL
}

private fun FfiPreview.toDomain(): TransferPreview = TransferPreview(
    counts = counts.toDomain(),
    orders = orders.toInt(),
    items = items.toInt(),
    purchases = purchases.toInt(),
    purchaseItems = purchaseItems.toInt(),
    catalog = catalog.toInt(),
    paymentMethods = paymentMethods.toInt(),
    hasStore = hasStore,
    errors = errors.map { TransferLineError(line = it.line.toInt(), reason = it.reason) },
    errorsTruncated = errorsTruncated,
    version = version.toInt(),
    dbSchema = dbSchema,
    appVersion = appVersion,
    exportedAt = exportedAt,
    firstOrderAt = firstOrderAt,
    lastOrderAt = lastOrderAt,
    conflicts = conflicts.map { it.toDomain() },
)

private fun FfiConflict.toDomain(): TransferConflict = TransferConflict(
    table = table,
    rowKey = rowKey,
    localUpdatedAt = localUpdatedAt,
    remoteUpdatedAt = remoteUpdatedAt,
    remoteDeviceId = remoteDeviceId,
    winner = when (winner) {
        FfiConflictWinner.LOCAL -> TransferConflictWinner.Local
        FfiConflictWinner.REMOTE -> TransferConflictWinner.Remote
    },
)

private fun FfiCounts.toDomain(): TransferCounts = TransferCounts(
    insert = insert.toInt(),
    update = update.toInt(),
    skip = skip.toInt(),
    error = error.toInt(),
)

private fun FfiBatch.toDomain(): TransferBatch = TransferBatch(
    entries = entries.map { it.toDomain() },
    skipped = skipped.toInt(),
    lastLine = lastLine.toInt(),
    finished = finished,
)

private fun FfiEntry.toDomain(): TransferEntry = when (this) {
    is FfiEntry.Insert -> TransferEntry.Insert(row.toDomain())
    is FfiEntry.Replace -> TransferEntry.Replace(row.toDomain())
    is FfiEntry.Delete -> TransferEntry.Delete(row.toDomain())
}

private fun FfiSummary.toDomain(): TransferSummary = TransferSummary(
    insert = insert.toInt(),
    update = update.toInt(),
    skip = skip.toInt(),
    error = error.toInt(),
)

private fun FfiRow.toDomain(): TransferRow = when (this) {
    is FfiRow.Order -> TransferRow.Order(row.toDomain())
    is FfiRow.Purchase -> TransferRow.Purchase(row.toDomain())
    is FfiRow.PurchaseItem -> TransferRow.PurchaseItem(row.toDomain())
    is FfiRow.CatalogProduct -> TransferRow.CatalogProduct(row.toDomain())
    is FfiRow.CatalogMeta -> TransferRow.CatalogMeta(row.toDomain())
    is FfiRow.PaymentMethod -> TransferRow.PaymentMethod(row.toDomain())
    is FfiRow.PaymentMethodMeta -> TransferRow.PaymentMethodMeta(row.toDomain())
    is FfiRow.StoreSettings -> TransferRow.StoreSettings(row.toDomain())
    is FfiRow.DeviceSettings -> TransferRow.DeviceSettings(row.toDomain())
    is FfiRow.CameraProfile -> TransferRow.CameraProfile(row.toDomain())
    is FfiRow.TableRevision -> TransferRow.TableRevision(row.toDomain())
    is FfiRow.Tombstone -> TransferRow.Tombstone(row.toDomain())
}

private fun FfiOrder.toDomain(): TransferOrder = TransferOrder(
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
    items = items.map { it.toDomain() },
    deviceId = deviceId,
)

private fun FfiOrderItem.toDomain(): TransferOrderItem = TransferOrderItem(
    id = id,
    orderId = orderId,
    productId = productId,
    name = name,
    subtitle = subtitle,
    price = price,
    qty = qty,
    badgeLabel = badgeLabel,
    position = position,
)

private fun FfiCatalogProduct.toDomain(): TransferCatalogProduct = TransferCatalogProduct(
    id = id,
    name = name,
    subtitle = subtitle,
    price = price,
    badgeLabel = badgeLabel,
    badgeColor1 = badgeColor1,
    badgeColor2 = badgeColor2,
    position = position,
    showInReport = showInReport,
    visibleInOrder = visibleInOrder,
    purchaseUnit = purchaseUnit,
    updatedAt = updatedAt,
    deviceId = deviceId,
)

private fun FfiPurchase.toDomain(): TransferPurchase = TransferPurchase(
    id = id,
    uid = uid,
    supplierName = supplierName,
    purchasedAt = purchasedAt,
    itemsTotal = itemsTotal,
    shippingIdr = shippingIdr,
    discountIdr = discountIdr,
    totalIdr = totalIdr,
    paidIdr = paidIdr,
    note = note,
    createdAt = createdAt,
    updatedAt = updatedAt,
    deviceId = deviceId,
)

private fun FfiPurchaseItem.toDomain(): TransferPurchaseItem = TransferPurchaseItem(
    id = id,
    purchaseId = purchaseId,
    purchaseUid = purchaseUid,
    productId = productId,
    name = name,
    unit = unit,
    qtyMilli = qtyMilli,
    unitPrice = unitPrice,
    subtotal = subtotal,
    position = position,
)

private fun FfiCatalogMeta.toDomain(): TransferCatalogMeta =
    TransferCatalogMeta(id = id, seeded = seeded)

private fun FfiPaymentMethod.toDomain(): TransferPaymentMethod =
    TransferPaymentMethod(
        id = id,
        name = name,
        position = position,
        updatedAt = updatedAt,
        deviceId = deviceId,
    )

private fun FfiPaymentMethodMeta.toDomain(): TransferPaymentMethodMeta =
    TransferPaymentMethodMeta(id = id, seeded = seeded)

private fun FfiStoreSettings.toDomain(): TransferStoreSettings = TransferStoreSettings(
    id = id,
    name = name,
    phone = phone,
    tiktok = tiktok,
    showPhone = showPhone,
    showTiktok = showTiktok,
    timeZone = timeZone,
    logo = logo,
    showLogo = showLogo,
    updatedAt = updatedAt,
    deviceId = deviceId,
)

private fun FfiTombstone.toDomain(): TransferTombstone = TransferTombstone(
    table = table,
    key = key,
    deletedAt = deletedAt,
    deviceId = deviceId,
)

private fun FfiDeviceSettings.toDomain(): TransferDeviceSettings = TransferDeviceSettings(
    id = id,
    inferenceFps = inferenceFps,
    intraThreads = intraThreads,
    p95InferenceMs = p95InferenceMs,
    updatedAt = updatedAt,
)

private fun FfiCameraProfile.toDomain(): TransferCameraProfile = TransferCameraProfile(
    id = id,
    label = label,
    sourceType = sourceType,
    host = host,
    port = port,
    streamPath = streamPath,
    username = username,
    createdAt = createdAt,
    updatedAt = updatedAt,
    lastOpenedAt = lastOpenedAt,
    monitoringEnabled = monitoringEnabled,
    deviceId = deviceId,
)

private fun FfiTableRevision.toDomain(): TransferTableRevision = TransferTableRevision(
    id = id,
    cameraId = cameraId,
    revision = revision,
    configJson = configJson,
    frameWidth = frameWidth,
    frameHeight = frameHeight,
    aspectRatio = aspectRatio,
    createdAt = createdAt,
)
