package id.warung.monitor.feature.order.domain

/**
 * Import/export types and the engine contract.
 *
 * Every decision lives in Rust (`report-engine::transfer`): what to export,
 * what is valid, and what happens to a row that already exists. This module
 * only describes the data in Kotlin terms so the UI and its tests never
 * depend on the generated UniFFI binding. The app module provides the FFI
 * implementation of [TransferEngine].
 */

/** File format of an export. */
enum class TransferFormat {
    /** Human-readable view for Excel; cannot be imported back. */
    Csv,

    /** Canonical backup that can be imported again. */
    Jsonl,
}

/** Policy for a row whose key already exists in the database. */
enum class TransferConflictPolicy {
    /** Keep the database row. */
    SkipExisting,

    /** Replace it only when the file row is newer. */
    UpdateIfNewer,

    /** Replace everything; the caller must confirm first. */
    ReplaceAll,
}

/** What to export, and from which database. */
data class TransferExportRequest(
    val dbPath: String,
    val period: ReportPeriod,
    val hiddenProductIds: Set<String> = emptySet(),
    val format: TransferFormat = TransferFormat.Csv,
    val includeLogo: Boolean = false,
    val includeDeviceSettings: Boolean = false,
    val includeCameraConfig: Boolean = false,
    val appVersion: String = "",
    val nowMillis: Long = 0,
    val deviceId: String = "",
)

/** What to export for incremental sync or an all-time backup snapshot. */
data class TransferChangeExportRequest(
    val dbPath: String,
    val deviceId: String,
    val sinceMillis: Long = 0,
    val appVersion: String = "",
    val nowMillis: Long = 0,
    val includeLogo: Boolean = false,
    val includeCameraConfig: Boolean = false,
)

/**
 * What a LAN send writes before uploading.
 *
 * The two modes are different engine calls, not two periods: the whole
 * database is a change snapshot, while "hanya periode ini" is a report
 * export. Keeping them apart is what lets "Semua data" carry history older
 * than the report cap.
 */
sealed interface TransferSendSource {
    /** Report export of the period the cashier is looking at. */
    data class Period(val request: TransferExportRequest) : TransferSendSource

    /** Whole-database snapshot, written by `exportChanges(sinceMillis = 0)`. */
    data class FullBackup(val request: TransferChangeExportRequest) : TransferSendSource
}

/**
 * Maps a LAN send choice onto the engine call that fulfils it.
 *
 * "Semua data" must not be `ReportPreset.All`: every report window is capped
 * at 366 days, and `All` starts at epoch day 0, so that request always fails
 * with `RangeTooLong`. The snapshot path has no period and no cap.
 */
fun TransferExportRequest.forLanSend(
    onlyCurrentPeriod: Boolean,
    deviceId: String,
): TransferSendSource = if (onlyCurrentPeriod) {
    TransferSendSource.Period(copy(format = TransferFormat.Jsonl, deviceId = deviceId))
} else {
    TransferSendSource.FullBackup(
        TransferChangeExportRequest(
            dbPath = dbPath,
            deviceId = deviceId,
            sinceMillis = 0,
            appVersion = appVersion,
            nowMillis = nowMillis,
            includeLogo = includeLogo,
            includeCameraConfig = includeCameraConfig,
        ),
    )
}

/** Short description of an export before it is written. */
data class TransferExportPreview(
    val orders: Int,
    val items: Int,
    val products: Int,
    val estimatedBytes: Long,
    val purchases: Int = 0,
)

/** Result of a finished export. */
data class TransferExportResult(
    val bytes: Long,
    val lines: Int,
    val orders: Int,
    val sha256: String,
)

/** One row of `order_items`. */
data class TransferOrderItem(
    val id: Long,
    val orderId: Long,
    val productId: String,
    val name: String,
    val subtitle: String?,
    val price: Long,
    val qty: Long,
    val badgeLabel: String,
    val position: Long,
)

/** One row of `orders` plus its lines. */
data class TransferOrder(
    val id: Long,
    val uid: String = "",
    val customerName: String,
    val customerPhone: String,
    val dateText: String,
    val mode: String,
    val paymentMethod: String,
    val instructions: String,
    val discountIdr: String,
    val shippingIdr: String,
    val taxPercent: String,
    val customChargeAmount: String,
    val customChargeDesc: String,
    val grandTotal: Long,
    val createdAt: Long,
    val updatedAt: Long,
    val items: List<TransferOrderItem>,
    val deviceId: String = "",
)

/** One row of `catalog_products`. */
data class TransferCatalogProduct(
    val id: String,
    val name: String,
    val subtitle: String?,
    val price: Long,
    val badgeLabel: String,
    val badgeColor1: Long,
    val badgeColor2: Long,
    val position: Long,
    val showInReport: Boolean,
    val visibleInOrder: Boolean = true,
    val purchaseUnit: String = "pcs",
    val updatedAt: Long = 0,
    val deviceId: String = "",
)

/** One row of `purchases` without its child lines. */
data class TransferPurchase(
    val id: Long,
    val uid: String,
    val supplierName: String,
    val purchasedAt: Long,
    val itemsTotal: Long,
    val shippingIdr: Long,
    val discountIdr: Long,
    val totalIdr: Long,
    val paidIdr: Long,
    val note: String,
    val createdAt: Long,
    val updatedAt: Long = 0,
    val deviceId: String = "",
)

/** One row of `purchase_items`. */
data class TransferPurchaseItem(
    val id: Long,
    val purchaseId: Long,
    val purchaseUid: String,
    val productId: String,
    val name: String,
    val unit: String,
    val qtyMilli: Long,
    val unitPrice: Long,
    val subtotal: Long,
    val position: Long,
)

/** The one-row `catalog_meta` marker. */
data class TransferCatalogMeta(val id: Long, val seeded: Boolean)

/** One row of `payment_methods`. */
data class TransferPaymentMethod(
    val id: String,
    val name: String,
    val position: Long,
    val updatedAt: Long = 0,
    val deviceId: String = "",
)

/** The one-row `payment_method_meta` marker. */
data class TransferPaymentMethodMeta(val id: Long, val seeded: Boolean)

/** The one-row `store_settings`. */
data class TransferStoreSettings(
    val id: Long,
    val name: String,
    val phone: String,
    val tiktok: String,
    val showPhone: Boolean,
    val showTiktok: Boolean,
    val timeZone: String,
    val logo: ByteArray?,
    val showLogo: Boolean,
    val updatedAt: Long = 0,
    val deviceId: String = "",
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TransferStoreSettings) return false
        return id == other.id &&
            name == other.name &&
            phone == other.phone &&
            tiktok == other.tiktok &&
            showPhone == other.showPhone &&
            showTiktok == other.showTiktok &&
            timeZone == other.timeZone &&
            logo.contentEquals(other.logo) &&
            showLogo == other.showLogo &&
            updatedAt == other.updatedAt &&
            deviceId == other.deviceId
    }

    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + phone.hashCode()
        result = 31 * result + tiktok.hashCode()
        result = 31 * result + showPhone.hashCode()
        result = 31 * result + showTiktok.hashCode()
        result = 31 * result + timeZone.hashCode()
        result = 31 * result + (logo?.contentHashCode() ?: 0)
        result = 31 * result + showLogo.hashCode()
        result = 31 * result + updatedAt.hashCode()
        result = 31 * result + deviceId.hashCode()
        return result
    }
}

/** One deletion record shared between devices. */
data class TransferTombstone(
    val table: String,
    val key: String,
    val deletedAt: Long,
    val deviceId: String = "",
)

/** The one-row `device_settings`. */
data class TransferDeviceSettings(
    val id: Long,
    val inferenceFps: Double,
    val intraThreads: Long,
    val p95InferenceMs: Long?,
    val updatedAt: Long,
)

/** One row of `camera_profiles`. */
data class TransferCameraProfile(
    val id: String,
    val label: String,
    val sourceType: String,
    val host: String?,
    val port: Long?,
    val streamPath: String?,
    val username: String?,
    val createdAt: Long,
    val updatedAt: Long,
    val lastOpenedAt: Long?,
    val monitoringEnabled: Boolean,
    val deviceId: String?,
)

/** One row of `table_config_revisions`. */
data class TransferTableRevision(
    val id: Long,
    val cameraId: String,
    val revision: Long,
    val configJson: String,
    val frameWidth: Long,
    val frameHeight: Long,
    val aspectRatio: String,
    val createdAt: Long,
)

/** One database row Rust prepared for writing. */
sealed interface TransferRow {
    data class Order(val row: TransferOrder) : TransferRow
    data class Purchase(val row: TransferPurchase) : TransferRow
    data class PurchaseItem(val row: TransferPurchaseItem) : TransferRow
    data class CatalogProduct(val row: TransferCatalogProduct) : TransferRow
    data class CatalogMeta(val row: TransferCatalogMeta) : TransferRow
    data class PaymentMethod(val row: TransferPaymentMethod) : TransferRow
    data class PaymentMethodMeta(val row: TransferPaymentMethodMeta) : TransferRow
    data class StoreSettings(val row: TransferStoreSettings) : TransferRow
    data class DeviceSettings(val row: TransferDeviceSettings) : TransferRow
    data class CameraProfile(val row: TransferCameraProfile) : TransferRow
    data class TableRevision(val row: TransferTableRevision) : TransferRow
    data class Tombstone(val row: TransferTombstone) : TransferRow
}

/** One row with the action Rust decided. */
sealed interface TransferEntry {
    val row: TransferRow

    /** The key does not exist yet. */
    data class Insert(override val row: TransferRow) : TransferEntry

    /** The key exists and the file row replaces it. */
    data class Replace(override val row: TransferRow) : TransferEntry

    /** The tombstone is newer and the local row must be removed. */
    data class Delete(override val row: TransferRow) : TransferEntry
}

/** One batch the caller must write, then acknowledge. */
data class TransferBatch(
    val entries: List<TransferEntry>,
    val skipped: Int,
    val lastLine: Int,
    val finished: Boolean,
)

/** Per-row outcome counts of a preview. */
data class TransferCounts(
    val insert: Int = 0,
    val update: Int = 0,
    val skip: Int = 0,
    val error: Int = 0,
)

/** One rejected line of the file. */
data class TransferLineError(val line: Int, val reason: String)

/** Which side won one LWW comparison. */
enum class TransferConflictWinner { Local, Remote }

/** One LWW conflict reported by Rust for the 60-day local log. */
data class TransferConflict(
    val table: String,
    val rowKey: String,
    val localUpdatedAt: Long,
    val remoteUpdatedAt: Long,
    val remoteDeviceId: String,
    val winner: TransferConflictWinner,
)

/** Result of validating a file against the database, before any write. */
data class TransferPreview(
    val counts: TransferCounts,
    val orders: Int,
    val items: Int,
    val catalog: Int,
    val paymentMethods: Int,
    val hasStore: Boolean,
    val errors: List<TransferLineError>,
    val errorsTruncated: Boolean,
    val version: Int,
    val dbSchema: Int,
    val appVersion: String,
    val exportedAt: String,
    val firstOrderAt: Long? = null,
    val lastOrderAt: Long? = null,
    val conflicts: List<TransferConflict> = emptyList(),
    val purchases: Int = 0,
    val purchaseItems: Int = 0,
)

/** Final tally of one import run. */
data class TransferSummary(
    val insert: Int = 0,
    val update: Int = 0,
    val skip: Int = 0,
    val error: Int = 0,
)

/**
 * One opened import file.
 *
 * The session is a handle into Rust: the file was already parsed and checked
 * when it was opened, and [nextBatch] only hands out rows whose action was
 * decided at preview time. [close] releases the Rust side and deletes any
 * spooled copy.
 */
interface ImportSession : AutoCloseable {
    fun preview(dbPath: String, policy: TransferConflictPolicy): TransferPreview
    fun nextBatch(maxRows: Int): TransferBatch?
    fun acknowledge(rows: Int)
    fun summary(): TransferSummary
}

/** Transfer failure whose [message] is already safe to show in the UI. */
class TransferFailure(
    message: String,
    cause: Throwable? = null,
) : Exception(message, cause)

/** A transfer stopped because its [TransferCancelHandle] was cancelled. */
class TransferCancelled(
    message: String = "Proses dibatalkan",
) : Exception(message)

/** Handle that stops an export between database pages. */
interface TransferCancelHandle {
    fun cancel()
}

/**
 * Import/export work, implemented by the Rust engine in the app module.
 *
 * Calls may be expensive: implementations must run them off the main thread.
 */
interface TransferEngine {
    fun previewExport(request: TransferExportRequest): TransferExportPreview

    /** Creates a fresh cancellation handle for the next [export] call. */
    fun newCancelHandle(): TransferCancelHandle = object : TransferCancelHandle {
        override fun cancel() = Unit
    }

    /**
     * Streams the export to [outFd], a SAF `ParcelFileDescriptor` the caller
     * keeps open until this returns. [cancel] stops the read between pages
     * and surfaces as [TransferCancelled].
     */
    fun export(
        request: TransferExportRequest,
        outFd: Long,
        cancel: TransferCancelHandle,
    ): TransferExportResult

    /** Streams an incremental change file or backup snapshot to [outFd]. */
    fun exportChanges(
        request: TransferChangeExportRequest,
        outFd: Long,
        cancel: TransferCancelHandle,
    ): TransferExportResult

    /**
     * Writes the export to a local path instead of a descriptor.
     *
     * iOS has no SAF descriptor, so its target saves into `tmp/` and Rust
     * writes that path. Platforms that only support [export] keep the default
     * failure; no engine silently ignores the call.
     */
    fun exportToPath(
        request: TransferExportRequest,
        path: String,
        cancel: TransferCancelHandle,
    ): TransferExportResult =
        throw TransferFailure("Ekspor ke berkas belum tersedia di perangkat ini")

    /** Opens and verifies a backup file already copied to the app cache. */
    fun openImport(path: String): ImportSession

    /** Opens and verifies a backup/change file already held in memory. */
    fun openImportBytes(bytes: ByteArray): ImportSession
}
