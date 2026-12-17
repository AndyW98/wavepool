package app.stillwater.ui

import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.Origin
import app.stillwater.core.model.StorageMode
import app.stillwater.data.db.LocalFileEntity
import app.stillwater.ui.storage.StorageScreen
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The Trash in Storage (#18): restore a file, or delete it for good after confirming. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h2000dp-mdpi")
class TrashUiTest {
    @get:Rule val compose = createComposeRule()
    private val container get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container
    private val files get() = container.db.localFiles()

    private fun trashed(id: String, title: String) = runBlocking {
        files.insert(
            LocalFileEntity(
                id = id, title = title, titleIsExplicit = true, origin = Origin.LOCAL_FILE, storageMode = StorageMode.REFERENCE,
                input = "content://test/$id", sourceUrl = null, location = null, folderId = null, sizeBytes = 10,
                mimeType = "text/markdown", thumbnailPath = null, addedAt = 0, status = IngestStatus.READY, progress = null,
                error = null, trashedAt = 1_000,
            ),
        )
    }

    @After fun clean() = runBlocking<Unit> { listOf("t1", "t2").forEach { files.delete(it) } }

    @Test fun `restore and delete for good from the Trash`() {
        trashed("t1", "Old plan")
        trashed("t2", "Scratch")
        compose.setContent { StillwaterTheme(Palettes.default) { StorageScreen(onBack = {}) } }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("2 files", substring = true).fetchSemanticsNodes().isNotEmpty() }

        compose.onNodeWithContentDescription("Restore Old plan").performClick()
        compose.waitUntil(10_000) { runBlocking { files.get("t1")?.file?.trashedAt == null } }
        assertEquals("Old plan", runBlocking { container.localLibrary.get("t1") }?.title)

        compose.onNodeWithContentDescription("Delete Scratch for good").performClick()
        // The dialog's button (the Watched videos row's Delete is disabled with nothing watched).
        compose.onNode(hasText("Delete") and isEnabled()).performClick()
        compose.waitUntil(10_000) { runBlocking { files.get("t2") } == null }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Nothing in the Trash").fetchSemanticsNodes().isNotEmpty() }
        assertNull(runBlocking { files.get("t2") })
    }
}
