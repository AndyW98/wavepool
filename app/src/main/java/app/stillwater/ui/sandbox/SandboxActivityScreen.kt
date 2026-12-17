package app.stillwater.ui.sandbox

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.DeleteSweep
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import app.stillwater.ai.sandbox.ActivityActor
import app.stillwater.ai.sandbox.ActivityKind
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.SandboxActivityEntity
import app.stillwater.ai.sandbox.SandboxActivityLog
import app.stillwater.ai.sandbox.SandboxActivityLog.Companion.OWNER_COPY_TO_LIBRARY
import app.stillwater.ai.sandbox.SandboxActivityLog.Companion.OWNER_COPY_TO_SANDBOX
import app.stillwater.ai.sandbox.SandboxActivityLog.Companion.OWNER_DELETE
import app.stillwater.ai.sandbox.SandboxActivityLog.Companion.PYTHON
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.EmptyState
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** What a sandbox's Activity screen shows: its name (null once deleted) and its log, newest first. */
internal data class SandboxActivityState(val name: String?, val entries: List<SandboxActivityEntity>, val loading: Boolean = false)

/** One sandbox's activity log (#20), with "Clear activity". */
internal class SandboxActivityViewModel(
    private val log: SandboxActivityLog,
    sandboxes: Sandboxes,
    val sandboxId: String,
) : ViewModel() {
    val state: StateFlow<SandboxActivityState> = combine(sandboxes.observe(sandboxId), log.observe(sandboxId)) { sandbox, entries ->
        SandboxActivityState(sandbox?.name, entries)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SandboxActivityState(null, emptyList(), loading = true))

    fun clear() { viewModelScope.launch { log.clear(sandboxId) } }
}

/** A sandbox's activity log: what the assistant read, wrote, ran and fetched there, and what you did by hand. */
@Composable
internal fun SandboxActivityScreen(sandboxId: String, onBack: () -> Unit) {
    val c = appContainer()
    val vm: SandboxActivityViewModel = viewModel(key = "sandbox-activity-$sandboxId") {
        SandboxActivityViewModel(c.sandboxActivity, c.sandboxes, sandboxId)
    }
    val state by vm.state.collectAsStateWithLifecycle()
    SandboxActivityContent(state, onBack, onClear = vm::clear)
}

@Composable
internal fun SandboxActivityContent(
    state: SandboxActivityState,
    onBack: () -> Unit,
    onClear: () -> Unit,
    zone: ZoneId = ZoneId.systemDefault(),
    today: LocalDate = LocalDate.now(zone),
) {
    var confirming by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxSize().background(Sw.Content)) {
        Header(
            title = "Activity",
            subtitle = buildString {
                append(state.name ?: "Sandbox")
                if (!state.loading) append(" · ${entriesLabel(state.entries.size)}")
            },
            onBack = onBack,
            actions = {
                if (state.entries.isNotEmpty()) {
                    IconButton(onClick = { confirming = true }) { Icon(Icons.Rounded.DeleteSweep, "Clear activity", tint = Sw.TextDim) }
                }
            },
        )
        when {
            state.loading -> Unit
            state.entries.isEmpty() -> EmptyState(
                Icons.Rounded.History, "No activity yet",
                "What the assistant reads, writes, runs and fetches in this sandbox shows up here, " +
                    "with what you delete or copy by hand. Each sandbox keeps the last " +
                    "${"%,d".format(SandboxActivityLog.KEEP_ENTRIES)} entries from the last ${SandboxActivityLog.KEEP_DAYS} days.",
            )
            else -> LazyColumn(
                Modifier.fillMaxSize().testTag("sandbox-activity"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            ) {
                groupByDay(state.entries, zone).forEach { (day, entries) ->
                    item(key = "day-$day") {
                        Text(
                            dayLabel(day, today), style = MaterialTheme.typography.labelLarge, color = Sw.TextMuted,
                            modifier = Modifier.padding(top = 12.dp, bottom = 4.dp),
                        )
                    }
                    items(entries, key = { it.id }) { ActivityRow(it, zone) }
                }
            }
        }
    }
    if (confirming) {
        AlertDialog(
            onDismissRequest = { confirming = false },
            containerColor = Sw.Sidebar,
            title = { Text("Clear activity?") },
            text = {
                Text(
                    "This deletes this sandbox's activity log. Its files and chats stay. This can't be undone.",
                    style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim,
                )
            },
            confirmButton = {
                TextButton(onClick = { confirming = false; onClear() }) { Text("Clear", color = Sw.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun ActivityRow(entry: SandboxActivityEntity, zone: ZoneId) {
    val icon = when (entry.kind) {
        ActivityKind.TOOL -> Icons.Rounded.Build
        ActivityKind.NETWORK -> Icons.Rounded.Public
        ActivityKind.PYTHON_RUN -> Icons.Rounded.Code
        ActivityKind.FILE -> Icons.Rounded.Person
        ActivityKind.DOWNLOAD -> Icons.Rounded.Download
    }
    val outcomeColor: Color = when (entry.outcome) {
        ActivityOutcome.DONE -> Sw.TextMuted
        ActivityOutcome.REFUSED, ActivityOutcome.DENIED -> Sw.Warning
        ActivityOutcome.FAILED -> Sw.Danger
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, null, tint = Sw.TextMuted, modifier = Modifier.padding(top = 2.dp).size(18.dp))
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(
                "${timeOf(entry.at, zone)} · ${actorLabel(entry.actor)} · ${actionLabel(entry)}",
                style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            detailLine(entry)?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            Text(
                outcomeLine(entry), style = MaterialTheme.typography.bodySmall, color = outcomeColor,
                maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Groups [entries] (newest first) by local day, keeping their order. */
internal fun groupByDay(entries: List<SandboxActivityEntity>, zone: ZoneId): List<Pair<LocalDate, List<SandboxActivityEntity>>> =
    entries.groupBy { Instant.ofEpochMilli(it.at).atZone(zone).toLocalDate() }.toList()

internal fun dayLabel(day: LocalDate, today: LocalDate): String = when (day) {
    today -> "Today"
    today.minusDays(1) -> "Yesterday"
    else -> day.format(DateTimeFormatter.ofPattern(if (day.year == today.year) "EEE d MMM" else "EEE d MMM yyyy", Locale.getDefault()))
}

private fun timeOf(at: Long, zone: ZoneId): String =
    Instant.ofEpochMilli(at).atZone(zone).toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm"))

internal fun entriesLabel(count: Int) = if (count == 1) "1 entry" else "${"%,d".format(count)} entries"

internal fun actorLabel(actor: ActivityActor) = when (actor) {
    ActivityActor.ASSISTANT -> "Assistant"
    ActivityActor.OWNER -> "You"
}

/** The row's headline action, such as "write_sandbox_file", "GET request" or "Deleted". */
internal fun actionLabel(entry: SandboxActivityEntity): String = when (entry.kind) {
    ActivityKind.TOOL -> entry.action
    ActivityKind.NETWORK -> "${entry.action} request"
    ActivityKind.PYTHON_RUN -> if (entry.action == PYTHON) "Python run" else entry.action
    ActivityKind.DOWNLOAD -> "Browser download"
    ActivityKind.FILE -> when (entry.action) {
        OWNER_DELETE -> "Deleted"
        OWNER_COPY_TO_LIBRARY -> "Copied to library"
        OWNER_COPY_TO_SANDBOX -> "Copied from library"
        else -> entry.action
    }
}

/** The arguments line; a Python run shows its duration and changed files. */
internal fun detailLine(entry: SandboxActivityEntity): String? = when (entry.kind) {
    ActivityKind.PYTHON_RUN -> buildString {
        entry.durationMs?.let { append(durationLabel(it)) }
        entry.filesChanged?.let {
            if (isNotEmpty()) append(" · ")
            append(if (it == 1) "1 file changed" else "$it files changed")
        }
    }.ifEmpty { null }
    else -> entry.summary.ifBlank { null }
}

internal fun durationLabel(ms: Long): String = when {
    ms < 1_000 -> "$ms ms"
    ms < 60_000 -> "%.1f s".format(ms / 1000.0)
    else -> "${ms / 60_000} min ${(ms % 60_000) / 1000} s"
}

internal fun outcomeLine(entry: SandboxActivityEntity): String {
    val label = when (entry.outcome) {
        ActivityOutcome.DONE -> "Done"
        ActivityOutcome.REFUSED -> "Refused by sandbox"
        ActivityOutcome.DENIED -> "Denied by you"
        ActivityOutcome.FAILED -> "Failed"
    }
    return if (entry.result.isBlank()) label else "$label · ${entry.result}"
}
