package id.warung.monitor.feature.order.ui

import id.warung.monitor.feature.order.data.ReportRepository
import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.ReportCancelHandle
import id.warung.monitor.feature.order.domain.ReportCancelled
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.ReportFailure
import id.warung.monitor.feature.order.domain.ReportOrderInput
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.TransactionReport
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The report loader keeps "no data in this period", "could not run" and
 * "failed" apart (N1-N10).
 */
class ReportLoadTest {

    private val period = ReportPeriod(
        preset = id.warung.monitor.feature.order.domain.ReportPreset.Today,
        zoneId = "Asia/Makassar",
        nowMillis = 1_797_681_600_000,
    )

    private val month = period.copy(preset = id.warung.monitor.feature.order.domain.ReportPreset.Month)

    private fun emptyResult(orders: Int = 0) = ReportResult(
        transactions = TransactionReport(
            orderCount = orders,
            revenue = if (orders > 0) 90_000 else 0,
            average = if (orders > 0) 90_000 else 0,
            daily = emptyList(),
            rows = emptyList(),
        ),
        products = ProductReport(
            totalQty = if (orders > 0) 2 else 0,
            revenue = if (orders > 0) 90_000 else 0,
            uniqueProducts = if (orders > 0) 1 else 0,
            rows = emptyList(),
        ),
        scannedOrders = orders.toLong(),
    )

    private inner class FakeEngine(
        private val answer: (ReportPeriod) -> ReportResult,
    ) : ReportEngine {
        var calls = 0
        val windows: MutableList<PeriodBounds> = mutableListOf()

        // A distinct window per preset, so the test can tell which period the
        // loader decided to read without a real calendar.
        override fun periodBounds(period: ReportPeriod): PeriodBounds =
            PeriodBounds(
                startMillis = period.preset.ordinal.toLong(),
                endMillis = period.preset.ordinal.toLong() + 1,
                zoneId = period.zoneId,
            )

        override fun summarizeTransactions(
            period: ReportPeriod,
            orders: List<ReportOrderInput>,
        ): TransactionReport = answer(period).transactions

        override fun summarizeProducts(
            period: ReportPeriod,
            orders: List<ReportOrderInput>,
        ): ProductReport = answer(period).products

        override fun summarizeFromDb(
            dbPath: String,
            period: ReportPeriod,
            hiddenProductIds: Set<String>,
        ): ReportResult {
            calls += 1
            return answer(period)
        }

        // The loader must send the window it got from `periodBounds`, so the
        // fake rebuilds the same period key instead of ignoring the bounds.
        override fun summarizeFromDbBounds(
            dbPath: String,
            bounds: PeriodBounds,
            hiddenProductIds: Set<String>,
        ): ReportResult {
            calls += 1
            windows += bounds
            val period = when (bounds.startMillis.toInt()) {
                id.warung.monitor.feature.order.domain.ReportPreset.Month.ordinal -> month
                id.warung.monitor.feature.order.domain.ReportPreset.Week.ordinal ->
                    period.copy(preset = id.warung.monitor.feature.order.domain.ReportPreset.Week)
                else -> period
            }
            return answer(period)
        }
    }

    private suspend fun load(
        engine: ReportEngine?,
        dbPath: String? = "/data/monitor.db",
        productsPeriod: ReportPeriod = period,
    ) = loadReport(
        repository = engine?.let { ReportRepository(it) },
        dbPath = dbPath,
        transactionsPeriod = period,
        productsPeriod = productsPeriod,
        hiddenProductIds = emptySet(),
    )

    @Test
    fun zero_orders_is_ready_with_an_empty_result_not_unavailable() = runTest {
        val state = load(FakeEngine { emptyResult() })

        assertTrue(state is ReportLoadState.Ready)
        assertEquals(0, (state as ReportLoadState.Ready).result.transactions.orderCount)
    }

    @Test
    fun each_tab_is_read_with_its_own_period() = runTest {
        val engine = FakeEngine { if (it.preset == month.preset) emptyResult(2) else emptyResult() }

        val state = load(engine, productsPeriod = month) as ReportLoadState.Ready

        assertEquals(2, engine.calls)
        assertEquals(0, state.result.transactions.orderCount)
        assertEquals(90_000, state.result.products.revenue)
    }

    @Test
    fun the_engine_receives_the_exact_window_kotlin_decided() = runTest {
        val engine = FakeEngine { emptyResult() }

        load(engine, productsPeriod = month)

        val today = PeriodBounds(
            startMillis = id.warung.monitor.feature.order.domain.ReportPreset.Today.ordinal.toLong(),
            endMillis = id.warung.monitor.feature.order.domain.ReportPreset.Today.ordinal.toLong() + 1,
            zoneId = "Asia/Makassar",
        )
        val thisMonth = PeriodBounds(
            startMillis = id.warung.monitor.feature.order.domain.ReportPreset.Month.ordinal.toLong(),
            endMillis = id.warung.monitor.feature.order.domain.ReportPreset.Month.ordinal.toLong() + 1,
            zoneId = "Asia/Makassar",
        )
        assertEquals(listOf(today, thisMonth), engine.windows)
    }

    @Test
    fun a_missing_report_engine_is_explained_not_silent() = runTest {
        val state = load(engine = null)

        assertEquals(ReportLoadState.Unavailable(REPORT_NO_ENGINE_REASON), state)
    }

    @Test
    fun a_missing_database_path_is_explained_not_silent() = runTest {
        val state = load(FakeEngine { emptyResult() }, dbPath = null)

        assertEquals(ReportLoadState.Unavailable(REPORT_NO_DB_REASON), state)
    }

    @Test
    fun a_schema_failure_keeps_its_friendly_message() = runTest {
        val state = load(FakeEngine { throw ReportFailure("Perbarui aplikasi") })

        assertEquals(ReportLoadState.Failed("Perbarui aplikasi"), state)
    }

    @Test
    fun a_busy_database_keeps_its_friendly_message() = runTest {
        val state = load(FakeEngine { throw ReportFailure("Data sedang dipakai, coba lagi") })

        assertEquals(ReportLoadState.Failed("Data sedang dipakai, coba lagi"), state)
    }

    @Test
    fun an_unmapped_exception_never_leaks_its_raw_message() = runTest {
        val state = load(FakeEngine { throw RuntimeException("UniFFI API checksum mismatch") })

        val message = (state as ReportLoadState.Failed).message
        assertTrue(message, !message.contains("uniffi", ignoreCase = true))
    }

    @Test
    fun a_null_engine_answer_is_unavailable_not_zero() = runTest {
        val repository = ReportRepository(engine = null)

        val state = loadReport(
            repository = repository,
            dbPath = "/data/monitor.db",
            transactionsPeriod = period,
            productsPeriod = period,
            hiddenProductIds = emptySet(),
        )

        assertEquals(ReportLoadState.Unavailable(REPORT_NO_ENGINE_REASON), state)
    }

    @Test
    fun a_cancelled_read_is_not_shown_as_a_failure_or_an_empty_period() = runTest {
        val engine = object : ReportEngine by FakeEngine({ emptyResult() }) {
            override fun newCancelHandle(): ReportCancelHandle = object : ReportCancelHandle {
                override fun cancel() = Unit
            }

            override fun summarizeFromDbBoundsCancellable(
                dbPath: String,
                bounds: PeriodBounds,
                hiddenProductIds: Set<String>,
                cancel: ReportCancelHandle,
            ): ReportResult = throw ReportCancelled()
        }

        assertEquals(ReportLoadState.Cancelled, load(engine))
    }

    @Test
    fun one_pass_serves_both_tabs_when_their_periods_match() = runTest {
        val engine = FakeEngine { emptyResult(1) }

        load(engine, productsPeriod = period)

        assertEquals(1, engine.calls)
    }

    @Test
    fun a_new_filter_cancels_the_previous_read_handle() = runTest {
        var cancelled = 0
        val first = object : ReportCancelHandle {
            override fun cancel() {
                cancelled += 1
            }
        }
        val second = object : ReportCancelHandle {
            override fun cancel() {
                cancelled += 10
            }
        }
        val holder = ReportCancelHandleHolder()

        holder.replace(first)
        holder.replace(second)
        assertEquals("starting a read cancels the old one", 1, cancelled)

        holder.cancelCurrent()
        assertEquals("closing the screen cancels the read in flight", 11, cancelled)
        holder.cancelCurrent()
        assertEquals("cancelling twice must not double count", 11, cancelled)
    }
}
