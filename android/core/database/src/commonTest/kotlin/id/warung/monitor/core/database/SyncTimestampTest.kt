package id.warung.monitor.core.database

import kotlin.test.Test
import kotlin.test.assertEquals

class SyncTimestampTest {

    @Test
    fun local_writes_always_get_a_strictly_newer_version() {
        assertEquals(1_000L, nextSyncTimestamp(now = 1_000L, existing = 0L))
        assertEquals(1_001L, nextSyncTimestamp(now = 1_000L, existing = 1_000L))
        assertEquals(2_001L, nextSyncTimestamp(now = 2_000L, existing = 2_000L))
        assertEquals(5_000L, nextSyncTimestamp(now = 5_000L, existing = 4_999L))
    }
}
