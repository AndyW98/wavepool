package app.stillwater.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ui.shell.StillwaterRoot
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The header Tools menu (#90): contents with AI on and off, each tool and back, and its accessibility. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h900dp-port-mdpi")
class ToolsMenuUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val c get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    @After fun off() = c.aiSettings.setEnabled(false)

    private fun seed(aiOn: Boolean) = runBlocking<Unit> {
        val dao = c.db.ai()
        dao.upsertConnection(AiConnectionEntity(
            "local", "Local model", AiProviderType.OPENAI_COMPATIBLE, "http://127.0.0.1/v1", "demo", null,
            isDefault = true, createdAt = 1,
        ))
        dao.createChat(AiChatEntity("chat", "Trip planning", "local", 1, 1))
        c.aiSettings.setLastChatId("chat")
        c.aiSettings.setEnabled(aiOn)
    }

    private fun show(fixture: BrowserFixture, width: WindowWidthSizeClass = WindowWidthSizeClass.Compact): AppViewModel {
        val vm = AppViewModel(c)
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, width, fixture.session) } }
        return vm
    }

    private fun awaitText(text: String) =
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitDescription(description: String, present: Boolean = true) = compose.waitUntil(15_000) {
        compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() == present
    }

    private fun click(description: String) {
        awaitDescription(description)
        compose.onNodeWithContentDescription(description).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun clickText(text: String) {
        awaitText(text)
        compose.onNodeWithText(text).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun systemBack() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

    private fun backLeavesApp() = compose.runOnIdle { !compose.activity.onBackPressedDispatcher.hasEnabledCallbacks() }

    private fun assertBackOpensSandboxes() {
        assertFalse(backLeavesApp())
        systemBack()
        awaitDescription("Close sandboxes")
        assertTrue(backLeavesApp())
    }

    @Test fun `with AI off the library has no Tools menu and nothing of the browser`() {
        seed(aiOn = false)
        val fixture = BrowserFixture()
        show(fixture)
        awaitText("All files")
        compose.onNodeWithContentDescription("Tools").assertDoesNotExist()
        compose.onNodeWithText("Browser").assertDoesNotExist()
        compose.runOnIdle { assertTrue(fixture.created.isEmpty()) }
    }

    @Test fun `the Tools button is a 48dp button that says whether its menu is open`() {
        seed(aiOn = true)
        val vm = show(BrowserFixture())
        awaitText("Trip planning")
        compose.runOnIdle { vm.openLibrary() }
        awaitText("All files")
        val button = compose.onNodeWithContentDescription("Tools").assertHasClickAction()
        // The touch target (what TalkBack and a finger get), not just the 40dp visual.
        val touch = button.fetchSemanticsNode().touchBoundsInRoot
        val minPx = with(compose.density) { 48.dp.toPx() }
        assertTrue("48dp wide: ${touch.width}px", touch.width >= minPx - 0.5f)
        assertTrue("48dp high: ${touch.height}px", touch.height >= minPx - 0.5f)
        assertEquals("Collapsed", button.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        click("Tools")
        assertEquals("Expanded", button.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription))
        compose.onNodeWithText("Files").assertHasClickAction().assertIsSelected()
        compose.onNodeWithText("Browser").assertHasClickAction().assertIsNotSelected()
    }

    @Test fun `Files from the chat home and back`() {
        seed(aiOn = true)
        val vm = show(BrowserFixture())
        awaitText("Trip planning")
        click("Files and browser")
        clickText("File scope")
        clickText("Library and peers")
        awaitText("All files")
        assertEquals(Screen.Library, vm.screen.value)
        // On the library Files is the current tool.
        click("Tools")
        compose.onNodeWithText("Files").assertIsSelected()
        clickText("Files")
        assertFalse(backLeavesApp())
        systemBack()
        clickText("Restore chat")
        awaitText("Trip planning")
        assertEquals(Screen.Chat, vm.screen.value)
        assertBackOpensSandboxes()
    }

    @Test fun `on a phone the library's sparkle returns to the chat home`() {
        seed(aiOn = true)
        val vm = show(BrowserFixture())
        awaitText("Trip planning")
        compose.runOnIdle { vm.openLibrary() }
        awaitText("All files")
        click("AI assistant")
        awaitText("Trip planning")
        assertEquals(Screen.Chat, vm.screen.value)
        compose.onNodeWithContentDescription("Close assistant").assertDoesNotExist()
        assertBackOpensSandboxes()
    }

    @Test fun `Browser from the chat home, hidden and shown again, and back`() {
        seed(aiOn = true)
        val fixture = BrowserFixture()
        val vm = show(fixture)
        awaitText("Trip planning")
        click("Files and browser")
        clickText("Browser")
        awaitDescription("Hide browser")
        compose.onNodeWithText("Hand back").assertExists()
        compose.runOnIdle { assertEquals(1, fixture.created.size) }

        click("Hide browser")
        awaitDescription("Hide browser", present = false)
        awaitText("Trip planning")
        compose.runOnIdle { assertFalse("hiding keeps the session", fixture.page.destroyed) }

        click("Files and browser")
        awaitDescription("Hide browser")
        compose.runOnIdle { assertEquals("the same session comes back", 1, fixture.created.size) }
        // System Back hides the browser, then opens the sandbox sidebar from chat.
        assertFalse(backLeavesApp())
        systemBack()
        awaitDescription("Hide browser", present = false)
        awaitText("Trip planning")
        assertEquals(Screen.Chat, vm.screen.value)
        assertBackOpensSandboxes()
    }

    @Test fun `with the sandbox's network off the menu says why and nothing opens`() {
        runBlocking {
            c.sandboxes.ensureDefault()
            c.sandboxes.setNetwork(Sandboxes.DEFAULT_ID, SandboxSwitch.OFF)
        }
        seed(aiOn = true)
        val fixture = BrowserFixture()
        val vm = show(fixture)
        awaitText("Trip planning")
        click("Files and browser")
        clickText("Browser")
        val why = "Network is off in the Default sandbox, so its browser can't open. Turn on Network for it in Settings → AI → Sandboxes."
        awaitText(why)
        clickText("Restore chat")
        compose.runOnIdle { vm.openLibrary() }
        awaitText("All files")
        click("Tools")
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText("Browser") and hasText(why) and isNotEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Browser").assertIsNotEnabled()
        compose.onNodeWithText("Files").assertHasClickAction()
        compose.runOnIdle { assertTrue("no session started", fixture.created.isEmpty()) }
        runBlocking { c.sandboxes.setNetwork(Sandboxes.DEFAULT_ID, SandboxSwitch.ON) }
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun `on a tablet the chat opens its workspace and the library has the tools menu`() {
        seed(aiOn = true)
        val vm = show(BrowserFixture(), WindowWidthSizeClass.Expanded)
        awaitText("Trip planning")
        click("Files and browser")
        clickText("File scope")
        clickText("Library and peers")
        awaitText("All files")
        assertEquals(Screen.Library, vm.screen.value)
        compose.onNodeWithContentDescription("Tools").assertExists()
        // The rail's Chat goes home.
        click("Chat")
        awaitText("Restore chat")
        clickText("Restore chat")
        awaitText("Trip planning")
        assertEquals(Screen.Chat, vm.screen.value)
    }
}
