package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.OrderDao
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.core.database.StoreSettingsDao
import id.warung.monitor.core.database.StoreSettingsEntity
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Local CRUD for saved orders, backed by Room. */
interface OrderRepository {
    fun observeAll(): Flow<List<OrderWithItems>>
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
    private val now: () -> Long = { System.currentTimeMillis() },
) : OrderRepository {

    override fun observeAll(): Flow<List<OrderWithItems>> = dao.observeAll()

    override suspend fun load(id: Long): Pair<Long, CreateOrderUiState>? =
        dao.find(id)?.let(OrderMapper::toState)

    override suspend fun save(state: CreateOrderUiState, id: Long?): Long {
        val timestamp = now()
        val items = OrderMapper.toItemEntities(state)
        return if (id == null) {
            dao.insert(OrderMapper.toEntity(state, 0, timestamp), items)
        } else {
            val existing = dao.find(id)?.order
            val entity = OrderMapper.toEntity(
                state = state,
                id = id,
                now = timestamp,
                createdAt = existing?.createdAt ?: timestamp,
            )
            if (existing != null && dao.replace(entity, items) > 0) {
                id
            } else {
                dao.insert(entity.copy(id = 0), items)
            }
        }
    }

    override suspend fun delete(id: Long): Boolean = dao.delete(id) > 0

    override fun observeStoreSettings(): Flow<StoreSettings> =
        storeDao?.observe()?.map { it?.toDomain() ?: StoreSettings() }
            ?: kotlinx.coroutines.flow.flowOf(StoreSettings())

    override suspend fun storeSettings(): StoreSettings =
        storeDao?.settings()?.toDomain() ?: StoreSettings()

    override suspend fun saveStoreSettings(settings: StoreSettings) {
        storeDao?.save(settings.toEntity())
    }

    override suspend fun deleteStoreSettings(): Boolean =
        (storeDao?.clear() ?: 0) > 0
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

private fun StoreSettings.toEntity(): StoreSettingsEntity = StoreSettingsEntity(
    name = name,
    phone = phone,
    tiktok = tiktok,
    showPhone = showPhone,
    showTiktok = showTiktok,
    timeZone = timeZone.zoneId,
    logo = logo,
    showLogo = showLogo,
)
