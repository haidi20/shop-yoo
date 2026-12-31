package id.warung.monitor.feature.order.data

import id.warung.monitor.feature.order.domain.PeriodBounds
import id.warung.monitor.feature.order.domain.PriceLookup
import id.warung.monitor.feature.order.domain.PriceSuggestion
import id.warung.monitor.feature.order.domain.PurchaseEngine
import id.warung.monitor.feature.order.domain.PurchaseReport
import id.warung.monitor.feature.order.domain.ReportCancelHandle
import id.warung.monitor.feature.order.domain.ReportEngine
import id.warung.monitor.feature.order.domain.ReportFailure
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.ReportResult
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.alloc
import kotlinx.cinterop.cstr
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.value
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import shopyooreport.SHOPYOO_PRESET_ALL
import shopyooreport.SHOPYOO_PRESET_MONTH
import shopyooreport.SHOPYOO_PRESET_RANGE
import shopyooreport.SHOPYOO_PRESET_TODAY
import shopyooreport.SHOPYOO_PRESET_WEEK
import shopyooreport.ShopYooReportBounds
import shopyooreport.ShopYooReportPeriod
import shopyooreport.shop_yoo_purchase_suggest
import shopyooreport.shop_yoo_purchase_summary
import shopyooreport.shop_yoo_report_bounds
import shopyooreport.shop_yoo_report_cancel_fire
import shopyooreport.shop_yoo_report_cancel_free
import shopyooreport.shop_yoo_report_cancel_new
import shopyooreport.shop_yoo_report_free
import shopyooreport.shop_yoo_report_summarize

/**
 * iOS [ReportEngine] and [PurchaseEngine] over the `report-ffi` C ABI.
 *
 * Android reaches the same `report-engine` through UniFFI records;
 * Kotlin/Native can only read the fixed-layout structs and JSON of the C
 * header, so this adapter decodes the JSON DTOs and translates the numeric
 * status into the same Indonesian sentences the Android wrapper shows. Rust
 * still resolves the window, enforces the 366-day cap, groups per day and
 * product, and reads the file read-only.
 */
@OptIn(ExperimentalForeignApi::class)
class IosReportEngine : ReportEngine, PurchaseEngine {

    override fun periodBounds(period: ReportPeriod): PeriodBounds = memScoped {
        val zone = period.zoneId.cstr
        val request = alloc<ShopYooReportPeriod>()
        fill(request, period, zone.ptr)
        val out = alloc<ShopYooReportBounds>()
        check(shop_yoo_report_bounds(request.ptr, out.ptr))
        PeriodBounds(
            startMillis = out.start_millis,
            endMillis = out.end_millis,
            zoneId = period.zoneId,
        )
    }

    override fun summarizeFromDbBounds(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
    ): ReportResult = summarize(dbPath, bounds, hiddenProductIds, cancelHandle = 0)

    override fun newCancelHandle(): ReportCancelHandle =
        IosReportCancelHandle(shop_yoo_report_cancel_new())

    override fun summarizeFromDbBoundsCancellable(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
        cancel: ReportCancelHandle,
    ): ReportResult {
        val handle = cancel as? IosReportCancelHandle
            ?: throw ReportFailure("Handle pembatalan tidak dikenal")
        // The handle lives only for this read: Rust drops it from its registry
        // afterwards, and a later cancel on the same token is a no-op.
        return try {
            summarize(dbPath, bounds, hiddenProductIds, handle.handle)
        } finally {
            handle.free()
        }
    }

    override fun summarizeFromDb(dbPath: String, period: ReportPeriod): PurchaseReport = memScoped {
        val zone = period.zoneId.cstr
        val request = alloc<ShopYooReportPeriod>()
        fill(request, period, zone.ptr)
        val out = alloc<CPointerVar<ByteVar>>()
        val json = readJson(
            { pointer -> shop_yoo_purchase_summary(dbPath, request.ptr, pointer) },
            out,
        )
        parsePurchaseReport(json)
    }

    override fun suggestPriceFromDb(
        dbPath: String,
        productId: String,
        unit: String,
        supplierKey: String,
    ): PriceSuggestion? =
        suggestPricesFromDb(dbPath, listOf(PriceLookup(productId, unit)), supplierKey).firstOrNull()

    override fun suggestPricesFromDb(
        dbPath: String,
        lookups: List<PriceLookup>,
        supplierKey: String,
    ): List<PriceSuggestion?> {
        if (lookups.isEmpty()) return emptyList()
        val payload = Json.encodeToString(
            ListSerializer(PriceLookupDto.serializer()),
            lookups.map { PriceLookupDto(productId = it.productId, unit = it.unit) },
        )
        return memScoped {
            val out = alloc<CPointerVar<ByteVar>>()
            val json = readJson(
                { pointer ->
                    shop_yoo_purchase_suggest(dbPath, payload, supplierKey, pointer)
                },
                out,
            )
            parsePriceSuggestions(json)
        }
    }

    private fun summarize(
        dbPath: String,
        bounds: PeriodBounds,
        hiddenProductIds: Set<String>,
        cancelHandle: Long,
    ): ReportResult = memScoped {
        val hidden = Json.encodeToString(ListSerializer(String.serializer()), hiddenProductIds.toList())
        val out = alloc<CPointerVar<ByteVar>>()
        val json = readJson(
            { pointer ->
                shop_yoo_report_summarize(
                    dbPath,
                    bounds.startMillis,
                    bounds.endMillis,
                    bounds.zoneId,
                    hidden,
                    cancelHandle,
                    pointer,
                )
            },
            out,
        )
        parseReportResult(json)
    }

    private fun fill(
        request: ShopYooReportPeriod,
        period: ReportPeriod,
        zone: CPointer<ByteVar>?,
    ) {
        request.preset = period.preset.wireCode()
        request.has_start = if (period.startEpochDay != null) 1 else 0
        request.has_end = if (period.endEpochDay != null) 1 else 0
        request.start_epoch_day = period.startEpochDay ?: 0
        request.end_epoch_day = period.endEpochDay ?: 0
        request.now_millis = period.nowMillis
        request.zone_id = zone
    }

    /**
     * Runs one call, takes ownership of the returned JSON, frees it, and maps
     * a non-zero status to the shared failure types.
     */
    private fun readJson(
        call: (out: CPointer<CPointerVar<ByteVar>>) -> Int,
        out: CPointerVar<ByteVar>,
    ): String {
        val code = call(out.ptr)
        if (code != 0) check(code)
        val pointer = out.value ?: throw ReportFailure("Mesin laporan tidak mengembalikan data")
        return try {
            pointer.toKString()
        } finally {
            shop_yoo_report_free(pointer)
        }
    }

    /** Maps a `SHOPYOO_*` status onto the same failure types Android uses. */
    private fun check(code: Int) {
        when (code) {
            0 -> Unit
            6 -> throw ReportFailure("Rentang terlalu panjang, perkecil rentangnya")
            7, 20 -> throw ReportFailure("Terlalu banyak pesanan, perkecil rentangnya")
            17 -> throw ReportFailure("Zona waktu tidak dikenal")
            18 -> throw id.warung.monitor.feature.order.domain.ReportCancelled()
            19 -> throw ReportFailure("Angka laporan terlalu besar")
            1 -> throw ReportFailure("Data pesanan tidak bisa dibaca")
            2 -> throw ReportFailure("Data sedang dipakai, coba lagi")
            3 -> throw ReportFailure("Perbarui aplikasi")
            4 -> throw ReportFailure("Data pesanan rusak")
            else -> throw ReportFailure("Terjadi kesalahan internal")
        }
    }
}

/** One lookup sent to Rust; field names match `PriceLookupJson`. */
@kotlinx.serialization.Serializable
private data class PriceLookupDto(
    val productId: String,
    val unit: String,
)

/** [ReportCancelHandle] over a handle in Rust's cancel registry. */
@OptIn(ExperimentalForeignApi::class)
internal class IosReportCancelHandle(val handle: Long) : ReportCancelHandle {

    private var released = false

    override fun cancel() {
        // Cancelling after the read finished is expected: the screen replaces
        // the handle and cancels the previous one. A freed handle reports a
        // status the adapter ignores.
        if (released) return
        shop_yoo_report_cancel_fire(handle)
    }

    /** Drops the registry entry; safe to call twice. */
    fun free() {
        if (released) return
        released = true
        shop_yoo_report_cancel_free(handle)
    }
}

/** Preset code matching `SHOPYOO_PRESET_*`. */
@OptIn(ExperimentalForeignApi::class)
internal fun ReportPreset.wireCode(): Int = when (this) {
    ReportPreset.Today -> SHOPYOO_PRESET_TODAY
    ReportPreset.Week -> SHOPYOO_PRESET_WEEK
    ReportPreset.Month -> SHOPYOO_PRESET_MONTH
    ReportPreset.Range -> SHOPYOO_PRESET_RANGE
    ReportPreset.All -> SHOPYOO_PRESET_ALL
}
