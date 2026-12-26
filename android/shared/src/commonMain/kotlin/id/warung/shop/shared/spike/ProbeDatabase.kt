package id.warung.shop.shared.spike

import androidx.room.ConstructedBy
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor

@Entity(tableName = "probe")
internal data class ProbeEntity(
    @PrimaryKey val id: Long,
    val note: String,
)

@Dao
internal interface ProbeDao {
    @Insert
    suspend fun insert(entity: ProbeEntity)

    @Insert
    suspend fun insertAll(entities: List<ProbeEntity>)

    @Query("SELECT note FROM probe WHERE id = :id")
    suspend fun note(id: Long): String?

    @Query("SELECT COUNT(*) FROM probe")
    suspend fun count(): Long

    @Query("DELETE FROM probe")
    suspend fun clear()
}

@Database(entities = [ProbeEntity::class], version = 1, exportSchema = false)
@ConstructedBy(ProbeDatabaseConstructor::class)
internal abstract class ProbeDatabase : RoomDatabase() {
    abstract fun probeDao(): ProbeDao
}

@Suppress("KotlinNoActualForExpect")
internal expect object ProbeDatabaseConstructor : RoomDatabaseConstructor<ProbeDatabase> {
    override fun initialize(): ProbeDatabase
}

internal expect fun probeDatabasePath(): String
internal expect fun openProbeDatabase(path: String): ProbeDatabase

internal suspend fun runProbeDatabaseRoundTrip(path: String): String {
    val first = openProbeDatabase(path)
    try {
        first.probeDao().apply {
            clear()
            insert(ProbeEntity(id = 1, note = "room-kmp-ok"))
        }
    } finally {
        first.close()
    }

    val reopened = openProbeDatabase(path)
    return try {
        val note = reopened.probeDao().note(1)
        if (note == "room-kmp-ok") {
            "Room KMP OK: $note"
        } else {
            "Room KMP mismatch: $note"
        }
    } finally {
        reopened.close()
    }
}
