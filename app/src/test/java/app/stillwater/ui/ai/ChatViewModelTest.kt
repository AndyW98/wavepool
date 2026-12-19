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

    @Test fun `switching a chat's sandbox saves it and new chats start in the last one picked`() = runBlocking<Unit> {
        val dao = db.ai()
        val work = sandboxes.create("Work")
        assertNull("new chats start in Default", vm.sandboxForNewChat())

        withTimeout(5000) { vm.setSandbox("chat", work.id).join() }
        assertEquals(work.id, dao.getChat("chat")?.sandboxId)
        assertEquals(work.id, settings.lastSandboxId)

        withTimeout(5000) { vm.newChat().join() }
        val created = checkNotNull(vm.selected.value).chatId
        assertEquals(work.id, dao.getChat(created)?.sandboxId)

        withTimeout(5000) { vm.setSandbox("chat", Sandboxes.DEFAULT_ID).join() }
        assertNull("Default is stored as null", dao.getChat("chat")?.sandboxId)
        assertNull(settings.lastSandboxId)
    }

    @Test fun `an unknown or deleted sandbox is never assigned and new chats fall back to Default`() = runBlocking<Unit> {
        val dao = db.ai()
        withTimeout(5000) { vm.setSandbox("chat", "missing").join() }
        assertNull(dao.getChat("chat")?.sandboxId)

        val work = sandboxes.create("Work")
        withTimeout(5000) { vm.setSandbox("chat", work.id).join() }
        sandboxes.delete(work.id)
        assertNull("the chat went with its sandbox", dao.getChat("chat"))
        assertNull(vm.sandboxForNewChat())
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

        vm.setSandbox("chat", work.id).join()
        vm.setConnection("chat", null).join()
        val session = vm.sessionFor("chat")
        assertEquals(workModel.id, session.connection()?.id)
        vm.setConnection("chat", personalModel.id).join()
        assertEquals(personalModel.id, session.connection()?.id)
        vm.setConnection("chat", null).join()
        assertEquals(workModel.id, session.connection()?.id)

        vm.setSandbox("chat", personal.id).join()
        assertEquals(personalModel.id, session.connection()?.id)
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

    @Test fun `a new sandbox from the chat starts with everything off and takes the chat`() = runBlocking<Unit> {
        withTimeout(5000) { vm.createSandbox("chat", "  Taxes ").join() }
        val id = checkNotNull(db.ai().getChat("chat")?.sandboxId)
        val taxes = checkNotNull(sandboxes.get(id))
        assertEquals("Taxes", taxes.name)
        assertEquals(SandboxSettings.ALL_OFF, taxes.settings)
        assertEquals(setOf("Default", "Taxes"), sandboxes.all().map { it.name }.toSet())
        assertEquals(id, settings.lastSandboxId)
    }

    @Test fun `the sandbox can't change while the chat is replying`() = runBlocking<Unit> {
        val work = sandboxes.create("Work")
        val session = vm.sessionFor("chat")
        val job = vm.send(session, "Hello")
        withTimeout(5000) { session.messages.first { it.lastOrNull()?.content == "First " } }
        withTimeout(5000) { vm.setSandbox("chat", work.id).join() }
        assertNull(db.ai().getChat("chat")?.sandboxId)
        letFinish.complete(Unit)
        withTimeout(5000) { job.join() }
        withTimeout(5000) { vm.setSandbox("chat", work.id).join() }
        assertEquals(work.id, db.ai().getChat("chat")?.sandboxId)
    }

    @Test fun `history rows and the bar fall back to Default`() {
        val default = app.stillwater.ai.sandbox.SandboxEntity(Sandboxes.DEFAULT_ID, "Default", "default", 1, 1)
        val work = app.stillwater.ai.sandbox.SandboxEntity("w", "Work", "w", 2, 2)
        val chat = AiChatEntity("c", "C", null, 1, 1)
        assertEquals(default, chatSandbox(chat, listOf(default, work)))
        assertEquals(work, chatSandbox(chat.copy(sandboxId = "w"), listOf(default, work)))
        assertEquals(default, chatSandbox(chat.copy(sandboxId = "gone"), listOf(default, work)))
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
}
