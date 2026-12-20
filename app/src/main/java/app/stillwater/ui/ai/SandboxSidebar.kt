package app.stillwater.ui.ai

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.PushPin
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.components.rememberReducedMotion
import app.stillwater.ui.settings.SandboxSettingsDialog
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Rail width and the docked session list's width (iteration 11 design, #137). */
internal val SandboxRailWidth = 68.dp
internal val DockedSessionListWidth = 228.dp
private val OverlaySidebarWidth = 344.dp

/** Motion from the design's table: sheet or sidebar enter 250 ms emphasized decelerate, exit 200 ms accelerate. */
private val EmphasizedDecelerate = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)
private val EmphasizedAccelerate = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)

/**
 * The sandbox sidebar (#137): a rail of sandbox tiles (channels) beside the selected sandbox's conversations. Tapping
 * a tile only selects it (what the panel shows and where new chats go); long-press, its TalkBack action or the panel's
 * settings button opens the sandbox's settings. Opening a chat (or starting one) selects it, then calls [onChatOpened];
 * the chat keeps its sandbox.
 */
@Composable
internal fun SandboxSidebar(
    vm: ChatViewModel,
    openChatId: String?,
    placement: SidebarPlacement,
    onChatOpened: () -> Unit,
    /** The app's Settings at the rail's foot; null where another rail already has it (wide layouts). */
    onOpenAppSettings: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val sandboxes by vm.sandboxList.collectAsStateWithLifecycle(emptyList())
    val chats by vm.chats.collectAsStateWithLifecycle(emptyList())
    val tasks by vm.liveTasks.collectAsStateWithLifecycle()
    val selectedId by vm.sidebarSandboxId.collectAsStateWithLifecycle()
    val selected = sidebarSandbox(selectedId, sandboxes)
    val statuses = remember(chats, tasks) { sandboxStatuses(chats, tasks) }
    var settingsFor by rememberSaveable { mutableStateOf<String?>(null) }
    var creating by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = creating) { creating = false }
    Row(modifier.fillMaxHeight()) {
        SandboxRail(
            sandboxes, selected?.id, statuses,
            onSelect = { vm.selectSandbox(it); creating = false },
            onOpenSettings = { settingsFor = it },
            onAdd = { creating = true },
            onOpenAppSettings = onOpenAppSettings,
        )
        val panel = Modifier.fillMaxHeight().background(Sw.Sidebar)
            .let { if (placement == SidebarPlacement.DOCKED) it.width(DockedSessionListWidth) else it.weight(1f) }
        when {
            creating -> SandboxNamePane(panel, onCancel = { creating = false }, onCreate = {
                vm.addSandbox(it)
                creating = false
            })
            selected != null -> SessionPanel(
                vm, selected, chats, sandboxes, tasks, openChatId, compact = placement == SidebarPlacement.DOCKED,
                onChatOpened = onChatOpened, onOpenSettings = { settingsFor = selected.id }, modifier = panel,
            )
            else -> Box(panel)
        }
    }
    settingsFor?.let { id -> SandboxSettingsDialog(id) { settingsFor = null } }
}

@Composable
private fun SandboxNamePane(modifier: Modifier, onCancel: () -> Unit, onCreate: (String) -> Unit) {
    var name by rememberSaveable { mutableStateOf("") }
    Column(modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(NEW_SANDBOX, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Name") }, singleLine = true)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = onCancel) { Text("Cancel") }
            TextButton(enabled = name.isNotBlank(), onClick = { onCreate(name.trim()) }) { Text("Create") }
        }
    }
}

@Composable
private fun SandboxRail(
    sandboxes: List<SandboxEntity>,
    selectedId: String?,
    statuses: Map<String, SandboxStatus>,
    onSelect: (String) -> Unit,
    onOpenSettings: (String) -> Unit,
    onAdd: () -> Unit,
    onOpenAppSettings: (() -> Unit)?,
) {
    Column(
        Modifier.width(SandboxRailWidth).fillMaxHeight().background(Sw.Rail).padding(vertical = 8.dp)
            .semantics { contentDescription = SANDBOXES },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        LazyColumn(
            Modifier.weight(1f, fill = false),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            items(sandboxes, key = { it.id }) { sandbox ->
                SandboxTile(
                    sandbox, selected = sandbox.id == selectedId, status = statuses[sandbox.id] ?: SandboxStatus(),
                    onClick = { onSelect(sandbox.id) }, onOpenSettings = { onOpenSettings(sandbox.id) },
                )
            }
            item(key = "add") { AddSandboxTile(onAdd) }
        }
        Spacer(Modifier.weight(1f))
        if (onOpenAppSettings != null) {
            IconButton(onClick = onOpenAppSettings) { Icon(Icons.Outlined.Settings, "Settings", tint = Sw.TextDim) }
        }
    }
}

/**
 * One sandbox on the rail: its initials in a rounded tile, with an accent pill, fill and outline when selected and a
 * dot while a chat runs (accent) or waits for an approval (warning). Tap selects; long-press opens its settings, which
 * TalkBack also offers as the custom action "Sandbox settings".
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SandboxTile(
    sandbox: SandboxEntity,
    selected: Boolean,
    status: SandboxStatus,
    onClick: () -> Unit,
    onOpenSettings: () -> Unit,
) {
    Box(
        Modifier.width(SandboxRailWidth).height(52.dp)
            .combinedClickable(
                interactionSource = remember { MutableInteractionSource() }, indication = null,
                role = Role.Tab, onClickLabel = "Show chats", onLongClickLabel = SANDBOX_SETTINGS,
                onClick = onClick, onLongClick = onOpenSettings,
            )
            .semantics {
                contentDescription = "${sandbox.name} sandbox"
                stateDescription = sandboxTileState(selected, status)
                this.selected = selected
                customActions = listOf(CustomAccessibilityAction(SANDBOX_SETTINGS) { onOpenSettings(); true })
            },
        contentAlignment = Alignment.Center,
    ) {
        if (selected) Box(
            Modifier.align(Alignment.CenterStart).width(4.dp).height(24.dp)
                .clip(RoundedCornerShape(topEnd = 3.dp, bottomEnd = 3.dp)).background(Sw.Accent),
        )
        Box(Modifier.size(44.dp)) {
            Box(
                Modifier.fillMaxSize().clip(RoundedCornerShape(12.dp))
                    .background(if (selected) Sw.AccentDeep else Sw.Card)
                    .border(1.dp, if (selected) Sw.Accent else Sw.Hairline, RoundedCornerShape(12.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    sandboxInitials(sandbox.name), fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.titleSmall, color = if (selected) Sw.Accent else Sw.TextDim,
                )
            }
            if (status.any) Box(
                Modifier.align(Alignment.TopEnd).offset(3.dp, (-3).dp).size(12.dp).clip(CircleShape).background(Sw.Rail)
                    .padding(2.dp).clip(CircleShape)
                    .background(if (status.needsApproval > 0) Sw.Warning else Sw.Accent),
            )
        }
    }
}

@Composable
private fun AddSandboxTile(onAdd: () -> Unit) {
    Box(
        Modifier.width(SandboxRailWidth).height(52.dp).clickable(role = Role.Button, onClick = onAdd)
            .semantics { contentDescription = NEW_SANDBOX },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).border(1.dp, Sw.BorderStrong, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Add, null, tint = Sw.Accent) }
    }
}

/** The selected sandbox's conversations (the project view, #136): New chat, search, pinned and recent. */
@Composable
private fun SessionPanel(
    vm: ChatViewModel,
    sandbox: SandboxEntity,
    chats: List<AiChatEntity>,
    sandboxes: List<SandboxEntity>,
    tasks: Map<String, app.stillwater.ai.agent.LiveTask>,
    openChatId: String?,
    compact: Boolean,
    onChatOpened: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier,
) {
    var query by rememberSaveable(sandbox.id) { mutableStateOf("") }
    val results = remember(vm, query.trim()) { vm.searchChats(query) }
    val found by results.collectAsStateWithLifecycle(chats)
    val listed = remember(sandbox.id, found, sandboxes) { sandboxChats(sandbox.id, found, sandboxes) }
    Column(modifier) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 14.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                sandbox.name, Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium,
                maxLines = 1, overflow = TextOverflow.Ellipsis,
            )
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Outlined.Tune, "${sandbox.name} sandbox settings", tint = Sw.TextDim)
            }
        }
        HorizontalDivider(color = Sw.Hairline)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp)) {
            item(key = "new") {
                val label = newChatInLabel(sandbox.name)
                // A new chat in this sandbox, bound to it for life (#136).
                val newChat = { vm.newChatIn(sandbox.id, fromChatId = null, carryDraft = false); onChatOpened() }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(vertical = 4.dp).clip(RoundedCornerShape(8.dp))
                        .border(1.dp, Sw.BorderStrong, RoundedCornerShape(8.dp))
                        .clickable(role = Role.Button, onClick = newChat)
                        .clearAndSetSemantics { contentDescription = label; role = Role.Button; onClick { newChat(); true } }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.Add, null, Modifier.size(18.dp), tint = Sw.Accent)
                    Text(
                        if (compact) "New chat" else label, Modifier.padding(start = 8.dp), fontWeight = FontWeight.SemiBold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            item(key = "search") {
                OutlinedTextField(
                    query, { query = it }, Modifier.fillMaxWidth().padding(vertical = 6.dp),
                    placeholder = { Text(if (compact) "Search" else "Search ${sandbox.name} chats", color = Sw.TextMuted, maxLines = 1) },
                    singleLine = true, shape = RoundedCornerShape(8.dp), textStyle = MaterialTheme.typography.bodyMedium,
                )
            }
            if (listed.isEmpty) item(key = "empty") {
                Text(
                    if (query.isBlank()) "No chats in ${sandbox.name} yet." else "No matching chats.",
                    Modifier.padding(8.dp), style = MaterialTheme.typography.bodyMedium, color = Sw.TextDim,
                )
            }
            fun section(label: String, rows: List<AiChatEntity>, removed: Boolean = false) {
                if (rows.isEmpty()) return
                item(key = "label-$label") { SectionLabel(label, Modifier.padding(start = 8.dp, top = 8.dp, bottom = 4.dp)) }
                items(rows, key = { "$label-${it.id}" }) { chat ->
                    SessionRow(
                        chat, current = chat.id == openChatId, activity = chatActivity(tasks[chat.id]), compact = compact,
                        removed = removed, onClick = { vm.select(chat.id); onChatOpened() },
                    )
                }
            }
            section("Pinned", listed.pinned)
            section("Recent", listed.recent)
            section(SANDBOX_REMOVED, listed.removed, removed = true)
        }
    }
}

@Composable
private fun SessionRow(
    chat: AiChatEntity,
    current: Boolean,
    activity: ChatActivity?,
    compact: Boolean,
    removed: Boolean,
    onClick: () -> Unit,
) {
    val time = remember(chat.updatedAt) {
        android.text.format.DateUtils.getRelativeTimeSpanString(
            chat.updatedAt, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
            android.text.format.DateUtils.FORMAT_ABBREV_RELATIVE,
        ).toString()
    }
    val subline = listOfNotNull(time, activity?.label?.takeIf { compact }, SANDBOX_REMOVED.takeIf { removed }).joinToString(" · ")
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp))
            .then(if (current) Modifier.background(Sw.CardHigh) else Modifier)
            .clickable(onClickLabel = "Open chat", onClick = onClick)
            .semantics(mergeDescendants = true) { this.selected = current }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (chat.pinned) Icon(Icons.Rounded.PushPin, "Pinned", Modifier.size(14.dp), tint = Sw.TextMuted)
        Column(Modifier.weight(1f)) {
            Text(
                chat.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium,
                color = if (current) Sw.Accent else Sw.Text,
            )
            Text(subline, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (activity != null && !compact) StatusPill(activity)
    }
}

@Composable
internal fun StatusPill(activity: ChatActivity) {
    val color = if (activity == ChatActivity.NEEDS_APPROVAL) Sw.Warning else Sw.Accent
    Text(
        activity.label,
        Modifier.border(1.dp, color, RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp),
        style = MaterialTheme.typography.labelSmall, color = color, fontWeight = FontWeight.SemiBold,
    )
}

/**
 * The phone's sidebar over the chat (#137): hidden until [open]. Tapping the scrim or swiping the sidebar left closes
 * it. Enters in 250 ms and leaves in 200 ms; with reduced motion it appears and goes without sliding. A drag still
 * follows the finger (direct manipulation) but releasing jumps to the end state.
 */
@Composable
internal fun SidebarDrawer(open: Boolean, onClose: () -> Unit, content: @Composable (Modifier) -> Unit) {
    val reduced = rememberReducedMotion()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = minOf(OverlaySidebarWidth, maxWidth - 48.dp)
        AnimatedVisibility(
            open,
            enter = if (reduced) EnterTransition.None else fadeIn(tween(250, easing = EmphasizedDecelerate)),
            exit = if (reduced) ExitTransition.None else fadeOut(tween(200, easing = EmphasizedAccelerate)),
        ) {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.scrim.copy(alpha = .5f))
                    .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClose)
                    .clearAndSetSemantics {
                        contentDescription = CLOSE_SANDBOXES
                        onClick { onClose(); true }
                    },
            )
        }
        AnimatedVisibility(
            open,
            enter = if (reduced) EnterTransition.None else slideInHorizontally(tween(250, easing = EmphasizedDecelerate)) { -it },
            exit = if (reduced) ExitTransition.None else slideOutHorizontally(tween(200, easing = EmphasizedAccelerate)) { -it },
        ) {
            val drag = remember { Animatable(0f) }
            val scope = rememberCoroutineScope()
            val widthPx = with(LocalDensity.current) { width.toPx() }
            Box(
                Modifier.width(width).fillMaxHeight()
                    .offset { IntOffset(drag.value.roundToInt(), 0) }
                    .clip(RoundedCornerShape(topEnd = 16.dp, bottomEnd = 16.dp))
                    .draggable(
                        rememberDraggableState { delta -> scope.launch { drag.snapTo((drag.value + delta).coerceIn(-widthPx, 0f)) } },
                        Orientation.Horizontal,
                        onDragStopped = { velocity ->
                            if (drag.value < -widthPx / 3 || velocity < -1_000f) {
                                onClose()
                                if (reduced) drag.snapTo(0f)
                            } else if (reduced) drag.snapTo(0f) else drag.animateTo(0f, tween(200, easing = EmphasizedDecelerate))
                        },
                    )
                    .semantics { paneTitle = SANDBOXES },
            ) { content(Modifier.fillMaxSize()) }
        }
    }
}
