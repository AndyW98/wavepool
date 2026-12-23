package app.stillwater.ai.agent

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.AiClient
import app.stillwater.ai.AiSettings
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.harness.HarnessDecision
import app.stillwater.ai.harness.HarnessEvent
import app.stillwater.ai.harness.HarnessRegistry
import app.stillwater.ai.harness.HarnessToolCall
import app.stillwater.ai.harness.HarnessToolKind
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.testing.FakeExecutionHost
import app.stillwater.testing.FakeHarnessAdapter
import app.stillwater.testing.FakeHarnessSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #128: chats that run in an external harness, through [ChatSession] with the fake harness. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class HarnessChatTest {
    private lateinit var db: StillwaterDatabase
    private lateinit var settings: AiSettings
    private val host = FakeExecutionHost()
    private val target = ExecutionTarget(host.id, FakeHarnessAdapter.ID)
    private val write = HarnessToolCall("edit", HarnessToolKind.WRITE_FILE, """{"filePath":"notes.md"}""", listOf("notes.md"))

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java).build()
        settings = AiSettings(ApplicationProvider.getApplicationContext())
        settings.setEnabled(true)
        runBlocking { db.ai().createChat(AiChatEntity("chat", "New chat", null, 1, 1)) }
    }

    @After fun tearDown() {
        settings.setEnabled(false)
        db.close()
    }

    private fun CoroutineScope.session(adapter: FakeHarnessAdapter, sandbox: SandboxSettings = SandboxSettings.ALL_ON,
        hostFolder: suspend (String, String, String) -> String? = { _, _, folder -> folder }) = ChatSession(
        "chat", db.ai(), AiAgent(AiActionRegistry(emptyList()), AiApprovals(db.ai())), { sandbox },
        AiClient(settings) { error("A harness chat must not open a model provider") }, this,
        sandboxTargetFor = { target },
        resolveTarget = HarnessRegistry(listOf(host), listOf(adapter))::resolve,
        harnessSessions = db.harness(),
        hostFolderFor = hostFolder,
    )

    private val echo = FakeHarnessAdapter(onPrompt = { prompt ->
        push { HarnessEvent.TextDelta(it, "echo: $prompt") }
        push { HarnessEvent.TurnEnded(it) }
    })

    @Test fun `a reply streams from the harness and the next message goes on in the same session`() = runBlocking {
        val chat = session(echo)
        chat.send("hello")?.join()
        assertNull(chat.error.value)
        assertEquals(TaskPhase.DONE, chat.task.value?.phase)
        assertEquals(listOf("hello" to AiRole.USER, "echo: hello" to AiRole.ASSISTANT), chat.messages.first().map { it.content to it.role })
        assertEquals("hello", db.ai().getChat("chat")?.title)
        assertEquals("/work/default", echo.requests.single().workingDir)
        val saved = checkNotNull(db.harness().session("chat"))
        assertEquals("session-1", saved.sessionId)
        assertFalse(saved.turnOpen)

        // A new session object (the app restarted) reattaches and sends only the new message.
        session(echo).send("again")?.join()
        assertEquals(1, echo.sessions.size)
        assertEquals(listOf("hello", "again"), echo.sessions.getValue("session-1").work)
        assertEquals("echo: again", chat.messages.first().last().content)
    }

    @Test fun `a parallel task runs in its worktree, and not at all when that is missing`() = runBlocking {
        session(echo, hostFolder = { chat, _, folder -> "$folder/.worktrees/$chat" }).send("hello")?.join()
        assertEquals("/work/default/.worktrees/chat", echo.requests.single().workingDir)

        val missing = session(echo, hostFolder = { _, _, _ -> null })
        missing.send("again")?.join()
        assertTrue(missing.error.value.orEmpty(), missing.error.value.orEmpty().contains("worktree can’t be found"))
        assertEquals("nothing ran in the shared folder", 1, echo.requests.size)
    }

    @Test fun `an approval the harness asks for goes through the chat's card`() = runBlocking {
        val scope = this
        lateinit var adapter: FakeHarnessAdapter
        adapter = FakeHarnessAdapter(onPrompt = { scope.launch { approveThenEdit(adapter) } })
        val chat = session(adapter)
        val turn = checkNotNull(chat.send("Write a note"))
        val approval = withTimeout(5000) { chat.pendingApproval.first { it != null } }!!
        assertEquals("Fake harness wants to use edit", approval.action.description)
        assertFalse(approval.canAlwaysAllow)
        assertEquals(TaskPhase.WAITING_FOR_APPROVAL, chat.task.value?.phase)
        chat.resolve(Decision.ALLOW_ONCE)
        withTimeout(5000) { turn.join() }
        assertEquals(HarnessDecision.ALLOW_ONCE, adapter.sessions.getValue("session-1").responses["a1"])
        assertEquals(StepState.DONE, chat.task.value?.steps?.single()?.state)
        assertEquals("Done.", chat.messages.first().last().content)
    }

    private suspend fun approveThenEdit(adapter: FakeHarnessAdapter, call: HarnessToolCall = write) {
        val s: FakeHarnessSession = adapter.sessions.getValue("session-1")
        s.push { HarnessEvent.ApprovalRequested(it, "a1", call) }
        while (s.responses["a1"] == null) delay(10)
        if (s.responses["a1"] == HarnessDecision.ALLOW_ONCE) {
            s.push { HarnessEvent.ToolCallStarted(it, "c1", call, approvalId = "a1") }
            s.push { HarnessEvent.ToolCallFinished(it, "c1", ok = true, summary = "Wrote notes.md") }
        }
        s.push { HarnessEvent.TextDelta(it, "Done.") }
        s.push { HarnessEvent.TurnEnded(it) }
    }

    @Test fun `a tool that runs without approval stops the harness and ends its session`() = runBlocking {
        val adapter = FakeHarnessAdapter(onPrompt = {
            push { HarnessEvent.ToolCallStarted(it, "c1", write) }
            push { HarnessEvent.TurnEnded(it) }
        })
        val chat = session(adapter)
        chat.send("Write a note")?.join()
        assertEquals(TaskPhase.FAILED, chat.task.value?.phase)
        assertTrue(chat.error.value.orEmpty(), chat.error.value.orEmpty().contains("without the owner's approval"))
        assertEquals(1, adapter.sessions.getValue("session-1").cancels)
        assertNull(db.harness().session("chat"))
    }

    @Test fun `a tool the sandbox refuses is denied without asking`() = runBlocking {
        val scope = this
        lateinit var adapter: FakeHarnessAdapter
        val unknown = HarnessToolCall("opencode.json", HarnessToolKind.OTHER)
        adapter = FakeHarnessAdapter(onPrompt = { scope.launch { approveThenEdit(adapter, unknown) } })
        val chat = session(adapter)
        withTimeout(5000) { chat.send("Change your settings")?.join() }
        assertNull(chat.pendingApproval.value)
        assertEquals(HarnessDecision.DENY, adapter.sessions.getValue("session-1").responses["a1"])
        assertEquals(TaskPhase.DONE, chat.task.value?.phase)
    }

    @Test fun `stop cancels the harness and the next message starts a new session`() = runBlocking {
        val adapter = FakeHarnessAdapter(onPrompt = { push { HarnessEvent.TextDelta(it, "working") } })
        val chat = session(adapter)
        chat.send("Long job")
        withTimeout(5000) { chat.messages.first { list -> list.any { it.content == "working" } } }
        chat.stopAndWait()
        assertEquals(TaskPhase.STOPPED, chat.task.value?.phase)
        assertEquals(1, adapter.sessions.getValue("session-1").cancels)
        assertNull(db.harness().session("chat"))
    }

    @Test fun `a turn left open by a restart is interrupted and a new session starts`() = runBlocking {
        session(echo).send("hello")?.join()
        val saved = checkNotNull(db.harness().session("chat"))
        db.harness().saveCursor("chat", saved.sessionId, saved.cursor, turnOpen = true, at = 5)
        val chat = session(echo)
        chat.send("again")?.join()
        assertEquals(1, echo.sessions.getValue("session-1").cancels)
        assertEquals(listOf("again"), echo.sessions.getValue("session-2").work)
        assertEquals("session-2", db.harness().session("chat")?.sessionId)
        assertNull(chat.error.value)
    }

    @Test fun `a sandbox without Run code on doesn't start a harness`() = runBlocking {
        val chat = session(echo, SandboxSettings.ALL_ON.copy(codeExecution = app.stillwater.ai.sandbox.SandboxSwitch.ASK))
        chat.send("hello")?.join()
        assertEquals("Fake harness works on the sandbox’s files: set Run code to On in this sandbox to use it.", chat.error.value)
        assertTrue(echo.sessions.isEmpty())
        assertTrue(chat.messages.first().isEmpty())
    }

    @Test fun `images aren't sent to a harness`() = runBlocking {
        val chat = session(echo)
        chat.send("look", images = listOf(byteArrayOf(1)))?.join()
        assertEquals("Fake harness chats take text only.", chat.error.value)
        assertTrue(echo.sessions.isEmpty())
        assertNotNull(chat.task.value)
    }
}
