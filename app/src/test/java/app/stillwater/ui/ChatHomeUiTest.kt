package app.stillwater.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ui.shell.StillwaterRoot
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.flow.first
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

/** The chat as the home screen (#89): start destination with AI on and off, restoration, back and the lock. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h900dp-port-mdpi")
class ChatHomeUiTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val c get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    @After fun off() = c.aiSettings.setEnabled(false)

    /** Two chats; the older one was the last open. No request is ever sent: nothing here presses Send. */
    private fun seed(aiOn: Boolean) = runBlocking<Unit> {
        val dao = c.db.ai()
        dao.upsertConnection(AiConnectionEntity(
            "local", "Local model", AiProviderType.OPENAI_COMPATIBLE, "http://127.0.0.1/v1", "demo", null,
            isDefault = true, createdAt = 1,
        ))
        dao.createChat(AiChatEntity("older", "Trip planning", "local", 1, 1))
        dao.createChat(AiChatEntity("newer", "Recipes", "local", 5, 5))
        c.aiSettings.setLastChatId("older")
        c.aiSettings.setEnabled(aiOn)
    }

    private fun show(
        width: WindowWidthSizeClass = WindowWidthSizeClass.Compact,
        locked: androidx.compose.runtime.State<Boolean> = mutableStateOf(false),
    ): AppViewModel {
        val vm = AppViewModel(c)
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, width, locked = locked.value) } }
        return vm
    }

    private fun awaitText(text: String) =
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitGone(text: String) =
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

    private fun click(description: String) =
        compose.onNodeWithContentDescription(description).performSemanticsAction(SemanticsActions.OnClick)

    private fun systemBack() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

    /** No back callback is enabled: system back leaves the app. */
    private fun backLeavesApp() = compose.runOnIdle { !compose.activity.onBackPressedDispatcher.hasEnabledCallbacks() }

    @Test fun `with AI off the app opens to the library and shows nothing of the assistant`() {
        seed(aiOn = false)
        val vm = show()
        awaitText("All files")
        compose.onNodeWithText("Assistant").assertDoesNotExist()
        compose.onNodeWithText("Trip planning").assertDoesNotExist()
        assertEquals(0, compose.onAllNodesWithContentDescription("AI assistant").fetchSemanticsNodes().size)
        assertEquals(Screen.Library, vm.screen.value)
        assertTrue(backLeavesApp())
    }

    @Test fun `with AI on the app opens to the chat last open, back opens the sidebar, then leaves the app`() {
        seed(aiOn = true)
        val vm = show()
        awaitText("Trip planning")
        compose.onNodeWithContentDescription("Chat details").assertExists()
        compose.onNodeWithText("All files").assertDoesNotExist()
        compose.onNodeWithText("Recipes").assertDoesNotExist()
        assertEquals(Screen.Chat, vm.screen.value)
        // #137: Back on the chat opens the sandbox sidebar; with it open (it's the root) Back leaves the app.
        assertFalse(backLeavesApp())
        systemBack()
        awaitText("Recipes")
        assertTrue(backLeavesApp())
        // The scrim closes it again.
        click("Close sandboxes")
        awaitGone("Recipes")
        assertFalse(backLeavesApp())
    }

    @Test fun `tapping a chat in the sidebar opens it, closes the sidebar and keeps the other chat's draft`() {
        seed(aiOn = true)
        show()
        awaitText("Trip planning")
        compose.onNodeWithText("Message").performTextInput("Draft for the trip")
        click("Sandboxes")
        awaitText("Recipes")
        compose.onNodeWithText("Recipes").performSemanticsAction(SemanticsActions.OnClick)
        awaitGone("Draft for the trip")
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Close sandboxes").fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Recipes").assertExists()
        click("Sandboxes")
        awaitText("Trip planning")
        row("Trip planning").performSemanticsAction(SemanticsActions.OnClick)
        awaitText("Draft for the trip")
    }

    @Test fun `selecting a sandbox never moves a chat, and New chat goes into it`() {
        seed(aiOn = true)
        val work = runBlocking { c.sandboxes.create("Work") }
        fun chats() = runBlocking { c.db.ai().observeChats().first() }
        show()
        awaitText("Trip planning")
        click("Sandboxes")
        awaitText("Recipes")
        click("Work sandbox")
        awaitText("No chats in Work yet.")
        compose.onNodeWithText("Recipes").assertDoesNotExist()
        assertEquals(work.id, c.aiSettings.lastSandboxId)
        // Both chats are still in Default.
        assertTrue(chats().all { it.sandboxId == null })
        click("New chat")
        compose.waitForIdle()
        compose.waitUntil(15_000) {
            chats().any { it.sandboxId == work.id }
        }
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Close sandboxes").fetchSemanticsNodes().isEmpty() }
        assertTrue(chats().filter { it.id in setOf("older", "newer") }.all { it.sandboxId == null })
    }

    /** The sidebar's row for a chat: the node with that text that can be long-pressed (the chat header can't). */
    private fun row(title: String) = compose.onNode(
        hasText(title) and androidx.compose.ui.test.SemanticsMatcher.keyIsDefined(SemanticsActions.OnLongClick),
    )

    private fun chatIds() = runBlocking { c.db.ai().observeChats().first().map { it.id }.toSet() }

    @Test fun `the dots button and a long-press open the same options for the right chat`() {
        seed(aiOn = true)
        show()
        awaitText("Trip planning")
        click("Sandboxes")
        awaitText("Recipes")
        // ⋮ on Recipes.
        click("Chat options for Recipes")
        awaitText("Rename chat")
        compose.onNodeWithText("Delete chat").assertExists()
        compose.onNodeWithText("Unpin chat").assertDoesNotExist()
        compose.onNodeWithText("Pin chat").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) { runBlocking { c.db.ai().getChat("newer")!!.pinned } }
        assertFalse(runBlocking { c.db.ai().getChat("older")!!.pinned })
        // Long-press on Trip planning (the sidebar row; the open chat's header also says its title).
        awaitGone("Rename chat")
        row("Trip planning").performSemanticsAction(SemanticsActions.OnLongClick)
        awaitText("Rename chat")
        compose.onNodeWithText("Pin chat").assertExists() // it is Trip planning's menu, which isn't pinned
        compose.onNodeWithText("Unpin chat").assertDoesNotExist()
        // TalkBack gets the same menu as a custom action on the row.
        val actions = row("Trip planning").fetchSemanticsNode().config[SemanticsActions.CustomActions]
        assertTrue(actions.any { it.label == "Chat options" })
    }

    @Test fun `tapping a row still opens the chat and deleting from the options asks first`() {
        seed(aiOn = true)
        show()
        awaitText("Trip planning")
        click("Sandboxes")
        awaitText("Recipes")
        click("Chat options for Recipes")
        awaitText("Delete chat")
        compose.onNodeWithText("Delete chat").performSemanticsAction(SemanticsActions.OnClick)
        awaitText("Delete this chat?")
        compose.onNodeWithText("Cancel").performSemanticsAction(SemanticsActions.OnClick)
        awaitGone("Delete this chat?")
        assertEquals(setOf("older", "newer"), chatIds())
        // Confirming deletes only that chat.
        click("Chat options for Recipes")
        awaitText("Delete chat")
        compose.onNodeWithText("Delete chat").performSemanticsAction(SemanticsActions.OnClick)
        awaitText("Delete this chat?")
        compose.onNodeWithText("Delete").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) { chatIds() == setOf("older") }
        // A plain tap opens the chat.
        row("Trip planning").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) { compose.onAllNodesWithContentDescription("Close sandboxes").fetchSemanticsNodes().isEmpty() }
    }

    @Test fun `plus creates a sandbox and selects it`() {
        seed(aiOn = true)
        show()
        awaitText("Trip planning")
        click("Sandboxes")
        click("New sandbox")
        awaitText("Create")
        compose.onNodeWithText("Name").performTextInput("Garden")
        compose.onNodeWithText("Create").performSemanticsAction(SemanticsActions.OnClick)
        awaitText("No chats in Garden yet.")
        compose.onNodeWithContentDescription("Garden sandbox").assertExists()
    }

    @Test fun `long-press, its TalkBack action and the panel button open the sandbox settings`() {
        seed(aiOn = true)
        show()
        awaitText("Trip planning")
        click("Sandboxes")
        awaitText("Recipes")
        compose.onNodeWithContentDescription("Default sandbox").performSemanticsAction(SemanticsActions.OnLongClick)
        awaitText("Sandbox settings")
        compose.onNodeWithText("Done").performSemanticsAction(SemanticsActions.OnClick)
        awaitGone("Done")
        val actions = compose.onNodeWithContentDescription("Default sandbox")
            .fetchSemanticsNode().config[SemanticsActions.CustomActions]
        val openSettings = actions.single { it.label == "Sandbox settings" }
        compose.runOnIdle { assertTrue(openSettings.action()) }
        awaitText("Done")
        compose.onNodeWithText("Done").performSemanticsAction(SemanticsActions.OnClick)
        awaitGone("Done")
        click("Default sandbox settings")
        awaitText("Done")
    }

    @Test fun `voice and attachment controls share the message composer`() {
        seed(aiOn = true)
        c.aiSettings.setSpeech(app.stillwater.ai.speech.SpeechSettings(
            input = app.stillwater.ai.speech.SpeechBackend.ANDROID,
            output = app.stillwater.ai.speech.SpeechBackend.ANDROID,
        ))
        show()
        awaitText("Trip planning")
        val inComposer = hasAnyAncestor(hasTestTag("chat-composer"))
        for (label in listOf("Dictate", "Read aloud", "Voice mode", "Attach files in context")) {
            compose.onNode(hasContentDescription(label) and inComposer).assertExists()
        }
        compose.onNode(hasContentDescription("Read aloud") and inComposer).assertIsNotEnabled()
        compose.onNode(hasText("Message") and inComposer).assertExists()
    }

    @Test fun `Files and Settings return to the chat with its draft`() {
        seed(aiOn = true)
        val vm = show()
        awaitText("Trip planning")
        compose.onNodeWithText("Message").performTextInput("Half a thought")

        click("Files and browser")
        compose.onNodeWithText("File scope").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Library and peers").performSemanticsAction(SemanticsActions.OnClick)
        awaitText("All files")
        compose.onNodeWithText("Half a thought").assertDoesNotExist()
        assertFalse(backLeavesApp())
        systemBack()
        awaitText("Restore chat")
        compose.onNodeWithText("Restore chat").performSemanticsAction(SemanticsActions.OnClick)
        awaitText("Half a thought")
        compose.onNodeWithText("Trip planning").assertExists()
        assertEquals(Screen.Chat, vm.screen.value)

        // #137, #159: the one Settings sits at the foot of the sidebar's rail; Back returns to the chat with it open.
        click("Sandboxes")
        click("Settings")
        compose.waitUntil(15_000) { vm.screen.value is Screen.Settings }
        systemBack()
        awaitText("Half a thought")
        assertTrue(backLeavesApp())
    }

    @Test fun `turning AI off on the chat home falls back to the library`() {
        seed(aiOn = true)
        val vm = show()
        awaitText("Trip planning")
        compose.runOnIdle { c.aiSettings.setEnabled(false) }
        awaitText("All files")
        awaitGone("Trip planning")
        assertEquals(Screen.Library, vm.screen.value)
        assertTrue(backLeavesApp())
    }

    @Test fun `the lock hides the chat home and keeps its draft`() {
        seed(aiOn = true)
        val locked = mutableStateOf(false)
        show(locked = locked)
        awaitText("Trip planning")
        compose.onNodeWithText("Message").performTextInput("Before the lock")
        compose.runOnIdle { locked.value = true }
        awaitGone("Trip planning")
        compose.onNodeWithText("Before the lock").assertDoesNotExist()
        compose.onNodeWithText("Assistant").assertDoesNotExist()
        compose.runOnIdle { locked.value = false }
        awaitText("Before the lock")
        compose.onNodeWithText("Trip planning").assertExists()
    }

    @Test fun `the chat and its draft come back after the activity is recreated`() {
        seed(aiOn = true)
        val vm = AppViewModel(c)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, WindowWidthSizeClass.Compact) } }
        awaitText("Trip planning")
        compose.onNodeWithText("Message").performTextInput("Survives recreation")
        // Drop the chat's view model too, as process death would: the draft then comes from the saved UI state.
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        restoration.emulateSavedInstanceStateRestore()
        awaitText("Survives recreation")
        compose.onNodeWithText("Trip planning").assertExists()
    }

    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    @Test fun `on a tablet the rail leads from the chat home and back to it`() {
        seed(aiOn = true)
        val vm = show(WindowWidthSizeClass.Expanded)
        awaitText("Trip planning")
        // Settings and Downloads are on the rail. The compact header opens the workspace.
        compose.waitUntil(15_000) {
            compose.onAllNodesWithContentDescription("Files and browser").fetchSemanticsNodes().isNotEmpty()
        }
        // #149: one rail at the screen's edge holds the sandbox tiles; no drawer and no second rail.
        compose.onNodeWithContentDescription("Sandboxes").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close sandboxes").assertDoesNotExist()
        compose.onNodeWithContentDescription("Default sandbox").assertExists()
        assertEquals(1, compose.onAllNodesWithContentDescription("Settings").fetchSemanticsNodes().size)
        click("Downloads")
        compose.waitUntil(15_000) { vm.screen.value == Screen.Downloads }
        systemBack()
        awaitText("Trip planning")
        compose.runOnIdle { vm.selectSource(app.stillwater.source.SourceId.ThisDevice) }
        awaitText("All files")
        click("Chat")
        awaitText("Trip planning")
        assertEquals(Screen.Chat, vm.screen.value)
        assertTrue(backLeavesApp())
    }
}
