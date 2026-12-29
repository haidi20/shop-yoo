package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.PaymentMethodDao
import id.warung.monitor.core.database.PaymentMethodEntity
import id.warung.monitor.core.database.SyncTombstoneRecorder
import id.warung.monitor.core.database.nextSyncTimestamp
import id.warung.monitor.feature.order.domain.PaymentMethod
import id.warung.monitor.feature.order.domain.defaultPaymentMethods
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlin.time.Clock

/** Local CRUD for the payment methods shown on the order form. */
interface PaymentMethodRepository {
    fun observeAll(): Flow<List<PaymentMethod>>
    suspend fun upsert(method: PaymentMethod)
    suspend fun delete(id: String): Boolean
}

/**
 * Room implementation.
 *
 * The starting list is copied into Room exactly once in every build, dev or
 * production, guarded by the `payment_method_meta` marker, so a fresh install
 * always has the common methods ready. Afterwards the table is the only
 * source: an edited, emptied or extended list survives restarts and is never
 * overwritten by the defaults.
 */
class RoomPaymentMethodRepository(
    private val dao: PaymentMethodDao,
    private val syncTombstones: SyncTombstoneRecorder? = null,
    private val deviceId: suspend () -> String = { "" },
    private val onLocalChange: suspend () -> Unit = {},
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) : PaymentMethodRepository {

    override fun observeAll(): Flow<List<PaymentMethod>> =
        dao.observeAll()
            .onStart { ensureSeeded() }
            .map { rows -> rows.map(PaymentMethodEntity::toDomain) }

    override suspend fun upsert(method: PaymentMethod) {
        ensureSeeded()
        val name = method.name.trim()
        if (name.isEmpty()) return
        val existing = dao.find(method.id)
        val position = existing?.position ?: (dao.maxPosition() + 1)
        val timestamp = nextSyncTimestamp(
            now = now(),
            existing = existing?.updatedAt ?: 0L,
            tombstones = syncTombstones,
            tableName = "payment_methods",
            rowKey = method.id,
        )
        dao.upsert(
            PaymentMethodEntity(
                id = method.id,
                name = name,
                position = position,
                updatedAt = timestamp,
                updatedBy = deviceId(),
            ),
        )
        onLocalChange()
    }

    override suspend fun delete(id: String): Boolean {
        ensureSeeded()
        val existing = dao.find(id)
        if (dao.delete(id) <= 0) return false
        syncTombstones?.record(
            "payment_methods",
            id,
            nextSyncTimestamp(now(), existing?.updatedAt ?: 0L),
            deviceId(),
        )
        onLocalChange()
        return true
    }

    private suspend fun ensureSeeded() {
        dao.seedIfUnseeded(
            defaults = defaultPaymentMethods().mapIndexed { index, method ->
                PaymentMethodEntity(id = method.id, name = method.name, position = index + 1)
            },
        )
    }
}

private fun PaymentMethodEntity.toDomain(): PaymentMethod = PaymentMethod(id = id, name = name)
