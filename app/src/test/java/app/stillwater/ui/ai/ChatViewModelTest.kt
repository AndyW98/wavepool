package app.stillwater.ui.ai

import app.stillwater.testing.testViewModelScope
import kotlinx.coroutines.cancel
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.AiClient
import app.stillwater.ai.AiSettings
import app.stillwater.ai.actions.AiActionRegistry
import app.stillwater.ai.agent.AiAgent
import app.stillwater.ai.agent.AiApprovals
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiMessageEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.provider.AiEvent
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ai.sandbox.settings
import app.stillwater.ai.worktree.GitResult
import app.stillwater.ai.worktree.GitRunner
import app.stillwater.ai.worktree.Worktrees
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatViewModelTest {
    private lateinit var db: StillwaterDatabase
    private lateinit var settings: AiSettings
    private lateinit var client: AiClient
    private lateinit var vm: ChatViewModel
    private lateinit var sandboxes: Sandboxes
    @get:Rule val temp = TemporaryFolder()
    private val connection = AiConnectionEntity("local", "Local", AiProviderType.OPENAI_COMPATIBLE,
        "http://localhost/v1", "model", null, isDefault = true, createdAt = 1)
    private val letFinish = CompletableDeferred<Unit>()
    private val requested = CompletableDeferred<AiRequest>()
    private val sentRequests = java.util.concurrent.ConcurrentLinkedQueue<AiRequest>()
    private val ended = CompletableDeferred<Unit>()
    private val vmScope = testViewModelScope()

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java).build()
        settings = AiSettings(ApplicationProvider.getApplicationContext()).apply { setEnabled(true) }
        client = AiClient(settings) {
            object : AiProvider {
                override suspend fun listModels() = listOf("model")
                override fun chat(request: AiRequest) = flow {
                    sentRequests.add(request)
                    requested.complete(request)
                    try {
                        emit(AiEvent.Text("First "))
                        letFinish.await()
                        emit(AiEvent.Text("reply"))
                        emit(AiEvent.Done)
                    } finally {
                        ended.complete(Unit)
                    }
                }
            }
        }
        val dao = db.ai()
        runBlocking {
            dao.upsertConnection(connection)
            dao.createChat(AiChatEntity("chat", "Chat", connection.id, 1, 1, "Chat instruction"))
        }
        settings.setCustomInstructions("Global instruction")
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        sandboxes = Sandboxes(
            db.sandboxes(), java.io.File(temp.root, "sandboxes"),
            context.getSharedPreferences("chat-vm-test-legacy", android.content.Context.MODE_PRIVATE),
        )
        vm = ChatViewModel(dao, settings, client, AiAgent(AiActionRegistry(emptyList()), AiApprovals(dao)), { SandboxSettings.ALL_ON },
            sandboxes = sandboxes,
            collectionTitle = { id -> mapOf("notes" to "Trip notes", "score" to "Practice score")[id] },
            scope = vmScope,
        ) { "File metadata" }
    }

    // The view models run on vmScope, never Dispatchers.Main, so no setMain/resetMain here (#113).
    @After fun tearDown() {
        vmScope.cancel()
        settings.setEnabled(false)
        runBlocking { client.cancelActive() }
        db.close()
    }

    @Test fun `delivers streamed text and ordered instructions`() = runBlocking {
        val session = vm.sessionFor("chat")
        val job = vm.send(session, "Hello")
        withTimeout(5000) { session.messages.first { it.lastOrNull()?.content == "First " } }
        val request = requested.await()
        assertEquals(AiRole.SYSTEM, request.messages.first().role)
        val system = request.messages.first().text
        assertTrue(system.indexOf("File metadata") < system.indexOf("Global instruction"))
        assertTrue(system.indexOf("Global instruction") < system.indexOf("Chat instruction"))
        letFinish.complete(Unit)
        withTimeout(5000) { job.join() }
        assertEquals("First reply", session.messages.first().last().content)
    }

    @Test fun `stop cancels and preserves partial text`() = runBlocking {
        val session = vm.sessionFor("chat")
        val job = vm.send(session, "Hello")
        withTimeout(5000) { session.messages.first { it.lastOrNull()?.content == "First " } }
        vm.stop(session)
        withTimeout(5000) { ended.await(); job.join() }
        assertEquals("First \n\n(Stopped)", session.messages.first().last().content)
    }

    @Test fun `page attachment is offered only for image-capable connections`() {
        val page = PdfAttachment(4) { byteArrayOf(1) }
        assertNull(vm.attachmentFor(connection, page))
        assertEquals(page, vm.attachmentFor(connection.copy(canSeeImages = true), page))
        assertNull(vm.attachmentFor(null, page))
    }

    @Test fun `attachment bytes reach only the provider and the page number is retained`() = runBlocking {
        db.ai().upsertConnection(connection.copy(canSeeImages = true))
        val session = vm.sessionFor("chat")
        val job = vm.send(session, "What is this?", page = PdfAttachment(4) { byteArrayOf(11, 22) })
        val request = withTimeout(5000) { requested.await() }
        assertArrayEquals(byteArrayOf(11, 22), request.messages.last().images.single())
        letFinish.complete(Unit)
        withTimeout(5000) { job.join() }
        val user = session.messages.first().first { it.role == AiRole.USER }
        assertTrue(user.toolCallJson.orEmpty().contains("attachedPage"))
        assertFalse(user.toolCallJson.orEmpty().contains("11"))
    }
    @Test fun `watch sends recent frames in order and stores their positions only`() = runBlocking {
        db.ai().upsertConnection(connection.copy(canSeeImages = true))
        val session = vm.sessionFor("chat")
        val video = VideoAttachment { VideoFrame(4000, byteArrayOf(33)) }
        val frames = listOf(VideoFrame(2000, byteArrayOf(11)), VideoFrame(2000, byteArrayOf(11)))
        val job = vm.send(session, "What happened?", ChatTarget(app.stillwater.source.SourceId.ThisDevice, "clip", video = video),
            takeVideoFrame = true, bufferedFrames = frames)
        val request = withTimeout(5000) { requested.await() }
        assertEquals(listOf(11, 33), request.messages.last().images.map { it.single().toInt() })
        assertTrue(request.messages.first().text.contains("2000, 4000"))
        letFinish.complete(Unit)
        withTimeout(5000) { job.join() }
        val user = session.messages.first().first { it.role == AiRole.USER }
        assertEquals(listOf(2000L, 4000L), app.stillwater.ai.agent.MessageDetails.decode(user.toolCallJson).attachedVideoPositions)
    }

    @Test fun `video buffer retains at most four distinct frames`() {
        val buffer = (1L..5L).map { VideoFrame(it, byteArrayOf()) }
        assertEquals(listOf(3L, 4L, 5L, 6L),
            combineVideoFrames(buffer, VideoFrame(6, byteArrayOf())).map { it.positionMs })
    }

    @Test fun `send uses the staged frames without recapturing or restoring removed items`() = runBlocking {
        db.ai().upsertConnection(connection.copy(canSeeImages = true))
        val video = VideoAttachment { error("The send should only use the composer previews") }
        val target = ChatTarget(app.stillwater.source.SourceId.ThisDevice, "clip", video = video)
        val frames = listOf(VideoFrame(1000L, byteArrayOf(1)), VideoFrame(2000L, byteArrayOf(2)))
        val job = vm.send(vm.sessionFor("chat"), "Look", target, bufferedFrames = frames.filterNot { it.positionMs == 1000L })
        val request = withTimeout(5000) { requested.await() }
        assertArrayEquals(byteArrayOf(2), request.messages.last().images.single())
        assertFalse(request.messages.first().text.contains("1000"))
        letFinish.complete(Unit)
        withTimeout(5000) { job.join() }
    }

    @Test fun `changing the collection sends only the current selected titles and pinned chats stay first`() = runBlocking {
        val dao = db.ai()
        dao.createChat(AiChatEntity("other", "Pinned", connection.id, 2, 2))
        vm.pin("other", true).join()
        val session = vm.sessionFor("chat")
        letFinish.complete(Unit)
        vm.setCollection("chat", setOf("notes")).join()
        withTimeout(5000) { vm.send(session, "First question").join() }
        vm.setCollection("chat", setOf("score", "deleted")).join()
        withTimeout(5000) { vm.send(session, "Second question").join() }
        val systems = sentRequests.map { it.messages.first().text }
        assertTrue(systems.first().contains("Trip notes"))
        assertTrue(systems.last().contains("Practice score"))
        assertFalse(systems.last().contains("Trip notes"))
        assertFalse(systems.last().contains("deleted"))
        assertEquals("other", vm.chats.first().first().id)
    }

    @Test fun `action result identifiers are matched within their own round`() {
        val events = listOf("first" to "search_library", "second" to "open_file").flatMap { (id, name) ->
            listOf(
                AiMessageEntity(id, "chat", AiRole.ASSISTANT, "", """{"toolCalls":[{"id":"call_0","name":"$name","argumentsJson":"{}"}]}""", 1),
                AiMessageEntity("$id-result", "chat", AiRole.TOOL, id, """{"toolCallId":"call_0"}""", 1),
            )
        }
        val grouped = groupChatActions(events)
        assertEquals(listOf(ChatActionResult("search_library", "first")), grouped.byMessage["first"])
        assertEquals(listOf(ChatActionResult("open_file", "second")), grouped.byMessage["second"])
        assertEquals(setOf("first-result", "second-result"), grouped.groupedResults)
    }

    @Test fun `search matches titles and conversation text literally`() = runBlocking {
        val dao = db.ai()
        dao.createChat(AiChatEntity("other", "Lecture", connection.id, 2, 2))
        dao.insertMessage(AiMessageEntity("prompt", "chat", AiRole.USER, "Find 100% of the score", null, 3))
        assertEquals(listOf("other"), vm.searchChats("LECTURE").first().map { it.id })
        assertEquals(listOf("chat"), vm.searchChats("100%").first().map { it.id })
        assertTrue(vm.searchChats("_").first().isEmpty())
    }

    @Test fun `forking preserves the transcript through the selected reply`() = runBlocking {
        val dao = db.ai()
        dao.insertMessages(listOf(
            AiMessageEntity("prompt", "chat", AiRole.USER, "Hello", null, 2),
            AiMessageEntity("reply", "chat", AiRole.ASSISTANT, "Hi", null, 2),
            AiMessageEntity("later", "chat", AiRole.USER, "Later", null, 3),
        ))
        val original = vm.sessionFor("chat")
        withTimeout(5000) { vm.fork(original, "reply").join() }
        val fork = checkNotNull(vm.selected.value)
        assertNotEquals("chat", fork.chatId)
        assertEquals(listOf("Hello", "Hi"), fork.messages.first().map { it.content })
        assertEquals(3, original.messages.first().size)
        assertEquals("Chat instruction", dao.getChat(fork.chatId)?.systemPrompt)
    }

    @Test fun `editing a prompt sends the replacement in a separate chat`() = runBlocking {
        val dao = db.ai()
        dao.insertMessages(listOf(
            AiMessageEntity("first-prompt", "chat", AiRole.USER, "Earlier question", null, 1),
            AiMessageEntity("first-reply", "chat", AiRole.ASSISTANT, "Earlier answer", null, 1),
            AiMessageEntity("prompt", "chat", AiRole.USER, "Original", null, 2),
            AiMessageEntity("reply", "chat", AiRole.ASSISTANT, "Prior answer", null, 2),
        ))
        val original = vm.sessionFor("chat")
        val job = vm.resend(original, "prompt", "Replacement")
        val request = withTimeout(5000) { requested.await() }
        assertEquals(listOf("Earlier question", "Earlier answer", "Replacement"), request.messages.drop(1).map { it.text })
        letFinish.complete(Unit)
        withTimeout(5000) { job.join() }
        assertEquals(listOf("Earlier question", "Earlier answer", "Original", "Prior answer"), original.messages.first().map { it.content })
        assertEquals(
            listOf("Earlier question", "Earlier answer", "Replacement", "First reply"),
            vm.selected.value?.messages?.first()?.map { it.content },
        )
    }

    @Test fun `a title set before sending survives the first reply`() = runBlocking {
        val dao = db.ai()
        dao.createChat(AiChatEntity("empty", "New chat", connection.id, 1, 1))
        withTimeout(5000) { vm.rename("empty", "  My reading notes  ").join() }
        val job = vm.send(vm.sessionFor("empty"), "Hello")
        withTimeout(5000) { requested.await() }
        letFinish.complete(Unit)
        withTimeout(5000) { job.join() }
        assertEquals("My reading notes", dao.getChat("empty")?.title)
    }

    @Test fun `resending a prompt with an old attachment creates no chat or request`() = runBlocking {
        db.ai().insertMessage(AiMessageEntity("prompt", "chat", AiRole.USER, "See page", """{"attachedPage":1}""", 2))
        withTimeout(5000) { vm.resend(vm.sessionFor("chat"), "prompt", "New question").join() }
        assertFalse(requested.isCompleted)
        assertEquals(listOf("chat"), vm.chats.first().map { it.id })
    }

    @Test fun `new chats are bound to the sandbox last selected for new chats, explicitly Default at first`() = runBlocking<Unit> {
        val dao = db.ai()
        assertEquals("new chats start in Default", Sandboxes.DEFAULT_ID, vm.sandboxForNewChat())
        withTimeout(5000) { vm.newChat().join() }
        val first = checkNotNull(vm.selected.value).chatId
        assertEquals("Default is written down, never null (#136)", Sandboxes.DEFAULT_ID, dao.getChat(first)?.sandboxId)

        val work = sandboxes.create("Work")
        withTimeout(5000) { vm.newChatIn(work.id, fromChatId = first, carryDraft = false).join() }
        assertEquals(work.id, settings.lastSandboxId)
        withTimeout(5000) { vm.newChat().join() }
        val second = checkNotNull(vm.selected.value).chatId
        assertEquals(work.id, dao.getChat(second)?.sandboxId)
        assertEquals("an earlier chat keeps its sandbox", Sandboxes.DEFAULT_ID, dao.getChat(first)?.sandboxId)

        withTimeout(5000) { vm.newChatIn(Sandboxes.DEFAULT_ID, fromChatId = null, carryDraft = false).join() }
        assertNull("Default is the sandbox for new chats again", settings.lastSandboxId)
        assertEquals(work.id, dao.getChat(second)?.sandboxId)
    }

    @Test fun `new chat in another sandbox carries the draft and leaves the old chat untouched`() = runBlocking<Unit> {
        val dao = db.ai()
        val work = sandboxes.create("Work")
        sandboxes.ensureDefault()
        val before = checkNotNull(dao.getChat("chat"))
        vm.select("chat")
        vm.setDraft("chat", "Half a thought")

        withTimeout(5000) { vm.newChatIn(work.id, fromChatId = "chat", carryDraft = true).join() }
        val created = checkNotNull(vm.selected.value).chatId
        assertNotEquals("chat", created)
        val chat = checkNotNull(dao.getChat(created))
        assertEquals(work.id, chat.sandboxId)
        assertNull("the new chat inherits no connection, instructions or files", chat.connectionId)
        assertNull(chat.systemPrompt)
        assertNull(chat.collectionJson)
        assertEquals("Half a thought", vm.draft(created))
        assertEquals("the old chat keeps its draft", "Half a thought", vm.draft("chat"))
        assertEquals("the old chat is unchanged", before, dao.getChat("chat"))
        assertTrue("no messages are copied", dao.observeMessages(created).first().isEmpty())

        withTimeout(5000) { vm.newChatIn(work.id, fromChatId = "chat", carryDraft = false).join() }
        assertEquals("", vm.draft(checkNotNull(vm.selected.value).chatId))
    }

    @Test fun `an unknown or deleted sandbox is never used and new chats fall back to Default`() = runBlocking<Unit> {
        val dao = db.ai()
        val count = vm.chats.first().size
        withTimeout(5000) { vm.newChatIn("missing", fromChatId = "chat", carryDraft = true).join() }
        assertEquals("no chat is created in a sandbox that doesn't exist", count, vm.chats.first().size)

        val work = sandboxes.create("Work")
        withTimeout(5000) { vm.newChatIn(work.id, fromChatId = null, carryDraft = false).join() }
        val inWork = checkNotNull(vm.selected.value).chatId
        sandboxes.delete(work.id)
        assertNull("the chat went with its sandbox", dao.getChat(inWork))
        assertEquals(Sandboxes.DEFAULT_ID, vm.sandboxForNewChat())
    }

    @Test fun `sandbox defaults stay independent and a thread can clear its override`() = runBlocking<Unit> {
        val dao = db.ai()
        val work = sandboxes.create("Work")
        val personal = sandboxes.create("Personal")
        val workModel = connection.copy(id = "work-model", model = "work-model", isDefault = false)
        val personalModel = connection.copy(
            id = "personal-model", model = "personal-model", isDefault = false, providerType = AiProviderType.ON_DEVICE,
        )
        dao.upsertConnection(workModel)
        dao.upsertConnection(personalModel)
        sandboxes.setDefaultConnection(work.id, workModel.id)
        sandboxes.setDefaultConnection(personal.id, personalModel.id)

        vm.newChatIn(work.id, fromChatId = null, carryDraft = false).join()
        val workChat = checkNotNull(vm.selected.value).chatId
        vm.setConnection(workChat, null).join()
        val session = vm.sessionFor(workChat)
        assertEquals(workModel.id, session.connection()?.id)
        vm.setConnection(workChat, personalModel.id).join()
        assertEquals(personalModel.id, session.connection()?.id)
        vm.setConnection(workChat, null).join()
        assertEquals(workModel.id, session.connection()?.id)

        vm.newChatIn(personal.id, fromChatId = workChat, carryDraft = false).join()
        assertEquals(personalModel.id, checkNotNull(vm.selected.value).connection()?.id)
        assertEquals("the Work chat keeps Work's model", workModel.id, session.connection()?.id)
        assertEquals(workModel.id, sandboxes.get(work.id)?.defaultConnectionId)

        vm.newChat().join()
        val created = checkNotNull(vm.selected.value)
        assertNull(dao.getChat(created.chatId)?.connectionId)
        assertEquals(personalModel.id, created.connection()?.id)

        sandboxes.setOnDeviceOnly(personal.id, true)
        sandboxes.setDefaultConnection(personal.id, workModel.id)
        assertEquals(personalModel.id, sandboxes.get(personal.id)?.defaultConnectionId)
        dao.deleteAndRepairDefault(workModel.id)
        assertNull(sandboxes.get(work.id)?.defaultConnectionId)
        assertEquals(personalModel.id, sandboxes.get(personal.id)?.defaultConnectionId)
    }

    @Test fun `a new sandbox from the chat starts with everything off and gets a new chat`() = runBlocking<Unit> {
        vm.setDraft("chat", "Draft")
        withTimeout(5000) { vm.createSandbox("chat", "  Taxes ", carryDraft = true).join() }
        val created = checkNotNull(vm.selected.value).chatId
        val id = checkNotNull(db.ai().getChat(created)?.sandboxId)
        val taxes = checkNotNull(sandboxes.get(id))
        assertEquals("Taxes", taxes.name)
        assertEquals(SandboxSettings.ALL_OFF, taxes.settings)
        assertEquals(setOf("Default", "Taxes"), sandboxes.all().map { it.name }.toSet())
        assertEquals(id, settings.lastSandboxId)
        assertEquals("Draft", vm.draft(created))
        assertNull("the chat it came from stays where it was", db.ai().getChat("chat")?.sandboxId)
    }

    @Test fun `a chat whose sandbox was removed can't send and continues in a new chat`() = runBlocking<Unit> {
        val dao = db.ai()
        db.openHelper.writableDatabase.execSQL("PRAGMA foreign_keys = OFF")
        dao.createChat(AiChatEntity("orphan", "Orphan", connection.id, 1, 1, sandboxId = "gone"))
        db.openHelper.writableDatabase.execSQL("PRAGMA foreign_keys = ON")
        val session = vm.sessionFor("orphan")
        withTimeout(5000) { vm.send(session, "Hello").join() }
        assertFalse("no request goes to the model", requested.isCompleted)
        assertEquals(app.stillwater.ai.agent.ChatSession.SANDBOX_REMOVED, session.error.value)
        assertTrue(dao.observeMessages("orphan").first().isEmpty())

        val work = sandboxes.create("Work")
        settings.setLastSandboxId(work.id)
        vm.setDraft("orphan", "Unsent")
        withTimeout(5000) { vm.continueInNewChat("orphan", carryDraft = true).join() }
        val created = checkNotNull(vm.selected.value).chatId
        assertNotEquals("orphan", created)
        val chat = checkNotNull(dao.getChat(created))
        assertEquals("the sandbox last selected for new chats", work.id, chat.sandboxId)
        assertNull(chat.connectionId)
        assertEquals("Unsent", vm.draft(created))
        assertEquals("the old chat is left as it was", "gone", dao.getChat("orphan")?.sandboxId)

        sandboxes.delete(work.id)
        withTimeout(5000) { vm.continueInNewChat("orphan", carryDraft = false).join() }
        val again = checkNotNull(vm.selected.value).chatId
        assertEquals("else Default", Sandboxes.DEFAULT_ID, dao.getChat(again)?.sandboxId)
        assertEquals("", vm.draft(again))
    }

    @Test fun `a chat's binding survives a new view model and a new app graph`() = runBlocking<Unit> {
        val dao = db.ai()
        val work = sandboxes.create("Work")
        sandboxes.setCodeExecution(work.id, app.stillwater.ai.sandbox.SandboxSwitch.ON)
        withTimeout(5000) { vm.newChatIn(work.id, fromChatId = null, carryDraft = false).join() }
        val id = checkNotNull(vm.selected.value).chatId

        // Process death: a new Sandboxes and view model over the same database, as a fresh AppContainer would build.
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val again = Sandboxes(
            db.sandboxes(), java.io.File(temp.root, "sandboxes"),
            context.getSharedPreferences("chat-vm-test-legacy", android.content.Context.MODE_PRIVATE),
        )
        val restarted = ChatViewModel(dao, settings, client, AiAgent(AiActionRegistry(emptyList()), AiApprovals(dao)),
            again::settingsForChat, sandboxes = again, scope = vmScope) { "" }
        restarted.selectRecent()
        assertEquals(id, restarted.selected.value?.chatId)
        val chat = checkNotNull(dao.getChat(id))
        assertEquals(work.id, chat.sandboxId)
        assertEquals(work.settings.copy(codeExecution = app.stillwater.ai.sandbox.SandboxSwitch.ON), again.settingsForChat(chat.sandboxId))
        assertEquals(again.folderOf(work), again.folderForChat(chat.sandboxId))
        assertEquals(work.id, again.browserSandboxForChat(chat.sandboxId)?.id)

        withTimeout(5000) { restarted.newChatIn(Sandboxes.DEFAULT_ID, fromChatId = id, carryDraft = false).join() }
        assertEquals("starting a chat elsewhere never retargets it", work.id, dao.getChat(id)?.sandboxId)
    }

    @Test fun `history rows and the bar show the bound sandbox or that it was removed`() {
        val default = app.stillwater.ai.sandbox.SandboxEntity(Sandboxes.DEFAULT_ID, "Default", "default", 1, 1)
        val work = app.stillwater.ai.sandbox.SandboxEntity("w", "Work", "w", 2, 2)
        val chat = AiChatEntity("c", "C", null, 1, 1)
        assertEquals("a pre-28 null row is Default", default, chatSandbox(chat, listOf(default, work)))
        assertEquals(default, chatSandbox(chat.copy(sandboxId = Sandboxes.DEFAULT_ID), listOf(default, work)))
        assertEquals(work, chatSandbox(chat.copy(sandboxId = "w"), listOf(default, work)))
        assertNull("a removed sandbox never shows as Default", chatSandbox(chat.copy(sandboxId = "gone"), listOf(default, work)))
        assertTrue(sandboxRemoved(chat.copy(sandboxId = "gone"), listOf(default, work)))
        assertFalse(sandboxRemoved(chat.copy(sandboxId = "w"), listOf(default, work)))
        assertFalse("not before the list loads", sandboxRemoved(chat.copy(sandboxId = "gone"), emptyList()))
        assertNull(chatSandbox(chat, emptyList()))
    }

    @Test fun `reopens the chat last open, else the most recent one`() = runBlocking<Unit> {
        val dao = db.ai()
        dao.createChat(AiChatEntity("older", "Older", connection.id, 0, 0))
        dao.createChat(AiChatEntity("newer", "Newer", connection.id, 5, 5))
        vm.select("older")
        assertEquals("older", settings.lastChatId)

        fun restarted() = ChatViewModel(dao, settings, client, AiAgent(AiActionRegistry(emptyList()), AiApprovals(dao)),
            { SandboxSettings.ALL_ON }, sandboxes = sandboxes, scope = vmScope) { "" }
        val again = restarted()
        again.selectRecent()
        assertEquals("the chat last open comes back after a restart", "older", again.selected.value?.chatId)

        dao.deleteChat("older")
        val afterDelete = restarted()
        afterDelete.selectRecent()
        assertEquals("newer", afterDelete.selected.value?.chatId)
    }

    @Test fun `drafts are kept per chat in the saved state`() {
        val dao = db.ai()
        val state = androidx.lifecycle.SavedStateHandle()
        fun withState() = ChatViewModel(dao, settings, client, AiAgent(AiActionRegistry(emptyList()), AiApprovals(dao)),
            { SandboxSettings.ALL_ON }, sandboxes = sandboxes, drafts = state, scope = vmScope) { "" }
        val first = withState()
        first.setDraft("chat", "Half a thought")
        assertEquals("", first.draft("other"))
        assertEquals("a view model rebuilt from the saved state has the draft", "Half a thought", withState().draft("chat"))
        first.setDraft("chat", "")
        assertEquals("", withState().draft("chat"))
    }

    @Test fun `a parallel task starts a new chat in the same sandbox and creates its worktree`() = runBlocking<Unit> {
        val dao = db.ai()
        val work = sandboxes.create("Work")
        withTimeout(5000) { vm.newChatIn(work.id, fromChatId = null, carryDraft = false).join() }
        val original = checkNotNull(vm.selected.value).chatId
        val git = object : GitRunner {
            override suspend fun run(dir: java.io.File, args: List<String>): GitResult = when {
                args == listOf("rev-parse", "--show-toplevel") -> GitResult(0, dir.absolutePath + "\n")
                args == listOf("symbolic-ref", "--short", "HEAD") -> GitResult(0, "main\n")
                else -> GitResult(0)
            }
        }
        val worktrees = Worktrees(
            db.worktrees(), git = git,
            sandboxFolder = { id -> sandboxes.folderForChat(id) },
        )
        val withTrees = ChatViewModel(
            dao, settings, client, AiAgent(AiActionRegistry(emptyList()), AiApprovals(dao)),
            { SandboxSettings.ALL_ON }, sandboxes = sandboxes, scope = vmScope, worktrees = worktrees,
        ) { "" }

        withTimeout(5000) { withTrees.newParallelTask(original).join() }

        val created = dao.observeChats().first().firstOrNull { it.id != original && it.title == PARALLEL_TASK_TITLE }
        assertNotNull("the new parallel task chat is created", created)
        assertEquals("the new chat stays in the same sandbox", work.id, created?.sandboxId)
        assertEquals("the original chat is never retargeted", work.id, dao.getChat(original)?.sandboxId)
        assertEquals("the new chat is selected", created?.id, withTrees.selected.value?.chatId)
        val record = db.worktrees().get(created?.id.orEmpty())
        assertEquals("wavepool/${created?.id}", record?.branch)
        assertEquals(work.id, record?.sandboxId)
        assertEquals(created?.id, record?.chatId)
        assertTrue(withTrees.worktreeMessage.value.orEmpty().contains("Worktree ready"))
    }

    @Test fun `a parallel task on a host keeps running there and never falls back to the phone`() = runBlocking<Unit> {
        val dao = db.ai()
        sandboxes.ensureDefault()
        dao.setChatExecutionTarget("chat", "h1", "opencode")
        val worktrees = Worktrees(db.worktrees(), sandboxFolder = { error("the phone's folder must not be used") })
        val withTrees = ChatViewModel(
            dao, settings, client, AiAgent(AiActionRegistry(emptyList()), AiApprovals(dao)),
            { SandboxSettings.ALL_ON }, sandboxes = sandboxes, scope = vmScope, worktrees = worktrees,
            hostGitPlace = { _, _ -> app.stillwater.ai.worktree.GitPlaceLookup.Gone(Worktrees.HOST_GONE) },
        ) { "" }

        assertEquals(GitSupport(false, Worktrees.HOST_GONE), withTrees.gitSupport("chat", Sandboxes.DEFAULT_ID))
        withTimeout(5000) { withTrees.newParallelTask("chat").join() }

        val created = checkNotNull(dao.observeChats().first().firstOrNull { it.title == PARALLEL_TASK_TITLE })
        assertEquals("h1" to "opencode", created.executionHostId to created.harnessId)
        assertNull(db.worktrees().get(created.id))
        assertEquals("${Worktrees.HOST_GONE} The task has no worktree.", withTrees.worktreeMessage.value)
    }

    @Test fun `Set up Git is offered only where it helps`() = runBlocking<Unit> {
        var found: app.stillwater.ai.worktree.RepositoryLookup = app.stillwater.ai.worktree.RepositoryLookup.None
        val git = object : GitRunner {
            override suspend fun run(dir: java.io.File, args: List<String>) = GitResult(0, "main\n")
            override suspend fun repositoryAt(dir: java.io.File) = found
        }
        val place = app.stillwater.ai.worktree.GitPlace("h1", "Termux", java.io.File("/w/s"), git)
        val withTrees = ChatViewModel(
            db.ai(), settings, client, AiAgent(AiActionRegistry(emptyList()), AiApprovals(db.ai())),
            { SandboxSettings.ALL_ON }, sandboxes = sandboxes, scope = vmScope, worktrees = Worktrees(db.worktrees()),
            hostGitPlace = { _, _ -> app.stillwater.ai.worktree.GitPlaceLookup.Ready(place) },
        ) { "" }
        assertTrue(withTrees.gitSupport("chat", "s").canSetUp)
        found = app.stillwater.ai.worktree.RepositoryLookup.Unavailable("no answer")
        assertFalse(withTrees.gitSupport("chat", "s").canSetUp)
        found = app.stillwater.ai.worktree.RepositoryLookup.Here(java.io.File("/w/s"))
        assertTrue(withTrees.gitSupport("chat", "s").supported)
    }

    @Test fun `a parallel task still opens a chat when worktrees are unavailable`() = runBlocking<Unit> {
        val dao = db.ai()
        val original = "chat"
        val withTrees = ChatViewModel(
            dao, settings, client, AiAgent(AiActionRegistry(emptyList()), AiApprovals(dao)),
            { SandboxSettings.ALL_ON }, sandboxes = sandboxes, scope = vmScope, worktrees = null,
        ) { "" }
        sandboxes.ensureDefault()

        withTimeout(5000) { withTrees.newParallelTask(original).join() }

        val created = dao.observeChats().first().firstOrNull { it.id != original && it.title == PARALLEL_TASK_TITLE }
        assertNotNull(created)
        assertEquals(Sandboxes.DEFAULT_ID, created?.sandboxId)
        assertNull("no worktree row without a worktree manager", db.worktrees().get(created?.id.orEmpty()))
        assertEquals(WORKTREES_UNAVAILABLE, withTrees.worktreeMessage.value)
        assertEquals(created?.id, withTrees.selected.value?.chatId)
    }
}
