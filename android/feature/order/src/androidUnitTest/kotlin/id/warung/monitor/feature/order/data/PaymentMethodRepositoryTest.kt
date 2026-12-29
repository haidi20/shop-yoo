package id.warung.monitor.feature.order.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.RoomSyncTombstoneRecorder
import id.warung.monitor.feature.order.domain.PaymentMethod
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PaymentMethodRepositoryTest {

    private lateinit var database: MonitorDatabase

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun recreating_same_payment_method_in_one_millisecond_is_newer_than_its_tombstone() = runTest {
        val repository = RoomPaymentMethodRepository(
            dao = database.paymentMethods(),
            syncTombstones = RoomSyncTombstoneRecorder(database.sync()),
            now = { 1_000L },
        )
        val method = PaymentMethod(id = "m1", name = "Tunai")

        repository.upsert(method)
        assertTrue(repository.delete("m1"))
        repository.upsert(method.copy(name = "Tunai baru"))

        assertEquals(1_001L, database.sync().tombstone("payment_methods", "m1")?.deletedAt)
        assertEquals(1_002L, database.paymentMethods().find("m1")?.updatedAt)
    }
}
