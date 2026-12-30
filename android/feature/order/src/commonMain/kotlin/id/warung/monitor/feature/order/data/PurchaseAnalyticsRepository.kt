package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.PriceSuggestion
import id.warung.monitor.feature.order.domain.PriceLookup
import id.warung.monitor.feature.order.domain.PurchaseEngine
import id.warung.monitor.feature.order.domain.PurchaseReport
import id.warung.monitor.feature.order.domain.ReportPeriod
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Runs Rust purchase reads and price suggestions off the main thread. */
class PurchaseAnalyticsRepository(
    private val engine: PurchaseEngine?,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    suspend fun summarizeFromDb(dbPath: String, period: ReportPeriod): PurchaseReport? =
        withContext(dispatcher) {
            engine?.summarizeFromDb(dbPath, period)
        }

    suspend fun suggestPriceFromDb(
        dbPath: String,
        productId: String,
        unit: String,
        supplierKey: String,
    ): PriceSuggestion? = withContext(dispatcher) {
        engine?.suggestPriceFromDb(dbPath, productId, unit, supplierKey)
    }

    suspend fun suggestPricesFromDb(
        dbPath: String,
        lookups: List<PriceLookup>,
        supplierKey: String,
    ): List<PriceSuggestion?> = withContext(dispatcher) {
        if (lookups.isEmpty()) {
            emptyList()
        } else {
            engine?.suggestPricesFromDb(dbPath, lookups, supplierKey) ?: List(lookups.size) { null }
        }
    }
}
