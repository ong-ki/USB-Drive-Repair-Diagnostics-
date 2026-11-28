package com.usbrepair.diagnostics.ui.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.usbrepair.diagnostics.ui.theme.Spacing

/** Debug-only picker for mock states. A sheet (not a dropdown) so the list never runs under the system bars. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MockScenarioSheet(
    scenarios: List<MockScenario>,
    current: String?,
    onPick: (Int) -> Unit,
    onExit: () -> Unit,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    ) {
        Column(Modifier.navigationBarsPadding()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 20.dp, end = Spacing.sm),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Preview with mock data", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Shows the UI in a fixed state. Buttons do nothing.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (current != null) TextButton(onClick = onExit) { Text("Exit preview") }
            }
            LazyColumn(Modifier.padding(top = Spacing.sm)) {
                itemsIndexed(scenarios) { i, s ->
                    val selected = s.name == current
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp)
                            .padding(horizontal = 12.dp)
                            .background(
                                if (selected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
                                RoundedCornerShape(12.dp),
                            )
                            .clickable { onPick(i) }
                            .padding(horizontal = Spacing.sm + 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(s.name, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                        Text(
                            s.tab.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}
