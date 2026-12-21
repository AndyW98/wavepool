package app.stillwater.ui.ai

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.ArrowDownward
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.Fullscreen
import androidx.compose.material.icons.rounded.FullscreenExit
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.automirrored.rounded.LastPage
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.createSavedStateHandle
import app.stillwater.ai.agent.AiContext
import app.stillwater.ai.agent.ChatExport
import app.stillwater.ai.agent.ChatSession
import app.stillwater.ai.agent.Decision
import app.stillwater.ai.agent.MessageDetails
import app.stillwater.ai.agent.PendingApproval
import app.stillwater.ai.sandbox.settings
import app.stillwater.ai.agent.estimateContextTokens
import app.stillwater.ai.browser.BrowserActions
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.data.AiMessageEntity
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.sandbox.OnDeviceOnly
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.source.SourceId
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SwMenu
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.components.SwSelect
import app.stillwater.ui.settings.SandboxSettingsDialog
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

@Composable
internal fun ChatAction(onClick: () -> Unit) {
    IconButton(onClick = onClick) { Icon(Icons.Rounded.AutoAwesome, contentDescription = "AI assistant") }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChatPanel(
    target: ChatTarget?,
    modifier: Modifier,
    docked: Boolean,
    focused: Boolean,
    /** Full-screen ⇄ companion; null on the chat home, which is always full screen (#89). */
    onFocus: (() -> Unit)?,
    /** Closes (or collapses) the companion chat; null on the chat home, which back leaves instead. */
    onDismiss: (() -> Unit)?,
    browserSupported: Boolean,
    /** Opens the browser in a sandbox's profile (#25): the chat's `sandboxId`, null for Default. */
    onOpenBrowser: (sandboxId: String?) -> Unit,
    onOpenSettings: () -> Unit = {},
    projectNavigation: ProjectNavigation? = null,
    workspaceBrowser: ChatWorkspaceBrowser? = null,
    workspaceRestoreRequest: Int = 0,
    onWorkspaceVisible: (Boolean) -> Unit = {},
    /**
     * #137: the chat home's sandbox sidebar, over the chat on phones (hidden until opened) or docked beside it; null
     * for the companion chat beside a file, which keeps its **Chats** list.
     */
    sidebar: SidebarPlacement? = null,
    /**
     * #149: the app's one navigation rail, drawn beside the session list in the phone's overlay sidebar. Docked, the
     * shell draws the rail itself (left of the whole screen), so it's not repeated here.
     */
    rail: (@Composable () -> Unit)? = null,
    /** Whether the overlay sidebar is open: the shell keeps it, so it survives rotation, folding and other screens. */
    sidebarOpen: Boolean = false,
    onSidebarOpenChange: (Boolean) -> Unit = {},
    /** Naming a new sandbox in the session panel (the rail's +); the shell keeps it. */
    creatingSandbox: Boolean = false,
    onCreatingSandboxChange: (Boolean) -> Unit = {},
    /** The chat home's navigation (#89), at the end of the header. */
    actions: @Composable RowScope.() -> Unit = {},
) {
    val container = appContainer()
    val vm = rememberChatViewModel()
    LaunchedEffect(vm) {
        vm.prepareSandboxes()
        vm.selectRecent()
    }
    // An on-device model stays loaded only while the chat is open and the app is in the foreground.
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val model = container.localChatModel
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> model.keep()
                Lifecycle.Event.ON_STOP -> model.releaseSoon()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            model.releaseSoon()
        }
    }

    val openBrowser: ((String?) -> Unit)? = onOpenBrowser.takeIf { browserSupported }
    val corner = app.stillwater.ui.shell.PanelCorner
    val home = onFocus == null && onDismiss == null
    val shape = if (home) RoundedCornerShape(0.dp)
        else RoundedCornerShape(topStart = if (focused) 0.dp else corner, topEnd = if (!focused && !docked) corner else 0.dp)
    // #137: hidden by default on phones; Back on the chat opens it, and Back with it open leaves (it's the root).
    val overlay = sidebar == SidebarPlacement.OVERLAY
    BackHandler(enabled = overlay && !sidebarOpen) { onSidebarOpenChange(true) }
    val openChatId = vm.selected.collectAsStateWithLifecycle().value?.chatId
    val chatColumn: @Composable (Modifier) -> Unit = { columnModifier ->
        Surface(color = Sw.Card, contentColor = Sw.Text, modifier = columnModifier, shape = shape) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                ChatContents(
                    vm, target, onDismiss, Modifier.widthIn(max = 780.dp).fillMaxSize(),
                    openBrowser, docked && !focused, focused, onFocus, onOpenSettings, projectNavigation,
                    onOpenSidebar = if (overlay) { { onSidebarOpenChange(true) } } else null,
                    showChats = sidebar == null,
                    workspaceBrowser = workspaceBrowser,
                    workspaceRestoreRequest = workspaceRestoreRequest,
                    onWorkspaceVisible = onWorkspaceVisible,
                    actions = actions,
                )
            }
        }
    }
    when (sidebar) {
        null -> chatColumn(modifier)
        SidebarPlacement.DOCKED -> Row(modifier) {
            SandboxSidebar(
                vm, openChatId, sidebar, onChatOpened = {}, rail = null,
                creating = creatingSandbox, onCreatingChange = onCreatingSandboxChange,
            )
            chatColumn(Modifier.weight(1f).fillMaxHeight())
        }
        SidebarPlacement.OVERLAY -> Box(modifier) {
            // The chat stays composed under the sidebar, so its draft, scroll and running reply carry on.
            chatColumn(
                Modifier.fillMaxSize().then(if (sidebarOpen) Modifier.semantics { hideFromAccessibility() } else Modifier),
            )
            SidebarDrawer(sidebarOpen, onClose = { onSidebarOpenChange(false) }) { drawerModifier ->
                SandboxSidebar(
                    vm, openChatId, sidebar, onChatOpened = { onSidebarOpenChange(false) },
                    rail = rail, creating = creatingSandbox, onCreatingChange = onCreatingSandboxChange,
                    modifier = drawerModifier,
                )
            }
        }
    }
}

/**
 * The chat's view model, shared by the chat panel and the app's sidebar (#149): both ask the same owner for the same
 * class, so they get one instance (the sidebar's sandbox selection is the chat's).
 */
@Composable
internal fun rememberChatViewModel(): ChatViewModel {
    val container = appContainer()
    return viewModel {
        ChatViewModel(container.db.ai(), container.aiSettings, container.aiClient, container.aiAgent,
            sandboxFor = container.sandboxes::settingsForChat,
            sandboxes = container.sandboxes,
            activityLog = container.sandboxActivity,
            drafts = createSavedStateHandle(),
            status = container.assistantStatus,
            sessions = container.chatSessions,
            sessionScope = container.chatSessionScope,
            resolveTarget = container.executionHosts::resolve,
            harnessSessions = container.db.harness(),
            executionHosts = container.executionHosts,
            worktrees = container.worktrees,
            // #91: Code mode's Terminal tab mounts `TerminalPanel` with these owner-operated shells (#105).
            terminals = container.terminals,
            collectionTitle = { id ->
                container.localLibrary.get(id)?.takeIf { it.status == app.stillwater.core.model.IngestStatus.READY }?.title
            },
        ) { open ->
            if (open == null) "" else {
                val item = container.sources.source(open.source)?.file(open.fileId)?.first()
                val tags = if (open.source == SourceId.ThisDevice) container.localLibrary.tagsFor(open.fileId).first()
                    else emptyList()
                val device = if (open.source == SourceId.ThisDevice) "This device"
                    else container.sources.entries.first().firstOrNull { it.id == open.source }?.name ?: "Another device"
                AiContext.describe(item, tags, device)
            }
        }
    }
}

@Composable
private fun ChatContents(
    vm: ChatViewModel, target: ChatTarget?, onDismiss: (() -> Unit)?, modifier: Modifier,
    onOpenBrowser: ((sandboxId: String?) -> Unit)?, docked: Boolean, focused: Boolean, onFocus: (() -> Unit)?, onOpenSettings: () -> Unit,
    projectNavigation: ProjectNavigation?,
    /** #137: opens the sandbox sidebar (the header's leading button); null where the sidebar is docked or absent. */
    onOpenSidebar: (() -> Unit)?,
    /** The global **Chats** list: only where there's no sandbox sidebar (the companion chat beside a file). */
    showChats: Boolean,
    workspaceBrowser: ChatWorkspaceBrowser?,
    workspaceRestoreRequest: Int,
    onWorkspaceVisible: (Boolean) -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    val chats by vm.chats.collectAsStateWithLifecycle(emptyList())
    val session by vm.selected.collectAsStateWithLifecycle()
    val connections by vm.connections.collectAsStateWithLifecycle(emptyList())
    var history by remember { mutableStateOf(false) }
    var options by remember { mutableStateOf(false) }
    val selected = session
    val chat = chats.firstOrNull { it.id == selected?.chatId }
    val sandboxes by vm.sandboxList.collectAsStateWithLifecycle(emptyList())
    // #24: in an on-device-only sandbox the chat shows (and uses) only an on-device connection.
    val currentSandbox = chat?.let { chatSandbox(it, sandboxes) }
    val onDeviceOnly = currentSandbox?.onDeviceOnly == true
    val sandboxConnection = connections.firstOrNull {
        it.id == currentSandbox?.defaultConnectionId && OnDeviceOnly.allows(onDeviceOnly, it)
    } ?: connections.firstOrNull { it.isDefault }
    val inheritedConnection = OnDeviceOnly.connectionFor(sandboxConnection, connections, onDeviceOnly)
    val connection = connections.firstOrNull {
        it.id == chat?.connectionId && OnDeviceOnly.allows(onDeviceOnly, it)
    } ?: inheritedConnection
    val chatState = rememberSaveableStateHolder()
    var openWorkspaces by rememberSaveable { mutableStateOf(emptyList<String>()) }
    var browserTabs by rememberSaveable { mutableStateOf(emptyList<String>()) }
    // #105/#91: header chat options can open the workspace directly on Code mode's Terminal tab.
    var terminalRequestChatId by rememberSaveable { mutableStateOf<String?>(null) }
    var terminalRequestNonce by rememberSaveable { mutableStateOf(0) }
    val chatId = chat?.id
    val canOpenWorkspace = projectNavigation != null && workspaceBrowser != null && chatId != null
    val showProject = canOpenWorkspace && chatId in openWorkspaces
    val browserTab = chatId in browserTabs
    val activeBrowserSandbox = workspaceBrowser?.session?.sandbox?.collectAsStateWithLifecycle()?.value
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val keyboard = androidx.compose.ui.platform.LocalSoftwareKeyboardController.current
    val markWorkspaceOpen = {
        if (chatId != null && chatId !in openWorkspaces) {
            focusManager.clearFocus()
            keyboard?.hide()
            openWorkspaces = openWorkspaces + chatId
        }
    }
    val restoreChat = {
        if (chatId != null) openWorkspaces = openWorkspaces - chatId
        workspaceBrowser?.onHide?.invoke()
        Unit
    }
    val selectWorkspaceTab: (Boolean) -> Unit = { browser ->
        if (chatId != null) {
            if (browser) {
                if (chatId !in browserTabs) browserTabs = browserTabs + chatId
                if (currentSandbox != null && activeBrowserSandbox?.id != currentSandbox.id) {
                    onOpenBrowser?.invoke(currentSandbox.id)
                }
            } else {
                browserTabs = browserTabs - chatId
                workspaceBrowser?.onHide?.invoke()
            }
        }
    }
    val revealWorkspace = {
        markWorkspaceOpen()
        if (browserTab && currentSandbox != null && activeBrowserSandbox?.id != currentSandbox.id) {
            onOpenBrowser?.invoke(currentSandbox.id)
        }
    }
    val imeOpen = WindowInsets.ime.getBottom(
        androidx.compose.ui.platform.LocalDensity.current,
    ) > 0
    LaunchedEffect(workspaceBrowser?.requested, activeBrowserSandbox?.id, chatId, imeOpen) {
        if (canOpenWorkspace && workspaceBrowser.requested && !imeOpen &&
            currentSandbox != null && activeBrowserSandbox?.id == currentSandbox.id
        ) {
            markWorkspaceOpen()
            if (chatId !in browserTabs) browserTabs = browserTabs + chatId
        }
    }
    var handledRestoreRequest by rememberSaveable { mutableStateOf(workspaceRestoreRequest) }
    LaunchedEffect(workspaceRestoreRequest) {
        if (handledRestoreRequest != workspaceRestoreRequest) {
            handledRestoreRequest = workspaceRestoreRequest
            restoreChat()
        }
    }
    val visibleCallback by androidx.compose.runtime.rememberUpdatedState(onWorkspaceVisible)
    DisposableEffect(showProject) {
        visibleCallback(showProject)
        onDispose { if (showProject) visibleCallback(false) }
    }
    BackHandler(enabled = showProject, onBack = restoreChat)

    val compactHeader = !showProject && chat != null && selected != null && !showChats
    Column(modifier.padding(horizontal = if (compactHeader) 12.dp else 18.dp, vertical = if (compactHeader) 4.dp else 12.dp)) {
        if (!compactHeader && !showProject) Row(
            Modifier.workspaceSwipe(reveal = true, enabled = canOpenWorkspace && !showProject, onSwipe = revealWorkspace),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onOpenSidebar != null) {
                ChatIconTooltip(SANDBOXES) {
                    IconButton(onClick = onOpenSidebar, modifier = Modifier.offset(x = (-12).dp)) {
                        Icon(Icons.Outlined.Menu, SANDBOXES, tint = Sw.TextDim)
                    }
                }
            }
            Text("Assistant", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
            if (showChats) TextButton(onClick = { history = true }) { Text("Chats") }
            if (onFocus != null) {
                val focusLabel = if (focused) "Return to companion chat" else "Full-screen chat"
                ChatIconTooltip(focusLabel) {
                    IconButton(onClick = onFocus) {
                        Icon(if (focused) Icons.Rounded.FullscreenExit else Icons.Rounded.Fullscreen, focusLabel)
                    }
                }
            }
            Box {
                IconButton(onClick = { options = true }) {
                    Icon(Icons.Rounded.MoreVert, "Assistant options", tint = Sw.TextDim)
                }
                SwMenu(expanded = options, onDismissRequest = { options = false }) {
                    // #26: the sandbox the browser would open in; with its Network off the browser can't open.
                    // A chat whose sandbox was removed (#136) has no browser of its own: the last selected one opens.
                    val browserSandboxId = currentSandbox?.id ?: vm.lastSandboxId()
                    val browserBox = sandboxes.firstOrNull { it.id == (browserSandboxId ?: Sandboxes.DEFAULT_ID) }
                        ?: sandboxes.firstOrNull { it.id == Sandboxes.DEFAULT_ID }
                    val networkRefusal = browserBox?.let { SandboxPolicy.ownerBrowserRefusal(it.name, it.settings) }
                    SwMenuItem(
                        "Open browser",
                        supporting = if (onOpenBrowser == null) BrowserActions.UNSUPPORTED else networkRefusal,
                        enabled = onOpenBrowser != null && networkRefusal == null,
                        onClick = { options = false; onOpenBrowser?.invoke(browserSandboxId) },
                    )
                }
            }
            if (onDismiss != null) {
                IconButton(onClick = onDismiss) {
                    Icon(if (docked) Icons.AutoMirrored.Rounded.LastPage else Icons.Rounded.Close,
                        if (docked) "Collapse assistant sidebar" else "Close assistant", tint = Sw.TextDim)
                }
            }
            actions()
        }
        if (canOpenWorkspace && !showProject && !compactHeader) {
            TextButton(onClick = revealWorkspace) { Text("Files and browser") }
        }
        if (!compactHeader && !showProject) HorizontalDivider(color = Sw.Hairline.copy(alpha = .6f))
        if (selected != null && chat != null) {
            val projectStateKey = "project-${chat.id}"
            if (showProject) {
                chatState.SaveableStateProvider(projectStateKey) {
                    ProjectWorkspace(
                        chat, selected, currentSandbox, vm,
                        checkNotNull(projectNavigation), checkNotNull(workspaceBrowser),
                        browserTab, selectWorkspaceTab, onStartBrowser = { selectWorkspaceTab(true) },
                        onRestoreChat = restoreChat,
                        openTerminalRequest = if (terminalRequestChatId == chat.id) terminalRequestNonce else 0,
                        onOpenTerminalRequestHandled = {
                            if (terminalRequestChatId == chat.id) terminalRequestChatId = null
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            } else chatState.SaveableStateProvider(chat.id) {
                ChatConversation(
                    vm, selected, chat, connections, connection, inheritedConnection, onDeviceOnly, target,
                    Modifier.weight(1f), onOpenSettings,
                    fullScreen = focused, compactHeader = compactHeader,
                    onOpenSidebar = onOpenSidebar, onRevealWorkspace = revealWorkspace.takeIf { canOpenWorkspace },
                    onOpenTerminal = if (canOpenWorkspace && chatId != null) {
                        {
                            markWorkspaceOpen()
                            terminalRequestChatId = chatId
                            terminalRequestNonce++
                        }
                    } else null,
                ) {
                    chatState.removeState(chat.id)
                    chatState.removeState(projectStateKey)
                    openWorkspaces = openWorkspaces - chat.id
                    browserTabs = browserTabs - chat.id
                }
            }
        } else {
            Column(
                Modifier.fillMaxWidth().weight(1f).padding(top = 32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (chats.isEmpty()) {
                    Text("Ask about your library, notes and files.", style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim)
                }
                TextButton(onClick = { vm.newChat() }) { Text("New chat") }
            }
        }
    }
    if (history) ChatHistoryDialog(vm, chat?.id, onDismiss = { history = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChatConversation(
    vm: ChatViewModel,
    session: ChatSession,
    chat: AiChatEntity,
    connections: List<AiConnectionEntity>,
    connection: AiConnectionEntity?,
    inheritedConnection: AiConnectionEntity?,
    /** The chat's sandbox allows only the on-device model (#24): cloud connections can't be picked. */
    onDeviceOnly: Boolean,
    target: ChatTarget?,
    modifier: Modifier,
    onOpenSettings: () -> Unit,
    /** The chat home or a focused chat, rather than the companion beside a file: room for more detail (#93). */
    fullScreen: Boolean,
    compactHeader: Boolean,
    onOpenSidebar: (() -> Unit)?,
    onRevealWorkspace: (() -> Unit)?,
    /** #105/#91: opens the workspace on Code mode's Terminal tab; null when the workspace isn't available. */
    onOpenTerminal: (() -> Unit)? = null,
    onChatDeleted: () -> Unit,
) {
    val messages by session.messages.collectAsStateWithLifecycle(emptyList())
    val task by session.task.collectAsStateWithLifecycle()
    val voiceCalls = appContainer().voiceCalls
    val call by voiceCalls.active.collectAsStateWithLifecycle()
    val streaming by session.busy.collectAsStateWithLifecycle()
    val preparing by vm.preparing.collectAsStateWithLifecycle()
    val approval by session.pendingApproval.collectAsStateWithLifecycle()
    val approvalReceipt by session.approvalReceipt.collectAsStateWithLifecycle()
    val error by session.error.collectAsStateWithLifecycle()
    val requestContext by session.requestContext.collectAsStateWithLifecycle()
    val contextCut by session.contextCut.collectAsStateWithLifecycle()
    val busy = streaming || preparing == chat.id
    val sandboxes by vm.sandboxList.collectAsStateWithLifecycle(emptyList())
    // #136: a chat whose sandbox was removed is read-only: no sends, no tool runs, no branches.
    val readOnly = sandboxRemoved(chat, sandboxes)
    var voiceActive by remember { mutableStateOf(false) }
    val page = vm.attachmentFor(connection, target?.page)
    var removed by rememberSaveable(target?.source?.toString(), target?.fileId, page?.pageNumber) { mutableStateOf(false) }
    val selectedPage = page?.takeUnless { removed }
    var pageImage by remember(selectedPage) { mutableStateOf<ByteArray?>(null) }
    var pageFailed by remember(selectedPage) { mutableStateOf(false) }
    val video = target?.video?.takeIf { connection?.canSeeImages == true }
    var watching by remember(video) { mutableStateOf(false) }
    var frames by remember(video) { mutableStateOf(emptyList<VideoFrame>()) }
    var removedFrames by remember(video) { mutableStateOf(emptySet<Long>()) }
    var capture by remember(video) { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val aiClient = appContainer().aiClient
    LaunchedEffect(selectedPage) {
        if (selectedPage != null) {
            pageImage = aiClient.request(selectedPage.render)
            pageFailed = pageImage == null
        }
    }
    LaunchedEffect(video, watching, lifecycle) {
        if (video != null && watching) lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                if (video.playing()) {
                    aiClient.request(video.capture)?.takeUnless { it.positionMs in removedFrames }?.let {
                        frames = combineVideoFrames(frames, it)
                    }
                }
                delay(2_000)
            }
        }
    }
    val stagedPage = selectedPage?.let { visiblePage ->
        pageImage?.let { bytes -> PdfAttachment(visiblePage.pageNumber) { bytes } }
    }
    // The draft lives in the view model too, so it follows the chat between the home and a file's companion
    // chat and survives process death (#89).
    var text by rememberSaveable(chat.id) { mutableStateOf(vm.draft(chat.id)) }
    LaunchedEffect(chat.id) { snapshotFlow { text }.collect { vm.setDraft(chat.id, it) } }
    fun sendMessage(words: String, clearDraft: Boolean): kotlinx.coroutines.Job {
        val stagedFrames = frames
        return vm.send(session, words, target, stagedPage, bufferedFrames = stagedFrames) {
            frames = frames.filterNot { it in stagedFrames }
            if (clearDraft) text = ""
        }
    }
    var menu by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }
    var instructions by remember { mutableStateOf(false) }
    var export by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var rename by rememberSaveable { mutableStateOf(false) }
    var collection by rememberSaveable { mutableStateOf(false) }
    var newSandbox by rememberSaveable { mutableStateOf<Boolean?>(null) }
    var editingId by rememberSaveable { mutableStateOf<String?>(null) }
    val list = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val actionHistory = remember(messages) { groupChatActions(messages) }
    val transcript = remember(messages, actionHistory) { messages.filterNot { it.id in actionHistory.groupedResults } }
    val showLatest by remember(list) {
        derivedStateOf {
            val layout = list.layoutInfo
            layout.visibleItemsInfo.lastOrNull()?.let { it.index < layout.totalItemsCount - 1 } == true
        }
    }

    LaunchedEffect(messages.lastOrNull()?.id, messages.lastOrNull()?.content) {
        if (transcript.isNotEmpty() && (list.firstVisibleItemIndex >= transcript.lastIndex - 2 || transcript.size <= 3)) {
            list.scrollToItem(transcript.lastIndex)
        }
    }
    var details by rememberSaveable(chat.id) { mutableStateOf(false) }
    var sandboxSettings by rememberSaveable(chat.id) { mutableStateOf<String?>(null) }
    val hosts by vm.hostList.collectAsStateWithLifecycle(emptyList())
    val modelSettings: @Composable () -> Unit = {
        if (connections.isNotEmpty()) {
            SwSelect(
                connection?.name ?: if (onDeviceOnly) "No on-device model" else "Choose connection",
                picker, { picker = it }, enabled = !busy && !voiceActive,
            ) {
                SwMenuItem(
                    "Use sandbox default",
                    supporting = inheritedConnection?.let { "${it.name} · ${it.model}" },
                    selected = chat.connectionId == null,
                    onClick = { picker = false; vm.setConnection(chat.id, null) },
                )
                connections.forEach { choice ->
                    val allowed = OnDeviceOnly.allows(onDeviceOnly, choice)
                    SwMenuItem(
                        "${choice.name} · ${choice.model}",
                        supporting = if (!allowed) "This sandbox allows on-device models only"
                        else connectionCapabilities(choice),
                        selected = choice.id == chat.connectionId,
                        enabled = allowed,
                        onClick = { picker = false; vm.setConnection(chat.id, choice.id) },
                    )
                }
            }
            if (onDeviceOnly && connection == null) {
                Text(OnDeviceOnly.NO_LOCAL_MODEL, style = MaterialTheme.typography.bodySmall, color = Sw.Danger)
            }
        } else {
            TextButton(onClick = onOpenSettings) { Text("Add a connection in Settings → AI.", style = MaterialTheme.typography.bodySmall) }
        }
    }
    val sandboxControls: @Composable () -> Unit = {
        ChatSandboxBar(
            chat, sandboxes, enabled = !busy && !voiceActive, hasDraft = text.isNotBlank(),
            onNewChatIn = { id, carry -> vm.newChatIn(id, chat.id, carry) },
            onNewSandbox = { carry -> newSandbox = carry },
            onContinue = { vm.continueInNewChat(chat.id, carryDraft = true) },
            onOpenSettings = { sandboxSettings = chatSandbox(chat, sandboxes)?.id },
        )
        if (!readOnly) ChatRunsOn(
            chat, chatSandbox(chat, sandboxes), hosts, enabled = !busy && !voiceActive,
            onPick = { vm.setExecutionTarget(chat.id, it) },
        )
    }
    Column(modifier) {
        val reveal = onRevealWorkspace
        Row(
            Modifier.heightIn(min = 48.dp)
                .workspaceSwipe(reveal = true, enabled = compactHeader && reveal != null) { reveal?.invoke() },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (compactHeader && onOpenSidebar != null) {
                ChatIconTooltip(SANDBOXES) {
                    IconButton(onClick = onOpenSidebar) { Icon(Icons.Outlined.Menu, SANDBOXES, tint = Sw.TextDim) }
                }
            }
            Column(
                Modifier.weight(1f).then(
                    if (compactHeader) Modifier.heightIn(min = 48.dp).clickable { details = true }
                        .semantics { contentDescription = "Chat details" } else Modifier,
                ),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(chat.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                if (compactHeader) {
                    Text(
                        listOfNotNull(chatSandbox(chat, sandboxes)?.name, connection?.model)
                            .joinToString(" · ").ifEmpty { "Chat details" },
                        color = Sw.TextDim, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                } else {
                    modelSettings()
                }
            }
            if (connection != null) {
                val instructionsText by vm.instructions.collectAsStateWithLifecycle()
                val estimated = remember(messages, text, instructionsText, chat.systemPrompt) {
                    estimateContextTokens(messages, text, instructionsText, chat.systemPrompt)
                }
                ContextWheel(estimated, connection.contextWindowTokens, frames.size + if (selectedPage == null) 0 else 1,
                    requestContext?.takeIf { it.connectionId == connection.id && it.model == connection.model }?.counts)
            }
            if (compactHeader && reveal != null) {
                ChatIconTooltip("Files and browser") {
                    IconButton(onClick = reveal) {
                        Icon(Icons.Outlined.FolderOpen, "Files and browser")
                    }
                }
            }
            Box {
                IconButton(enabled = !busy && !voiceActive, onClick = { menu = true }) { Icon(Icons.Rounded.MoreVert, "Chat options") }
                SwMenu(expanded = menu, onDismissRequest = { menu = false }) {
                    SwMenuItem("Rename chat", onClick = { menu = false; rename = true })
                    SwMenuItem(if (chat.pinned) "Unpin chat" else "Pin chat", onClick = {
                        menu = false
                        vm.pin(chat.id, !chat.pinned)
                    })
                    SwMenuItem("Files in context", onClick = { menu = false; collection = true })
                    SwMenuItem("Chat instructions", onClick = { menu = false; instructions = true })
                    if (onOpenTerminal != null) {
                        // #153: says which shell it is (phone sh, Termux, a paired computer) or why there's none.
                        val terminal = remember(chat, sandboxes, hosts) {
                            val hostId = chat.executionHostId ?: chatSandbox(chat, sandboxes)?.executionHostId
                                ?: app.stillwater.ai.terminal.TerminalAccess.BUILT_IN_HOST_ID
                            app.stillwater.ai.terminal.TerminalAccess.availability(
                                hostId,
                                hosts.mapNotNull { h ->
                                    runCatching { app.stillwater.ai.harness.HostKind.valueOf(h.kind) }.getOrNull()?.let { h.id to (it to h.name) }
                                }.toMap(),
                            )
                        }
                        SwMenuItem(
                            "Open terminal",
                            supporting = "${terminal.title}: ${terminal.detail}",
                            enabled = terminal.available,
                            onClick = { menu = false; onOpenTerminal() },
                        )
                    }
                    SwMenuItem("Export", onClick = { menu = false; export = true })
                    SwMenuItem("Delete chat", onClick = { menu = false; delete = true })
                }
            }
        }
        if (!compactHeader || readOnly) sandboxControls()
        if (compactHeader) HorizontalDivider(color = Sw.Hairline)
        if (details) {
            ModalBottomSheet(
                onDismissRequest = { details = false },
                sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
                containerColor = Sw.Sidebar, contentColor = Sw.Text,
            ) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(
                        start = 16.dp, end = 16.dp, top = 16.dp, bottom = 20.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text("Chat details", style = MaterialTheme.typography.titleMedium)
                    modelSettings()
                    sandboxControls()
                    TextButton(onClick = { details = false }) { Text("Done") }
                }
            }
        }
        sandboxSettings?.let { id -> SandboxSettingsDialog(id) { sandboxSettings = null } }
        call?.let { active ->
            // #93: the call stays in sight above the conversation; a call in another chat can be opened or ended here.
            val phase by active.conversation.phase.collectAsStateWithLifecycle()
            val elsewhere = active.chatId != chat.id
            VoiceCallStrip(
                phase, active.startedAt, Modifier.padding(top = 4.dp),
                onOpen = if (elsewhere) { { vm.select(active.chatId) } } else null,
                onEnd = if (elsewhere) voiceCalls::end else null,
            )
        }
        val selectedFiles = remember(chat.collectionJson) { chat.collectionIds() }
        if (selectedFiles.isNotEmpty()) {
            TextButton(enabled = !busy && !voiceActive, onClick = { collection = true }) {
                Text("Files in context · ${selectedFiles.size}")
            }
        }
        Box(Modifier.fillMaxWidth().weight(1f)) {
            LazyColumn(
                state = list, modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(top = 16.dp, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                itemsIndexed(transcript, key = { _, message -> message.id }) { index, message ->
                    val previousPrompt = if (message.canBranchFrom()) {
                        transcript.subList(0, index).lastOrNull { it.role == AiRole.USER }?.takeIf { it.canResend() }
                    } else null
                    ChatMessage(
                        message, canChange = !busy && preparing == null && !voiceActive && !readOnly,
                        actions = actionHistory.byMessage[message.id].orEmpty(),
                        onEdit = { editingId = message.id },
                        onFork = { vm.fork(session, message.id) },
                        onRegenerate = previousPrompt?.let { prompt ->
                            { vm.resend(session, prompt.id, prompt.content) }
                        },
                    )
                }
            }
            if (showLatest) {
                Surface(
                    modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp),
                    shape = MaterialTheme.shapes.large, color = Sw.Sidebar,
                ) {
                    ChatIconTooltip("Jump to latest") {
                        IconButton(onClick = { scope.launch { if (transcript.isNotEmpty()) list.scrollToItem(transcript.lastIndex) } }) {
                            Icon(Icons.Rounded.ArrowDownward, "Jump to latest")
                        }
                    }
                }
            }
        }
        contextCut?.takeIf { it.any }?.let { ContextCutNotice(it) }
        val liveTask = task?.takeIf { it.showsCard() }
        liveTask?.let {
            LiveTaskCard(
                it, taskDensity(fullScreen, inVoiceCall = call?.chatId == chat.id),
                onRetry = if (session.canRetry && !busy && !readOnly) { { session.retry() } } else null,
                onDismiss = session::dismissTask,
                onTogglePause = session::togglePause,
            )
        }
        val pendingApproval = approval
        if (pendingApproval != null) {
            ApprovalCard(pendingApproval) { session.resolve(pendingApproval, it) }
        } else {
            approvalReceipt?.let { ApprovalReceiptCard(it) }
        }
        // A failed reply's error is on its task card (#93); other errors (preparing a message, branching) show here.
        error?.takeUnless { liveTask?.phase == app.stillwater.ai.agent.TaskPhase.FAILED && liveTask.error == it }?.let {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(it, Modifier.weight(1f), color = Sw.Danger, style = MaterialTheme.typography.bodyMedium)
                if (session.canRetry && !readOnly) TextButton(enabled = !busy, onClick = { session.retry() }) { Text("Retry") }
            }
        }
        if (selectedPage != null || frames.isNotEmpty()) {
            ComposerAttachments(
                selectedPage?.pageNumber, pageImage, pageFailed, frames, enabled = !busy,
                onRemovePage = { removed = true },
                onRemoveFrame = { position ->
                    removedFrames = removedFrames + position
                    frames = frames.filterNot { it.positionMs == position }
                },
            )
        } else if (page != null && removed) {
            TextButton(enabled = !busy, onClick = { removed = false }) { Text("Attach page ${page.pageNumber}") }
        }
        if (video != null) {
            VideoContextControls(
                watching = watching,
                onCapture = {
                    if (capture?.isActive != true) capture = scope.launch {
                        val frame = aiClient.request(video.capture)
                        if (frame != null) {
                            removedFrames = removedFrames - frame.positionMs
                            frames = combineVideoFrames(frames, frame)
                        } else session.showError("Couldn't capture a video frame.")
                    }
                },
                onWatching = { watching = it; if (!it) removedFrames = emptySet() },
                enabled = !busy,
            )
        }
        ChatSpeechControls(
            session, busy || readOnly || (selectedPage != null && stagedPage == null), connection, connections, messages.lastOrNull { it.role == AiRole.ASSISTANT }?.content,
            lastPromptId = messages.lastOrNull { it.role == AiRole.USER }?.id,
            onDictated = { words -> text = listOf(text, words).filter(String::isNotBlank).joinToString(" ") },
            sendVoiceTurn = { words -> sendMessage(words, clearDraft = false) },
            stopTurn = { vm.stop(session) },
            onActiveChanged = { voiceActive = it },
        ) { voiceActions ->
            val transparent = androidx.compose.ui.graphics.Color.Transparent
            Surface(
                modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("chat-composer"),
                color = Sw.Card,
                shape = RoundedCornerShape(18.dp),
                border = androidx.compose.foundation.BorderStroke(1.dp, Sw.BorderStrong),
            ) {
                Column {
                    TextField(
                        text, { text = it }, Modifier.fillMaxWidth(),
                        enabled = !busy && !voiceActive && connection != null && !readOnly,
                        placeholder = { Text("Message", color = Sw.TextMuted) }, maxLines = 4,
                        colors = TextFieldDefaults.colors(
                            focusedContainerColor = transparent, unfocusedContainerColor = transparent,
                            disabledContainerColor = transparent, focusedIndicatorColor = transparent,
                            unfocusedIndicatorColor = transparent, disabledIndicatorColor = transparent,
                        ),
                    )
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        ChatIconTooltip("Attach files in context") {
                            IconButton(enabled = !readOnly && !busy && !voiceActive, onClick = { collection = true }) {
                                Icon(Icons.Outlined.AttachFile, "Attach files in context", Modifier.size(20.dp))
                            }
                        }
                        Spacer(Modifier.weight(1f))
                        voiceActions()
                        if (busy) {
                            TextButton(onClick = { vm.stop(session) }) { Text("Stop") }
                        } else {
                            Button(
                                enabled = !readOnly && !voiceActive && connection != null &&
                                    (text.isNotBlank() || stagedPage != null || frames.isNotEmpty()) &&
                                    (selectedPage == null || stagedPage != null),
                                onClick = { sendMessage(text, clearDraft = true) },
                            ) { Text("Send") }
                        }
                    }
                }
            }
        }
    }
    if (rename) EditChatTextDialog("Rename chat", chat.title, "Title", "Save", singleLine = true, onDismiss = { rename = false }) {
        vm.rename(chat.id, it)
        rename = false
    }
    newSandbox?.let { carry ->
        EditChatTextDialog("New sandbox", "", "Name", "Create", singleLine = true, onDismiss = { newSandbox = null }) {
            vm.createSandbox(chat.id, it, carryDraft = carry)
            newSandbox = null
        }
    }
    if (collection) ChatCollectionDialog(chat.collectionIds().toSet(), onDismiss = { collection = false }) {
        vm.setCollection(chat.id, it)
        collection = false
    }
    messages.firstOrNull { it.id == editingId }?.let { prompt ->
        EditChatTextDialog("Edit in new chat", prompt.content, "Message", "Send", singleLine = false, onDismiss = { editingId = null }) {
            editingId = null
            vm.resend(session, prompt.id, it)
        }
    }
    if (instructions) ChatInstructions(chat.systemPrompt.orEmpty(), { instructions = false }) {
        vm.setInstructions(chat.id, it)
        instructions = false
    }
    if (export) ChatExportDialog(chat, messages, connection, vm::customInstructions) { export = false }
    if (delete) AlertDialog(
        onDismissRequest = { delete = false },
        title = { Text("Delete this chat?") },
        text = { Text("This removes the conversation from this device.") },
        confirmButton = {
            TextButton(onClick = { delete = false; onChatDeleted(); vm.deleteChat(session) }) { Text("Delete", color = Sw.Danger) }
        },
        dismissButton = { TextButton(onClick = { delete = false }) { Text("Cancel") } },
        containerColor = Sw.Sidebar,
    )
}

@Composable
private fun ContextWheel(
    estimated: Long, limit: Int?, stagedImages: Int, last: app.stillwater.ai.agent.AgentEvent.Context?,
) {
    var details by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { details = true }) {
            val ratio = limit?.let { (estimated.toDouble() / it).coerceIn(0.0, 1.0).toFloat() } ?: 0f
            CircularProgressIndicator(
                progress = { ratio },
                modifier = Modifier.size(22.dp).semantics { contentDescription = "Context usage" },
                color = if (ratio >= 0.9f) Sw.Warning else Sw.Accent,
                trackColor = Sw.Hairline,
                strokeWidth = 3.dp,
            )
        }
        SwMenu(expanded = details, onDismissRequest = { details = false }) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                val format = java.text.NumberFormat.getIntegerInstance()
                Text("Context usage", style = MaterialTheme.typography.titleSmall)
                Text("Draft and history · about ${format.format(estimated)} text tokens", color = Sw.TextDim)
                Text("Images for next message · $stagedImages", color = Sw.TextDim)
                Text(limit?.let { "Context window · ${java.text.NumberFormat.getIntegerInstance().format(it)} tokens" }
                    ?: "Set the context window in connection settings.", color = Sw.TextDim)
                if (limit != null && estimated >= limit) Text("The text estimate meets or exceeds this model’s window.", color = Sw.Warning)
                last?.let {
                    Text("Last request · ${it.images} images, ${it.tools} available tools", color = Sw.TextDim)
                    Text(it.reportedTokens?.let { tokens -> "Server reported ${format.format(tokens)} input tokens" }
                        ?: "Server input token count unavailable", color = Sw.TextDim)
                }
                Text("The estimate excludes image costs and tool definitions.", color = Sw.TextMuted)
            }
        }
    }
}

@Composable
private fun ChatMessage(
    message: AiMessageEntity,
    canChange: Boolean,
    actions: List<ChatActionResult>,
    onEdit: () -> Unit,
    onFork: () -> Unit,
    onRegenerate: (() -> Unit)?,
) {
    val details = MessageDetails.decode(message.toolCallJson)
    when (message.role) {
        AiRole.USER -> Surface(color = Sw.Sidebar, shape = RoundedCornerShape(16.dp)) {
            Column(Modifier.padding(12.dp)) {
                if (message.content.isNotBlank()) ChatMarkdown(message.content)
                if (details.attachedVideoPositions.isNotEmpty()) {
                    Text("Video frames · ${details.attachedVideoPositions.joinToString()} ms", color = Sw.TextDim,
                        style = MaterialTheme.typography.bodySmall)
                }
                details.attachedPage?.let { Text("Page $it attached", color = Sw.TextDim, style = MaterialTheme.typography.bodySmall) }
            }
        }
        AiRole.ASSISTANT -> {
            if (message.content.isNotBlank()) {
                ChatMarkdown(message.content)
            }
            if (actions.isNotEmpty()) ActionHistory(actions)
        }
        AiRole.TOOL -> SelectionContainer { Text(message.content, color = Sw.TextDim, style = MaterialTheme.typography.bodySmall) }
        AiRole.SYSTEM -> Unit
    }
    if ((message.role == AiRole.USER && message.content.isNotBlank()) || message.canBranchFrom()) {
        val clipboard = LocalClipboard.current
        val scope = rememberCoroutineScope()
        var menu by remember { mutableStateOf(false) }
        Row {
            ChatIconTooltip("Copy message") {
                IconButton(onClick = {
                    scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Message", message.content))) }
                }) { Icon(Icons.Rounded.ContentCopy, "Copy message", Modifier.size(18.dp), tint = Sw.TextDim) }
            }
            if (message.canResend()) {
                ChatIconTooltip("Edit in new chat") {
                    IconButton(enabled = canChange, onClick = onEdit) {
                        Icon(Icons.Rounded.Edit, "Edit in new chat", Modifier.size(18.dp))
                    }
                }
            }
            if (message.canBranchFrom()) {
                Box {
                    ChatIconTooltip("Message options") {
                        IconButton(enabled = canChange, onClick = { menu = true }) {
                            Icon(Icons.Rounded.MoreVert, "Message options", Modifier.size(18.dp))
                        }
                    }
                    SwMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        SwMenuItem("Branch in new chat", onClick = { menu = false; onFork() })
                        if (onRegenerate != null) SwMenuItem("Regenerate in new chat", onClick = { menu = false; onRegenerate() })
                    }
                }
            }
        }
    }
}

@Composable
private fun ActionHistory(actions: List<ChatActionResult>) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    TextButton(onClick = { expanded = !expanded }) {
        Text(if (actions.size == 1) "1 action" else "${actions.size} actions")
        Icon(if (expanded) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
    }
    if (expanded) {
        Column(Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()).padding(horizontal = 8.dp)) {
            actions.forEach { action ->
                Text(action.name.replace('_', ' '), style = MaterialTheme.typography.labelLarge)
                SelectionContainer { Text(action.result, color = Sw.TextDim, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

internal data class ChatActionResult(val name: String, val result: String)
internal data class ChatActionHistory(val byMessage: Map<String, List<ChatActionResult>>, val groupedResults: Set<String>)

internal fun groupChatActions(messages: List<AiMessageEntity>): ChatActionHistory {
    val grouped = mutableSetOf<String>()
    val history = mutableMapOf<String, MutableList<ChatActionResult>>()
    var assistant: String? = null
    var calls = emptyMap<String, String>()
    for (message in messages) {
        val details = MessageDetails.decode(message.toolCallJson)
        if (message.role == AiRole.TOOL) {
            val owner = assistant ?: continue
            val action = calls[details.toolCallId] ?: continue
            history.getOrPut(owner) { mutableListOf() }.add(ChatActionResult(action, message.content))
            grouped.add(message.id)
        } else {
            assistant = message.id.takeIf { message.role == AiRole.ASSISTANT }
            calls = details.toolCalls.associate { it.id to it.name }
        }
    }
    return ChatActionHistory(history, grouped)
}

@Composable
private fun ChatInstructions(initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Chat instructions") },
        text = { OutlinedTextField(text, { text = it }, label = { Text("Instructions") }, minLines = 3, maxLines = 8) },
        confirmButton = { TextButton(onClick = { onSave(text) }) { Text("Save") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Sw.Sidebar,
    )
}

@Composable
private fun ChatExportDialog(
    chat: AiChatEntity,
    messages: List<AiMessageEntity>,
    connection: AiConnectionEntity?,
    customInstructions: () -> String,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val container = appContainer()
    val scope = rememberCoroutineScope()
    var include by rememberSaveable { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val export = {
        ChatExport.toMarkdown(chat, messages, connection?.name, connection?.model, customInstructions().takeIf { include })
    }
    val filename = chat.title.replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "_").trim().take(80).ifBlank { "Chat" } + ".md"
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/markdown")) { uri ->
        if (uri != null) {
            val markdown = export()
            scope.launch {
                try {
                    val saved = container.aiClient.request {
                        withContext(Dispatchers.IO) {
                            val stream = context.contentResolver.openOutputStream(uri) ?: throw IOException()
                            stream.bufferedWriter().use { it.write(markdown) }
                        }
                    }
                    if (saved != null) onDismiss()
                } catch (_: IOException) {
                    error = "Couldn't save the conversation."
                } catch (_: SecurityException) {
                    error = "Couldn't save the conversation."
                }
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss, title = { Text("Export conversation") },
        text = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(include, { include = it })
                    Text("Include custom instructions", Modifier.clickable { include = !include })
                }
                error?.let { Text(it, color = Sw.Danger) }
            }
        },
        confirmButton = {
            TextButton(onClick = { save.launch(filename) }) { Text("Save to…") }
        },
        dismissButton = {
            TextButton(onClick = {
                val markdown = export()
                scope.launch {
                    try {
                        container.aiClient.request {
                            val intent = withContext(Dispatchers.IO) {
                                shareMarkdown(context, container.aiExportAuthority, container.aiExportDirectory, filename, markdown)
                            }
                            context.startActivity(Intent.createChooser(intent, null))
                            onDismiss()
                        }
                    } catch (_: IOException) {
                        error = "Couldn't share the conversation."
                    } catch (_: android.content.ActivityNotFoundException) {
                        error = "Couldn't share the conversation."
                    }
                }
            }) { Text("Share") }
        },
        containerColor = Sw.Sidebar,
    )
}

private fun shareMarkdown(context: Context, authority: String, directory: File, name: String, markdown: String): Intent {
    directory.mkdirs()
    val file = File.createTempFile("chat-", ".md", directory).apply { writeText(markdown) }
    val uri = FileProvider.getUriForFile(context, authority, file, name)
    return Intent(Intent.ACTION_SEND).apply {
        type = "text/markdown"
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(context.contentResolver, name, uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}

private fun connectionCapabilities(connection: AiConnectionEntity): String = buildList {
    add(if (connection.providerType == AiProviderType.ON_DEVICE) "On this device" else "Server")
    if (connection.canUseTools) add("Tools enabled")
    if (connection.canSeeImages) add("Images enabled")
    if (!connection.canUseTools && !connection.canSeeImages) add("Text only")
}.joinToString(" · ")
