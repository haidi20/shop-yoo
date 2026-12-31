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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.AddCircleOutline
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.OrderItem
import id.warung.monitor.feature.order.domain.OrderScreenMode
import id.warung.monitor.feature.order.domain.PaymentMethod
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.commitQty
import id.warung.monitor.feature.order.domain.dayOf
import id.warung.monitor.feature.order.domain.decideCustomItemSave
import id.warung.monitor.feature.order.domain.formatIdr
import id.warung.monitor.feature.order.domain.formatDayAndClock
import id.warung.monitor.feature.order.domain.instantOnDay
import id.warung.monitor.feature.order.domain.normalizePhoneTo62
import id.warung.monitor.feature.order.domain.parseOrderInstant
import id.warung.monitor.feature.order.domain.sanitizeQtyInput
import id.warung.monitor.feature.order.domain.saturatingAdd
import id.warung.monitor.feature.order.domain.saturatingMultiply
import kotlinx.coroutines.launch
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone

/** Confirm-button color for deleting a saved order; matches the other delete dialogs. */
private val OrderDeleteRed = Color(0xFFD32F2F)

/**
 * Stateful Create order screen: WhatsApp Business style order form with
 * catalog, charge-without-catalog, discounts, payment method and receipt share.
 *
 * [initialState] and [initialOrderId] reopen a saved order; [repository]
 * enables the save action, and [onOpenHistory] shows the history button.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OrdersScreen(
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    initialState: CreateOrderUiState = CreateOrderUiState(),
    initialOrderId: Long? = null,
    repository: OrderRepository? = null,
    catalog: List<CatalogProduct>? = null,
    onCatalogProductSaved: (CatalogProduct) -> Unit = {},
    paymentMethods: List<PaymentMethod> = emptyList(),
    storeSettings: StoreSettings = StoreSettings(),
    onBack: (() -> Unit)? = null,
    onOpenHistory: (() -> Unit)? = null,
    onDeleted: (() -> Unit)? = null,
    /**
     * Shares the receipt and returns whether the share sheet opened.
     *
     * Defaults to [OrderShareHelper.shareOrder]; tests swap it to check that
     * the form only leaves after a successful share.
     */
    onShareReceipt: ((CreateOrderUiState) -> Boolean)? = null,
    /** Clock used for the date row; injectable so a test can pin "today". */
    now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    modifier: Modifier = Modifier,
) {
    val colors = if (darkTheme) DarkOrderColors else LightOrderColors
    val platform = LocalOrderPlatformUi.current
    val scope = rememberCoroutineScope()
    var uiState by remember { mutableStateOf(initialState) }
    var savedOrderId by remember { mutableStateOf(initialOrderId) }
    var pendingDelete by remember { mutableStateOf(false) }
    val shareReceipt: (CreateOrderUiState) -> Boolean = onShareReceipt ?: { state ->
        platform.shareOrder(state, storeSettings)
    }

    // The saved catalog replaces the built-in fallback as soon as Room emits.
    // Null means "not loaded yet", so an empty saved catalog is applied as
    // empty rather than silently restoring the defaults.
    LaunchedEffect(catalog) {
        if (catalog != null) uiState = uiState.replaceCatalog(catalog)
    }

    val openContactPicker = platform.rememberContactPicker(
        onPicked = { name, phone ->
            uiState = uiState.copy(customer = uiState.customer.copy(name = name, phone = phone))
        },
        onError = {
            // The platform seam reports the reason itself (a Toast on
            // Android); the manual name and phone fields stay the fallback.
        },
    )

    Column(modifier = modifier.fillMaxSize().background(colors.background)) {
        TopBar(
            colors = colors,
            darkTheme = darkTheme,
            onToggleTheme = onToggleTheme,
            charging = uiState.mode == OrderScreenMode.ChargeWithoutCatalog,
            onCancel = {
                uiState = uiState.copy(
                    mode = OrderScreenMode.CatalogOrder,
                    customChargeAmount = "",
                    customChargeDesc = "",
                )
            },
            onBack = onBack,
            onOpenHistory = onOpenHistory,
            // Deleting is only offered for an order already stored; a new
            // order has nothing to remove, and the bottom bar still saves it.
            onDelete = repository?.let { repo ->
                savedOrderId?.let { id ->
                    { pendingDelete = true }
                }
            },
        )
        val zone = storeSettings.timeZone.zone
        // A new order opens dated today in the store's zone. The default label
        // is written in the device zone, which can sit on another day, so the
        // row is derived here until the cashier picks a day; an edit keeps the
        // label rebuilt from `created_at`.
        val bootClock = remember(initialOrderId) { now() }
        val shownDate = if (initialOrderId == null && uiState.customer.orderInstant == null) {
            formatDayAndClock(bootClock, zone)
        } else {
            uiState.customer.dateText
        }
        val today = dayOf(now(), zone)
        // New order: the picker preselects today ("hari ini"). Editing an
        // existing order preselects its own day, so confirming without a change
        // never silently moves a past order into today's report.
        val savedDay = uiState.customer.orderInstant?.let { dayOf(it, zone) }
        // The picker accepts future days, so the saved day is used as-is.
        val pickerDay = savedDay ?: today
        LazyColumn(
            modifier = Modifier.weight(1f).fillMaxWidth().padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
            contentPadding = PaddingValues(top = 6.dp, bottom = 24.dp),
        ) {
            item {
                SendToSection(
                    colors = colors,
                    customerName = uiState.customer.name,
                    customerPhone = uiState.customer.phone,
                    dateText = shownDate,
                    zone = zone,
                    pickerDay = pickerDay,
                    onPickDate = { day ->
                        // Confirming the day the picker already showed is not a
                        // change, so just opening and closing the picker never
                        // rewrites `created_at`.
                        val unchanged = savedDay != null && day == pickerDay
                        // The wall clock already on screen is kept, so only the
                        // day moves; the stored instant wins for an edit.
                        if (!unchanged) {
                            val timeSource = uiState.customer.orderInstant
                                ?: parseOrderInstant(shownDate, zone)
                                ?: bootClock
                            val instant = instantOnDay(day, timeSource, zone)
                            uiState = uiState.copy(
                                customer = uiState.customer.copy(
                                    orderInstant = instant,
                                    dateText = formatDayAndClock(instant, zone),
                                ),
                            )
                        }
                    },
                    onNameChange = { name ->
                        uiState = uiState.copy(customer = uiState.customer.copy(name = name))
                    },
                    onPhoneChange = { phone ->
                        uiState = uiState.copy(customer = uiState.customer.copy(phone = phone))
                    },
                    onPickContact = openContactPicker,
                )
            }
            if (uiState.mode == OrderScreenMode.ChargeWithoutCatalog) {
                item {
                    ChargeWithoutCatalogSection(
                        colors = colors,
                        amount = uiState.customChargeAmount,
                        description = uiState.customChargeDesc,
                        onAmountChange = { input ->
                            uiState = uiState.copy(
                                customChargeAmount = normalizeMoneyDigits(input),
                            )
                        },
                        onDescChange = { desc -> uiState = uiState.copy(customChargeDesc = desc) },
                    )
                }
            } else {
                item {
                    ItemsSection(
                        colors = colors,
                        state = uiState,
                        onAddItem = { uiState = uiState.copy(showAddItemsModal = true) },
                        onIncrease = { id -> uiState = uiState.increase(id) },
                        onDecrease = { id -> uiState = uiState.decrease(id) },
                        onSetQty = { id, qty -> uiState = uiState.setQty(id, qty) },
                        onOpenCharges = {
                            uiState = uiState.copy(showAdditionalChargesModal = true)
                        },
                    )
                }
                item {
                    PaymentMethodRow(
                        colors = colors,
                        paymentMethod = uiState.paymentMethod,
                        instructions = uiState.customInstructions,
                        onClick = { uiState = uiState.copy(showPaymentModal = true) },
                    )
                }
            }
        }
        BottomOrderActionBar(
            colors = colors,
            state = uiState,
            canSave = repository != null,
            onChargeWithoutCatalog = {
                uiState = uiState.copy(mode = OrderScreenMode.ChargeWithoutCatalog)
            },
            onSaveOrder = {
                repository?.let { repo ->
                    scope.launch {
                        savedOrderId = repo.save(uiState, savedOrderId)
                        platform.showMessage("Pesanan disimpan")
                        onBack?.invoke()
                    }
                }
            },
            onSendOrder = {
                val share = {
                    // Only leave the form once the share sheet really
                    // opened; a failed render or intent keeps the cashier
                    // here with the order still saved.
                    if (shareReceipt(uiState)) {
                        onBack?.invoke()
                    }
                }
                repository?.let { repo ->
                    scope.launch {
                        savedOrderId = repo.save(uiState, savedOrderId)
                        share()
                    }
                } ?: share()
            },
        )
    }

    if (uiState.showAddItemsModal) {
        ModalBottomSheet(
            onDismissRequest = { uiState = uiState.copy(showAddItemsModal = false) },
            containerColor = colors.background,
            dragHandle = null,
        ) {
            AddItemsSheetContent(
                colors = colors,
                catalog = uiState.catalog,
                initialSelected = uiState.selectedItems,
                onCancel = { uiState = uiState.copy(showAddItemsModal = false) },
                onOpenCustomItem = {
                    uiState = uiState.copy(showCustomItemModal = true)
                },
                onAddToOrder = { newSelection ->
                    uiState = uiState.copy(
                        selectedItems = newSelection,
                        showAddItemsModal = false,
                    )
                },
            )
        }
    }
    if (uiState.showCustomItemModal) {
        ModalBottomSheet(
            onDismissRequest = { uiState = uiState.copy(showCustomItemModal = false) },
            containerColor = colors.background,
        ) {
            CreateCustomItemSheetContent(
                colors = colors,
                onCancel = { uiState = uiState.copy(showCustomItemModal = false) },
                onSaveCustomItem = { name, price, saveToCatalog ->
                    decideCustomItemSave(name, price, saveToCatalog)?.let { decision ->
                        val customProduct = CatalogProduct(
                            id = "custom_${Clock.System.now().toEpochMilliseconds()}",
                            name = decision.orderName,
                            price = decision.price,
                            badgeColor1 = Color(0xFF4CAF50),
                            badgeColor2 = Color(0xFF1B5E20),
                            badgeLabel = decision.orderName.take(2).uppercase(),
                        )
                        // Only the checked box copies the product into the
                        // saved catalog; otherwise it is a one-off line.
                        if (decision.catalogName != null) onCatalogProductSaved(customProduct)
                        uiState = uiState.addCustomItem(customProduct).copy(
                            showCustomItemModal = false,
                            showAddItemsModal = false,
                        )
                    }
                },
            )
        }
    }
    if (uiState.showAdditionalChargesModal) {
        ModalBottomSheet(
            onDismissRequest = {
                uiState = uiState.copy(showAdditionalChargesModal = false)
            },
            containerColor = colors.background,
            dragHandle = null,
        ) {
            AdditionalChargesSheetContent(
                colors = colors,
                initialDiscount = uiState.discountIdr,
                initialShipping = uiState.shippingIdr,
                initialTax = uiState.taxPercent,
                onCancel = { uiState = uiState.copy(showAdditionalChargesModal = false) },
                onSave = { disc, ship, tax ->
                    uiState = uiState.copy(
                        discountIdr = disc,
                        shippingIdr = ship,
                        taxPercent = tax,
                        showAdditionalChargesModal = false,
                    )
                },
            )
        }
    }
    if (uiState.showPaymentModal) {
        ModalBottomSheet(
            onDismissRequest = { uiState = uiState.copy(showPaymentModal = false) },
            containerColor = colors.background,
        ) {
            PaymentMethodSheetContent(
                colors = colors,
                selectedMethod = uiState.paymentMethod,
                instructions = uiState.customInstructions,
                methods = paymentMethods,
                onSave = { method, note ->
                    uiState = uiState.copy(
                        paymentMethod = method,
                        customInstructions = note,
                        showPaymentModal = false,
                    )
                },
            )
        }
    }
    if (pendingDelete) {
        AlertDialog(
            onDismissRequest = { pendingDelete = false },
            containerColor = colors.card,
            titleContentColor = colors.textPrimary,
            textContentColor = colors.textSecondary,
            title = { Text("Hapus pesanan?") },
            text = {
                Text(
                    "Pesanan ${uiState.customer.name.ifBlank { "tanpa nama" }} " +
                        "(${formatIdr(uiState.grandTotal)}) akan dihapus dari perangkat.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        pendingDelete = false
                        val id = savedOrderId ?: return@Button
                        scope.launch {
                            repository?.delete(id)
                            savedOrderId = null
                            platform.showMessage("Pesanan dihapus")
                            onDeleted?.invoke()
                        }
                    },
                    modifier = Modifier.testTag("order-delete-confirm"),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = OrderDeleteRed,
                        contentColor = Color.White,
                    ),
                ) {
                    Text("Hapus", fontWeight = FontWeight.SemiBold)
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = false }) {
                    Text("Batal", color = colors.textPrimary)
                }
            },
        )
    }
}

@Composable
private fun TopBar(
    colors: OrderColors,
    darkTheme: Boolean,
    onToggleTheme: () -> Unit,
    charging: Boolean,
    onCancel: () -> Unit,
    onBack: (() -> Unit)?,
    onOpenHistory: (() -> Unit)?,
    onDelete: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (charging) {
            Text(
                text = "Batal",
                color = colors.textPrimary,
                fontSize = 16.sp,
                modifier = Modifier.clickable { onCancel() },
            )
        } else if (onBack != null) {
            IconButton(onClick = onBack, modifier = Modifier.testTag("order-back")) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = "Kembali",
                    tint = colors.textPrimary,
                )
            }
        } else if (onOpenHistory == null) {
            Text(
                text = "Batal",
                color = colors.textPrimary,
                fontSize = 16.sp,
                modifier = Modifier.clickable { onCancel() },
            )
        } else {
            IconButton(onClick = onOpenHistory, modifier = Modifier.testTag("order-history")) {
                Icon(
                    imageVector = Icons.Filled.History,
                    contentDescription = "Riwayat pesanan",
                    tint = colors.textPrimary,
                )
            }
        }
        Text(
            text = "Buat pesanan",
            color = colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            modifier = Modifier.weight(1f),
        )
        if (onDelete != null) {
            IconButton(onClick = onDelete, modifier = Modifier.testTag("order-delete")) {
                Icon(
                    imageVector = Icons.Filled.Delete,
                    contentDescription = "Hapus pesanan",
                    tint = colors.textPrimary,
                )
            }
        }
        IconButton(
            onClick = onToggleTheme,
            modifier = Modifier.testTag("order-theme-toggle"),
        ) {
            Icon(
                imageVector = if (darkTheme) Icons.Filled.LightMode else Icons.Filled.DarkMode,
                contentDescription = if (darkTheme) "Mode terang" else "Mode gelap",
                tint = colors.textPrimary,
            )
        }
    }
}

@Composable
private fun SendToSection(
    colors: OrderColors,
    customerName: String,
    customerPhone: String,
    dateText: String,
    zone: TimeZone,
    pickerDay: LocalDate,
    onPickDate: (LocalDate) -> Unit,
    onNameChange: (String) -> Unit,
    onPhoneChange: (String) -> Unit,
    onPickContact: () -> Unit,
) {
    var pickingDate by rememberSaveable { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = "Pelanggan",
            color = colors.textSecondary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.radialGradient(
                                colors = listOf(Color(0xFF9E9E9E), Color(0xFF1F1F1F)),
                            ),
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = customerName.trim().take(2).uppercase().ifBlank { "?" },
                        color = Color.White,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(modifier = Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Pelanggan (opsional)",
                        color = colors.textPrimary,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    // The date row is the only way to back-date an order; the
                    // label is rebuilt from the stored instant so the form,
                    // history and report always agree.
                    Row(
                        modifier = Modifier
                            .minimumInteractiveComponentSize()
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { pickingDate = true }
                            .testTag("order-date-row"),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.CalendarMonth,
                            contentDescription = "Pilih tanggal pesanan",
                            tint = colors.textSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = dateText,
                            color = colors.textSecondary,
                            fontSize = 13.sp,
                        )
                    }
                }
            }
            if (pickingDate) {
                OrderDatePickerDialog(
                    initialDay = pickerDay,
                    onDismiss = { pickingDate = false },
                    onPick = onPickDate,
                )
            }
            ChargeInputField(
                colors = colors,
                label = "Nama pelanggan",
                value = customerName,
                placeholder = "Ketik nama, atau pilih dari kontak",
                onValueChange = onNameChange,
                modifier = Modifier.testTag("order-customer-name"),
            )
            ChargeInputField(
                colors = colors,
                label = "No. HP (opsional)",
                value = customerPhone,
                placeholder = "08xx",
                onValueChange = onPhoneChange,
                keyboardType = KeyboardType.Phone,
                modifier = Modifier.testTag("order-customer-phone"),
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(colors.surfaceElevated)
                    .clickable { onPickContact() }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "Pilih dari kontak",
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Pilih pelanggan dari kontak",
                    tint = colors.textSecondary,
                )
            }
        }
    }
}

@Composable
private fun ItemsSection(
    colors: OrderColors,
    state: CreateOrderUiState,
    onAddItem: () -> Unit,
    onIncrease: (String) -> Unit,
    onDecrease: (String) -> Unit,
    onSetQty: (String, Int) -> Unit,
    onOpenCharges: () -> Unit,
) {
    val hasItems = state.selectedItems.isNotEmpty()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = if (hasItems) "Item" else "Katalog",
            color = colors.textSecondary,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
        )
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.card)
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().clickable { onAddItem() },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(colors.surfaceElevated),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AddCircleOutline,
                        contentDescription = "Tambah item",
                        tint = colors.textPrimary,
                        modifier = Modifier.size(22.dp),
                    )
                }
                Spacer(modifier = Modifier.width(14.dp))
                Text(text = "Tambah item", color = colors.textPrimary, fontSize = 16.sp)
            }
            state.selectedItems.forEach { orderItem ->
                SelectedOrderItemRow(
                    colors = colors,
                    item = orderItem,
                    onDecrease = { onDecrease(orderItem.product.id) },
                    onIncrease = { onIncrease(orderItem.product.id) },
                    onQtyChange = { qty -> onSetQty(orderItem.product.id, qty) },
                )
            }
            if (hasItems) {
                HorizontalDivider(color = colors.divider, thickness = 1.dp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Subtotal",
                        color = colors.textSecondary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    )
                    Text(
                        text = formatIdr(state.itemsSubtotal),
                        color = colors.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
                if (state.discountValue > 0L) {
                    ChargeSummaryRow(
                        colors = colors,
                        label = "Diskon",
                        value = "-${formatIdr(state.discountValue)}",
                    )
                }
                if (state.shippingValue > 0L) {
                    ChargeSummaryRow(
                        colors = colors,
                        label = "Ongkir",
                        value = formatIdr(state.shippingValue),
                    )
                }
                if (state.taxValue > 0L) {
                    ChargeSummaryRow(
                        colors = colors,
                        label = "Pajak (${state.taxPercent} %)",
                        value = formatIdr(state.taxValue),
                    )
                }
                Text(
                    text = if (state.discountValue > 0L || state.shippingValue > 0L ||
                        state.taxValue > 0L
                    ) {
                        "Ubah diskon, ongkir, atau pajak"
                    } else {
                        "Tambah diskon, ongkir, atau pajak"
                    },
                    color = colors.accent,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.clickable { onOpenCharges() },
                )
            }
        }
    }
}

@Composable
private fun SelectedOrderItemRow(
    colors: OrderColors,
    item: OrderItem,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    onQtyChange: (Int) -> Unit,
) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        ProductThumbnailBox(product = item.product, size = 48.dp)
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = item.product.name,
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                )
                Text(
                    text = formatIdr(saturatingMultiply(item.product.price, item.qty.toLong())),
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                StepperBox(
                    colors = colors,
                    description = "Kurangi",
                    onClick = onDecrease,
                ) {
                    Icon(
                        imageVector = Icons.Default.Remove,
                        contentDescription = null,
                        tint = colors.textSecondary,
                        modifier = Modifier.size(16.dp),
                    )
                }
                QtyInputField(
                    colors = colors,
                    qty = item.qty,
                    onQtyChange = onQtyChange,
                    tag = "order-qty-${item.product.id}",
                )
                StepperBox(
                    colors = colors,
                    description = "Tambah",
                    onClick = onIncrease,
                ) {
                    Icon(
                        imageVector = Icons.Default.Add,
                        contentDescription = null,
                        tint = colors.textPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }
    }
}

/**
 * Small numeric field for a line qty. Focus selects everything so typing
 * replaces the old number; leaving the field empty keeps the previous qty and
 * an explicit 0 removes the line through the caller.
 */
@Composable
private fun QtyInputField(
    colors: OrderColors,
    qty: Int,
    onQtyChange: (Int) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
) {
    var fieldValue by remember(tag) { mutableStateOf(TextFieldValue(qty.toString())) }
    var focused by remember { mutableStateOf(false) }
    // Keep the text in sync with the stepper only while the field is not
    // focused; overwriting mid-typing would turn "20" back into "2".
    LaunchedEffect(qty, focused) {
        if (!focused) {
            fieldValue = TextFieldValue(qty.toString(), TextRange(qty.toString().length))
        }
    }
    BasicTextField(
        value = fieldValue,
        onValueChange = { input ->
            val sanitized = sanitizeQtyInput(input.text)
            fieldValue = TextFieldValue(sanitized, TextRange(sanitized.length))
            val committed = commitQty(sanitized, qty)
            if (sanitized.isNotEmpty() && committed != qty) onQtyChange(committed)
        },
        modifier = modifier
            .width(40.dp)
            .testTag(tag)
            .onFocusChanged { focus ->
                focused = focus.isFocused
                if (focus.isFocused) {
                    fieldValue = fieldValue.copy(
                        selection = TextRange(0, fieldValue.text.length),
                    )
                } else if (fieldValue.text.isEmpty()) {
                    fieldValue = TextFieldValue(qty.toString(), TextRange(qty.toString().length))
                }
            },
        textStyle = TextStyle(
            color = colors.textPrimary,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        ),
        keyboardOptions = KeyboardOptions(
            keyboardType = KeyboardType.Number,
            imeAction = ImeAction.Done,
        ),
        keyboardActions = KeyboardActions(
            onDone = {
                if (fieldValue.text.isEmpty()) {
                    fieldValue = TextFieldValue(qty.toString(), TextRange(qty.toString().length))
                }
            },
        ),
        cursorBrush = SolidColor(colors.accent),
        decorationBox = { innerTextField ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(6.dp))
                    .background(colors.surfaceElevated)
                    .padding(vertical = 4.dp, horizontal = 4.dp),
                contentAlignment = Alignment.Center,
            ) {
                innerTextField()
            }
        },
    )
}

@Composable
private fun StepperBox(
    colors: OrderColors,
    description: String,
    onClick: () -> Unit,
    content: @Composable () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(6.dp))
            .background(colors.surfaceElevated)
            .clickable(onClick = onClick)
            .testTag("order-stepper-$description"),
        contentAlignment = Alignment.Center,
    ) {
        content()
    }
}

@Composable
private fun ChargeWithoutCatalogSection(
    colors: OrderColors,
    amount: String,
    description: String,
    onAmountChange: (String) -> Unit,
    onDescChange: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Nominal",
                color = colors.textSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(110.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.card),
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = "Rp ",
                        color = colors.textPrimary,
                        fontSize = 34.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    BasicTextField(
                        value = amount,
                        onValueChange = { input -> onAmountChange(normalizeMoneyDigits(input)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                        cursorBrush = SolidColor(colors.accent),
                        textStyle = TextStyle(
                            color = colors.textPrimary,
                            fontSize = 34.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                        visualTransformation = MoneyVisualTransformation(),
                        decorationBox = { innerTextField ->
                            Box {
                                if (amount.isEmpty()) {
                                    Text(
                                        text = "0",
                                        color = colors.textSecondary,
                                        fontSize = 34.sp,
                                        fontWeight = FontWeight.Bold,
                                    )
                                }
                                innerTextField()
                            }
                        },
                    )
                }
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Detail tambahan",
                color = colors.textSecondary,
                fontSize = 14.sp,
                fontWeight = FontWeight.Medium,
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.card)
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                BasicTextField(
                    value = description,
                    onValueChange = onDescChange,
                    cursorBrush = SolidColor(colors.accent),
                    textStyle = TextStyle(color = colors.textPrimary, fontSize = 16.sp),
                    decorationBox = { innerTextField ->
                        if (description.isEmpty()) {
                            Text(
                                text = "Tambah deskripsi",
                                color = colors.textSecondary,
                                fontSize = 16.sp,
                            )
                        }
                        innerTextField()
                    },
                )
                Text(
                    text = "Untuk apa biaya ini?",
                    color = colors.textSecondary,
                    fontSize = 13.sp,
                )
            }
        }
    }
}

@Composable
private fun PaymentMethodRow(
    colors: OrderColors,
    paymentMethod: String,
    instructions: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(colors.card)
            .clickable { onClick() }
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag("order-payment-row"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = if (paymentMethod.isBlank()) {
                    "Metode pembayaran"
                } else {
                    "Metode pembayaran • $paymentMethod"
                },
                color = colors.textPrimary,
                fontSize = 15.sp,
            )
            Text(
                text = instructions.ifBlank { "Tambah instruksi khusus" },
                color = colors.accent,
                fontSize = 14.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Icon(
            imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = "Pilih metode pembayaran",
            tint = colors.textSecondary,
        )
    }
}

@Composable
private fun BottomOrderActionBar(
    colors: OrderColors,
    state: CreateOrderUiState,
    canSave: Boolean,
    onChargeWithoutCatalog: () -> Unit,
    onSaveOrder: () -> Unit,
    onSendOrder: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.background)
            .navigationBarsPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.mode == OrderScreenMode.CatalogOrder && state.selectedItems.isEmpty()) {
            Button(
                onClick = onChargeWithoutCatalog,
                modifier = Modifier.fillMaxWidth().height(50.dp).testTag("order-charge"),
                shape = RoundedCornerShape(25.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.textPrimary,
                    contentColor = colors.background,
                ),
            ) {
                Text(
                    text = "Tagih tanpa katalog",
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        } else {
            if (state.mode == OrderScreenMode.CatalogOrder) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Total",
                        color = colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = formatIdr(state.grandTotal),
                        color = colors.textPrimary,
                        fontSize = 17.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (canSave) {
                    Button(
                        onClick = onSaveOrder,
                        enabled = state.canSendOrder,
                        modifier = Modifier.weight(1f).height(50.dp).testTag("order-save-bar"),
                        shape = RoundedCornerShape(25.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = colors.surfaceElevated,
                            contentColor = colors.textPrimary,
                            disabledContainerColor = colors.disabledContainer,
                            disabledContentColor = colors.disabledContent,
                        ),
                    ) {
                        Text(text = "Simpan", fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
                Button(
                    onClick = onSendOrder,
                    enabled = state.canSendOrder,
                    modifier = Modifier.weight(1f).height(50.dp).testTag("order-send"),
                    shape = RoundedCornerShape(25.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = colors.accent,
                        contentColor = colors.onAccent,
                        disabledContainerColor = colors.disabledContainer,
                        disabledContentColor = colors.disabledContent,
                    ),
                ) {
                    Text(
                        text = "Simpan + Bagikan",
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            }
        }
    }
}

@Composable
private fun AddItemsSheetContent(
    colors: OrderColors,
    catalog: List<CatalogProduct>,
    initialSelected: List<OrderItem>,
    onCancel: () -> Unit,
    onOpenCustomItem: () -> Unit,
    onAddToOrder: (List<OrderItem>) -> Unit,
) {
    val qtyMap = remember {
        mutableStateMapOf<String, String>().apply {
            initialSelected.forEach { put(it.product.id, it.qty.toString()) }
        }
    }
    fun qtyOf(productId: String): Int = qtyMap[productId]?.toIntOrNull() ?: 0
    val sheetSubtotal = catalog.fold(0L) { total, prod ->
        saturatingAdd(total, saturatingMultiply(prod.price, qtyOf(prod.id).toLong()))
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fillMaxHeight(0.92f)
            .background(colors.background),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Batal",
                color = colors.textPrimary,
                fontSize = 16.sp,
                modifier = Modifier.clickable { onCancel() },
            )
            Text(
                text = "Tambah item",
                color = colors.textPrimary,
                fontSize = 17.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                modifier = Modifier.weight(1f),
            )
            Text(text = "Batal", color = Color.Transparent, fontSize = 16.sp)
        }
        HorizontalDivider(color = colors.divider, thickness = 1.dp)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { onOpenCustomItem() }
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(text = "Buat item sendiri", color = colors.textPrimary, fontSize = 16.sp)
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = colors.textSecondary,
            )
        }
        HorizontalDivider(color = colors.divider, thickness = 1.dp)
        Text(
            text = "KATALOG",
            color = colors.textSecondary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
        )
        // The catalog scrolls alone; subtotal and the add button stay pinned
        // at the bottom of the sheet as a fixed footer.
        LazyColumn(modifier = Modifier.weight(1f)) {
            items(catalog, key = { it.id }) { product ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    ProductThumbnailBox(product = product, size = 44.dp)
                    Spacer(modifier = Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = product.name,
                            color = colors.textPrimary,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.Medium,
                        )
                        if (product.subtitle != null) {
                            Text(
                                text = product.subtitle,
                                color = colors.textSecondary,
                                fontSize = 13.sp,
                            )
                        }
                        Text(
                            text = formatIdr(product.price),
                            color = colors.textSecondary,
                            fontSize = 14.sp,
                        )
                    }
                    val typedQty = qtyMap[product.id]
                    val qty = typedQty?.toIntOrNull() ?: 0
                    if (typedQty == null) {
                        Box(
                            modifier = Modifier
                                .size(28.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(colors.surfaceElevated)
                                .clickable { qtyMap[product.id] = "1" },
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = "Tambah ${product.name}",
                                tint = colors.textPrimary,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                    } else {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            StepperBox(colors = colors, description = "Kurangi", onClick = {
                                if (qty <= 1) qtyMap.remove(product.id)
                                else qtyMap[product.id] = (qty - 1).toString()
                            }) {
                                Icon(
                                    imageVector = Icons.Default.Remove,
                                    contentDescription = null,
                                    tint = colors.textSecondary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                            QtyInputField(
                                colors = colors,
                                qty = qty,
                                onQtyChange = { value -> qtyMap[product.id] = value.toString() },
                                tag = "catalog-qty-${product.id}",
                            )
                            StepperBox(colors = colors, description = "Tambah", onClick = {
                                qtyMap[product.id] = (qty + 1).toString()
                            }) {
                                Icon(
                                    imageVector = Icons.Default.Add,
                                    contentDescription = null,
                                    tint = colors.textPrimary,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = colors.divider, thickness = 1.dp)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(colors.background)
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            // Fixed footer of the sheet: it stays visible while the catalog
            // above scrolls.
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(text = "Subtotal", color = colors.textSecondary, fontSize = 15.sp)
                Text(
                    text = formatIdr(sheetSubtotal),
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Button(
                onClick = {
                    val selection = catalog.mapNotNull { prod ->
                        qtyOf(prod.id).let { qty ->
                            if (qty > 0) OrderItem(prod, qty) else null
                        }
                    }
                    onAddToOrder(selection)
                },
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("add-items-confirm"),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                ),
            ) {
                Text(text = "Tambahkan ke pesanan", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
        }
    }
}

@Composable
private fun CreateCustomItemSheetContent(
    colors: OrderColors,
    onCancel: () -> Unit,
    onSaveCustomItem: (String, Long, Boolean) -> Unit,
) {
    var itemName by rememberSaveable { mutableStateOf("") }
    var itemPrice by rememberSaveable { mutableStateOf("") }
    var saveToCatalog by rememberSaveable { mutableStateOf(false) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Buat item sendiri",
            color = colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        ChargeInputField(
            colors = colors,
            label = "Nama item",
            value = itemName,
            placeholder = "Contoh: Pempek Kapal Selam",
            onValueChange = { itemName = it },
            tag = "custom-item-name",
        )
        ChargeInputField(
            colors = colors,
            label = "Harga (Rp)",
            value = itemPrice,
            placeholder = "25000",
            onValueChange = { itemPrice = it },
            money = true,
            tag = "custom-item-price",
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { saveToCatalog = !saveToCatalog }
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Checkbox(
                checked = saveToCatalog,
                onCheckedChange = { saveToCatalog = it },
                modifier = Modifier.testTag("custom-item-save-to-catalog"),
                colors = CheckboxDefaults.colors(
                    checkedColor = colors.accent,
                    uncheckedColor = colors.textSecondary,
                    checkmarkColor = colors.onAccent,
                ),
            )
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Tambahkan ke master katalog",
                    color = colors.textPrimary,
                    fontSize = 15.sp,
                )
                Text(
                    text = "Nanti bisa dipakai lagi di pesanan berikutnya.",
                    color = colors.textSecondary,
                    fontSize = 12.sp,
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onCancel,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceElevated,
                    contentColor = colors.textPrimary,
                ),
            ) {
                Text("Batal", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
            Button(
                onClick = {
                    val price = itemPrice.toLongOrNull() ?: 0L
                    if (decideCustomItemSave(itemName, price, saveToCatalog) != null) {
                        onSaveCustomItem(itemName, price, saveToCatalog)
                    }
                },
                enabled = itemName.isNotBlank() && (itemPrice.toLongOrNull() ?: 0L) > 0L,
                modifier = Modifier.weight(1f).height(48.dp).testTag("custom-item-save"),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                ),
            ) {
                Text("Simpan", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
        }
    }
}

@Composable
private fun AdditionalChargesSheetContent(
    colors: OrderColors,
    initialDiscount: String,
    initialShipping: String,
    initialTax: String,
    onCancel: () -> Unit,
    onSave: (String, String, String) -> Unit,
) {
    var discount by rememberSaveable { mutableStateOf(initialDiscount) }
    var shipping by rememberSaveable { mutableStateOf(initialShipping) }
    var tax by rememberSaveable { mutableStateOf(initialTax) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Diskon, ongkir, dan pajak",
            color = colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        ChargeInputField(
            colors = colors,
            label = "Diskon (Rp)",
            value = discount,
            placeholder = "0",
            onValueChange = { discount = it },
            money = true,
        )
        ChargeInputField(
            colors = colors,
            label = "Ongkir (Rp)",
            value = shipping,
            placeholder = "0",
            onValueChange = { shipping = it },
            money = true,
        )
        ChargeInputField(
            colors = colors,
            label = "Pajak (%)",
            value = tax,
            placeholder = "0",
            onValueChange = { tax = it.filter { c -> c.isDigit() || c == ',' || c == '.' } },
            keyboardType = KeyboardType.Decimal,
        )
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Button(
                onClick = onCancel,
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.surfaceElevated,
                    contentColor = colors.textPrimary,
                ),
            ) {
                Text("Batal", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
            Button(
                onClick = { onSave(discount, shipping, tax) },
                modifier = Modifier.weight(1f).height(48.dp),
                shape = RoundedCornerShape(24.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = colors.accent,
                    contentColor = colors.onAccent,
                ),
            ) {
                Text("Simpan", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            }
        }
    }
}

@Composable
private fun PaymentMethodSheetContent(
    colors: OrderColors,
    selectedMethod: String,
    instructions: String,
    methods: List<PaymentMethod>,
    onSave: (String, String) -> Unit,
) {
    // The saved list from Settings; an order opened before any method exists
    // keeps its own value so a saved receipt can still be re-saved.
    val names = methods.map { it.name }
    val options = if (selectedMethod.isNotBlank() && selectedMethod !in names) {
        listOf(selectedMethod) + names
    } else {
        names
    }
    var currentMethod by rememberSaveable {
        mutableStateOf(selectedMethod.ifBlank { options.firstOrNull().orEmpty() })
    }
    var currentNote by rememberSaveable { mutableStateOf(instructions) }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .navigationBarsPadding(),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(
            text = "Metode pembayaran & instruksi",
            color = colors.textPrimary,
            fontSize = 17.sp,
            fontWeight = FontWeight.SemiBold,
        )
        options.forEach { method ->
            val selected = currentMethod == method
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(if (selected) colors.surfaceElevated else colors.card)
                    .clickable { currentMethod = method }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = method, color = colors.textPrimary, fontSize = 15.sp)
                RadioButton(
                    selected = selected,
                    onClick = { currentMethod = method },
                    colors = RadioButtonDefaults.colors(selectedColor = colors.accent),
                )
            }
        }
        if (options.isEmpty()) {
            Text(
                text = "Belum ada metode pembayaran. Tambahkan di Pengaturan toko.",
                color = colors.textSecondary,
                fontSize = 14.sp,
            )
        }
        ChargeInputField(
            colors = colors,
            label = "Instruksi khusus",
            value = currentNote,
            placeholder = "Contoh: Cuko pedas dipisah",
            onValueChange = { currentNote = it },
        )
        Button(
            onClick = { onSave(currentMethod, currentNote) },
            enabled = options.isNotEmpty(),
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(24.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = colors.accent,
                contentColor = colors.onAccent,
                disabledContainerColor = colors.disabledContainer,
                disabledContentColor = colors.disabledContent,
            ),
        ) {
            Text("Simpan", fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
        }
    }
}

@Composable
private fun ChargeInputField(
    colors: OrderColors,
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
    money: Boolean = false,
    modifier: Modifier = Modifier,
    tag: String? = null,
) {
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(text = label, color = colors.textSecondary, fontSize = 13.sp)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(colors.inputBox)
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = if (money) {
                    { input -> onValueChange(normalizeMoneyDigits(input)) }
                } else {
                    onValueChange
                },
                keyboardOptions = KeyboardOptions(
                    keyboardType = if (money) KeyboardType.Number else keyboardType,
                ),
                cursorBrush = SolidColor(colors.accent),
                textStyle = TextStyle(color = colors.textPrimary, fontSize = 16.sp),
                visualTransformation = if (money) {
                    MoneyVisualTransformation()
                } else {
                    VisualTransformation.None
                },
                modifier = if (tag == null) Modifier else Modifier.testTag(tag),
                decorationBox = { innerTextField ->
                    if (value.isEmpty()) {
                        Text(text = placeholder, color = colors.textSecondary, fontSize = 16.sp)
                    }
                    innerTextField()
                },
            )
        }
    }
}

@Composable
private fun ChargeSummaryRow(colors: OrderColors, label: String, value: String) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(text = label, color = colors.textSecondary, fontSize = 14.sp)
        Text(text = value, color = colors.textSecondary, fontSize = 14.sp)
    }
}

@Composable
private fun ProductThumbnailBox(product: CatalogProduct, size: Dp) {
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(8.dp))
            .background(Brush.linearGradient(colors = listOf(product.badgeColor1, product.badgeColor2))),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = product.badgeLabel,
            color = Color.White,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

