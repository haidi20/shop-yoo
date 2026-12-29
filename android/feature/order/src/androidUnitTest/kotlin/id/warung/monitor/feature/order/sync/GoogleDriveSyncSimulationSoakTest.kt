package id.warung.monitor.feature.order.sync

import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * Opt-in soak simulation, skipped unless the environment asks for it.
 *
 * Example:
 * `SHOPYOO_SYNC_SIM_CASES=10000 SHOPYOO_SYNC_SIM_START_SEED=100000 ./gradlew :feature:order:testDebugUnitTest`
 */
class GoogleDriveSyncSimulationSoakTest {

    @Test
    fun optional_soak_runs_requested_seed_count() = runBlocking {
        val count = System.getenv("SHOPYOO_SYNC_SIM_CASES")?.toIntOrNull() ?: 0
        assumeTrue(
            "Set SHOPYOO_SYNC_SIM_CASES to run extra Google Drive sync simulation seeds",
            count > 0,
        )
        val start = System.getenv("SHOPYOO_SYNC_SIM_START_SEED")?.toIntOrNull() ?: 1
        for (seed in start until start + count) {
            runSyncSimulation(seed)
        }
    }
}
