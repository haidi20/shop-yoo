package id.warung.shop.shared.spike

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.TimeSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.runBlocking
import platform.Foundation.NSFileManager
import platform.Foundation.NSTemporaryDirectory
import platform.Foundation.NSUUID

private const val HARD_ROWS = 50_000
private const val HARD_BATCH = 1_000
private const val HARD_CYCLES = 3

class ProbeDatabaseHardTest {
    @OptIn(ExperimentalForeignApi::class)
    @Test
    fun roomKmpSurvivesFiftyThousandRowsRepeatedCyclesAndReopen() = runBlocking {
        val path = testDatabasePath()
        removeDatabase(path)
        try {
            val started = TimeSource.Monotonic.markNow()
            repeat(HARD_CYCLES) { cycle ->
                val database = openProbeDatabase(path)
                try {
                    database.probeDao().clear()
                    for (startId in 0 until HARD_ROWS step HARD_BATCH) {
                        val endId = minOf(startId + HARD_BATCH, HARD_ROWS)
                        database.probeDao().insertAll(
                            (startId until endId).map { index ->
                                ProbeEntity(
                                    id = index.toLong(),
                                    note = "cycle-$cycle-row-$index",
                                )
                            },
                        )
                    }
                    assertEquals(HARD_ROWS.toLong(), database.probeDao().count())
                } finally {
                    database.close()
                }

                val reopened = openProbeDatabase(path)
                try {
                    assertEquals(HARD_ROWS.toLong(), reopened.probeDao().count())
                    assertEquals("cycle-$cycle-row-0", reopened.probeDao().note(0))
                    assertEquals(
                        "cycle-$cycle-row-${HARD_ROWS - 1}",
                        reopened.probeDao().note((HARD_ROWS - 1).toLong()),
                    )
                } finally {
                    reopened.close()
                }
            }
            val elapsed = started.elapsedNow()
            println(
                "SHOPYOO_HARD_IOS room rows=$HARD_ROWS cycles=$HARD_CYCLES " +
                    "elapsed_ms=${elapsed.inWholeMilliseconds}",
            )
            assertTrue(
                elapsed.inWholeSeconds < 120,
                "Room KMP hard test took ${elapsed.inWholeSeconds}s",
            )
        } finally {
            removeDatabase(path)
        }
    }

    @OptIn(ExperimentalForeignApi::class)
    private fun testDatabasePath(): String =
        "${NSTemporaryDirectory()}shop-yoo-room-hard-${NSUUID().UUIDString}.db"

    @OptIn(ExperimentalForeignApi::class)
    private fun removeDatabase(path: String) {
        listOf("", "-wal", "-shm").forEach { suffix ->
            NSFileManager.defaultManager.removeItemAtPath(path + suffix, error = null)
        }
    }
}
