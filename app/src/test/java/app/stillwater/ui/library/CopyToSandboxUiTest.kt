package app.stillwater.ui.library

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** "Copy to sandbox…" in the library's selection bar (#19): offered only with sandboxes, and picks one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h2000dp-mdpi")
class CopyToSandboxUiTest {
    @get:Rule val compose = createComposeRule()

    private fun bar(sandboxes: List<Pair<String, String>>, onCopy: (String) -> Unit) = compose.setContent {
        StillwaterTheme(Palettes.default) {
            SelectionBar(
                count = 2, readOnly = false, folders = null, onClear = {}, onSelectAll = {}, onMove = {}, onDelete = {},
                onWatched = {}, onFavorite = {}, onDownload = {},
                sandboxes = sandboxes, onCopyToSandbox = onCopy,
            )
        }
    }

    @Test fun `copy to sandbox picks the sandbox`() {
        val picked = mutableListOf<String>()
        bar(listOf("default" to "Default", "s2" to "Work")) { picked += it }
        compose.onNodeWithContentDescription("More actions").performClick()
        compose.onNodeWithText("Copy to sandbox…").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Copy 2 files to a sandbox").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Work").performClick()
        compose.waitForIdle()
        assertEquals(listOf("s2"), picked)
        assertEquals(0, compose.onAllNodesWithText("Copy 2 files to a sandbox").fetchSemanticsNodes().size)
    }

    @Test fun `without sandboxes (AI off) it isn't offered`() {
        bar(emptyList()) { error("Not offered") }
        compose.onNodeWithContentDescription("More actions").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Select all").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(0, compose.onAllNodesWithText("Copy to sandbox…").fetchSemanticsNodes().size)
    }
}
