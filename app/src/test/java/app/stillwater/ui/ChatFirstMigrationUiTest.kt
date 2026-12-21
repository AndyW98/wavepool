package app.stillwater.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId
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

/**
 * The chat-first migration (#94): every place the old tabs and rail led to is still reachable from the new shell, on a
 * phone, an unfolded foldable (medium width) and a tablet, with AI on and off; Back always returns to the home screen;
 * folding and unfolding keeps the screen and the chat's draft. See docs/developer/chat-first-migration.md.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = PHONE)
class ChatFirstMigrationUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val c get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    @After fun off() = c.aiSettings.setEnabled(false)

    private val peer = SourceId.Peer("a")

    private fun seed(aiOn: Boolean) = runBlocking<Unit> {
        val dao = c.db.ai()
        dao.upsertConnection(AiConnectionEntity(
            "local", "Local model", AiProviderType.OPENAI_COMPATIBLE, "http://127.0.0.1/v1", "demo", null,
            isDefault = true, createdAt = 1,
        ))
        dao.createChat(AiChatEntity("chat", "Trip planning", "local", 1, 1))
        c.aiSettings.setLastChatId("chat")
        c.aiSettings.setEnabled(aiOn)
        // One allowlisted peer online (there is no LAN here: it lists this device's library, like ShellRenderTest).
        val local = c.sources.source(SourceId.ThisDevice)!!
        c.sources.setRemote(listOf(SourceEntry(peer, "Living-room Tablet", true) to object : app.stillwater.source.LibrarySource by local {
            override val id = peer
            override val readOnly = true
        }))
    }

    private fun show(width: WindowWidthSizeClass, fixture: BrowserFixture = BrowserFixture()): AppViewModel {
        val vm = AppViewModel(c)
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, width, fixture.session) } }
        return vm
    }

    private fun awaitText(text: String) =
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitDescription(description: String) =
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitScreen(vm: AppViewModel, test: (Screen) -> Boolean) = compose.waitUntil(15_000) { test(vm.screen.value) }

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

    /** Back returns to [home]. On a phone, the sandbox drawer is the chat home's root. */
    private fun backToHome(vm: AppViewModel, home: Screen) {
        repeat(4) { if (vm.screen.value != home) systemBack() }
        awaitScreen(vm) { it == home }
        if (home == Screen.Chat) {
            compose.waitUntil(15_000) {
                compose.onAllNodesWithText("Restore chat").fetchSemanticsNodes().isNotEmpty() ||
                    compose.onAllNodesWithContentDescription("Chat details").fetchSemanticsNodes().isNotEmpty()
            }
            if (compose.onAllNodesWithText("Restore chat").fetchSemanticsNodes().isNotEmpty()) clickText("Restore chat")
            awaitDescription("Chat details")
        }
        if (home == Screen.Chat && !backLeavesApp()) {
            systemBack()
            awaitDescription("Close sandboxes")
            assertTrue("Back from the sidebar leaves the app", backLeavesApp())
            click("Close sandboxes")
        } else {
            assertTrue("Back from the home screen leaves the app", backLeavesApp())
        }
    }

    private fun assertNoAssistant() {
        assertEquals(0, compose.onAllNodesWithContentDescription("Tools").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("AI assistant").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("Chat").fetchSemanticsNodes().size)
        compose.onNodeWithText("Trip planning").assertDoesNotExist()
    }

    // ------------------------------------------------------------------ phone

    @Test fun `the workspace shows the active sandbox and keeps the same chat draft`() {
        seed(aiOn = true)
        runBlocking {
            val folder = c.sandboxes.defaultFolder().resolve("details").apply { mkdirs() }
            folder.resolve("itinerary.md").writeText("# Trip")
        }
        val vm = show(WindowWidthSizeClass.Compact)
        awaitText("Trip planning")
        compose.onNodeWithText("Message").performTextInput("Continue the trip plan")

        click("Files and browser")
        awaitText("Sandbox files")
        // #151: the workspace's Files tab is the same file browser as the library, labelled with the sandbox.
        compose.onNodeWithTag(app.stillwater.ui.files.FILE_BROWSER_TAG).assertExists()
        compose.onNodeWithContentDescription("Storage: Sandbox: Default · files").assertExists()
        clickText("details")
        awaitText("itinerary.md")
        compose.onNodeWithText("Continue the trip plan").assertDoesNotExist()
        assertEquals(Screen.Chat, vm.screen.value)

        clickText("Restore chat")
        awaitText("Continue the trip plan")
        click("Files and browser")
        awaitText("itinerary.md")
        systemBack()
        awaitText("Sandbox files")
        systemBack()
        awaitText("Continue the trip plan")
        awaitText("Trip planning")
    }

    @Test fun `swiping on the chat header reveals files and swiping the chat bar restores chat`() {
        seed(aiOn = true)
        show(WindowWidthSizeClass.Compact)
        awaitDescription("Chat details")
        compose.onNodeWithContentDescription("Chat details").performTouchInput {
            swipe(center, center + Offset(0f, 120f))
        }
        awaitText("Sandbox files")
        compose.onNodeWithText("Restore chat").performTouchInput {
            swipe(center, center - Offset(0f, 120f))
        }
        awaitDescription("Chat details")
        compose.onNodeWithText("Message").assertExists()
    }

    @Test fun `workspace switches directly between files and its sandbox browser`() {
        seed(aiOn = true)
        val fixture = BrowserFixture()
        show(WindowWidthSizeClass.Compact, fixture)
        awaitText("Trip planning")
        click("Files and browser")
        awaitText("Sandbox files")
        clickText("Browser")
        awaitDescription("Hide browser")
        clickText("Files")
        awaitText("Sandbox files")
        clickText("Browser")
        awaitDescription("Hide browser")
        compose.runOnIdle {
            assertEquals(1, fixture.created.size)
            assertFalse(fixture.page.destroyed)
        }
        clickText("Restore chat")
        awaitText("Trip planning")
    }

    @Test fun `phone with AI on - every former tab is reachable from the chat home and Back returns to it`() {
        seed(aiOn = true)
        val fixture = BrowserFixture()
        val vm = show(WindowWidthSizeClass.Compact, fixture)
        awaitText("Trip planning")

        // #152: the library is one tap from the sidebar (the phone icon)...
        click("Sandboxes"); click(app.stillwater.ui.shell.LOCAL_FILES)
        awaitScreen(vm) { it == Screen.Library }
        awaitText("All files")
        backToHome(vm, Screen.Chat)

        // ...and still a scope of the Files workspace.
        click("Files and browser"); clickText("File scope"); clickText("Library and peers")
        awaitScreen(vm) { it == Screen.Library }
        awaitText("All files")
        backToHome(vm, Screen.Chat)

        // Downloads is also in the Files scope menu.
        click("Files and browser"); clickText("File scope"); clickText("Downloads")
        awaitScreen(vm) { it == Screen.Downloads }
        backToHome(vm, Screen.Chat)

        // A peer: the library's drawer, where its avatar is a named button.
        click("Files and browser"); clickText("File scope"); clickText("Library and peers")
        click("Sources and folders")
        click("Living-room Tablet")
        compose.waitUntil(15_000) { vm.selected.value == peer }
        assertEquals(Screen.Library, vm.screen.value)
        backToHome(vm, Screen.Chat)

        // Settings: the one gear at the foot of the sidebar (#159), which remains open on return.
        click("Sandboxes"); click("Settings")
        awaitScreen(vm) { it is Screen.Settings }
        systemBack()
        awaitScreen(vm) { it == Screen.Chat }
        click("Close sandboxes")

        // Browser sits alongside Files.
        click("Files and browser"); clickText("Browser")
        awaitDescription("Hide browser")
        compose.runOnIdle { assertEquals(1, fixture.created.size) }
        assertFalse(backLeavesApp())
        systemBack()
        awaitText("Trip planning")
        backToHome(vm, Screen.Chat)
    }

    @Test fun `phone with AI off - the library is home and nothing of the assistant shows`() {
        seed(aiOn = false)
        val fixture = BrowserFixture()
        val vm = show(WindowWidthSizeClass.Compact, fixture)
        awaitText("All files")
        assertEquals(Screen.Library, vm.screen.value)
        assertNoAssistant()

        click("Downloads")
        awaitScreen(vm) { it == Screen.Downloads }
        backToHome(vm, Screen.Library)

        click("Sources and folders")
        click("Living-room Tablet")
        compose.waitUntil(15_000) { vm.selected.value == peer }
        // Settings moved off the library header long ago: it's in the drawer.
        click("Sources and folders")
        click("Settings")
        awaitScreen(vm) { it is Screen.Settings }
        backToHome(vm, Screen.Library)
        compose.runOnIdle { assertTrue(fixture.created.isEmpty()) }
    }

    // ------------------------------------------------------------------ foldable, unfolded (medium width)

    @Config(qualifiers = FOLDABLE)
    @Test fun `unfolded foldable with AI on - the rail and Tools reach everything`() {
        seed(aiOn = true)
        val fixture = BrowserFixture()
        val vm = show(WindowWidthSizeClass.Medium, fixture)
        awaitText("Trip planning")
        // Wide layout: Settings is on the rail only, not repeated in the chat's header.
        assertEquals(1, compose.onAllNodesWithContentDescription("Settings").fetchSemanticsNodes().size)
        compose.onNodeWithContentDescription("Chat").assertIsSelected()

        click("Living-room Tablet")
        compose.waitUntil(15_000) { vm.selected.value == peer && vm.screen.value == Screen.Library }
        compose.onNodeWithContentDescription("Living-room Tablet").assertIsSelected()
        // At medium width the library's sparkle goes back to the chat home rather than covering the files.
        click("AI assistant")
        awaitScreen(vm) { it == Screen.Chat }
        compose.onNodeWithContentDescription("Close assistant").assertDoesNotExist()

        click("Downloads")
        awaitScreen(vm) { it == Screen.Downloads }
        click("Chat")
        awaitScreen(vm) { it == Screen.Chat }

        click("Settings")
        awaitScreen(vm) { it is Screen.Settings }
        backToHome(vm, Screen.Chat)

        click("Files and browser"); clickText("Browser")
        awaitDescription("Hide browser")
        systemBack()
        awaitText("Trip planning")
        backToHome(vm, Screen.Chat)
        compose.runOnIdle { assertEquals(1, fixture.created.size) }
    }

    @Config(qualifiers = FOLDABLE)
    @Test fun `unfolded foldable with AI off - the rail has no Chat and the library is home`() {
        seed(aiOn = false)
        val vm = show(WindowWidthSizeClass.Medium)
        awaitText("All files")
        assertNoAssistant()
        click("Downloads")
        awaitScreen(vm) { it == Screen.Downloads }
        click("Settings")
        awaitScreen(vm) { it is Screen.Settings }
        backToHome(vm, Screen.Library)
    }

    @Config(qualifiers = FOLDABLE)
    @Test fun `rail buttons are 48dp targets and sources are named for TalkBack`() {
        seed(aiOn = true)
        show(WindowWidthSizeClass.Medium)
        awaitText("Trip planning")
        val minPx = with(compose.density) { 48.dp.toPx() } - 0.5f
        for (label in listOf("Chat", "Living-room Tablet", "Downloads", "Settings")) {
            awaitDescription(label)
            val node = compose.onNodeWithContentDescription(label).assertHasClickAction().fetchSemanticsNode()
            assertTrue("$label is 48dp wide", node.touchBoundsInRoot.width >= minPx)
            assertTrue("$label is 48dp high", node.touchBoundsInRoot.height >= minPx)
        }
        val peerNode = compose.onNodeWithContentDescription("Living-room Tablet").fetchSemanticsNode()
        assertEquals("Online", peerNode.config.getOrNull(SemanticsProperties.StateDescription))
        // The initials drawn in the avatar aren't read out on top of the name.
        assertEquals(0, compose.onAllNodesWithText("LT").fetchSemanticsNodes().size)
    }

    // ------------------------------------------------------------------ folding and unfolding

    @Config(qualifiers = FOLDABLE)
    @Test fun `folding and unfolding keeps the chat home and its draft`() {
        seed(aiOn = true)
        val vm = AppViewModel(c)
        val width = mutableStateOf(WindowWidthSizeClass.Medium)
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, width.value, BrowserFixture().session) } }
        awaitDescription("Chat details")
        awaitText("Message")
        compose.onNodeWithText("Message").performTextInput("Typed while unfolded")

        compose.runOnIdle { width.value = WindowWidthSizeClass.Compact }
        awaitText("Typed while unfolded")
        assertEquals(Screen.Chat, vm.screen.value)
        // Folded: the rail is gone and Settings moves into the overlay sidebar.
        assertEquals(0, compose.onAllNodesWithContentDescription("Settings").fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithContentDescription("Chat").fetchSemanticsNodes().size)
        click("Sandboxes")
        awaitDescription("Settings")
        click("Close sandboxes")

        compose.runOnIdle { width.value = WindowWidthSizeClass.Medium }
        awaitText("Typed while unfolded")
        compose.onNodeWithContentDescription("Chat details").assertExists()
        assertTrue(backLeavesApp())
    }

    @Config(qualifiers = FOLDABLE)
    @Test fun `folding on the library keeps the library, its source and the way back to the chat`() {
        seed(aiOn = true)
        val vm = AppViewModel(c)
        val width = mutableStateOf(WindowWidthSizeClass.Medium)
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, width.value, BrowserFixture().session) } }
        awaitText("Trip planning")
        click("Living-room Tablet")
        compose.waitUntil(15_000) { vm.selected.value == peer && vm.screen.value == Screen.Library }

        compose.runOnIdle { width.value = WindowWidthSizeClass.Compact }
        awaitDescription("Sources and folders")
        assertEquals(Screen.Library, vm.screen.value)
        assertEquals(peer, vm.selected.value)
        compose.onNodeWithContentDescription("Tools").assertExists()

        compose.runOnIdle { width.value = WindowWidthSizeClass.Expanded }
        awaitDescription("Chat")
        assertEquals(peer, vm.selected.value)
        backToHome(vm, Screen.Chat)
    }

    // ------------------------------------------------------------------ tablet

    @Config(qualifiers = TABLET)
    @Test fun `tablet with AI on - the rail, Tools and the docked chat reach everything`() {
        seed(aiOn = true)
        val fixture = BrowserFixture()
        val vm = show(WindowWidthSizeClass.Expanded, fixture)
        awaitText("Trip planning")

        click("Living-room Tablet")
        compose.waitUntil(15_000) { vm.selected.value == peer && vm.screen.value == Screen.Library }
        // On a large tablet the sparkle docks the companion chat beside the files instead.
        click("AI assistant")
        awaitDescription("Collapse assistant sidebar")
        assertEquals(Screen.Library, vm.screen.value)
        click("Collapse assistant sidebar")

        click("Downloads")
        awaitScreen(vm) { it == Screen.Downloads }
        click("Settings")
        awaitScreen(vm) { it is Screen.Settings }
        click("Chat")
        awaitScreen(vm) { it == Screen.Chat }

        click("Files and browser"); clickText("Browser")
        awaitDescription("Hide browser")
        systemBack()
        awaitText("Trip planning")
        backToHome(vm, Screen.Chat)
    }

    @Config(qualifiers = TABLET)
    @Test fun `tablet with AI off - the library is home and nothing of the assistant shows`() {
        seed(aiOn = false)
        val vm = show(WindowWidthSizeClass.Expanded)
        awaitText("All files")
        assertNoAssistant()
        click("Living-room Tablet")
        compose.waitUntil(15_000) { vm.selected.value == peer }
        click("Settings")
        awaitScreen(vm) { it is Screen.Settings }
        backToHome(vm, Screen.Library)
    }
}

/** Phone portrait: compact width. */
private const val PHONE = "w412dp-h900dp-port-mdpi"

/** An unfolded book-style foldable in portrait: medium width (600–840dp). */
private const val FOLDABLE = "w673dp-h841dp-port-mdpi"

/** A large tablet in landscape: expanded width. */
private const val TABLET = "w1280dp-h800dp-land-mdpi"
