package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Assessment
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.LogoImage
import id.warung.monitor.feature.order.data.OrderShareHelper
import id.warung.monitor.feature.order.domain.DailySales
import id.warung.monitor.feature.order.domain.HomeStats
import id.warung.monitor.feature.order.domain.HistoryFilter
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.formatIdr
import java.time.LocalDate

/**
 * Home tab: totals, the daily order chart, and the saved-order list below it.
 *
 * Tapping a row reopens the order form with that saved order; the share icon
 * sends the receipt again without leaving Home. The round store logo sits
 * centered above the store name; tapping it opens the logo CRUD page.
 */
@Composable
fun HomeOrdersScreen(
    orders: List<OrderWithItems>,
    store: StoreSettings = StoreSettings(),
    darkTheme: Boolean = true,
    onOpenOrder: (Long) -> Unit,
    onOpenLogo: () -> Unit = {},
    onOpenReport: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    val stats = HomeStats.from(orders, zone = store.timeZone.zone)
    val context = LocalContext.current
    // "Hari ini" is the default because it is what a cashier checks most.
    var filter by rememberSaveable { mutableStateOf(HistoryFilter.Today) }
    var pickedDate by rememberSaveable { mutableStateOf<Long?>(null) }
    val date = pickedDate?.let { LocalDate.ofEpochDay(it) }
    val visibleOrders = remember(orders, filter, store.timeZone, date) {
        filter.apply(orders, store.timeZone.zone, date = date)
    }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .testTag("home-screen"),
    ) {
        item {
            Box(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 18.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    StoreLogoAvatar(
                        colors = colors,
                        store = store,
                        onClick = onOpenLogo,
                    )
                    Text(
                        text = "Halo, ${store.name.trim().ifBlank { "Warung" }}",
                        color = colors.textPrimary,
                        fontSize = 22.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 10.dp),
                    )
                    Text(
                        text = "Ringkasan warung hari ini",
                        color = colors.textSecondary,
                        fontSize = 14.sp,
                    )
                }
                IconButton(
                    onClick = onOpenReport,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(end = 8.dp)
                        .testTag("home-report"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Assessment,
                        contentDescription = "Laporan",
                        tint = colors.textPrimary,
                    )
                }
            }
        }
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                StatCard(
                    colors = colors,
                    label = "Total transaksi",
                    value = stats.orderCount.toString(),
                    tag = "home-total-transaksi",
                    modifier = Modifier.weight(1f),
                )
                StatCard(
                    colors = colors,
                    label = "Total customer",
                    value = stats.customerCount.toString(),
                    tag = "home-total-customer",
                    modifier = Modifier.weight(1f),
                )
            }
        }
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 14.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.card)
                    .padding(14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Transaksi per hari",
                        color = colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = formatIdr(stats.revenue),
                        color = colors.textSecondary,
                        fontSize = 13.sp,
                    )
                }
                DailyBarChart(colors = colors, daily = stats.daily)
            }
        }
        item {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Riwayat transaksi",
                    color = colors.textPrimary,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(horizontal = 16.dp),
                )
                HistoryFilterRow(
                    selected = filter,
                    onSelect = { filter = it },
                    date = date,
                    onDateChange = { pickedDate = it.toEpochDay() },
                )
            }
        }
        if (visibleOrders.isEmpty()) {
            item {
                Box(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = if (orders.isEmpty()) {
                            "Belum ada transaksi. Tekan tombol + untuk membuat pesanan."
                        } else {
                            "Tidak ada transaksi ${filter.emptySuffix}."
                        },
                        color = colors.textSecondary,
                        fontSize = 14.sp,
                    )
                }
            }
        } else {
            items(visibleOrders, key = { it.order.id }) { saved ->
                HistoryRow(
                    colors = colors,
                    saved = saved,
                    onClick = { onOpenOrder(saved.order.id) },
                    onShare = { OrderShareHelper.shareSavedOrder(context, saved, store) },
                )
                HorizontalDivider(color = colors.divider, thickness = 1.dp)
            }
        }
        item { Spacer(modifier = Modifier.height(24.dp)) }
    }
}

/**
 * Round logo above the greeting.
 *
 * Falls back to the first letter of the store name when no logo is stored,
 * so the tap target exists from the first launch.
 */
@Composable
private fun StoreLogoAvatar(
    colors: OrderColors,
    store: StoreSettings,
    onClick: () -> Unit,
) {
    val logo = remember(store.logo) { LogoImage.decode(store.logo) }
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(colors.surfaceElevated)
            .clickable(onClick = onClick)
            .testTag("home-logo-avatar"),
        contentAlignment = Alignment.Center,
    ) {
        if (logo != null) {
            Image(
                bitmap = logo.asImageBitmap(),
                contentDescription = "Logo toko",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = store.name.trim().firstOrNull()?.uppercase() ?: "?",
                color = colors.textSecondary,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun StatCard(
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
            fontSize = 26.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/**
 * Seven vertical bars scaled to the busiest day.
 *
 * Drawn with plain layout boxes, so no chart dependency is added.
 * The bar grows inside the remaining column height, so the count above and
 * the day label below always keep their space.
 */
@Composable
private fun DailyBarChart(colors: OrderColors, daily: List<DailySales>) {
    val max = daily.maxOfOrNull { it.orderCount }?.coerceAtLeast(1) ?: 1
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(96.dp)
            .testTag("home-chart"),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        daily.forEach { day ->
            Column(
                modifier = Modifier.weight(1f).fillMaxHeight(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = day.orderCount.toString(),
                    color = colors.textSecondary,
                    fontSize = 11.sp,
                )
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .fillMaxHeight(barFraction(day.orderCount, max))
                            .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                            .background(
                                if (day.orderCount > 0) colors.accent else colors.surfaceElevated,
                            )
                            .semantics {
                                contentDescription =
                                    "${day.day}: ${day.orderCount} transaksi"
                            },
                    )
                }
                Text(text = day.day, color = colors.textSecondary, fontSize = 10.sp)
            }
        }
    }
}

/** Share of the bar area used by [count]; empty days keep a small stub. */
private fun barFraction(count: Int, max: Int): Float =
    if (count <= 0) 0.08f else (count.toFloat() / max).coerceIn(0.15f, 1f)

@Composable
private fun HistoryRow(
    colors: OrderColors,
    saved: OrderWithItems,
    onClick: () -> Unit,
    onShare: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("home-order-${saved.order.id}"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = saved.order.customerName.ifBlank { "Tanpa nama" },
                color = colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = listOfNotNull(
                    saved.order.dateText,
                    saved.order.paymentMethod.takeIf { it.isNotBlank() },
                    "${saved.items.sumOf { it.qty }} item",
                ).joinToString(" - "),
                color = colors.textSecondary,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = formatIdr(saved.order.grandTotal),
            color = colors.textPrimary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        IconButton(
            onClick = onShare,
            modifier = Modifier.testTag("home-share-${saved.order.id}"),
        ) {
            Icon(
                imageVector = Icons.Filled.Share,
                contentDescription = "Bagikan struk",
                tint = colors.textSecondary,
            )
        }
    }
}
