package id.warung.monitor.core.database

import android.content.Context
import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.execSQL

internal actual fun sqlMigration(
    startVersion: Int,
    endVersion: Int,
    statements: List<String>,
): Migration = object : Migration(startVersion, endVersion) {
    override fun migrate(db: SupportSQLiteDatabase) {
        statements.forEach(db::execSQL)
    }

    override fun migrate(connection: SQLiteConnection) {
        statements.forEach(connection::execSQL)
    }
}

/** Opens the production database through Android's framework SQLite helper. */
fun MonitorDatabase.Companion.create(context: Context): MonitorDatabase =
    Room.databaseBuilder(context, MonitorDatabase::class.java, MonitorDatabase.NAME)
        .configureMonitorDatabase()
        .build()
