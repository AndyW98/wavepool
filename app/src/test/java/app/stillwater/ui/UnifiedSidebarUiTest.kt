package app.stillwater.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.windowsizeclass.ExperimentalMaterial3WindowSizeClassApi
import androidx.compose.material3.windowsizeclass.WindowSizeClass
import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.DeviceConfigurationOverride
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.ForcedSize
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ui.files.FILE_BROWSER_TAG
import app.stillwater.ui.shell.LOCAL_FILES
import app.stillwater.ui.shell.SidebarMode
import app.stillwater.ui.shell.StillwaterRoot
import app.stillwater.ui.shell.sidebarMode
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * One sidebar at every width (#149): never a second rail, one global Settings anchored at the foot (#159), files on
 * this device one tap from the sidebar (#152), and the sidebar's state surviving folding and recreation.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = COMPACT_QUALIFIERS)
class UnifiedSidebarUiTest {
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

    private fun show(width: ShellWidth): AppViewModel {
        val vm = AppViewModel(c)
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, width.widthClass, BrowserFixture().session) } }
        return vm
    }

    private fun count(description: String) = compose.onAllNodesWithContentDescription(description).fetchSemanticsNodes().size

    private fun await(description: String) = compose.waitUntil(15_000) { count(description) > 0 }

    private fun awaitText(text: String) =
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun click(description: String) {
        await(description)
        compose.onNodeWithContentDescription(description).performSemanticsAction(SemanticsActions.OnClick)
    }

    private fun systemBack() = compose.runOnIdle { compose.activity.onBackPressedDispatcher.onBackPressed() }

    /** Shows the sidebar where it's a drawer; at medium and expanded widths it's always there. */
    private fun openSidebar(width: ShellWidth) {
        if (sidebarMode(width.widthClass) == SidebarMode.DRAWER) click("Sandboxes")
    }

    /**
     * With the sidebar showing: exactly one of each navigation entry (no legacy rail beside it), the phone icon opens
     * this device's files in one tap, and Back returns to the chat with its draft.
     */
    private fun checkOneSidebar(width: ShellWidth) {
        seed(aiOn = true)
        val vm = show(width)
        awaitText("Trip planning")
        awaitText("Message")
        compose.onNodeWithText("Message").performTextInput("Keep this draft")
        openSidebar(width)
        await("Default sandbox")
        for (entry in listOf("Chat", LOCAL_FILES, "Default sandbox", "New sandbox", "Downloads", "Settings")) {
            assertEquals("$entry once at ${width.name}", 1, count(entry))
        }
        click(LOCAL_FILES)
        compose.waitUntil(15_000) { vm.screen.value == Screen.Library }
        awaitText("All files")
        systemBack()
        compose.waitUntil(15_000) { vm.screen.value == Screen.Chat }
        awaitText("Keep this draft")
    }

    @Test fun `compact - one sidebar, in a drawer`() = checkOneSidebar(ShellWidth.COMPACT)

    @Config(qualifiers = MEDIUM_QUALIFIERS)
    @Test fun `medium - one sidebar, at the edge`() = checkOneSidebar(ShellWidth.MEDIUM)

    @Config(qualifiers = EXPANDED_QUALIFIERS)
    @Test fun `expanded - one sidebar, at the edge`() = checkOneSidebar(ShellWidth.EXPANDED)

    @Test fun `with AI off the sidebar still has files, Downloads and Settings and nothing of the assistant`() {
        seed(aiOn = false)
        val vm = show(ShellWidth.COMPACT)
        awaitText("All files")
        click("Sources and folders")
        await(LOCAL_FILES)
        for (entry in listOf("Chat", "Default sandbox", "New sandbox")) assertEquals(entry, 0, count(entry))
        click("Settings")
        compose.waitUntil(15_000) { vm.screen.value is Screen.Settings }
    }

    @Config(qualifiers = MEDIUM_QUALIFIERS)
    @Test fun `with AI off at medium width the rail has files, Downloads and Settings`() {
        seed(aiOn = false)
        val vm = show(ShellWidth.MEDIUM)
        awaitText("All files")
        for (entry in listOf("Chat", "Default sandbox", "New sandbox")) assertEquals(entry, 0, count(entry))
        assertEquals(1, count(LOCAL_FILES))
        click("Downloads")
        compose.waitUntil(15_000) { vm.screen.value == Screen.Downloads }
    }

    @Test fun `picking a sandbox from the library's drawer opens the chat's sidebar on its chats`() {
        seed(aiOn = true)
        runBlocking { c.sandboxes.create("Work") }
        val vm = show(ShellWidth.COMPACT)
        awaitText("Trip planning")
        compose.runOnIdle { vm.openLibrary() }
        awaitText("All files")
        click("Sources and folders")
        click("Work sandbox")
        compose.waitUntil(15_000) { vm.screen.value == Screen.Chat }
        awaitText("No chats in Work yet.")
        assertTrue(compose.runOnIdle { !compose.activity.onBackPressedDispatcher.hasEnabledCallbacks() })
    }

    @Config(qualifiers = MEDIUM_QUALIFIERS)
    @Test fun `folding keeps the selected sandbox and unfolding never shows two rails`() {
        seed(aiOn = true)
        runBlocking { c.sandboxes.create("Work") }
        val vm = AppViewModel(c)
        val width = mutableStateOf(WindowWidthSizeClass.Medium)
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, width.value, BrowserFixture().session) } }
        awaitText("Trip planning")
        click("Work sandbox")
        awaitText("No chats in Work yet.")

        compose.runOnIdle { width.value = WindowWidthSizeClass.Compact }
        compose.waitUntil(15_000) { count("Work sandbox") == 0 }
        click("Sandboxes")
        awaitText("No chats in Work yet.")

        // Unfolding with the drawer open: the rail is at the edge, once; the chats dock beside it.
        compose.runOnIdle { width.value = WindowWidthSizeClass.Expanded }
        awaitText("No chats in Work yet.")
        assertEquals(1, count("Settings"))
        assertEquals(1, count("Work sandbox"))
        assertEquals(0, count("Close sandboxes"))
    }

    @OptIn(ExperimentalTestApi::class, ExperimentalMaterial3WindowSizeClassApi::class)
    @Config(qualifiers = "w1280dp-h1000dp-land-mdpi")
    @Test fun `phone rotation and folding keep one usable rail and the chat draft`() {
        seed(aiOn = true)
        val vm = AppViewModel(c)
        val browser = BrowserFixture().session
        val portrait = DpSize(360.dp, 800.dp)
        val size = mutableStateOf(portrait)
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size.value)) {
                StillwaterTheme(Palettes.default) {
                    StillwaterRoot(vm, WindowSizeClass.calculateFromSize(size.value).widthSizeClass, browser)
                }
            }
        }
        awaitText("Message")
        compose.onNodeWithText("Message").performTextInput("Draft across widths")
        val sizes = listOf(
            portrait,
            DpSize(480.dp, 960.dp),
            DpSize(800.dp, 360.dp),
            DpSize(673.dp, 841.dp),
            DpSize(900.dp, 673.dp),
            DpSize(1280.dp, 800.dp),
            portrait,
        )
        for (viewport in sizes) {
            compose.runOnIdle { size.value = viewport }
            val width = WindowSizeClass.calculateFromSize(viewport).widthSizeClass
            if (sidebarMode(width) == SidebarMode.DRAWER && count("Close sandboxes") == 0) click("Sandboxes")
            await("Default sandbox")
            for (label in listOf("Chat", LOCAL_FILES, "Default sandbox", "Downloads", "Settings")) {
                assertEquals("$label at $viewport", 1, count(label))
                compose.onNodeWithContentDescription(label).assertHasClickAction()
            }
            val downloads = compose.onNodeWithContentDescription("Downloads").fetchSemanticsNode().touchBoundsInRoot
            val settings = compose.onNodeWithContentDescription("Settings").fetchSemanticsNode().touchBoundsInRoot
            val minimum = with(compose.density) { 48.dp.toPx() } - 1f
            assertTrue("Settings touch target at $viewport", settings.width >= minimum && settings.height >= minimum)
            assertTrue("Downloads and Settings do not overlap at $viewport", downloads.bottom <= settings.top + 1f)
        }
        click("Close sandboxes")
        awaitText("Draft across widths")
        assertEquals(Screen.Chat, vm.screen.value)
    }

    @OptIn(ExperimentalTestApi::class, ExperimentalMaterial3WindowSizeClassApi::class)
    @Config(qualifiers = "w1280dp-h1000dp-land-mdpi")
    @Test fun `shared file browser keeps sandbox path and storage label when rotating or folding`() {
        seed(aiOn = true)
        runBlocking {
            c.sandboxes.defaultFolder().resolve("qa").apply { mkdirs() }.resolve("fold-check.md").writeText("Fold QA")
        }
        val vm = AppViewModel(c)
        vm.openLibrary()
        vm.open(Screen.Sandbox(Sandboxes.DEFAULT_ID, "qa"))
        val size = mutableStateOf(DpSize(412.dp, 900.dp))
        val browser = BrowserFixture().session
        compose.setContent {
            DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(size.value)) {
                StillwaterTheme(Palettes.default) {
                    StillwaterRoot(vm, WindowSizeClass.calculateFromSize(size.value).widthSizeClass, browser)
                }
            }
        }
        for (viewport in listOf(DpSize(412.dp, 900.dp), DpSize(900.dp, 412.dp), DpSize(673.dp, 841.dp), DpSize(1280.dp, 800.dp))) {
            compose.runOnIdle { size.value = viewport }
            await("Storage: Sandbox: Default · files")
            awaitText("fold-check.md")
            assertEquals("one file browser at $viewport", 1, compose.onAllNodesWithTag(FILE_BROWSER_TAG).fetchSemanticsNodes().size)
            assertEquals(Screen.Sandbox(Sandboxes.DEFAULT_ID, "qa"), vm.screen.value)
        }
        systemBack()
        await("Storage: This device · Library")
        assertEquals(1, compose.onAllNodesWithTag(FILE_BROWSER_TAG).fetchSemanticsNodes().size)
        assertEquals(Screen.Library, vm.screen.value)
    }

    @Test fun `the open sidebar and its sandbox survive recreation`() {
        seed(aiOn = true)
        runBlocking { c.sandboxes.create("Work") }
        val vm = AppViewModel(c)
        val restoration = StateRestorationTester(compose)
        restoration.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, WindowWidthSizeClass.Compact) } }
        awaitText("Trip planning")
        click("Sandboxes")
        click("Work sandbox")
        awaitText("No chats in Work yet.")
        compose.runOnIdle { compose.activity.viewModelStore.clear() }
        restoration.emulateSavedInstanceStateRestore()
        awaitText("No chats in Work yet.")
        await("Close sandboxes")
    }
}
