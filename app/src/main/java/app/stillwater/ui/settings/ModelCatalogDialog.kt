package app.stillwater.ui.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.unit.dp
import app.stillwater.ai.provider.AiModel
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.theme.Sw

internal fun filterModelCatalog(models: List<AiModel>, query: String): List<AiModel> {
    val terms = query.trim().split(Regex("\\s+")).filter(String::isNotEmpty)
    if (terms.isEmpty()) return models
    return models.filter { model ->
        terms.all { model.name.contains(it, ignoreCase = true) || model.id.contains(it, ignoreCase = true) }
    }
}

@Composable
internal fun ModelCatalogDialog(
    models: List<AiModel>,
    selectedModelId: String,
    loading: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSelect: (AiModel) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val options = remember(models, query) { filterModelCatalog(models, query) }
    var keyboardRow by remember(options) { mutableIntStateOf(-1) }
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(query) { list.scrollToItem(0) }
    LaunchedEffect(keyboardRow) {
        if (keyboardRow >= 0 && list.layoutInfo.visibleItemsInfo.none { it.index == keyboardRow }) {
            list.scrollToItem(keyboardRow)
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Choose a model") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    query,
                    { query = it },
                    Modifier.fillMaxWidth().focusRequester(focus).onPreviewKeyEvent { event ->
                        if (event.type != KeyEventType.KeyDown || options.isEmpty()) return@onPreviewKeyEvent false
                        when (event.key) {
                            Key.DirectionDown -> { keyboardRow = (keyboardRow + 1).coerceAtMost(options.lastIndex); true }
                            Key.DirectionUp -> { keyboardRow = (keyboardRow - 1).coerceAtLeast(0); true }
                            Key.Enter, Key.NumPadEnter -> {
                                options.getOrNull(keyboardRow)?.let(onSelect)
                                keyboardRow >= 0
                            }
                            else -> false
                        }
                    },
                    singleLine = true,
                    label = { Text("Search models") },
                )
                when {
                    loading -> Text("Loading models…", color = Sw.TextDim)
                    error != null -> Text(error, color = Sw.Danger)
                    models.isEmpty() -> Text("No models listed", color = Sw.TextDim)
                    options.isEmpty() -> Text("No matching models", color = Sw.TextDim)
                    else -> LazyColumn(Modifier.fillMaxWidth().heightIn(max = 300.dp), state = list) {
                        itemsIndexed(options, key = { _, model -> model.id }) { index, model ->
                            SwMenuItem(
                                text = model.name,
                                supporting = model.id.takeUnless { it == model.name },
                                selected = model.id == selectedModelId,
                                modifier = if (index == keyboardRow) Modifier.background(Sw.Elevated) else Modifier,
                                onClick = { onSelect(model) },
                            )
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Sw.Sidebar,
    )
}
