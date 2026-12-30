package id.warung.monitor.data

import id.warung.monitor.core.PriceSuggestion as FfiPriceSuggestion
import id.warung.monitor.core.PriceSuggestionMatch as FfiPriceSuggestionMatch
import id.warung.monitor.core.PurchaseDailyTotal as FfiPurchaseDailyTotal
import id.warung.monitor.core.PurchaseReport as FfiPurchaseReport
import id.warung.monitor.core.suggestPurchasePriceFromDb
import id.warung.monitor.core.suggestPurchasePricesFromDb
import id.warung.monitor.core.summarizePurchasesFromDb
import id.warung.monitor.feature.order.domain.PriceLookup
import id.warung.monitor.feature.order.domain.PriceSuggestion
import id.warung.monitor.feature.order.domain.PriceSuggestionMatch
import id.warung.monitor.feature.order.domain.PurchaseDailyTotal
import id.warung.monitor.feature.order.domain.PurchaseEngine
import id.warung.monitor.feature.order.domain.PurchaseReport
import id.warung.monitor.feature.order.domain.ReportPeriod

/** [PurchaseEngine] backed by the Rust `report-engine` through UniFFI. */
class RustPurchaseEngine : PurchaseEngine {

    override fun summarizeFromDb(dbPath: String, period: ReportPeriod): PurchaseReport =
        reportCall {
            summarizePurchasesFromDb(
                dbPath = dbPath,
                period = period.toFfi(),
            ).toDomain()
        }

    override fun suggestPriceFromDb(
        dbPath: String,
        productId: String,
        unit: String,
        supplierKey: String,
    ): PriceSuggestion? = reportCall {
        suggestPurchasePriceFromDb(
            dbPath = dbPath,
            productId = productId,
            unit = unit,
            supplierKey = supplierKey,
        )?.toDomain()
    }

    override fun suggestPricesFromDb(
        dbPath: String,
        lookups: List<PriceLookup>,
        supplierKey: String,
    ): List<PriceSuggestion?> = reportCall {
        suggestPurchasePricesFromDb(
            dbPath = dbPath,
            requests = lookups.map { id.warung.monitor.core.PriceLookupRequest(it.productId, it.unit) },
            supplierKey = supplierKey,
        ).map { suggestion -> suggestion?.toDomain() }
    }
}

private fun FfiPurchaseReport.toDomain(): PurchaseReport = PurchaseReport(
    purchaseCount = purchaseCount.toInt(),
    totalSpend = totalSpend,
    totalPaid = totalPaid,
    outstanding = outstanding,
    daily = daily.map { day ->
        PurchaseDailyTotal(
            date = day.date,
            purchaseCount = day.purchaseCount.toInt(),
            spend = day.spend,
        )
    },
)

private fun FfiPurchaseDailyTotal.toDomain(): PurchaseDailyTotal = PurchaseDailyTotal(
    date = date,
    purchaseCount = purchaseCount.toInt(),
    spend = spend,
)

private fun FfiPriceSuggestion.toDomain(): PriceSuggestion = PriceSuggestion(
    priceIdr = priceIdr,
    supplierName = supplierName,
    purchasedAt = purchasedAt,
    matchKind = when (matchKind) {
        FfiPriceSuggestionMatch.SAME_SUPPLIER -> PriceSuggestionMatch.SameSupplier
        FfiPriceSuggestionMatch.OTHER_SUPPLIER -> PriceSuggestionMatch.OtherSupplier
    },
)
