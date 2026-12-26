package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.ProductReport
import id.warung.monitor.feature.order.domain.REPORT_MAX_RANGE_DAYS
import id.warung.monitor.feature.order.domain.ReportPeriod
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferFormat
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
    catalog: List<CatalogProduct> = emptyList(),
    zoneId: String = "Asia/Makassar",
    hasAnyOrders: Boolean = false,
    darkTheme: Boolean = true,
    loadState: ReportLoadState? = null,
    onRetry: () -> Unit = {},
    onBack: () -> Unit,
    onTransactionsPeriodChange: (ReportPeriodState) -> Unit = {},
    onProductsPeriodChange: (ReportPeriodState) -> Unit = {},
    onCatalogVisibilityChange: (String, Boolean) -> Unit = { _, _ -> },
    transfer: ReportTransferHost? = null,
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    var tab by rememberSaveable { mutableStateOf(ReportTab.Transactions) }
    var managingProducts by rememberSaveable { mutableStateOf(false) }
    var transferMenuOpen by remember { mutableStateOf(false) }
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
            if (transfer != null) {
                Box {
                    IconButton(
                        onClick = { transferMenuOpen = true },
                        modifier = Modifier.testTag("report-more"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.MoreVert,
                            contentDescription = "Menu lainnya",
                            tint = colors.textPrimary,
                        )
                    }
                    DropdownMenu(
                        expanded = transferMenuOpen,
                        onDismissRequest = { transferMenuOpen = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Ekspor data...") },
                            onClick = {
                                transferMenuOpen = false
                                transfer.onOpenExport()
                            },
                            modifier = Modifier.testTag("report-menu-export"),
                        )
                        DropdownMenuItem(
                            text = { Text("Impor data...") },
                            onClick = {
                                transferMenuOpen = false
                                transfer.onOpenImport()
                            },
                            modifier = Modifier.testTag("report-menu-import"),
                        )
                    }
                }
            }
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
        if (loadState != null) {
            ReportLoadBanner(state = loadState, colors = colors, onRetry = onRetry)
        }
        when (tab) {
            ReportTab.Transactions -> TransactionReportContent(
                report = transactions,
                period = period,
                zoneId = zoneId,
                hasAnyOrders = hasAnyOrders,
                colors = colors,
                onSwitchPeriod = { onPeriodChange(ReportPeriodState(preset = ReportPreset.Month)) },
            )
            ReportTab.Products -> ProductReportContent(
                report = products,
                period = period,
                colors = colors,
                hiddenCount = catalog.count { !it.showInReport },
                onManage = { managingProducts = true },
                onSwitchPeriod = { onPeriodChange(ReportPeriodState(preset = ReportPreset.Month)) },
            )
        }
    }
    if (managingProducts) {
        CatalogReportVisibilitySheet(
            catalog = catalog,
            colors = colors,
            onToggle = onCatalogVisibilityChange,
            onDismiss = { managingProducts = false },
        )
    }
    if (transfer != null) {
        if (transfer.exportOpen) {
            ModalBottomSheet(
                onDismissRequest = transfer.onDismissExport,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                ExportDataSheet(
                    state = transfer.exportState,
                    format = transfer.exportFormat,
                    scope = transfer.exportScope,
                    onFormatChange = transfer.onExportFormatChange,
                    onScopeChange = transfer.onExportScopeChange,
                    onPickLocation = transfer.onPickExportLocation,
                    onCancel = transfer.onCancelExport,
                    onDismiss = transfer.onDismissExport,
                    colors = colors,
                )
            }
        }
        if (transfer.importOpen) {
            ModalBottomSheet(
                onDismissRequest = transfer.onDismissImport,
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
            ) {
                ImportDataSheet(
                    state = transfer.importState,
                    onPickFile = transfer.onPickImportFile,
                    onPolicyChange = transfer.onImportPolicyChange,
                    onConfirmTextChange = transfer.onImportConfirmTextChange,
                    onStart = transfer.onStartImport,
                    onCancel = transfer.onCancelImport,
                    onDismiss = transfer.onDismissImport,
                    colors = colors,
                )
            }
        }
    }
}

/**
 * Banner above the tabs for a report that is still loading or could not run.
 *
 * A failure gets its message and a "Coba lagi" button here, not a small gray
 * line that can be mistaken for an empty report.
 */
@Composable
private fun ReportLoadBanner(
    state: ReportLoadState,
    colors: OrderColors,
    onRetry: () -> Unit,
) {
    // A refresh keeps the last report visible; a thin line marks the work
    // instead of a text banner that flashes for a few frames.
    if (state is ReportLoadState.Refreshing) {
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .testTag("report-refreshing"),
            color = colors.accent,
            trackColor = colors.divider,
        )
        return
    }
    val (title, detail, canRetry) = when (state) {
        ReportLoadState.Loading -> Triple("Menghitung laporan...", null, false)
        is ReportLoadState.Refreshing -> return
        is ReportLoadState.Failed -> Triple(state.message, null, true)
        is ReportLoadState.Unavailable ->
            Triple(REPORT_UNAVAILABLE_TITLE, state.reason, false)
        is ReportLoadState.Ready -> return
        // A cancelled read never reaches the screen: the route keeps the last
        // answer while the newer period is computed.
        ReportLoadState.Cancelled -> return
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.card)
            .padding(12.dp)
            .testTag("report-load-banner"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = title,
            color = colors.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (detail != null) {
            Text(text = detail, color = colors.textSecondary, fontSize = 12.sp)
        }
        if (canRetry) {
            TextButton(
                onClick = onRetry,
                modifier = Modifier.testTag("report-retry"),
            ) {
                Text("Coba lagi", color = colors.accent, fontSize = 13.sp)
            }
        }
    }
}

/**
 * Import/export controls handed to [ReportScreen].
 *
 * The route owns the state (and the SAF launchers); the screen only renders
 * the sheets and forwards taps, so it stays previewable without a device.
 */
data class ReportTransferHost(
    val exportOpen: Boolean,
    val exportState: ExportSheetState,
    val exportFormat: TransferFormat,
    val exportScope: TransferExportScope,
    val importOpen: Boolean,
    val importState: ImportUiState,
    val onOpenExport: () -> Unit,
    val onOpenImport: () -> Unit,
    val onDismissExport: () -> Unit,
    val onDismissImport: () -> Unit,
    val onExportFormatChange: (TransferFormat) -> Unit,
    val onExportScopeChange: (TransferExportScope) -> Unit,
    val onPickExportLocation: () -> Unit,
    val onCancelExport: () -> Unit,
    val onPickImportFile: () -> Unit,
    val onImportPolicyChange: (TransferConflictPolicy) -> Unit,
    val onImportConfirmTextChange: (String) -> Unit,
    val onStartImport: () -> Unit,
    val onCancelImport: () -> Unit,
)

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
    // A rejected range keeps the dialog open and says why; silently dropping
    // the tap looked like the picker was broken.
    var rangeError by rememberSaveable { mutableStateOf<String?>(null) }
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
            val selected = state.preset == preset
            val rangeChosen =
                preset == ReportPreset.Range && state.start != null && state.end != null
            FilterChip(
                selected = selected,
                onClick = {
                    when {
                        preset == ReportPreset.Range -> picking = true
                        // Re-tapping the active preset changes nothing; skip the
                        // reload so the report does not recompute for nothing.
                        selected -> Unit
                        else -> onChange(state.copy(preset = preset))
                    }
                },
                label = {
                    Text(
                        if (rangeChosen) {
                            "${state.start.format(DAY)}-${state.end.format(DAY)}"
                        } else {
                            label
                        },
                    )
                },
                colors = FilterChipDefaults.filterChipColors(
                    containerColor = colors.card,
                    labelColor = colors.textSecondary,
                    selectedContainerColor = colors.accent,
                    selectedLabelColor = colors.onAccent,
                ),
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
            onDismissRequest = {
                picking = false
                rangeError = null
            },
            confirmButton = {
                TextButton(
                    enabled = picker.selectedStartDateMillis != null &&
                        picker.selectedEndDateMillis != null,
                    modifier = Modifier.testTag("report-range-confirm"),
                    onClick = {
                        val start = picker.selectedStartDateMillis
                        val end = picker.selectedEndDateMillis
                        if (start != null && end != null) {
                            val startDay = epochDay(start)
                            val endDay = epochDay(end)
                            if (rangeTooLong(startDay, endDay)) {
                                rangeError = "Rentang maksimal 1 tahun"
                            } else {
                                onChange(
                                    state.copy(
                                        preset = ReportPreset.Range,
                                        start = startDay,
                                        end = endDay,
                                    ),
                                )
                                rangeError = null
                                picking = false
                            }
                        }
                    },
                ) {
                    // Name the exact days in the button: the chip label is
                    // far away and abbreviates the month.
                    val start = picker.selectedStartDateMillis
                    val end = picker.selectedEndDateMillis
                    Text(
                        if (start != null && end != null) {
                            "Pilih ${epochDay(start).format(DAY)}-${epochDay(end).format(DAY)}"
                        } else {
                            "Pilih rentang"
                        },
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        picking = false
                        rangeError = null
                    },
                    modifier = Modifier.testTag("report-range-cancel"),
                ) { Text("Batal") }
            },
        ) {
            Column {
                DateRangePicker(
                    state = picker,
                    modifier = Modifier.testTag("report-range-picker"),
                    showModeToggle = false,
                )
                rangeError?.let { message ->
                    Text(
                        text = message,
                        color = colors.accent,
                        fontSize = 13.sp,
                        modifier = Modifier
                            .padding(horizontal = 24.dp, vertical = 4.dp)
                            .testTag("report-range-error"),
                    )
                }
            }
        }
    }
}

/**
 * Whether an inclusive day range is longer than the report cap.
 *
 * The count is inclusive (`1 Jan`..`1 Jan` is one day), so a leap year of
 * 366 days is allowed and 367 is refused, matching the Rust backstop.
 */
internal fun rangeTooLong(start: LocalDate, end: LocalDate): Boolean =
    if (end.isBefore(start)) false else start.datesUntil(end).count() + 1 > REPORT_MAX_RANGE_DAYS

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
    onSwitchPeriod: () -> Unit,
) {
    if (report == null) {
        EmptyReport(text = "Laporan transaksi belum dihitung", colors = colors)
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
                if (hasAnyOrders && period.preset != ReportPreset.Month) {
                    TextButton(
                        onClick = onSwitchPeriod,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("report-empty-switch-period"),
                    ) {
                        Text("Lihat bulan ini", color = colors.accent, fontSize = 13.sp)
                    }
                }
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
    hiddenCount: Int = 0,
    onManage: () -> Unit = {},
    onSwitchPeriod: () -> Unit = {},
) {
    if (report == null) {
        EmptyReport(text = "Laporan produk belum dihitung", colors = colors)
        return
    }
    val topRevenue = report.rows.maxOfOrNull { it.revenue } ?: 0L
    LazyColumn(modifier = Modifier.fillMaxSize().navigationBarsPadding()) {
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 2.dp)
                    .testTag("report-products-visibility-row"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (hiddenCount > 0) {
                        "$hiddenCount produk disembunyikan"
                    } else {
                        "Semua produk ditampilkan"
                    },
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onManage,
                    modifier = Modifier.testTag("report-products-manage"),
                ) {
                    Text("Atur", color = colors.accent, fontSize = 13.sp)
                }
            }
        }
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReportStatCard(
                        colors = colors,
                        label = "Item terjual",
                        value = formatAmount(report.totalQty),
                        tag = "report-products-qty",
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
                ReportStatCard(
                    colors = colors,
                    label = "Omzet",
                    value = formatIdr(report.revenue),
                    tag = "report-products-revenue",
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
        if (report.rows.isEmpty()) {
            item {
                EmptyReport(
                    text = if (hiddenCount > 0) {
                        "Daftar produk kosong: $hiddenCount produk disembunyikan. " +
                            "Omset di atas tetap dihitung dari semua transaksi."
                    } else {
                        "Belum ada produk terjual ${period.emptySuffix()}"
                    },
                    colors = colors,
                )
                if (period.preset != ReportPreset.Month) {
                    TextButton(
                        onClick = onSwitchPeriod,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("report-products-empty-switch-period"),
                    ) {
                        Text("Lihat bulan ini", color = colors.accent, fontSize = 13.sp)
                    }
                }
            }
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

/**
 * Bottom sheet that checks which catalog products appear in the Products tab.
 *
 * Every tap is saved immediately through [onToggle]; the sheet only closes
 * with "Selesai", so the report behind it refreshes as the cashier changes it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CatalogReportVisibilitySheet(
    catalog: List<CatalogProduct>,
    colors: OrderColors,
    onToggle: (String, Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var query by rememberSaveable { mutableStateOf("") }
    val visible = if (query.isBlank()) {
        catalog
    } else {
        catalog.filter { it.name.contains(query, ignoreCase = true) }
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = colors.background,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp),
        ) {
            Text(
                text = "Produk di laporan",
                color = colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = "Yang tidak dicentang disembunyikan dan tidak dihitung di tab " +
                    "Per Produk. Total di tab Transaksi tetap utuh.",
                color = colors.textSecondary,
                fontSize = 12.sp,
                modifier = Modifier.padding(top = 4.dp, bottom = 8.dp),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(
                    onClick = { catalog.forEach { onToggle(it.id, true) } },
                    modifier = Modifier.testTag("report-products-check-all"),
                ) { Text("Centang semua") }
                TextButton(
                    onClick = { catalog.forEach { onToggle(it.id, false) } },
                    modifier = Modifier.testTag("report-products-uncheck-all"),
                ) { Text("Kosongkan") }
            }
            if (catalog.size > 10) {
                TextField(
                    value = query,
                    onValueChange = { query = it },
                    placeholder = { Text("Cari produk", color = colors.textSecondary) },
                    singleLine = true,
                    colors = TextFieldDefaults.colors(
                        focusedContainerColor = colors.inputBox,
                        unfocusedContainerColor = colors.inputBox,
                        focusedTextColor = colors.textPrimary,
                        unfocusedTextColor = colors.textPrimary,
                        cursorColor = colors.accent,
                        focusedIndicatorColor = colors.accent,
                        unfocusedIndicatorColor = colors.divider,
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("report-products-search"),
                )
            }
            LazyColumn(modifier = Modifier.weight(1f, fill = false)) {
                items(visible, key = { it.id }) { product ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onToggle(product.id, !product.showInReport) }
                            .padding(vertical = 4.dp)
                            .testTag("report-products-row-${product.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(
                            checked = product.showInReport,
                            onCheckedChange = { onToggle(product.id, it) },
                            colors = CheckboxDefaults.colors(
                                checkedColor = colors.accent,
                                uncheckedColor = colors.textSecondary,
                                checkmarkColor = colors.onAccent,
                            ),
                            modifier = Modifier.testTag("report-products-check-${product.id}"),
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = product.name,
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = formatIdr(product.price),
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                            )
                        }
                    }
                }
            }
            Button(
                onClick = onDismiss,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 12.dp)
                    .height(48.dp)
                    .testTag("report-products-done"),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                ),
            ) {
                Text("Selesai", fontWeight = FontWeight.SemiBold)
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
