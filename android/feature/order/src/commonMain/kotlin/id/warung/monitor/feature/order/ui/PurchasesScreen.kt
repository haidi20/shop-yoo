package id.warung.monitor.feature.order.ui

import kotlin.time.Clock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ShoppingCart
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.domain.HistoryFilter
import id.warung.monitor.feature.order.domain.Purchase
import id.warung.monitor.feature.order.domain.PurchasePaymentStatus
import id.warung.monitor.feature.order.domain.PurchaseReport
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.formatIdr
import id.warung.monitor.feature.order.domain.formatQtyMilli
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.atStartOfDayIn
import kotlinx.datetime.minus
import kotlinx.datetime.number
import kotlinx.datetime.plus
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

private data class PurchaseListWindow(
    val start: Long,
    val end: Long,
)

/** Supplier purchases list with its own period filter and all-time debt card. */
@Composable
fun PurchasesScreen(
    purchases: List<Purchase>? = null,
    report: PurchaseReport? = null,
    period: ReportPeriodState = ReportPeriodState(preset = ReportPreset.Month),
    onPeriodChange: (ReportPeriodState) -> Unit = {},
    reportError: String? = null,
    loadError: String? = null,
    timeZone: TimeZone = TimeZone.of("Asia/Makassar"),
    nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
    savedTick: Int = 0,
    darkTheme: Boolean = true,
    onBack: () -> Unit = {},
    onRetry: () -> Unit = {},
    onAddPurchase: () -> Unit = {},
    onOpenPurchase: (Long) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    val window = remember(period, timeZone, nowMillis) {
        purchaseWindow(period, timeZone, nowMillis)
    }
    val filtered = remember(purchases, window) {
        purchases.orEmpty()
            .filter { window == null || it.purchasedAt in window.start until window.end }
            .sortedWith(
                compareByDescending<Purchase> { it.purchasedAt }.thenByDescending { it.id },
            )
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(savedTick) {
        if (savedTick > 0) snackbar.showSnackbar("Pembelian disimpan")
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .testTag("purchases-screen"),
    ) {
        LazyColumn(
            modifier = Modifier.fillMaxSize().statusBarsPadding(),
            contentPadding = PaddingValues(bottom = 96.dp),
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("purchases-back"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Kembali",
                            tint = colors.textPrimary,
                        )
                    }
                    Text(
                        text = "Pembelian",
                        color = colors.textPrimary,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
            item {
                PeriodFilterRow(
                    state = period,
                    colors = colors,
                    options = PURCHASE_PERIOD_OPTIONS,
                    onChange = onPeriodChange,
                    tagPrefix = "purchases",
                )
            }
            item {
                PurchaseSummaryCards(
                    report = report,
                    colors = colors,
                    loading = report == null && reportError == null,
                )
            }
            if (reportError != null || loadError != null) {
                item {
                    PurchaseErrorBanner(
                        message = reportError ?: loadError ?: "Pembelian gagal dimuat",
                        colors = colors,
                        onRetry = onRetry,
                    )
                }
            }
            when {
                purchases == null && loadError == null -> {
                    items(3) { index ->
                        PurchaseSkeletonRow(colors = colors, tag = "purchases-skeleton-$index")
                    }
                }
                purchases != null && purchases.isEmpty() -> {
                    item {
                        PurchaseEmptyState(
                            colors = colors,
                            title = "Belum ada pembelian",
                            subtitle = "Catat belanja pertama",
                            tag = "purchases-empty",
                        )
                    }
                }
                purchases != null && filtered.isEmpty() -> {
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 32.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            PurchaseEmptyState(
                                colors = colors,
                                title = "Tidak ada pembelian pada periode ini",
                                subtitle = "Pilih periode lain atau kembali ke bulan ini.",
                                tag = "purchases-period-empty",
                            )
                            TextButton(
                                onClick = {
                                    onPeriodChange(ReportPeriodState(preset = ReportPreset.Month))
                                },
                                modifier = Modifier.testTag("purchases-switch-month"),
                            ) {
                                Text("Pindah ke bulan ini", color = colors.accent)
                            }
                        }
                    }
                }
                else -> {
                    items(filtered, key = { it.id }) { purchase ->
                        PurchaseListRow(
                            purchase = purchase,
                            colors = colors,
                            timeZone = timeZone,
                            darkTheme = darkTheme,
                            onClick = { onOpenPurchase(purchase.id) },
                        )
                        HorizontalDivider(
                            color = colors.divider,
                            modifier = Modifier.padding(horizontal = 16.dp),
                        )
                    }
                }
            }
        }

        Button(
            onClick = onAddPurchase,
            modifier = Modifier
                .align(Alignment.BottomEnd)
                .navigationBarsPadding()
                .padding(20.dp)
                .height(48.dp)
                .testTag("purchases-add"),
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accent,
                contentColor = colors.onAccent,
            ),
        ) {
            Text("+ Pembelian", fontWeight = FontWeight.SemiBold)
        }
        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 68.dp),
        )
    }
}

@Composable
private fun PurchaseSummaryCards(
    report: PurchaseReport?,
    colors: OrderColors,
    loading: Boolean,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        ReportStatCard(
            colors = colors,
            label = "Total belanja",
            value = when {
                loading -> "..."
                report == null -> "-"
                else -> formatIdr(report.totalSpend)
            },
            tag = "purchases-summary-total",
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            text = when {
                loading -> "Menghitung pembelian..."
                report == null -> "Ringkasan belum tersedia"
                else -> "${report.purchaseCount} pembelian"
            },
            color = colors.textSecondary,
            fontSize = 13.sp,
            modifier = Modifier.padding(start = 2.dp).testTag("purchases-summary-count"),
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ReportStatCard(
                colors = colors,
                label = "Sudah dibayar",
                value = if (report == null) "-" else formatIdr(report.totalPaid),
                tag = "purchases-summary-paid",
                modifier = Modifier.weight(1f),
            )
            ReportStatCard(
                colors = colors,
                label = "Sisa bayar (semua)",
                value = if (report == null) "-" else formatIdr(report.outstanding),
                tag = "purchases-summary-outstanding",
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun PurchaseErrorBanner(
    message: String,
    colors: OrderColors,
    onRetry: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(colors.surfaceElevated)
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("purchases-error"),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(message, color = colors.textPrimary, fontSize = 14.sp)
        TextButton(
            onClick = onRetry,
            modifier = Modifier.testTag("purchases-retry"),
            contentPadding = PaddingValues(0.dp),
        ) {
            Text("Coba lagi", color = colors.accent)
        }
    }
}

@Composable
private fun PurchaseEmptyState(
    colors: OrderColors,
    title: String,
    subtitle: String,
    tag: String,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 32.dp, vertical = 36.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.ShoppingCart,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(42.dp),
        )
        Text(
            text = title,
            color = colors.textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
        Text(text = subtitle, color = colors.textSecondary, fontSize = 13.sp)
    }
}

@Composable
private fun PurchaseSkeletonRow(colors: OrderColors, tag: String) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp)
            .testTag(tag),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.fillMaxWidth(0.46f).height(14.dp).clip(RoundedCornerShape(7.dp))
                .background(colors.surfaceElevated),
        )
        Box(
            Modifier.fillMaxWidth(0.78f).height(12.dp).clip(RoundedCornerShape(6.dp))
                .background(colors.surfaceElevated),
        )
    }
}

@Composable
private fun PurchaseListRow(
    purchase: Purchase,
    colors: OrderColors,
    timeZone: TimeZone,
    darkTheme: Boolean,
    onClick: () -> Unit,
) {
    val date = Instant.fromEpochMilliseconds(purchase.purchasedAt)
        .toLocalDateTime(timeZone)
        .date
    val dayMonth = "${date.day.toString().padStart(2, '0')}/" +
        date.month.number.toString().padStart(2, '0')
    val supplier = purchase.supplierName.trim().ifBlank { "Tanpa pemasok" }
    val summary = purchaseItemSummary(purchase)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("purchase-row-${purchase.id}"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(text = dayMonth, color = colors.textSecondary, fontSize = 12.sp)
                Text(
                    text = supplier,
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Text(
                text = summary,
                color = colors.textSecondary,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                PurchaseStatusBadge(purchase.status, colors, darkTheme)
                if (purchase.status != PurchasePaymentStatus.Paid) {
                    Text(
                        text = "sisa ${formatIdr(purchase.outstanding)}",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                }
            }
        }
        Text(
            text = formatIdr(purchase.totalIdr),
            color = colors.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun PurchaseStatusBadge(
    status: PurchasePaymentStatus,
    colors: OrderColors,
    darkTheme: Boolean,
) {
    val (label, color) = when (status) {
        PurchasePaymentStatus.Paid -> "Lunas" to colors.accent
        PurchasePaymentStatus.Partial -> "Sebagian" to if (darkTheme) {
            androidx.compose.ui.graphics.Color(0xFFFFB74D)
        } else {
            androidx.compose.ui.graphics.Color(0xFF9A5B00)
        }
        PurchasePaymentStatus.Unpaid -> "Belum bayar" to if (darkTheme) {
            androidx.compose.ui.graphics.Color(0xFFFF8A80)
        } else {
            androidx.compose.ui.graphics.Color(0xFFB3261E)
        }
    }
    Text(
        text = label,
        color = color,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .background(color.copy(alpha = 0.14f))
            .padding(horizontal = 7.dp, vertical = 3.dp),
    )
}

private fun purchaseItemSummary(purchase: Purchase): String {
    if (purchase.items.isEmpty()) return "Tanpa item"
    val shown = purchase.items.take(2).joinToString(" + ") { item ->
        "${item.name} ${formatQtyMilli(item.qtyMilli)} ${item.unit}"
    }
    val remaining = purchase.items.size - 2
    return if (remaining > 0) "$shown +$remaining item" else shown
}

/** Half-open millisecond window matching the Rust purchase period presets. */
private fun purchaseWindow(
    state: ReportPeriodState,
    zone: TimeZone,
    now: Long,
): PurchaseListWindow? {
    return when (state.preset) {
        ReportPreset.Today -> HistoryFilter.Today.window(zone, now)?.toListWindow()
        ReportPreset.Week -> HistoryFilter.Week.window(zone, now)?.toListWindow()
        ReportPreset.Month -> HistoryFilter.Month.window(zone, now)?.toListWindow()
        ReportPreset.All -> {
            val today = Instant.fromEpochMilliseconds(now).toLocalDateTime(zone).date
            PurchaseListWindow(
                start = 0L,
                end = today.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds(),
            )
        }
        ReportPreset.Range -> {
            val start = state.start ?: return null
            val end = state.end ?: return null
            PurchaseListWindow(
                start = start.atStartOfDayIn(zone).toEpochMilliseconds(),
                end = end.plus(1, DateTimeUnit.DAY).atStartOfDayIn(zone).toEpochMilliseconds(),
            )
        }
    }
}

private fun id.warung.monitor.feature.order.domain.HistoryWindow.toListWindow(): PurchaseListWindow =
    PurchaseListWindow(start = start, end = end)
