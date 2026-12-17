package app.stillwater.ui.note

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import app.stillwater.data.db.LocalFileEntity
import app.stillwater.source.SourceId
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class NoteScreenTest {
    @get:Rule val compose = createComposeRule()
    private val container get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    /** The renderer parses off the main thread, so text appears a little after the screen. */
    private fun awaitText(text: String) = compose.waitUntil(15_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun addNote(text: String): String = runBlocking {
        val path = "library/unsorted/todo.md"
        container.storage.resolve(path).apply { parentFile?.mkdirs(); writeText(text) }
        container.db.localFiles().insert(
            LocalFileEntity(
                id = "todo", title = "Todo", titleIsExplicit = true, origin = Origin.LOCAL_FILE, storageMode = StorageMode.MANAGED,
                input = "", sourceUrl = null, location = path, folderId = null, sizeBytes = text.length.toLong(),
                mimeType = "text/markdown", thumbnailPath = null, addedAt = 0, status = IngestStatus.READY, progress = null,
                error = null, kind = FileKind.MARKDOWN,
            ),
        )
        path
    }

    @Test fun `a note renders, and an edit is saved as a new version leaving the file untouched`() {
        val path = addNote("# Shopping\n\n- milk")
        compose.setContent { StillwaterTheme(Palettes.default) { NoteScreen(SourceId.ThisDevice, "todo", onBack = {}) } }
        awaitText("Shopping")
        compose.onNodeWithText("Shopping").assertIsDisplayed()
        compose.onNodeWithText("milk").assertIsDisplayed()

        compose.onNodeWithContentDescription("Edit").performClick()
        compose.onNodeWithText("# Shopping\n\n- milk").performTextReplacement("# Shopping\n\n- milk\n- eggs")
        compose.onNodeWithText("Save version").performClick()
        compose.onNodeWithText("Name (optional)").performTextReplacement("Weekend")
        compose.onNodeWithText("Save").performClick()

        compose.waitUntil(15_000) { runBlocking { container.versionDao.versionsOf("todo").isNotEmpty() } }
        awaitText("eggs")
        compose.onNodeWithText("eggs").assertIsDisplayed()
        compose.onNodeWithText("Weekend").assertIsDisplayed()
        val version = runBlocking { container.versionDao.versionsOf("todo").single() }
        assertEquals("MARKDOWN_TEXT", version.kind)
        assertEquals("# Shopping\n\n- milk\n- eggs", container.storage.resolve(version.payloadPath).readText())
        assertEquals("# Shopping\n\n- milk", container.storage.resolve(path).readText())
    }

    @Test fun `web pictures wait until asked`() {
        addNote("# Trip\n\n![Map](https://maps.example.com/a.png)")
        compose.setContent { StillwaterTheme(Palettes.default) { NoteScreen(SourceId.ThisDevice, "todo", onBack = {}) } }
        awaitText("Pictures from maps.example.com aren't loaded.")
        compose.onNodeWithText("Pictures from maps.example.com aren't loaded.").assertIsDisplayed()
        // The semantics action, not an injected touch: a touch sent while the note is still laying out can miss.
        compose.onNodeWithText("Load web pictures").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) { compose.onAllNodesWithText("Load web pictures").fetchSemanticsNodes().isEmpty() }
    }
}
