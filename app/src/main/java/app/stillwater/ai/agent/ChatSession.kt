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
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID
import app.stillwater.ai.harness.EndReason
import app.stillwater.ai.harness.HarnessApprovalGate
import app.stillwater.ai.harness.HarnessDao
import app.stillwater.ai.harness.HarnessEvent
import app.stillwater.ai.harness.HarnessRegistry
import app.stillwater.ai.harness.HarnessResolution
import app.stillwater.ai.harness.HarnessRun
import app.stillwater.ai.harness.HarnessSession
import app.stillwater.ai.harness.HarnessSessionEntity
import app.stillwater.ai.harness.HarnessStart
import app.stillwater.ai.harness.HarnessToolAction
import app.stillwater.ai.harness.ResumeCursor
import app.stillwater.ai.harness.SessionRequest
import kotlinx.coroutines.flow.transformWhile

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
    /** #88: a phone act's confirmation (app, act, target, categories), shown on the card instead of the raw arguments. */
    val phone: app.stillwater.ai.phone.PhoneConfirmation? = null,
    /**
     * #88: another place that can answer this request: Wave Pool's overlay over the app in front, or phone control's
     * Stop (which answers false). True allows once.
     */
    val external: kotlinx.coroutines.Deferred<Boolean>? = null,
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
    /**
     * #128: where a chat's external harness session and its resume cursor are kept, so the next message goes on in
     * the same session; null keeps them in memory for this session object only.
     */
    private val harnessSessions: HarnessDao? = null,
    /**
     * #136: whether a chat's sandbox was removed (see [app.stillwater.ai.sandbox.Sandboxes.isRemoved]). Such a chat is
     * read-only: no reply starts, so no model request and no tool runs.
     */
    private val sandboxRemoved: suspend (String?) -> Boolean = { false },
    /**
     * #84: a chat's Git worktree folder when it has an active one, given the chat's sandbox folder; null keeps the
     * sandbox folder itself. The worktree is a hidden folder inside the sandbox folder and is not a security
     * boundary: the sandbox's settings and approvals still apply, and the worktree only changes where files go.
     */
    private val worktreeFolderFor: suspend (chatId: String, sandboxFolder: File?) -> File? = { _, _ -> null },
    /**
     * #164: the folder on an execution host for this chat: its worktree there, or the sandbox's folder as given. Null
     * when its worktree is missing: the reply is refused rather than run in the shared folder.
     */
    private val hostFolderFor: suspend (chatId: String, hostId: String, sandboxFolder: String) -> String? = { _, _, folder -> folder },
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

    /** The execution target the running reply started on; an approval is refused once the chat's target differs. */
    @Volatile private var turnTarget: ExecutionTarget = ExecutionTarget.BUILT_IN

    /** The running reply goes through an external harness (#128): no steering or pausing, which only `AiAgent` has. */
    @Volatile private var harnessTurn = false
    private var memorySession: HarnessSessionEntity? = null

    /** The folder [memorySession] was opened in (#164): a session can't move to another one. */
    private var memoryFolder: String? = null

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
        if (harnessTurn || _task.value?.phase != TaskPhase.RUNNING || text.isBlank()) return false
        steering.value = steering.value + text
        return true
    }

    fun togglePause() {
        if (harnessTurn || _task.value?.active != true) return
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
        var paused = false
        try {
            val chat = dao.getChat(chatId) ?: return
            if (sandboxRemoved(chat.sandboxId)) {
                retryTurn = null
                _error.value = SANDBOX_REMOVED
                return
            }
            val target = sandboxTargetFor(chat.sandboxId)?.withThreadOverrides(chat)
            if (target == null) {
                _error.value = "This chat’s execution host or harness is unavailable."
                return
            }
            val sandboxSettings = sandboxFor(chat.sandboxId)
            turnTarget = target
            harnessTurn = false
            when (val resolution = resolveTarget(target, sandboxSettings)) {
                is HarnessResolution.Unavailable -> {
                    _error.value = resolution.message
                    return
                }
                is HarnessResolution.Available -> if (!resolution.adapter.isNative) {
                    // #128: the chat runs in the external harness; it never falls back to the native tools.
                    harnessTurn = true
                    return replyThroughHarness(turn, chat, resolution, sandboxSettings)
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
            val begun = begin(turn, chat)
            val stored = begun.stored
            val retrying = begun.retrying
            val at = begun.at
            draft = begun.draft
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
                chatId = chatId,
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
                    // #147: every round is recorded and nothing is running, so Continue (retry) can safely send the
                    // same turn again: the saved tool rounds go back to the model and none of them runs again.
                    is AgentEvent.Paused -> {
                        paused = true
                        retryTurn = turn
                    }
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
            draft?.let { finishDraft(it, completed || paused) }
        }
    }

    private class Begun(val stored: List<AiMessageEntity>, val retrying: Boolean, val at: Long, val draft: AiMessageEntity)

    /** Saves the user's message (unless this retries it) and an empty assistant draft after it, and names a new chat. */
    private suspend fun begin(turn: Turn, chat: AiChatEntity): Begun {
        val text = turn.text
        val page = turn.page
        dao.stopDrafts(chatId, STREAMING)
        _contextCut.value = null
        val stored = messages.first()
        val retrying = stored.any { it.id == turn.userId }
        val at = maxOf(System.currentTimeMillis(), stored.lastOrNull()?.createdAt ?: 0L)
        val title = if (stored.isEmpty() && chat.title == "New chat") {
            text.trim().lineSequence().first().take(60).ifBlank { if (page != null) "PDF page" else "Video frames" }
        } else chat.title
        val initialDraft = message(AiRole.ASSISTANT, "", STREAMING, at)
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
        return Begun(stored, retrying, at, initialDraft)
    }

    /** Keeps a finished draft (an empty one goes), or marks an unfinished one stopped so it can be continued. */
    private suspend fun finishDraft(last: AiMessageEntity, completed: Boolean) = withContext(NonCancellable) {
        when {
            !completed -> dao.stopDrafts(chatId, last.toolCallJson ?: STREAMING)
            last.content.isBlank() -> dao.deleteMessage(last.id)
            else -> dao.updateMessage(last.copy(toolCallJson = null))
        }
    }

    /**
     * #128: one reply through an external harness (OpenCode). The harness keeps the conversation itself, so only the
     * new message is sent. Every approval it asks for goes through [HarnessApprovalGate] (the sandbox, then this
     * chat's approval card), and [HarnessRun] stops the session if a tool runs without one. The session and how far
     * this chat has read it are saved after every event, so the next message, or a reconnect, goes on from there.
     */
    private suspend fun replyThroughHarness(
        turn: Turn, chat: AiChatEntity, resolution: HarnessResolution.Available, settings: SandboxSettings,
    ) {
        val adapter = resolution.adapter
        val host = resolution.host
        if (turn.images.isNotEmpty()) {
            _error.value = "${adapter.displayName} chats take text only."
            return
        }
        // A harness reads files without asking, and reads count as Run code: anything short of On would stop it.
        if (settings.codeExecution != app.stillwater.ai.sandbox.SandboxSwitch.ON) {
            _error.value = "${adapter.displayName} works on the sandbox’s files: set Run code to On in this sandbox to use it."
            return
        }
        val sandboxId = chat.sandboxId ?: Sandboxes.DEFAULT_ID
        val sandboxFolder = host.workingDirFor(sandboxId)
        if (sandboxFolder == null) {
            _error.value = "${host.displayName} has no folder for this sandbox."
            return
        }
        val folder = hostFolderFor(chatId, host.id, sandboxFolder)
        if (folder == null) {
            _error.value = "This task’s worktree can’t be found on ${host.displayName}. Check it in Code mode’s Tasks tab."
            return
        }
        val request = SessionRequest(chatId, sandboxId, folder, settings, resolution.protocol)
        var draft: AiMessageEntity? = null
        var completed = false
        var run: HarnessRun? = null
        var saved: HarnessSessionEntity? = null
        try {
            val (session, cursor) = openSession(host, adapter, request) ?: return
            val current = HarnessRun(
                session,
                HarnessApprovalGate(adapter.displayName, settings = { sandbox() }, decide = { approval ->
                    updateTask { it.on(AgentEvent.NeedsApproval(approval)) }
                    ask(approval)
                }),
                cursor,
            )
            run = current
            val entity = HarnessSessionEntity(chatId, host.id, adapter.id, session.id, cursor.encode(), true, now())
            saved = entity
            saveSession(entity)
            val begun = begin(turn, chat)
            draft = begun.draft
            session.send(turn.text, requestId = checkNotNull(turn.userId))
            val actions = HashMap<String, HarnessToolAction>()
            current.events().transformWhile { event ->
                emit(event)
                event !is HarnessEvent.TurnEnded && event !is HarnessEvent.SessionEnded
            }.collect { event ->
                val last = checkNotNull(draft)
                when (event) {
                    is HarnessEvent.TextDelta -> {
                        updateTask { it.on(AgentEvent.Text(event.text)) }
                        val next = last.copy(content = last.content + event.text)
                        dao.updateMessageContent(next.id, next.content)
                        draft = next
                    }
                    is HarnessEvent.ToolCallStarted -> {
                        retryTurn = null // the harness may have changed files: never replay this turn
                        val action = HarnessToolAction(adapter.displayName, event.call)
                        actions[event.callId] = action
                        updateTask { it.on(AgentEvent.ActionStarted(action.id)) }
                        if (last.toolCallJson != EXECUTING) {
                            val marked = last.copy(toolCallJson = EXECUTING)
                            dao.updateMessage(marked)
                            draft = marked
                        }
                    }
                    is HarnessEvent.ToolCallFinished -> {
                        val action = actions.remove(event.callId)
                        if (action != null) {
                            val result = if (event.ok) event.summary.ifBlank { "Done" }
                                else "Couldn't finish ${action.call.name}" + event.summary.takeIf { it.isNotBlank() }?.let { ": $it" }.orEmpty()
                            updateTask { it.on(AgentEvent.ActionResult(action.id, result)) }
                            recordActivity(
                                SandboxActivity.ToolCall(
                                    "${adapter.id}:${action.call.name}", action.call.argumentsJson,
                                    if (event.ok) app.stillwater.ai.sandbox.ActivityOutcome.DONE
                                    else app.stillwater.ai.sandbox.ActivityOutcome.FAILED,
                                    result,
                                ),
                            )
                        }
                    }
                    is HarnessEvent.Error -> if (!event.recoverable) _error.value = event.message
                    is HarnessEvent.TurnEnded -> if (event.ok) {
                        completed = true
                        updateTask { it.on(AgentEvent.Done) }
                    } else {
                        _error.value = "${adapter.displayName} stopped before it finished."
                    }
                    is HarnessEvent.SessionEnded -> {
                        forgetSession()
                        saved = null
                        if (event.reason != EndReason.COMPLETED && _error.value == null) {
                            _error.value = event.message ?: "${adapter.displayName} ended the session."
                        }
                    }
                    is HarnessEvent.ApprovalRequested, is HarnessEvent.SubagentStarted, is HarnessEvent.SubagentFinished -> Unit
                }
                saved?.let { s ->
                    val ended = event is HarnessEvent.TurnEnded
                    saveCursor(s.copy(cursor = current.cursor.encode(), turnOpen = !ended, updatedAt = now()))
                }
            }
        } catch (e: CancellationException) {
            retryTurn = null
            // Stop: the harness stops too. Its session has then ended, so the next message starts a new one.
            withContext(NonCancellable) {
                runCatching { run?.cancel() }
                forgetSession()
            }
            throw e
        } catch (e: Exception) {
            // The host went away mid-reply; the session is kept, so the next message reattaches to it.
            _error.value = "${host.displayName} stopped answering: ${e.message ?: e.javaClass.simpleName}"
        } finally {
            if (completed) retryTurn = null
            draft?.let { finishDraft(it, completed) }
        }
    }

    /**
     * The chat's harness session: the saved one, reattached, when it is on the same host and harness and its last turn
     * ended; otherwise a new one (an unfinished turn is interrupted first, so none of it lands in this reply).
     */
    private suspend fun openSession(
        host: app.stillwater.ai.harness.ExecutionHost, adapter: app.stillwater.ai.harness.HarnessAdapter, request: SessionRequest,
    ): Pair<HarnessSession, ResumeCursor>? {
        val saved = (harnessSessions?.session(chatId) ?: memorySession?.takeIf { memoryFolder == request.workingDir })?.takeIf { it.hostId == host.id && it.harnessId == adapter.id }
        if (saved != null) {
            val attached = (adapter.attach(host, saved.sessionId, request) as? HarnessStart.Started)?.session
            val cursor = ResumeCursor.decode(saved.cursor)?.takeIf { it.sessionId == saved.sessionId }
            if (attached != null && cursor != null && !saved.turnOpen) return attached to cursor
            if (attached != null) runCatching { withContext(NonCancellable) { attached.cancel() } }
        }
        forgetSession()
        memoryFolder = request.workingDir
        return when (val started = adapter.start(host, request)) {
            is HarnessStart.Refused -> {
                _error.value = started.reason
                null
            }
            is HarnessStart.Started -> started.session to ResumeCursor(started.session.id)
        }
    }

    private suspend fun saveSession(session: HarnessSessionEntity) {
        memorySession = session
        harnessSessions?.saveSession(session)
    }

    private suspend fun saveCursor(session: HarnessSessionEntity) {
        memorySession = session
        harnessSessions?.saveCursor(chatId, session.sessionId, session.cursor, session.turnOpen, session.updatedAt)
    }

    private suspend fun forgetSession() {
        memorySession = null
        harnessSessions?.forgetSession(chatId)
    }

    private fun now() = System.currentTimeMillis()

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

    /**
     * Resolved for every tool call, like [sandbox]: the chat may have switched sandbox since the last one. A chat
     * with an active worktree (#84) works in the worktree folder, still inside its sandbox folder.
     */
    private suspend fun sandboxFolder(): File? {
        val chat = dao.getChat(chatId) ?: return null
        val sandboxFolder = folderFor(chat.sandboxId)
        return worktreeFolderFor(chatId, sandboxFolder) ?: sandboxFolder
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
        if (originalTarget != turnTarget) return Decision.DENY
        val prompt = approval.copy(sandboxName = approvalSandboxName(original.sandboxId))
        val reply = CompletableDeferred<Decision>()
        decision = reply
        _approvalReceipt.value = null
        _pendingApproval.value = prompt
        var outcome = ApprovalOutcome.EXPIRED
        return try {
            val selected = withTimeoutOrNull(approvalTimeoutMs) {
                val external = approval.external
                if (external == null) reply.await()
                else select {
                    reply.onAwait { it }
                    external.onAwait { if (it) Decision.ALLOW_ONCE else Decision.DENY }
                }
            }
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
        /** #136: why a chat whose sandbox was removed doesn't reply. */
        const val SANDBOX_REMOVED = "This chat’s sandbox was removed. Continue in a new chat."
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
