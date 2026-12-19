package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransactionReport
import id.warung.monitor.feature.order.domain.TransactionRow
import id.warung.monitor.feature.order.domain.formatAmount
import id.warung.monitor.feature.order.domain.formatIdr
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Tabs of the Report screen. */
enum class ReportTab { Transactions, Products }

/**
 * Filter state of one tab.
 *
 * Each tab keeps its own instance, so changing the period on Transactions
 * never changes Products (see `docs/laporan-ux.md` section 7).
 */
data class ReportPeriodState(
    val preset: ReportPreset = ReportPreset.Today,
    val start: LocalDate? = null,
    val end: LocalDate? = null,
)

/**
 * Report screen: two tabs over one list, each with its own period filter.
 *
 * The engine already filtered and aggregated the data; this composable only
 * formats numbers, dates and empty states.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReportScreen(
    transactions: TransactionReport?,
    products: ProductReport?,
    transactionsPeriod: ReportPeriodState,
    productsPeriod: ReportPeriodState,
    zoneId: String = "Asia/Makassar",
    hasAnyOrders: Boolean = false,
    darkTheme: Boolean = true,
    errorMessage: String? = null,
    onBack: () -> Unit,
    onTransactionsPeriodChange: (ReportPeriodState) -> Unit = {},
    onProductsPeriodChange: (ReportPeriodState) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    var tab by rememberSaveable { mutableStateOf(ReportTab.Transactions) }
    val period = if (tab == ReportTab.Transactions) transactionsPeriod else productsPeriod
    val onPeriodChange =
        if (tab == ReportTab.Transactions) onTransactionsPeriodChange else onProductsPeriodChange

    Column(modifier = modifier.fillMaxSize().background(colors.background)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("report-back")) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Kembali",
                    tint = colors.textPrimary,
                )
            }
            Text(
                text = "Laporan",
                color = colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
        }
        PrimaryTabRow(selectedTabIndex = tab.ordinal) {
            Tab(
                selected = tab == ReportTab.Transactions,
                onClick = { tab = ReportTab.Transactions },
                text = { Text("Transaksi") },
                modifier = Modifier.testTag("report-tab-transactions"),
            )
            Tab(
                selected = tab == ReportTab.Products,
                onClick = { tab = ReportTab.Products },
                text = { Text("Per Produk") },
                modifier = Modifier.testTag("report-tab-products"),
            )
        }
        ReportFilterRow(
            state = period,
            colors = colors,
            onChange = onPeriodChange,
            tagPrefix = if (tab == ReportTab.Transactions) "transactions" else "products",
        )
        if (errorMessage != null) {
            Text(
                text = errorMessage,
                color = colors.textSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        when (tab) {
            ReportTab.Transactions -> TransactionReportContent(
                report = transactions,
                period = period,
                zoneId = zoneId,
                hasAnyOrders = hasAnyOrders,
                colors = colors,
            )
            ReportTab.Products -> ProductReportContent(
                report = products,
                period = period,
                colors = colors,
            )
        }
    }
}

/** Chips shared by both tabs: three presets plus the inclusive range picker. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ReportFilterRow(
    state: ReportPeriodState,
    colors: OrderColors,
    onChange: (ReportPeriodState) -> Unit,
    tagPrefix: String,
) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val options = listOf(
        ReportPreset.Today to "Hari ini",
        ReportPreset.Week to "Minggu ini",
        ReportPreset.Month to "Bulan ini",
        ReportPreset.Range to "Rentang",
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("report-filter-row-$tagPrefix"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        options.forEach { (preset, label) ->
            FilterChip(
                selected = state.preset == preset,
                onClick = {
                    if (preset == ReportPreset.Range) {
                        picking = true
                    } else {
                        onChange(state.copy(preset = preset))
                    }
                },
                label = {
                    Text(
                        if (preset == ReportPreset.Range && state.start != null && state.end != null) {
                            "${state.start.format(DAY)}-${state.end.format(DAY)}"
                        } else {
                            label
                        },
                    )
                },
                modifier = Modifier.testTag("report-$tagPrefix-filter-$preset"),
            )
        }
    }
    if (picking) {
        val initialStart = state.start?.atStartOfDay(ZoneId.of("UTC"))?.toInstant()?.toEpochMilli()
        val initialEnd = state.end?.atStartOfDay(ZoneId.of("UTC"))?.toInstant()?.toEpochMilli()
        val picker = rememberDateRangePickerState(
            initialSelectedStartDateMillis = initialStart,
            initialSelectedEndDateMillis = initialEnd,
        )
        DatePickerDialog(
            onDismissRequest = { picking = false },
            confirmButton = {
                TextButton(
                    enabled = picker.selectedStartDateMillis != null &&
                        picker.selectedEndDateMillis != null,
                    onClick = {
                        val start = picker.selectedStartDateMillis
                        val end = picker.selectedEndDateMillis
                        if (start != null && end != null) {
                            onChange(
                                state.copy(
                                    preset = ReportPreset.Range,
                                    start = epochDay(start),
                                    end = epochDay(end),
                                ),
                            )
                        }
                        picking = false
                    },
                    modifier = Modifier.testTag("report-range-confirm"),
                ) { Text("Pilih") }
            },
            dismissButton = {
                TextButton(
                    onClick = { picking = false },
                    modifier = Modifier.testTag("report-range-cancel"),
                ) { Text("Batal") }
            },
        ) {
            DateRangePicker(
                state = picker,
                modifier = Modifier.testTag("report-range-picker"),
                showModeToggle = false,
            )
        }
    }
}

/** Local day of a UTC-midnight millis value, as the Material picker returns it. */
private fun epochDay(utcMidnightMillis: Long): LocalDate =
    Instant.ofEpochMilli(utcMidnightMillis).atZone(ZoneId.of("UTC")).toLocalDate()

/** One period request, judged in the store zone by the Rust engine. */
fun ReportPeriodState.toPeriod(zoneId: String, nowMillis: Long = System.currentTimeMillis()): ReportPeriod =
    ReportPeriod(
        preset = preset,
        startEpochDay = start?.toEpochDay(),
        endEpochDay = end?.toEpochDay(),
        zoneId = zoneId,
        nowMillis = nowMillis,
    )

@Composable
private fun TransactionReportContent(
    report: TransactionReport?,
    period: ReportPeriodState,
    zoneId: String,
    hasAnyOrders: Boolean,
    colors: OrderColors,
) {
    if (report == null) {
        EmptyReport(text = "Laporan transaksi tidak tersedia", colors = colors)
        return
    }
    LazyColumn(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ReportStatCard(
                    colors = colors,
                    label = "Total transaksi",
                    value = report.orderCount.toString(),
                    tag = "report-summary-count",
                    modifier = Modifier.weight(1f),
                )
                ReportStatCard(
                    colors = colors,
                    label = "Total omzet",
                    value = formatIdr(report.revenue),
                    tag = "report-summary-revenue",
                    modifier = Modifier.weight(1f),
                )
            }
        }
        item {
            Text(
                text = "Rata-rata ${formatIdr(report.average)} per transaksi",
                color = colors.textSecondary,
                fontSize = 13.sp,
                modifier = Modifier
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag("report-summary-average"),
            )
        }
        if (report.orderCount == 0) {
            item {
                EmptyReport(
                    text = if (hasAnyOrders) {
                        "Tidak ada transaksi ${period.emptySuffix()}"
                    } else {
                        "Belum ada pesanan tersimpan"
                    },
                    colors = colors,
                )
            }
        } else {
            val grouped = report.rows.groupBy { it.date }
            val showHeaders = grouped.size > 1
            val dayRevenue = report.daily.associate { it.date to it.revenue }
            grouped.forEach { (date, rows) ->
                if (showHeaders) {
                    item(key = "day-$date") {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = formatDay(date),
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            Text(
                                text = formatIdr(dayRevenue[date] ?: rows.sumOf { it.grandTotal }),
                                color = colors.textSecondary,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
                rows.forEach { row ->
                    item(key = "row-${row.id}") {
                        TransactionRowItem(row = row, zoneId = zoneId, colors = colors)
                    }
                }
            }
        }
    }
}

/** `HH:mm`, customer, item count and total of one saved order. */
@Composable
private fun TransactionRowItem(
    row: TransactionRow,
    zoneId: String,
    colors: OrderColors,
) {
    val time = runCatching {
        Instant.ofEpochMilli(row.createdAt).atZone(ZoneId.of(zoneId)).format(TIME)
    }.getOrElse { "--:--" }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .testTag("report-row-${row.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = time,
            color = colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(end = 12.dp),
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = row.customerName.ifBlank { "Tanpa nama" },
                color = colors.textPrimary,
                fontSize = 15.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = if (row.itemCount > 0) "${row.itemCount} item" else row.paymentMethod.ifBlank { "Tanpa item" },
                color = colors.textSecondary,
                fontSize = 12.sp,
            )
        }
        Text(
            text = formatIdr(row.grandTotal),
            color = colors.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun ProductReportContent(
    report: ProductReport?,
    period: ReportPeriodState,
    colors: OrderColors,
) {
    if (report == null) {
        EmptyReport(text = "Laporan produk tidak tersedia", colors = colors)
        return
    }
    val topRevenue = report.rows.maxOfOrNull { it.revenue } ?: 0L
    LazyColumn(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ReportStatCard(
                    colors = colors,
                    label = "Item terjual",
                    value = formatAmount(report.totalQty),
                    tag = "report-products-qty",
                    modifier = Modifier.weight(1f),
                )
                ReportStatCard(
                    colors = colors,
                    label = "Omzet produk",
                    value = formatIdr(report.revenue),
                    tag = "report-products-revenue",
                    modifier = Modifier.weight(1f),
                )
                ReportStatCard(
                    colors = colors,
                    label = "Produk unik",
                    value = report.uniqueProducts.toString(),
                    tag = "report-products-unique",
                    modifier = Modifier.weight(1f),
                )
            }
        }
        if (report.rows.isEmpty()) {
            item { EmptyReport(text = "Belum ada produk terjual ${period.emptySuffix()}", colors = colors) }
        } else {
            report.rows.forEach { row ->
                item(key = row.key) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .testTag("report-product-${row.key}"),
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Box(
                                modifier = Modifier
                                    .height(32.dp)
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(colors.surfaceElevated)
                                    .padding(horizontal = 8.dp),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = row.badgeLabel,
                                    color = colors.textSecondary,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                            }
                            Text(
                                text = row.name,
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(horizontal = 10.dp),
                            )
                            Text(
                                text = "${row.qty}x",
                                color = colors.textSecondary,
                                fontSize = 13.sp,
                            )
                            Text(
                                text = formatIdr(row.revenue),
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.padding(start = 12.dp),
                            )
                        }
                        if (topRevenue > 0) {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(top = 6.dp)
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(colors.divider),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth(
                                            (row.revenue.toFloat() / topRevenue.toFloat())
                                                .coerceIn(0f, 1f),
                                        )
                                        .height(3.dp)
                                        .background(colors.accent),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ReportStatCard(
    colors: OrderColors,
    label: String,
    value: String,
    tag: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(colors.card)
            .padding(14.dp)
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(text = label, color = colors.textSecondary, fontSize = 13.sp)
        Text(
            text = value,
            color = colors.textPrimary,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun EmptyReport(text: String, colors: OrderColors) {
    Box(
        modifier = Modifier.fillMaxWidth().padding(vertical = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = text, color = colors.textSecondary, fontSize = 15.sp)
    }
}

/** Suffix for the empty state, e.g. `hari ini` or `pada rentang itu`. */
private fun ReportPeriodState.emptySuffix(): String = when (preset) {
    ReportPreset.Today -> "hari ini"
    ReportPreset.Week -> "minggu ini"
    ReportPreset.Month -> "bulan ini"
    ReportPreset.Range ->
        if (start != null && end != null && start == end) "pada tanggal itu" else "pada rentang itu"
}

/** `yyyy-MM-dd` from the engine rendered as `19 Des 2026`. */
private fun formatDay(isoDate: String): String = runCatching {
    LocalDate.parse(isoDate).format(DAY_FULL)
}.getOrElse { isoDate }

private val DAY: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd MMM", Locale.forLanguageTag("id-ID"))

private val DAY_FULL: DateTimeFormatter =
    DateTimeFormatter.ofPattern("dd MMM yyyy", Locale.forLanguageTag("id-ID"))

private val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
