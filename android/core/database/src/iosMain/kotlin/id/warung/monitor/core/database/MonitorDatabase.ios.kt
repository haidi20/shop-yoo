package id.warung.monitor.core.database

import androidx.room.Room
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask

internal actual fun sqlMigration(
    startVersion: Int,
    endVersion: Int,
    statements: List<String>,
): Migration = object : Migration(startVersion, endVersion) {
    override fun migrate(connection: SQLiteConnection) {
        statements.forEach(connection::execSQL)
    }
}

/**
 * Shared database path for Room and the Rust report reader.
 *
 * The directory is created eagerly because Room and SQLite open the file by
 * path rather than through an app-sandbox API.
 */
@OptIn(ExperimentalForeignApi::class)
fun monitorDatabasePath(): String {
    val base = NSSearchPathForDirectoriesInDomains(
        NSApplicationSupportDirectory,
        NSUserDomainMask,
        true,
    ).first() as String
    val directory = "$base/shop-yoo"
    NSFileManager.defaultManager.createDirectoryAtPath(
        path = directory,
        withIntermediateDirectories = true,
        attributes = null,
        error = null,
    )
    return "$directory/${MonitorDatabase.NAME}"
}

/** Opens the production database with Room KMP's bundled SQLite driver. */
fun MonitorDatabase.Companion.open(
    path: String = monitorDatabasePath(),
): MonitorDatabase = Room.databaseBuilder<MonitorDatabase>(name = path)
    .setDriver(BundledSQLiteDriver())
    .configureMonitorDatabase()
    .build()
