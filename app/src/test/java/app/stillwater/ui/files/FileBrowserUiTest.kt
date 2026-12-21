package app.stillwater.ui.files

import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.source.SourceEntry
import app.stillwater.source.SourceId
import app.stillwater.ui.AppViewModel
import app.stillwater.ui.Screen
import app.stillwater.ui.shell.StillwaterRoot
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * #151: the library, a peer and a sandbox are drawn by the same file browser, each labelled with its storage and
 * offering only what it supports.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h2000dp-mdpi")
class FileBrowserUiTest {
    @get:Rule val compose = createComposeRule()
    private val container get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    @After fun reset() {
        container.sources.setRemote(emptyList())
        container.aiSettings.setEnabled(false)
    }

    private fun await(what: () -> Boolean) = compose.waitUntil(15_000, what)
    private fun hasTextNow(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    private fun storage(label: String) = compose.onAllNodesWithContentDescription("Storage: $label").fetchSemanticsNodes().isNotEmpty()
    private fun browsers() = compose.onAllNodesWithTag(FILE_BROWSER_TAG).fetchSemanticsNodes().size

    private fun show(aiOn: Boolean, width: WindowWidthSizeClass = WindowWidthSizeClass.Expanded): AppViewModel {
        container.aiSettings.setEnabled(aiOn)
        val vm = AppViewModel(container)
        if (aiOn) vm.openLibrary()
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, width) } }
        return vm
    }

    @Test fun `this device's library is the file browser with its own label and actions`() {
        show(aiOn = false)
        await { storage("This device · Library") }
        assertEquals(1, browsers())
        compose.onNodeWithText("Add files", useUnmergedTree = true).assertExists()
        compose.onNodeWithContentDescription("New folder").assertExists()
    }

    @Test fun `a peer uses the same browser, read-only, and never shows this device's actions`() {
        val local = container.sources.source(SourceId.ThisDevice)!!
        container.sources.setRemote(listOf(SourceEntry(SourceId.Peer("p"), "Tablet", true) to local))
        val vm = show(aiOn = false)
        await { storage("This device · Library") }
        compose.runOnIdle { vm.selectSource(SourceId.Peer("p")) }
        await { storage("Tablet · streamed · read-only") }
        assertEquals(1, browsers())
        // One source at a time: this device's label is gone, so its rows can't be beside the peer's.
        compose.onNode(hasContentDescription("Storage: This device · Library")).assertDoesNotExist()
        compose.onNodeWithText("Add files", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("New folder").assertDoesNotExist()
    }

    @Test fun `a sandbox uses the same browser, with breadcrumbs, search and its own actions`() {
        val folder = runBlocking { container.sandboxes.defaultFolder() }
        File(folder, "data/deep").mkdirs()
        File(folder, "data/deep/inner.json").writeText("{}")
        File(folder, "notes.md").writeText("# Plan")
        File(folder, "report.csv").writeText("a,b")
        val vm = show(aiOn = true)
        await { storage("This device · Library") }
        compose.runOnIdle { vm.open(Screen.Sandbox(Sandboxes.DEFAULT_ID)) }
        await { storage("Sandbox: Default · files") }
        await { hasTextNow("notes.md") }
        assertEquals(1, browsers())
        compose.onNodeWithText("Add files", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("Activity").assertExists()

        compose.onNodeWithText("Search").performTextInput("rep")
        await { !hasTextNow("notes.md") }
        compose.onNodeWithText("report.csv").assertExists()
        compose.onNodeWithContentDescription("Clear").performClick()
        await { hasTextNow("notes.md") }

        compose.onNode(hasText("data") and hasClickAction()).performClick()
        await { hasTextNow("deep") }
        compose.onNode(hasText("deep") and hasClickAction()).performClick()
        await { hasTextNow("inner.json") }
        // The root crumb goes straight back to the top folder's screen, without stacking another.
        compose.onNode(hasText(FileBrowserNav.SANDBOX_ROOT) and hasClickAction()).performClick()
        await { hasTextNow("notes.md") }
        compose.runOnIdle { assertEquals(Screen.Sandbox(Sandboxes.DEFAULT_ID, ""), vm.screen.value) }
        compose.runOnIdle { vm.back() }
        compose.runOnIdle { assertEquals(Screen.Library, vm.screen.value) }
    }
}
