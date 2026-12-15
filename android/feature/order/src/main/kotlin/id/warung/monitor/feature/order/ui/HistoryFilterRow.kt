package id.warung.monitor.feature.order.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import id.warung.monitor.feature.order.domain.HistoryFilter

/**
 * One chip per [HistoryFilter], selected by [selected].
 *
 * Shared by Home and the history screen so both offer the same ranges and
 * test tags. The tags are `history-filter-<enum name>`. The row scrolls
 * horizontally instead of wrapping: on a narrow screen the last chip stays on
 * the same line and is reached by swiping, so the list below never gets pushed
 * down by a second chip row.
 */
@Composable
fun HistoryFilterRow(
    selected: HistoryFilter,
    onSelect: (HistoryFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp, vertical = 4.dp)
            .testTag("history-filter-row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HistoryFilter.entries.forEach { option ->
            FilterChip(
                selected = selected == option,
                onClick = { onSelect(option) },
                label = { Text(option.label) },
                modifier = Modifier.testTag("history-filter-${option.name}"),
            )
        }
    }
}
