package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.activity.compose.BackHandler
import android.net.Uri
import android.provider.OpenableColumns
import id.warung.monitor.core.database.OrderRevision
import id.warung.monitor.feature.order.data.CatalogRepository
import id.warung.monitor.feature.order.data.copyImportTo
import id.warung.monitor.feature.order.data.ImportWriteFailure
import id.warung.monitor.feature.order.data.PurchaseAnalyticsRepository
import id.warung.monitor.feature.order.data.PurchaseRepository
import id.warung.monitor.feature.order.data.ReportTransferRepository
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.data.PaymentMethodRepository
import id.warung.monitor.feature.order.data.ReportRepository
import id.warung.monitor.feature.order.data.SupplierSuggestion
import id.warung.monitor.feature.order.domain.CatalogProduct
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.PaymentMethod
import id.warung.monitor.feature.order.domain.Purchase
import id.warung.monitor.feature.order.domain.PurchaseDraft
import id.warung.monitor.feature.order.domain.PurchaseFormState
import id.warung.monitor.feature.order.domain.PurchaseReport
import id.warung.monitor.feature.order.domain.ReportPreset
import id.warung.monitor.feature.order.domain.StoreSettings
import id.warung.monitor.feature.order.domain.TransferCancelHandle
import id.warung.monitor.feature.order.domain.TransferCancelled
import id.warung.monitor.feature.order.domain.TransferConflictPolicy
import id.warung.monitor.feature.order.domain.TransferExportRequest
import id.warung.monitor.feature.order.domain.TransferFormat
import id.warung.monitor.feature.order.domain.TransferPreview
import id.warung.monitor.feature.order.domain.TransferSummary
import id.warung.monitor.feature.order.domain.purchaseFormStateFor
import id.warung.monitor.feature.order.domain.toUserMessage
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import java.io.File
import kotlin.time.Instant
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime

/**
 * Screens of the order feature; `Form` and `History` are opened from Home,
 * `Logo` from the Home avatar or the logo row in Settings, `Catalog` from
 * the catalog row in Settings, and `Payments` from the payment method row
 * there.
 */
private enum class OrderDestination {
    Home,
    Form,
    History,
    Settings,
    Logo,
    Catalog,
    Payments,
    Purchases,
    PurchaseForm,
    Report,
    Lan,
}

/**
 * Entry point of the order feature on Android.
 *
 * The shared screens reach platform services (logo decoding and the receipt
 * share sheet) through [LocalOrderPlatformUi]; this wrapper is the only place
 * that binds the Android implementation, so the inner host stays a plain
 * composable of state and navigation.
 */
@Composable
fun AndroidOrderRoute(
    repository: OrderRepository? = null,
    catalogRepository: CatalogRepository? = null,
    paymentMethodRepository: PaymentMethodRepository? = null,
    purchaseRepository: PurchaseRepository? = null,
    purchaseAnalyticsRepository: PurchaseAnalyticsRepository? = null,
    reportRepository: ReportRepository? = null,
    reportDbPath: String? = null,
    transferRepository: ReportTransferRepository? = null,
    deviceId: suspend () -> String = { "" },
    appVersion: String = "",
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    onOpenBackup: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val platform = remember(context) { AndroidOrderPlatformUi(context) }
    CompositionLocalProvider(LocalOrderPlatformUi provides platform) {
        AndroidOrderRouteHost(
            repository = repository,
            catalogRepository = catalogRepository,
            paymentMethodRepository = paymentMethodRepository,
            purchaseRepository = purchaseRepository,
            purchaseAnalyticsRepository = purchaseAnalyticsRepository,
            reportRepository = reportRepository,
            reportDbPath = reportDbPath,
            transferRepository = transferRepository,
            deviceId = deviceId,
            appVersion = appVersion,
            darkTheme = darkTheme,
            onToggleTheme = onToggleTheme,
            onOpenBackup = onOpenBackup,
            modifier = modifier,
        )
    }
}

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
private fun AndroidOrderRouteHost(
    repository: OrderRepository? = null,
    catalogRepository: CatalogRepository? = null,
    paymentMethodRepository: PaymentMethodRepository? = null,
    purchaseRepository: PurchaseRepository? = null,
    purchaseAnalyticsRepository: PurchaseAnalyticsRepository? = null,
    reportRepository: ReportRepository? = null,
    reportDbPath: String? = null,
    transferRepository: ReportTransferRepository? = null,
    /**
     * Per-install device id for exports. A lambda because the id lives in
     * DataStore; it is read off the main thread only when a send starts.
     */
    deviceId: suspend () -> String = { "" },
    appVersion: String = "",
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    onOpenBackup: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var destination by rememberSaveable { mutableStateOf(OrderDestination.Home.name) }
    var logoReturn by rememberSaveable { mutableStateOf(OrderDestination.Home.name) }
    var catalogReturn by rememberSaveable { mutableStateOf(OrderDestination.Settings.name) }
    var purchaseReturn by rememberSaveable { mutableStateOf(OrderDestination.Home.name) }
    var formState by remember { mutableStateOf(CreateOrderUiState()) }
    var formId by remember { mutableStateOf<Long?>(null) }
    val revisionFlow = remember(repository) {
        repository?.observeRevision() ?: flowOf(OrderRevision(0, 0))
    }
    val revision by revisionFlow.collectAsStateWithLifecycle(initialValue = OrderRevision(0, 0))
    val storeFlow = remember(repository) {
        repository?.observeStoreSettings() ?: flowOf(StoreSettings())
    }
    val store by storeFlow.collectAsStateWithLifecycle(initialValue = StoreSettings())
    // Null until the catalog flow emits, so the form keeps its fallback
    // catalog only while there is no answer yet; an empty saved catalog is
    // applied as empty instead of silently bringing the defaults back.
    val catalogFlow = remember(catalogRepository) {
        catalogRepository?.observeAll()?.map<List<CatalogProduct>, List<CatalogProduct>?> { it }
            ?: flowOf(null)
    }
    val catalog: List<CatalogProduct>? by catalogFlow.collectAsStateWithLifecycle(initialValue = null)
    val orderCatalogFlow = remember(catalogRepository) {
        catalogRepository?.observeOrderCatalog()
            ?.map<List<CatalogProduct>, List<CatalogProduct>?> { it }
            ?: flowOf(null)
    }
    val orderCatalog: List<CatalogProduct>? by orderCatalogFlow.collectAsStateWithLifecycle(initialValue = null)
    val paymentMethodsFlow = remember(paymentMethodRepository) {
        paymentMethodRepository?.observeAll() ?: flowOf(emptyList())
    }
    val paymentMethods: List<PaymentMethod> by paymentMethodsFlow.collectAsStateWithLifecycle(initialValue = emptyList())
    val purchasesFlow = remember(purchaseRepository) {
        purchaseRepository?.observeAll()?.map<List<Purchase>, List<Purchase>?> { it }
            ?: flowOf(null)
    }
    val purchases: List<Purchase>? by purchasesFlow.collectAsStateWithLifecycle(initialValue = null)
    val scope = rememberCoroutineScope()

    var purchasesPeriod by rememberSaveable(
        stateSaver = ReportPeriodStateSaver,
    ) { mutableStateOf(ReportPeriodState(preset = ReportPreset.Month)) }
    var purchaseReport by remember { mutableStateOf<PurchaseReport?>(null) }
    var purchaseReportError by remember { mutableStateOf<String?>(null) }
    var purchaseRetry by remember { mutableStateOf(0) }
    var purchaseSavedTick by remember { mutableStateOf(0) }
    var purchaseSuppliers by remember { mutableStateOf<List<SupplierSuggestion>>(emptyList()) }
    var purchaseFormId by remember { mutableStateOf<Long?>(null) }
    var purchaseFormState by remember { mutableStateOf<PurchaseFormState?>(null) }
    var purchaseInitialState by remember { mutableStateOf<PurchaseFormState?>(null) }
    var purchaseInitialPurchasedAt by remember { mutableStateOf<Long?>(null) }
    var purchaseSaving by remember { mutableStateOf(false) }
    var purchaseSaveError by remember { mutableStateOf<String?>(null) }

    // Report results are computed in Rust: the period state is owned here so
    // each tab keeps its own filter, and the result is refreshed whenever the
    // orders or the period change.
    var transactionsPeriod by rememberSaveable(
        stateSaver = ReportPeriodStateSaver,
    ) { mutableStateOf(ReportPeriodState()) }
    var productsPeriod by rememberSaveable(
        stateSaver = ReportPeriodStateSaver,
    ) { mutableStateOf(ReportPeriodState()) }
    var reportState by remember { mutableStateOf<ReportLoadState>(ReportLoadState.Loading) }
    // Bumped by "Coba lagi" to rerun the read even when nothing else changed.
    var reportRetry by remember { mutableStateOf(0) }
    // Handle of the read in flight. A new filter cancels it so a slow pass on
    // a long period cannot overwrite the newer answer when it finally returns.
    val reportCancel = remember { ReportCancelHandleHolder() }
    val context = LocalContext.current
    var exportOpen by remember { mutableStateOf(false) }
    var exportState by remember { mutableStateOf<ExportSheetState>(ExportSheetState.Idle) }
    var exportCancel by remember { mutableStateOf<TransferCancelHandle?>(null) }
    var exportFormat by remember { mutableStateOf(TransferFormat.Csv) }
    var exportScope by remember { mutableStateOf(TransferExportScope()) }
    var importOpen by remember { mutableStateOf(false) }
    var importState by remember { mutableStateOf<ImportUiState>(ImportUiState.Idle) }
    // The cache copy Rust reads and the session it was opened into; both are
    // released together when the sheet closes or the import ends.
    var importFile by remember { mutableStateOf<File?>(null) }
    var importSession by remember {
        mutableStateOf<id.warung.monitor.feature.order.domain.ImportSession?>(null)
    }
    var importJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val hiddenProductIds = remember(catalog) {
        catalog.orEmpty().filterNot { it.showInReport }.map { it.id }.toSet()
    }
    // One read per tab: Rust opens the database read-only, so Kotlin never
    // sees an order list for the report. `revision` is a single-row aggregate
    // trigger (COUNT + MAX(updated_at)), not the full orders table.
    LaunchedEffect(
        reportRepository,
        reportDbPath,
        revision,
        transactionsPeriod,
        productsPeriod,
        store.timeZone,
        destination,
        hiddenProductIds,
        reportRetry,
    ) {
        if (destination != OrderDestination.Report.name) {
            // Leaving the screen stops the pass so the native reader is not
            // left walking pages in the background.
            reportCancel.cancelCurrent()
            return@LaunchedEffect
        }
        // Stop the previous pass before starting the next one; the engine
        // checks the flag between pages, so at most one page is wasted.
        val handle = reportRepository?.newCancelHandle()
        reportCancel.replace(handle)
        // Keep the last report on screen while the new period is computed:
        // swapping it for Loading made the content blink on every filter tap.
        reportState = reportState.resultOrNull
            ?.let { ReportLoadState.Refreshing(it) }
            ?: ReportLoadState.Loading
        // Both tabs share one database pass per tab; the Transactions filter
        // is applied first because it is the default tab.
        val next = loadReport(
            repository = reportRepository,
            dbPath = reportDbPath,
            transactionsPeriod = transactionsPeriod.toPeriod(store.timeZone.zoneId),
            productsPeriod = productsPeriod.toPeriod(store.timeZone.zoneId),
            hiddenProductIds = hiddenProductIds,
            cancel = handle,
        )
        // A cancelled read is already owned by the newer effect; keep the
        // screen as it is instead of flashing "dibatalkan" or an empty period.
        if (next != ReportLoadState.Cancelled) reportState = next
    }
    // The composable can leave without another effect run (e.g. the whole
    // route is popped), so cancel on dispose as well.
    DisposableEffect(Unit) {
        onDispose { reportCancel.cancelCurrent() }
    }

    // The per-install id lives in DataStore and is read off the main thread.
    // Exports stamp it on the meta line and on rows without `updated_by`, so
    // the conflict rule has a device to break ties with; an empty id here made
    // two phones' rows indistinguishable.
    // Read once: the lambda is recreated on every composition, so keying on it
    // would restart the DataStore read each recomposition.
    var resolvedDeviceId by remember { mutableStateOf("") }
    val currentDeviceId by rememberUpdatedState(deviceId)
    LaunchedEffect(Unit) { resolvedDeviceId = currentDeviceId() }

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

    val purchasesRevision = purchases?.map { it.id to it.updatedAt }.orEmpty()
    LaunchedEffect(
        destination,
        purchaseAnalyticsRepository,
        reportDbPath,
        purchasesPeriod,
        effectiveStore.timeZone,
        purchasesRevision,
        purchaseRetry,
    ) {
        if (destination != OrderDestination.Purchases.name) return@LaunchedEffect
        val analytics = purchaseAnalyticsRepository
        val dbPath = reportDbPath
        if (analytics == null || dbPath == null) {
            purchaseReport = null
            purchaseReportError = "Ringkasan pembelian tidak tersedia"
            return@LaunchedEffect
        }
        purchaseReportError = null
        runCatching {
            analytics.summarizeFromDb(
                dbPath = dbPath,
                period = purchasesPeriod.toPeriod(effectiveStore.timeZone.zoneId),
            )
        }.fold(
            onSuccess = { summary ->
                purchaseReport = summary
                if (summary == null) purchaseReportError = "Ringkasan pembelian tidak tersedia"
            },
            onFailure = { error ->
                purchaseReport = null
                purchaseReportError = error.toUserMessage("Ringkasan pembelian gagal dimuat")
            },
        )
    }
    LaunchedEffect(destination, purchaseRepository) {
        if (destination != OrderDestination.PurchaseForm.name) return@LaunchedEffect
        purchaseSuppliers = runCatching {
            purchaseRepository?.recentSuppliers(20).orEmpty()
        }.getOrDefault(emptyList())
    }
    LaunchedEffect(destination, purchaseFormState) {
        if (
            destination == OrderDestination.PurchaseForm.name &&
            purchaseFormState == null
        ) {
            destination = OrderDestination.Purchases.name
        }
    }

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

    fun openCatalog(from: OrderDestination) {
        catalogReturn = from.name
        destination = OrderDestination.Catalog.name
    }

    fun openPurchases(from: OrderDestination) {
        purchaseReturn = from.name
        destination = OrderDestination.Purchases.name
    }

    fun openNewPurchase() {
        val today = Instant.fromEpochMilliseconds(System.currentTimeMillis())
            .toLocalDateTime(effectiveStore.timeZone.zone)
            .date
        val blank = PurchaseFormState(purchasedDate = today)
        purchaseFormId = null
        purchaseFormState = blank
        purchaseInitialState = blank
        purchaseInitialPurchasedAt = null
        purchaseSaveError = null
        purchaseSaving = false
        destination = OrderDestination.PurchaseForm.name
    }

    fun openSavedPurchase(id: Long) {
        scope.launch {
            val loaded = purchaseRepository?.load(id) ?: return@launch
            val today = Instant.fromEpochMilliseconds(System.currentTimeMillis())
                .toLocalDateTime(effectiveStore.timeZone.zone)
                .date
            val form = purchaseFormStateFor(
                purchase = loaded,
                today = today,
                zone = effectiveStore.timeZone.zone,
            )
            purchaseFormId = id
            purchaseFormState = form
            purchaseInitialState = form
            purchaseInitialPurchasedAt = loaded.purchasedAt
            purchaseSaveError = null
            purchaseSaving = false
            destination = OrderDestination.PurchaseForm.name
        }
    }

    fun exportRequest(formatOverride: TransferFormat = exportFormat): TransferExportRequest? {
        val dbPath = reportDbPath ?: return null
        return TransferExportRequest(
            dbPath = dbPath,
            // The export follows the Transactions tab, the default one.
            period = transactionsPeriod.toPeriod(store.timeZone.zoneId),
            hiddenProductIds = hiddenProductIds,
            format = formatOverride,
            includeLogo = exportScope.full && exportScope.includeLogo,
            includeDeviceSettings =
                exportScope.full && exportScope.includeDeviceSettings,
            includeCameraConfig =
                exportScope.full && exportScope.includeCameraConfig,
            appVersion = appVersion,
            nowMillis = System.currentTimeMillis(),
            deviceId = resolvedDeviceId,
        )
    }

    fun refreshExportPreview() {
        val request = exportRequest() ?: return
        exportState = ExportSheetState.Idle
        scope.launch {
            exportState = runCatching { transferRepository?.previewExport(request) }
                .fold(
                    onSuccess = { ExportSheetState.Ready(it) },
                    onFailure = { ExportSheetState.Failed(it.toUserMessage("Gagal membaca data")) },
                )
        }
    }

    fun releaseImport() {
        importSession?.close()
        importSession = null
        importFile?.delete()
        importFile = null
    }

    // SAF: the cashier picks where the export goes, then Rust streams into it.
    val createExportFile = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(exportFormat.mimeType()),
    ) { uri: Uri? ->
        val request = exportRequest()
        if (uri == null || request == null) return@rememberLauncherForActivityResult
        val repository = transferRepository
        val cancel = repository?.newCancelHandle()
        if (repository == null || cancel == null) {
            exportState = ExportSheetState.Failed("Mesin laporan tidak tersedia")
            return@rememberLauncherForActivityResult
        }
        exportCancel = cancel
        exportState = ExportSheetState.Saving
        scope.launch {
            val result = runCatching {
                val descriptor = context.contentResolver.openFileDescriptor(uri, "wt")
                    ?: error("Lokasi simpan tidak bisa dibuka")
                descriptor.use { pfd ->
                    repository.export(request, pfd.fd.toLong(), cancel)
                        ?: error("Mesin laporan tidak tersedia")
                }
            }
            exportCancel = null
            exportState = result.fold(
                onSuccess = { summary ->
                    ExportSheetState.Saved(
                        fileName = uri.displayName(context) ?: "data",
                        bytes = summary.bytes,
                        lines = summary.lines,
                    )
                },
                onFailure = { error ->
                    if (error is TransferCancelled) {
                        ExportSheetState.Cancelled
                    } else {
                        ExportSheetState.Failed(error.toUserMessage("Gagal menyimpan"))
                    }
                },
            )
        }
    }

    // SAF: the import file is copied to the cache as-is (no parsing), then
    // Rust opens it and decides the format from the content (JSONL backup or
    // sales CSV), never from the extension. The copy is deleted when the
    // sheet closes.
    val openImportFile = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri: Uri? ->
        if (uri == null || transferRepository == null) return@rememberLauncherForActivityResult
        val dbPath = reportDbPath
        importState = ImportUiState.Validating
        scope.launch {
            releaseImport()
            val cacheFile = File(context.cacheDir, "import-${System.nanoTime()}.data")
            val result = runCatching {
                // A picked document is untrusted: stop at the same 2 GiB cap
                // Rust enforces, so a huge or endless provider stream cannot
                // fill the disk before the parser sees it.
                context.contentResolver.openInputStream(uri)?.use { input ->
                    copyImportTo(cacheFile, input)
                } ?: error("File tidak bisa dibaca")
                if (dbPath == null) error("Data warung tidak bisa dibaca")
                val session = transferRepository.openImport(cacheFile.absolutePath)
                    ?: error("Mesin laporan tidak tersedia")
                importFile = cacheFile
                importSession = session
                val preview = transferRepository.preview(
                    session = session,
                    dbPath = dbPath,
                    policy = TransferConflictPolicy.SkipExisting,
                )
                ImportUiState.Preview(
                    fileName = uri.displayName(context) ?: "cadangan",
                    preview = preview,
                )
            }
            importState = result.getOrElse { error ->
                cacheFile.delete()
                ImportUiState.Failed(error.toUserMessage("File tidak bisa dibaca"))
            }
        }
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
                destination = catalogReturn
            OrderDestination.Payments ->
                destination = OrderDestination.Settings.name
            OrderDestination.Purchases ->
                destination = purchaseReturn
            OrderDestination.PurchaseForm ->
                destination = OrderDestination.Purchases.name
            OrderDestination.Report ->
                destination = OrderDestination.Home.name
            OrderDestination.Lan ->
                destination = OrderDestination.Settings.name
            OrderDestination.Home -> Unit
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        Box(modifier = Modifier.weight(1f)) {
            when (OrderDestination.valueOf(destination)) {
                OrderDestination.Home -> HomeOrdersScreen(
                    repository = repository,
                    revision = revision,
                    store = effectiveStore,
                    darkTheme = darkTheme,
                    onOpenOrder = { id -> openSavedOrder(id) },
                    onOpenLogo = { openLogo(OrderDestination.Home) },
                    onOpenPurchases = { openPurchases(OrderDestination.Home) },
                    onOpenReport = { destination = OrderDestination.Report.name },
                )
                OrderDestination.Form -> OrdersScreen(
                    darkTheme = darkTheme,
                    onToggleTheme = onToggleTheme,
                    initialState = formState,
                    initialOrderId = formId,
                    repository = repository,
                    catalog = orderCatalog,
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
                    repository = repository,
                    revision = revision,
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
                    onOpenCatalog = { openCatalog(OrderDestination.Settings) },
                    onOpenPaymentMethods = { destination = OrderDestination.Payments.name },
                    onOpenPurchases = { openPurchases(OrderDestination.Settings) },
                    onOpenBackup = onOpenBackup,
                    onOpenLanTransfer = { destination = OrderDestination.Lan.name },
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
                    onBack = { destination = catalogReturn },
                )
                OrderDestination.Payments -> PaymentMethodsScreen(
                    methods = paymentMethods,
                    darkTheme = darkTheme,
                    onSave = { method -> scope.launch { paymentMethodRepository?.upsert(method) } },
                    onDelete = { id -> scope.launch { paymentMethodRepository?.delete(id) } },
                    onBack = { destination = OrderDestination.Settings.name },
                )
                OrderDestination.Purchases -> PurchasesScreen(
                    purchases = purchases,
                    report = purchaseReport,
                    period = purchasesPeriod,
                    onPeriodChange = { purchasesPeriod = it },
                    reportError = purchaseReportError,
                    loadError = if (purchaseRepository == null) {
                        "Repositori pembelian tidak tersedia"
                    } else {
                        null
                    },
                    timeZone = effectiveStore.timeZone.zone,
                    darkTheme = darkTheme,
                    savedTick = purchaseSavedTick,
                    onBack = { destination = purchaseReturn },
                    onRetry = { purchaseRetry += 1 },
                    onAddPurchase = { openNewPurchase() },
                    onOpenPurchase = { id -> openSavedPurchase(id) },
                )
                OrderDestination.PurchaseForm -> {
                    val form = purchaseFormState
                    if (form != null) {
                        PurchaseFormScreen(
                            state = form,
                            initialState = purchaseInitialState ?: form,
                            initialPurchasedAt = purchaseInitialPurchasedAt,
                            catalog = catalog.orEmpty(),
                            suppliers = purchaseSuppliers,
                            isEditing = purchaseFormId != null,
                            darkTheme = darkTheme,
                            timeZone = effectiveStore.timeZone.zone,
                            saving = purchaseSaving,
                            saveError = purchaseSaveError,
                            onStateChange = { updated ->
                                purchaseFormState = updated
                                purchaseSaveError = null
                            },
                            onBack = { destination = OrderDestination.Purchases.name },
                            onOpenCatalog = {
                                catalogReturn = OrderDestination.PurchaseForm.name
                                destination = OrderDestination.Catalog.name
                            },
                            onSuggestPrice = { productId, unit, supplierKey ->
                                val analytics = purchaseAnalyticsRepository
                                val dbPath = reportDbPath
                                if (analytics == null || dbPath == null) {
                                    null
                                } else {
                                    analytics.suggestPriceFromDb(dbPath, productId, unit, supplierKey)
                                }
                            },
                            onSuggestPrices = { lookups, supplierKey ->
                                val analytics = purchaseAnalyticsRepository
                                val dbPath = reportDbPath
                                if (analytics == null || dbPath == null) {
                                    List(lookups.size) { null }
                                } else {
                                    analytics.suggestPricesFromDb(dbPath, lookups, supplierKey)
                                }
                            },
                            onLoadPriceHistory = { productId, unit ->
                                purchaseRepository?.priceHistory(productId, unit, 8).orEmpty()
                            },
                            onSave = { draft: PurchaseDraft ->
                                purchaseSaving = true
                                purchaseSaveError = null
                                scope.launch {
                                    runCatching {
                                        purchaseRepository?.save(draft, purchaseFormId)
                                            ?: error("Repositori pembelian tidak tersedia")
                                    }.fold(
                                        onSuccess = {
                                            purchaseSaving = false
                                            purchaseSavedTick += 1
                                            purchaseFormState = null
                                            purchaseInitialState = null
                                            purchaseInitialPurchasedAt = null
                                            purchaseFormId = null
                                            destination = OrderDestination.Purchases.name
                                        },
                                        onFailure = { error ->
                                            purchaseSaving = false
                                            purchaseSaveError = error.toUserMessage(
                                                "Pembelian gagal disimpan",
                                            )
                                        },
                                    )
                                }
                            },
                        )
                    }
                }
                OrderDestination.Lan -> LanTransferRoute(
                    repository = transferRepository,
                    dbPath = reportDbPath,
                    exportRequest = { exportRequest() },
                    deviceId = deviceId,
                    storeName = effectiveStore.name,
                    appVersion = appVersion,
                    darkTheme = darkTheme,
                    onBack = { destination = OrderDestination.Settings.name },
                )
                OrderDestination.Report -> ReportScreen(
                    transactions = reportState.resultOrNull?.transactions,
                    products = reportState.resultOrNull?.products,
                    transactionsPeriod = transactionsPeriod,
                    productsPeriod = productsPeriod,
                    catalog = catalog.orEmpty(),
                    zoneId = effectiveStore.timeZone.zoneId,
                    hasAnyOrders = revision.count > 0L,
                    darkTheme = darkTheme,
                    loadState = reportState,
                    onRetry = { reportRetry += 1 },
                    onBack = { destination = OrderDestination.Home.name },
                    onTransactionsPeriodChange = { transactionsPeriod = it },
                    onProductsPeriodChange = { productsPeriod = it },
                    onCatalogVisibilityChange = { id, show ->
                        scope.launch { catalogRepository?.setShowInReport(id, show) }
                    },
                    transfer = if (transferRepository == null) {
                        null
                    } else {
                        ReportTransferHost(
                            exportOpen = exportOpen,
                            exportState = exportState,
                            exportFormat = exportFormat,
                            exportScope = exportScope,
                            importOpen = importOpen,
                            importState = importState,
                            onOpenExport = {
                                exportOpen = true
                                exportState = ExportSheetState.Idle
                                refreshExportPreview()
                            },
                            onOpenImport = {
                                importOpen = true
                                importState = ImportUiState.Idle
                            },
                            onDismissExport = {
                                if (exportState !is ExportSheetState.Saving) {
                                    exportOpen = false
                                    exportCancel = null
                                }
                            },
                            onDismissImport = {
                                if (importState !is ImportUiState.Importing) {
                                    importOpen = false
                                    importState = ImportUiState.Idle
                                    releaseImport()
                                }
                            },
                            onExportFormatChange = { format ->
                                exportFormat = format
                                refreshExportPreview()
                            },
                            onExportScopeChange = { updated ->
                                exportScope = updated
                                refreshExportPreview()
                            },
                            onPickExportLocation = {
                                createExportFile.launch(defaultExportName(exportFormat))
                            },
                            onCancelExport = { exportCancel?.cancel() },
                            onPickImportFile = {
                                importState = ImportUiState.Picking
                                openImportFile.launch(arrayOf("*/*"))
                            },
                            onImportPolicyChange = { policy ->
                                val current = importState
                                val dbPath = reportDbPath
                                if (current is ImportUiState.Preview && dbPath != null) {
                                    val session = importSession
                                    // Keep the preview on screen and only mark
                                    // the policy busy: swapping the whole
                                    // content for a spinner made it blink.
                                    importState = current.copy(
                                        policy = policy,
                                        policyBusy = true,
                                    )
                                    scope.launch {
                                        val preview = session?.let {
                                            runCatching {
                                                transferRepository.preview(it, dbPath, policy)
                                            }
                                        }
                                        importState = preview?.fold(
                                            onSuccess = { counts ->
                                                current.copy(
                                                    preview = counts,
                                                    policy = policy,
                                                    policyBusy = false,
                                                )
                                            },
                                            onFailure = { error ->
                                                ImportUiState.Failed(
                                                    error.toUserMessage("File tidak bisa dibaca"),
                                                )
                                            },
                                        ) ?: current.copy(policy = policy, policyBusy = false)
                                    }
                                }
                            },
                            onImportConfirmTextChange = { text ->
                                val current = importState
                                if (current is ImportUiState.Preview) {
                                    importState = current.copy(confirmText = text)
                                }
                            },
                            onStartImport = {
                                val current = importState
                                val session = importSession
                                if (current is ImportUiState.Preview && session != null) {
                                    val planned = current.preview.counts.insert +
                                        current.preview.counts.update
                                    importState = ImportUiState.Importing(
                                        written = 0,
                                        lastLine = 0,
                                        insert = 0,
                                        replace = 0,
                                        planned = planned,
                                    )
                                    importJob = scope.launch {
                                        try {
                                            val outcome = transferRepository.import(
                                                session = session,
                                                singleTransaction =
                                                    current.policy ==
                                                        TransferConflictPolicy.ReplaceAll,
                                                onProgress = { progress ->
                                                    importState = ImportUiState.Importing(
                                                        written = progress.written,
                                                        lastLine = progress.lastLine,
                                                        insert = progress.summary.insert,
                                                        replace = progress.summary.update,
                                                        planned = planned,
                                                    )
                                                },
                                            )
                                            importState = when (outcome) {
                                                is id.warung.monitor.feature.order.data.ImportOutcome.Finished ->
                                                    ImportUiState.Done(outcome.summary)
                                                is id.warung.monitor.feature.order.data.ImportOutcome.Cancelled ->
                                                    ImportUiState.Cancelled(outcome.summary)
                                            }
                                            // Imported rows often carry older dates (a
                                            // spreadsheet of past months), which the default
                                            // "Hari ini" filter would hide. Jump to the range
                                            // that actually contains them.
                                            val importedPeriod = current.preview
                                                .orderDateRange(store.timeZone.zoneId)
                                                ?: ReportPeriodState(preset = ReportPreset.Month)
                                            transactionsPeriod = importedPeriod
                                            productsPeriod = importedPeriod
                                        } catch (cancelled: CancellationException) {
                                            // "Ganti semua" rolled back: nothing was kept.
                                            importState = ImportUiState.Cancelled(
                                                TransferSummary(),
                                            )
                                        } catch (error: ImportWriteFailure) {
                                            importState = ImportUiState.Failed(
                                                message = "Gagal menulis data, batch terakhir " +
                                                    "dibatalkan",
                                                partial = error.summary,
                                            )
                                        } catch (error: Exception) {
                                            importState = ImportUiState.Failed(
                                                error.toUserMessage("Import gagal"),
                                            )
                                        }
                                        releaseImport()
                                    }
                                }
                            },
                            onCancelImport = {
                                importJob?.cancel()
                            },
                        )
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
            current != OrderDestination.Purchases &&
            current != OrderDestination.PurchaseForm &&
            current != OrderDestination.Report &&
            current != OrderDestination.Lan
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

/**
 * Period filter covering every order in the imported file, judged in the
 * store zone so dates match what the report screen displays. Null when the
 * file carries no dated order.
 */
private fun TransferPreview.orderDateRange(zoneId: String): ReportPeriodState? {
    val first = firstOrderAt ?: return null
    val last = lastOrderAt ?: return null
    val zone = TimeZone.of(zoneId)
    return ReportPeriodState(
        preset = ReportPreset.Range,
        start = Instant.fromEpochMilliseconds(first).toLocalDateTime(zone).date,
        end = Instant.fromEpochMilliseconds(last).toLocalDateTime(zone).date,
    )
}

/**
 * Human file name of a SAF document.
 *
 * `lastPathSegment` returns provider ids such as `msf:1000000085` for some
 * providers, so the openable display name is read instead.
 */
private fun Uri.displayName(context: android.content.Context): String? {
    val name = runCatching {
        context.contentResolver.query(this, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                if (index >= 0 && cursor.moveToFirst()) cursor.getString(index) else null
            }
    }.getOrNull()
    return name ?: lastPathSegment?.substringAfterLast('/')
}
