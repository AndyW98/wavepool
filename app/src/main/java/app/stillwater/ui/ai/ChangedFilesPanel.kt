package app.stillwater.ui.ai

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import app.stillwater.ai.diff.ChangeStatus
import app.stillwater.ai.diff.ChangedFile
import app.stillwater.ai.diff.ChangesOutcome
import app.stillwater.ai.diff.DiffFile
import app.stillwater.ai.diff.DiffLine
import app.stillwater.ai.diff.DiffLineKind
import app.stillwater.ai.diff.DiffScope
import app.stillwater.ai.diff.Diffs
import app.stillwater.ai.diff.SideBySideRow
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SwSegmented
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** What the panel's controls call back into; kept in one value so [ChangedFilesPanelContent] is stateless. */
internal data class ChangedFilesActions(
    val onRefresh: () -> Unit = {},
    val onSelectSide: (DiffSide) -> Unit = {},
    val onSelectFile: (ChangedFile) -> Unit = {},
    val onToggleWhitespace: (Boolean) -> Unit = {},
    val onToggleSideBySide: (Boolean) -> Unit = {},
)

/**
 * #104: the read-only changed-files and diff viewer for a chat's active worktree, or its sandbox folder when it
 * has no active worktree. It never edits the index or files (no stage/discard buttons), and it is standalone so
 * #91 can mount it inside the code workspace without the panel knowing about `ProjectWorkspace`.
 *
 * It refreshes on [refreshKey] changes (for example an agent task's steps), when the screen resumes, every
 * [REFRESH_INTERVAL_MS] while resumed (so terminal or file-editor edits appear), and on **Refresh**. Loads are
 * cancelled/restarted rather than overlapped, and the panel is read-only so inspecting a diff never touches the
 * chat session or its draft.
 *
 * The repository is read where the chat runs: on this phone, or on its Termux or paired computer (#164).
 */
@Composable
internal fun ChangedFilesPanel(
    chatId: String,
    sandboxId: String?,
    refreshKey: Any? = null,
    modifier: Modifier = Modifier,
    /** Tests and #91 can pass the manager explicitly; otherwise the app's [app.stillwater.AppContainer.diffs]. */
    diffs: Diffs? = null,
    /** Opens with this changed file selected when it exists in the loaded status. */
    initialFile: ChangedFile? = null,
) {
    val manager = diffs ?: appContainer().diffs
    var state by remember(chatId, sandboxId) {
        mutableStateOf(
            ChangedFilesUiState(
                side = initialFile?.let(::sideFor) ?: DiffSide.UNSTAGED,
                selectedKey = initialFile?.key,
                refreshing = true,
            ),
        )
    }
    var activeScope by remember(chatId, sandboxId) { mutableStateOf<DiffScope?>(null) }
    var refreshNonce by remember(chatId, sandboxId) { mutableStateOf(0) }
    var changesVersion by remember(chatId, sandboxId) { mutableStateOf(0) }
    var resumedOnce by remember(chatId, sandboxId) { mutableStateOf(false) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(initialFile) {
        if (initialFile != null) {
            state = state.withSide(sideFor(initialFile)).copy(selectedKey = initialFile.key)
        }
    }

    // Cheap periodic refresh only while visible/resumed; also refreshes on returning from a pause.
    LaunchedEffect(lifecycle, chatId, sandboxId) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            if (resumedOnce) {
                if (!state.refreshing) refreshNonce++
            } else {
                resumedOnce = true
            }
            while (true) {
                delay(if (activeScope?.host != null) HOST_REFRESH_INTERVAL_MS else REFRESH_INTERVAL_MS)
                if (!state.refreshing) refreshNonce++
            }
        }
    }

    // One load at a time: changing any key cancels the previous effect, so loads never overlap.
    LaunchedEffect(chatId, sandboxId, refreshKey, refreshNonce) {
        state = state.copy(refreshing = true)
        val outcome = manager.loadChanges(chatId, sandboxId)
        activeScope = (outcome as? ChangesOutcome.Loaded)?.scope
        state = state.withChanges(outcome)
        changesVersion++
    }

    val selected = state.selected
    val selectedSide = state.side
    LaunchedEffect(activeScope, selected, selectedSide, state.ignoreWhitespace, changesVersion) {
        val scope = activeScope
        val file = selected
        if (scope == null || file == null) {
            state = state.copy(diff = DiffPaneState.None, loadingDiff = false)
            return@LaunchedEffect
        }
        val ignoreWhitespace = state.ignoreWhitespace
        state = state.copy(
            loadingDiff = true,
            diff = if (state.diff is DiffPaneState.Ready) state.diff else DiffPaneState.Loading,
        )
        val outcome = manager.loadDiff(scope, file, ignoreWhitespace)
        if (state.selected?.key == file.key && state.side == selectedSide && state.ignoreWhitespace == ignoreWhitespace) {
            state = state.copy(diff = diffPaneState(outcome), loadingDiff = false)
        }
    }

    val actions = ChangedFilesActions(
        onRefresh = { if (!state.refreshing) refreshNonce++ },
        onSelectSide = { state = state.withSide(it) },
        onSelectFile = { file ->
            state = state.copy(
                selectedKey = file.key,
                diff = if (file.key == state.selectedKey) state.diff else DiffPaneState.None,
                loadingDiff = false,
            )
        },
        onToggleWhitespace = { ignore ->
            state = state.copy(ignoreWhitespace = ignore, diff = DiffPaneState.None, loadingDiff = false)
        },
        onToggleSideBySide = { enabled -> state = state.copy(sideBySide = enabled) },
    )
    ChangedFilesPanelContent(state, actions, modifier)
}

/** The stateless panel UI; pure state comes from [ChangedFilesUiState]. */
@Composable
internal fun ChangedFilesPanelContent(
    state: ChangedFilesUiState,
    actions: ChangedFilesActions,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().testTag("changed-files-panel"),
        color = Sw.Card,
        contentColor = Sw.Text,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, Sw.Hairline),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth >= SIDE_BY_SIDE_MIN_WIDTH_DP.dp
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                ChangedFilesHeader(state, actions, wide)
                when (state.phase) {
                    ChangesPhase.LOADING -> Text(
                        "Checking changed files…",
                        Modifier.testTag("changed-files-loading"),
                        style = MaterialTheme.typography.bodySmall,
                        color = Sw.TextDim,
                    )
                    ChangesPhase.UNAVAILABLE -> NoticeText(
                        state.message ?: "Changed files are unavailable.",
                        "changed-files-unavailable",
                    )
                    ChangesPhase.ERROR -> NoticeText(
                        "Couldn't refresh changes: ${state.message ?: "unknown error"}.",
                        "changed-files-error",
                    )
                    ChangesPhase.READY -> ChangedFilesReady(state, actions, wide)
                }
            }
        }
    }
}

@Composable
private fun ChangedFilesHeader(
    state: ChangedFilesUiState,
    actions: ChangedFilesActions,
    wide: Boolean,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    "Changed files",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.semantics { heading() },
                )
                state.scopeLine?.let { scope ->
                    Text(
                        scope,
                        Modifier.testTag("changed-files-scope"),
                        style = MaterialTheme.typography.bodySmall,
                        color = Sw.TextDim,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            TextButton(
                enabled = !state.refreshing,
                modifier = Modifier.testTag("changed-files-refresh"),
                onClick = actions.onRefresh,
            ) {
                Text(if (state.refreshing && state.phase == ChangesPhase.READY) "Refreshing…" else "Refresh")
            }
        }
        if (state.phase == ChangesPhase.READY) {
            Text(
                state.summaryLine,
                Modifier.testTag("changed-files-summary"),
                style = MaterialTheme.typography.bodySmall,
                color = Sw.TextDim,
            )
            SwSegmented(
                options = listOf(DiffSide.UNSTAGED, DiffSide.STAGED),
                selected = state.side,
                onSelect = actions.onSelectSide,
                label = { side ->
                    val count = if (side == DiffSide.UNSTAGED) state.unstagedCount else state.stagedCount
                    "${side.label} ($count)"
                },
                modifier = Modifier.testTag("changed-files-side"),
            )
            DiffToggles(state, actions, wide)
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DiffToggles(
    state: ChangedFilesUiState,
    actions: ChangedFilesActions,
    wide: Boolean,
) {
    val chipColors = FilterChipDefaults.filterChipColors(
        containerColor = Sw.Sidebar,
        labelColor = Sw.TextDim,
        selectedContainerColor = Sw.Elevated,
        selectedLabelColor = Sw.Text,
    )
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = state.ignoreWhitespace,
                onClick = { actions.onToggleWhitespace(!state.ignoreWhitespace) },
                label = { Text("Ignore whitespace") },
                modifier = Modifier.testTag("diff-whitespace-toggle"),
                colors = chipColors,
                border = null,
            )
            FilterChip(
                selected = state.sideBySide && wide,
                onClick = { if (wide) actions.onToggleSideBySide(!state.sideBySide) },
                enabled = wide,
                label = { Text("Side by side") },
                modifier = Modifier.testTag("diff-side-by-side-toggle"),
                colors = chipColors,
                border = null,
            )
        }
        if (!wide) {
            Text(
                SIDE_BY_SIDE_NEEDS_WIDTH,
                style = MaterialTheme.typography.bodySmall,
                color = Sw.TextMuted,
            )
        }
    }
}

@Composable
private fun ChangedFilesReady(
    state: ChangedFilesUiState,
    actions: ChangedFilesActions,
    wide: Boolean,
) {
    if (!state.hasChanges) {
        Text(
            NO_CHANGES_MESSAGE,
            Modifier.testTag("changed-files-empty"),
            style = MaterialTheme.typography.bodyMedium,
            color = Sw.TextDim,
        )
        return
    }
    if (wide) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FileListPane(state, actions, Modifier.width(240.dp).heightIn(min = 180.dp, max = 480.dp))
            DiffPane(state, wide, Modifier.weight(1f).heightIn(min = 180.dp, max = 480.dp))
        }
    } else {
        // Phones scroll the whole panel so the header, file list and diff can't clip each other on short screens.
        Column(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FileListPane(state, actions, Modifier.fillMaxWidth().heightIn(max = 220.dp))
            DiffPane(state, wide, Modifier.fillMaxWidth().heightIn(min = 160.dp, max = 420.dp))
        }
    }
}

@Composable
private fun FileListPane(
    state: ChangedFilesUiState,
    actions: ChangedFilesActions,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.testTag("changed-files-list"),
        color = Sw.Sidebar,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, Sw.Hairline),
    ) {
        val files = state.files
        if (files.isEmpty()) {
            Box(Modifier.fillMaxWidth().padding(10.dp)) {
                Text(
                    if (state.side == DiffSide.STAGED) "No staged changes." else "No unstaged changes.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Sw.TextMuted,
                )
            }
        } else {
            LazyColumn(Modifier.fillMaxWidth(), contentPadding = PaddingValues(vertical = 4.dp)) {
                items(files.size) { index ->
                    val file = files[index]
                    FileRow(file, file.key == state.selected?.key) { actions.onSelectFile(file) }
                }
            }
        }
    }
}

@Composable
private fun FileRow(file: ChangedFile, selected: Boolean, onClick: () -> Unit) {
    val badgeColor = statusColor(file.status)
    Column(
        Modifier.fillMaxWidth()
            .background(if (selected) Sw.CardHigh else Sw.Sidebar)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = "${file.status.label} ${file.displayPath}" }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            StatusBadge(file.status, badgeColor)
            if (file.untracked) {
                Text("Untracked", style = MaterialTheme.typography.labelSmall, color = Sw.TextMuted)
            }
            Spacer(Modifier.weight(1f))
            val stats = fileStats(file)
            if (stats.isNotEmpty()) {
                Text(stats, style = MaterialTheme.typography.labelMedium, color = Sw.TextMuted)
            }
        }
        Text(
            file.displayPath,
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = if (selected) Sw.Text else Sw.TextDim,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StatusBadge(status: ChangeStatus, color: Color) {
    Surface(
        color = Sw.Card,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, color.copy(alpha = .55f)),
    ) {
        Text(
            status.label,
            Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
            style = MaterialTheme.typography.labelSmall,
            color = color,
        )
    }
}

@Composable
private fun DiffPane(
    state: ChangedFilesUiState,
    wide: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.testTag("diff-pane"),
        color = Sw.Sidebar,
        shape = MaterialTheme.shapes.small,
        border = BorderStroke(1.dp, Sw.Hairline),
    ) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val file = state.selected
            if (file == null) {
                Text(
                    "Select a changed file to see its diff.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Sw.TextMuted,
                )
                return@Column
            }
            val language = remember(file.path) { languageForPath(file.path) }
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    file.displayPath,
                    Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                StatusBadge(file.status, statusColor(file.status))
            }
            val stats = fileStats(file)
            if (stats.isNotEmpty() || file.status == ChangeStatus.CONFLICT) {
                Text(
                    buildString {
                        if (stats.isNotEmpty()) append(stats)
                        if (file.status == ChangeStatus.CONFLICT) {
                            if (isNotEmpty()) append(" · ")
                            append("Conflict: showing combined diff")
                        }
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = Sw.TextDim,
                )
            }
            if (state.loadingDiff && state.diff is DiffPaneState.Ready) {
                Text("Updating diff…", style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
            }
            when (val diff = state.diff) {
                DiffPaneState.None -> Text(
                    if (state.loadingDiff) "Loading diff…" else "Select a changed file to see its diff.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Sw.TextMuted,
                )
                DiffPaneState.Loading -> Text(
                    "Loading diff…",
                    Modifier.testTag("diff-loading"),
                    style = MaterialTheme.typography.bodySmall,
                    color = Sw.TextMuted,
                )
                is DiffPaneState.Large -> FallbackNotice(
                    LARGE_DIFF_MESSAGE,
                    "${diff.path} is too large to show here. Open it in Files or a terminal to inspect it.",
                    "diff-large",
                )
                is DiffPaneState.Binary -> FallbackNotice(
                    BINARY_FILE_MESSAGE,
                    "${diff.path} isn't text, so there's no line-by-line diff to show.",
                    "diff-binary",
                )
                is DiffPaneState.Unavailable -> FallbackNotice(
                    "Diff unavailable",
                    diff.reason,
                    "diff-unavailable",
                )
                is DiffPaneState.Failed -> FallbackNotice(
                    "Couldn't load the diff",
                    diff.reason,
                    "diff-failed",
                )
                is DiffPaneState.Ready -> DiffBody(
                    diff = diff.file,
                    sideBySide = state.sideBySide && wide,
                    language = language,
                )
            }
        }
    }
}

@Composable
private fun FallbackNotice(title: String, body: String, tag: String) {
    Column(
        Modifier.fillMaxWidth().testTag(tag),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(title, style = MaterialTheme.typography.titleSmall, color = Sw.Warning)
        Text(body, style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
    }
}

@Composable
private fun NoticeText(message: String, tag: String) {
    Text(
        message,
        Modifier.fillMaxWidth().testTag(tag),
        style = MaterialTheme.typography.bodyMedium,
        color = Sw.TextDim,
    )
}

@Composable
private fun DiffBody(diff: DiffFile, sideBySide: Boolean, language: String?) {
    if (diff.hunks.isEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            diff.meta.take(20).forEach { line ->
                Text(
                    line,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = Sw.TextDim,
                )
            }
            Text(
                "No textual changes to show.",
                Modifier.testTag("diff-no-text"),
                style = MaterialTheme.typography.bodySmall,
                color = Sw.TextMuted,
            )
        }
        return
    }
    val rows = remember(diff, sideBySide) { if (sideBySide) sideBySideItems(diff) else unifiedItems(diff) }
    val starts = remember(rows) { hunkStartIndexes(rows) }
    val listState = rememberLazyListState()
    LaunchedEffect(diff) {
        listState.scrollToItem(0)
    }
    var hunkIndex by remember(diff, sideBySide) { mutableStateOf<Int?>(null) }
    val coroutineScope = rememberCoroutineScope()
    val scrollToHunk = { index: Int ->
        hunkIndex = index
        starts.getOrNull(index)?.let { item ->
            coroutineScope.launch { listState.animateScrollToItem(item) }
        }
    }
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            "${diff.additions} added · ${diff.deletions} removed",
            Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = Sw.TextDim,
        )
        TextButton(
            enabled = previousHunkIndex(hunkIndex, diff.hunks.size) != null,
            modifier = Modifier.testTag("diff-previous-hunk"),
            onClick = { previousHunkIndex(hunkIndex, diff.hunks.size)?.let { scrollToHunk(it) } },
        ) { Text("Previous hunk") }
        TextButton(
            enabled = nextHunkIndex(hunkIndex, diff.hunks.size) != null,
            modifier = Modifier.testTag("diff-next-hunk"),
            onClick = { nextHunkIndex(hunkIndex, diff.hunks.size)?.let { scrollToHunk(it) } },
        ) { Text("Next hunk") }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxWidth().heightIn(min = 120.dp, max = 300.dp).testTag("diff-scroll"),
        contentPadding = PaddingValues(vertical = 2.dp),
    ) {
        items(rows.size) { index ->
            when (val item = rows[index]) {
                is DiffRenderItem.HunkHeader -> HunkHeaderRow(item)
                is DiffRenderItem.UnifiedLine -> UnifiedLineRow(item.line, language)
                is DiffRenderItem.SideBySide -> SideBySideRowView(item.row, language)
            }
        }
    }
}

@Composable
private fun HunkHeaderRow(item: DiffRenderItem.HunkHeader) {
    Text(
        item.hunk.header,
        Modifier.fillMaxWidth().background(Sw.CardHigh).padding(horizontal = 6.dp, vertical = 4.dp),
        style = MaterialTheme.typography.bodySmall.copy(
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
        ),
        color = Sw.Accent,
    )
}

@Composable
private fun UnifiedLineRow(line: DiffLine, language: String?) {
    if (line.kind == DiffLineKind.META) {
        Text(
            line.text,
            Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = Sw.TextMuted,
        )
        return
    }
    Row(
        Modifier.fillMaxWidth().background(lineBackground(line.kind)),
        verticalAlignment = Alignment.Top,
    ) {
        LineNumber(line.oldLine)
        LineNumber(line.newLine)
        Text(
            markerFor(line.kind),
            Modifier.width(12.dp).padding(vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = markerColor(line.kind),
            textAlign = TextAlign.Center,
        )
        LineContent(line.text, language, Modifier.weight(1f))
    }
}

@Composable
private fun SideBySideRowView(row: SideBySideRow, language: String?) {
    val left = row.left
    val right = row.right
    if (left == null && right == null) return
    if (right == null && left != null && left.kind == DiffLineKind.META) {
        Text(
            left.text,
            Modifier.fillMaxWidth().background(Sw.CardHigh).padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = Sw.TextMuted,
        )
        return
    }
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        SideBySideCell(left, useOldNumber = true, language = language, modifier = Modifier.weight(1f).fillMaxHeight())
        Spacer(Modifier.width(1.dp).fillMaxHeight().background(Sw.Hairline))
        SideBySideCell(right, useOldNumber = false, language = language, modifier = Modifier.weight(1f).fillMaxHeight())
    }
}

@Composable
private fun SideBySideCell(
    line: DiffLine?,
    useOldNumber: Boolean,
    language: String?,
    modifier: Modifier = Modifier,
) {
    if (line == null) {
        Spacer(modifier.background(Sw.Sidebar))
        return
    }
    if (line.kind == DiffLineKind.META) {
        Text(
            line.text,
            modifier.background(Sw.CardHigh).padding(horizontal = 6.dp, vertical = 2.dp),
            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
            color = Sw.TextMuted,
        )
        return
    }
    Row(modifier.background(lineBackground(line.kind)), verticalAlignment = Alignment.Top) {
        LineNumber(if (useOldNumber) line.oldLine else line.newLine)
        LineContent(line.text, language, Modifier.weight(1f))
    }
}

@Composable
private fun LineNumber(number: Int?) {
    Text(
        number?.toString().orEmpty(),
        Modifier.width(30.dp).padding(horizontal = 2.dp, vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        color = Sw.TextMuted,
        textAlign = TextAlign.End,
        maxLines = 1,
    )
}

@Composable
private fun LineContent(text: String, language: String?, modifier: Modifier = Modifier) {
    Text(
        highlightedLine(text, language),
        modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
        color = Sw.Text,
    )
}

@Composable
private fun highlightedLine(text: String, language: String?): AnnotatedString {
    val keyword = SpanStyle(color = Sw.Accent, fontWeight = FontWeight.SemiBold)
    val literal = SpanStyle(color = Sw.Warning)
    val comment = SpanStyle(color = Sw.TextDim)
    val tokens = remember(text, language) { chatCodeTokens(text, language) }
    return remember(text, tokens, keyword, literal, comment) {
        buildAnnotatedString {
            append(text)
            for (token in tokens) {
                val style = when (token.kind) {
                    ChatCodeTokenKind.KEYWORD -> keyword
                    ChatCodeTokenKind.LITERAL -> literal
                    ChatCodeTokenKind.COMMENT -> comment
                }
                addStyle(style, token.range.first, token.range.last + 1)
            }
        }
    }
}

@Composable
private fun statusColor(status: ChangeStatus): Color = when (status) {
    ChangeStatus.ADDED -> Sw.Online
    ChangeStatus.MODIFIED -> Sw.Warning
    ChangeStatus.DELETED -> Sw.Danger
    ChangeStatus.RENAMED, ChangeStatus.COPIED -> Sw.Accent
    ChangeStatus.TYPE_CHANGED -> Sw.TextDim
    ChangeStatus.CONFLICT -> Sw.Danger
}

@Composable
private fun lineBackground(lineKind: DiffLineKind): Color = when (lineKind) {
    DiffLineKind.ADDED -> Sw.Online.copy(alpha = .14f)
    DiffLineKind.DELETED -> Sw.Danger.copy(alpha = .14f)
    DiffLineKind.CONTEXT, DiffLineKind.META -> Sw.Sidebar
}

@Composable
private fun markerColor(kind: DiffLineKind): Color = when (kind) {
    DiffLineKind.ADDED -> Sw.Online
    DiffLineKind.DELETED -> Sw.Danger
    DiffLineKind.CONTEXT, DiffLineKind.META -> Sw.TextMuted
}

private fun markerFor(kind: DiffLineKind): String = when (kind) {
    DiffLineKind.ADDED -> "+"
    DiffLineKind.DELETED -> "-"
    DiffLineKind.CONTEXT, DiffLineKind.META -> " "
}

private fun fileStats(file: ChangedFile): String {
    val parts = buildList {
        file.additions?.let { add("+$it") }
        file.deletions?.let { add("−$it") }
    }
    return parts.joinToString(" ")
}
