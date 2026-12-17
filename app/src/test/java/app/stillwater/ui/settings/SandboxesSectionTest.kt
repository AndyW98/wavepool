package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.SandboxLibraryAccess
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A large window (as in NoteScreenTest and IsolatePartUiTest): in Robolectric's default 320×470dp window the
 * open sandbox's library chips and Browser switch are laid out below the bottom edge, so clicks on them
 * never arrive and the waits for the saved setting time out.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class SandboxesSectionTest {
    @get:Rule val compose = createComposeRule()
    private val container get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    @Before fun on() = container.aiSettings.setEnabled(true)
    @After fun off() = container.aiSettings.setEnabled(false)

    private fun sandbox(id: String): SandboxEntity? = runBlocking { container.sandboxes.get(id) }

    private fun awaitText(text: String) =
        compose.waitUntil(5_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }

    private fun show() = compose.setContent { StillwaterTheme(Palettes.default) { Column { SandboxesSection() } } }

    @Test fun `Default is listed and open, seeded from today's settings`() {
        show()
        awaitText("Default")
        awaitText("Network off · Library read and write · Code off · Browser on")
        listOf("Network", "Your library", "Run code", "Browser", "No access", "Read only", "Read and write")
            .forEach { compose.onNodeWithText(it).assertExists() }
        compose.onAllNodesWithText("Ask each time").fetchSemanticsNodes().let { assertEquals(2, it.size) }
    }

    @Test fun `each control saves its setting`() {
        show()
        awaitText("Default")

        compose.onAllNodesWithText("Ask each time")[0].performClick()
        compose.waitUntil(5_000) { sandbox(Sandboxes.DEFAULT_ID)?.network == SandboxSwitch.ASK }
        compose.onNodeWithText("Read only").performClick()
        compose.waitUntil(5_000) { sandbox(Sandboxes.DEFAULT_ID)?.libraryAccess == SandboxLibraryAccess.READ_ONLY }
        compose.onAllNodesWithText("On")[1].performClick()
        compose.waitUntil(5_000) { sandbox(Sandboxes.DEFAULT_ID)?.codeExecution == SandboxSwitch.ON }
        compose.onNodeWithContentDescription("Browser").performClick()
        compose.waitUntil(5_000) { sandbox(Sandboxes.DEFAULT_ID)?.browser == false }

        awaitText("Network ask each time · Library read only · Code on · Browser off")
    }

    @Test fun `new sandboxes show all off, and one sandbox is open at a time`() {
        show()
        awaitText("Default")
        val work = runBlocking { container.sandboxes.create("Work") }
        awaitText("Work")
        compose.onNodeWithText("Network off · Library no access · Code off · Browser off").assertExists()

        compose.onNodeWithText("Work").performClick()
        compose.onAllNodesWithText("Read only").fetchSemanticsNodes().let { assertEquals(1, it.size) }
        compose.onNodeWithText("Read and write").performClick()
        compose.waitUntil(5_000) { sandbox(work.id)?.libraryAccess == SandboxLibraryAccess.READ_WRITE }
        assertEquals(SandboxLibraryAccess.READ_WRITE, sandbox(Sandboxes.DEFAULT_ID)?.libraryAccess)

        compose.onNodeWithText("Work").performClick()
        compose.onNodeWithText("Your library").assertDoesNotExist()
    }
}
