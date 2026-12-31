package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.DailyTotal
import id.warung.monitor.feature.order.domain.PriceSuggestion
import id.warung.monitor.feature.order.domain.PriceSuggestionMatch
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.ProductSales
import id.warung.monitor.feature.order.domain.PurchaseDailyTotal
import id.warung.monitor.feature.order.domain.PurchaseReport
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.TransactionReport
import id.warung.monitor.feature.order.domain.TransactionRow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * DTOs for the JSON the Rust report ABI returns.
 *
 * The fixed-layout request and the engine's own rules stay in Rust; only the
 * variable-length rows travel as JSON so this module can decode them with
 * explicit types instead of reading a `RustBuffer` by hand. Unknown keys are
 * ignored, so a newer Rust build that adds a column cannot break an older
 * app, and every missing number falls back to zero rather than throwing.
 */
internal val iosReportJson: Json = Json {
    ignoreUnknownKeys = true
    explicitNulls = false
}

@Serializable
private data class DailyTotalDto(
    val date: String = "",
    val orderCount: Int = 0,
    val revenue: Long = 0,
)

@Serializable
private data class TransactionRowDto(
    val id: Long = 0,
    val createdAt: Long = 0,
    val date: String = "",
    val customerName: String = "",
    val paymentMethod: String = "",
    val grandTotal: Long = 0,
    val itemCount: Int = 0,
)

@Serializable
private data class TransactionReportDto(
    val orderCount: Int = 0,
    val revenue: Long = 0,
    val average: Long = 0,
    val daily: List<DailyTotalDto> = emptyList(),
    val rows: List<TransactionRowDto> = emptyList(),
    val rowsTruncated: Boolean = false,
)

@Serializable
private data class ProductSalesDto(
    val key: String = "",
    val name: String = "",
    val badgeLabel: String = "",
    val qty: Long = 0,
    val revenue: Long = 0,
)

@Serializable
private data class ProductReportDto(
    val totalQty: Long = 0,
    val revenue: Long = 0,
    val uniqueProducts: Int = 0,
    val rows: List<ProductSalesDto> = emptyList(),
    val productsTruncated: Boolean = false,
)

@Serializable
private data class ReportResultDto(
    val transactions: TransactionReportDto = TransactionReportDto(),
    val products: ProductReportDto = ProductReportDto(),
    val scannedOrders: Long = 0,
)

@Serializable
private data class PurchaseDailyTotalDto(
    val date: String = "",
    val purchaseCount: Int = 0,
    val spend: Long = 0,
)

@Serializable
private data class PurchaseReportDto(
    val purchaseCount: Int = 0,
    val totalSpend: Long = 0,
    val totalPaid: Long = 0,
    val outstanding: Long = 0,
    val daily: List<PurchaseDailyTotalDto> = emptyList(),
)

@Serializable
private data class PriceSuggestionDto(
    val priceIdr: Long = 0,
    val supplierName: String = "",
    val purchasedAt: Long = 0,
    val matchKind: String = "",
)

/** Decodes the report JSON into the shared domain types. */
internal fun parseReportResult(text: String): ReportResult {
    val dto = iosReportJson.decodeFromString<ReportResultDto>(text)
    return ReportResult(
        transactions = TransactionReport(
            orderCount = dto.transactions.orderCount,
            revenue = dto.transactions.revenue,
            average = dto.transactions.average,
            daily = dto.transactions.daily.map { day ->
                DailyTotal(
                    date = day.date,
                    orderCount = day.orderCount,
                    revenue = day.revenue,
                )
            },
            rows = dto.transactions.rows.map { row ->
                TransactionRow(
                    id = row.id,
                    createdAt = row.createdAt,
                    date = row.date,
                    customerName = row.customerName,
                    paymentMethod = row.paymentMethod,
                    grandTotal = row.grandTotal,
                    itemCount = row.itemCount,
                )
            },
            rowsTruncated = dto.transactions.rowsTruncated,
        ),
        products = ProductReport(
            totalQty = dto.products.totalQty,
            revenue = dto.products.revenue,
            uniqueProducts = dto.products.uniqueProducts,
            rows = dto.products.rows.map { row ->
                ProductSales(
                    key = row.key,
                    name = row.name,
                    badgeLabel = row.badgeLabel,
                    qty = row.qty,
                    revenue = row.revenue,
                )
            },
            productsTruncated = dto.products.productsTruncated,
        ),
        scannedOrders = dto.scannedOrders,
    )
}

/** Decodes the purchase summary JSON. */
internal fun parsePurchaseReport(text: String): PurchaseReport {
    val dto = iosReportJson.decodeFromString<PurchaseReportDto>(text)
    return PurchaseReport(
        purchaseCount = dto.purchaseCount,
        totalSpend = dto.totalSpend,
        totalPaid = dto.totalPaid,
        outstanding = dto.outstanding,
        daily = dto.daily.map { day ->
            PurchaseDailyTotal(
                date = day.date,
                purchaseCount = day.purchaseCount,
                spend = day.spend,
            )
        },
    )
}

/** Decodes the aligned price suggestion array; `null` means no history. */
internal fun parsePriceSuggestions(text: String): List<PriceSuggestion?> {
    val rows = iosReportJson.decodeFromString<List<PriceSuggestionDto?>>(text)
    return rows.map { row ->
        row?.let {
            PriceSuggestion(
                priceIdr = it.priceIdr,
                supplierName = it.supplierName,
                purchasedAt = it.purchasedAt,
                matchKind = when (it.matchKind) {
                    "sameSupplier" -> PriceSuggestionMatch.SameSupplier
                    else -> PriceSuggestionMatch.OtherSupplier
                },
            )
        }
    }
}
