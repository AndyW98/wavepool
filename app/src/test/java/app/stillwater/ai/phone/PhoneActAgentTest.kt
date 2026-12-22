package app.stillwater.ai.phone

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.agent.AgentEvent
import app.stillwater.ai.agent.AiAgent
import app.stillwater.ai.agent.AiApprovals
import app.stillwater.ai.agent.Decision
import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.PendingApproval
import app.stillwater.ai.data.AiApprovalEntity
import app.stillwater.ai.data.AiTier
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.provider.AiToolCall
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.PhoneControlGrant
import app.stillwater.ai.sandbox.SandboxActivity
import app.stillwater.ai.sandbox.SandboxActivityLog
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** #87/#88: phone acts through the agent: who is asked, when, and what can't become "Always allow". */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PhoneActAgentTest {
    private lateinit var db: StillwaterDatabase
    private val hands = FakeHands(ScreenRead.Window(chatScreen()))
    private val session = FakeSession()
    private val tools = phoneActTools(PhoneActContext(hands, session, { true }, "app.wavepool", settleMs = 0))
    private val asked = mutableListOf<PendingApproval>()
    private val recorded = mutableListOf<SandboxActivity>()
    private val offered = mutableListOf<List<String>>()
    private var grant = PhoneControlGrant.READ_AND_ACT

    private inner class Scripted(private val calls: List<AiToolCall>) : AiProvider {
        private var round = 0
        override suspend fun listModels() = listOf("model")
        override fun chat(request: AiRequest): kotlinx.coroutines.flow.Flow<AiEvent> {
            offered += request.tools.map { it.name }
            return flowOf(calls.getOrNull(round++)?.let { AiEvent.ToolCalls(listOf(it)) } ?: AiEvent.Text("Done"), AiEvent.Done)
        }
    }

    private fun run(tool: String, args: String, decide: suspend (PendingApproval) -> Decision = { Decision.ALLOW_ONCE }): List<AgentEvent> =
        runBlocking {
            RememberingPhoneScreen({ hands.screen }, session.memory).read()
            AiAgent(AiActionRegistry(tools), AiApprovals(db.ai())).run(
                Scripted(listOf(AiToolCall("1", tool, args))), "model", emptyList(), true,
                { SandboxSettings.ALL_OFF.copy(phoneControl = grant) }, activity = { recorded += it },
            ) { asked += it; decide(it) }.toList()
        }

    private fun result(events: List<AgentEvent>) = (events.filterIsInstance<AgentEvent.ToolRound>().single().results.single()).text

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java).build()
    }
    @After fun tearDown() = db.close()

    @Test fun `a tap always asks, even when the tool is set to Always allow, and never offers Always allow`() = runBlocking<Unit> {
        db.ai().setApproval(AiApprovalEntity(PhoneTapAction.ID, AiTier.ALLOW))
        val events = run(PhoneTapAction.ID, """{"target":4}""") { Decision.ALWAYS_ALLOW }
        val approval = asked.single()
        assertFalse(approval.canAlwaysAllow)
        assertEquals("Send", approval.phone?.target)
        assertTrue(SensitiveCategory.MESSAGES in approval.phone!!.categories)
        assertTrue(result(events).contains("confirmed by the owner"))
        assertEquals(1, hands.performed.size)
        // The task card shows the act in plain words.
        assertTrue(events.any { it is AgentEvent.ActionStarted && LiveTask.labelFor(it.id) == "Tap on your phone" })
    }

    @Test fun `the agent runs each act against its own chat's read`() = runBlocking<Unit> {
        fun runIn(chat: String, vararg calls: Pair<String, String>) = runBlocking {
            val read = PhoneReadScreenAction(RememberingPhoneScreen({ hands.screen }, session.memory), { true }, ownPackage = "app.wavepool")
            AiAgent(AiActionRegistry(tools + read), AiApprovals(db.ai())).run(
                Scripted(calls.mapIndexed { i, (tool, args) -> AiToolCall("$i", tool, args) }), "model", emptyList(), true,
                { SandboxSettings.ALL_OFF.copy(phoneControl = grant) }, chatId = chat,
            ) { Decision.ALLOW_ONCE }.toList().filterIsInstance<AgentEvent.ToolRound>().map { it.results.single().text }
        }
        runIn("one", PhoneReadScreenAction.ID to "{}")
        assertEquals(PhoneActTool.READ_FIRST, runIn("two", PhoneTapAction.ID to """{"target":4}""").single())
        assertTrue(hands.performed.isEmpty())
        assertTrue(runIn("one", PhoneTapAction.ID to """{"target":4}""").single().startsWith("Tapped"))
    }

    @Test fun `Always allow on a tap is never saved`() = runBlocking<Unit> {
        run(PhoneTapAction.ID, """{"target":4}""") { Decision.ALWAYS_ALLOW }
        assertNull(db.ai().getApproval(PhoneTapAction.ID))
    }

    @Test fun `plain navigation follows the tool's approval, and can be always allowed`() = runBlocking<Unit> {
        hands.screen = ScreenRead.Window(chatScreen(packageName = "com.example.notes"))
        run(PhoneScrollAction.ID, """{"direction":"down"}""") { Decision.ALWAYS_ALLOW }
        assertTrue(asked.single().canAlwaysAllow)
        assertEquals(AiTier.ALLOW, db.ai().getApproval(PhoneScrollAction.ID)?.tier)
        asked.clear()
        run(PhoneScrollAction.ID, """{"direction":"down"}""") { error("no prompt expected") }
        assertTrue(asked.isEmpty())
        assertEquals(2, hands.performed.size)
    }

    @Test fun `sensitive navigation asks every time, whatever the approval`() = runBlocking<Unit> {
        db.ai().setApproval(AiApprovalEntity(PhoneScrollAction.ID, AiTier.ALLOW))
        hands.screen = ScreenRead.Window(
            chatScreen(packageName = "com.example.notes", extra = listOf(ScreenNode(className = "android.widget.EditText", editable = true, password = true))),
        )
        run(PhoneScrollAction.ID, """{"direction":"up"}""")
        val approval = asked.single()
        assertFalse(approval.canAlwaysAllow)
        assertEquals(setOf(SensitiveCategory.ACCOUNT), approval.phone?.categories)
    }

    @Test fun `Never refuses without reading or asking`() = runBlocking<Unit> {
        db.ai().setApproval(AiApprovalEntity(PhoneTapAction.ID, AiTier.NEVER))
        val reads = hands.reads
        run(PhoneTapAction.ID, """{"target":4}""") { error("no prompt expected") }
        assertEquals(reads, hands.reads)
        assertTrue(hands.performed.isEmpty())
    }

    @Test fun `Stop answers a pending confirmation no, and nothing is done`() = runBlocking<Unit> {
        val events = run(PhoneTapAction.ID, """{"target":4}""") { approval ->
            session.stop()
            if (approval.external!!.await()) Decision.ALLOW_ONCE else Decision.DENY
        }
        assertEquals("The action was denied", result(events))
        assertTrue(hands.performed.isEmpty())
        assertEquals(1, session.opened.size)
    }

    @Test fun `the overlay's answer is the confirmation's`() = runBlocking<Unit> {
        run(PhoneTapAction.ID, """{"target":4}""") { approval ->
            session.answer!!.complete(true)
            if (approval.external!!.await()) Decision.ALLOW_ONCE else Decision.DENY
        }
        assertEquals(1, hands.performed.size)
    }

    @Test fun `under Read the act tools are neither offered nor run`() = runBlocking<Unit> {
        grant = PhoneControlGrant.READ
        val events = run(PhoneTapAction.ID, """{"target":4}""") { error("no prompt expected") }
        assertTrue(offered.first().none { it in PHONE_ACT_TOOL_IDS })
        assertTrue(result(events).startsWith("Not allowed in this chat's sandbox"))
        assertTrue(hands.performed.isEmpty())
    }

    @Test fun `the activity log keeps the act, app and category, never typed text or screen text`() = runBlocking<Unit> {
        run(PhoneTypeAction.ID, """{"target":3,"text":"meet at the secret place"}""")
        val call = recorded.filterIsInstance<SandboxActivity.ToolCall>().single()
        assertEquals(ActivityOutcome.DONE, call.outcome)
        val summary = SandboxActivityLog.phoneArguments(call.arguments)
        assertEquals("target: 3, text: (24 chars)", summary)
        val line = SandboxActivityLog.summarizeResult(call.toolId, call.outcome, call.result)
        assertEquals("Typed 24 characters in WhatsApp (com.whatsapp) · sending a message or email · confirmed by the owner", line)
        assertFalse(line.contains("secret") || line.contains("Message"))
        assertEquals("link: tel link", SandboxActivityLog.phoneArguments("""{"link":"tel:5550100"}"""))
    }
}
