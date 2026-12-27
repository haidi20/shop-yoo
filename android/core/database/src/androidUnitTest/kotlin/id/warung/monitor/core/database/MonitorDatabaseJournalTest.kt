package id.warung.monitor.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Rust report reader relies on WAL so it never blocks Room writes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class MonitorDatabaseJournalTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()

    @After
    fun tearDown() {
        context.deleteDatabase(MonitorDatabase.NAME)
    }

    @Test
    fun production_database_uses_wal() {
        val database = MonitorDatabase.create(context)
        try {
            val mode = database.openHelper.writableDatabase
                .query("PRAGMA journal_mode")
                .use { cursor ->
                    cursor.moveToFirst()
                    cursor.getString(0)
                }

            assertEquals("wal", mode.lowercase())
        } finally {
            database.close()
        }
    }
}
