package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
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
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import id.warung.monitor.feature.order.domain.StoreSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch

/**
 * Screens of the order feature; `Form` and `History` are opened from Home,
 * and `Logo` from the Home avatar or the logo row in Settings.
 */
private enum class OrderDestination { Home, Form, History, Settings, Logo }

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
 */
@Composable
fun OrderRoute(
    repository: OrderRepository? = null,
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
    val scope = rememberCoroutineScope()

    // Settings edits are debounced: every keystroke, switch or zone change
    // restarts the timer, and one upsert runs after the cashier pauses. The
    // pending draft is shown immediately, so a late Room emission never
    // overwrites what is still being typed. Leaving the screen flushes it.
    val autosave = remember(repository) {
        StoreSettingsAutosave(scope) { updated -> repository?.saveStoreSettings(updated) }
    }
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
                )
                OrderDestination.Form -> OrdersScreen(
                    darkTheme = darkTheme,
                    onToggleTheme = onToggleTheme,
                    initialState = formState,
                    initialOrderId = formId,
                    repository = repository,
                    storeSettings = effectiveStore,
                    onBack = { destination = OrderDestination.Home.name },
                    onOpenHistory = repository?.let {
                        { destination = OrderDestination.History.name }
                    },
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
                    darkTheme = darkTheme,
                    onToggleTheme = onToggleTheme,
                    onChange = autosave::submit,
                    onOpenLogo = { openLogo(OrderDestination.Settings) },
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
            }
        }
        // The order form is a focused screen: its own top bar and bottom action
        // bar carry the actions, so the shell navigation is hidden there.
        if (OrderDestination.valueOf(destination) != OrderDestination.Form) {
            OrderBottomBar(
                colors = if (darkTheme) DarkOrderColors else LightOrderColors,
                selected = when (OrderDestination.valueOf(destination)) {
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
