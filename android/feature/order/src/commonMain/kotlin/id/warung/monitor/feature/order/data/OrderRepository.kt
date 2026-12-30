package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.OrderDao
import id.warung.monitor.core.database.OrderChartPoint
import id.warung.monitor.core.database.OrderCursor
import id.warung.monitor.core.database.OrderRevision
import id.warung.monitor.core.database.OrderTotals
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.core.database.StoreSettingsDao
import id.warung.monitor.core.database.StoreSettingsEntity
import id.warung.monitor.core.database.SyncTombstoneRecorder
import id.warung.monitor.core.database.newSyncUid
import id.warung.monitor.core.database.nextSyncTimestamp
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import id.warung.monitor.feature.order.domain.defaultPempekCatalog
import id.warung.monitor.feature.order.domain.formatDayAndClock
import id.warung.monitor.feature.order.domain.resolveCreatedAt
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlin.time.Clock

/** Local CRUD for saved orders, backed by Room. */
interface OrderRepository {
    fun observeRevision(): Flow<OrderRevision>
    fun observeTotals(): Flow<OrderTotals>
    fun observeChart(start: Long, end: Long): Flow<List<OrderChartPoint>>
    suspend fun countOrders(start: Long, end: Long): Int
    suspend fun pageOrders(
        start: Long,
        end: Long,
        cursor: OrderCursor?,
        limit: Int,
    ): List<OrderWithItems>
    suspend fun load(id: Long): Pair<Long, CreateOrderUiState>?
    suspend fun save(state: CreateOrderUiState, id: Long? = null): Long
    suspend fun delete(id: Long): Boolean
    fun observeStoreSettings(): Flow<StoreSettings>
    suspend fun storeSettings(): StoreSettings
    suspend fun saveStoreSettings(settings: StoreSettings)
    suspend fun deleteStoreSettings(): Boolean
}

/**
 * Room implementation.
 *
 * `save` with an id replaces the lines of that order; without an id it
 * inserts a new one. If the id disappeared meanwhile, a fresh row is inserted
 * so the cashier never loses the order. `now` is injectable for tests.
 */
class RoomOrderRepository(
    private val dao: OrderDao,
    private val storeDao: StoreSettingsDao? = null,
    private val catalogRepository: CatalogRepository? = null,
    private val syncTombstones: SyncTombstoneRecorder? = null,
    private val uidFactory: () -> String = { newSyncUid() },
    private val deviceId: suspend () -> String = { "" },
    private val onLocalChange: suspend () -> Unit = {},
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : OrderRepository {

    override fun observeRevision(): Flow<OrderRevision> = dao.observeRevision()

    override fun observeTotals(): Flow<OrderTotals> = dao.observeTotals()

    override fun observeChart(start: Long, end: Long): Flow<List<OrderChartPoint>> =
        dao.observeChart(start, end)

    override suspend fun countOrders(start: Long, end: Long): Int =
        dao.countInRange(start, end)

    override suspend fun pageOrders(
        start: Long,
        end: Long,
        cursor: OrderCursor?,
        limit: Int,
    ): List<OrderWithItems> = if (cursor == null) {
        dao.pageFirst(start, end, limit)
    } else {
        dao.pageAfter(start, end, cursor.createdAt, cursor.id, limit)
    }

    override suspend fun load(id: Long): Pair<Long, CreateOrderUiState>? {
        val saved = dao.find(id) ?: return null
        // Reopening an order should offer the cashier's current catalog for
        // adding more items, while each saved line keeps its stored values.
        val catalog = catalogRepository?.allOrderCatalog()
            ?: defaultPempekCatalog().filter(CatalogProduct::visibleInOrder)
        return OrderMapper.toState(saved, catalog, zone = storeZone())
    }

    override suspend fun save(state: CreateOrderUiState, id: Long?): Long {
        val existing = id?.let { dao.find(it)?.order }
        val uid = existing?.uid ?: uidFactory()
        val timestamp = nextSyncTimestamp(
            now = now(),
            existing = existing?.updatedAt ?: 0L,
            tombstones = syncTombstones,
            tableName = "orders",
            rowKey = uid,
        )
        val items = OrderMapper.toItemEntities(state)
        // A picked date wins. Without one, a new order keeps "now" and an edit
        // keeps the instant it was first saved with, so re-saving a past order
        // never drags it into today's report.
        val createdAt = resolveCreatedAt(
            pickedInstant = state.customer.orderInstant,
            storedCreatedAt = existing?.createdAt,
            now = timestamp,
        )
        // `created_at` is the truth; the stored label is derived from it in the
        // store's zone so the list and the receipt never disagree.
        val label = formatDayAndClock(createdAt, storeZone())
        val entity = OrderMapper.toEntity(
            state = state,
            id = id ?: 0,
            now = timestamp,
            createdAt = createdAt,
        ).copy(
            dateText = label,
            uid = uid,
            updatedBy = deviceId(),
        )
        val savedId = if (id == null) {
            dao.insert(entity, items)
        } else {
            if (existing != null && dao.replace(entity, items) > 0) {
                id
            } else {
                dao.insert(entity.copy(id = 0), items)
            }
        }
        onLocalChange()
        return savedId
    }

    /** Zone used only to turn a picked day into an instant and a label. */
    private suspend fun storeZone() = TimeZoneSetting.fromSaved(
        storeDao?.settings()?.timeZone,
    ).zone

    override suspend fun delete(id: Long): Boolean {
        val existing = dao.find(id)?.order
        if (dao.delete(id) <= 0) return false
        if (existing != null) {
            syncTombstones?.record(
                "orders",
                existing.uid,
                nextSyncTimestamp(now(), existing.updatedAt),
                deviceId(),
            )
        }
        onLocalChange()
        return true
    }

    override fun observeStoreSettings(): Flow<StoreSettings> =
        storeDao?.observe()?.map { it?.toDomain() ?: StoreSettings() }
            ?: flowOf(StoreSettings())

    override suspend fun storeSettings(): StoreSettings =
        storeDao?.settings()?.toDomain() ?: StoreSettings()

    override suspend fun saveStoreSettings(settings: StoreSettings) {
        val existing = storeDao?.settings()
        val timestamp = nextSyncTimestamp(
            now = now(),
            existing = existing?.updatedAt ?: 0L,
            tombstones = syncTombstones,
            tableName = "store",
            rowKey = "1",
        )
        storeDao?.save(
            settings.toEntity(
                timestamp = timestamp,
                existing = existing,
                updatedBy = deviceId(),
            ),
        )
        if (storeDao != null) onLocalChange()
    }

    override suspend fun deleteStoreSettings(): Boolean {
        val existing = storeDao?.settings()
        if ((storeDao?.clear() ?: 0) <= 0) return false
        syncTombstones?.record(
            "store",
            "1",
            nextSyncTimestamp(now(), existing?.updatedAt ?: 0L),
            deviceId(),
        )
        onLocalChange()
        return true
    }
}

private fun StoreSettingsEntity.toDomain(): StoreSettings = StoreSettings(
    name = name,
    phone = phone,
    tiktok = tiktok,
    showPhone = showPhone,
    showTiktok = showTiktok,
    timeZone = TimeZoneSetting.fromSaved(timeZone),
    logo = logo,
    showLogo = showLogo,
)

private fun StoreSettings.toEntity(
    timestamp: Long = 0,
    existing: StoreSettingsEntity? = null,
    updatedBy: String = "",
): StoreSettingsEntity = StoreSettingsEntity(
    name = name,
    phone = phone,
    tiktok = tiktok,
    showPhone = showPhone,
    showTiktok = showTiktok,
    timeZone = timeZone.zoneId,
    logo = logo,
    showLogo = showLogo,
    updatedAt = timestamp,
    updatedBy = updatedBy,
)
