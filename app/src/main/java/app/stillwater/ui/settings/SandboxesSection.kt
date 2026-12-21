package app.stillwater.ui.settings

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.OnDeviceOnly
import app.stillwater.ai.sandbox.PhoneControlGrant
import app.stillwater.ai.sandbox.SandboxActivityLog
import app.stillwater.ai.sandbox.SandboxFileGrants
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.settings
import app.stillwater.ai.sandbox.SandboxLibraryAccess
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ui.ai.EditChatTextDialog
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SectionLabel
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.components.SwSelect
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Settings → AI → Sandboxes: every sandbox with its settings. Shown only while AI is on.
 * Tap a sandbox to open its settings; one is open at a time (Default at first).
 */
@Composable
internal fun SandboxesSection(
    sandboxId: String? = null,
    onOpenActivity: ((String) -> Unit)? = {},
) {
    val c = appContainer()
    val sandboxes by c.sandboxes.observe().collectAsStateWithLifecycle(emptyList())
    val scope = rememberCoroutineScope()
    var open by rememberSaveable { mutableStateOf<String?>(sandboxId ?: Sandboxes.DEFAULT_ID) }
    var creating by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var deleting by rememberSaveable { mutableStateOf<String?>(null) }
    var siteRuleError by remember { mutableStateOf<AiSettingsResult.Error?>(null) }
    LaunchedEffect(Unit) { c.sandboxes.ensureDefault() }
    val settingsVm = aiSettingsViewModel()
    val connections by c.db.ai().observeConnections().collectAsStateWithLifecycle(emptyList())
    val hosts by remember { c.executionHosts.observe() }.collectAsStateWithLifecycle(emptyList())
    val browserSupported = remember { c.browserSession.supported() }

    if (sandboxId == null) SectionLabel("Sandboxes", Modifier.padding(top = 12.dp))
    SettingsCard {
        if (sandboxId == null) Text(
            "Each chat belongs to a sandbox: a folder of its own and what the assistant may do there. " +
                "New sandboxes start with everything off. Approvals still apply on top. " +
                "Switch a chat's sandbox at the top of the chat.",
            style = MaterialTheme.typography.bodySmall,
            color = Sw.TextMuted,
        )
        sandboxes.filter { sandboxId == null || it.id == sandboxId }.forEachIndexed { index, sandbox ->
            if (index > 0) HorizontalDivider(color = Sw.Hairline)
            val expanded = sandboxId != null || open == sandbox.id
            Row(
                Modifier.fillMaxWidth().clickable(enabled = sandboxId == null) { open = if (expanded) null else sandbox.id }
                    .padding(vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(sandbox.name, style = MaterialTheme.typography.titleSmall)
                    Text(sandboxSummary(sandbox), style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                }
                if (sandboxId == null) Text(if (expanded) "▾" else "▸", color = Sw.TextDim)
            }
            if (expanded) {
                SandboxControls(
                    sandbox,
                    connections = connections,
                    onDefaultConnection = { scope.launch { c.sandboxes.setDefaultConnection(sandbox.id, it) } },
                    onNetwork = { scope.launch { c.sandboxes.setNetwork(sandbox.id, it) } },
                    onLibrary = { scope.launch { c.sandboxes.setLibraryAccess(sandbox.id, it) } },
                    onCode = { scope.launch { c.sandboxes.setCodeExecution(sandbox.id, it) } },
                    onBrowser = { scope.launch { c.sandboxes.setBrowser(sandbox.id, it) } },
                    onOnDeviceOnly = { scope.launch { c.sandboxes.setOnDeviceOnly(sandbox.id, it) } },
                    onPhoneControl = { scope.launch { c.sandboxes.setPhoneControl(sandbox.id, it) } },
                    onRename = { renaming = sandbox.id },
                    onActivity = onOpenActivity?.let { openActivity -> { openActivity(sandbox.id) } },
                    onDelete = { deleting = sandbox.id }.takeIf { sandboxId == null && sandbox.id != Sandboxes.DEFAULT_ID },
                    browserSupported = browserSupported,
                    siteRules = { AiSiteRules(settingsVm, sandbox.id, working = false) { siteRuleError = it } },
                    runsOn = {
                        app.stillwater.ui.ai.SandboxRunsOn(sandbox, hosts) { target ->
                            scope.launch { c.sandboxes.setExecutionTarget(sandbox.id, target) }
                        }
                    },
                )
                PersistentFileGrants(sandbox.id, c.sandboxFileGrants, c.sandboxActivity)
            }
        }
        siteRuleError?.let { Text(it.message, color = Sw.Danger) }
        if (sandboxId == null) {
            HorizontalDivider(color = Sw.Hairline)
            TextButton(onClick = { creating = true }) { Text("New sandbox") }
        }
    }

    if (creating) app.stillwater.ui.ai.NewSandboxDialog(onDismiss = { creating = false }) { name, config ->
        creating = false
        scope.launch { open = c.sandboxes.create(name, config).id }
    }
    sandboxes.firstOrNull { it.id == renaming }?.let { sandbox ->
        EditChatTextDialog("Rename sandbox", sandbox.name, "Name", "Save", singleLine = true, onDismiss = { renaming = null }) {
            renaming = null
            scope.launch { c.sandboxes.rename(sandbox.id, it) }
        }
    }
    sandboxes.firstOrNull { it.id == deleting }?.let { sandbox ->
        val chats by produceState<Int?>(null, sandbox.id) { value = c.db.ai().countChatsInSandbox(sandbox.id) }
        // Keeping the chats is the safe default; they stay as read-only "Sandbox removed" chats (#136).
        var alsoChats by rememberSaveable(sandbox.id) { mutableStateOf(false) }
        val hasChats = (chats ?: 0) > 0
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("Delete ${sandbox.name}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(deleteSandboxWarning(chats, alsoChats))
                    if (hasChats) Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .toggleable(alsoChats, role = Role.Checkbox) { alsoChats = it },
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Checkbox(alsoChats, onCheckedChange = null)
                        Text(deleteChatsTooLabel(chats ?: 0))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    val withChats = alsoChats
                    scope.launch { c.sandboxes.delete(sandbox.id, deleteChats = withChats) }
                }) { Text("Delete", color = Sw.Danger) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
}

@Composable
internal fun SandboxSettingsDialog(sandboxId: String, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Sandbox settings") },
        text = {
            Column(Modifier.heightIn(max = 480.dp).verticalScroll(rememberScrollState())) {
                SandboxesSection(sandboxId = sandboxId, onOpenActivity = null)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Done") } },
        containerColor = Sw.Sidebar,
    )
}

@Composable
private fun PersistentFileGrants(sandboxId: String, grants: SandboxFileGrants, activity: SandboxActivityLog) {
    val paths by remember(sandboxId, grants) { grants.paths(sandboxId) }.collectAsStateWithLifecycle(emptySet())
    val scope = rememberCoroutineScope()
    var pending by remember(sandboxId) { mutableStateOf<String?>(null) }
    var failed by remember(sandboxId) { mutableStateOf(emptySet<String>()) }
    val listedPaths = paths + failed
    if (listedPaths.isNotEmpty()) {
        Text("Persistent file access", style = MaterialTheme.typography.titleSmall)
        Text("Read-only access to the listed paths in this sandbox.", style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
        for (path in listedPaths.sorted()) {
            val retry = path in failed
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(path, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = Sw.TextDim)
                TextButton(
                    modifier = Modifier.semantics {
                        contentDescription = if (retry) "Retry revoking access to $path" else "Revoke access to $path"
                    },
                    enabled = pending == null,
                    onClick = {
                        pending = path
                        scope.launch {
                            try {
                                val revoked = withContext(NonCancellable) {
                                    val saved = grants.revoke(sandboxId, path)
                                    activity.owner(
                                        sandboxId, "revoke_file_read_grant", path,
                                        if (saved) ActivityOutcome.DONE else ActivityOutcome.FAILED,
                                        if (saved) "Persistent read grant revoked" else "Could not save revocation",
                                    )
                                    saved
                                }
                                failed = if (revoked) failed - path else failed + path
                            } finally {
                                pending = null
                            }
                        }
                    },
                ) { Text(if (retry) "Retry" else "Revoke") }
            }
        }
    }
    if (failed.isNotEmpty()) Text("Access is blocked until restart. Retry to save the revocation.", color = Sw.Danger)
}

internal fun deleteChatsTooLabel(chats: Int) = if (chats == 1) "Delete its 1 chat too" else "Delete its $chats chats too"

/**
 * What deleting a sandbox loses; [chats] is null while it is still being counted. With [deleteChats] false (the
 * checkbox unticked) the chats stay as read-only "Sandbox removed" chats.
 */
internal fun deleteSandboxWarning(chats: Int?, deleteChats: Boolean = true): String {
    val tail = "from this device, with its browser sign-ins and site exceptions. This can't be undone."
    if ((chats ?: 0) > 0 && !deleteChats) {
        val kept = if (chats == 1) "Its 1 chat stays as a read-only \"Sandbox removed\" chat; continue it in a new chat."
        else "Its $chats chats stay as read-only \"Sandbox removed\" chats; continue each in a new chat."
        return "This deletes the sandbox and every file in its folder $tail $kept"
    }
    val lost = when (chats) {
        null -> "the sandbox, its chats and every file in its folder"
        0 -> "the sandbox and every file in its folder (it has no chats)"
        1 -> "the sandbox, its 1 chat and every file in its folder"
        else -> "the sandbox, its $chats chats and every file in its folder"
    }
    return "This deletes $lost $tail"
}

@Composable
private fun SandboxControls(
    sandbox: SandboxEntity,
    connections: List<AiConnectionEntity>,
    onDefaultConnection: (String?) -> Unit,
    onNetwork: (SandboxSwitch) -> Unit,
    onLibrary: (SandboxLibraryAccess) -> Unit,
    onCode: (SandboxSwitch) -> Unit,
    onBrowser: (Boolean) -> Unit,
    onOnDeviceOnly: (Boolean) -> Unit,
    onPhoneControl: (PhoneControlGrant) -> Unit,
    onRename: () -> Unit,
    onActivity: (() -> Unit)?,
    /** Null for Default, which can't be deleted. */
    onDelete: (() -> Unit)?,
    /** Whether this phone's WebView can keep each sandbox's browser apart (#25); without it there is no browser. */
    browserSupported: Boolean = true,
    /** This sandbox's site exceptions (#25). */
    siteRules: @Composable () -> Unit = {},
    /** #128: where this sandbox's chats run. */
    runsOn: @Composable () -> Unit = {},
) {
    Column(Modifier.padding(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SandboxSettingFields(
            settings = sandbox.settings,
            defaultConnectionId = sandbox.defaultConnectionId,
            connections = connections,
            onDefaultConnection = onDefaultConnection,
            onNetwork = onNetwork, onLibrary = onLibrary, onCode = onCode, onBrowser = onBrowser,
            onOnDeviceOnly = onOnDeviceOnly, onPhoneControl = onPhoneControl,
            browserSupported = browserSupported,
            siteRules = siteRules,
            runsOn = runsOn,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (onActivity != null) TextButton(onClick = onActivity) { Text("Activity") }
            TextButton(onClick = onRename) { Text("Rename") }
            if (onDelete != null) TextButton(onClick = onDelete) { Text("Delete sandbox", color = Sw.Danger) }
        }
    }
}

/**
 * #157: every sandbox setting, in sections, as one set of controls. The settings dialog (editing a saved sandbox)
 * and the create flow (editing values not yet saved) both show these, so they can't drift apart. Nothing here knows
 * where the values live: each control reports its change through its callback.
 */
@Composable
internal fun SandboxSettingFields(
    settings: SandboxSettings,
    defaultConnectionId: String?,
    connections: List<AiConnectionEntity>,
    onDefaultConnection: (String?) -> Unit,
    onNetwork: (SandboxSwitch) -> Unit,
    onLibrary: (SandboxLibraryAccess) -> Unit,
    onCode: (SandboxSwitch) -> Unit,
    onBrowser: (Boolean) -> Unit,
    onOnDeviceOnly: (Boolean) -> Unit,
    onPhoneControl: (PhoneControlGrant) -> Unit,
    browserSupported: Boolean = true,
    siteRules: @Composable () -> Unit = {},
    runsOn: @Composable () -> Unit = {},
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        SandboxFieldSection(SECTION_WHERE)
        SandboxModelChoice(defaultConnectionId, settings.onDeviceOnly, connections, onDefaultConnection)
        runsOn()
        AiToggle(
            ON_DEVICE_ONLY, settings.onDeviceOnly,
            subtitle = "Chats here use only the model on this phone, and speech only \"On this device\". " +
                "Nothing is sent to a cloud model; without an on-device model, chats here can't reply.",
            onChange = onOnDeviceOnly,
        )
        SandboxFieldSection(SECTION_FILES)
        SandboxChoice(
            "Your library", "Whether the assistant can search and open your files, or also add to your library.",
            SandboxLibraryAccess.entries, settings.libraryAccess, ::libraryLabel, onLibrary,
        )
        SandboxChoice(
            "Run code", "Whether the assistant can run Python on this sandbox's files.",
            SandboxSwitch.entries, settings.codeExecution, ::switchLabel, onCode,
        )
        SandboxFieldSection(SECTION_NETWORK)
        SandboxChoice(
            "Network", NETWORK_EXPLANATION,
            SandboxSwitch.entries, settings.network, ::switchLabel, onNetwork,
        )
        AiToggle(
            "Browser", settings.browser,
            subtitle = browserSubtitle(browserSupported, settings.network),
            onChange = onBrowser,
        )
        siteRules()
        SandboxFieldSection(SECTION_PHONE)
        SandboxChoice(
            "Phone control", PHONE_CONTROL_EXPLANATION,
            PhoneControlGrant.entries, settings.phoneControl, ::phoneControlLabel, onPhoneControl,
        )
    }
}

internal const val SECTION_WHERE = "Where it runs"
internal const val SECTION_FILES = "Files and code"
internal const val SECTION_NETWORK = "Network and browser"
internal const val SECTION_PHONE = "Phone control"

@Composable
private fun SandboxFieldSection(title: String) {
    Text(
        title, Modifier.padding(top = 6.dp).semantics { heading() },
        style = MaterialTheme.typography.labelLarge, color = Sw.Accent,
    )
}

@Composable
private fun SandboxModelChoice(
    selectedId: String?,
    onDeviceOnly: Boolean,
    connections: List<AiConnectionEntity>,
    onSelect: (String?) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selected = connections.firstOrNull { it.id == selectedId }
    SwSelect(selected?.name ?: "App default", expanded, { expanded = it }, label = "Default model") {
        SwMenuItem("App default", selected = selected == null, onClick = {
            expanded = false
            onSelect(null)
        })
        connections.forEach { connection ->
            val allowed = OnDeviceOnly.allows(onDeviceOnly, connection)
            SwMenuItem(
                "${connection.name} · ${connection.model}",
                supporting = if (allowed) null else "This sandbox allows on-device models only",
                selected = connection.id == selectedId,
                enabled = allowed,
                onClick = {
                    expanded = false
                    onSelect(connection.id)
                },
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> SandboxChoice(
    label: String, explanation: String, options: List<T>, selected: T, name: (T) -> String, select: (T) -> Unit,
) {
    Column {
        Text(label, style = MaterialTheme.typography.titleSmall)
        Text(explanation, style = MaterialTheme.typography.bodySmall, color = Sw.TextMuted)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { option ->
                FilterChip(selected = option == selected, onClick = { select(option) }, label = { Text(name(option)) })
            }
        }
    }
}

/**
 * #25: each sandbox's browser has its own sign-ins. Without multi-profile support the browser is refused everywhere,
 * never run in a profile the sandboxes (or the app's other WebViews) would share.
 */
internal fun browserSubtitle(supported: Boolean, network: SandboxSwitch = SandboxSwitch.ON) =
    "Whether the assistant can open web pages in its own browser. Sign-ins and site exceptions stay in this sandbox." +
        when {
            !supported -> " This phone's Android System WebView can't keep sandboxes apart, so the browser is " +
                "unavailable until it is updated."
            // #26: the browser follows Network.
            network == SandboxSwitch.OFF -> " Network is off, so neither you nor the assistant can open the browser here."
            network == SandboxSwitch.ASK -> " Network is Ask each time, so the assistant asks before each new site in a session."
            else -> ""
        }

/** #157: an external harness needs **Run code** on; [needsRunCode](app.stillwater.ui.ai.needsRunCode) for a saved sandbox. */
internal fun needsRunCodeFor(target: app.stillwater.ai.agent.ExecutionTarget, code: SandboxSwitch) =
    target != app.stillwater.ai.agent.ExecutionTarget.BUILT_IN && code != SandboxSwitch.ON

/** #26: Network covers code's requests and the browser. */
internal const val NETWORK_EXPLANATION =
    "Controls internet access for code, downloads and the browser in this sandbox. Ask each time " +
        "prompts before code requests and downloads, and before the assistant visits a new site in a session. " +
        "The model connection follows On-device model only."

internal fun switchLabel(value: SandboxSwitch) = when (value) {
    SandboxSwitch.OFF -> "Off"
    SandboxSwitch.ASK -> "Ask each time"
    SandboxSwitch.ON -> "On"
}

/** #86/#88: what a sandbox's phone-control grant allows, in plain words. */
internal const val PHONE_CONTROL_EXPLANATION =
    "Whether chats here can read the app on your screen (its text and buttons, never password fields) and send it to " +
        "this sandbox's model. Read and act will also let them tap and type once that arrives; for now it only reads. " +
        "Needs phone control turned on in Android (see Phone control above)."

internal fun phoneControlLabel(value: PhoneControlGrant) = when (value) {
    PhoneControlGrant.OFF -> "Off"
    PhoneControlGrant.READ -> "Read screen"
    PhoneControlGrant.READ_AND_ACT -> "Read and act"
}

internal fun libraryLabel(value: SandboxLibraryAccess) = when (value) {
    SandboxLibraryAccess.NONE -> "No access"
    SandboxLibraryAccess.READ_ONLY -> "Read only"
    SandboxLibraryAccess.READ_WRITE -> "Read and write"
}

/** The name of the #24 switch, also the last part of the summary when it is on. */
internal const val ON_DEVICE_ONLY = "On-device model only"

/** #26: the browser as the summary shows it; it needs Network too. */
internal fun browserSummary(sandbox: SandboxEntity): String = when {
    !sandbox.browser -> "Browser off"
    sandbox.network == SandboxSwitch.OFF -> "Browser off (no network)"
    sandbox.network == SandboxSwitch.ASK -> "Browser asks per site"
    else -> "Browser on"
}

/**
 * One line under the sandbox's name, e.g. "Network off · Library read only · Code ask each time · Browser on", ending
 * in "· On-device model only" when that is on.
 */
internal fun sandboxSummary(sandbox: SandboxEntity): String = listOfNotNull(
    "Network ${switchLabel(sandbox.network).lowercase()}",
    "Library ${libraryLabel(sandbox.libraryAccess).lowercase()}",
    "Code ${switchLabel(sandbox.codeExecution).lowercase()}",
    browserSummary(sandbox),
    ON_DEVICE_ONLY.takeIf { sandbox.onDeviceOnly },
    when (sandbox.phoneControl) {
        PhoneControlGrant.OFF -> null
        PhoneControlGrant.READ -> "Phone: read screen"
        PhoneControlGrant.READ_AND_ACT -> "Phone: read and act"
    },
).joinToString(" · ")
