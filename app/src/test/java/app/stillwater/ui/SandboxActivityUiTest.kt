package app.stillwater.ui

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.sandbox.ActivityActor
import app.stillwater.ai.sandbox.ActivityKind
import app.stillwater.ai.sandbox.ActivityOutcome
import app.stillwater.ai.sandbox.SandboxActivity
import app.stillwater.ai.sandbox.SandboxActivityEntity
import app.stillwater.ai.sandbox.SandboxActivityLog
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ui.sandbox.SandboxActivityContent
import app.stillwater.ui.sandbox.SandboxActivityScreen
import app.stillwater.ui.sandbox.SandboxActivityState
import app.stillwater.ui.sandbox.dayLabel
import app.stillwater.ui.sandbox.detailLine
import app.stillwater.ui.sandbox.durationLabel
import app.stillwater.ui.sandbox.groupByDay
import app.stillwater.ui.settings.SandboxesSection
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
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h2000dp-mdpi")
class SandboxActivityUiTest {
    @get:Rule val compose = createComposeRule()
    private val container get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    @After fun off() = runBlocking {
        container.sandboxActivity.clear(Sandboxes.DEFAULT_ID)
        container.aiSettings.setEnabled(false)
    }

    private fun row(id: Long, at: Long, kind: ActivityKind, action: String, outcome: ActivityOutcome, actor: ActivityActor = ActivityActor.ASSISTANT) =
        SandboxActivityEntity(id, "s", at, actor, kind, "chat", action, "path: a.md", outcome, "Saved a.md.", 2_500L.takeIf { kind == ActivityKind.PYTHON_RUN }, 2.takeIf { kind == ActivityKind.PYTHON_RUN })

    @Test fun `entries are grouped by day, newest first, with who did it and how it ended`() {
        val zone = ZoneOffset.UTC
        val today = LocalDate.of(2026, 12, 17)
        val noon = today.atTime(12, 0).toInstant(zone).toEpochMilli()
        val day = 24L * 60 * 60 * 1000
        val entries = listOf(
            row(4, noon + 60_000, ActivityKind.TOOL, "write_sandbox_file", ActivityOutcome.DONE),
            row(3, noon, ActivityKind.NETWORK, "GET", ActivityOutcome.REFUSED),
            row(2, noon - day, ActivityKind.PYTHON_RUN, SandboxActivityLog.PYTHON, ActivityOutcome.FAILED),
            row(1, noon - 10 * day, ActivityKind.FILE, SandboxActivityLog.OWNER_DELETE, ActivityOutcome.DONE, ActivityActor.OWNER),
        )
        assertEquals(3, groupByDay(entries, zone).size)
        var cleared = false
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                SandboxActivityContent(SandboxActivityState("Work", entries), onBack = {}, onClear = { cleared = true }, zone = zone, today = today)
            }
        }
        compose.onNodeWithText("Work · 4 entries").assertExists()
        compose.onNodeWithText("Today").assertExists()
        compose.onNodeWithText("Yesterday").assertExists()
        compose.onNodeWithText(dayLabel(today.minusDays(10), today)).assertExists()
        compose.onNodeWithText("12:01 · Assistant · write_sandbox_file").assertExists()
        compose.onNodeWithText("12:00 · Assistant · GET request").assertExists()
        compose.onNodeWithText("Refused by sandbox · Saved a.md.").assertExists()
        compose.onNodeWithText("12:00 · Assistant · Python run").assertExists()
        compose.onNodeWithText("2.5 s · 2 files changed").assertExists()
        compose.onNodeWithText("12:00 · You · Deleted").assertExists()

        // Clear asks first.
        compose.onNodeWithContentDescription("Clear activity").performClick()
        compose.onNodeWithText("Cancel").performClick()
        compose.runOnIdle { assertTrue(!cleared) }
        compose.onNodeWithContentDescription("Clear activity").performClick()
        compose.onNodeWithText("Clear").performClick()
        compose.runOnIdle { assertTrue(cleared) }
    }

    @Test fun `the screen shows the sandbox's log and Clear activity empties it`() {
        container.aiSettings.setEnabled(true)
        runBlocking {
            container.sandboxes.ensureDefault()
            container.sandboxActivity.record(
                Sandboxes.DEFAULT_ID, "chat",
                SandboxActivity.ToolCall("read_sandbox_file", """{"path":"diary.txt"}""", ActivityOutcome.DONE, "Dear diary"),
            )
        }
        compose.setContent { StillwaterTheme(Palettes.default) { SandboxActivityScreen(Sandboxes.DEFAULT_ID, onBack = {}) } }
        compose.waitUntil(15_000) { compose.onAllNodesWithTextExists("path: diary.txt") }
        compose.onNodeWithText("Done · Returned 10 characters").assertExists()
        compose.onNodeWithText("Default · 1 entry").assertExists()
        compose.onNodeWithContentDescription("Clear activity").performClick()
        compose.onNodeWithText("Clear").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTextExists("No activity yet") }
    }

    @Test fun `each sandbox's settings open its activity`() {
        container.aiSettings.setEnabled(true)
        var opened: String? = null
        compose.setContent { StillwaterTheme(Palettes.default) { androidx.compose.foundation.layout.Column { SandboxesSection { opened = it } } } }
        compose.waitUntil(15_000) { compose.onAllNodesWithTextExists("Activity") }
        compose.onNodeWithText("Activity").performClick()
        compose.runOnIdle { assertEquals(Sandboxes.DEFAULT_ID, opened) }
    }

    @Test fun `durations and details read naturally`() {
        assertEquals("850 ms", durationLabel(850))
        assertEquals("1 min 5 s", durationLabel(65_000))
        assertEquals(null, detailLine(row(1, 0, ActivityKind.TOOL, "x", ActivityOutcome.DONE).copy(summary = "")))
        assertEquals("path: a.md", detailLine(row(1, 0, ActivityKind.TOOL, "x", ActivityOutcome.DONE)))
    }

    private fun androidx.compose.ui.test.junit4.ComposeContentTestRule.onAllNodesWithTextExists(text: String) =
        onAllNodes(androidx.compose.ui.test.hasText(text)).fetchSemanticsNodes().isNotEmpty()
}
