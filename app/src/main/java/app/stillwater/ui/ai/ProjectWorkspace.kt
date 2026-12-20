package app.stillwater.ui.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.stillwater.ai.agent.ChatSession
import app.stillwater.ai.browser.BrowserSession
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.settings
import app.stillwater.ui.browser.BrowserPane
import app.stillwater.ui.components.SwMenu
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.sandbox.SandboxFolderScreen
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.awaitCancellation

internal data class ProjectNavigation(
    val openText: (sandboxId: String, path: String) -> Unit,
    val openActivity: (sandboxId: String) -> Unit,
    val openLibrary: () -> Unit,
    val openDownloads: () -> Unit,
    val showMessage: (String) -> Unit,
)

internal data class ChatWorkspaceBrowser(
    val session: BrowserSession,
    val requested: Boolean,
    val onHide: () -> Unit,
)

@Composable
internal fun Modifier.workspaceSwipe(reveal: Boolean, enabled: Boolean = true, onSwipe: () -> Unit): Modifier {
    val action by rememberUpdatedState(onSwipe)
    return if (!enabled) this else pointerInput(reveal) {
        val threshold = 48.dp.toPx()
        var travel = 0f
        detectVerticalDragGestures(
            onDragStart = { travel = 0f },
            onVerticalDrag = { _, delta -> travel += delta },
            onDragEnd = { if ((if (reveal) travel else -travel) >= threshold) action() },
        )
    }
}

@Composable
internal fun ProjectWorkspace(
    chat: AiChatEntity,
    session: ChatSession,
    sandbox: SandboxEntity?,
    navigation: ProjectNavigation,
    browser: ChatWorkspaceBrowser,
    browserTab: Boolean,
    onTab: (browser: Boolean) -> Unit,
    onStartBrowser: () -> Unit,
    onRestoreChat: () -> Unit,
    modifier: Modifier,
) {
    val task by session.task.collectAsStateWithLifecycle()
    val page by browser.session.active.collectAsStateWithLifecycle()
    val pageSandbox by browser.session.sandbox.collectAsStateWithLifecycle()
    val request by browser.session.visibilityRequests.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activePage = page.takeIf { sandbox != null && pageSandbox?.id == sandbox.id }
    var path by rememberSaveable(chat.id) { mutableStateOf("") }
    var scopes by remember { mutableStateOf(false) }
    val upFolder = { path = path.substringBeforeLast('/', "") }
    BackHandler(enabled = !browserTab && path.isNotEmpty(), onBack = upFolder)
    LaunchedEffect(browser.session, activePage, browserTab, request, lifecycle) {
        if (browserTab && activePage != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            withFrameNanos { }
            browser.session.present(request)
            try {
                awaitCancellation()
            } finally {
                browser.session.hide()
            }
        }
    }

    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WorkspaceTab("Files", !browserTab) { onTab(false) }
            WorkspaceTab("Browser", browserTab) { onTab(true) }
            if (!browserTab) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                    TextButton(onClick = { scopes = true }) { Text("File scope") }
                    SwMenu(expanded = scopes, onDismissRequest = { scopes = false }) {
                        SwMenuItem("Sandbox files", onClick = { scopes = false; path = "" })
                        SwMenuItem("Library and peers", onClick = { scopes = false; navigation.openLibrary() })
                        SwMenuItem("Downloads", onClick = { scopes = false; navigation.openDownloads() })
                    }
                }
            }
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when {
                browserTab && activePage != null ->
                    BrowserPane(activePage, browser.session, onHide = onRestoreChat)
                browserTab -> {
                    val refusal = when {
                        sandbox == null -> "This chat’s sandbox is unavailable."
                        !browser.session.supported() -> "This device cannot open the sandbox browser."
                        else -> SandboxPolicy.ownerBrowserRefusal(sandbox.name, sandbox.settings)
                    }
                    if (refusal != null) Text(refusal, Modifier.padding(12.dp), color = Sw.TextDim)
                    else TextButton(onClick = onStartBrowser) { Text("Open sandbox browser") }
                }
                sandbox == null -> Text("This chat’s sandbox is unavailable.", color = Sw.TextDim)
                else -> Column {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            path.ifEmpty { "Sandbox files" },
                            Modifier.weight(1f), style = MaterialTheme.typography.titleSmall,
                        )
                        if (path.isNotEmpty()) TextButton(onClick = upFolder) { Text("Up one folder") }
                        TextButton(onClick = { navigation.openActivity(sandbox.id) }) { Text("Activity") }
                    }
                    SandboxFolderScreen(
                        sandboxId = sandbox.id,
                        path = path,
                        onBack = upFolder,
                        onOpenFolder = { path = it },
                        onOpenText = { navigation.openText(sandbox.id, it) },
                        onMessage = navigation.showMessage,
                        showHeader = false,
                        refreshKey = task?.steps,
                    )
                }
            }
        }

        Surface(
            modifier = Modifier.fillMaxWidth().heightIn(min = 64.dp)
                .workspaceSwipe(reveal = false, onSwipe = onRestoreChat),
            color = Sw.Sidebar,
        ) {
            Row(Modifier.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(chat.title, style = MaterialTheme.typography.titleSmall, maxLines = 1)
                    task?.takeIf { it.active }?.let {
                        Text(taskHeadline(it), style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                    }
                }
                TextButton(onClick = onRestoreChat) {
                    Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = null)
                    Text("Restore chat")
                }
            }
        }
    }
}

@Composable
private fun WorkspaceTab(label: String, selected: Boolean, onSelect: () -> Unit) {
    val action = if (selected) null else onSelect
    TextButton(onClick = { action?.invoke() }, enabled = action != null) {
        Text(label, color = if (selected) Sw.Accent else Sw.Text)
    }
}
