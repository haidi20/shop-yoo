package id.warung.monitor.core.database

import androidx.room.RoomDatabase
import androidx.room.Transactor
import androidx.room.useWriterConnection

/**
 * Runs [block] inside one writer transaction for Room KMP.
 *
 * `androidx.room.withTransaction` remains Android-only in Room 2.8.5. This
 * helper uses the common transactor API so Android and iOS share the same
 * transaction boundary.
 */
suspend fun <R> RoomDatabase.withRoomTransaction(block: suspend () -> R): R =
    useWriterConnection { transactor ->
        transactor.withTransaction(Transactor.SQLiteTransactionType.IMMEDIATE) {
            block()
        }
    }
