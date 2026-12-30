package id.warung.monitor.data

import id.warung.monitor.core.DailyTotal as FfiDailyTotal
import id.warung.monitor.core.ProductReport as FfiProductReport
import id.warung.monitor.core.ProductSales as FfiProductSales
import id.warung.monitor.core.ReportCancelToken as FfiReportCancelToken
import id.warung.monitor.core.ReportException as FfiReportError
import id.warung.monitor.core.ReportPeriod as FfiPeriod
import id.warung.monitor.core.PeriodBounds as FfiPeriodBounds
import id.warung.monitor.core.ReportPreset as FfiPreset
import id.warung.monitor.core.ReportResult as FfiReportResult
import id.warung.monitor.core.TransactionReport as FfiTransactionReport
import id.warung.monitor.core.reportPeriodBounds
import id.warung.monitor.core.summarizeFromDbBounds
import id.warung.monitor.core.summarizeFromDbBoundsCancellable
import id.warung.monitor.feature.order.domain.DailyTotal
import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.ProductSales
import id.warung.monitor.feature.order.domain.ReportCancelHandle
import id.warung.monitor.feature.order.domain.ReportCancelled
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.ReportFailure
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.TransactionReport
import id.warung.monitor.feature.order.domain.TransactionRow

/**
 * [ReportEngine] backed by the Rust `report-engine` through UniFFI.
 *
 * Only this class knows the generated `id.warung.monitor.core` types; the rest
 * of the order feature sees the small domain records in `Report.kt`.
 */
class RustReportEngine : ReportEngine {

    override fun periodBounds(period: ReportPeriod): PeriodBounds {
        val bounds = reportCall { reportPeriodBounds(period.toFfi()) }
        return PeriodBounds(
            startMillis = bounds.startMillis,
            endMillis = bounds.endMillis,
            zoneId = bounds.zoneId,
        )
    }

    override fun summarizeFromDbBounds(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
    ): ReportResult = reportCall {
        summarizeFromDbBounds(
            dbPath = dbPath,
            bounds = bounds.toFfi(),
            hiddenProductIds = hiddenProductIds.toList(),
        ).toDomain()
    }

    override fun newCancelHandle(): ReportCancelHandle =
        RustCancelHandle(FfiReportCancelToken())

    override fun summarizeFromDbBoundsCancellable(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
        cancel: ReportCancelHandle,
    ): ReportResult = reportCall {
        summarizeFromDbBoundsCancellable(
            dbPath = dbPath,
            bounds = bounds.toFfi(),
            hiddenProductIds = hiddenProductIds.toList(),
            cancel = (cancel as RustCancelHandle).token,
        ).toDomain()
    }
}

/** [ReportCancelHandle] over the generated token object. */
private class RustCancelHandle(val token: FfiReportCancelToken) : ReportCancelHandle {
    override fun cancel() {
        token.cancel()
    }
}

/**
 * Runs one FFI call: the binding's own error is translated first, every
 * other failure goes through the shared [reportGuard].
 */
internal inline fun <T> reportCall(block: () -> T): T = try {
    block()
} catch (error: FfiReportError.Cancelled) {
    throw ReportCancelled()
} catch (error: FfiReportError) {
    throw ReportFailure(error.userMessage(), error)
} catch (error: Throwable) {
    reportGuard { throw error }
}

/** Message of a report failure that is safe to show in the UI. */
fun FfiReportError.userMessage(): String = when (this) {
    is FfiReportError.InvalidZone -> "Zona waktu tidak dikenal"
    is FfiReportError.InvalidRange -> "Rentang tanggal tidak valid"
    is FfiReportError.RangeTooLong -> "Rentang terlalu panjang, perkecil rentangnya"
    is FfiReportError.Cancelled -> "Perhitungan dibatalkan"
    is FfiReportError.Overflow -> "Angka terlalu besar"
    is FfiReportError.Internal -> "Terjadi kesalahan internal"
    is FfiReportError.DatabaseUnavailable -> "Data tidak bisa dibaca"
    is FfiReportError.UnsupportedSchema -> "Perbarui aplikasi"
    is FfiReportError.DatabaseBusy -> "Data sedang dipakai, coba lagi"
    is FfiReportError.MalformedRow -> "Data rusak"
    is FfiReportError.PageLimitReached -> "Terlalu banyak data, perkecil rentangnya"
}

internal fun ReportPeriod.toFfi(): FfiPeriod = FfiPeriod(
    preset = when (preset) {
        ReportPreset.Today -> FfiPreset.TODAY
        ReportPreset.Week -> FfiPreset.WEEK
        ReportPreset.Month -> FfiPreset.MONTH
        ReportPreset.Range -> FfiPreset.RANGE
        ReportPreset.All -> FfiPreset.ALL
    },
    startEpochDay = startEpochDay,
    endEpochDay = endEpochDay,
    zoneId = zoneId,
    nowMillis = nowMillis,
)

internal fun PeriodBounds.toFfi(): FfiPeriodBounds = FfiPeriodBounds(
    startMillis = startMillis,
    endMillis = endMillis,
    zoneId = zoneId,
)

private fun FfiTransactionReport.toDomain(): TransactionReport = TransactionReport(
    orderCount = orderCount.toInt(),
    revenue = revenue,
    average = average,
    daily = daily.map { day ->
        DailyTotal(
            date = day.date,
            orderCount = day.orderCount.toInt(),
            revenue = day.revenue,
        )
    },
    rows = rows.map { row ->
        TransactionRow(
            id = row.id,
            createdAt = row.createdAt,
            date = row.date,
            customerName = row.customerName,
            paymentMethod = row.paymentMethod,
            grandTotal = row.grandTotal,
            itemCount = row.itemCount.toInt(),
        )
    },
    rowsTruncated = rowsTruncated,
)

private fun FfiProductReport.toDomain(): ProductReport = ProductReport(
    totalQty = totalQty.toLong(),
    revenue = revenue,
    uniqueProducts = uniqueProducts.toInt(),
    rows = rows.map { row ->
        ProductSales(
            key = row.key,
            name = row.name,
            badgeLabel = row.badgeLabel,
            qty = row.qty.toLong(),
            revenue = row.revenue,
        )
    },
    productsTruncated = productsTruncated,
)

private fun FfiReportResult.toDomain(): ReportResult = ReportResult(
    transactions = transactions.toDomain(),
    products = products.toDomain(),
    scannedOrders = scannedOrders.toLong(),
)
