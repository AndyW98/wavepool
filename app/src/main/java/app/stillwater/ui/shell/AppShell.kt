package app.stillwater.ui.shell

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.CloudOff
import androidx.compose.material.icons.rounded.CreateNewFolder
import androidx.compose.material.icons.rounded.Devices
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material.icons.rounded.Folder
import androidx.compose.material.icons.rounded.Inbox
import androidx.compose.material.icons.rounded.Inventory2
import androidx.compose.material.icons.rounded.Menu
import androidx.compose.material.icons.rounded.FirstPage
import androidx.compose.material.icons.rounded.LastPage
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Tag
import androidx.compose.material.icons.rounded.VideoLibrary
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberDrawerState
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import app.stillwater.ai.agent.mostUrgent
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import app.stillwater.ai.browser.BrowserSession
import app.stillwater.data.local.FolderFilter
import app.stillwater.data.local.FolderOverview
import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId
import app.stillwater.source.FileCard
import app.stillwater.ui.AppViewModel
import app.stillwater.ui.Screen
import app.stillwater.ui.appContainer
import app.stillwater.ui.ai.ChatAction
import app.stillwater.ui.ai.ChatPanel
import app.stillwater.ui.ai.ChatTarget
import app.stillwater.ui.ai.ChatWorkspaceBrowser
import app.stillwater.ui.ai.ProjectNavigation
import app.stillwater.ui.ai.WorkspaceApprovals
import app.stillwater.ui.browser.BrowserPane
import app.stillwater.ui.components.EmptyState
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.components.SourceAvatar
import app.stillwater.ui.components.StatusDot
import app.stillwater.ui.library.AddVideoSheet
import app.stillwater.ui.library.VideoGrid
import app.stillwater.ui.player.PlayerScreen
import app.stillwater.ui.settings.SettingsScreen
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.browserSandbox
import app.stillwater.ai.sandbox.settings
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

@Composable
fun StillwaterRoot(
    vm: AppViewModel,
    widthClass: WindowWidthSizeClass,
    browser: BrowserSession = vm.browserSession,
    locked: Boolean = false,
) {
    val screen by vm.screen.collectAsStateWithLifecycle()
    val aiEnabled by vm.aiEnabled.collectAsStateWithLifecycle()
    var foldersExpanded by rememberSaveable { mutableStateOf(true) }
    var chatOpen by rememberSaveable { mutableStateOf(false) }
    var chatFocused by rememberSaveable { mutableStateOf(false) }
    var chatTarget by remember { mutableStateOf<ChatTarget?>(null) }
    var browserSelected by rememberSaveable { mutableStateOf(false) }
    var homeWorkspace by remember { mutableStateOf(false) }
    var companionWorkspace by remember { mutableStateOf(false) }
    var restoreWorkspaceChat by rememberSaveable { mutableStateOf(0) }
    var chatCollapsed by rememberSaveable { mutableStateOf(false) }
    val page by browser.active.collectAsStateWithLifecycle()
    val request by browser.visibilityRequests.collectAsStateWithLifecycle()
    var handledRequest by rememberSaveable { mutableLongStateOf(request) }
    val chatScreen = screen == Screen.Library || screen is Screen.Player || screen is Screen.Reader || screen is Screen.Note
    // The browser lives on the chat home (#89) and the screens with a companion chat.
    val browserScreen = chatScreen || screen == Screen.Chat
    val canGoBack by vm.canGoBack.collectAsStateWithLifecycle()
    val closeChat = {
        chatOpen = false
        chatFocused = false
        chatCollapsed = false
        chatTarget = null
    }
    LaunchedEffect(aiEnabled, chatScreen) {
        if (!aiEnabled || !chatScreen) closeChat()
    }
    LaunchedEffect(aiEnabled, browserScreen) {
        if (!aiEnabled || !browserScreen) browser.end()
    }
    LaunchedEffect(screen) { if (screen == Screen.Library) chatTarget = null }
    // The session ended (menu, AI off, the page died): go back to Files.
    LaunchedEffect(page) { if (page == null) browserSelected = false }
    // #90: on the library the sparkle docks the companion chat beside the files on a large tablet; on phones and
    // medium widths, where it would cover the files, it returns to the chat home instead (one way to the chat).
    val openLibraryChat: (() -> Unit)? = when {
        !aiEnabled -> null
        widthClass == WindowWidthSizeClass.Expanded -> { { if (chatOpen) closeChat() else { chatTarget = null; chatOpen = true } } }
        else -> vm::goHome
    }
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(vm) { vm.messages.collect { snackbar.showSnackbar(it) } }
    // #27: where a browser download went; Show opens it in the sandbox's folder (where Copy to library is).
    val browserDownloads = appContainer().browserDownloads
    LaunchedEffect(browserDownloads) {
        browserDownloads.events.collect { event ->
            launch {
                snackbar.currentSnackbarData?.dismiss()
                val saved = event as? app.stillwater.ai.browser.BrowserDownloadEvent.Saved
                val result = snackbar.showSnackbar(
                    app.stillwater.ui.browser.browserDownloadMessage(event),
                    actionLabel = saved?.let { "Show" },
                    duration = if (saved != null) androidx.compose.material3.SnackbarDuration.Long else androidx.compose.material3.SnackbarDuration.Short,
                )
                if (saved != null && result == androidx.compose.material3.SnackbarResult.ActionPerformed) {
                    browser.hide()
                    browserSelected = false
                    vm.open(Screen.Sandbox(saved.sandbox.id, saved.path.substringBeforeLast('/', "")))
                }
            }
        }
    }
    // On the home screen (the chat with AI on, else the library) back leaves the app; elsewhere it goes back.
    BackHandler(enabled = canGoBack) { vm.back() }

    val wide = widthClass != WindowWidthSizeClass.Compact
    var fullscreenRequested by remember { mutableStateOf(false) }
    val pip = app.stillwater.ui.player.LocalPip.current
    // Only the player asks for full screen; a stale flag must never strip the insets from another screen.
    val fullscreen = (fullscreenRequested && screen is Screen.Player) || pip.inPip

    val showChat = aiEnabled && chatOpen && chatScreen && !locked
    val dockChat = showChat && widthClass == WindowWidthSizeClass.Expanded && !fullscreen && chatScreen
    val browserSupported = remember(aiEnabled) { aiEnabled && browser.supported() }
    // Where a browser session can show in place of the screen (the Tools menu's Browser, #90).
    val browserHost = browserSupported && browserScreen && !fullscreen && !locked
    val browsing = browserHost && page != null
    val browserInChat = screen == Screen.Chat && appContainer().aiSettings.lastChatId != null
    val showBrowser = browsing && browserSelected && !chatFocused && !browserInChat && !companionWorkspace
    val phoneSheet = showChat && !dockChat && !fullscreen && (!chatCollapsed || !browsing)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val fileState = rememberSaveableStateHolder()
    // Keeps the chat home's state (scroll, open dialogs, draft) while another screen is open or the app is locked.
    val homeState = rememberSaveableStateHolder()
    val homePage by appContainer().aiSettings.browserHomePage.collectAsStateWithLifecycle()
    val sandboxes = appContainer().sandboxes
    val lastSandbox = appContainer().aiSettings::lastSandboxId
    val browserScope = rememberCoroutineScope()
    // #25: the browser opens in a sandbox's own profile: the open chat's, else the last one picked (else Default).
    val openBrowser: (sandboxId: String?) -> Unit = { sandboxId ->
        browserScope.launch {
            val entity = sandboxes.forChat(sandboxId)
            // #26: with the sandbox's Network off its browser doesn't open, for the owner either: say why.
            val refusal = SandboxPolicy.ownerBrowserRefusal(entity.name, entity.settings)
            if (refusal != null) {
                snackbar.showSnackbar(refusal)
                return@launch
            }
            browser.startForOwner(entity.browserSandbox(), homePage)?.let {
                chatFocused = false
                browserSelected = true
                chatCollapsed = showChat && !dockChat && !companionWorkspace
            }
        }
    }
    // #90: the header Tools menu, on the chat home and the library.
    val sandboxList by vm.sandboxes.collectAsStateWithLifecycle()
    val activeSandbox by browser.sandbox.collectAsStateWithLifecycle()
    val tools = run {
        val id = lastSandbox() ?: app.stillwater.ai.sandbox.Sandboxes.DEFAULT_ID
        val box = sandboxList.firstOrNull { it.id == id } ?: sandboxList.firstOrNull { it.id == app.stillwater.ai.sandbox.Sandboxes.DEFAULT_ID }
        shellTools(
            aiEnabled = aiEnabled,
            current = if (screen == Screen.Library) ShellTool.FILES else null,
            browserSupported = browserSupported,
            browserRefusal = box?.let { SandboxPolicy.ownerBrowserRefusal(it.name, it.settings) },
            browserOpen = page != null,
            browserSandbox = if (page != null) activeSandbox?.name else box?.name,
        )
    }
    val openTool: (ShellTool) -> Unit = { tool ->
        when (tool) {
            ShellTool.FILES -> vm.openLibrary()
            ShellTool.BROWSER -> if (page == null) openBrowser(lastSandbox()) else {
                chatFocused = false
                browserSelected = true
            }
        }
    }
    val toolsMenu: @Composable () -> Unit = { ToolsMenuButton(tools, openTool) }
    val hideBrowser = { browser.hide(); browserSelected = false }
    val projectNavigation = ProjectNavigation(
        openText = { sandboxId, path -> vm.open(Screen.SandboxFile(sandboxId, path)) },
        openActivity = { vm.open(Screen.SandboxActivity(it)) },
        openLibrary = vm::openLibrary,
        openDownloads = { vm.open(Screen.Downloads) },
        showMessage = vm::showMessage,
    )
    val chatWorkspaceBrowser = ChatWorkspaceBrowser(browser, browsing && browserSelected, hideBrowser)
    LaunchedEffect(request, browsing) {
        if (browsing && request != handledRequest) {
            handledRequest = request
            chatFocused = false
            browserSelected = true
            chatCollapsed = !dockChat && !companionWorkspace
        }
    }
    LaunchedEffect(page, showBrowser, phoneSheet, request, handledRequest, lifecycle) {
        if (showBrowser && !phoneSheet && request == handledRequest) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                withFrameNanos { }
                browser.present(request)
                try {
                    awaitCancellation()
                } finally {
                    browser.hide()
                }
            }
        }
    }
    val target = if (showChat) {
        when (val current = screen) {
            is Screen.Player -> chatTarget?.takeIf { !showBrowser && it.source == current.source && it.fileId == current.videoId }
                ?: ChatTarget(current.source, current.videoId)
            is Screen.Note -> ChatTarget(current.source, current.fileId)
            is Screen.Reader -> chatTarget?.takeIf { it.source == current.source && it.fileId == current.fileId }
                ?: ChatTarget(current.source, current.fileId)
            else -> null
        }
    } else null
    BackHandler(enabled = dockChat || phoneSheet) {
        if (chatFocused) chatFocused = false else closeChat()
    }
    BackHandler(enabled = showBrowser && !phoneSheet) { hideBrowser() }

    // #93: the voice call and live tasks outlive the chat screen; the strip shows them while the chat is out of sight.
    val voiceCalls = appContainer().voiceCalls
    val assistantStatus = appContainer().assistantStatus
    val call by voiceCalls.active.collectAsStateWithLifecycle()
    val liveTasks by assistantStatus.tasks.collectAsStateWithLifecycle()
    // The app lock ends voice even when the foreground service is active.
    LaunchedEffect(locked) { if (locked) voiceCalls.end() }
    DisposableEffect(lifecycle) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) voiceCalls.background()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    val chatVisible = (screen == Screen.Chat && !showBrowser) || phoneSheet || dockChat
    val stripTask = liveTasks.mostUrgent()
    val showStrip = aiEnabled && !locked && !chatVisible && !fullscreen && (call != null || stripTask != null)
    val openAssistant: (String) -> Unit = { chatId ->
        assistantStatus.requestOpen(chatId)
        when (stripTarget(screen == Screen.Chat, chatScreen, screen == Screen.Library && widthClass != WindowWidthSizeClass.Expanded)) {
            StripTarget.HIDE_BROWSER -> hideBrowser()
            StripTarget.COMPANION -> {
                browser.hide()
                chatCollapsed = false
                chatOpen = true
            }
            StripTarget.HOME -> {
                hideBrowser()
                vm.goHome()
            }
        }
    }

    val showWorkspaceApprovals = aiEnabled && !locked && !fullscreen && (
        homeWorkspace || companionWorkspace || showBrowser ||
            (!chatVisible && (screen == Screen.Library || screen is Screen.Sandbox ||
                screen is Screen.SandboxFile || screen is Screen.SandboxActivity || screen == Screen.Downloads))
        )
    val approvalInset = if (
        showWorkspaceApprovals && liveTasks.values.any { it.phase == app.stillwater.ai.agent.TaskPhase.WAITING_FOR_APPROVAL }
    ) 48.dp else 0.dp

    // Surface sets the default content colour; without it, text outside other surfaces is black.
    Surface(color = Sw.Rail, contentColor = Sw.Text, modifier = Modifier.fillMaxSize()) { BoxWithConstraints(Modifier.fillMaxSize()) {
        val dockWidth = (maxWidth - 76.dp).coerceAtLeast(0.dp) * .35f
        val modalChat = chatFocused && showChat || phoneSheet
        val mediaLayout = Modifier.fillMaxSize().then(if (modalChat) Modifier.semantics { hideFromAccessibility() } else Modifier)
        Column(if (fullscreen) mediaLayout else mediaLayout.safeDrawingPadding()) {
            if (showStrip) AssistantStrip(call, stripTask, onOpen = openAssistant, onEndCall = voiceCalls::end)
            Row(Modifier.weight(1f).fillMaxWidth()) {
                if (wide && !fullscreen) SourceRail(vm)
                Box(
                    Modifier.weight(1f).fillMaxHeight()
                        .then(if (dockChat && !chatFocused) Modifier.clip(RoundedCornerShape(topEnd = PanelCorner)) else Modifier),
                ) {
                    Column(Modifier.fillMaxSize()) {
                        val activePage = page
                        if (showBrowser && activePage != null) {
                            BrowserPane(activePage, browser, Modifier.weight(1f), onHide = hideBrowser)
                        } else {
                            Box(Modifier.weight(1f).fillMaxWidth()) {
                                fileState.SaveableStateProvider("files") {
                                    when (val s = screen) {
                                        // Not composed while locked: nothing of the conversation sits under the lock screen.
                                        Screen.Chat -> if (!locked) homeState.SaveableStateProvider("chat") {
                                            HomeChat(
                                                vm, wide = wide, browserSupported = browserSupported, onOpenBrowser = openBrowser,
                                                toolsMenu = toolsMenu,
                                                projectNavigation = projectNavigation,
                                                workspaceBrowser = chatWorkspaceBrowser,
                                                workspaceRestoreRequest = restoreWorkspaceChat,
                                                onWorkspaceVisible = { homeWorkspace = it },
                                            )
                                        }
                                        Screen.Library -> if (wide) {
                                            WideLibrary(
                                                vm, showSidebar = widthClass == WindowWidthSizeClass.Expanded && foldersExpanded,
                                                onToggleSidebar = if (widthClass == WindowWidthSizeClass.Expanded) {
                                                    { foldersExpanded = !foldersExpanded }
                                                } else null,
                                                onChat = openLibraryChat, toolsMenu = toolsMenu,
                                            )
                                        } else {
                                            CompactLibrary(vm, onChat = openLibraryChat, toolsMenu = toolsMenu)
                                        }
                                        is Screen.Player -> androidx.compose.runtime.key(s.videoId) {
                                            PlayerScreen(
                                                source = s.source, videoId = s.videoId, wide = wide,
                                                onBack = { vm.back() }, onFullscreenChange = { fullscreenRequested = it },
                                                onPlayNext = app.stillwater.playback.nextInQueue(s.queue, s.videoId)?.let { next ->
                                                    { vm.replaceTop(s.copy(videoId = next)) }
                                                },
                                                onItemChanged = vm::onPlayerItemChanged,
                                                onVideoAttachment = if (showChat) {
                                                    { video -> chatTarget = ChatTarget(s.source, s.videoId, video = video) }
                                                } else null,
                                                onChat = if (aiEnabled) {
                                                    { video ->
                                                        if (chatOpen) closeChat()
                                                        else {
                                                            chatTarget = ChatTarget(s.source, s.videoId, video = video)
                                                            chatOpen = true
                                                        }
                                                    }
                                                } else null,
                                            )
                                        }
                                        is Screen.Note -> androidx.compose.runtime.key(s.source, s.fileId) {
                                            app.stillwater.ui.note.NoteScreen(
                                                source = s.source, fileId = s.fileId, onBack = { vm.back() },
                                                onDownload = (s.source as? SourceId.Peer)?.let { peer -> { vm.downloadFromPeer(peer, s.fileId) } },
                                                onChat = if (aiEnabled) {
                                                    {
                                                        if (chatOpen) closeChat()
                                                        else {
                                                            chatTarget = ChatTarget(s.source, s.fileId)
                                                            chatOpen = true
                                                        }
                                                    }
                                                } else null,
                                                onMessage = vm::showMessage,
                                                handleSystemBack = !dockChat && !phoneSheet && !showBrowser,
                                            )
                                        }
                                        is Screen.Image -> androidx.compose.runtime.key(s.fileId) {
                                            app.stillwater.ui.image.ImageViewerScreen(
                                                fileId = s.fileId, onBack = { vm.back() }, onMessage = vm::showMessage,
                                                handleSystemBack = !dockChat && !phoneSheet && !showBrowser,
                                            )
                                        }
                                        is Screen.Reader -> androidx.compose.runtime.key(s.source, s.fileId) {
                                            app.stillwater.ui.reader.PdfReaderScreen(
                                                source = s.source, fileId = s.fileId, onBack = { vm.back() },
                                                onDownload = (s.source as? SourceId.Peer)?.let { peer -> { vm.downloadFromPeer(peer, s.fileId) } },
                                                onOpenRecording = { vm.openFile(it) },
                                                handleSystemBack = !dockChat && !phoneSheet && !showBrowser,
                                                onChat = if (aiEnabled) {
                                                    { attachment ->
                                                        if (chatOpen) closeChat()
                                                        else {
                                                            chatTarget = ChatTarget(s.source, s.fileId, attachment)
                                                            chatOpen = true
                                                        }
                                                    }
                                                } else null,
                                            )
                                        }
                                        is Screen.Settings -> SettingsScreen(
                                            onBack = { vm.back() }, onOpenStorage = { vm.open(Screen.Storage) },
                                            widthClass = widthClass, page = s.page,
                                            onOpenSandboxActivity = { vm.open(Screen.SandboxActivity(it)) },
                                        )
                                        Screen.Storage -> app.stillwater.ui.storage.StorageScreen(onBack = { vm.back() })
                                        is Screen.Sandbox -> androidx.compose.runtime.key(s.sandboxId, s.path) {
                                            app.stillwater.ui.sandbox.SandboxFolderScreen(
                                                sandboxId = s.sandboxId, path = s.path, onBack = { vm.back() },
                                                onOpenFolder = { vm.open(Screen.Sandbox(s.sandboxId, it)) },
                                                onOpenText = { vm.open(Screen.SandboxFile(s.sandboxId, it)) },
                                                onOpenActivity = { vm.open(Screen.SandboxActivity(s.sandboxId)) },
                                                onMessage = vm::showMessage,
                                            )
                                        }
                                        is Screen.SandboxFile -> androidx.compose.runtime.key(s.sandboxId, s.path) {
                                            app.stillwater.ui.sandbox.SandboxTextScreen(
                                                sandboxId = s.sandboxId, path = s.path, onBack = { vm.back() }, onMessage = vm::showMessage,
                                            )
                                        }
                                        is Screen.SandboxActivity -> androidx.compose.runtime.key(s.sandboxId) {
                                            app.stillwater.ui.sandbox.SandboxActivityScreen(sandboxId = s.sandboxId, onBack = { vm.back() })
                                        }
                                        Screen.Downloads -> app.stillwater.ui.downloads.DownloadsScreen(onBack = { vm.back() }) {
                                            app.stillwater.ui.downloads.SubscriptionsList()
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                if (dockChat && !chatFocused) {
                    Spacer(Modifier.width(dockWidth))
                }
            }
            Spacer(Modifier.height(approvalInset))
            if (showChat && browsing && chatCollapsed && !dockChat && !(showStrip && stripTask != null)) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    color = Sw.Card, contentColor = Sw.Text,
                ) {
                    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("Assistant is browsing", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        TextButton(onClick = { browser.hide(); chatCollapsed = false }) { Text("Open chat") }
                    }
                }
            }
        }
        if (dockChat || phoneSheet) {
            Box(Modifier.matchParentSize().safeDrawingPadding().imePadding().padding(bottom = approvalInset)) {
                if (!dockChat && !chatFocused) {
                    Spacer(Modifier.matchParentSize().background(Sw.Rail.copy(alpha = .65f)).clickable(onClick = closeChat))
                }
                val panel = when {
                    chatFocused -> Modifier.fillMaxSize()
                    dockChat -> Modifier.align(Alignment.CenterEnd).width(dockWidth).fillMaxHeight().padding(start = PanelGap)
                    else -> Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(.92f)
                }
                ChatPanel(
                    target, modifier = panel, docked = dockChat, focused = chatFocused,
                    onFocus = {
                        if (!chatFocused) browser.hide()
                        chatFocused = !chatFocused
                    },
                    onDismiss = closeChat,
                    browserSupported = browserSupported, onOpenBrowser = openBrowser,
                    onOpenSettings = { vm.open(Screen.Settings(app.stillwater.ui.settings.SettingsPage.Ai)) },
                    projectNavigation = projectNavigation,
                    workspaceBrowser = chatWorkspaceBrowser.copy(requested = companionWorkspace && chatWorkspaceBrowser.requested),
                    workspaceRestoreRequest = restoreWorkspaceChat,
                    onWorkspaceVisible = { companionWorkspace = it },
                )
            }
        }
        Box(Modifier.align(Alignment.BottomCenter).safeDrawingPadding().imePadding()) {
            WorkspaceApprovals(
                visible = showWorkspaceApprovals,
                onOpenChat = { id ->
                    restoreWorkspaceChat++
                    openAssistant(id)
                },
            )
        }
        SnackbarHost(
            snackbar,
            Modifier.align(Alignment.BottomCenter).safeDrawingPadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp + approvalInset),
        )
    } }
    DownloadPrompt(vm)
}

/**
 * The chat home (#89): the assistant full screen, without a file in context. Its header has the Tools menu (#90: Files,
 * Browser) and, on phones, the Sandboxes button that opens the sandbox sidebar (#137), whose rail has Settings; on
 * wider screens the sidebar is docked and the app's rail has Settings and Downloads. Shares the companion chat's view
 * model, so the open chat and its draft follow between them.
 */
@Composable
private fun HomeChat(
    vm: AppViewModel,
    wide: Boolean,
    browserSupported: Boolean,
    onOpenBrowser: (String?) -> Unit,
    toolsMenu: @Composable () -> Unit,
    projectNavigation: ProjectNavigation,
    workspaceBrowser: ChatWorkspaceBrowser,
    workspaceRestoreRequest: Int,
    onWorkspaceVisible: (Boolean) -> Unit,
) {
    ChatPanel(
        target = null, modifier = Modifier.fillMaxSize(), docked = false, focused = true,
        onFocus = null, onDismiss = null,
        browserSupported = browserSupported, onOpenBrowser = onOpenBrowser,
        onOpenSettings = { vm.open(Screen.Settings(app.stillwater.ui.settings.SettingsPage.Ai)) },
        projectNavigation = projectNavigation,
        workspaceBrowser = workspaceBrowser,
        workspaceRestoreRequest = workspaceRestoreRequest,
        onWorkspaceVisible = onWorkspaceVisible,
        // #137: the sandbox sidebar, docked when there's room; on phones Settings sits at the foot of its rail.
        sidebar = if (wide) app.stillwater.ui.ai.SidebarPlacement.DOCKED else app.stillwater.ui.ai.SidebarPlacement.OVERLAY,
        onOpenAppSettings = if (wide) null else { { vm.open(Screen.Settings()) } },
        actions = { toolsMenu() },
    )
}

/** "Download ‹title› to this device?" for a peer's file that can't be opened from there. */
@Composable
private fun DownloadPrompt(vm: AppViewModel) {
    val card by vm.downloadPrompt.collectAsStateWithLifecycle()
    val c = card ?: return
    AlertDialog(
        onDismissRequest = vm::dismissDownload,
        title = { Text("Download \"${c.title}\" to this device?") },
        text = { Text("It's copied into this device's library, then you can open it in another app.") },
        confirmButton = { TextButton(onClick = vm::confirmDownload) { Text("Download") } },
        dismissButton = { TextButton(onClick = vm::dismissDownload) { Text("Cancel") } },
        containerColor = Sw.Sidebar,
    )
}

// ---------------------------------------------------------------- rail (wide)

@Composable
private fun SourceRail(vm: AppViewModel) {
    val sources by vm.sources.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val screen by vm.screen.collectAsStateWithLifecycle()
    Column(
        Modifier.width(76.dp).fillMaxHeight().background(Sw.Rail).padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val aiEnabled by vm.aiEnabled.collectAsStateWithLifecycle()
        if (aiEnabled) {
            RailButton(Icons.Rounded.AutoAwesome, "Chat", active = screen == Screen.Chat) {
                if (screen != Screen.Chat) vm.goHome()
            }
            Spacer(Modifier.height(10.dp))
        }
        LazyColumn(
            Modifier.weight(1f),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            items(sources, key = { it.id.toString() }) { entry ->
                RailItem(entry, selected = entry.id == selected && screen !is Screen.Settings && screen != Screen.Chat) {
                    vm.selectSource(entry.id)
                }
                if (entry.id == SourceId.ThisDevice) {
                    HorizontalDivider(Modifier.width(32.dp).padding(top = 10.dp), color = Sw.Hairline, thickness = 2.dp)
                }
            }
        }
        val queued by vm.queueCount.collectAsStateWithLifecycle()
        BadgedBox(badge = { if (queued > 0) Badge(containerColor = Sw.Accent, contentColor = Sw.OnAccent) { Text("$queued") } }) {
            RailButton(Icons.Rounded.Download, "Downloads", active = screen == Screen.Downloads) {
                if (screen != Screen.Downloads) vm.open(Screen.Downloads)
            }
        }
        Spacer(Modifier.height(10.dp))
        RailButton(Icons.Rounded.Settings, "Settings", active = screen is Screen.Settings) {
            if (screen !is Screen.Settings) vm.open(Screen.Settings())
        }
    }
}

@Composable
private fun RailItem(entry: SourceEntry, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.width(76.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.width(4.dp).height(if (selected) 36.dp else 0.dp)
                .clip(RoundedCornerShape(topEnd = 4.dp, bottomEnd = 4.dp)).background(Sw.Text),
        )
        Spacer(Modifier.width(10.dp))
        SourceButton(entry, selected, size = 50.dp, onClick = onClick)
    }
}

/**
 * What TalkBack says for a source avatar (#94): its name, then whether it's showing and, for a peer, whether it's
 * reachable. The avatar itself only shows initials or an icon.
 */
internal fun sourceStateDescription(entry: SourceEntry, selected: Boolean): String = listOfNotNull(
    if (selected) "Showing" else null,
    entry.online?.let { if (it) "Online" else "Offline" },
).joinToString(", ")

/** A source avatar you can tap, named for TalkBack (the rail and the phone's drawer). */
@Composable
private fun SourceButton(entry: SourceEntry, selected: Boolean, size: androidx.compose.ui.unit.Dp, onClick: () -> Unit) {
    Box(
        Modifier.clip(CircleShape)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            .semantics {
                contentDescription = entry.name
                stateDescription = sourceStateDescription(entry, selected)
                this.selected = selected
            },
    ) { Box(Modifier.clearAndSetSemantics { }) { SourceAvatar(entry, selected, size = size) } }
}

@Composable
private fun RailButton(icon: ImageVector, label: String, active: Boolean, onClick: () -> Unit) {
    Box(
        Modifier.size(50.dp).clip(RoundedCornerShape(if (active) 16.dp else 25.dp))
            .background(if (active) Sw.Accent else Sw.Card)
            .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
            // #94: TalkBack hears which rail destination is showing, not only its colour.
            .semantics { selected = active },
        contentAlignment = Alignment.Center,
    ) { Icon(icon, label, tint = if (active) Sw.OnAccent else Sw.TextDim) }
}

// ---------------------------------------------------------------- wide library

@Composable
private fun WideLibrary(
    vm: AppViewModel,
    showSidebar: Boolean,
    onToggleSidebar: (() -> Unit)?,
    onChat: (() -> Unit)?,
    toolsMenu: @Composable () -> Unit,
) {
    val folders by vm.folders.collectAsStateWithLifecycle()
    val tags by vm.tags.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val entry = sources.firstOrNull { it.id == selected }
    val readOnly = selected != SourceId.ThisDevice
    var dialog by remember { mutableStateOf<FolderDialog?>(null) }
    val sandboxes by vm.sandboxes.collectAsStateWithLifecycle()

    Row(Modifier.fillMaxSize()) {
        if (showSidebar) {
            Column(
                Modifier.width(248.dp).fillMaxHeight()
                    .clip(RoundedCornerShape(topStart = PanelCorner)).background(Sw.Sidebar),
            ) {
                SidebarHeader(entry, onCollapse = onToggleSidebar)
                HorizontalDivider(color = Sw.Rail, thickness = 1.dp)
                FolderList(
                    folders, filter, readOnly,
                    onSelect = vm::selectFolder,
                    onNew = { dialog = FolderDialog.Create },
                    onRename = { id, name -> dialog = FolderDialog.Rename(id, name) },
                    onDelete = { id, name -> dialog = FolderDialog.Delete(id, name) },
                    modifier = Modifier.weight(1f),
                    tags = tags,
                    onRenameTag = { id, name -> dialog = FolderDialog.RenameTag(id, name) },
                    onDeleteTag = { id, name -> dialog = FolderDialog.DeleteTag(id, name) },
                    sandboxes = sandboxes,
                    onOpenSandbox = { vm.open(Screen.Sandbox(it)) },
                )
            }
        }
        Box(
            Modifier.weight(1f).fillMaxHeight()
                .clip(RoundedCornerShape(topStart = if (showSidebar) 0.dp else PanelCorner)).background(Sw.Content),
        ) {
            LibraryPane(vm, entry, readOnly, showFolderChips = !showSidebar, onNewFolder = { dialog = FolderDialog.Create }, onChat = onChat, onToggleSidebar = onToggleSidebar, toolsMenu = toolsMenu)
        }
    }
    FolderDialogs(dialog, onDismiss = { dialog = null }, vm = vm)
}

@Composable
private fun SidebarHeader(entry: SourceEntry?, onCollapse: (() -> Unit)? = null) {
    Row(
        Modifier.fillMaxWidth().height(60.dp).padding(start = 16.dp, end = if (onCollapse != null) 4.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(entry?.name ?: "", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(
                when (entry?.online) {
                    null -> "This device"
                    true -> "Peer · online · streaming"
                    false -> "Peer · offline"
                },
                style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
            )
        }
        entry?.online?.let { StatusDot(it) }
        // Mirrors the assistant panel's collapse button (LastPage, on its own panel's edge).
        onCollapse?.let { collapse ->
            IconButton(onClick = collapse) { Icon(Icons.Rounded.FirstPage, "Collapse folders sidebar", tint = Sw.TextDim) }
        }
    }
}

/** Corner radius shared by the folders sidebar, the main area and the docked assistant panel. */
internal val PanelCorner = 16.dp

/** Rail-coloured gap between the main area and the docked assistant panel. */
internal val PanelGap = 8.dp

fun filterTitle(f: FolderFilter, folders: FolderOverview?, tags: List<app.stillwater.data.local.TagSummary>): String = when (f) {
    FolderFilter.All -> "All files"
    FolderFilter.Unsorted -> "Unsorted"
    is FolderFilter.InFolder -> folders?.folders?.firstOrNull { it.id == f.id }?.name ?: "Folder"
    FolderFilter.Favorites -> "Favourites"
    is FolderFilter.Tagged -> tags.firstOrNull { it.id == f.tagId }?.name?.let { "#$it" } ?: "Tag"
}

@Composable
private fun FolderList(
    folders: FolderOverview?,
    filter: FolderFilter,
    readOnly: Boolean,
    onSelect: (FolderFilter) -> Unit,
    onNew: () -> Unit,
    onRename: (Long, String) -> Unit,
    onDelete: (Long, String) -> Unit,
    modifier: Modifier = Modifier,
    tags: List<app.stillwater.data.local.TagSummary> = emptyList(),
    onRenameTag: (Long, String) -> Unit = { _, _ -> },
    onDeleteTag: (Long, String) -> Unit = { _, _ -> },
    sandboxes: List<app.stillwater.ai.sandbox.SandboxEntity> = emptyList(),
    onOpenSandbox: (String) -> Unit = {},
) {
    LazyColumn(modifier.fillMaxWidth().padding(horizontal = 8.dp), contentPadding = PaddingValues(vertical = 8.dp)) {
        item { FolderRow(Icons.Rounded.VideoLibrary, "All files", folders?.total, filter == FolderFilter.All) { onSelect(FolderFilter.All) } }
        item { FolderRow(Icons.Rounded.Inbox, "Unsorted", folders?.unsorted, filter == FolderFilter.Unsorted) { onSelect(FolderFilter.Unsorted) } }
        if (!readOnly) {
            item { FolderRow(Icons.Rounded.Star, "Favourites", null, filter == FolderFilter.Favorites) { onSelect(FolderFilter.Favorites) } }
        }
        item {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 12.dp)) {
                SectionLabel("Folders", Modifier.weight(1f))
                if (!readOnly) {
                    IconButton(onClick = onNew, modifier = Modifier.size(32.dp)) {
                        Icon(Icons.Rounded.Add, "New folder", tint = Sw.TextDim, modifier = Modifier.size(18.dp))
                    }
                }
            }
        }
        items(folders?.folders.orEmpty(), key = { it.id }) { f ->
            FolderRow(
                Icons.Rounded.Folder, f.name, f.videoCount, filter == FolderFilter.InFolder(f.id),
                menu = if (readOnly) null else ({ close ->
                    DropdownMenuItem(text = { Text("Rename") }, onClick = { close(); onRename(f.id, f.name) })
                    DropdownMenuItem(text = { Text("Delete", color = Sw.Danger) }, onClick = { close(); onDelete(f.id, f.name) })
                }),
            ) { onSelect(FolderFilter.InFolder(f.id)) }
        }
        if (folders?.folders.isNullOrEmpty()) {
            item {
                Text(
                    if (readOnly) "No folders" else "No folders yet",
                    style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
        }
        if (!readOnly && tags.isNotEmpty()) {
            item { SectionLabel("Tags", Modifier.padding(top = 12.dp)) }
            items(tags, key = { "tag-" + it.id }) { t ->
                FolderRow(
                    Icons.Rounded.Tag, t.name, t.videoCount, filter == FolderFilter.Tagged(t.id),
                    menu = { close ->
                        DropdownMenuItem(text = { Text("Rename") }, onClick = { close(); onRenameTag(t.id, t.name) })
                        DropdownMenuItem(text = { Text("Delete", color = Sw.Danger) }, onClick = { close(); onDeleteTag(t.id, t.name) })
                    },
                ) { onSelect(FolderFilter.Tagged(t.id)) }
            }
        }
        // The assistant's sandbox folders (#17): only while AI is on, and only on this device's library. Their
        // files are never library rows; opening one leaves the library for its own folder view.
        if (!readOnly && sandboxes.isNotEmpty()) {
            item { SectionLabel("Sandboxes", Modifier.padding(top = 12.dp)) }
            items(sandboxes, key = { "sandbox-" + it.id }) { sandbox ->
                FolderRow(Icons.Rounded.Inventory2, sandbox.name, null, selected = false) { onOpenSandbox(sandbox.id) }
            }
        }
    }
}

@Composable
private fun FolderRow(
    icon: ImageVector,
    name: String,
    count: Int?,
    selected: Boolean,
    menu: (@Composable (close: () -> Unit) -> Unit)? = null,
    onClick: () -> Unit,
) {
    var menuOpen by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 1.dp).clip(MaterialTheme.shapes.small)
            .background(if (selected) Sw.Elevated else Color.Transparent)
            .clickable(onClick = onClick).padding(start = 10.dp).height(40.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = if (selected) Sw.Text else Sw.TextMuted, modifier = Modifier.size(20.dp))
        Text(
            name, color = if (selected) Sw.Text else Sw.TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(start = 10.dp),
        )
        count?.let { Text("$it", style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted, modifier = Modifier.padding(horizontal = 6.dp)) }
        if (menu != null) {
            Box {
                IconButton(onClick = { menuOpen = true }, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Rounded.MoreVert, "Folder options", tint = Sw.TextMuted, modifier = Modifier.size(18.dp))
                }
                DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) { menu { menuOpen = false } }
            }
        } else {
            Spacer(Modifier.width(8.dp))
        }
    }
}

// ---------------------------------------------------------------- shared content pane

@Composable
private fun LibraryPane(
    vm: AppViewModel,
    entry: SourceEntry?,
    readOnly: Boolean,
    showFolderChips: Boolean,
    onNewFolder: () -> Unit,
    showHeader: Boolean = true,
    onChat: (() -> Unit)? = null,
    onToggleSidebar: (() -> Unit)? = null,
    toolsMenu: @Composable () -> Unit = {},
) {
    val folders by vm.folders.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val videos by vm.videos.collectAsStateWithLifecycle()
    val options by vm.listOptions.collectAsStateWithLifecycle()
    val selection by vm.selection.collectAsStateWithLifecycle()
    BackHandler(enabled = selection.isNotEmpty()) { vm.clearSelection() }
    var adding by rememberSaveable { mutableStateOf(false) }
    val linkPreview by vm.linkPreview.collectAsStateWithLifecycle()
    val sharedLink by vm.sharedLink.collectAsStateWithLifecycle()
    var addInitialUrl by rememberSaveable { mutableStateOf("") }
    LaunchedEffect(sharedLink) {
        sharedLink?.let { addInitialUrl = it; adding = true; vm.consumeSharedLink() }
    }

    val tags by vm.tags.collectAsStateWithLifecycle()
    val folderTitle = filterTitle(filter, folders, tags)

    Scaffold(
        containerColor = Color.Transparent,
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
        floatingActionButton = {
            if (!readOnly) {
                ExtendedFloatingActionButton(
                    onClick = { adding = true },
                    icon = { Icon(Icons.Rounded.Add, null) },
                    text = { Text("Add files") },
                    containerColor = Sw.Accent, contentColor = Sw.OnAccent,
                    shape = MaterialTheme.shapes.large,
                )
            }
        },
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(pad)) {
            if (showHeader) {
                Row(
                    Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 14.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showFolderChips) onToggleSidebar?.let { expand ->
                        IconButton(onClick = expand, Modifier.padding(end = 4.dp)) {
                            Icon(Icons.Rounded.LastPage, "Expand folders sidebar", tint = Sw.TextDim)
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        Text(folderTitle, style = MaterialTheme.typography.headlineSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            buildString {
                                videos?.let { append("${it.size} file${if (it.size == 1) "" else "s"}") }
                                if (readOnly) append(" · streamed from ${entry?.name ?: "peer"} · read-only")
                            },
                            style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                        )
                    }
                    SearchField(query, vm::setQuery, Modifier.widthIn(max = 260.dp).weight(1f))
                    onChat?.let { ChatAction(it) }
                    toolsMenu()
                }
            }
            // Without the sidebar (medium widths, or folded away) the sandboxes are chips; phones have them in the drawer.
            val sandboxes by vm.sandboxes.collectAsStateWithLifecycle()
            if (showFolderChips) FolderChips(
                folders, tags, filter, readOnly, vm::selectFolder, onNewFolder,
                sandboxes = if (showHeader && !readOnly) sandboxes else emptyList(),
                onOpenSandbox = { vm.open(Screen.Sandbox(it)) },
            )
            if (selection.isNotEmpty()) {
                app.stillwater.ui.library.SelectionBar(
                    count = selection.size, readOnly = readOnly, folders = folders,
                    onClear = vm::clearSelection, onSelectAll = vm::selectAll, onMove = vm::moveSelected,
                    onDelete = vm::deleteSelected, onWatched = vm::markSelectedWatched,
                    onFavorite = vm::setSelectedFavorite, onDownload = vm::downloadSelected, onTag = vm::tagSelected,
                    allVideos = videos.orEmpty().filter { it.id in selection }.all { it.kind == app.stillwater.core.model.FileKind.VIDEO },
                    onOpenWith = if (!readOnly && selection.size == 1) vm::openSelectedWith else null,
                    onSetRole = if (!readOnly) vm::setSelectedRole else null,
                    onShare = if (!readOnly) vm::shareSelected else null,
                    onSaveCopy = if (!readOnly && selection.size == 1) vm::saveCopySelected else null,
                    sandboxes = if (readOnly) emptyList() else sandboxes.map { it.id to it.name },
                    onCopyToSandbox = if (!readOnly) vm::copySelectedToSandbox else null,
                )
            } else {
                val searchAll by vm.searchAll.collectAsStateWithLifecycle()
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        app.stillwater.ui.library.ListControls(options, showFavorites = !readOnly, onChange = vm::updateListOptions)
                    }
                    if (query.isNotBlank()) {
                        FilterChip(
                            searchAll, { vm.setSearchAll(!searchAll) }, { Text("All devices") },
                            leadingIcon = { Icon(Icons.Rounded.Devices, null, Modifier.size(16.dp)) },
                            modifier = Modifier.padding(end = 12.dp),
                        )
                    }
                }
            }
            val kindsShown by vm.kindsShown.collectAsStateWithLifecycle()
            if (selection.isEmpty() && app.stillwater.ui.library.showKindChips(kindsShown, options.kind)) {
                app.stillwater.ui.library.KindChips(options.kind, { k -> vm.updateListOptions { it.copy(kind = k) } })
            }
            val searchAllOn by vm.searchAll.collectAsStateWithLifecycle()
            val groups by vm.searchGroups.collectAsStateWithLifecycle()
            if (searchAllOn && query.isNotBlank()) {
                SearchAcrossDevices(groups, query, onOpen = { v -> vm.openFile(v) })
                return@Column
            }

            val list = videos
            when {
                list == null -> Unit
                list.isEmpty() && entry?.online == false -> EmptyState(
                    Icons.Rounded.CloudOff, "${entry.name} is offline",
                    "This peer isn't reachable on your network right now. It will reappear automatically when it is.",
                )
                list.isEmpty() && query.isNotBlank() -> EmptyState(Icons.Rounded.Search, "No matches", "Nothing titled \"$query\" here.")
                list.isEmpty() && options.filter != app.stillwater.ui.library.QuickFilter.ALL -> EmptyState(
                    Icons.Rounded.Search, "Nothing matches \"${options.filter.label}\"", "Try another filter.",
                ) { TextButton(onClick = { vm.updateListOptions { it.copy(filter = app.stillwater.ui.library.QuickFilter.ALL) } }) { Text("Show all") } }
                list.isEmpty() && options.kind != null -> EmptyState(
                    Icons.Rounded.Search, "No files of this kind here", "Try another type.",
                ) { TextButton(onClick = { vm.updateListOptions { it.copy(kind = null) } }) { Text("Show all") } }
                list.isEmpty() && readOnly -> EmptyState(Icons.Rounded.Wifi, "Nothing here", "This peer has no files in this view.")
                list.isEmpty() -> EmptyState(
                    Icons.Rounded.VideoLibrary, "Your library is empty",
                    "Paste a link or pick videos, PDFs and other files from your device. They're organized into folders and indexed for fast browsing.",
                ) { TextButton(onClick = { adding = true }) { Text("Add your first file") } }
                else -> {
                    val continueList by vm.continueWatching.collectAsStateWithLifecycle()
                    val showContinue = filter == FolderFilter.All && query.isBlank() && continueList.isNotEmpty() &&
                        selection.isEmpty() && options.filter == app.stillwater.ui.library.QuickFilter.ALL
                    VideoGrid(
                        list,
                        onOpen = { v ->
                            if (selection.isNotEmpty()) vm.toggleSelect(v.id)
                            else vm.openFile(v, queue = list.filter { it.status == app.stillwater.core.model.IngestStatus.READY && it.kind == app.stillwater.core.model.FileKind.VIDEO }.map { it.id })
                        },
                        view = options.view,
                        selection = selection,
                        onLongPress = { v -> vm.toggleSelect(v.id) },
                        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
                        header = if (showContinue) ({
                            app.stillwater.ui.library.ContinueWatchingRow(
                                continueList, onOpen = { v -> vm.openFile(v) },
                                modifier = Modifier.padding(bottom = 4.dp),
                            )
                        }) else null,
                    )
                }
            }
        }
    }

    val rolePrompt by vm.rolePrompt.collectAsStateWithLifecycle()
    val sharePrompt by vm.sharePrompt.collectAsStateWithLifecycle()
    sharePrompt?.let { prompt ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { vm.answerSharePrompt(null) },
            containerColor = Sw.Sidebar,
            title = { Text("Share recordings too?") },
            text = {
                Text(
                    (if (prompt.fileIds.size == 1) "This file has " else "These files have ") +
                        "${prompt.recordingCount} recording${if (prompt.recordingCount == 1) "" else "s"}. Audio is only shared if you choose to.",
                    style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim,
                )
            },
            confirmButton = { TextButton(onClick = { vm.answerSharePrompt(true) }) { Text(prompt.withRecordingsLabel) } },
            dismissButton = {
                androidx.compose.foundation.layout.Row {
                    TextButton(onClick = { vm.answerSharePrompt(null) }) { Text("Cancel") }
                    TextButton(onClick = { vm.answerSharePrompt(false) }) { Text(prompt.fileOnlyLabel) }
                }
            },
        )
    }
    rolePrompt?.let { ids ->
        app.stillwater.ui.library.RoleDialog(
            title = if (ids.size == 1) "What type of file is this?" else "What type are these ${ids.size} PDFs?",
            allowClear = false, onPick = vm::answerRolePrompt, onDismiss = { vm.answerRolePrompt(null) },
        )
    }
    val downloadPrefs by appContainer().downloadSettings.value.collectAsStateWithLifecycle()
    if (adding) {
        AddVideoSheet(
            initialUrl = addInitialUrl,
            folders = folders,
            initialFolderId = (filter as? FolderFilter.InFolder)?.id,
            preview = linkPreview,
            onUrlChanged = vm::previewLink,
            onDismiss = { adding = false; addInitialUrl = ""; vm.clearPreview() },
            onAddLink = vm::addLink,
            onAddPlaylist = vm::addPlaylist,
            onSubscribe = vm::subscribe,
            defaultQuality = downloadPrefs.defaultQuality,
            onAddFiles = vm::addFiles,
        )
    }
}

/** Results grouped by device, each under its own header. */
@Composable
private fun SearchAcrossDevices(groups: List<AppViewModel.SearchGroup>, query: String, onOpen: (FileCard) -> Unit) {
    if (groups.isEmpty()) {
        EmptyState(Icons.Rounded.Search, "No matches on any device", "Nothing titled \"$query\" on this device or your online devices.")
        return
    }
    androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
        columns = androidx.compose.foundation.lazy.grid.GridCells.Adaptive(172.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 96.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        groups.forEach { g ->
            item(key = "h-" + g.source.id, span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 8.dp)) {
                    SourceAvatar(g.source, selected = false, size = 28.dp)
                    Text(
                        "${g.source.name} · ${g.results.size}", style = MaterialTheme.typography.titleSmall,
                        modifier = Modifier.padding(start = 10.dp),
                    )
                    if (g.source.id != SourceId.ThisDevice) {
                        Text("  streamed", style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
                    }
                }
            }
            g.results.forEach { v ->
                item(key = "${g.source.id}/${v.id}") { app.stillwater.ui.library.VideoCardView(v, onClick = { onOpen(v) }) }
            }
        }
    }
}

@Composable
private fun SearchField(query: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    TextField(
        value = query,
        onValueChange = onChange,
        modifier = modifier.height(48.dp),
        singleLine = true,
        placeholder = { Text("Search", color = Sw.TextMuted) },
        leadingIcon = { Icon(Icons.Rounded.Search, null, tint = Sw.TextMuted) },
        trailingIcon = if (query.isNotEmpty()) ({
            IconButton(onClick = { onChange("") }) { Icon(Icons.Rounded.Close, "Clear", tint = Sw.TextMuted) }
        }) else null,
        shape = MaterialTheme.shapes.medium,
        textStyle = MaterialTheme.typography.bodyMedium,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = Sw.Rail, unfocusedContainerColor = Sw.Rail,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun FolderChips(
    folders: FolderOverview?,
    tags: List<app.stillwater.data.local.TagSummary>,
    filter: FolderFilter,
    readOnly: Boolean,
    onSelect: (FolderFilter) -> Unit,
    onNewFolder: () -> Unit,
    sandboxes: List<app.stillwater.ai.sandbox.SandboxEntity> = emptyList(),
    onOpenSandbox: (String) -> Unit = {},
) {
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = Sw.Card, labelColor = Sw.TextDim,
        selectedContainerColor = Sw.Elevated, selectedLabelColor = Sw.Text,
    )
    LazyRow(
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { FilterChip(filter == FolderFilter.All, { onSelect(FolderFilter.All) }, { Text("All") }, colors = chipColors, border = null) }
        item { FilterChip(filter == FolderFilter.Unsorted, { onSelect(FolderFilter.Unsorted) }, { Text("Unsorted") }, colors = chipColors, border = null) }
        if (!readOnly) {
            item { FilterChip(filter == FolderFilter.Favorites, { onSelect(FolderFilter.Favorites) }, { Text("Favourites") },
                leadingIcon = { Icon(Icons.Rounded.Star, null, Modifier.size(16.dp)) }, colors = chipColors, border = null) }
            items(tags, key = { "tag-" + it.id }) { t ->
                FilterChip(filter == FolderFilter.Tagged(t.id), { onSelect(FolderFilter.Tagged(t.id)) }, { Text("#" + t.name) }, colors = chipColors, border = null)
            }
        }
        items(folders?.folders.orEmpty(), key = { it.id }) { f ->
            FilterChip(
                filter == FolderFilter.InFolder(f.id), { onSelect(FolderFilter.InFolder(f.id)) }, { Text(f.name) },
                leadingIcon = { Icon(Icons.Rounded.Folder, null, Modifier.size(16.dp)) },
                colors = chipColors, border = null,
            )
        }
        if (!readOnly) {
            item {
                FilterChip(false, onNewFolder, { Text("New folder") },
                    leadingIcon = { Icon(Icons.Rounded.CreateNewFolder, null, Modifier.size(16.dp)) },
                    colors = chipColors, border = null)
            }
        }
        items(sandboxes, key = { "sandbox-" + it.id }) { sandbox ->
            FilterChip(
                false, { onOpenSandbox(sandbox.id) }, { Text(sandbox.name) },
                leadingIcon = { Icon(Icons.Rounded.Inventory2, "Sandbox", Modifier.size(16.dp)) },
                colors = chipColors, border = null,
            )
        }
    }
}

// ---------------------------------------------------------------- compact (phone portrait)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompactLibrary(vm: AppViewModel, onChat: (() -> Unit)?, toolsMenu: @Composable () -> Unit) {
    val tags by vm.tags.collectAsStateWithLifecycle()
    val drawer = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val sources by vm.sources.collectAsStateWithLifecycle()
    val selected by vm.selected.collectAsStateWithLifecycle()
    val folders by vm.folders.collectAsStateWithLifecycle()
    val filter by vm.filter.collectAsStateWithLifecycle()
    val query by vm.query.collectAsStateWithLifecycle()
    val entry = sources.firstOrNull { it.id == selected }
    val readOnly = selected != SourceId.ThisDevice
    var searching by rememberSaveable { mutableStateOf(false) }
    var dialog by remember { mutableStateOf<FolderDialog?>(null) }
    val sandboxes by vm.sandboxes.collectAsStateWithLifecycle()

    ModalNavigationDrawer(
        drawerState = drawer,
        drawerContent = {
            ModalDrawerSheet(drawerContainerColor = Sw.Sidebar, drawerShape = RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp)) {
                Row(Modifier.fillMaxHeight()) {
                    // Mini rail inside the drawer: same mental model as the wide layout.
                    Column(
                        Modifier.width(72.dp).fillMaxHeight().background(Sw.Rail).padding(vertical = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        sources.forEach { e ->
                            SourceButton(e, e.id == selected, size = 46.dp) { vm.selectSource(e.id) }
                        }
                        Spacer(Modifier.weight(1f))
                        RailButton(Icons.Rounded.Settings, "Settings", active = false) {
                            scope.launch { drawer.close() }
                            vm.open(Screen.Settings())
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        SidebarHeader(entry)
                        HorizontalDivider(color = Sw.Rail)
                        FolderList(
                            folders, filter, readOnly,
                            onSelect = { vm.selectFolder(it); scope.launch { drawer.close() } },
                            onNew = { dialog = FolderDialog.Create },
                            onRename = { id, name -> dialog = FolderDialog.Rename(id, name) },
                            onDelete = { id, name -> dialog = FolderDialog.Delete(id, name) },
                            tags = tags,
                            onRenameTag = { id, name -> dialog = FolderDialog.RenameTag(id, name) },
                            onDeleteTag = { id, name -> dialog = FolderDialog.DeleteTag(id, name) },
                            sandboxes = sandboxes,
                            onOpenSandbox = { scope.launch { drawer.close() }; vm.open(Screen.Sandbox(it)) },
                        )
                    }
                }
            }
        },
    ) {
        Column(Modifier.fillMaxSize().background(Sw.Content)) {
            TopAppBar(
                navigationIcon = {
                    IconButton(onClick = { scope.launch { drawer.open() } }) { Icon(Icons.Rounded.Menu, "Sources and folders") }
                },
                title = {
                    if (searching) {
                        SearchField(query, vm::setQuery, Modifier.fillMaxWidth())
                    } else {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            entry?.let { SourceAvatar(it, selected = true, size = 30.dp) }
                            Column(Modifier.padding(start = 10.dp)) {
                                Text(entry?.name ?: "", style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                Text(
                                    filterTitle(filter, folders, tags) + if (readOnly) " · streamed" else "",
                                    style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted,
                                )
                            }
                        }
                    }
                },
                actions = {
                    val queued by vm.queueCount.collectAsStateWithLifecycle()
                    onChat?.let { ChatAction(it) }
                    if (!searching) toolsMenu()
                    if (!searching) {
                        IconButton(onClick = { vm.open(Screen.Downloads) }) {
                            BadgedBox(badge = { if (queued > 0) Badge(containerColor = Sw.Accent, contentColor = Sw.OnAccent) { Text("$queued") } }) {
                                Icon(Icons.Rounded.Download, "Downloads")
                            }
                        }
                    }
                    IconButton(onClick = { if (searching) vm.setQuery(""); searching = !searching }) {
                        Icon(if (searching) Icons.Rounded.Close else Icons.Rounded.Search, "Search")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Sw.Sidebar),
            )
            Surface(color = Sw.Content, modifier = Modifier.weight(1f)) {
                LibraryPane(vm, entry, readOnly, showFolderChips = true, onNewFolder = { dialog = FolderDialog.Create }, showHeader = false)
            }
        }
    }
    FolderDialogs(dialog, onDismiss = { dialog = null }, vm = vm)
}

// ---------------------------------------------------------------- folder dialogs

private sealed interface FolderDialog {
    data object Create : FolderDialog
    data class Rename(val id: Long, val name: String) : FolderDialog
    data class Delete(val id: Long, val name: String) : FolderDialog
    data class RenameTag(val id: Long, val name: String) : FolderDialog
    data class DeleteTag(val id: Long, val name: String) : FolderDialog
}

@Composable
private fun FolderDialogs(dialog: FolderDialog?, onDismiss: () -> Unit, vm: AppViewModel) {
    when (dialog) {
        null -> Unit
        FolderDialog.Create -> NameDialog("New folder", "", "Create", onDismiss) { vm.createFolder(it); onDismiss() }
        is FolderDialog.Rename -> NameDialog("Rename folder", dialog.name, "Save", onDismiss) { vm.renameFolder(dialog.id, it); onDismiss() }
        is FolderDialog.RenameTag -> NameDialog("Rename tag", dialog.name, "Save", onDismiss) { vm.renameTag(dialog.id, it); onDismiss() }
        is FolderDialog.DeleteTag -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Delete tag \"${dialog.name}\"?") },
            text = { Text("The tag is removed from all files. The files themselves are kept.") },
            confirmButton = { TextButton(onClick = { vm.deleteTag(dialog.id); onDismiss() }) { Text("Delete", color = Sw.Danger) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
        is FolderDialog.Delete -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Delete \"${dialog.name}\"?") },
            text = { Text("The folder is removed. Its files are kept and moved to Unsorted.") },
            confirmButton = { TextButton(onClick = { vm.deleteFolder(dialog.id); onDismiss() }) { Text("Delete", color = Sw.Danger) } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
}

@Composable
fun NameDialog(title: String, initial: String, confirm: String, onDismiss: () -> Unit, onConfirm: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(text, { text = it }, singleLine = true, shape = MaterialTheme.shapes.medium) },
        confirmButton = { TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        containerColor = Sw.Sidebar,
    )
}
