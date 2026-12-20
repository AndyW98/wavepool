package app.stillwater.ai.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.AiClient
import app.stillwater.ai.AiDataWiper
import app.stillwater.ai.AiSettings
import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiMessageEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.provider.AiToolCall
import app.stillwater.ai.provider.ContextCut
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.SandboxActivityLog
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ai.workspace.AiWorkspace
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatSessionTest {
    @get:Rule val temp = TemporaryFolder()
    private lateinit var db: StillwaterDatabase
    private lateinit var settings: AiSettings
    private val connection = AiConnectionEntity("connection", "Local", AiProviderType.OPENAI_COMPATIBLE,
        "http://localhost/v1", "model", null, isDefault = true, createdAt = 1)
    private val agent get() = AiAgent(AiActionRegistry(emptyList()), AiApprovals(db.ai()))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java).build()
        settings = AiSettings(ApplicationProvider.getApplicationContext())
        settings.setEnabled(true)
        runBlocking {
            db.ai().upsertConnection(connection)
            db.ai().createChat(AiChatEntity("chat", "Chat", connection.id, 1, 1))
        }
    }

    @After fun tearDown() {
        settings.setEnabled(false)
        db.close()
    }

    @Test fun `a request cut to fit the context is reported until a reply needs no cut`() = runBlocking<Unit> {
        var cut: ContextCut? = ContextCut(summarisedMessages = 4, shortenedMessages = 1)
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                cut?.let { emit(AiEvent.Fitted(it)) }
                emit(AiEvent.Text("ok"))
                emit(AiEvent.Done)
            }
        }
        val client = AiClient(settings) { provider }
        val session = ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this)
        session.send("hello")?.join()
        assertEquals(ContextCut(summarisedMessages = 4, shortenedMessages = 1), session.contextCut.value)
        cut = null
        session.send("again")?.join()
        assertNull(session.contextCut.value)
    }

    @Test fun `switch off cancels streaming and blocks future requests`() = runBlocking {
        val began = CompletableDeferred<Unit>()
        val ended = CompletableDeferred<Unit>()
        var calls = 0
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                calls++
                try {
                    emit(AiEvent.Text("partial"))
                    began.complete(Unit)
                    awaitCancellation()
                } finally {
                    ended.complete(Unit)
                }
            }
        }
        val client = AiClient(settings) { provider }
        val session = ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this)
        session.send("hello")
        withTimeout(5000) { began.await() }
        settings.setEnabled(false)
        withTimeout(5000) { ended.await() }
        client.cancelActive()
        session.send("again")
        assertNull(client.provider(connection))
        assertEquals(1, calls)
    }

    @Test fun `wipe waits for every active stream before deleting data`() = runBlocking {
        db.ai().createChat(AiChatEntity("second", "Second", connection.id, 2, 2))
        val began = Channel<Unit>(2)
        var ended = 0
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                try {
                    emit(AiEvent.Text("partial"))
                    began.send(Unit)
                    awaitCancellation()
                } finally {
                    ended++
                }
            }
        }
        val client = AiClient(settings) { provider }
        ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this).send("first")
        ChatSession("second", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this).send("second")
        withTimeout(5000) { repeat(2) { began.receive() } }
        val keys = object : AiKeyStore {
            override fun encrypt(plain: String, connectionId: String): ByteArray = error("Unused")
            override fun decrypt(cipher: ByteArray, connectionId: String): String = error("Unused")
            override fun destroy() { assertEquals(2, ended) }
        }
        AiDataWiper(db.ai(), keys, client).wipe()
        assertTrue(db.ai().observeChats().first().isEmpty())
    }

    @Test fun `the live task follows a reply through an approval and is published while it runs`() = runBlocking<Unit> {
        val action = object : app.stillwater.ai.actions.AiAction {
            // A tool the sandbox knows (unknown tools fail closed before any approval).
            override val id = "search_library"
            override val description = "Search the library"
            override val parametersJsonSchema = """{"type":"object"}"""
            override val readOnly = true
            override suspend fun run(argumentsJson: String) = "Found"
        }
        db.ai().setApproval(app.stillwater.ai.data.AiApprovalEntity(action.id, app.stillwater.ai.data.AiTier.ASK))
        var round = 0
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                if (round++ == 0) emit(AiEvent.ToolCalls(listOf(app.stillwater.ai.provider.AiToolCall("c", action.id, "{}"))))
                else emit(AiEvent.Text("Kept it"))
                emit(AiEvent.Done)
            }
        }
        val status = AssistantStatus()
        val session = ChatSession(
            "chat", db.ai(), AiAgent(AiActionRegistry(listOf(action)), AiApprovals(db.ai())), { SandboxSettings.ALL_ON },
            AiClient(settings) { provider }, this, status = status,
        )
        val job = session.send("find it")
        withTimeout(5000) { session.pendingApproval.first { it != null } }
        assertEquals(TaskPhase.WAITING_FOR_APPROVAL, session.task.value?.phase)
        assertEquals(TaskPhase.WAITING_FOR_APPROVAL, status.tasks.value["chat"]?.phase)
        session.resolve(Decision.DENY)
        job?.join()
        val task = checkNotNull(session.task.value)
        assertEquals(TaskPhase.DONE, task.phase)
        assertEquals(listOf(StepState.DENIED), task.steps.map { it.state })
        assertEquals(ApprovalOutcome.DENIED, session.approvalReceipt.value?.outcome)
        assertTrue(status.tasks.value.isEmpty())
        session.dismissTask()
        assertNull(session.task.value)
    }

    @Test fun `a reply paused at the step limit continues from its saved rounds without running them again`() = runBlocking<Unit> {
        var runs = 0
        val action = object : AiAction {
            override val id = "search_library"
            override val description = "Search the library"
            override val parametersJsonSchema = """{"type":"object"}"""
            override val readOnly = true
            override suspend fun run(argumentsJson: String): String = "Result ${++runs}"
        }
        val requests = mutableListOf<AiRequest>()
        // The task needs six tool calls, one per response; then the model answers.
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                requests += request
                val done = request.messages.count { it.role == AiRole.TOOL }
                if (done < 6) emit(AiEvent.ToolCalls(listOf(AiToolCall("call-$done", action.id, "{}"))))
                else emit(AiEvent.Text("All done"))
                emit(AiEvent.Done)
            }
        }
        val session = ChatSession(
            "chat", db.ai(), AiAgent(AiActionRegistry(listOf(action)), AiApprovals(db.ai()), maxRounds = 4),
            { SandboxSettings.ALL_ON }, AiClient(settings) { provider }, this,
        )
        session.send("do the long task")?.join()

        val paused = checkNotNull(session.task.value)
        assertEquals(TaskPhase.STOPPED, paused.phase)
        assertTrue(paused.recoverable)
        assertEquals(4, paused.pausedAfterRounds)
        assertNull(session.error.value)
        assertTrue(session.canRetry)
        assertEquals(4, runs)
        val saved = db.ai().observeMessages("chat").first()
        assertEquals(4, saved.count { it.role == AiRole.TOOL })
        assertTrue(saved.none { it.toolCallJson in ChatSession.STOPPED_MARKERS || it.toolCallJson == ChatSession.STREAMING })

        session.retry()?.join()
        assertEquals(6, runs)
        // Continue sent the saved rounds back once, with the user's message, and no new user message.
        val resumed = requests[4].messages
        assertEquals(listOf("do the long task"), resumed.filter { it.role == AiRole.USER }.map { it.text })
        assertEquals((1..4).map { "Result $it" }, resumed.filter { it.role == AiRole.TOOL }.map { it.text })
        assertEquals(TaskPhase.DONE, session.task.value?.phase)
        assertFalse(session.canRetry)
        val finished = db.ai().observeMessages("chat").first()
        assertEquals((1..6).map { "Result $it" }, finished.filter { it.role == AiRole.TOOL }.map { it.content })
        assertEquals(1, finished.count { it.role == AiRole.USER })
        assertEquals("All done", finished.last().content)
    }

    @Test fun `dismissing a reply paused at the step limit drops its Continue`() = runBlocking<Unit> {
        val action = object : AiAction {
            override val id = "search_library"
            override val description = "Search the library"
            override val parametersJsonSchema = """{"type":"object"}"""
            override val readOnly = true
            override suspend fun run(argumentsJson: String) = "Found"
        }
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                emit(AiEvent.ToolCalls(listOf(AiToolCall("c${request.messages.size}", action.id, "{}"))))
                emit(AiEvent.Done)
            }
        }
        val session = ChatSession(
            "chat", db.ai(), AiAgent(AiActionRegistry(listOf(action)), AiApprovals(db.ai()), maxRounds = 2),
            { SandboxSettings.ALL_ON }, AiClient(settings) { provider }, this,
        )
        session.send("loop")?.join()
        assertTrue(session.canRetry)
        session.dismissTask()
        assertFalse(session.canRetry)
        assertNull(session.task.value)
    }

    @Test fun `a folder permission expires without making changes and is audited`() = runBlocking {
        val sandboxId = Sandboxes.DEFAULT_ID
        db.sandboxes().insert(SandboxEntity(sandboxId, "Default", sandboxId, 0, 0))
        val folder = temp.newFolder()
        val workspace = AiWorkspace({ _, _ -> error("Python must not run") }, { error("No network expected") })
        val action = workspace.actions.single { it.id == "request_sandbox_folder" }
        var round = 0
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                if (round++ == 0) emit(AiEvent.ToolCalls(listOf(
                    AiToolCall("one", action.id, """{"path":"output","reason":"Organize files"}"""),
                ))) else emit(AiEvent.Text("No action run"))
                emit(AiEvent.Done)
            }
        }
        val session = ChatSession("chat", db.ai(), AiAgent(AiActionRegistry(listOf(action)), AiApprovals(db.ai())),
            { SandboxSettings.ALL_OFF }, AiClient(settings) { provider }, this,
            folderFor = { folder }, activityLog = SandboxActivityLog(db.sandboxActivity(), { true }), approvalTimeoutMs = 50)
        withTimeout(5_000) { checkNotNull(session.send("Organize files")).join() }
        assertNull(session.pendingApproval.value)
        assertEquals(ApprovalOutcome.EXPIRED, session.approvalReceipt.value?.outcome)
        assertEquals(StepState.DENIED, session.task.value?.steps?.single()?.state)
        assertFalse(folder.resolve("output").exists())
        val entries = db.sandboxActivity().all(sandboxId).associateBy { it.action }
        val decision = entries.getValue("permission_${action.id}")
        assertEquals("chat", decision.chatId)
        assertEquals("Expired", decision.result)
        assertEquals(ActivityOutcome.REFUSED, decision.outcome)
        assertTrue(decision.summary.contains("path: output"))
        assertEquals(ActivityOutcome.DENIED, entries.getValue(action.id).outcome)
    }

    @Test fun `a failed reply keeps its task with the error, and stopping marks it stopped`() = runBlocking<Unit> {
        val began = CompletableDeferred<Unit>()
        var fail = true
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                if (fail) emit(AiEvent.Failed("Server busy"))
                else {
                    emit(AiEvent.Text("partial"))
                    began.complete(Unit)
                    awaitCancellation()
                }
            }
        }
        val session = ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON }, AiClient(settings) { provider }, this)
        session.send("hello")?.join()
        assertEquals(TaskPhase.FAILED, session.task.value?.phase)
        assertEquals("Server busy", session.task.value?.error)
        fail = false
        session.send("again")
        withTimeout(5000) { began.await() }
        assertEquals(TaskPhase.WRITING, session.task.value?.phase)
        session.stopAndWait()
        assertEquals(TaskPhase.STOPPED, session.task.value?.phase)
    }

    @Test fun `an unavailable inherited host refuses the request before opening a provider`() = runBlocking {
        val client = AiClient(settings) { error("Unavailable hosts must not use a local provider") }
        val session = ChatSession(
            "chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this,
            sandboxTargetFor = { ExecutionTarget("remote", "wavepool") },
        )
        session.send("hello")?.join()
        assertEquals(TaskPhase.FAILED, session.task.value?.phase)
        assertTrue(session.messages.first().isEmpty())
    }

    @Test fun `an unknown host's reason is shown and nothing reaches a provider`() = runBlocking {
        val client = AiClient(settings) { error("Unavailable hosts must not use a provider") }
        val registry = app.stillwater.ai.harness.HarnessRegistry()
        val session = ChatSession(
            "chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this,
            sandboxTargetFor = { ExecutionTarget("nas", "wavepool") }, resolveTarget = registry::resolve,
        )
        session.send("hello")?.join()
        assertEquals(TaskPhase.FAILED, session.task.value?.phase)
        assertEquals("This chat’s execution host “nas” isn’t set up on this device.", session.error.value)
    }

    @Test fun `an external harness never falls back to the native tools`() = runBlocking {
        val client = AiClient(settings) { error("External harness chats must not use the native agent") }
        val host = app.stillwater.testing.FakeExecutionHost()
        val adapter = app.stillwater.testing.FakeHarnessAdapter(onPrompt = {
            push { app.stillwater.ai.harness.HarnessEvent.TextDelta(it, "from the harness") }
            push { app.stillwater.ai.harness.HarnessEvent.TurnEnded(it) }
        })
        val registry = app.stillwater.ai.harness.HarnessRegistry(listOf(host), listOf(adapter))
        val session = ChatSession(
            "chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this,
            sandboxTargetFor = { ExecutionTarget(host.id, app.stillwater.testing.FakeHarnessAdapter.ID) },
            resolveTarget = registry::resolve,
        )
        session.send("hello")?.join()
        assertEquals(TaskPhase.DONE, session.task.value?.phase)
        assertEquals("from the harness", session.messages.first().last().content)
        // A host that can't enforce the sandbox reports that instead.
        host.capabilities = app.stillwater.testing.FakeExecutionHost.capabilities(host.id, enforces = emptySet())
        session.send("hello")?.join()
        assertTrue(session.error.value.orEmpty(), session.error.value.orEmpty().contains("can’t enforce this sandbox’s settings"))
    }

    @Test fun `a thread overrides either part of the sandbox execution target independently`() = runBlocking {
        val chat = checkNotNull(db.ai().getChat("chat"))
        val target = ExecutionTarget("remote", "custom")
        assertEquals(target, target.withThreadOverrides(chat))
        assertEquals(ExecutionTarget("android", "custom"), target.withThreadOverrides(chat.copy(executionHostId = "android")))
        assertEquals(ExecutionTarget("remote", "wavepool"), target.withThreadOverrides(chat.copy(harnessId = "wavepool")))
    }

    @Test fun `an approval cannot run a tool after the execution host changes`() = runBlocking {
        val action = object : AiAction {
            override val id = "search_library"
            override val description = "Find a file"
            override val parametersJsonSchema = """{"type":"object"}"""
            override val readOnly = false
            override suspend fun run(argumentsJson: String): String = error("Approval belonged to another host")
        }
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                emit(AiEvent.ToolCalls(listOf(AiToolCall("search", action.id, "{}"))))
                emit(AiEvent.Done)
            }
        }
        var target = ExecutionTarget.BUILT_IN
        val session = ChatSession(
            "chat", db.ai(), AiAgent(AiActionRegistry(listOf(action)), AiApprovals(db.ai())),
            { SandboxSettings.ALL_ON }, AiClient(settings) { provider }, this, sandboxTargetFor = { target },
        )
        val turn = checkNotNull(session.send("Find a file"))
        withTimeout(5000) { session.pendingApproval.first { it != null } }
        target = target.copy(hostId = "remote")
        session.resolve(Decision.ALLOW_ONCE)
        turn.join()
        assertEquals(TaskPhase.FAILED, session.task.value?.phase)
        assertEquals(StepState.DENIED, session.task.value?.steps?.single()?.state)
    }

    @Test fun `continue uses saved tool results and does not resend the prompt or action`() = runBlocking {
        db.ai().insertMessages(listOf(
            AiMessageEntity("user", "chat", AiRole.USER, "Look it up", null, 2),
            AiMessageEntity("action", "chat", AiRole.ASSISTANT, "", MessageDetails(
                toolCalls = listOf(AiToolCall("search", "search_library", "{}")),
            ).encode(), 2),
            AiMessageEntity("result", "chat", AiRole.TOOL, "One result", MessageDetails(toolCallId = "search").encode(), 2),
            AiMessageEntity("draft", "chat", AiRole.ASSISTANT, "", ChatSession.STREAMING, 2),
        ))
        val provider = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = flow {
                assertEquals(listOf(AiRole.USER, AiRole.ASSISTANT, AiRole.TOOL), request.messages.map { it.role })
                assertEquals("One result", request.messages.last().text)
                emit(AiEvent.Text("Found it"))
                emit(AiEvent.Done)
            }
        }
        val session = ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON }, AiClient(settings) { provider }, this)
        session.restore()
        assertTrue(session.task.value?.recoverable == true)
        checkNotNull(session.retry()).join()
        val rows = session.messages.first()
        assertEquals(1, rows.count { it.role == AiRole.USER })
        assertEquals(1, rows.count { it.role == AiRole.TOOL })
        assertEquals("Found it", rows.last().content)
    }

    @Test fun `an interrupted action cannot be replayed`() = runBlocking {
        db.ai().insertMessages(listOf(
            AiMessageEntity("user", "chat", AiRole.USER, "Run it", null, 2),
            AiMessageEntity("draft", "chat", AiRole.ASSISTANT, "", ChatSession.EXECUTING, 2),
        ))
        val session = ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON },
            AiClient(settings) { error("No provider expected") }, this)
        session.restore()
        assertEquals(TaskPhase.STOPPED, session.task.value?.phase)
        assertNull(session.retry())
    }

    @Test fun `restoring a partial response marks it stopped and drops pending approvals`() = runBlocking {
        db.ai().insertMessage(AiMessageEntity("draft", "chat", AiRole.ASSISTANT, "Partial", ChatSession.STREAMING, 2))
        val client = AiClient(settings) { error("Restoring must not build a provider") }
        val session = ChatSession("chat", db.ai(), agent, { SandboxSettings.ALL_ON }, client, this)
        session.restore()
        session.restore()
        assertEquals(TaskPhase.STOPPED, session.task.value?.phase)
        assertEquals(2L, session.task.value?.startedAt)
        assertEquals("Partial\n\n(Stopped)", db.ai().observeMessages("chat").first().single().content)
        assertNull(session.pendingApproval.value)
    }
}
