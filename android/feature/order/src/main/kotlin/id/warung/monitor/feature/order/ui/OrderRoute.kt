package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.activity.compose.BackHandler
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.CatalogRepository
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.data.PaymentMethodRepository
import id.warung.monitor.feature.order.data.ReportRepository
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.PaymentMethod
import id.warung.monitor.feature.order.domain.ReportResult
import id.warung.monitor.feature.order.domain.StoreSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Screens of the order feature; `Form` and `History` are opened from Home,
 * `Logo` from the Home avatar or the logo row in Settings, `Catalog` from
 * the catalog row in Settings, and `Payments` from the payment method row
 * there.
 */
private enum class OrderDestination { Home, Form, History, Settings, Logo, Catalog, Payments, Report }

/**
 * Main shell after the MVP pivot: no login, no PIN, straight to Home.
 *
 * Home shows totals, the daily chart and saved orders. The center `+` of the
 * bottom bar opens a fresh order form; Settings edits the store identity used
 * by the receipt and saves each edit to Room after
 * [StoreSettingsSaveDebounceMs] of idle time. It is remembered per repository
 * because the screen is recreated whenever the bottom bar switches tabs.
 * Opening a saved order loads it into the form with its id so Save updates it
 * instead of duplicating. The logo page is opened from the round Home avatar
 * or the logo row in Settings, and returns to whichever screen opened it.
 * The catalog page edits the products the order form offers; in dev builds
 * the sample catalog is seeded, in production it starts empty.
 */
@Composable
fun OrderRoute(
    repository: OrderRepository? = null,
    catalogRepository: CatalogRepository? = null,
    paymentMethodRepository: PaymentMethodRepository? = null,
    reportRepository: ReportRepository? = null,
    reportDbPath: String? = null,
    appVersion: String = "",
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var destination by rememberSaveable { mutableStateOf(OrderDestination.Home.name) }
    var logoReturn by rememberSaveable { mutableStateOf(OrderDestination.Home.name) }
    var formState by remember { mutableStateOf(CreateOrderUiState()) }
    var formId by remember { mutableStateOf<Long?>(null) }
    val fallbackOrders = remember { MutableStateFlow<List<OrderWithItems>>(emptyList()) }
    val ordersFlow = remember(repository) { repository?.observeAll() ?: fallbackOrders }
    val orders by ordersFlow.collectAsState(initial = emptyList())
    val storeFlow = remember(repository) {
        repository?.observeStoreSettings() ?: flowOf(StoreSettings())
    }
    val store by storeFlow.collectAsState(initial = StoreSettings())
    // Null until the catalog flow emits, so the form keeps its fallback
    // catalog only while there is no answer yet; an empty saved catalog is
    // applied as empty instead of silently bringing the defaults back.
    val catalogFlow = remember(catalogRepository) {
        catalogRepository?.observeAll()?.map<List<CatalogProduct>, List<CatalogProduct>?> { it }
            ?: flowOf(null)
    }
    val catalog: List<CatalogProduct>? by catalogFlow.collectAsState(initial = null)
    val paymentMethodsFlow = remember(paymentMethodRepository) {
        paymentMethodRepository?.observeAll() ?: flowOf(emptyList())
    }
    val paymentMethods: List<PaymentMethod> by paymentMethodsFlow.collectAsState(initial = emptyList())
    val scope = rememberCoroutineScope()

    // Report results are computed in Rust: the period state is owned here so
    // each tab keeps its own filter, and the result is refreshed whenever the
    // orders or the period change.
    var transactionsPeriod by rememberSaveable(
        stateSaver = ReportPeriodStateSaver,
    ) { mutableStateOf(ReportPeriodState()) }
    var productsPeriod by rememberSaveable(
        stateSaver = ReportPeriodStateSaver,
    ) { mutableStateOf(ReportPeriodState()) }
    var reportResult by remember { mutableStateOf<ReportResult?>(null) }
    var reportError by remember { mutableStateOf<String?>(null) }
    val hiddenProductIds = remember(catalog) {
        catalog.orEmpty().filterNot { it.showInReport }.map { it.id }.toSet()
    }
    // One read per tab: Rust opens the database read-only, so Kotlin never
    // sees an order list for the report. `observeAll` stays for Home and
    // History; its newest row is only a refresh trigger here.
    val ordersRevision = orders.size to orders.firstOrNull()?.order?.updatedAt
    LaunchedEffect(
        reportRepository,
        reportDbPath,
        ordersRevision,
        transactionsPeriod,
        productsPeriod,
        store.timeZone,
        destination,
        hiddenProductIds,
    ) {
        if (destination != OrderDestination.Report.name) return@LaunchedEffect
        val repository = reportRepository ?: return@LaunchedEffect
        val dbPath = reportDbPath ?: return@LaunchedEffect
        val transactionsPeriod = transactionsPeriod.toPeriod(store.timeZone.zoneId)
        val productsPeriod = productsPeriod.toPeriod(store.timeZone.zoneId)
        runCatching {
            // Both tabs share one database pass per tab; the Transactions
            // filter is applied first because it is the default tab.
            val result = repository.summarizeFromDb(dbPath, transactionsPeriod, hiddenProductIds)
            val products = if (productsPeriod == transactionsPeriod) {
                result?.products
            } else {
                repository.summarizeFromDb(dbPath, productsPeriod, hiddenProductIds)?.products
            }
            result?.copy(products = products ?: result.products)
        }.onSuccess {
            reportResult = it
            reportError = null
        }.onFailure { error ->
            reportError = error.message ?: "Laporan gagal dihitung"
        }
    }

    // Settings edits are debounced: every keystroke, switch or zone change
    // restarts the timer, and one upsert runs after the cashier pauses. The
    // pending draft is shown immediately and is only dropped once Room emits
    // the saved value, so the text cursor never jumps back mid-typing.
    // Leaving the screen flushes it.
    val autosave = remember(repository) {
        StoreSettingsAutosave(scope) { updated -> repository?.saveStoreSettings(updated) }
    }
    LaunchedEffect(store, autosave) { autosave.onStoreEmitted(store) }
    val effectiveStore = autosave.pending ?: store

    fun openNewOrder() {
        formState = CreateOrderUiState()
        formId = null
        destination = OrderDestination.Form.name
    }

    fun openSavedOrder(id: Long) {
        scope.launch {
            val loaded = repository?.load(id)
            if (loaded != null) {
                formId = loaded.first
                formState = loaded.second
                destination = OrderDestination.Form.name
            }
        }
    }

    fun openLogo(from: OrderDestination) {
        logoReturn = from.name
        destination = OrderDestination.Logo.name
    }

    // The system back button follows the same path as the in-screen back
    // arrow; on Home it falls through and leaves the app.
    BackHandler(enabled = destination != OrderDestination.Home.name) {
        when (OrderDestination.valueOf(destination)) {
            OrderDestination.Form ->
                destination = OrderDestination.Home.name
            OrderDestination.History ->
                destination = OrderDestination.Form.name
            OrderDestination.Settings ->
                destination = OrderDestination.Home.name
            OrderDestination.Logo -> {
                autosave.flush()
                destination = logoReturn
            }
            OrderDestination.Catalog ->
                destination = OrderDestination.Settings.name
            OrderDestination.Payments ->
                destination = OrderDestination.Settings.name
            OrderDestination.Report ->
                destination = OrderDestination.Home.name
            OrderDestination.Home -> Unit
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            when (OrderDestination.valueOf(destination)) {
                OrderDestination.Home -> HomeOrdersScreen(
                    orders = orders,
                    store = effectiveStore,
                    darkTheme = darkTheme,
                    onOpenOrder = { id -> openSavedOrder(id) },
                    onOpenLogo = { openLogo(OrderDestination.Home) },
                    onOpenReport = { destination = OrderDestination.Report.name },
                )
                OrderDestination.Form -> OrdersScreen(
                    darkTheme = darkTheme,
                    onToggleTheme = onToggleTheme,
                    initialState = formState,
                    initialOrderId = formId,
                    repository = repository,
                    catalog = catalog,
                    onCatalogProductSaved = { product ->
                        scope.launch { catalogRepository?.upsert(product) }
                    },
                    storeSettings = effectiveStore,
                    onBack = { destination = OrderDestination.Home.name },
                    onOpenHistory = repository?.let {
                        { destination = OrderDestination.History.name }
                    },
                    paymentMethods = paymentMethods,
                    onDeleted = { destination = OrderDestination.Home.name },
                )
                OrderDestination.History -> OrderHistoryScreen(
                    orders = orders,
                    darkTheme = darkTheme,
                    timeZone = effectiveStore.timeZone,
                    store = effectiveStore,
                    onBack = { destination = OrderDestination.Form.name },
                    onOpen = { id -> openSavedOrder(id) },
                    onDelete = { id -> scope.launch { repository?.delete(id) } },
                )
                OrderDestination.Settings -> StoreSettingsScreen(
                    settings = effectiveStore,
                    appVersion = appVersion,
                    darkTheme = darkTheme,
                    onToggleTheme = onToggleTheme,
                    onChange = autosave::submit,
                    onTextChange = autosave::submitText,
                    shownText = autosave::shownText,
                    onOpenLogo = { openLogo(OrderDestination.Settings) },
                    onOpenCatalog = { destination = OrderDestination.Catalog.name },
                    onOpenPaymentMethods = { destination = OrderDestination.Payments.name },
                    onLeave = autosave::flush,
                    onDelete = {
                        autosave.cancel()
                        scope.launch {
                            repository?.deleteStoreSettings()
                            destination = OrderDestination.Home.name
                        }
                    },
                )
                OrderDestination.Logo -> StoreLogoScreen(
                    settings = effectiveStore,
                    darkTheme = darkTheme,
                    onChange = autosave::submit,
                    onBack = {
                        autosave.flush()
                        destination = logoReturn
                    },
                )
                OrderDestination.Catalog -> CatalogScreen(
                    catalog = catalog.orEmpty(),
                    darkTheme = darkTheme,
                    onSave = { product -> scope.launch { catalogRepository?.upsert(product) } },
                    onDelete = { id -> scope.launch { catalogRepository?.delete(id) } },
                    onBack = { destination = OrderDestination.Settings.name },
                )
                OrderDestination.Payments -> PaymentMethodsScreen(
                    methods = paymentMethods,
                    darkTheme = darkTheme,
                    onSave = { method -> scope.launch { paymentMethodRepository?.upsert(method) } },
                    onDelete = { id -> scope.launch { paymentMethodRepository?.delete(id) } },
                    onBack = { destination = OrderDestination.Settings.name },
                )
                OrderDestination.Report -> ReportScreen(
                    transactions = reportResult?.transactions,
                    products = reportResult?.products,
                    transactionsPeriod = transactionsPeriod,
                    productsPeriod = productsPeriod,
                    catalog = catalog.orEmpty(),
                    zoneId = effectiveStore.timeZone.zoneId,
                    hasAnyOrders = orders.isNotEmpty(),
                    darkTheme = darkTheme,
                    errorMessage = reportError,
                    onBack = { destination = OrderDestination.Home.name },
                    onTransactionsPeriodChange = { transactionsPeriod = it },
                    onProductsPeriodChange = { productsPeriod = it },
                    onCatalogVisibilityChange = { id, show ->
                        scope.launch { catalogRepository?.setShowInReport(id, show) }
                    },
                )
            }
        }
        // The order form and the catalog page are focused screens: their own
        // top bars carry the actions (and the catalog has its floating `+`),
        // so the shell navigation is hidden there.
        val current = OrderDestination.valueOf(destination)
        if (
            current != OrderDestination.Form &&
            current != OrderDestination.Catalog &&
            current != OrderDestination.Payments &&
            current != OrderDestination.Report
        ) {
            OrderBottomBar(
                colors = if (darkTheme) DarkOrderColors else LightOrderColors,
                selected = when (current) {
                    OrderDestination.Home -> OrderTab.Home
                    OrderDestination.Settings -> OrderTab.Settings
                    OrderDestination.Logo -> when (OrderDestination.valueOf(logoReturn)) {
                        OrderDestination.Home -> OrderTab.Home
                        OrderDestination.Settings -> OrderTab.Settings
                        else -> null
                    }
                    else -> null
                },
                onSelectHome = { destination = OrderDestination.Home.name },
                onSelectSettings = { destination = OrderDestination.Settings.name },
                onCreateOrder = { openNewOrder() },
            )
        }
    }
}
