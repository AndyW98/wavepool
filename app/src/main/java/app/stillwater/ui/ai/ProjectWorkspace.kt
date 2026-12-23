package app.stillwater.ui.ai

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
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
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ai.sandbox.settings
import app.stillwater.ai.terminal.TerminalAccess
import app.stillwater.ai.terminal.TerminalTarget
import app.stillwater.ui.appContainer
import app.stillwater.ui.browser.BrowserPane
import app.stillwater.ui.components.SwMenu
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.components.SwSegmented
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

/**
 * #91: the chat's workspace, shown beneath the chat when it is revealed (Iteration 11's sheet) or when the
 * workspace's Restore chat bar is swiped up. It has two modes over the same chat:
 *
 * - **Standard** ([WorkspaceMode.STANDARD]): Files and Browser, as in Iteration 11.
 * - **Code** ([WorkspaceMode.CODE]): Files (the same sandbox folder), Changes (#104), Tasks (#84 worktrees) and
 *   Terminal (#105, owner-operated).
 *
 * The mode and Code tab are remembered per chat in saveable state (inside the chat's `SaveableStateProvider`), so
 * hiding the workspace, rotating or switching chats keeps them; nothing here creates or switches a `ChatSession`,
 * and the draft, history, task and pending approval stay on the same chat. Only the shown panels change.
 */
@Composable
internal fun ProjectWorkspace(
    chat: AiChatEntity,
    session: ChatSession,
    sandbox: SandboxEntity?,
    vm: ChatViewModel,
    navigation: ProjectNavigation,
    browser: ChatWorkspaceBrowser,
    browserTab: Boolean,
    onTab: (browser: Boolean) -> Unit,
    onStartBrowser: () -> Unit,
    onRestoreChat: () -> Unit,
    /** #105/#91: a non-zero request opens Code mode on the Terminal tab (from the chat header's Open terminal). */
    openTerminalRequest: Int = 0,
    onOpenTerminalRequestHandled: () -> Unit = {},
    /** #158: a non-zero request returns to Standard mode (the one with the Browser tab) from the chat header's globe. */
    openBrowserRequest: Int = 0,
    onOpenBrowserRequestHandled: () -> Unit = {},
    modifier: Modifier,
) {
    val container = appContainer()
    val task by session.task.collectAsStateWithLifecycle()
    val page by browser.session.active.collectAsStateWithLifecycle()
    val pageSandbox by browser.session.sandbox.collectAsStateWithLifecycle()
    val request by browser.session.visibilityRequests.collectAsStateWithLifecycle()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activePage = page.takeIf { sandbox != null && pageSandbox?.id == sandbox.id }
    var path by rememberSaveable(chat.id) { mutableStateOf("") }
    var scopes by remember { mutableStateOf(false) }
    // #91: per-chat mode and Code tab, saved with the workspace (the provider is keyed by the chat). Standard's
    // tab stays driven by ChatContents' browser tab list so its existing open/hide behaviour is unchanged.
    var modeName by rememberSaveable(chat.id) { mutableStateOf(WorkspaceMode.STANDARD.name) }
    val mode = WorkspaceMode.fromName(modeName)
    var codeTabName by rememberSaveable(chat.id) { mutableStateOf(defaultTab(WorkspaceMode.CODE).name) }
    val codeTab = tabFor(WorkspaceMode.CODE, WorkspaceTab.fromName(codeTabName))
    val standardTab = standardTabFor(browserTab)
    val showingBrowser = mode == WorkspaceMode.STANDARD && standardTab == WorkspaceTab.BROWSER
    LaunchedEffect(openBrowserRequest) {
        if (openBrowserRequest > 0) {
            modeName = WorkspaceMode.STANDARD.name
            onOpenBrowserRequestHandled()
        }
    }
    LaunchedEffect(openTerminalRequest) {
        if (openTerminalRequest > 0) {
            modeName = WorkspaceMode.CODE.name
            codeTabName = WorkspaceTab.TERMINAL.name
            onOpenTerminalRequestHandled()
        }
    }
    val upFolder = { path = path.substringBeforeLast('/', "") }
    BackHandler(enabled = !showingBrowser && path.isNotEmpty(), onBack = upFolder)
    // The sandbox page is only presented while Standard's Browser tab is showing (never in Code mode); leaving
    // the tab or mode hides it, and returning re-presents the same page.
    LaunchedEffect(browser.session, activePage, showingBrowser, request, lifecycle) {
        if (showingBrowser && activePage != null) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            withFrameNanos { }
            browser.session.present(request)
            try {
                awaitCancellation()
            } finally {
                browser.session.hide()
            }
        }
    }

    val chats by vm.chats.collectAsStateWithLifecycle(emptyList())
    val hosts by remember(vm) { vm.hostList }.collectAsStateWithLifecycle(emptyList())
    val liveTasks by vm.liveTasks.collectAsStateWithLifecycle()
    val preparing by vm.preparing.collectAsStateWithLifecycle()
    val worktreeMessage by vm.worktreeMessage.collectAsStateWithLifecycle()
    val worktreeRecord by remember(vm, chat.id) { vm.worktreeFor(chat.id) }.collectAsStateWithLifecycle(null)
    val worktreeSandboxId = sandbox?.id ?: chat.sandboxId ?: Sandboxes.DEFAULT_ID
    val worktreeRecords by remember(vm, worktreeSandboxId) { vm.worktreesFor(worktreeSandboxId) }
        .collectAsStateWithLifecycle(emptyList())
    val latestGitSetUp by vm.gitSetUp.collectAsStateWithLifecycle()
    // Another sandbox's result isn't this one's.
    val gitSetUp = latestGitSetUp.takeIf { it.sandboxId == sandbox?.id } ?: GitSetUpState(version = latestGitSetUp.version)
    var gitSupport by remember(chat.id, worktreeSandboxId) { mutableStateOf(GitSupport(true)) }
    val runsOnHostId = chat.executionHostId ?: sandbox?.executionHostId
    val runsOnHost = runsOnHostId != null && runsOnHostId != TerminalAccess.BUILT_IN_HOST_ID
    LaunchedEffect(mode, codeTab, chat.id, sandbox?.id, runsOnHostId, gitSetUp.version) {
        val needed = codeTab == WorkspaceTab.TASKS || (codeTab == WorkspaceTab.CHANGES && runsOnHost)
        if (mode == WorkspaceMode.CODE && needed && sandbox != null) {
            gitSupport = try {
                vm.gitSupport(chat.id, sandbox.id)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                GitSupport(false)
            }
        }
    }
    LaunchedEffect(codeTab, chat.id, worktreeRecord?.state) {
        if (codeTab == WorkspaceTab.TASKS && worktreeRecord?.state == app.stillwater.ai.worktree.WorktreeState.ACTIVE) {
            vm.refreshWorktree(chat.id)
        }
    }

    Column(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SwSegmented(
                options = WorkspaceMode.entries,
                selected = mode,
                onSelect = { modeName = it.name },
                label = { it.label },
                modifier = Modifier.testTag(WORKSPACE_MODE_TAG),
                contentDescription = "Workspace mode",
            )
            Row(
                Modifier.weight(1f).horizontalScroll(rememberScrollState()),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                tabsFor(mode).forEach { tab ->
                    val isSelected = when (mode) {
                        WorkspaceMode.STANDARD -> tab == standardTab
                        WorkspaceMode.CODE -> tab == codeTab
                    }
                    WorkspaceTabButton(
                        label = tab.label,
                        selected = isSelected,
                        modifier = Modifier.testTag("workspace-tab-${tab.name.lowercase()}"),
                    ) {
                        when (mode) {
                            WorkspaceMode.STANDARD -> onTab(tab == WorkspaceTab.BROWSER)
                            WorkspaceMode.CODE -> codeTabName = tab.name
                        }
                    }
                }
            }
            if (mode == WorkspaceMode.STANDARD && standardTab == WorkspaceTab.FILES) {
                Box(contentAlignment = Alignment.CenterEnd) {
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
            when (mode) {
                WorkspaceMode.STANDARD -> when {
                    standardTab == WorkspaceTab.BROWSER && activePage != null ->
                        BrowserPane(activePage, browser.session, onHide = onRestoreChat)
                    standardTab == WorkspaceTab.BROWSER -> {
                        val refusal = when {
                            sandbox == null -> "This chat’s sandbox is unavailable."
                            !browser.session.supported() -> "This device cannot open the sandbox browser."
                            else -> SandboxPolicy.ownerBrowserRefusal(sandbox.name, sandbox.settings)
                        }
                        if (refusal != null) Text(refusal, Modifier.padding(12.dp), color = Sw.TextDim)
                        else TextButton(onClick = onStartBrowser) { Text("Open sandbox browser") }
                    }
                    sandbox == null -> Text(
                        "This chat’s sandbox is unavailable.",
                        Modifier.padding(12.dp), color = Sw.TextDim,
                    )
                    else -> SandboxFiles(
                        sandbox = sandbox,
                        path = path,
                        upFolder = upFolder,
                        onOpenFolder = { path = it },
                        navigation = navigation,
                        refreshKey = task?.steps,
                        worktreeNote = null,
                    )
                }
                WorkspaceMode.CODE -> when (codeTab) {
                    WorkspaceTab.FILES, WorkspaceTab.BROWSER -> if (sandbox == null) {
                        Text("This chat’s sandbox is unavailable.", Modifier.padding(12.dp), color = Sw.TextDim)
                    } else {
                        SandboxFiles(
                            sandbox = sandbox,
                            path = path,
                            upFolder = upFolder,
                            onOpenFolder = { path = it },
                            navigation = navigation,
                            refreshKey = task?.steps,
                            worktreeNote = worktreeScopeLabel(worktreeRecord),
                        )
                    }
                    WorkspaceTab.CHANGES -> if (sandbox == null) {
                        Text("This chat’s sandbox is unavailable.", Modifier.padding(12.dp), color = Sw.TextDim)
                    } else {
                        Column(Modifier.fillMaxSize()) {
                            GitSetUpOffer(gitSupport, gitSetUp, onSetUp = { vm.setUpGit(chat.id, sandbox.id) })
                            ChangedFilesPanel(
                                chatId = chat.id,
                                sandboxId = sandbox.id,
                                refreshKey = Triple(task?.steps, runsOnHostId, gitSetUp.version),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                        }
                    }
                    WorkspaceTab.TASKS -> {
                        val busy = preparing == chat.id || task?.active == true
                        val state = worktreesUiState(
                            chatId = chat.id,
                            chats = chats,
                            records = worktreeRecords,
                            tasks = liveTasks,
                            message = worktreeMessage,
                            busy = busy,
                            supported = gitSupport.supported,
                            unsupportedReason = gitSupport.reason,
                        )
                        Column(Modifier.fillMaxSize()) {
                            if (sandbox != null) {
                                GitSetUpOffer(gitSupport, gitSetUp, onSetUp = { vm.setUpGit(chat.id, sandbox.id) })
                            }
                            WorktreesPanel(
                                state = state,
                                actions = WorktreesActions(
                                    onRefresh = { vm.refreshWorktree(it) },
                                    onNewParallelTask = { vm.newParallelTask(it) },
                                    onMerge = { vm.mergeWorktree(it) },
                                    onRemove = { vm.removeWorktree(it) },
                                    onOpenChat = { id -> vm.select(id) },
                                ),
                                modifier = Modifier.weight(1f).fillMaxWidth(),
                            )
                        }
                    }
                    WorkspaceTab.TERMINAL -> {
                        val terminals = vm.terminals
                        when {
                            terminals == null -> Text(
                                "The terminal isn’t available in this build.",
                                Modifier.padding(12.dp), color = Sw.TextDim,
                            )
                            sandbox == null -> Text(
                                "This chat’s sandbox is unavailable.",
                                Modifier.padding(12.dp), color = Sw.TextDim,
                            )
                            else -> {
                                val sandboxDir = remember(sandbox) { container.sandboxes.folderOf(sandbox) }
                                val workingDir = remember(worktreeRecord, sandboxDir) {
                                    worktreeFolder(worktreeRecord, sandboxDir)
                                }
                                // The chat's own host override wins over the sandbox's target (#153): Termux and
                                // paired computers get a shell there; a removed host gets a clear refusal, never this phone.
                                val targetHostId = chat.executionHostId ?: sandbox.executionHostId
                                    ?: TerminalAccess.BUILT_IN_HOST_ID
                                val targetHostName = if (targetHostId == TerminalAccess.BUILT_IN_HOST_ID) {
                                    TerminalAccess.BUILT_IN_HOST_NAME
                                } else {
                                    hosts.firstOrNull { it.id == targetHostId }?.name ?: "Removed host"
                                }
                                // Scrolls as a whole because the panel's own output box is separately capped and
                                // scrolled; the shell session itself lives in `Terminals` and survives tab switches.
                                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                                    TerminalPanel(
                                        terminals = terminals,
                                        target = TerminalTarget(
                                            hostId = targetHostId,
                                            hostName = targetHostName,
                                            hostKind = hosts.firstOrNull { it.id == targetHostId }?.kind?.let { kind ->
                                                runCatching { app.stillwater.ai.harness.HostKind.valueOf(kind) }.getOrNull()
                                            },
                                            sandboxId = sandbox.id,
                                            workingDir = workingDir,
                                            hostWorktree = worktreeRecord?.takeIf {
                                                it.hostId == targetHostId && it.state == app.stillwater.ai.worktree.WorktreeState.ACTIVE
                                            }?.path,
                                            label = sandbox.name,
                                        ),
                                        sandboxName = sandbox.name,
                                        modifier = Modifier.fillMaxWidth(),
                                        chatId = chat.id,
                                        onClose = null,
                                    )
                                }
                            }
                        }
                    }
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

/**
 * The sandbox folder in the shared file browser (#151), the same component as the library and the file manager's
 * sandbox screen; shared by Standard's Files and Code's Files. Breadcrumbs and system Back move between folders.
 */
@Composable
private fun SandboxFiles(
    sandbox: SandboxEntity,
    path: String,
    upFolder: () -> Unit,
    onOpenFolder: (String) -> Unit,
    navigation: ProjectNavigation,
    refreshKey: Any?,
    worktreeNote: String?,
) {
    SandboxFolderScreen(
        sandboxId = sandbox.id,
        path = path,
        onBack = upFolder,
        onOpenFolder = onOpenFolder,
        onOpenText = { navigation.openText(sandbox.id, it) },
        onMessage = navigation.showMessage,
        onOpenActivity = { navigation.openActivity(sandbox.id) },
        showBack = false,
        refreshKey = refreshKey,
        scope = worktreeNote,
        initialName = sandbox.name,
    )
}

@Composable
private fun WorkspaceTabButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onSelect: () -> Unit,
) {
    val action = if (selected) null else onSelect
    TextButton(
        onClick = { action?.invoke() },
        enabled = action != null,
        modifier = modifier.semantics { this.selected = selected },
    ) {
        Text(label, color = if (selected) Sw.Accent else Sw.Text)
    }
}
