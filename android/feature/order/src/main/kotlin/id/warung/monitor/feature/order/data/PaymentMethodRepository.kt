package id.warung.monitor.feature.order.data

import id.warung.monitor.core.database.PaymentMethodDao
import id.warung.monitor.core.database.PaymentMethodEntity
import id.warung.monitor.feature.order.domain.PaymentMethod
import id.warung.monitor.feature.order.domain.defaultPaymentMethods
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart

/** Local CRUD for the payment methods shown on the order form. */
interface PaymentMethodRepository {
    fun observeAll(): Flow<List<PaymentMethod>>
    suspend fun upsert(method: PaymentMethod)
    suspend fun delete(id: String): Boolean
}

/**
 * Room implementation.
 *
 * [seedDefaults] comes from the build's dev flag. Dev builds copy the starting
 * list once (guarded by the `payment_method_meta` marker); production starts
 * empty. Afterwards the table is the only source: an edited, emptied or
 * extended list survives restarts and is never overwritten by the defaults.
 */
class RoomPaymentMethodRepository(
    private val dao: PaymentMethodDao,
    private val seedDefaults: Boolean = false,
) : PaymentMethodRepository {

    override fun observeAll(): Flow<List<PaymentMethod>> =
        dao.observeAll()
            .onStart { ensureSeeded() }
            .map { rows -> rows.map(PaymentMethodEntity::toDomain) }

    override suspend fun upsert(method: PaymentMethod) {
        ensureSeeded()
        val name = method.name.trim()
        if (name.isEmpty()) return
        val position = dao.all().firstOrNull { it.id == method.id }?.position
            ?: (dao.maxPosition() + 1)
        dao.upsert(PaymentMethodEntity(id = method.id, name = name, position = position))
    }

    override suspend fun delete(id: String): Boolean {
        ensureSeeded()
        return dao.delete(id) > 0
    }

    private suspend fun ensureSeeded() {
        if (!seedDefaults) return
        dao.seedIfUnseeded(
            defaults = defaultPaymentMethods().mapIndexed { index, method ->
                PaymentMethodEntity(id = method.id, name = method.name, position = index + 1)
            },
        )
    }
}

private fun PaymentMethodEntity.toDomain(): PaymentMethod = PaymentMethod(id = id, name = name)
