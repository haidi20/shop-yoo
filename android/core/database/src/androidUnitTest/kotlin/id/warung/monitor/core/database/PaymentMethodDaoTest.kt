package id.warung.monitor.core.database

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class PaymentMethodDaoTest {

    private lateinit var database: MonitorDatabase
    private lateinit var dao: PaymentMethodDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = database.paymentMethods()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun method(id: String, position: Int) =
        PaymentMethodEntity(id = id, name = "Metode $id", position = position)

    @Test
    fun seed_runs_once_and_is_marked() = runTest {
        dao.seedIfUnseeded(listOf(method("1", 1), method("2", 2)))
        dao.seedIfUnseeded(listOf(method("3", 3)))

        assertEquals(listOf("1", "2"), dao.all().map { it.id })
        assertEquals(true, dao.seeded())
    }

    @Test
    fun an_emptied_list_is_not_seeded_again() = runTest {
        dao.seedIfUnseeded(listOf(method("1", 1)))

        assertEquals(1, dao.delete("1"))
        dao.seedIfUnseeded(listOf(method("1", 1)))

        assertEquals(0, dao.all().size)
        assertEquals(true, dao.seeded())
    }

    @Test
    fun flow_orders_by_position_and_upsert_replaces_the_row() = runTest {
        dao.upsert(method("b", 2))
        dao.upsert(method("a", 1))

        assertEquals(listOf("a", "b"), dao.observeAll().first().map { it.id })

        dao.upsert(method("a", 1).copy(name = "Nama baru"))

        assertEquals("Nama baru", dao.all().first { it.id == "a" }.name)
        assertEquals(2, dao.maxPosition())
    }

    @Test
    fun delete_reports_whether_a_row_existed() = runTest {
        dao.upsert(method("a", 1))

        assertEquals(1, dao.delete("a"))
        assertEquals(0, dao.delete("a"))
        assertNull(dao.seeded())
        assertEquals(0, dao.all().size)
    }
}
