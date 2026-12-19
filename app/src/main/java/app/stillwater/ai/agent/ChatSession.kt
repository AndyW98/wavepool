package app.stillwater.ai.agent

import app.stillwater.ai.AiClient
import app.stillwater.ai.AiKeyException
import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiDao
import app.stillwater.ai.data.AiMessageEntity
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.provider.AiMessage
import app.stillwater.ai.provider.ContextCut
import app.stillwater.ai.provider.AiProviderException
import app.stillwater.ai.provider.AiToolCall
import app.stillwater.ai.sandbox.OnDeviceOnly
import app.stillwater.ai.sandbox.SandboxActivity
import app.stillwater.ai.sandbox.SandboxActivityLog
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.Sandboxes
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import app.stillwater.ai.harness.HarnessRegistry
import app.stillwater.ai.harness.HarnessResolution

data class PendingApproval(
    val action: AiAction,
    val argumentsJson: String,
    val host: String? = null,
    val elementLabel: String? = null,
    /** Set when the chat's sandbox says "Ask each time": why it asks. Such a prompt can't be made "always"... */
    val sandboxReason: String? = null,
    /**
     * ...except the browser's first visit to a site under Network "Ask each time" (#26): "Always allow on this site"
     * saves a site exception in the chat's sandbox, and the sandbox doesn't ask for that site again.
     */
    val canAlwaysAllow: Boolean = sandboxReason == null,
    val sandboxName: String? = null,
    val requestId: String = UUID.randomUUID().toString(),
    val allowLabel: String = "Allow once",
    val requestedSandboxId: String? = null,
)

internal enum class ApprovalOutcome(val label: String) {
    APPROVED("Approved"), DENIED("Denied"), EXPIRED("Expired"),
}

internal data class ApprovalReceipt(val action: String, val outcome: ApprovalOutcome)

@Serializable
internal data class MessageDetails(
    val toolCalls: List<AiToolCall> = emptyList(),
    val toolCallId: String? = null,
    val attachedPage: Int? = null,
    val attachedVideoPositions: List<Long> = emptyList(),
) {
    fun encode(): String = Json.encodeToString(this)

    companion object {
        fun decode(value: String?): MessageDetails =
            value?.let { runCatching { Json.decodeFromString<MessageDetails>(it) }.getOrNull() } ?: MessageDetails()
    }
}

/** One active reply per chat. Its scope outlives the panel and owns Stop and approval decisions. */
class ChatSession(
    internal val chatId: String,
    private val dao: AiDao,
    private val agent: AiAgent,
    /** A chat's sandbox settings by its `sandboxId` (null = Default); see [app.stillwater.ai.sandbox.Sandboxes.settingsForChat]. */
    private val sandboxFor: suspend (String?) -> SandboxSettings,
    private val client: AiClient,
    private val scope: CoroutineScope,
    /** A chat's sandbox folder by its `sandboxId` (null = Default); see [app.stillwater.ai.sandbox.Sandboxes.folderForChat]. */
    private val folderFor: suspend (String?) -> File? = { null },
    /** Each sandbox's activity log (#20); null records nothing. */
    private val activityLog: SandboxActivityLog? = null,
    /**
     * #25: a chat's sandbox for the browser by its `sandboxId` (null = Default); see
     * [app.stillwater.ai.sandbox.Sandboxes.browserSandboxForChat]. Null refuses browser calls.
     */
    private val browserSandboxFor: suspend (String?) -> app.stillwater.ai.browser.BrowserSandbox? = { null },
    /** Where this chat's live task is published for the rest of the app (#93); null keeps it to the chat. */
    private val status: AssistantStatus? = null,
    private val sandboxTargetFor: suspend (String?) -> ExecutionTarget? = { ExecutionTarget.BUILT_IN },
    private val recoveryInstructions: (AiChatEntity) -> String = { it.systemPrompt.orEmpty() },
    private val approvalSandboxName: suspend (String?) -> String? = { null },
    private val approvalTimeoutMs: Long = 120_000,
    private val sandboxConnectionFor: suspend (String?) -> String? = { null },
    /**
     * #74: resolves a chat's execution target to a host and harness adapter, or why it is unavailable; see
     * [app.stillwater.ai.harness.HarnessRegistry.resolve]. The default knows only the built-in target.
     */
    private val resolveTarget: suspend (ExecutionTarget, SandboxSettings) -> HarnessResolution = BUILT_IN_ONLY::resolve,
) {
    data class RequestContext(val connectionId: String, val model: String, val counts: AgentEvent.Context)

    private val _requestContext = MutableStateFlow<RequestContext?>(null)
    val requestContext = _requestContext.asStateFlow()
    val messages = dao.observeMessages(chatId)
    private val _pendingApproval = MutableStateFlow<PendingApproval?>(null)
    val pendingApproval = _pendingApproval.asStateFlow()
    private val _approvalReceipt = MutableStateFlow<ApprovalReceipt?>(null)
    internal val approvalReceipt = _approvalReceipt.asStateFlow()
    private val _contextCut = MutableStateFlow<ContextCut?>(null)

    /** What the latest request left out or shortened to fit the model's context (#23); null when nothing was cut. */
    val contextCut = _contextCut.asStateFlow()
    private val _busy = MutableStateFlow(false)
    val busy = _busy.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    val error = _error.asStateFlow()
    private val _task = MutableStateFlow<LiveTask?>(null)

    /**
     * The reply under way, or the last one (#93): its phase, the actions it ran and an approval it waits on. Kept after
     * the reply ends so a failure stays visible; replaced by the next reply, cleared by [dismissTask].
     */
    val task = _task.asStateFlow()
    private val pauseRequested = MutableStateFlow(false)
    private val steering = MutableStateFlow<List<String>>(emptyList())
    private val editing = Mutex()
    private var response: Job? = null
    private var retryTurn: Turn? = null

    private class Turn(
        val text: String, val images: List<ByteArray>, val page: Int?, val system: String, val videoPositions: List<Long>,
    ) {
        var userId: String? = null
    }

    private var decision: CompletableDeferred<Decision>? = null

    suspend fun restore() {
        client.request {
            editing.withLock {
                val activeDraft = dao.latestDraftTime(chatId, STREAMING)
                val uncertainDraft = dao.latestDraftTime(chatId, EXECUTING) ?: dao.latestDraftTime(chatId, LEGACY_STREAMING)
                dao.stopDrafts(chatId, EXECUTING)
                dao.stopDrafts(chatId, LEGACY_STREAMING)
                dao.stopDrafts(chatId, STREAMING, INTERRUPTED)
                if (_task.value != null) return@withLock

                val stored = messages.first()
                val interrupted = stored.lastOrNull()?.takeIf { it.toolCallJson == INTERRUPTED }
                if (interrupted != null && uncertainDraft == null) {
                    val user = stored.lastOrNull { it.role == AiRole.USER }
                    val chat = dao.getChat(chatId)
                    if (chat != null && user != null && user.toolCallJson == null && user.content.isNotBlank()) {
                        retryTurn = Turn(user.content, emptyList(), null, recoveryInstructions(chat), emptyList())
                            .also { it.userId = user.id }
                    }
                }
                val stoppedAt = uncertainDraft ?: activeDraft ?: interrupted?.createdAt
                if (stoppedAt != null) setTask(LiveTask(chatId, stoppedAt, recoverable = retryTurn != null).stopped())
            }
        }
    }

    fun send(
        text: String,
        images: List<ByteArray> = emptyList(),
        attachedPage: Int? = null,
        systemMessage: String = "",
        attachedVideoPositions: List<Long> = emptyList(),
    ): Job? = start(Turn(text, images, attachedPage, systemMessage, attachedVideoPositions))

    val canRetry: Boolean get() = retryTurn != null
    fun retry(): Job? = retryTurn?.let(::start)

    internal fun showError(message: String) {
        retryTurn = null
        _error.value = message
    }

    private fun start(turn: Turn): Job? {
        if (!client.enabled || response?.isCompleted == false || (turn.text.isBlank() && turn.images.isEmpty())) return null
        _error.value = null
        _approvalReceipt.value = null
        retryTurn = turn
        pauseRequested.value = false
        steering.value = emptyList()
        setTask(LiveTask(chatId, System.currentTimeMillis()))
        val job = scope.launch(start = CoroutineStart.LAZY) {
            client.request { editing.withLock { reply(turn) } }
        }
        response = job
        _busy.value = true
        job.invokeOnCompletion { cause ->
            if (response === job) {
                _busy.value = false
                updateTask { if (cause is CancellationException) it.stopped() else it.ended(_error.value) }
            }
        }
        job.start()
        return job
    }

    fun stop() {
        retryTurn = null
        response?.cancel()
    }

    /** Redirect at the next model step, after results from the current tool round have been saved. */
    internal fun steer(text: String): Boolean {
        if (_task.value?.phase != TaskPhase.RUNNING || text.isBlank()) return false
        steering.value = steering.value + text
        return true
    }

    fun togglePause() {
        if (_task.value?.active != true) return
        val requested = !pauseRequested.value
        updateTask { it.copy(pauseRequested = requested, paused = requested && it.paused) }
        pauseRequested.value = requested
    }

    private suspend fun awaitResume() {
        if (!pauseRequested.value) return
        updateTask { it.copy(paused = true) }
        pauseRequested.first { !it }
    }

    internal suspend fun stopAndWait() {
        stop()
        response?.join()
    }

    fun resolve(value: Decision) {
        _pendingApproval.value?.let { resolve(it, value) }
    }

    internal fun resolve(approval: PendingApproval, value: Decision) {
        if (_pendingApproval.value !== approval) return
        decision?.complete(if (value == Decision.ALWAYS_ALLOW && !approval.canAlwaysAllow) Decision.DENY else value)
    }

    /** Hides a finished reply's task card (a failure stays until dismissed or the next message). */
    fun dismissTask() {
        val current = _task.value ?: return
        if (current.active) return
        if (current.recoverable) retryTurn = null
        setTask(null)
    }

    private fun setTask(task: LiveTask?) {
        val previous = _task.value
        _task.value = task
        if (task != null) status?.publish(task) else if (previous != null) status?.clear(chatId)
    }

    private fun updateTask(change: (LiveTask) -> LiveTask) {
        val current = _task.value ?: return
        setTask(change(current))
    }

    private suspend fun reply(turn: Turn) {
        val text = turn.text
        val images = turn.images
        val page = turn.page
        val system = turn.system
        var draft: AiMessageEntity? = null
        var completed = false
        try {
            val chat = dao.getChat(chatId) ?: return
            val target = sandboxTargetFor(chat.sandboxId)?.withThreadOverrides(chat)
            if (target == null) {
                _error.value = "This chat’s execution host or harness is unavailable."
                return
            }
            val sandboxSettings = sandboxFor(chat.sandboxId)
            when (val resolution = resolveTarget(target, sandboxSettings)) {
                is HarnessResolution.Unavailable -> {
                    _error.value = resolution.message
                    return
                }
                is HarnessResolution.Available -> if (!resolution.adapter.isNative) {
                    // External harness sessions are wired into chats by #128; never fall back to the native tools.
                    _error.value = "${resolution.adapter.displayName} on ${resolution.host.displayName} can’t run chats yet."
                    return
                }
            }
            val onDeviceOnly = sandboxSettings.onDeviceOnly
            val connection = connectionFor(chat, onDeviceOnly)
            if (connection == null) {
                _error.value = if (onDeviceOnly) OnDeviceOnly.NO_LOCAL_MODEL else "Add a connection in Settings → AI."
                return
            }
            val provider = client.provider(connection) ?: return
            // #24: never build a request for a cloud provider in an on-device-only sandbox (AiAgent checks again).
            if (!OnDeviceOnly.allows(onDeviceOnly, provider)) {
                _error.value = OnDeviceOnly.CLOUD_REFUSED
                return
            }
            if (images.isNotEmpty() && !connection.canSeeImages) {
                _error.value = "This connection can't see images."
                return
            }
            dao.stopDrafts(chatId, STREAMING)
            _contextCut.value = null
            val stored = messages.first()
            val retrying = stored.any { it.id == turn.userId }
            val at = maxOf(System.currentTimeMillis(), stored.lastOrNull()?.createdAt ?: 0L)
            val title = if (stored.isEmpty() && chat.title == "New chat") {
                text.trim().lineSequence().first().take(60).ifBlank { if (page != null) "PDF page" else "Video frames" }
            } else chat.title
            val initialDraft = message(AiRole.ASSISTANT, "", STREAMING, at)
            draft = initialDraft
            if (retrying) {
                val previous = stored.lastOrNull()?.takeIf { it.toolCallJson in STOPPED_MARKERS }
                if (previous == null) dao.insertMessage(initialDraft)
                else dao.replaceDraft(previous.id, listOf(initialDraft))
            } else {
                val details = if (page != null || turn.videoPositions.isNotEmpty()) {
                    MessageDetails(attachedPage = page, attachedVideoPositions = turn.videoPositions).encode()
                } else null
                val user = message(AiRole.USER, text, details, at)
                dao.insertMessages(listOf(user, initialDraft))
                turn.userId = user.id
            }
            dao.renameChat(chatId, title, at)
            val history = buildList {
                if (system.isNotBlank()) add(AiMessage(AiRole.SYSTEM, system))
                stored.filterNot { it.toolCallJson in STOPPED_MARKERS }.forEach {
                    add(if (it.id == turn.userId) AiMessage(AiRole.USER, text, images) else it.toProviderMessage())
                }
                if (!retrying) add(AiMessage(AiRole.USER, text, images))
            }
            agent.run(
                provider, connection.model, history, connection.canUseTools, ::sandbox, connection.canSeeImages,
                sandboxFolder = ::sandboxFolder, activity = ::recordActivity, browserSandbox = ::browserSandbox,
                sandboxId = { dao.getChat(chatId)?.let { it.sandboxId ?: Sandboxes.DEFAULT_ID } },
                sandboxGrantActivity = { id, entry -> activityLog?.record(id, chatId, entry) },
                beforeStep = {
                    awaitResume()
                    val latest = dao.getChat(chatId)
                    val latestTarget = latest?.let { sandboxTargetFor(it.sandboxId)?.withThreadOverrides(it) }
                    if (latestTarget != target) throw AiProviderException("The chat’s execution target changed.")
                },
                takeSteering = {
                    val instructions = steering.value
                    if (instructions.isNotEmpty()) {
                        steering.value = emptyList()
                        val current = checkNotNull(draft)
                        dao.replaceDraft(current.id, instructions.map { message(AiRole.USER, it, null, at) } + current)
                    }
                    instructions
                },
                decide = ::ask,
            ).collect { event ->
                val current = checkNotNull(draft)
                updateTask { it.on(event) }
                when (event) {
                    is AgentEvent.Text -> {
                        val next = current.copy(content = current.content + event.delta)
                        dao.updateMessageContent(next.id, next.content)
                        draft = next
                    }
                    is AgentEvent.ToolRound -> {
                        val next = message(AiRole.ASSISTANT, "", STREAMING, at)
                        dao.recordToolRound(
                            current.copy(toolCallJson = MessageDetails(toolCalls = event.calls).encode()),
                            event.results.map { message(AiRole.TOOL, it.text, MessageDetails(toolCallId = it.toolCallId).encode(), at) },
                            next,
                        )
                        draft = next
                    }
                    is AgentEvent.Failed -> _error.value = event.message
                    is AgentEvent.Context -> {
                        _requestContext.value = RequestContext(connection.id, connection.model, event)
                        // Each round's request is fitted again: show what the latest one cut, if anything.
                        _contextCut.value = null
                    }
                    is AgentEvent.ContextFitted -> _contextCut.value = event.cut
                    AgentEvent.Done -> completed = true
                    // An action can change state before its tool round is recorded. Never offer a replay of that turn.
                    is AgentEvent.ActionStarted -> {
                        retryTurn = null
                        if (current.toolCallJson != EXECUTING) {
                            val marked = current.copy(toolCallJson = EXECUTING)
                            dao.updateMessage(marked)
                            draft = marked
                        }
                    }
                    is AgentEvent.ActionResult, is AgentEvent.NeedsApproval -> Unit
                }
            }
        } catch (e: CancellationException) {
            retryTurn = null
            throw e
        } catch (e: AiKeyException) {
            _error.value = e.message
        } catch (e: AiProviderException) {
            _error.value = e.message
        } catch (_: IllegalArgumentException) {
            _error.value = "Check the server URL and API key in Settings."
        } finally {
            if (completed) retryTurn = null
            draft?.let { last ->
                withContext(NonCancellable) {
                    when {
                        !completed -> dao.stopDrafts(chatId, last.toolCallJson ?: STREAMING)
                        last.content.isBlank() -> dao.deleteMessage(last.id)
                        else -> dao.updateMessage(last.copy(toolCallJson = null))
                    }
                }
            }
        }
    }

    /**
     * The connection this chat's next reply uses: its override, sandbox default or app default. In an on-device-only
     * sandbox (#24) only an on-device connection qualifies; null when there is none to use.
     */
    suspend fun connection(): AiConnectionEntity? {
        val chat = dao.getChat(chatId) ?: return null
        return connectionFor(chat, sandboxFor(chat.sandboxId).onDeviceOnly)
    }

    /** Whether the chat's sandbox allows only the on-device model now (#24); read before every speech request too. */
    suspend fun onDeviceOnly(): Boolean = sandbox().onDeviceOnly

    private suspend fun connectionFor(chat: AiChatEntity, onDeviceOnly: Boolean): AiConnectionEntity? {
        val explicit = chat.connectionId?.let { dao.getConnection(it) }
        if (explicit != null && OnDeviceOnly.allows(onDeviceOnly, explicit)) return explicit
        val inherited = sandboxConnectionFor(chat.sandboxId)?.let { dao.getConnection(it) }
        if (inherited != null && OnDeviceOnly.allows(onDeviceOnly, inherited)) return inherited
        val appDefault = dao.getDefaultConnection()
        return if (onDeviceOnly) OnDeviceOnly.connectionFor(appDefault, dao.connections(), onDeviceOnly = true) else appDefault
    }

    /** Read at every check, so changing the sandbox's settings mid-chat applies to the next call; a deleted chat gets nothing. */
    private suspend fun sandbox(): SandboxSettings {
        val chat = dao.getChat(chatId) ?: return SandboxSettings.ALL_OFF
        return sandboxFor(chat.sandboxId)
    }

    /** Resolved for every tool call, like [sandbox]: the chat may have switched sandbox since the last one. */
    private suspend fun sandboxFolder(): File? {
        val chat = dao.getChat(chatId) ?: return null
        return folderFor(chat.sandboxId)
    }

    /** Resolved for every browser call, like [sandboxFolder]; none once the chat or its sandbox is deleted. */
    private suspend fun browserSandbox(): app.stillwater.ai.browser.BrowserSandbox? {
        val chat = dao.getChat(chatId) ?: return null
        return browserSandboxFor(chat.sandboxId)
    }

    /** Logs [activity] in the sandbox the chat is in now (null is Default); nothing once the chat is deleted. */
    private suspend fun recordActivity(activity: SandboxActivity) {
        val log = activityLog ?: return
        val chat = dao.getChat(chatId) ?: return
        log.record(chat.sandboxId ?: Sandboxes.DEFAULT_ID, chatId, activity)
    }

    private suspend fun ask(approval: PendingApproval): Decision {
        val original = dao.getChat(chatId) ?: return Decision.DENY
        val sandboxId = original.sandboxId ?: Sandboxes.DEFAULT_ID
        if (approval.requestedSandboxId != null && approval.requestedSandboxId != sandboxId) return Decision.DENY
        val originalTarget = sandboxTargetFor(original.sandboxId)?.withThreadOverrides(original) ?: return Decision.DENY
        if (originalTarget != ExecutionTarget.BUILT_IN) return Decision.DENY
        val prompt = approval.copy(sandboxName = approvalSandboxName(original.sandboxId))
        val reply = CompletableDeferred<Decision>()
        decision = reply
        _approvalReceipt.value = null
        _pendingApproval.value = prompt
        var outcome = ApprovalOutcome.EXPIRED
        return try {
            val selected = withTimeoutOrNull(approvalTimeoutMs) { reply.await() }
            val latest = dao.getChat(chatId)
            val latestTarget = latest?.let { sandboxTargetFor(it.sandboxId)?.withThreadOverrides(it) }
            val effective = if (latest?.sandboxId == original.sandboxId && latestTarget == originalTarget) selected
                else null
            outcome = when (effective) {
                null -> ApprovalOutcome.EXPIRED
                Decision.DENY -> ApprovalOutcome.DENIED
                else -> ApprovalOutcome.APPROVED
            }
            (effective ?: Decision.DENY).also { applied -> updateTask { it.decided(applied) } }
        } finally {
            _approvalReceipt.value = ApprovalReceipt(LiveTask.labelFor(approval.action.id), outcome)
            _pendingApproval.value = null
            decision = null
            val auditOutcome = when (outcome) {
                ApprovalOutcome.APPROVED -> app.stillwater.ai.sandbox.ActivityOutcome.DONE
                ApprovalOutcome.DENIED -> app.stillwater.ai.sandbox.ActivityOutcome.DENIED
                ApprovalOutcome.EXPIRED -> app.stillwater.ai.sandbox.ActivityOutcome.REFUSED
            }
            activityLog?.record(
                original.sandboxId ?: Sandboxes.DEFAULT_ID, chatId,
                SandboxActivity.ToolCall("permission_${approval.action.id}", approval.argumentsJson, auditOutcome, outcome.label),
            )
        }
    }

    private fun message(role: AiRole, content: String, details: String?, at: Long) =
        AiMessageEntity(UUID.randomUUID().toString(), chatId, role, content, details, at)

    private fun AiMessageEntity.toProviderMessage(): AiMessage {
        val details = MessageDetails.decode(toolCallJson)
        return AiMessage(
            role, content, toolCalls = details.toolCalls, toolCallId = details.toolCallId,
        )
    }

    companion object {
        internal const val STREAMING = "streaming_checkpoint"
        private const val LEGACY_STREAMING = "streaming"
        internal const val EXECUTING = "executing"
        private const val STOPPED = "stopped"
        private const val INTERRUPTED = "interrupted"
        internal val STOPPED_MARKERS = setOf(STOPPED, INTERRUPTED)

        /** Resolves only the built-in target, for sessions made without the app's registry (tests). */
        private val BUILT_IN_ONLY = HarnessRegistry()
    }
}
