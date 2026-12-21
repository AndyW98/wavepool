package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.printToString
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.SandboxLibraryAccess
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A tall window: the section isn't scrollable on its own, and in a shorter window (Robolectric's default
 * 320×470dp, or even 800dp) the open sandbox's library chips, Browser switch and Rename / Delete buttons are
 * laid out below the bottom edge, so clicks on them never arrive and the tests time out.
 *
 * The v2 rule runs composition effects on a StandardTestDispatcher, on the main thread as on a device. The v1
 * rule's UnconfinedTestDispatcher resumed `produceState` on Room's `arch_disk_io` thread, so the delete
 * dialog's chat count was written from that thread while the dialog was composing on the main thread. In 18 of
 * 300 repeated runs the write was lost and the dialog kept "its chats" until the wait timed out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h2000dp-mdpi")
class SandboxesSectionTest {
    @get:Rule val compose = createComposeRule()
    private val container get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    @Before fun on() = container.aiSettings.setEnabled(true)
    @After fun off() = container.aiSettings.setEnabled(false)

    private fun sandbox(id: String): SandboxEntity? = runBlocking { container.sandboxes.get(id) }

    private fun awaitText(text: String) {
        try {
            compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (e: ComposeTimeoutException) {
            val roots = compose.onAllNodes(isRoot()).fetchSemanticsNodes().size
            val tree = (0 until roots).joinToString("\n") { compose.onAllNodes(isRoot())[it].printToString() }
            throw AssertionError("Never saw \"$text\". Screen:\n$tree", e)
        }
    }

    /**
     * Clicks through the semantics action rather than an injected touch: on slow CI runners a touch could land
     * while the list or the dialog was still settling, miss the target and leave the test waiting.
     */
    private fun tap(text: String) {
        awaitText(text)
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun show() = compose.setContent { StillwaterTheme(Palettes.default) { Column { SandboxesSection() } } }

    @Test fun `Default is listed and open, seeded from today's settings`() {
        show()
        awaitText("Default")
        // #26: Default's Network starts at Ask each time, so its browser asks per site.
        awaitText("Network ask each time · Library read and write · Code off · Browser asks per site")
        listOf("Network", "Your library", "Run code", "Browser", "No access", "Read only", "Read and write")
            .forEach { compose.onNodeWithText(it).assertExists() }
        compose.onAllNodesWithText("Ask each time").fetchSemanticsNodes().let { assertEquals(2, it.size) }
    }

    @Test fun `each control saves its setting`() {
        show()
        awaitText("Default")

        // #157: sections run Files and code, then Network and browser, so Run code's "On" comes first.
        compose.onAllNodesWithText("On")[1].performClick()
        compose.waitUntil(15_000) { sandbox(Sandboxes.DEFAULT_ID)?.network == SandboxSwitch.ON }
        compose.onNodeWithText("Read only").performClick()
        compose.waitUntil(15_000) { sandbox(Sandboxes.DEFAULT_ID)?.libraryAccess == SandboxLibraryAccess.READ_ONLY }
        compose.onAllNodesWithText("On")[0].performClick()
        compose.waitUntil(15_000) { sandbox(Sandboxes.DEFAULT_ID)?.codeExecution == SandboxSwitch.ON }
        compose.onNodeWithContentDescription("Browser").performClick()
        compose.waitUntil(15_000) { sandbox(Sandboxes.DEFAULT_ID)?.browser == false }

        awaitText("Network on · Library read only · Code on · Browser off")
    }

    @Test fun `the settings and the create dialog show the same sections, and options are saved with the sandbox`() {
        show()
        awaitText("Default")
        listOf(SECTION_WHERE, SECTION_FILES, SECTION_NETWORK).forEach { compose.onNodeWithText(it).assertExists() }
        assertEquals(2, compose.onAllNodesWithText(SECTION_PHONE).fetchSemanticsNodes().size) // heading and control label

        compose.onNodeWithText("New sandbox").performClick()
        compose.onNodeWithText("Name").performTextInput("Custom")
        compose.onNodeWithText("▸ Options").performClick()
        // Both dialogs now show the sections: once in the open settings, once in the create dialog.
        listOf(SECTION_WHERE, SECTION_FILES, SECTION_NETWORK).forEach {
            compose.onAllNodesWithText(it).fetchSemanticsNodes().let { n -> assertEquals(2, n.size) }
        }
        compose.onAllNodesWithText("Read only")[1].performClick()
        compose.onNodeWithText("Create").performClick()
        compose.waitUntil(15_000) { runBlocking { container.sandboxes.all() }.any { it.name == "Custom" } }
        val made = runBlocking { container.sandboxes.all() }.first { it.name == "Custom" }
        assertEquals(SandboxLibraryAccess.READ_ONLY, made.libraryAccess)
        assertEquals(SandboxSwitch.OFF, made.network)
    }

    @Test fun `on-device model only is a separate switch that leaves Network alone`() {
        show()
        awaitText("Default")
        val work = runBlocking { container.sandboxes.create("Work") }
        tap("Work")
        awaitText(ON_DEVICE_ONLY)
        compose.onNodeWithContentDescription(ON_DEVICE_ONLY).performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) { sandbox(work.id)?.onDeviceOnly == true }
        assertEquals(SandboxSwitch.OFF, sandbox(work.id)?.network)
        assertEquals(false, sandbox(Sandboxes.DEFAULT_ID)?.onDeviceOnly)
        awaitText("Network off · Library no access · Code off · Browser off · On-device model only")
    }

    @Test fun `new sandboxes show all off, and one sandbox is open at a time`() {
        show()
        awaitText("Default")
        val work = runBlocking { container.sandboxes.create("Work") }
        awaitText("Work")
        compose.onNodeWithText("Network off · Library no access · Code off · Browser off").assertExists()

        compose.onNodeWithText("Work").performClick()
        compose.onAllNodesWithText("Read only").fetchSemanticsNodes().let { assertEquals(1, it.size) }
        compose.onNodeWithText("Read and write").performClick()
        compose.waitUntil(15_000) { sandbox(work.id)?.libraryAccess == SandboxLibraryAccess.READ_WRITE }
        assertEquals(SandboxLibraryAccess.READ_WRITE, sandbox(Sandboxes.DEFAULT_ID)?.libraryAccess)

        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText("Your library").assertDoesNotExist()
    }

    @Test fun `sandboxes are created and renamed here, and Default can't be deleted`() {
        show()
        awaitText("Default")
        compose.onNodeWithText("Delete sandbox").assertDoesNotExist()

        compose.onNodeWithText("New sandbox").performClick()
        compose.onNodeWithText("Name").performTextInput("Work")
        compose.onNodeWithText("Create").performClick()
        compose.waitUntil(15_000) { runBlocking { container.sandboxes.all() }.any { it.name == "Work" } }
        awaitText("Delete sandbox")

        compose.onNodeWithText("Rename").performClick()
        compose.onNodeWithText("Name").performTextReplacement("Taxes")
        compose.onNodeWithText("Save").performClick()
        awaitText("Taxes")
        compose.onNodeWithText("Work").assertDoesNotExist()
    }

    @Test fun `deleting a sandbox asks first and says what is lost`() {
        val work = runBlocking { container.sandboxes.create("Work") }
        runBlocking {
            container.sandboxes.ensureDefault()
            container.db.ai().createChat(AiChatEntity("c1", "One", null, 1, 1, sandboxId = work.id))
            container.db.ai().createChat(AiChatEntity("c2", "Two", null, 1, 1, sandboxId = work.id))
        }
        show()
        awaitText("Work")
        tap("Work")
        awaitText("Delete sandbox")
        tap("Delete sandbox")
        awaitText("Delete Work?")
        awaitText(deleteSandboxWarning(2, deleteChats = false))
        awaitText("Delete its 2 chats too")

        tap("Cancel")
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Delete Work?").fetchSemanticsNodes().isEmpty() }
        assertNotNull(sandbox(work.id))

        tap("Delete sandbox")
        awaitText("Delete Work?")
        tap("Delete its 2 chats too")
        awaitText(deleteSandboxWarning(2))
        tap("Delete")
        compose.waitUntil(15_000) { sandbox(work.id) == null }
        assertNull(runBlocking { container.db.ai().getChat("c1") })
    }

    @Test fun `deleting a sandbox keeps its chats unless asked to delete them`() {
        val work = runBlocking { container.sandboxes.create("Work") }
        runBlocking {
            container.sandboxes.ensureDefault()
            container.db.ai().createChat(AiChatEntity("c1", "One", null, 1, 1, sandboxId = work.id))
        }
        show()
        awaitText("Work")
        tap("Work")
        awaitText("Delete sandbox")
        tap("Delete sandbox")
        awaitText("Delete Work?")
        awaitText("Delete its 1 chat too")
        tap("Delete")
        compose.waitUntil(15_000) { sandbox(work.id) == null }
        val kept = runBlocking { container.db.ai().getChat("c1") }
        assertEquals(work.id, kept?.sandboxId)
        assertTrue(runBlocking { container.sandboxes.isRemoved(kept?.sandboxId) })
    }

    @Test fun `the delete warning says kept chats stay read-only`() {
        assertEquals(
            "This deletes the sandbox and every file in its folder from this device, with its browser sign-ins and site exceptions. This can't be undone. Its 2 chats stay as read-only \"Sandbox removed\" chats; continue each in a new chat.",
            deleteSandboxWarning(2, deleteChats = false),
        )
        assertEquals("Delete its 1 chat too", deleteChatsTooLabel(1))
    }

    @Test fun `the delete warning names the chats and files`() {
        assertEquals(
            "This deletes the sandbox, its 2 chats and every file in its folder from this device, with its browser sign-ins and site exceptions. This can't be undone.",
            deleteSandboxWarning(2),
        )
        assertEquals(
            "This deletes the sandbox, its 1 chat and every file in its folder from this device, with its browser sign-ins and site exceptions. This can't be undone.",
            deleteSandboxWarning(1),
        )
        assertEquals(
            "This deletes the sandbox and every file in its folder (it has no chats) from this device, with its browser sign-ins and site exceptions. This can't be undone.",
            deleteSandboxWarning(0),
        )
    }

    @Test fun `the browser's summary and subtitle follow Network`() {
        val base = SandboxEntity("w", "Work", "w", 1, 1, browser = true)
        assertEquals("Browser off (no network)", browserSummary(base))
        assertEquals("Browser asks per site", browserSummary(base.copy(network = SandboxSwitch.ASK)))
        assertEquals("Browser on", browserSummary(base.copy(network = SandboxSwitch.ON)))
        assertEquals("Browser off", browserSummary(base.copy(network = SandboxSwitch.ON, browser = false)))
        assertEquals(
            "Network off · Library no access · Code off · Browser off (no network)", sandboxSummary(base),
        )

        assertTrue(browserSubtitle(true, SandboxSwitch.OFF).endsWith("Network is off, so neither you nor the assistant can open the browser here."))
        assertTrue(browserSubtitle(true, SandboxSwitch.ASK).endsWith("the assistant asks before each new site in a session."))
        assertTrue(browserSubtitle(true, SandboxSwitch.ON).endsWith("Sign-ins and site exceptions stay in this sandbox."))
        assertTrue(browserSubtitle(false, SandboxSwitch.OFF).endsWith("unavailable until it is updated."))
    }

    @Test fun `a sandbox's summary shows when Network blocks its browser`() {
        val work = runBlocking { container.sandboxes.create("Work").also { container.sandboxes.setBrowser(it.id, true) } }
        show()
        awaitText("Network off · Library no access · Code off · Browser off (no network)")
        runBlocking { container.sandboxes.setNetwork(work.id, SandboxSwitch.ASK) }
        awaitText("Network ask each time · Library no access · Code off · Browser asks per site")
    }
}
