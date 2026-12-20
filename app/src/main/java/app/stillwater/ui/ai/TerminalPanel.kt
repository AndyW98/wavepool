package app.stillwater.ui.ai

import android.content.ClipData
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.terminal.TerminalAccess
import app.stillwater.ai.terminal.TerminalInfo
import app.stillwater.ai.terminal.TerminalKey
import app.stillwater.ai.terminal.TerminalScreenModel
import app.stillwater.ai.terminal.TerminalSession
import app.stillwater.ai.terminal.TerminalState
import app.stillwater.ai.terminal.TerminalTarget
import app.stillwater.ai.terminal.Terminals
import app.stillwater.ai.terminal.terminalStatusLabel
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

internal const val TERMINAL_PANEL_TAG = "terminal-panel"
internal const val TERMINAL_OUTPUT_TAG = "terminal-output"
internal const val TERMINAL_INPUT_TAG = "terminal-input"

/**
 * The owner's terminal panel (#105). It is standalone so #91 can mount it in Code mode or the header's Tools menu.
 *
 * Opening is deliberate (**Start terminal**); the shell is the owner's own, independent of the assistant's harnesses
 * and approvals, and runs on this phone in the sandbox folder (or the chosen worktree). A host with no shell backend
 * (remote or Termux) shows a clear refusal instead of running locally. No assistant tool can open or drive it.
 */
@Composable
internal fun TerminalPanel(
    terminals: Terminals,
    target: TerminalTarget,
    sandboxName: String,
    modifier: Modifier = Modifier,
    /** The chat whose terminal this is, or null for the owner's own terminal in the sandbox. */
    chatId: String? = null,
    /** Closes the panel itself when mounted in a sheet or tab; null hides the Close button. */
    onClose: (() -> Unit)? = null,
) {
    val key = TerminalKey.of(target.sandboxId, chatId)
    val sessionMap by terminals.sessions.collectAsStateWithLifecycle()
    val session = sessionMap[key]
    var loaded by remember(target) { mutableStateOf<TerminalInfo?>(null) }
    LaunchedEffect(target) { loaded = terminals.describe(target) }
    val info = session?.info ?: loaded
    val scope = rememberCoroutineScope()

    Surface(
        modifier = modifier.fillMaxWidth().testTag(TERMINAL_PANEL_TAG),
        color = Sw.Card,
        contentColor = Sw.Text,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, Sw.Hairline),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "Terminal",
                        style = MaterialTheme.typography.titleMedium,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (info != null) {
                        val shownSandbox = sandboxName.ifBlank { info.sandboxName }
                        Text(
                            "Host: ${info.hostName} · Sandbox: $shownSandbox · Folder: ${info.cwd}",
                            style = MaterialTheme.typography.bodySmall,
                            color = Sw.TextDim,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (onClose != null) TextButton(onClick = onClose) { Text("Close") }
            }
            if (info == null) {
                Text("Checking this sandbox…", style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                return@Column
            }
            Text(TerminalAccess.NOTICE, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
            Text(
                "Connection: built into Wave Pool on this phone (no remote connection) · " +
                    "Permissions: ${info.permission.summary()}",
                style = MaterialTheme.typography.bodySmall,
                color = Sw.TextDim,
            )
            if (!info.supported || info.refusal != null) {
                Text(
                    info.refusal ?: TerminalAccess.unsupported(info.hostName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Sw.Warning,
                )
                if (!TerminalAccess.supportsHost(info.target.hostId)) {
                    Text(TerminalAccess.NO_REMOTE, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                }
                return@Column
            }
            if (session == null) {
                StartTerminal(info) { scope.launch { terminals.open(target, chatId) } }
                return@Column
            }
            TerminalSessionBody(
                session, info,
                onStop = { terminals.close(key) },
                onNewSession = { scope.launch { terminals.open(target, chatId) } },
            )
        }
    }
}

@Composable
private fun StartTerminal(info: TerminalInfo, onStart: () -> Unit) {
    Text(TerminalAccess.LOCAL_NOTE, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
    Text(
        "Folder: ${info.cwd} · ${info.permission.summary()}",
        style = MaterialTheme.typography.bodySmall,
        color = Sw.TextDim,
    )
    Text(
        "A plain shell with no prompt, colours or Ctrl-C yet. Stop session ends it.",
        style = MaterialTheme.typography.bodySmall,
        color = Sw.TextMuted,
    )
    Button(onClick = onStart) { Text("Start terminal") }
}

@Composable
private fun TerminalSessionBody(
    session: TerminalSession,
    info: TerminalInfo,
    onStop: () -> Unit,
    onNewSession: () -> Unit,
) {
    val output by session.output.collectAsStateWithLifecycle()
    val state by session.state.collectAsStateWithLifecycle()
    var model by remember(session) { mutableStateOf(TerminalScreenModel()) }
    LaunchedEffect(output) { model = model.onOutput(output) }
    val scroll = rememberScrollState()
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val active = state.active

    LaunchedEffect(model.transcript.size, model.transcript.lastOrNull()) {
        withFrameNanos { }
        scroll.scrollTo(Int.MAX_VALUE)
    }

    val send = {
        val submission = model.submit()
        if (submission != null) {
            model = submission.model
            scope.launch { session.write(submission.command + "\n") }
        }
    }

    Text(
        terminalStatusLabel(state, info.hostName, info.cwd),
        style = MaterialTheme.typography.labelMedium,
        color = if (state is TerminalState.Failed || state is TerminalState.Unsupported) Sw.Warning else Sw.TextDim,
    )
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TextButton(
            enabled = model.hasContent,
            onClick = {
                val text = model.copyText()
                scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Terminal output", text))) }
            },
        ) { Text("Copy") }
        TextButton(enabled = model.hasContent, onClick = { model = model.clear() }) { Text("Clear") }
        Spacer(Modifier.weight(1f))
        if (!active) {
            TextButton(onClick = onNewSession) { Text("New session") }
        }
        TextButton(onClick = onStop) {
            Icon(Icons.Rounded.Close, contentDescription = null, Modifier.size(18.dp))
            Text("Stop session")
        }
    }

    BoxWithConstraints(
        Modifier.fillMaxWidth().heightIn(max = 360.dp).testTag(TERMINAL_OUTPUT_TAG),
    ) {
        // No PTY yet: report an approximate grid so the model can show the no-op note, and keep the output bounded.
        val cols = (maxWidth.value / 8f).toInt().coerceAtLeast(20)
        val rows = (maxHeight.value / 18f).toInt().coerceAtLeast(4)
        LaunchedEffect(cols, rows, session) { model = model.resize(cols, rows) }

        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 360.dp),
            color = Sw.Sidebar,
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, Sw.Hairline),
        ) {
            Box(Modifier.padding(10.dp)) {
                if (model.transcript.isEmpty()) {
                    Text(
                        if (active) "No output yet. Type a command and press Enter." else "No output.",
                        style = MaterialTheme.typography.bodySmall,
                        color = Sw.TextMuted,
                    )
                } else {
                    SelectionContainer {
                        Column(Modifier.verticalScroll(scroll)) {
                            if (model.droppedLines > 0) {
                                Text(
                                    "Earlier output was dropped (${model.droppedLines} " +
                                        "${if (model.droppedLines == 1) "line" else "lines"}).",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = Sw.TextMuted,
                                )
                            }
                            Text(
                                model.copyText(),
                                style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
                                color = Sw.Text,
                            )
                            model.resizeNote?.let {
                                Text(it, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
                            }
                        }
                    }
                }
            }
        }
    }

    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        IconButton(enabled = model.history.isNotEmpty(), onClick = { model = model.historyUp() }) {
            Icon(Icons.Rounded.KeyboardArrowUp, contentDescription = "Previous command")
        }
        IconButton(enabled = model.historyCursor != null, onClick = { model = model.historyDown() }) {
            Icon(Icons.Rounded.KeyboardArrowDown, contentDescription = "Next command")
        }
        OutlinedTextField(
            value = model.input,
            onValueChange = { model = model.onInput(it) },
            modifier = Modifier.weight(1f).testTag(TERMINAL_INPUT_TAG),
            enabled = active,
            singleLine = true,
            placeholder = { Text("Command", color = Sw.TextMuted) },
            textStyle = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { send() }),
        )
        Button(enabled = active && model.input.isNotBlank(), onClick = { send() }) { Text("Run") }
    }
    if (!active) {
        Text(
            "This shell has ended. Stop session removes it; New session starts a fresh one in the same folder.",
            style = MaterialTheme.typography.bodySmall,
            color = Sw.TextDim,
        )
    }
}
