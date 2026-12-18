package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExposedDropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.stillwater.ai.connect.CloudProvider
import app.stillwater.ai.connect.keyNeedsWarning
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.models.ModelState
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.models.progressLabel
import app.stillwater.ai.models.sizeLine
import app.stillwater.ui.appContainer
import app.stillwater.ui.components.SwMenuItem
import app.stillwater.ui.components.SwSegmented
import app.stillwater.ui.components.SwSelect
import app.stillwater.ui.theme.Sw
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AiConnectionSheet(vm: AiSettingsViewModel, connection: AiConnectionEntity?, onClose: () -> Unit) {
    var draft by remember(connection?.id) { mutableStateOf(AiConnectionDraft(
        id = connection?.id, name = connection?.name.orEmpty(), baseUrl = connection?.baseUrl.orEmpty(),
        model = connection?.model.orEmpty(), contextWindow = connection?.contextWindowTokens?.toString().orEmpty(), canSeeImages = connection?.canSeeImages ?: false,
        canUseTools = connection?.canUseTools ?: true, makeDefault = connection?.isDefault ?: false,
        providerType = connection?.providerType ?: AiProviderType.OPENAI_COMPATIBLE,
    )) }
    // New connections start with a plain-language list of choices; editing goes straight to the form.
    var stage by rememberSaveable(connection?.id) { mutableStateOf(if (connection == null) STAGE_PICK else STAGE_FORM) }
    val close = { vm.cancelSignIn(); onClose() }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<AiSettingsResult.Error?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var replaceKey by remember { mutableStateOf(connection?.encryptedKey == null) }
    var models by remember { mutableStateOf<List<String>>(emptyList()) }
    var picker by remember { mutableStateOf(false) }
    var manualModel by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    var confirmInsecure by remember { mutableStateOf(false) }
    val hasKey = connection?.encryptedKey != null
    val currentDefault = connection?.isDefault == true
    fun <T> perform(operation: suspend () -> AiSettingsResult<T>, onSuccess: (T) -> Unit) {
        busy = true
        error = null
        notice = null
        scope.launch {
            try {
                when (val result = operation()) {
                    is AiSettingsResult.Error -> error = result
                    is AiSettingsResult.Success -> onSuccess(result.value)
                }
            } finally {
                busy = false
            }
        }
    }

    ModalBottomSheet(
        onDismissRequest = close,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Sw.Sidebar,
    ) {
        Column(
            Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * .83f).dp)
                .verticalScroll(rememberScrollState()).padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(if (connection == null) "Add connection" else "Edit connection", style = MaterialTheme.typography.titleLarge)
            val cloud = stage.removePrefix(STAGE_CLOUD).takeIf { stage.startsWith(STAGE_CLOUD) }
                ?.let { name -> CloudProvider.entries.firstOrNull { it.name == name } }
            if (stage == STAGE_PICK) {
                ConnectChooser { choice ->
                    stage = when (choice) {
                        is ConnectChoice.Cloud -> STAGE_CLOUD + choice.provider.name
                        ConnectChoice.OnDevice -> {
                            draft = draft.copy(providerType = AiProviderType.ON_DEVICE, name = draft.name.ifBlank { "On this device" })
                            STAGE_FORM
                        }
                        ConnectChoice.OwnServer -> { draft = draft.copy(providerType = AiProviderType.OPENAI_COMPATIBLE); STAGE_FORM }
                    }
                }
                TextButton(onClick = close) { Text("Cancel") }
                return@Column
            }
            if (cloud != null) {
                CloudConnectPanel(
                    vm, cloud,
                    onChooseModel = { chosen, _ ->
                        draft = chosen.copy(makeDefault = draft.makeDefault)
                        notice = "Your key works. Choose a model to finish."
                        stage = STAGE_FORM
                    },
                    onBack = { stage = STAGE_PICK },
                    onClose = close,
                )
                return@Column
            }
            val local = draft.providerType == AiProviderType.ON_DEVICE
            if (connection == null) {
                SwSegmented(
                    AiProviderType.entries, draft.providerType,
                    { type ->
                        draft = draft.copy(providerType = type)
                        error = null
                        notice = null
                    },
                    label = { if (it == AiProviderType.ON_DEVICE) "On this device" else "OpenAI-compatible" },
                    enabled = !busy, contentDescription = "Connection type",
                )
            }
            OutlinedTextField(draft.name, { draft = draft.copy(name = it) }, Modifier.fillMaxWidth(),
                enabled = !busy, label = { Text("Name") }, singleLine = true)
            if (local) {
                LocalModelSetup()
            } else {
                OutlinedTextField(draft.baseUrl, { draft = draft.copy(baseUrl = it) }, Modifier.fillMaxWidth(),
                    enabled = !busy, label = { Text("Server URL") }, placeholder = { Text("http://192.168.1.20:1234/v1") },
                    singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                if (keyNeedsWarning(draft.baseUrl, draft.newKey.isNotBlank() || (hasKey && !draft.removeKey))) {
                    Text(
                        "This server isn't on your network and the address starts with http://, so your API key would " +
                            "be sent unencrypted. Use https:// if the server supports it.",
                        color = Sw.Danger, style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (hasKey && !draft.removeKey) {
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Key saved", Modifier.padding(top = 12.dp), color = Sw.TextDim)
                        TextButton(enabled = !busy, onClick = { replaceKey = true }) { Text("Replace") }
                        TextButton(enabled = !busy, onClick = {
                            draft = draft.copy(newKey = "", removeKey = true)
                            replaceKey = true
                        }) { Text("Remove") }
                    }
                }
                if (replaceKey || !hasKey) {
                    OutlinedTextField(
                        draft.newKey, { draft = draft.copy(newKey = it) }, Modifier.fillMaxWidth(), enabled = !busy,
                        label = { Text("API key (optional)") }, visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), singleLine = true,
                    )
                }
                if (manualModel) {
                    OutlinedTextField(draft.model, { draft = draft.copy(model = it) }, Modifier.fillMaxWidth(),
                        enabled = !busy, label = { Text("Model ID") }, singleLine = true)
                } else {
                    SwSelect(
                        draft.model.ifBlank { "Select a model" }, picker,
                        onExpandedChange = { open ->
                            if (!open) {
                                picker = false
                            } else if (!busy) {
                                models = emptyList()
                                picker = true
                                perform({ vm.listModels(draft) }) { models = it }
                            }
                        },
                        label = "Model", fill = true, modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (models.isEmpty()) {
                            val status = if (busy) "Loading models…" else error?.message ?: "No models listed"
                            SwMenuItem(status, onClick = {}, enabled = false)
                        }
                        models.forEach { model ->
                            SwMenuItem(model, selected = model == draft.model, onClick = {
                                draft = draft.copy(model = model)
                                picker = false
                            })
                        }
                    }
                }
                TextButton(enabled = !busy, onClick = { manualModel = !manualModel }) {
                    Text(if (manualModel) "Select from server" else "Enter model ID manually")
                }
                OutlinedTextField(
                    draft.contextWindow, { draft = draft.copy(contextWindow = it) }, Modifier.fillMaxWidth(),
                    enabled = !busy, label = { Text("Context window in tokens (optional)") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                )
                AiToggle("Can see images", draft.canSeeImages, enabled = !busy) { draft = draft.copy(canSeeImages = it) }
            }
            AiToggle("Can use tools", draft.canUseTools, enabled = !busy) { draft = draft.copy(canUseTools = it) }
            AiToggle("Make default", draft.makeDefault, enabled = !busy && !currentDefault) { draft = draft.copy(makeDefault = it) }
            error?.let { Text(it.message, color = Sw.Danger) }
            if (error?.canResetKeys == true) {
                TextButton(enabled = !busy, onClick = {
                    perform(vm::resetKeys) { draft = draft.copy(newKey = "", removeKey = false); notice = "Saved keys cleared." }
                }) { Text("Reset saved keys") }
            }
            notice?.let { Text(it, color = Sw.TextDim) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy, onClick = {
                    scope.launch {
                        if (vm.needsInsecureKeyConfirmation(draft)) confirmInsecure = true
                        else perform({ vm.save(draft) }) { close() }
                    }
                }) { Text("Save") }
                TextButton(enabled = !busy, onClick = { perform({ vm.testConnection(draft) }) { notice = it } }) {
                    Text("Test connection")
                }
                TextButton(onClick = close) { Text("Cancel") }
            }
            if (connection != null) {
                TextButton(enabled = !busy, onClick = { confirmDelete = true }) { Text("Delete connection", color = Sw.Danger) }
            }
        }
    }
    if (confirmInsecure) {
        AlertDialog(
            onDismissRequest = { confirmInsecure = false },
            title = { Text("Send your key unencrypted?") },
            text = {
                Text("This server isn't on your network, and http:// doesn't encrypt your API key. Anyone on the path " +
                    "could read it. Save only if you trust this connection.")
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmInsecure = false
                    perform({ vm.save(draft) }) { close() }
                }) { Text("Save anyway", color = Sw.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmInsecure = false }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
    if (confirmDelete && connection != null) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete this connection?") },
            text = { Text("Its chats will use your default connection.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmDelete = false
                    perform({ vm.deleteConnection(connection.id) }) { close() }
                }) { Text("Delete", color = Sw.Danger) }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
            containerColor = Sw.Sidebar,
        )
    }
}

private const val STAGE_PICK = "pick"
private const val STAGE_FORM = "form"
private const val STAGE_CLOUD = "cloud:"

@Composable
private fun LocalModelSetup() {
    val container = appContainer()
    val store = container.modelStore
    // "Test connection" loads the model; free it once this sheet closes.
    DisposableEffect(Unit) { onDispose { container.localChatModel.releaseSoon() } }
    val useCase = UseCase.CHAT_ON_DEVICE
    val spec = store.defaultSpec(useCase)
    val state by store.state(useCase).collectAsStateWithLifecycle()
    Text(if ((state as? ModelState.Ready)?.isCustom == true) "Imported GGUF" else spec.name)
    Text("Text chat runs on this phone.", color = Sw.TextMuted, style = MaterialTheme.typography.bodySmall)
    when (val current = state) {
        is ModelState.Ready -> Unit
        is ModelState.Downloading, is ModelState.Preparing -> Text(progressLabel(current).orEmpty(), color = Sw.TextDim)
        is ModelState.Failed, ModelState.Missing -> TextButton(onClick = { store.setUp(useCase) }) {
            Text("Set up ${spec.name} · ${sizeLine(spec)}")
        }
    }
}
