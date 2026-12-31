package id.warung.monitor.feature.order.ui

import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.TimeSource
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.outlined.Inventory2
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.PriceLookup
import id.warung.monitor.feature.order.domain.PriceSuggestion
import id.warung.monitor.feature.order.domain.formatIdr
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.datetime.TimeZone
import kotlin.coroutines.cancellation.CancellationException

/** Rows laid out within this window share one price query. */
private const val PRICE_BATCH_WINDOW_MS = 120L
/** A window closes early once this many rows are queued. */
private const val PRICE_BATCH_MIN_ROWS = 8

/**
 * Multi-select catalog picker for a supplier purchase.
 *
 * Search only matches name/subtitle and keeps catalog order. Selected ids are
 * saved across search edits and rotation; products already present in the
 * purchase remain disabled with an explicit label.
 */
@Composable
internal fun PurchaseItemPickerSheet(
    catalog: List<CatalogProduct>,
    existingProductIds: Set<String>,
    supplierKey: String,
    colors: OrderColors,
    timeZone: TimeZone,
    onDismiss: () -> Unit,
    onOpenCatalog: () -> Unit,
    onSuggestPrice: suspend (productId: String, unit: String, supplierKey: String) -> PriceSuggestion?,
    onSuggestPrices: (suspend (lookups: List<PriceLookup>, supplierKey: String) -> List<PriceSuggestion?>)? = null,
    onConfirm: (List<CatalogProduct>) -> Unit,
) {
    val latestOnSuggestPrice by rememberUpdatedState(onSuggestPrice)
    val latestOnSuggestPrices by rememberUpdatedState(onSuggestPrices)
    var query by rememberSaveable { mutableStateOf("") }
    var selectedIds by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var showEmptySelection by rememberSaveable { mutableStateOf(false) }
    val suggestions = remember(catalog, supplierKey) {
        mutableStateMapOf<String, PriceSuggestion?>()
    }
    val requestedKeys = remember(catalog, supplierKey) { mutableSetOf<String>() }
    val priceRequests = remember(catalog, supplierKey) { Channel<PriceLookup>(Channel.UNLIMITED) }
    val listState = rememberLazyListState()
    val productsById = remember(catalog) { catalog.associateBy { it.id } }
    val latestProductsById by rememberUpdatedState(productsById)

    // One effect decides which rows need a lookup, driven by the laid-out window.
    // Per-row effects in LazyColumn would allocate a node and coroutine for every
    // precomposed item, which is the jank source this replaced.
    LaunchedEffect(listState, priceRequests, requestedKeys) {
        snapshotFlow {
            listState.layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }
        }
            .distinctUntilChanged()
            .collect { laidOutIds ->
                laidOutIds.forEach { productId ->
                    val product = latestProductsById[productId] ?: return@forEach
                    val key = pickerPriceKey(product.id, product.purchaseUnit)
                    if (requestedKeys.add(key)) {
                        priceRequests.trySend(PriceLookup(product.id, product.purchaseUnit))
                    }
                }
            }
    }

    LaunchedEffect(priceRequests, supplierKey) {
        for (first in priceRequests) {
            val batch = mutableListOf(first)
            val window = (PRICE_BATCH_WINDOW_MS * 1_000_000L).nanoseconds
            val deadline = TimeSource.Monotonic.markNow() + window
            while (batch.size < PRICE_BATCH_MIN_ROWS && deadline.hasNotPassedNow()) {
                delay(16L)
                while (true) {
                    val next = priceRequests.tryReceive().getOrNull() ?: break
                    batch += next
                }
            }
            val distinct = batch.distinctBy { it.productId to it.unit }
            val keys = distinct.map { pickerPriceKey(it.productId, it.unit) }
            val results = try {
                latestOnSuggestPrices?.invoke(distinct, supplierKey)
                    ?: distinct.map { lookup ->
                        latestOnSuggestPrice(lookup.productId, lookup.unit, supplierKey)
                    }
            } catch (cancel: CancellationException) {
                requestedKeys.removeAll(keys.toSet())
                throw cancel
            } catch (_: Exception) {
                keys.forEach { key -> suggestions[key] = null }
                continue
            }
            keys.forEachIndexed { index, key ->
                suggestions[key] = results.getOrNull(index)
            }
        }
    }

    val selected = selectedIds.toSet()
    val allAlreadyAdded = catalog.isNotEmpty() && catalog.all { it.id in existingProductIds }
    val needle = query.trim().lowercase()
    val visible = remember(catalog, needle) {
        if (needle.isEmpty()) {
            catalog
        } else {
            catalog.filter { product ->
                product.name.lowercase().contains(needle) ||
                    product.subtitle?.lowercase()?.contains(needle) == true
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.92f)
            .background(colors.background)
            .imePadding()
            .testTag("purchase-picker-sheet"),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(56.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.weight(1f).testTag("purchase-picker-cancel"),
            ) {
                Text("Batal", color = colors.textPrimary)
            }
            Text(
                text = "Pilih dari katalog",
                color = colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(2f),
            )
            Spacer(Modifier.weight(1f))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
                .clip(RoundedCornerShape(12.dp))
                .background(colors.inputBox)
                .padding(horizontal = 12.dp, vertical = 10.dp)
                .testTag("purchase-picker-search"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Search,
                contentDescription = null,
                tint = colors.textSecondary,
                modifier = Modifier.size(20.dp),
            )
            Box(modifier = Modifier.weight(1f)) {
                if (query.isEmpty()) {
                    Text(
                        text = "Cari barang...",
                        color = colors.textSecondary,
                        fontSize = 15.sp,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = {
                        query = it
                        showEmptySelection = false
                    },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Text,
                        imeAction = ImeAction.Search,
                    ),
                    keyboardActions = KeyboardActions(onSearch = {}),
                    cursorBrush = SolidColor(colors.accent),
                    textStyle = TextStyle(color = colors.textPrimary, fontSize = 15.sp),
                    modifier = Modifier.fillMaxWidth().testTag("purchase-picker-search-input"),
                )
            }
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { query = "" },
                    modifier = Modifier.size(32.dp).testTag("purchase-picker-clear-search"),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = "Hapus pencarian",
                        tint = colors.textSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
        if (catalog.isNotEmpty()) {
            Text(
                text = "KATALOG",
                color = colors.textSecondary,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 6.dp),
            )
        }

        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
            when {
                catalog.isEmpty() -> PickerEmptyState(
                    colors = colors,
                    title = "Katalog masih kosong",
                    subtitle = "Tambahkan bahan atau produk dulu di layar Katalog, lalu kembali ke sini.",
                    tag = "purchase-picker-empty-catalog",
                    actionLabel = "Buka Katalog",
                    actionTag = "purchase-picker-open-catalog",
                    onAction = onOpenCatalog,
                )
                allAlreadyAdded -> PickerEmptyState(
                    colors = colors,
                    title = "Semua barang sudah masuk daftar",
                    subtitle = "Semua barang katalog sudah masuk daftar pembelian ini.",
                    tag = "purchase-picker-all-added",
                    actionLabel = "Tutup",
                    actionTag = "purchase-picker-close",
                    onAction = onDismiss,
                )
                visible.isEmpty() -> PickerEmptyState(
                    colors = colors,
                    title = "Tidak ada barang cocok",
                    subtitle = "Tidak ada barang cocok dengan \"${query.trim()}\".",
                    tag = "purchase-picker-no-results",
                    actionLabel = "Hapus pencarian",
                    actionTag = "purchase-picker-clear-search-button",
                    onAction = { query = "" },
                )
                else -> LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .testTag("purchase-picker-list"),
                ) {
                    items(visible, key = { it.id }) { product ->
                        val priceKey = pickerPriceKey(product.id, product.purchaseUnit)
                        val alreadyAdded = product.id in existingProductIds
                        val checked = product.id in selected
                        val suggestion = suggestions[priceKey]
                        val description = buildString {
                            append(product.name)
                            append(", ${product.purchaseUnit}")
                            if (suggestion != null) {
                                append(", ${formatIdr(suggestion.priceIdr)}")
                                val supplier = suggestion.supplierName.trim()
                                if (supplier.isNotEmpty()) append(", $supplier")
                            } else {
                                append(", belum ada harga")
                            }
                            if (alreadyAdded) append(", sudah di daftar")
                        }
                        PurchasePickerRow(
                            product = product,
                            checked = checked,
                            enabled = !alreadyAdded,
                            suggestion = suggestion,
                            timeZone = timeZone,
                            colors = colors,
                            description = description,
                            onToggle = {
                                if (!alreadyAdded) {
                                    selectedIds = if (checked) {
                                        selectedIds - product.id
                                    } else {
                                        selectedIds + product.id
                                    }
                                    showEmptySelection = false
                                }
                            },
                        )
                        HorizontalDivider(
                            color = colors.divider,
                            modifier = Modifier.padding(start = 56.dp),
                        )
                    }
                }
            }
        }

        HorizontalDivider(color = colors.divider)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (showEmptySelection) {
                Text(
                    text = "Pilih minimal satu barang",
                    color = purchaseErrorColor(colors),
                    fontSize = 13.sp,
                    modifier = Modifier.testTag("purchase-picker-selection-error"),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val count = selectedIds.size
                Text(
                    text = "$count dipilih",
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .weight(1f)
                        .semantics {
                            liveRegion = LiveRegionMode.Polite
                            contentDescription = "$count barang dipilih"
                        }
                        .testTag("purchase-picker-count"),
                )
                val closeInstead = catalog.isEmpty() || allAlreadyAdded
                Button(
                    onClick = {
                        if (closeInstead) {
                            onDismiss()
                        } else if (selectedIds.isEmpty()) {
                            showEmptySelection = true
                        } else {
                            val chosen = catalog.filter { it.id in selected }
                            onConfirm(chosen)
                        }
                    },
                    modifier = Modifier.testTag("purchase-picker-confirm"),
                    shape = RoundedCornerShape(22.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                    ),
                ) {
                    Text(
                        text = when {
                            closeInstead -> "Tutup"
                            selectedIds.isEmpty() -> "Tambahkan barang"
                            else -> "Tambahkan ${selectedIds.size} barang"
                        },
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun PurchasePickerRow(
    product: CatalogProduct,
    checked: Boolean,
    enabled: Boolean,
    suggestion: PriceSuggestion?,
    timeZone: TimeZone,
    colors: OrderColors,
    description: String,
    onToggle: () -> Unit,
) {
    val rowModifier = Modifier
        .fillMaxWidth()
        .toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Checkbox,
            onValueChange = { onToggle() },
        )
        .alpha(if (enabled) 1f else 0.5f)
        .padding(horizontal = 12.dp, vertical = 8.dp)
        .testTag("purchase-picker-row-${product.id}")
        .semantics {
            contentDescription = description
            if (!enabled) stateDescription = "sudah di daftar"
        }
    Row(
        modifier = rowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = CheckboxDefaults.colors(
                checkedColor = colors.accent,
                uncheckedColor = colors.textSecondary,
                disabledCheckedColor = colors.disabledContent,
                disabledUncheckedColor = colors.disabledContent,
            ),
            modifier = Modifier.size(48.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = product.name,
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                if (!product.visibleInOrder) {
                    Text(
                        text = "bahan",
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                    )
                }
                suggestion?.let {
                    Text(
                        text = purchaseDayMonth(it.purchasedAt, timeZone),
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = product.purchaseUnit,
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
                if (suggestion != null) {
                    Text(
                        text = formatIdr(suggestion.priceIdr),
                        color = colors.textPrimary,
                        fontSize = 12.sp,
                    )
                    val supplier = suggestion.supplierName.trim()
                    if (supplier.isNotEmpty()) {
                        Text(
                            text = supplier,
                            color = colors.textSecondary,
                            fontSize = 12.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    Text(
                        text = "belum ada harga",
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                    )
                }
                if (!enabled) {
                    Text(
                        text = "sudah di daftar",
                        color = colors.textSecondary,
                        fontSize = 11.sp,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        }
    }
}

@Composable
private fun PickerEmptyState(
    colors: OrderColors,
    title: String,
    subtitle: String,
    tag: String,
    actionLabel: String,
    actionTag: String,
    onAction: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 28.dp, vertical = 36.dp)
            .testTag(tag),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            imageVector = Icons.Outlined.Inventory2,
            contentDescription = null,
            tint = colors.textSecondary,
            modifier = Modifier.size(44.dp),
        )
        Text(
            text = title,
            color = colors.textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium,
        )
        Text(
            text = subtitle,
            color = colors.textSecondary,
            fontSize = 13.sp,
            lineHeight = 18.sp,
        )
        TextButton(onClick = onAction, modifier = Modifier.testTag(actionTag)) {
            Text(actionLabel, color = colors.accent, fontWeight = FontWeight.SemiBold)
        }
    }
}

private fun pickerPriceKey(productId: String, unit: String): String = "$productId|$unit"
