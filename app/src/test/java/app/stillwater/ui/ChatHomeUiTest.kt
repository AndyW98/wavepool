package app.stillwater.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.StateRestorationTester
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

    @Test fun `with AI on the app opens to the chat last open and back leaves the app`() {
        seed(aiOn = true)
        val vm = show()
        awaitText("Trip planning")
        compose.onNodeWithText("Assistant").assertExists()
        compose.onNodeWithText("All files").assertDoesNotExist()
        compose.onNodeWithText("Recipes").assertDoesNotExist()
        assertEquals(Screen.Chat, vm.screen.value)
        assertTrue(backLeavesApp())
    }

    @Test fun `Files and Settings return to the chat with its draft`() {
        seed(aiOn = true)
        val vm = show()
        awaitText("Trip planning")
        compose.onNodeWithText("Message").performTextInput("Half a thought")

        // #90: Files is in the header's Tools menu.
        click("Tools")
        compose.onNodeWithText("Files").performSemanticsAction(SemanticsActions.OnClick)
        awaitText("All files")
        compose.onNodeWithText("Half a thought").assertDoesNotExist()
        assertFalse(backLeavesApp())
        systemBack()
        awaitText("Half a thought")
        compose.onNodeWithText("Trip planning").assertExists()
        assertEquals(Screen.Chat, vm.screen.value)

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
        // The rail has Settings and Downloads; the header has only the Tools menu.
        compose.onNodeWithContentDescription("Tools").assertExists()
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
