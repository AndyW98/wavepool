package app.stillwater.ai.sandbox

import android.content.Context
import android.content.SharedPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.browser.BrowserSandbox
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiSiteRuleEntity
import app.stillwater.ai.data.AiTier
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SandboxesTest {
    @get:Rule val temp = TemporaryFolder()

    private lateinit var db: StillwaterDatabase
    private lateinit var legacy: SharedPreferences
    private lateinit var root: File
    private lateinit var sandboxes: Sandboxes
    private var now = 100L
    private var ids = 0

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).allowMainThreadQueries().build()
        legacy = context.getSharedPreferences("sandboxes-test-legacy", Context.MODE_PRIVATE)
        root = File(temp.root, "sandboxes")
        sandboxes = Sandboxes(db.sandboxes(), root, legacy, clock = { now }, newId = { "s${++ids}" })
    }

    @After fun tearDown() = db.close()

    private fun chat(id: String, sandboxId: String?) =
        AiChatEntity(id = id, title = id, connectionId = null, createdAt = 1, updatedAt = 1, sandboxId = sandboxId)

    @Test fun `Default is created once, with everything off and its own folder`() = runBlocking {
        val first = sandboxes.ensureDefault()
        now = 200L
        val second = sandboxes.ensureDefault()

        assertEquals(first, second)
        assertEquals(Sandboxes.DEFAULT_ID, first.id)
        assertEquals("Default", first.name)
        assertEquals(100L, first.createdAt)
        assertEquals(SandboxSwitch.OFF, first.network)
        assertEquals(SandboxLibraryAccess.NONE, first.libraryAccess)
        assertEquals(SandboxSwitch.OFF, first.codeExecution)
        assertFalse(first.browser)
        assertEquals(File(root, "default"), sandboxes.defaultFolder())
        assertTrue(File(root, "default").isDirectory)
        assertEquals(listOf(first), db.sandboxes().observeAll().first())
    }

    @Test fun `create with no config is all off and runs on this phone`() = runBlocking {
        val made = sandboxes.create("Plain")
        assertEquals(SandboxSettings.ALL_OFF, made.settings)
        assertNull(made.executionHostId)
        assertNull(made.harnessId)
        assertNull(made.defaultConnectionId)
    }

    @Test fun `create stores the chosen settings, target and model with the sandbox`() = runBlocking {
        val chosen = SandboxSettings(
            SandboxSwitch.ASK, SandboxLibraryAccess.READ_ONLY, SandboxSwitch.ON, browser = true,
            onDeviceOnly = true, phoneControl = PhoneControlGrant.READ,
        )
        val made = sandboxes.create(
            " Lab ",
            NewSandboxConfig(chosen, app.stillwater.ai.agent.ExecutionTarget("h1", "opencode"), "conn1"),
        )
        val stored = sandboxes.get(made.id)!!
        assertEquals("Lab", stored.name)
        assertEquals(chosen, stored.settings)
        assertEquals("h1", stored.executionHostId)
        assertEquals("opencode", stored.harnessId)
        assertEquals("conn1", stored.defaultConnectionId)
        assertEquals(chosen, sandboxes.settingsForChat(made.id))
    }

    @Test fun `a built-in target in the config is stored as none`() = runBlocking {
        val made = sandboxes.create("Phone", NewSandboxConfig(target = app.stillwater.ai.agent.ExecutionTarget.BUILT_IN))
        assertNull(sandboxes.get(made.id)!!.executionHostId)
    }

    @Test fun `a chat without a sandbox, or with an unknown one, belongs to Default`() = runBlocking {
        assertEquals(Sandboxes.DEFAULT_ID, sandboxes.forChat(null).id)
        assertEquals(Sandboxes.DEFAULT_ID, sandboxes.forChat("gone").id)
        val work = sandboxes.create("Work")
        assertEquals(work, sandboxes.forChat(work.id))
    }

    @Test fun `enforcement fails closed for a sandbox that no longer exists`() = runBlocking<Unit> {
        val seeded = Sandboxes(db.sandboxes(), root, legacy, defaultSettings = { SandboxSettings.ALL_ON }, clock = { now })
        assertEquals(SandboxSettings.ALL_ON, seeded.settingsForChat(null))
        assertEquals(SandboxSettings.ALL_ON, seeded.settingsForChat(Sandboxes.DEFAULT_ID))
        assertEquals(File(root, "default"), seeded.folderForChat(null))
        val work = seeded.create("Work")
        seeded.setCodeExecution(work.id, SandboxSwitch.ON)
        assertEquals(SandboxSettings.ALL_OFF.copy(codeExecution = SandboxSwitch.ON), seeded.settingsForChat(work.id))
        assertEquals(seeded.folderOf(work), seeded.folderForChat(work.id))

        // A chat read just before its sandbox was deleted must not borrow Default's (here: everything on) settings or folder.
        seeded.delete(work.id)
        assertEquals(SandboxSettings.ALL_OFF, seeded.settingsForChat(work.id))
        assertNull(seeded.folderForChat(work.id))
        assertEquals(SandboxSettings.ALL_OFF, seeded.settingsForChat("never-existed"))
        assertNull(seeded.folderForChat("never-existed"))
    }

    @Test fun `on-device model only is saved per sandbox and read for its chats`() = runBlocking<Unit> {
        val default = sandboxes.ensureDefault()
        val work = sandboxes.create("Work")
        assertFalse(default.onDeviceOnly)
        assertFalse(work.onDeviceOnly)
        now = 300L
        sandboxes.setOnDeviceOnly(work.id, true)
        assertTrue(sandboxes.settingsForChat(work.id).onDeviceOnly)
        assertEquals(300L, sandboxes.get(work.id)?.updatedAt)
        assertFalse("Default is unchanged", sandboxes.settingsForChat(null).onDeviceOnly)
        sandboxes.setOnDeviceOnly(work.id, false)
        assertFalse(sandboxes.settingsForChat(work.id).onDeviceOnly)
    }

    @Test fun `the old preferences workspace moves into Default as files, once`() = runBlocking {
        legacy.edit().putString(
            Sandboxes.LEGACY_KEY,
            """{"notes.txt":"hello","script.py":"print(1)","../escape.txt":"bad"}""",
        ).commit()
        File(root, "default").mkdirs()
        File(root, "default/script.py").writeText("kept")

        val folder = sandboxes.defaultFolder()

        assertEquals("hello", File(folder, "notes.txt").readText())
        assertEquals("existing files are never overwritten", "kept", File(folder, "script.py").readText())
        assertFalse(File(root, "escape.txt").exists())
        assertNull(legacy.getString(Sandboxes.LEGACY_KEY, null))
        assertEquals(setOf("notes.txt", "script.py"), folder.list()!!.toSet())
    }

    @Test fun `an unreadable preferences workspace is dropped`() = runBlocking {
        legacy.edit().putString(Sandboxes.LEGACY_KEY, "not json").commit()
        val folder = sandboxes.defaultFolder()
        assertTrue(folder.list()!!.isEmpty())
        assertNull(legacy.getString(Sandboxes.LEGACY_KEY, null))
    }

    @Test fun `new sandboxes start with everything off and an empty folder of their own`() = runBlocking<Unit> {
        val work = sandboxes.create("  Work ")
        assertEquals("s1", work.id)
        assertEquals("Work", work.name)
        assertEquals(SandboxEntity("s1", "Work", "s1", 100L, 100L), work)
        assertTrue(sandboxes.folderOf(work).isDirectory)
        assertEquals(File(root, "s1"), sandboxes.folderOf(work))
        assertThrows(IllegalArgumentException::class.java) { runBlocking { sandboxes.create(" ") } }
    }

    @Test fun `rename updates the name and time`() = runBlocking {
        val work = sandboxes.create("Work")
        now = 300L
        sandboxes.rename(work.id, "Taxes")
        val renamed = sandboxes.get(work.id)!!
        assertEquals("Taxes", renamed.name)
        assertEquals(300L, renamed.updatedAt)
    }

    @Test fun `deleting a sandbox can keep its chats as removed-sandbox chats`() = runBlocking {
        sandboxes.ensureDefault()
        val work = sandboxes.create("Work")
        db.ai().createChat(chat("in-work", work.id))
        db.ai().createChat(chat("in-default", null))

        sandboxes.delete(work.id, deleteChats = false)

        assertNull(sandboxes.get(work.id))
        val kept = db.ai().getChat("in-work")!!
        assertEquals(work.id, kept.sandboxId) // not Default, not null
        assertTrue(sandboxes.isRemoved(kept.sandboxId))
        assertEquals(SandboxSettings.ALL_OFF, sandboxes.settingsForChat(kept.sandboxId))
        assertEquals(setOf("in-work", "in-default"), db.ai().observeChats().first().map { it.id }.toSet())
    }

    @Test fun `deleting a sandbox deletes its chats and folder but Default stays`() = runBlocking {
        sandboxes.ensureDefault()
        val work = sandboxes.create("Work")
        File(sandboxes.folderOf(work), "a.txt").writeText("x")
        db.ai().createChat(chat("in-work", work.id))
        db.ai().createChat(chat("in-default", null))

        sandboxes.delete(work.id)

        assertNull(sandboxes.get(work.id))
        assertFalse(File(root, work.folder).exists())
        assertEquals(listOf("in-default"), db.ai().observeChats().first().map { it.id })
        assertThrows(IllegalArgumentException::class.java) { runBlocking { sandboxes.delete(Sandboxes.DEFAULT_ID) } }
        assertTrue(File(root, "default").isDirectory)
    }

    @Test fun `deleting a sandbox deletes its site rules and browser profile, not Default's`() = runBlocking {
        val deleted = mutableListOf<String>()
        val sandboxes = Sandboxes(db.sandboxes(), root, legacy, clock = { now }, newId = { "s${++ids}" }, onDeleted = { deleted += it.id })
        sandboxes.ensureDefault()
        val work = sandboxes.create("Work")
        db.ai().setSiteRule(AiSiteRuleEntity("example.com", "browser.browse", AiTier.NEVER, sandboxId = work.id))
        db.ai().setSiteRule(AiSiteRuleEntity("example.com", "browser.browse", AiTier.ALLOW, sandboxId = Sandboxes.DEFAULT_ID))

        sandboxes.delete(work.id)

        assertEquals(listOf(work.id), deleted)
        assertEquals(listOf(Sandboxes.DEFAULT_ID), db.ai().allSiteRules().map { it.sandboxId })
    }

    @Test fun `a chat's browser sandbox is its own, Default for none, and nothing once deleted`() = runBlocking {
        val work = sandboxes.create("Work")
        assertEquals(BrowserSandbox(work.id, "Work", "sandbox-${work.id}-${work.createdAt}"), sandboxes.browserSandboxForChat(work.id))
        val default = sandboxes.ensureDefault()
        assertEquals(BrowserSandbox.profileName(Sandboxes.DEFAULT_ID, default.createdAt), sandboxes.browserSandboxForChat(null)?.profile)
        assertEquals(sandboxes.browserSandboxForChat(null), sandboxes.browserSandboxForChat(Sandboxes.DEFAULT_ID))
        sandboxes.delete(work.id)
        assertNull(sandboxes.browserSandboxForChat(work.id))
    }

    @Test fun `folder names are single safe path segments`() {
        assertTrue(Sandboxes.validFolderName("default"))
        assertTrue(Sandboxes.validFolderName("0b9c-41_ab"))
        assertFalse(Sandboxes.validFolderName(".."))
        assertFalse(Sandboxes.validFolderName("a/b"))
        assertFalse(Sandboxes.validFolderName(""))
        assertThrows(IllegalArgumentException::class.java) {
            sandboxes.folderOf(SandboxEntity("x", "X", "../x", 0, 0))
        }
    }

    @Test fun `wiping AI data removes the rows, folders and legacy workspace, and Default comes back empty`() = runBlocking {
        File(sandboxes.defaultFolder(), "notes.txt").writeText("hello")
        val work = sandboxes.create("Work")
        db.ai().createChat(chat("in-work", work.id))
        legacy.edit().putString(Sandboxes.LEGACY_KEY, """{"late.txt":"x"}""").commit()

        db.ai().wipeAll()
        sandboxes.deleteAllFiles()

        assertTrue(db.sandboxes().all().isEmpty())
        assertFalse(root.exists())
        assertNull(legacy.getString(Sandboxes.LEGACY_KEY, null))
        val folder = sandboxes.defaultFolder()
        assertTrue(folder.list()!!.isEmpty())
        assertEquals(listOf(Sandboxes.DEFAULT_ID), sandboxes.all().map { it.id })
    }

    @Test fun `Default takes its settings from the seed once, on creation only`() = runBlocking {
        var seed = SandboxSettings(SandboxSwitch.ON, SandboxLibraryAccess.READ_WRITE, SandboxSwitch.ON, browser = true)
        val seeded = Sandboxes(db.sandboxes(), root, legacy, defaultSettings = { seed }, clock = { now }, newId = { "s${++ids}" })

        val first = seeded.ensureDefault()
        assertEquals(seed, first.settings)

        seed = SandboxSettings.ALL_OFF
        seeded.setNetwork(Sandboxes.DEFAULT_ID, SandboxSwitch.ASK)
        assertEquals("an existing Default keeps its own settings", SandboxSwitch.ASK, seeded.ensureDefault().network)
        assertEquals(SandboxSwitch.ON, seeded.ensureDefault().codeExecution)
        assertEquals("new sandboxes ignore the seed", SandboxSettings.ALL_OFF, seeded.create("Work").settings)
    }

    @Test fun `Default is seeded from the old global Python settings`() {
        // #26: the browser needs Network, so Default's Network is never Off: Ask each time unless it was fully on.
        assertEquals(
            SandboxSettings(SandboxSwitch.ASK, SandboxLibraryAccess.READ_WRITE, SandboxSwitch.OFF, browser = true),
            Sandboxes.seedDefault(pythonEnabled = false, pythonNetwork = false),
        )
        assertEquals(
            "network without Python was never usable",
            SandboxSwitch.ASK, Sandboxes.seedDefault(pythonEnabled = false, pythonNetwork = true).network,
        )
        assertEquals(
            SandboxSettings(SandboxSwitch.ASK, SandboxLibraryAccess.READ_WRITE, SandboxSwitch.ON, browser = true),
            Sandboxes.seedDefault(pythonEnabled = true, pythonNetwork = false),
        )
        assertEquals(
            SandboxSettings(SandboxSwitch.ON, SandboxLibraryAccess.READ_WRITE, SandboxSwitch.ON, browser = true),
            Sandboxes.seedDefault(pythonEnabled = true, pythonNetwork = true),
        )
    }

    @Test fun `each setting is saved on its own and observed`() = runBlocking {
        val work = sandboxes.create("Work")
        val observed = sandboxes.observe(work.id)
        now = 400L

        sandboxes.setNetwork(work.id, SandboxSwitch.ASK)
        assertEquals(SandboxSettings(network = SandboxSwitch.ASK), observed.first()!!.settings)
        sandboxes.setLibraryAccess(work.id, SandboxLibraryAccess.READ_ONLY)
        sandboxes.setCodeExecution(work.id, SandboxSwitch.ON)
        sandboxes.setBrowser(work.id, true)

        val saved = observed.first()!!
        assertEquals(
            SandboxSettings(SandboxSwitch.ASK, SandboxLibraryAccess.READ_ONLY, SandboxSwitch.ON, browser = true),
            saved.settings,
        )
        assertEquals(400L, saved.updatedAt)
        assertEquals("Work", saved.name)
        assertEquals(SandboxSettings.ALL_OFF, sandboxes.ensureDefault().settings)

        sandboxes.delete(work.id)
        assertNull(observed.first())
    }

    @Test fun `chats are counted per sandbox and go with it`() = runBlocking<Unit> {
        sandboxes.ensureDefault()
        val work = sandboxes.create("Work")
        db.ai().createChat(chat("a", Sandboxes.DEFAULT_ID))
        db.ai().createChat(chat("b", work.id))
        db.ai().createChat(chat("c", work.id))
        assertEquals(2, db.ai().countChatsInSandbox(work.id))
        assertEquals(1, db.ai().countChatsInSandbox(Sandboxes.DEFAULT_ID))

        sandboxes.delete(work.id)
        assertEquals(listOf("a"), db.ai().observeChats().first().map { it.id })
    }

    @Test fun `there is no way to move a chat to another sandbox`() {
        // #136: a chat is bound to its sandbox for life; nothing in the DAO or the chat's view model retargets it.
        val daoMethods = app.stillwater.ai.data.AiDao::class.java.methods.map { it.name }
        assertFalse(daoMethods.any { it.startsWith("setChatSandbox") })
        val vmMethods = app.stillwater.ui.ai.ChatViewModel::class.java.declaredMethods.map { it.name }
        assertFalse(vmMethods.any { it.startsWith("setSandbox") || it.startsWith("moveToSandbox") })
    }
}
