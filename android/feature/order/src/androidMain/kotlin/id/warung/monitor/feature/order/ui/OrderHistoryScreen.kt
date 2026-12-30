package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.core.database.OrderRevision
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.OrderPageState
import id.warung.monitor.feature.order.data.OrderPager
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.domain.HistoryFilter
import id.warung.monitor.feature.order.domain.formatIdr
import id.warung.monitor.feature.order.domain.TimeZoneSetting
import id.warung.monitor.feature.order.data.OrderShareHelper
import id.warung.monitor.feature.order.domain.StoreSettings
import kotlinx.coroutines.flow.flowOf
import kotlin.time.Instant
import kotlinx.datetime.LocalDate
import kotlinx.datetime.toLocalDateTime

/**
 * Saved orders, newest first. Tapping a row reopens it for editing; the trash
 * icon asks for confirmation before deleting.
 *
 * The chips narrow the list to today, the current week or month (or one day
 * picked from the date picker), judged in [timeZone] so an order near
 * midnight lands on the right day.
 */
@Composable
fun OrderHistoryScreen(
    repository: OrderRepository? = null,
    revision: OrderRevision = OrderRevision(0, 0),
    darkTheme: Boolean = true,
    timeZone: TimeZoneSetting = TimeZoneSetting.DEFAULT,
    store: StoreSettings = StoreSettings(),
    now: () -> Long = { System.currentTimeMillis() },
    onBack: () -> Unit,
    onOpen: (Long) -> Unit,
    onDelete: (Long) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = remember(repository) { repository?.let { OrderPager(it, scope) } }
    val pageFlow = remember(pager) { pager?.state ?: flowOf(OrderPageState()) }
    val page by pageFlow.collectAsStateWithLifecycle(initialValue = OrderPageState())
    var pendingDelete by remember { mutableStateOf<OrderWithItems?>(null) }
    var filter by rememberSaveable { mutableStateOf(HistoryFilter.Today) }
    var pickedDate by rememberSaveable { mutableStateOf<Long?>(null) }
    val date = pickedDate?.let { LocalDate.fromEpochDays(it) }
    val nowMillis = now()
    val today = Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(timeZone.zone).date
    LaunchedEffect(pager, filter, date, timeZone, revision, today) {
        pager?.refresh(filter.window(timeZone.zone, nowMillis, date))
    }
    val listState = rememberLazyListState()
    val shouldLoadMore by remember {
        derivedStateOf {
            val info = listState.layoutInfo
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            info.totalItemsCount > 0 && lastVisible >= info.totalItemsCount - 3
        }
    }
    LaunchedEffect(shouldLoadMore, page.hasMore, page.loading, page.loadingMore) {
        if (shouldLoadMore && page.hasMore && !page.loading && !page.loadingMore) {
            pager?.loadMore()
        }
    }

    Column(modifier = modifier.fillMaxSize().background(colors.background)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("history-back")) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Kembali",
                    tint = colors.textPrimary,
                )
            }
            Text(
                text = "Riwayat pesanan",
                color = colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = "${page.totalCount} pesanan",
                color = colors.textSecondary,
                fontSize = 13.sp,
                modifier = Modifier.padding(end = 12.dp),
            )
        }
        HistoryFilterRow(
            selected = filter,
            onSelect = { filter = it },
            date = date,
            onDateChange = { pickedDate = it.toEpochDays() },
        )
        if (page.orders.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = when {
                            page.error != null -> page.error.orEmpty()
                            page.loading -> "Memuat pesanan..."
                            revision.count == 0L -> "Belum ada pesanan tersimpan"
                            else -> "Tidak ada pesanan ${filter.emptySuffix}"
                        },
                        color = colors.textSecondary,
                        fontSize = 15.sp,
                    )
                    if (page.error != null) {
                        TextButton(
                            onClick = {
                                pager?.refresh(filter.window(timeZone.zone, nowMillis, date))
                            },
                        ) {
                            Text("Coba lagi", color = colors.accent)
                        }
                    }
                }
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().navigationBarsPadding(),
            ) {
                items(page.orders, key = { it.order.id }) { saved ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onOpen(saved.order.id) }
                            .padding(horizontal = 16.dp, vertical = 12.dp)
                            .testTag("history-row-${saved.order.id}"),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = saved.order.customerName.ifBlank { "Tanpa nama" },
                                color = colors.textPrimary,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Medium,
                            )
                            Text(
                                text = listOfNotNull(
                    timeZone.format(saved.order.createdAt),
                                    saved.order.paymentMethod.takeIf { it.isNotBlank() },
                                    "${saved.items.sumOf { it.qty }} item",
                                ).joinToString(" - "),
                                color = colors.textSecondary,
                                fontSize = 13.sp,
                            )
                        }
                        Text(
                            text = formatIdr(saved.order.grandTotal),
                            color = colors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        IconButton(
                            onClick = {
                                OrderShareHelper.shareSavedOrder(context, saved, store)
                            },
                            modifier = Modifier.testTag("history-share-${saved.order.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Share,
                                contentDescription = "Bagikan struk",
                                tint = colors.textSecondary,
                            )
                        }
                        IconButton(
                            onClick = { pendingDelete = saved },
                            modifier = Modifier.testTag("history-delete-${saved.order.id}"),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.DeleteOutline,
                                contentDescription = "Hapus pesanan",
                                tint = colors.textSecondary,
                            )
                        }
                    }
                    HorizontalDivider(color = colors.divider, thickness = 1.dp)
                }
                if (page.loadingMore) {
                    item {
                        Box(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "Memuat lebih banyak...",
                                color = colors.textSecondary,
                                fontSize = 13.sp,
                            )
                        }
                    }
                }
                page.error?.let { error ->
                    item {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text(text = error, color = colors.textSecondary, fontSize = 13.sp)
                            TextButton(onClick = { pager?.loadMore() }) {
                                Text("Coba lagi", color = colors.accent)
                            }
                        }
                    }
                }
            }
        }
    }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            containerColor = colors.card,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Hapus pesanan?") },
            text = {
                Text(
                    "Pesanan ${target.order.customerName.ifBlank { "tanpa nama" }} " +
                        "(${formatIdr(target.order.grandTotal)}) dihapus dari perangkat.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onDelete(target.order.id)
                        pendingDelete = null
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                ) {
                    Text("Hapus", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) {
                    Text("Batal", color = colors.textPrimary)
                }
            },
        )
    }
}
