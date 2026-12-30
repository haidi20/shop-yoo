package id.warung.monitor.feature.order.data

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import id.warung.monitor.core.database.CatalogDao
import id.warung.monitor.core.database.CatalogProductEntity
import id.warung.monitor.core.database.SyncTombstoneRecorder
import id.warung.monitor.core.database.nextSyncTimestamp
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlin.time.Clock

/** Local CRUD for the product catalog shown on the order form. */
interface CatalogRepository {
    fun observeAll(): Flow<List<CatalogProduct>>
    fun observeOrderCatalog(): Flow<List<CatalogProduct>>
    suspend fun all(): List<CatalogProduct>
    suspend fun allOrderCatalog(): List<CatalogProduct>
    suspend fun upsert(product: CatalogProduct)
    suspend fun delete(id: String): Boolean

    /** Shows or hides a product in the Products report tab. */
    suspend fun setShowInReport(id: String, show: Boolean): Boolean
}

/**
 * Room implementation.
 *
 * [seedDefaults] comes from the build's dev flag. In dev builds the default
 * Cemilin catalog is copied into the table exactly once (guarded by the
 * `catalog_meta` marker in [CatalogDao.seedIfUnseeded]); in production nothing
 * is ever inserted by the seeder, so a new shop starts with an empty catalog
 * and fills it from the catalog screen. Either way the table is afterwards
 * the only source: an edited, emptied or extended catalog survives restarts
 * and is never overwritten by the defaults.
 */
class RoomCatalogRepository(
    private val dao: CatalogDao,
    private val seedDefaults: Boolean = false,
    private val syncTombstones: SyncTombstoneRecorder? = null,
    private val deviceId: suspend () -> String = { "" },
    private val onLocalChange: suspend () -> Unit = {},
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : CatalogRepository {

    override fun observeAll(): Flow<List<CatalogProduct>> =
        dao.observeAll()
            // Dev only: seed before the first emission so a fresh install
            // shows the sample catalog; the marker keeps later runs from
            // re-seeding. Production never inserts catalog rows.
            .onStart { ensureSeeded() }
            .map { rows -> rows.map(CatalogProductEntity::toDomain) }

    override fun observeOrderCatalog(): Flow<List<CatalogProduct>> =
        observeAll().map { products -> products.filter(CatalogProduct::visibleInOrder) }

    override suspend fun all(): List<CatalogProduct> {
        ensureSeeded()
        return dao.all().map(CatalogProductEntity::toDomain)
    }

    override suspend fun allOrderCatalog(): List<CatalogProduct> {
        ensureSeeded()
        return dao.orderVisible().map(CatalogProductEntity::toDomain)
    }

    override suspend fun upsert(product: CatalogProduct) {
        ensureSeeded()
        val existing = dao.find(product.id)
        val position = existing?.position ?: (dao.maxPosition() + 1)
        val timestamp = nextSyncTimestamp(
            now = now(),
            existing = existing?.updatedAt ?: 0L,
            tombstones = syncTombstones,
            tableName = "catalog",
            rowKey = product.id,
        )
        dao.upsert(product.toEntity(position, timestamp, deviceId()))
        onLocalChange()
    }

    override suspend fun delete(id: String): Boolean {
        ensureSeeded()
        val existing = dao.find(id)
        if (dao.delete(id) <= 0) return false
        syncTombstones?.record(
            "catalog",
            id,
            nextSyncTimestamp(now(), existing?.updatedAt ?: 0L),
            deviceId(),
        )
        onLocalChange()
        return true
    }

    override suspend fun setShowInReport(id: String, show: Boolean): Boolean {
        val existing = dao.find(id)
        val timestamp = nextSyncTimestamp(now(), existing?.updatedAt ?: 0L)
        val updated = dao.setShowInReportSynced(id, show, timestamp, deviceId()) > 0
        if (updated) onLocalChange()
        return updated
    }

    private suspend fun ensureSeeded() {
        if (!seedDefaults) return
        dao.seedIfUnseeded(
            defaults = defaultPempekCatalog().mapIndexed { index, product ->
                product.toEntity(index + 1)
            },
        )
    }
}

private fun CatalogProductEntity.toDomain(): CatalogProduct = CatalogProduct(
    id = id,
    name = name,
    subtitle = subtitle,
    price = price,
    badgeColor1 = Color(badgeColor1),
    badgeColor2 = Color(badgeColor2),
    badgeLabel = badgeLabel,
    showInReport = showInReport,
    visibleInOrder = visibleInOrder,
    purchaseUnit = purchaseUnit,
)

private fun CatalogProduct.toEntity(
    position: Int,
    updatedAt: Long = 0,
    updatedBy: String = "",
): CatalogProductEntity =
    CatalogProductEntity(
    id = id,
    name = name.trim(),
    subtitle = subtitle?.trim()?.ifBlank { null },
    price = price,
    badgeLabel = badgeLabel,
    // Compose colors convert back to the packed ARGB int Room stores.
    badgeColor1 = badgeColor1.toArgb(),
    badgeColor2 = badgeColor2.toArgb(),
    position = position,
    showInReport = showInReport,
    visibleInOrder = visibleInOrder,
    purchaseUnit = purchaseUnit,
    updatedAt = updatedAt,
    updatedBy = updatedBy,
)
