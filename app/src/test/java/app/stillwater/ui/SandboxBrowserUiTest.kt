package app.stillwater.ui

import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ui.shell.StillwaterRoot
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** Browsing an assistant sandbox from the file manager's sidebar (#17). A tall window keeps every row on screen. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h2000dp-mdpi")
class SandboxBrowserUiTest {
    @get:Rule val compose = createComposeRule()
    private val container get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    @After fun off() = container.aiSettings.setEnabled(false)

    private fun awaitText(text: String) =
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun awaitGone(text: String) =
        compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isEmpty() }

    private fun row(text: String): SemanticsNodeInteraction = compose.onNode(hasText(text) and hasClickAction(), useUnmergedTree = false)

    /** The Default sandbox's folder with a few files in it, and the shell on screen. */
    private fun show(aiOn: Boolean = true, width: WindowWidthSizeClass = WindowWidthSizeClass.Expanded): File {
        val folder = runBlocking { container.sandboxes.defaultFolder() }
        File(folder, "data").mkdirs()
        File(folder, "data/inner.json").writeText("{\"a\": 1}")
        File(folder, "notes.md").writeText("# Plan\nShip it")
        File(folder, ".hidden").writeText("internal")
        container.aiSettings.setEnabled(aiOn)
        val vm = AppViewModel(container)
        // With AI on the app opens to the chat (#89): the sandboxes are in the file library.
        if (aiOn) vm.openLibrary()
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, width) } }
        return folder
    }

    @Test fun `the Sandboxes section follows the AI switch`() {
        show(aiOn = false)
        awaitText("All files")
        compose.onNodeWithText("SANDBOXES").assertDoesNotExist()
        compose.runOnIdle { container.aiSettings.setEnabled(true) }
        awaitText("SANDBOXES")
        awaitText("Default")
        compose.runOnIdle { container.aiSettings.setEnabled(false) }
        awaitGone("SANDBOXES")
    }

    @Test fun `open a sandbox, browse into a folder and back, and view a text file`() {
        show()
        awaitText("Default")
        row("Default").performClick()
        awaitText("notes.md")
        compose.onNodeWithText("data").assertExists()
        compose.onNodeWithText(".hidden").assertDoesNotExist()
        compose.onNodeWithText("All files").assertDoesNotExist()

        row("data").performClick()
        awaitText("inner.json")
        compose.onNodeWithText("notes.md").assertDoesNotExist()
        compose.onNodeWithContentDescription("Back").performClick()
        awaitText("notes.md")

        row("notes.md").performClick()
        awaitText("Sandbox file · read-only · 14 B")
        compose.onNodeWithText("# Plan\nShip it").assertExists()
        compose.onNodeWithContentDescription("Back").performClick()
        awaitText("data")
    }

    @Test fun `without the sidebar a chip opens the sandbox`() {
        show(width = WindowWidthSizeClass.Medium)
        awaitText("Default")
        compose.onNodeWithText("SANDBOXES").assertDoesNotExist()
        compose.onNodeWithContentDescription("Sandbox").assertExists()
        row("Default").performClick()
        awaitText("notes.md")
    }

    @Test fun `delete asks first and Cancel keeps the file`() {
        val folder = show()
        awaitText("Default")
        row("Default").performClick()
        awaitText("notes.md")

        compose.onNodeWithContentDescription("Options for notes.md").performClick()
        compose.onNodeWithText("Delete").performClick()
        awaitText("Delete \"notes.md\"?")
        compose.onNodeWithText("Cancel").performClick()
        awaitGone("Delete \"notes.md\"?")
        assertTrue(File(folder, "notes.md").exists())

        compose.onNodeWithContentDescription("Options for data").performClick()
        compose.onNodeWithText("Delete").performClick()
        awaitText("Delete \"data\"?")
        compose.onNodeWithText("The folder and everything in it are deleted from this sandbox. This can't be undone.").assertExists()
        compose.onNodeWithText("Delete").performClick()
        awaitGone("Delete \"data\"?")
        compose.waitUntil(15_000) { !File(folder, "data").exists() }
        awaitGone("data")
        assertFalse(File(folder, "data/inner.json").exists())
        assertTrue(File(folder, "notes.md").exists())
    }
}
