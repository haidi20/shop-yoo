package id.warung.monitor.feature.order.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import id.warung.monitor.feature.order.domain.StoreSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Idle time before an edited store setting is written to Room. */
const val StoreSettingsSaveDebounceMs: Long = 400

/**
 * Debounced upsert for the single `store_settings` row.
 *
 * Every [submit] replaces [pending] and restarts the timer, so typing a name
 * or flipping two switches in a row produces one database write instead of
 * one per change. [flush] writes the pending value immediately when the
 * Setting screen is left, and [cancel] drops it after the row was deleted.
 */
class StoreSettingsAutosave(
    private val scope: CoroutineScope,
    private val debounceMillis: Long = StoreSettingsSaveDebounceMs,
    private val save: suspend (StoreSettings) -> Unit,
) {
    /** Newest edit not yet written, observed by the UI for an instant preview. */
    var pending: StoreSettings? by mutableStateOf(null)
        private set

    private var job: Job? = null

    fun submit(value: StoreSettings) {
        pending = value
        job?.cancel()
        job = scope.launch {
            delay(debounceMillis)
            save(value)
            pending = null
        }
    }

    fun flush() {
        val value = pending ?: return
        job?.cancel()
        pending = null
        scope.launch { save(value) }
    }

    fun cancel() {
        job?.cancel()
        pending = null
    }
}
