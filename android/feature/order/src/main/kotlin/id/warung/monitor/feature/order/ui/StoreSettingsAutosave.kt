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
 * [pending] is kept after the write until [onStoreEmitted] sees the same
 * value back from Room: clearing it earlier would briefly show the stale row
 * and move the text cursor mid-typing.
 *
 * [textDrafts] holds the text the cashier typed in each field, keyed by the
 * field tag. The screen shows these drafts while they exist, so a Room
 * emission can never rewrite a field being edited; the draft is dropped only
 * when the same text comes back from Room.
 */
class StoreSettingsAutosave(
    private val scope: CoroutineScope,
    private val debounceMillis: Long = StoreSettingsSaveDebounceMs,
    private val save: suspend (StoreSettings) -> Unit,
) {
    /** Newest edit not yet confirmed by Room, observed by the UI as a preview. */
    var pending: StoreSettings? by mutableStateOf(null)
        private set

    /** Text typed per field, shown instead of the saved value until echoed. */
    var textDrafts: Map<String, String> by mutableStateOf(emptyMap())
        private set

    private var job: Job? = null

    /**
     * Records what the cashier typed in the field [tag]. The draft is kept
     * even after the debounce writes it, until Room emits the same value.
     */
    fun submitText(tag: String, value: StoreSettings, text: String) {
        textDrafts = textDrafts + (tag to text)
        submit(value)
    }

    /** Value a text field shows: the draft while typing, else the saved one. */
    fun shownText(tag: String, saved: String): String = textDrafts[tag] ?: saved

    fun submit(value: StoreSettings) {
        pending = value
        job?.cancel()
        job = scope.launch {
            delay(debounceMillis)
            save(value)
        }
    }

    /**
     * Drops the draft once Room emits the value that was written. An older
     * emission, or one that arrives while newer text is being typed, is
     * ignored so the field never jumps back to a previous snapshot.
     */
    fun onStoreEmitted(value: StoreSettings) {
        if (pending == value) pending = null
        if (textDrafts.isEmpty()) return
        textDrafts = textDrafts.filterNot { (tag, text) -> value.textField(tag) == text }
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
        textDrafts = emptyMap()
    }
}

/** Saved text behind a field tag; tags mirror the test tags of the screen. */
internal fun StoreSettings.textField(tag: String): String? = when (tag) {
    "settings-name" -> name
    "settings-phone" -> phone
    "settings-tiktok" -> tiktok
    else -> null
}
