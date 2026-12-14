package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import id.warung.monitor.core.database.OrderWithItems
import id.warung.monitor.feature.order.data.OrderRepository
import id.warung.monitor.feature.order.domain.CreateOrderUiState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

private sealed interface OrderDestination {
    data object Form : OrderDestination
    data object History : OrderDestination
}

/**
 * Entry point for the order feature: the form and the saved-order history
 * share one repository. Opening a saved order replaces the form state with
 * the stored one, keeping its id so save updates instead of duplicating.
 */
@Composable
fun OrderRoute(
    repository: OrderRepository? = null,
    darkTheme: Boolean = true,
    onToggleTheme: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var destination by rememberSaveable { mutableStateOf("form") }
    var history by remember { mutableStateOf<List<OrderWithItems>>(emptyList()) }
    var formState by remember { mutableStateOf(CreateOrderUiState()) }
    var formId by remember { mutableStateOf<Long?>(null) }
    val scope = rememberCoroutineScope()

    when (destination) {
        "history" -> OrderHistoryScreen(
            orders = history,
            darkTheme = darkTheme,
            onBack = { destination = "form" },
            onOpen = { id ->
                scope.launch {
                    val loaded = repository?.load(id)
                    if (loaded != null) {
                        formId = loaded.first
                        formState = loaded.second
                    }
                    destination = "form"
                }
            },
            onDelete = { id ->
                scope.launch {
                    repository?.delete(id)
                    history = history.filterNot { it.order.id == id }
                }
            },
            modifier = modifier,
        )
        else -> OrdersScreen(
            darkTheme = darkTheme,
            onToggleTheme = onToggleTheme,
            initialState = formState,
            initialOrderId = formId,
            repository = repository,
            onOpenHistory = repository?.let {
                {
                    scope.launch {
                        history = it.observeAll().first()
                        destination = "history"
                    }
                }
            },
            modifier = modifier,
        )
    }
}
