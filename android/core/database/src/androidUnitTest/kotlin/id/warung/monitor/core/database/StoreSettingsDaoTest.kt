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
class StoreSettingsDaoTest {

    private lateinit var database: MonitorDatabase
    private lateinit var dao: StoreSettingsDao

    @Before
    fun setUp() {
        database = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(),
            MonitorDatabase::class.java,
        ).allowMainThreadQueries().build()
        dao = database.storeSettings()
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun row(showPhone: Boolean = true) = StoreSettingsEntity(
        name = "Cemilin Pempek Samarinda",
        phone = "081234",
        tiktok = "cemilinpempek",
        showPhone = showPhone,
        showTiktok = true,
        timeZone = "Asia/Makassar",
    )

    @Test
    fun settings_is_null_before_the_first_save() = runTest {
        assertNull(dao.settings())
        assertNull(dao.observe().first())
    }

    @Test
    fun save_keeps_a_single_row_and_replace_updates_it() = runTest {
        dao.save(row())
        dao.save(row(showPhone = false))

        val saved = dao.settings()
        assertEquals("Cemilin Pempek Samarinda", saved?.name)
        assertEquals(false, saved?.showPhone)
        assertEquals(saved, dao.observe().first())
    }

    @Test
    fun saved_value_survives_when_the_row_is_hidden() = runTest {
        dao.save(row(showPhone = false))

        val saved = dao.settings()
        assertEquals("081234", saved?.phone)
        assertEquals(false, saved?.showPhone)
    }

    @Test
    fun time_zone_is_saved_with_the_row() = runTest {
        dao.save(row().copy(timeZone = "Asia/Jakarta"))

        assertEquals("Asia/Jakarta", dao.settings()?.timeZone)
        assertEquals("Asia/Jakarta", dao.observe().first()?.timeZone)
    }

    @Test
    fun clear_deletes_the_row_and_the_flow_reports_it() = runTest {
        dao.save(row())

        assertEquals(1, dao.clear())

        assertNull(dao.settings())
        assertNull(dao.observe().first())
        assertEquals(0, dao.clear())
    }
}
