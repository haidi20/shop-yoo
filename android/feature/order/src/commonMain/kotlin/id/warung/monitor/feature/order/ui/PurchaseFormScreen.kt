@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package id.warung.monitor.feature.order.ui

import kotlin.time.Clock

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.core.database.PurchasePriceRow
import id.warung.monitor.feature.order.data.SupplierSuggestion
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.PriceLookup
import id.warung.monitor.feature.order.domain.PriceSuggestion
import id.warung.monitor.feature.order.domain.PriceSuggestionMatch
import id.warung.monitor.feature.order.domain.PurchaseDraft
import id.warung.monitor.feature.order.domain.PurchaseFormItem
import id.warung.monitor.feature.order.domain.PurchaseFormState
import id.warung.monitor.feature.order.domain.PurchasePaymentStatus
import id.warung.monitor.feature.order.domain.PurchasePriceSource
import id.warung.monitor.feature.order.domain.PurchaseValidationTarget
import id.warung.monitor.feature.order.domain.canonicalPurchaseUnits
import id.warung.monitor.feature.order.domain.formatIdr
import id.warung.monitor.feature.order.domain.formatIndonesianDay
import id.warung.monitor.feature.order.domain.instantOnDay
import id.warung.monitor.feature.order.domain.normalizeSupplierKey
import id.warung.monitor.feature.order.domain.sanitizeQtyDecimal
import kotlinx.coroutines.delay
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlin.time.Instant

/** Auto price lookup waits briefly after a field change before hitting SQLite. */
internal const val PURCHASE_PRICE_DEBOUNCE_MS = 400L

/**
 * Full-screen supplier purchase form.
 *
 * The route owns [state] so opening the catalog from the picker does not drop
 * typed values. This composable owns only transient sheets/dialogs and the
 * 400 ms price-suggestion debounce.
 */
@Composable
fun PurchaseFormScreen(
    state: PurchaseFormState,
    initialState: PurchaseFormState = state,
    initialPurchasedAt: Long? = null,
    catalog: List<CatalogProduct> = emptyList(),
    suppliers: List<SupplierSuggestion> = emptyList(),
    isEditing: Boolean = false,
    darkTheme: Boolean = true,
    timeZone: TimeZone = TimeZone.of("Asia/Makassar"),
    nowMillis: Long = Clock.System.now().toEpochMilliseconds(),
    saving: Boolean = false,
    saveError: String? = null,
    onStateChange: (PurchaseFormState) -> Unit,
    onBack: () -> Unit,
    onOpenCatalog: () -> Unit = {},
    onSuggestPrice: suspend (productId: String, unit: String, supplierKey: String) -> PriceSuggestion? = { _, _, _ -> null },
    onSuggestPrices: (suspend (lookups: List<PriceLookup>, supplierKey: String) -> List<PriceSuggestion?>)? = null,
    onLoadPriceHistory: suspend (productId: String, unit: String) -> List<PurchasePriceRow> = { _, _ -> emptyList() },
    onSave: (PurchaseDraft) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    val latestState by rememberUpdatedState(state)
    val latestOnStateChange by rememberUpdatedState(onStateChange)
    val latestSuggestPrice by rememberUpdatedState(onSuggestPrice)

    val today = remember(nowMillis, timeZone) {
        Instant.fromEpochMilliseconds(nowMillis).toLocalDateTime(timeZone).date
    }
    val initialDate = remember(initialState.purchasedDate, initialPurchasedAt) {
        initialState.purchasedDate
    }
    val purchasedAt = remember(state.purchasedDate, initialDate, initialPurchasedAt, nowMillis, timeZone) {
        if (initialPurchasedAt != null && state.purchasedDate == initialDate) {
            initialPurchasedAt
        } else {
            instantOnDay(
                day = state.purchasedDate,
                timeSource = initialPurchasedAt ?: nowMillis,
                zone = timeZone,
            )
        }
    }

    var pickingDate by rememberSaveable { mutableStateOf(false) }
    var pickerOpen by remember { mutableStateOf(false) }
    var extraOpen by remember { mutableStateOf(false) }
    var historyTarget by remember { mutableStateOf<PurchaseFormItem?>(null) }
    var promptDiscard by remember { mutableStateOf(false) }
    var supplierFocused by remember { mutableStateOf(false) }
    val supplierFocus = remember { FocusRequester() }

    val supplierKey = normalizeSupplierKey(state.supplierName)
    val lookupSignature = state.items
        .filter {
            it.priceSource == PurchasePriceSource.Empty ||
                it.priceSource == PurchasePriceSource.Auto
        }
        .joinToString("|") { "${it.productId}:${it.unit}" }
    val manualSignature = state.items
        .filter { it.priceSource == PurchasePriceSource.Manual }
        .joinToString("|") { "${it.productId}:${it.unit}:${it.priceDigits}" }

    LaunchedEffect(lookupSignature, supplierKey) {
        if (lookupSignature.isEmpty()) return@LaunchedEffect
        delay(PURCHASE_PRICE_DEBOUNCE_MS)
        val base = latestState
        val pending = base.items.filter {
            it.priceSource == PurchasePriceSource.Empty ||
                it.priceSource == PurchasePriceSource.Auto
        }
        if (pending.isEmpty()) return@LaunchedEffect
        var updated = base
        pending.forEach { item ->
            val suggestion = runCatching {
                latestSuggestPrice(item.productId, item.unit, supplierKey)
            }.getOrNull()
            updated = updated.applyAutoSuggestion(item.productId, item.unit, suggestion)
        }
        if (updated != base) latestOnStateChange(updated)
    }

    LaunchedEffect(manualSignature, supplierKey) {
        if (manualSignature.isEmpty() || supplierKey.isEmpty()) return@LaunchedEffect
        delay(PURCHASE_PRICE_DEBOUNCE_MS)
        val base = latestState
        val pending = base.items.filter { it.priceSource == PurchasePriceSource.Manual }
        if (pending.isEmpty()) return@LaunchedEffect
        var updated = base
        pending.forEach { item ->
            val suggestion = runCatching {
                latestSuggestPrice(item.productId, item.unit, supplierKey)
            }.getOrNull()
            updated = updated.setAlternateSuggestion(item.productId, suggestion)
        }
        if (updated != base) latestOnStateChange(updated)
    }

    val dirty = !state.sameUserInput(initialState)
    val validation = state.validate(purchasedAt)
    val firstValidation = validation.first
    val itemErrors = if (
        state.submitted && firstValidation?.target == PurchaseValidationTarget.Item
    ) {
        mapOf(firstValidation.itemIndex to firstValidation)
    } else {
        emptyMap()
    }
    val itemsError = firstValidation
        ?.takeIf { state.submitted && it.target == PurchaseValidationTarget.Items }
        ?.message

    fun requestBack() {
        if (saving) return
        if (dirty) promptDiscard = true else onBack()
    }

    fun submit() {
        if (saving) return
        val submitted = state.markSubmitted()
        latestOnStateChange(submitted)
        val nextValidation = submitted.validate(purchasedAt)
        if (nextValidation.first?.target == PurchaseValidationTarget.Supplier) {
            supplierFocus.requestFocus()
        }
        if (!nextValidation.isValid) return
        onSave(submitted.toDraft(purchasedAt))
    }

    val platform = LocalOrderPlatformUi.current
    platform.BackHandler {
        if (saving) return@BackHandler
        requestBack()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .testTag("purchase-form-screen"),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(56.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = { requestBack() },
                enabled = !saving,
                modifier = Modifier.testTag("purchase-form-back"),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Kembali",
                    tint = colors.textPrimary,
                )
            }
            Text(
                text = if (isEditing) "Ubah pembelian" else "Catat pembelian",
                color = colors.textPrimary,
                fontSize = 19.sp,
                fontWeight = FontWeight.SemiBold,
            )
        }

        BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
            val wide = maxWidth >= 840.dp
            if (wide) {
                Row(
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .navigationBarsPadding()
                            .padding(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        PurchaseIdentitySection(
                            state = state,
                            suppliers = suppliers,
                            colors = colors,
                            today = today,
                            supplierKey = supplierKey,
                            supplierFocus = supplierFocus,
                            supplierFocused = supplierFocused,
                            onSupplierFocusChange = { supplierFocused = it },
                            enabled = !saving,
                            onOpenDatePicker = { pickingDate = true },
                            onStateChange = latestOnStateChange,
                        )
                        PurchaseItemsSection(
                            state = state,
                            itemErrors = itemErrors,
                            itemsError = itemsError,
                            colors = colors,
                            timeZone = timeZone,
                            enabled = !saving,
                            onStateChange = latestOnStateChange,
                            onAddItem = { pickerOpen = true },
                            onOpenHistory = { historyTarget = it },
                        )
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .navigationBarsPadding()
                            .padding(bottom = 24.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        PurchaseCostsAndSaveSection(
                            state = state,
                            colors = colors,
                            enabled = !saving,
                            saving = saving,
                            saveError = saveError,
                            onStateChange = latestOnStateChange,
                            onOpenExtra = { extraOpen = true },
                            onSave = { submit() },
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .imePadding()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    PurchaseIdentitySection(
                        state = state,
                        suppliers = suppliers,
                        colors = colors,
                        today = today,
                        supplierKey = supplierKey,
                        supplierFocus = supplierFocus,
                        supplierFocused = supplierFocused,
                        onSupplierFocusChange = { supplierFocused = it },
                        enabled = !saving,
                        onOpenDatePicker = { pickingDate = true },
                        onStateChange = latestOnStateChange,
                    )
                    PurchaseItemsSection(
                        state = state,
                        itemErrors = itemErrors,
                        itemsError = itemsError,
                        colors = colors,
                        timeZone = timeZone,
                        enabled = !saving,
                        onStateChange = latestOnStateChange,
                        onAddItem = { pickerOpen = true },
                        onOpenHistory = { historyTarget = it },
                    )
                    PurchaseCostsAndSaveSection(
                        state = state,
                        colors = colors,
                        enabled = !saving,
                        saving = saving,
                        saveError = saveError,
                        onStateChange = latestOnStateChange,
                        onOpenExtra = { extraOpen = true },
                        onSave = { submit() },
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                }
            }
        }
    }

    if (pickingDate) {
        OrderDatePickerDialog(
            initialDay = state.purchasedDate,
            onDismiss = { pickingDate = false },
            onPick = { day -> latestOnStateChange(latestState.copy(purchasedDate = day)) },
        )
    }

    if (pickerOpen) {
        ModalBottomSheet(
            onDismissRequest = { pickerOpen = false },
            containerColor = colors.background,
            dragHandle = null,
            sheetState = rememberPurchaseSheetState(),
        ) {
            PurchaseItemPickerSheet(
                catalog = catalog,
                existingProductIds = state.items.mapTo(mutableSetOf()) { it.productId },
                supplierKey = supplierKey,
                colors = colors,
                timeZone = timeZone,
                onDismiss = { pickerOpen = false },
                onOpenCatalog = {
                    pickerOpen = false
                    onOpenCatalog()
                },
                onSuggestPrice = onSuggestPrice,
                onSuggestPrices = onSuggestPrices,
                onConfirm = { products ->
                    pickerOpen = false
                    latestOnStateChange(latestState.addProducts(products))
                },
            )
        }
    }

    if (extraOpen) {
        PurchaseExtraSheet(
            state = state,
            colors = colors,
            enabled = !saving,
            onStateChange = latestOnStateChange,
            onDismiss = { extraOpen = false },
        )
    }

    historyTarget?.let { target ->
        PurchasePriceHistorySheet(
            item = target,
            colors = colors,
            timeZone = timeZone,
            onLoadPriceHistory = onLoadPriceHistory,
            onDismiss = { historyTarget = null },
        )
    }

    if (promptDiscard) {
        AlertDialog(
            onDismissRequest = { promptDiscard = false },
            containerColor = colors.card,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Buang pembelian ini?") },
            text = { Text("Isian yang belum disimpan akan hilang.") },
            confirmButton = {
                Button(
                    onClick = {
                        promptDiscard = false
                        onBack()
                    },
                    modifier = Modifier.testTag("purchase-discard-confirm"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = purchaseErrorColor(colors),
                        contentColor = colors.onAccent,
                    ),
                ) {
                    Text("Buang", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { promptDiscard = false },
                    modifier = Modifier.testTag("purchase-discard-cancel"),
                ) {
                    Text("Lanjut isi", color = colors.textPrimary)
                }
            },
        )
    }
}

@Composable
private fun rememberPurchaseSheetState() = androidx.compose.material3.rememberModalBottomSheetState(
    skipPartiallyExpanded = true,
)

@Composable
private fun PurchaseIdentitySection(
    state: PurchaseFormState,
    suppliers: List<SupplierSuggestion>,
    colors: OrderColors,
    today: LocalDate,
    supplierKey: String,
    supplierFocus: FocusRequester,
    supplierFocused: Boolean,
    onSupplierFocusChange: (Boolean) -> Unit,
    enabled: Boolean,
    onOpenDatePicker: () -> Unit,
    onStateChange: (PurchaseFormState) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(text = "Tanggal", color = colors.textSecondary, fontSize = 13.sp)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.inputBox)
                    .clickable(enabled = enabled, onClick = onOpenDatePicker)
                    .heightIn(min = 48.dp)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .testTag("purchase-date-row"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = formatIndonesianDay(state.purchasedDate),
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                )
                if (state.purchasedDate == today) {
                    Text(text = "hari ini", color = colors.textSecondary, fontSize = 12.sp)
                }
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(text = "Pemasok", color = colors.textSecondary, fontSize = 13.sp)
                Text(text = "*", color = purchaseErrorColor(colors), fontSize = 13.sp)
            }
            BasicTextField(
                value = state.supplierName,
                onValueChange = { value ->
                    onStateChange(state.updateSupplier(value))
                },
                enabled = enabled,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Text,
                    imeAction = ImeAction.Next,
                ),
                keyboardActions = KeyboardActions(onNext = {}),
                cursorBrush = SolidColor(colors.accent),
                textStyle = TextStyle(color = colors.textPrimary, fontSize = 16.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.inputBox)
                    .padding(horizontal = 14.dp, vertical = 12.dp)
                    .focusRequester(supplierFocus)
                    .onFocusChanged { focusState ->
                        onSupplierFocusChange(focusState.isFocused)
                    }
                    .testTag("purchase-supplier")
                    .semantics { contentDescription = "Pemasok wajib diisi" },
                decorationBox = { innerTextField ->
                    if (state.supplierName.isEmpty()) {
                        Text(
                            text = "Toko Sinar, Pasar Pagi",
                            color = colors.textSecondary,
                            fontSize = 16.sp,
                        )
                    }
                    innerTextField()
                },
            )
            state.supplierError?.let { message ->
                Text(
                    text = message,
                    color = purchaseErrorColor(colors),
                    fontSize = 13.sp,
                    modifier = Modifier.testTag("purchase-supplier-error"),
                )
            }
            val suggestionMatches = suppliers.filter { suggestion ->
                normalizeSupplierKey(suggestion.name) != supplierKey
            }.take(5)
            if (
                suggestionMatches.isNotEmpty() &&
                (supplierFocused || state.supplierName.isNotBlank())
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(text = "Saran pemasok", color = colors.textSecondary, fontSize = 12.sp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        suggestionMatches.forEach { suggestion ->
                            FilterChip(
                                selected = false,
                                onClick = {
                                    onStateChange(state.updateSupplier(suggestion.name))
                                },
                                enabled = enabled,
                                label = { Text(suggestion.name) },
                                colors = FilterChipDefaults.filterChipColors(
                                    containerColor = colors.card,
                                    labelColor = colors.textPrimary,
                                ),
                                modifier = Modifier.testTag(
                                    "purchase-supplier-suggestion-${suggestion.key}",
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun PurchaseItemsSection(
    state: PurchaseFormState,
    itemErrors: Map<Int?, id.warung.monitor.feature.order.domain.PurchaseFieldError>,
    itemsError: String?,
    colors: OrderColors,
    timeZone: TimeZone,
    enabled: Boolean,
    onStateChange: (PurchaseFormState) -> Unit,
    onAddItem: () -> Unit,
    onOpenHistory: (PurchaseFormItem) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            text = "Barang",
            color = colors.textPrimary,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
        )
        if (itemsError != null) {
            Text(
                text = itemsError,
                color = purchaseErrorColor(colors),
                fontSize = 13.sp,
                modifier = Modifier.testTag("purchase-items-error"),
            )
        }
        if (state.items.isEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.card)
                    .padding(horizontal = 14.dp, vertical = 18.dp)
                    .testTag("purchase-items-empty"),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Text(
                    text = "Belum ada barang",
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = "Pilih bahan atau produk dari katalog.",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
            }
        } else {
            state.items.forEachIndexed { index, item ->
                PurchaseItemCard(
                    item = item,
                    error = itemErrors[index]?.message,
                    colors = colors,
                    timeZone = timeZone,
                    enabled = enabled,
                    onQtyChange = { value ->
                        onStateChange(state.updateQty(item.productId, value))
                    },
                    onQtyCommit = {
                        onStateChange(state.commitQty(item.productId))
                    },
                    onPriceChange = { value ->
                        onStateChange(state.updatePrice(item.productId, value))
                    },
                    onUnitChange = { unit ->
                        onStateChange(state.updateUnit(item.productId, unit))
                    },
                    onRemove = {
                        onStateChange(state.removeItem(item.productId))
                    },
                    onAlternateSuggestion = {
                        onStateChange(state.applyAlternateSuggestion(item.productId))
                    },
                    onOpenHistory = { onOpenHistory(item) },
                )
            }
        }
        Button(
            onClick = onAddItem,
            enabled = enabled,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("purchase-add-item"),
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.surfaceElevated,
                contentColor = colors.textPrimary,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent,
            ),
        ) {
            Icon(
                imageVector = Icons.Filled.Add,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text("Pilih dari katalog", fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun PurchaseItemCard(
    item: PurchaseFormItem,
    error: String?,
    colors: OrderColors,
    timeZone: TimeZone,
    enabled: Boolean,
    onQtyChange: (String) -> Unit,
    onQtyCommit: () -> Unit,
    onPriceChange: (String) -> Unit,
    onUnitChange: (String) -> Unit,
    onRemove: () -> Unit,
    onAlternateSuggestion: () -> Unit,
    onOpenHistory: () -> Unit,
) {
    var wasQtyFocused by remember(item.productId) { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.card)
            .padding(12.dp)
            .testTag("purchase-item-card-${item.productId}"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = item.name,
                color = colors.textPrimary,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(
                onClick = onRemove,
                enabled = enabled,
                modifier = Modifier.heightIn(min = 40.dp).testTag("purchase-item-remove-${item.productId}"),
            ) {
                Text("Hapus", color = purchaseErrorColor(colors), fontSize = 12.sp)
            }
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            canonicalPurchaseUnits.forEach { unit ->
                FilterChip(
                    selected = item.unit == unit,
                    onClick = { onUnitChange(unit) },
                    enabled = enabled,
                    label = { Text(unit, fontSize = 12.sp) },
                    colors = FilterChipDefaults.filterChipColors(
                        containerColor = colors.inputBox,
                        labelColor = colors.textSecondary,
                        selectedContainerColor = colors.accent,
                        selectedLabelColor = colors.onAccent,
                    ),
                    modifier = Modifier.testTag("purchase-item-unit-${item.productId}-$unit"),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PurchaseFormField(
                label = "Qty",
                value = item.qtyText,
                placeholder = "0",
                colors = colors,
                enabled = enabled,
                keyboardType = KeyboardType.Decimal,
                testTag = "purchase-item-qty-${item.productId}",
                modifier = Modifier.weight(1f),
                inputModifier = Modifier.onFocusChanged { focusState ->
                    if (wasQtyFocused && !focusState.isFocused) onQtyCommit()
                    wasQtyFocused = focusState.isFocused
                },
                onValueChange = { onQtyChange(sanitizeQtyDecimal(it)) },
            )
            PurchaseMoneyField(
                label = "Harga satuan (Rp)",
                value = item.priceDigits,
                placeholder = "0",
                colors = colors,
                enabled = enabled,
                testTag = "purchase-item-price-${item.productId}",
                modifier = Modifier.weight(1.45f),
                onValueChange = onPriceChange,
            )
        }
        if (error != null) {
            Text(
                text = error,
                color = purchaseErrorColor(colors),
                fontSize = 12.sp,
                modifier = Modifier.testTag("purchase-item-error-${item.productId}"),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val helper = purchasePriceHelper(item, timeZone)
            if (helper != null) {
                TextButton(
                    onClick = onOpenHistory,
                    enabled = enabled,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    modifier = Modifier
                        .heightIn(min = 32.dp)
                        .testTag("purchase-item-history-${item.productId}"),
                ) {
                    Text(
                        text = helper,
                        color = colors.textSecondary,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Spacer(Modifier.height(1.dp))
            }
            Text(
                text = "Subtotal ${formatIdr(item.subtotal)}",
                color = colors.textPrimary,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.testTag("purchase-item-subtotal-${item.productId}"),
            )
        }
        item.alternateSuggestion?.let { suggestion ->
            TextButton(
                onClick = onAlternateSuggestion,
                enabled = enabled,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                modifier = Modifier
                    .heightIn(min = 36.dp)
                    .testTag("purchase-item-alternate-${item.productId}"),
            ) {
                val supplier = suggestion.supplierName.trim().ifBlank { "pemasok lain" }
                Text(
                    text = "Pakai harga $supplier: ${formatIdr(suggestion.priceIdr)}",
                    color = colors.accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

private fun purchasePriceHelper(item: PurchaseFormItem, timeZone: TimeZone): String? = when {
    item.priceSource == PurchasePriceSource.Manual -> "(i) diubah manual"
    item.priceSource == PurchasePriceSource.Existing -> "(i) harga tersimpan"
    item.suggestion != null -> {
        val suggestion = item.suggestion
        val supplier = suggestion.supplierName.trim()
        val date = purchaseDayMonth(suggestion.purchasedAt, timeZone)
        when {
            supplier.isEmpty() -> "(i) tanpa pemasok $date"
            suggestion.matchKind == PriceSuggestionMatch.SameSupplier -> "(i) terakhir $date di $supplier"
            else -> "(i) pemasok lain $date $supplier"
        }
    }
    else -> "(i) harga belum pernah dicatat"
}

@Composable
private fun PurchaseCostsAndSaveSection(
    state: PurchaseFormState,
    colors: OrderColors,
    enabled: Boolean,
    saving: Boolean,
    saveError: String?,
    onStateChange: (PurchaseFormState) -> Unit,
    onOpenExtra: () -> Unit,
    onSave: () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.card)
                .clickable(enabled = enabled, onClick = onOpenExtra)
                .padding(horizontal = 14.dp, vertical = 14.dp)
                .testTag("purchase-extra-row"),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = "Biaya lain & diskon",
                    color = colors.textPrimary,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium,
                )
                val summary = buildString {
                    append("Ongkir ${formatIdr(state.shippingIdr)}")
                    if (state.discountIdr > 0L) append(" · Diskon ${formatIdr(state.discountIdr)}")
                    if (state.note.isNotBlank()) append(" · Catatan")
                }
                Text(text = summary, color = colors.textSecondary, fontSize = 12.sp)
            }
            Text(text = "Ubah", color = colors.accent, fontSize = 13.sp)
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(colors.card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = "Total pembelian", color = colors.textSecondary, fontSize = 14.sp)
                Text(
                    text = formatIdr(state.totalIdr),
                    color = colors.textPrimary,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.testTag("purchase-total"),
                )
            }
            if (state.discountIdr > 0L) {
                Text(
                    text = "Diskon ${formatIdr(state.discountIdr)}",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
            }
        }

        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = "Dibayar", color = colors.textSecondary, fontSize = 13.sp)
                TextButton(
                    onClick = {
                        onStateChange(state.updatePaid(state.totalIdr.toString()))
                    },
                    enabled = enabled,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(0.dp),
                    modifier = Modifier.heightIn(min = 32.dp).testTag("purchase-pay-all"),
                ) {
                    Text("Bayar semua", color = colors.accent, fontSize = 12.sp)
                }
            }
            PurchaseMoneyField(
                label = "Nominal dibayar (Rp)",
                value = state.paidDigits,
                placeholder = "0",
                colors = colors,
                enabled = enabled,
                testTag = "purchase-paid",
                onValueChange = { onStateChange(state.updatePaid(it)) },
            )
            PurchaseStatusLine(state = state, colors = colors)
        }

        saveError?.let { message ->
            Text(
                text = message,
                color = purchaseErrorColor(colors),
                fontSize = 13.sp,
                modifier = Modifier.testTag("purchase-save-error"),
            )
        }

        Button(
            onClick = onSave,
            enabled = !saving,
            modifier = Modifier
                .fillMaxWidth()
                .height(50.dp)
                .testTag("purchase-save"),
            shape = RoundedCornerShape(25.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent,
            ),
        ) {
            if (saving) {
                CircularProgressIndicator(
                    color = colors.onAccent,
                    strokeWidth = 2.dp,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text("Menyimpan...", fontWeight = FontWeight.SemiBold)
            } else {
                Text("Simpan pembelian", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun PurchaseStatusLine(state: PurchaseFormState, colors: OrderColors) {
    val (label, color) = when (state.status) {
        PurchasePaymentStatus.Paid -> "Lunas" to colors.accent
        PurchasePaymentStatus.Partial -> "Sebagian" to if (colors.background.luminance() > 0.5f) {
            androidx.compose.ui.graphics.Color(0xFF9A5B00)
        } else {
            androidx.compose.ui.graphics.Color(0xFFFFB74D)
        }
        PurchasePaymentStatus.Unpaid -> "Belum bayar" to if (colors.background.luminance() > 0.5f) {
            androidx.compose.ui.graphics.Color(0xFFB3261E)
        } else {
            androidx.compose.ui.graphics.Color(0xFFFF8A80)
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().testTag("purchase-status"),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text = "Status", color = colors.textSecondary, fontSize = 13.sp)
        Text(text = label, color = color, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun PurchaseFormField(
    label: String,
    value: String,
    placeholder: String,
    colors: OrderColors,
    enabled: Boolean,
    keyboardType: KeyboardType,
    testTag: String,
    modifier: Modifier = Modifier,
    inputModifier: Modifier = Modifier,
    onValueChange: (String) -> Unit,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text = label, color = colors.textSecondary, fontSize = 12.sp)
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
            cursorBrush = SolidColor(colors.accent),
            textStyle = TextStyle(color = colors.textPrimary, fontSize = 15.sp),
            modifier = Modifier
                .then(inputModifier)
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.inputBox)
                .padding(horizontal = 12.dp, vertical = 11.dp)
                .testTag(testTag),
            decorationBox = { innerTextField ->
                if (value.isEmpty()) {
                    Text(text = placeholder, color = colors.textSecondary, fontSize = 15.sp)
                }
                innerTextField()
            },
        )
    }
}

@Composable
private fun PurchaseMoneyField(
    label: String,
    value: String,
    placeholder: String,
    colors: OrderColors,
    enabled: Boolean,
    testTag: String,
    modifier: Modifier = Modifier,
    onValueChange: (String) -> Unit,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(text = label, color = colors.textSecondary, fontSize = 12.sp)
        BasicTextField(
            value = value,
            onValueChange = { input ->
                onValueChange(id.warung.monitor.feature.order.domain.normalizeMoneyDigits(input))
            },
            enabled = enabled,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            cursorBrush = SolidColor(colors.accent),
            textStyle = TextStyle(color = colors.textPrimary, fontSize = 15.sp),
            visualTransformation = MoneyVisualTransformation(),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.inputBox)
                .padding(horizontal = 12.dp, vertical = 11.dp)
                .testTag(testTag),
            decorationBox = { innerTextField ->
                if (value.isEmpty()) {
                    Text(text = placeholder, color = colors.textSecondary, fontSize = 15.sp)
                }
                innerTextField()
            },
        )
    }
}

@Composable
private fun PurchaseExtraSheet(
    state: PurchaseFormState,
    colors: OrderColors,
    enabled: Boolean,
    onStateChange: (PurchaseFormState) -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.background,
        sheetState = rememberPurchaseSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .imePadding()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("purchase-extra-sheet"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = "Biaya lain & diskon",
                color = colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            PurchaseMoneyField(
                label = "Ongkir (Rp)",
                value = state.shippingDigits,
                placeholder = "0",
                colors = colors,
                enabled = enabled,
                testTag = "purchase-shipping",
                onValueChange = { onStateChange(state.updateShipping(it)) },
            )
            PurchaseMoneyField(
                label = "Diskon (Rp)",
                value = state.discountDigits,
                placeholder = "0",
                colors = colors,
                enabled = enabled,
                testTag = "purchase-discount",
                onValueChange = { onStateChange(state.updateDiscount(it)) },
            )
            state.discountError?.let { message ->
                Text(
                    text = message,
                    color = purchaseErrorColor(colors),
                    fontSize = 13.sp,
                    modifier = Modifier.testTag("purchase-discount-error"),
                )
            }
            PurchaseFormField(
                label = "Catatan (opsional)",
                value = state.note,
                placeholder = "Catatan pembelian",
                colors = colors,
                enabled = enabled,
                keyboardType = KeyboardType.Text,
                testTag = "purchase-note",
                onValueChange = { onStateChange(state.updateNote(it)) },
            )
            Button(
                onClick = onDismiss,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("purchase-extra-done"),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                ),
            ) {
                Text("Selesai", fontWeight = FontWeight.SemiBold)
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}

@Composable
private fun PurchasePriceHistorySheet(
    item: PurchaseFormItem,
    colors: OrderColors,
    timeZone: TimeZone,
    onLoadPriceHistory: suspend (String, String) -> List<PurchasePriceRow>,
    onDismiss: () -> Unit,
) {
    var rows by remember(item.productId, item.unit) { mutableStateOf<List<PurchasePriceRow>?>(null) }
    LaunchedEffect(item.productId, item.unit) {
        rows = runCatching { onLoadPriceHistory(item.productId, item.unit) }
            .getOrDefault(emptyList())
            .sortedByDescending { it.purchasedAt }
            .take(8)
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = colors.background,
        sheetState = rememberPurchaseSheetState(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("purchase-price-history-sheet"),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = "Riwayat harga ${item.name} (${item.unit})",
                color = colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
            )
            val loaded = rows
            when {
                loaded == null -> Text(
                    text = "Memuat riwayat harga...",
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                )
                loaded.isEmpty() -> Text(
                    text = "Belum ada riwayat harga untuk satuan ini.",
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                )
                else -> loaded.forEachIndexed { index, row ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp)
                            .testTag("purchase-price-history-row-$index"),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = row.supplierName.trim().ifBlank { "Tanpa pemasok" },
                                color = colors.textPrimary,
                                fontSize = 14.sp,
                            )
                            Text(
                                text = purchaseDayMonth(row.purchasedAt, timeZone),
                                color = colors.textSecondary,
                                fontSize = 12.sp,
                            )
                        }
                        Text(
                            text = formatIdr(row.unitPrice),
                            color = colors.textPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                    if (index < loaded.lastIndex) HorizontalDivider(color = colors.divider)
                }
            }
            Spacer(modifier = Modifier.height(8.dp))
        }
    }
}
