package app.stillwater.ai.agent

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.AiClient
import app.stillwater.ai.AiSettings
import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.actions.AiActionSequence
import app.stillwater.ai.data.AiApprovalEntity
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.data.AiTier
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.provider.AiToolCall
import app.stillwater.ai.sandbox.SandboxCall
import app.stillwater.ai.sandbox.SandboxLibraryAccess
import app.stillwater.ai.sandbox.SandboxPolicy
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ai.worktree.WorktreeEntity
import app.stillwater.ai.worktree.WorktreeState
import app.stillwater.ai.worktree.Worktrees
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import kotlinx.coroutines.flow.first
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * The sandbox seen through a whole conversation: a chat bound to its sandbox while another chat starts elsewhere
 * (#136), a sandbox deleted mid-reply, a chat whose sandbox was removed, and plugins whose steps the sandbox treats
 * differently.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SandboxSwitchingTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var db: StillwaterDatabase
    private lateinit var settings: AiSettings
    private lateinit var sandboxes: Sandboxes
    private val connection = AiConnectionEntity("connection", "Local", AiProviderType.OPENAI_COMPATIBLE,
        "http://localhost/v1", "model", null, isDefault = true, createdAt = 1)

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).build()
        settings = AiSettings(context)
        settings.setEnabled(true)
        sandboxes = Sandboxes(
            db.sandboxes(), File(temp.root, "sandboxes"), context.getSharedPreferences("switching-test", Context.MODE_PRIVATE),
            defaultSettings = { SandboxSettings.ALL_ON },
        )
        runBlocking { db.ai().upsertConnection(connection) }
    }

    @After fun tearDown() {
        settings.setEnabled(false)
        db.close()
    }

    /** A fake tool that records the folder of the sandbox it ran in, and runs [during] while it runs. */
    private class Tool(override val id: String, private val during: suspend () -> Unit = {}) : AiAction {
        val folders = mutableListOf<File?>()
        override val description = id
        override val parametersJsonSchema = """{"type":"object"}"""
        override val readOnly = true
        override suspend fun run(argumentsJson: String): String {
            folders += currentCoroutineContext()[SandboxCall]?.folder?.invoke()
            during()
            return "$id ran"
        }
    }

    /** Calls one tool per round from [calls], recording what each round is offered, then answers. */
    private class Scripted(private val calls: List<String>) : AiProvider {
        val requests = mutableListOf<AiRequest>()
        override suspend fun listModels() = listOf("model")
        override fun chat(request: AiRequest) = flowOf(
            calls.getOrNull(requests.size)?.let { AiEvent.ToolCalls(listOf(AiToolCall("c${requests.size}", it, "{}"))) }
                ?: AiEvent.Text("Answer"),
            AiEvent.Done,
        ).also { requests += request }

        fun offered() = requests.map { request -> request.tools.map { it.name } }
        fun results() = requests.drop(1).map { request -> request.messages.last { it.role == AiRole.TOOL }.text }
    }

    @Test fun `a chat stays in its sandbox while a new chat starts in another mid-reply`() = runBlocking<Unit> {
        // #136: code runs in Work (no library); Reading can read the library but runs no code.
        val work = sandboxes.create("Work")
        sandboxes.setCodeExecution(work.id, SandboxSwitch.ON)
        val reading = sandboxes.create("Reading")
        sandboxes.setLibraryAccess(reading.id, SandboxLibraryAccess.READ_ONLY)
        db.ai().createChat(AiChatEntity("chat", "Chat", connection.id, 1, 1, sandboxId = work.id))

        // The owner starts a new chat in Reading while the first tool call is running: the running chat stays in Work.
        val code = Tool("list_sandbox_files") {
            if (db.ai().getChat("reading-chat") == null) {
                db.ai().createChat(AiChatEntity("reading-chat", "New chat", null, 2, 2, sandboxId = reading.id))
            }
        }
        val search = Tool("search_library")
        val provider = Scripted(listOf(code.id, code.id, search.id))
        val agent = AiAgent(AiActionRegistry(listOf(search, code)), AiApprovals(db.ai()))
        val session = ChatSession("chat", db.ai(), agent, sandboxes::settingsForChat, AiClient(settings) { provider }, this,
            sandboxes::folderForChat)
        withTimeout(10_000) { checkNotNull(session.send("Go")).join() }

        assertEquals(List(4) { listOf(code.id) }, provider.offered())
        val results = provider.results()
        assertEquals(listOf("list_sandbox_files ran", "list_sandbox_files ran"), results.take(2))
        assertTrue("Reading's library is never reachable from Work's chat", results[2].startsWith(SandboxPolicy.REFUSAL_PREFIX))
        assertEquals(listOf(sandboxes.folderOf(work), sandboxes.folderOf(work)), code.folders)
        assertEquals(emptyList<File?>(), search.folders)
        assertEquals(work.id, db.ai().getChat("chat")?.sandboxId)
        assertEquals(reading.id, db.ai().getChat("reading-chat")?.sandboxId)
        assertNull(session.error.value)
    }

    @Test fun `a chat whose sandbox was removed is read-only`() = runBlocking<Unit> {
        // The row outlived its sandbox (sandbox deletion normally takes its chats too): nothing may run, nothing is sent.
        db.openHelper.writableDatabase.execSQL("PRAGMA foreign_keys = OFF")
        db.ai().createChat(AiChatEntity("orphan", "Orphan", connection.id, 1, 1, sandboxId = "gone"))
        val code = Tool("list_sandbox_files")
        val provider = Scripted(listOf(code.id))
        val session = ChatSession("orphan", db.ai(), AiAgent(AiActionRegistry(listOf(code)), AiApprovals(db.ai())),
            sandboxes::settingsForChat, AiClient(settings) { provider }, this, sandboxes::folderForChat,
            sandboxRemoved = sandboxes::isRemoved)
        withTimeout(10_000) { checkNotNull(session.send("Go")).join() }

        assertEquals(ChatSession.SANDBOX_REMOVED, session.error.value)
        assertEquals("no model request", 0, provider.requests.size)
        assertEquals(emptyList<File?>(), code.folders)
        assertEquals("nothing was stored", 0, db.ai().observeMessages("orphan").first().size)
        assertTrue(sandboxes.isRemoved("gone"))
        assertFalse(sandboxes.isRemoved(null))
        assertFalse(sandboxes.isRemoved(Sandboxes.DEFAULT_ID))
        // Enforcement fails closed too, never falling back to Default's (here everything on) settings or folder.
        assertEquals(SandboxSettings.ALL_OFF, sandboxes.settingsForChat("gone"))
        assertNull(sandboxes.folderForChat("gone"))
        assertNull(sandboxes.browserSandboxForChat("gone"))
    }

    @Test fun `a chat's tool calls are logged in the sandbox it is in when each call ends`() = runBlocking<Unit> {
        val work = sandboxes.create("Work")
        sandboxes.setCodeExecution(work.id, SandboxSwitch.ON)
        db.ai().createChat(AiChatEntity("chat", "Chat", connection.id, 1, 1, sandboxId = work.id))
        db.ai().createChat(AiChatEntity("default-chat", "Chat", connection.id, 1, 1))
        val code = Tool("list_sandbox_files")
        val agent = AiAgent(AiActionRegistry(listOf(code)), AiApprovals(db.ai()))
        val log = app.stillwater.ai.sandbox.SandboxActivityLog(db.sandboxActivity(), enabled = { settings.enabled.value })
        for (chat in listOf("chat", "default-chat")) {
            val session = ChatSession(chat, db.ai(), agent, sandboxes::settingsForChat,
                AiClient(settings) { Scripted(listOf(code.id)) }, this, sandboxes::folderForChat, log)
            withTimeout(10_000) { checkNotNull(session.send("Go")).join() }
        }

        val inWork = db.sandboxActivity().all(work.id).single()
        assertEquals("chat", inWork.chatId)
        assertEquals("list_sandbox_files", inWork.action)
        assertEquals(app.stillwater.ai.sandbox.ActivityOutcome.DONE, inWork.outcome)
        assertEquals("default-chat", db.sandboxActivity().all(Sandboxes.DEFAULT_ID).single().chatId)
    }

    @Test fun `a chat with an active worktree runs tools in the worktree folder inside its sandbox`() = runBlocking<Unit> {
        val work = sandboxes.create("Work")
        sandboxes.setCodeExecution(work.id, SandboxSwitch.ON)
        db.ai().createChat(AiChatEntity("chat", "Chat", connection.id, 1, 1, sandboxId = work.id))
        val sandboxFolder = File(temp.root, "sandboxes").resolve(work.folder).apply { mkdirs() }
        val worktreeFolder = File(sandboxFolder, ".worktrees/chat").apply { mkdirs() }
        db.worktrees().upsert(
            WorktreeEntity("chat", work.id, "wavepool/chat", "main", ".worktrees/chat", 1, 1, state = WorktreeState.ACTIVE),
        )
        val worktrees = Worktrees(db.worktrees(), sandboxFolder = { id -> sandboxes.folderForChat(id) })
        val code = Tool("list_sandbox_files")
        val agent = AiAgent(AiActionRegistry(listOf(code)), AiApprovals(db.ai()))
        val session = ChatSession(
            "chat", db.ai(), agent, sandboxes::settingsForChat, AiClient(settings) { Scripted(listOf(code.id)) }, this,
            sandboxes::folderForChat,
            worktreeFolderFor = { chatId, folder -> worktrees.activeFolder(chatId, folder) },
        )

        withTimeout(10_000) { checkNotNull(session.send("Go")).join() }

        assertEquals(listOf(worktreeFolder.canonicalFile), code.folders.map { it?.canonicalFile })
        val used = checkNotNull(code.folders.single())
        assertTrue("tools stay inside the sandbox folder", used.canonicalPath.startsWith(sandboxFolder.canonicalPath + File.separator))
        // The sandbox's settings still apply to the worktree folder, and the base folder is untouched.
        assertEquals(work.id, db.ai().getChat("chat")?.sandboxId)
        assertFalse(File(sandboxFolder, "tool-output").exists())
    }

    @Test fun `a sandbox deleted mid-reply leaves the rest of the reply with nothing`() = runBlocking<Unit> {
        // Default is everything on here, so falling back to it would allow the code tool again.
        val work = sandboxes.create("Work")
        sandboxes.setCodeExecution(work.id, SandboxSwitch.ON)
        val code = Tool("run_python") { sandboxes.delete(work.id) }
        val provider = Scripted(listOf(code.id, code.id))
        val events = AiAgent(AiActionRegistry(listOf(code)), AiApprovals(db.ai())).run(
            provider, "model", emptyList(), true, { sandboxes.settingsForChat(work.id) },
            sandboxFolder = { sandboxes.folderForChat(work.id) },
        ) { _ -> error("No prompt expected") }.toList()

        assertEquals(AgentEvent.Done, events.last())
        assertEquals(listOf(listOf(code.id), emptyList(), emptyList()), provider.offered())
        assertEquals(
            listOf("run_python ran", SandboxPolicy.REFUSAL_PREFIX + "running code is off in this sandbox"),
            provider.results(),
        )
        assertEquals(listOf(sandboxes.folderOf(work)), code.folders)
    }

    /** A plugin of fake steps. */
    private class Plugin(private vararg val ids: String) : AiActionSequence {
        override val id = "plugin_mixed"
        override val description = "Mixed"
        override val parametersJsonSchema = """{"type":"object"}"""
        override val readOnly = false
        override fun steps() = ids.map { it to "{}" }
        override suspend fun run(argumentsJson: String): String = error("Plugin must delegate")
    }

    private data class MixedCase(
        val settings: SandboxSettings,
        /** The owner's answer to the run_python step's sandbox prompt, if there is one. */
        val codeAnswer: Decision,
        val offered: Boolean,
        val prompts: List<Pair<String, String?>>,
        val ran: List<String>,
    )

    @Test fun `a plugin with mixed steps is checked as a whole, then step by step`() = runBlocking<Unit> {
        val plugin = Plugin("search_library", "run_python", "queue_download")
        val ask = "this sandbox asks before running code"
        val all = listOf("search_library", "run_python", "queue_download")
        val cases = listOf(
            // Every step allowed: only the plugin's own Ask approval.
            MixedCase(SandboxSettings.ALL_ON, Decision.ALLOW_ONCE, true, listOf(plugin.id to null), all),
            // Code Ask: the run_python step asks as it runs; allowing it runs the rest.
            MixedCase(SandboxSettings.ALL_ON.copy(codeExecution = SandboxSwitch.ASK), Decision.ALLOW_ONCE, true,
                listOf(plugin.id to null, "run_python" to ask), all),
            // Denying that step stops the plugin there; the steps before it already ran.
            MixedCase(SandboxSettings.ALL_ON.copy(codeExecution = SandboxSwitch.ASK), Decision.DENY, true,
                listOf(plugin.id to null, "run_python" to ask), listOf("search_library")),
            // "Always allow" on the step's sandbox prompt counts as once.
            MixedCase(SandboxSettings.ALL_ON.copy(codeExecution = SandboxSwitch.ASK), Decision.ALWAYS_ALLOW, true,
                listOf(plugin.id to null, "run_python" to ask), all),
            // Any denied step (last, first or middle) denies the whole plugin before anything runs.
            MixedCase(SandboxSettings.ALL_ON.copy(libraryAccess = SandboxLibraryAccess.READ_ONLY), Decision.ALLOW_ONCE, false,
                emptyList(), emptyList()),
            MixedCase(SandboxSettings.ALL_ON.copy(libraryAccess = SandboxLibraryAccess.NONE), Decision.ALLOW_ONCE, false,
                emptyList(), emptyList()),
            MixedCase(SandboxSettings.ALL_ON.copy(codeExecution = SandboxSwitch.OFF), Decision.ALLOW_ONCE, false,
                emptyList(), emptyList()),
        )
        for (case in cases) {
            db.ai().deleteAllApprovals()
            val ran = mutableListOf<String>()
            val steps = all.map { id ->
                object : AiAction {
                    override val id = id
                    override val description = id
                    override val parametersJsonSchema = """{"type":"object"}"""
                    override val readOnly = true
                    override suspend fun run(argumentsJson: String): String { ran += id; return "ok" }
                }
            }
            val provider = Scripted(listOf(plugin.id))
            val prompts = mutableListOf<Pair<String, String?>>()
            AiAgent(AiActionRegistry(steps) { listOf(plugin) }, AiApprovals(db.ai()))
                .run(provider, "model", emptyList(), true, { case.settings }) { approval ->
                    prompts += approval.action.id to approval.sandboxReason
                    if (approval.action.id == plugin.id) Decision.ALLOW_ONCE else case.codeAnswer
                }.toList()

            assertEquals("$case", case.offered, plugin.id in provider.offered().first())
            assertEquals("$case", case.prompts, prompts)
            assertEquals("$case", case.ran, ran)
            if (!case.offered) {
                assertEquals("$case", true, provider.results().single().startsWith(SandboxPolicy.REFUSAL_PREFIX + "plugin_mixed step "))
            }
            assertNull("$case", db.ai().getApproval("run_python"))
        }
    }

    @Test fun `a plugin step's Never approval still stops it when the sandbox allows`() = runBlocking<Unit> {
        val plugin = Plugin("search_library", "run_python")
        db.ai().setApproval(AiApprovalEntity("run_python", AiTier.NEVER))
        val ran = mutableListOf<String>()
        val steps = listOf("search_library", "run_python").map { id ->
            object : AiAction {
                override val id = id
                override val description = id
                override val parametersJsonSchema = """{"type":"object"}"""
                override val readOnly = true
                override suspend fun run(argumentsJson: String): String { ran += id; return "ok" }
            }
        }
        val provider = Scripted(listOf(plugin.id))
        AiAgent(AiActionRegistry(steps) { listOf(plugin) }, AiApprovals(db.ai()))
            .run(provider, "model", emptyList(), true, { SandboxSettings.ALL_ON }) { _ -> Decision.ALLOW_ONCE }.toList()
        assertEquals(listOf("search_library"), ran)
        assertEquals("search_library: ok\nrun_python: The action was denied", provider.results().single())
    }
}
