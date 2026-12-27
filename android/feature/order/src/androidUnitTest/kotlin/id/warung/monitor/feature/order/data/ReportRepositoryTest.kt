package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.TransactionReport
import id.warung.monitor.feature.order.domain.ProductReport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

/** Engine double that records what reached it; no FFI or Rust is loaded. */
private class RecordingReportEngine : ReportEngine {
    override fun periodBounds(period: ReportPeriod): PeriodBounds =
        PeriodBounds(startMillis = 0, endMillis = Long.MAX_VALUE)

    var lastDbPath: String? = null
    var lastHidden: Set<String> = emptySet()
    var lastBounds: PeriodBounds? = null

    override fun summarizeFromDbBounds(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
    ): ReportResult {
        lastDbPath = dbPath
        lastHidden = hiddenProductIds
        lastBounds = bounds
        return ReportResult(
            transactions = TransactionReport(0, 0, 0, emptyList(), emptyList()),
            products = ProductReport(0, 0, 0, emptyList()),
            scannedOrders = 0,
        )
    }
}

class ReportRepositoryTest {

    private val period = ReportPeriod(
        preset = id.warung.monitor.feature.order.domain.ReportPreset.Today,
        zoneId = "Asia/Makassar",
        nowMillis = 1_797_681_600_000,
    )

    @Test
    fun the_window_decided_by_kotlin_reaches_the_engine_unchanged() = runTest {
        val engine = RecordingReportEngine()
        val repository = ReportRepository(engine)
        val bounds = PeriodBounds(startMillis = 10, endMillis = 20, zoneId = "Asia/Makassar")

        repository.summarizeFromDbBounds("/data/monitor.db", bounds, setOf("cat_2"))

        assertEquals(bounds, engine.lastBounds)
        assertEquals(setOf("cat_2"), engine.lastHidden)
    }
}
