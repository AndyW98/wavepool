package app.stillwater.ui.ai

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.dp
import app.stillwater.ai.agent.AgentEvent
import app.stillwater.ai.agent.ContextBreakdown
import app.stillwater.ai.browser.BrowserActions
import app.stillwater.ai.sandbox.SandboxSettings
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import java.text.NumberFormat
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatHeaderControlsTest {
    @get:Rule val compose = createComposeRule()

    // --- #158 globe
    @Test fun `the globe opens the browser in one tap when it can`() {
        var opened = 0
        compose.setContent { StillwaterTheme(Palettes.default) { ChatBrowserGlobe(null, { opened++ }) } }
        compose.onNodeWithContentDescription("Sandbox browser").performClick()
        assertEquals(1, opened)
    }

    @Test fun `a refused globe explains why on tap and never opens`() {
        var opened = 0
        val why = "Network is off in the Default sandbox, so its browser can't open."
        compose.setContent { StillwaterTheme(Palettes.default) { ChatBrowserGlobe(why, { opened++ }) } }
        compose.onNodeWithContentDescription("Sandbox browser").performClick()
        compose.onNodeWithText(why).assertExists()
        assertEquals(0, opened)
    }

    @Test fun `the browser refusal follows the sandbox network switch`() {
        assertNull(browserEntryRefusal(true, "Work", SandboxSettings(network = SandboxSwitch.ON)))
        assertNotNull(browserEntryRefusal(true, "Work", SandboxSettings(network = SandboxSwitch.OFF)))
        assertEquals(BrowserActions.UNSUPPORTED, browserEntryRefusal(false, "Work", SandboxSettings(network = SandboxSwitch.ON)))
        assertNotNull(browserEntryRefusal(true, null, null))
    }

    // --- #161 send
    private fun send(state: SendState, onSend: () -> Unit = {}, onStop: () -> Unit = {}) =
        compose.setContent { StillwaterTheme(Palettes.default) { ChatSendButton(state, onSend, onStop) } }

    @Test fun `send is labelled, at least 48dp and sends`() {
        var sent = 0
        send(SendState.SEND, onSend = { sent++ })
        compose.onNodeWithContentDescription("Send").assertIsEnabled().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, sent)
    }

    @Test fun `send is disabled without anything to send`() {
        send(SendState.DISABLED)
        compose.onNodeWithContentDescription("Send").assertIsNotEnabled()
    }

    @Test fun `the same button stops a running reply`() {
        var stopped = 0
        var sent = 0
        send(SendState.STOP, onSend = { sent++ }, onStop = { stopped++ })
        compose.onNodeWithContentDescription("Send").assertDoesNotExist()
        compose.onNodeWithContentDescription("Stop").assertHasClickAction().performClick()
        assertEquals(1, stopped)
        assertEquals(0, sent)
    }

    // --- #160 context table
    private val us = NumberFormat.getIntegerInstance(Locale.US)

    @Test fun `the table gives used, capacity, remaining and percentage`() {
        val table = contextTable(ContextBreakdown(messages = 700, instructions = 100, draft = 200), 4000, 0, null, us)
        assertEquals(
            listOf("Used" to "~1,000", "Capacity" to "4,000", "Remaining" to "~3,000", "Percentage" to "25%"),
            table.summary.map { it.label to it.value },
        )
        assertEquals(listOf("~700", "~100", "~200"), table.breakdown.take(3).map { it.value })
        assertNull(table.warning)
    }

    @Test fun `unmeasured parts say unknown instead of a number`() {
        val table = contextTable(ContextBreakdown(10, 0, 0), null, 2, AgentEvent.Context(images = 2, tools = 5), us)
        assertEquals(UNKNOWN, table.summary.first { it.label == "Capacity" }.value)
        assertEquals(UNKNOWN, table.summary.first { it.label == "Remaining" }.value)
        assertEquals(UNKNOWN, table.summary.first { it.label == "Percentage" }.value)
        assertEquals(UNKNOWN, table.breakdown.first { it.label == "Tools (5)" }.value)
        assertEquals(UNKNOWN, table.breakdown.first { it.label == "Images (2)" }.value)
        assertNull(table.breakdown.firstOrNull { it.label == "Server reported" })
    }

    @Test fun `a server count is shown and an exceeded window warns`() {
        val table = contextTable(ContextBreakdown(5000, 0, 0), 4000, 0, AgentEvent.Context(0, 1, reportedTokens = 4800), us)
        assertEquals("4,800", table.breakdown.first { it.label == "Server reported" }.value)
        assertEquals("0".let { "~0" }, table.summary.first { it.label == "Remaining" }.value)
        assertNotNull(table.warning)
    }

    @Test fun `the popover opens on tap, shows the rows and follows new usage`() {
        var breakdown by mutableStateOf(ContextBreakdown(100, 0, 0))
        compose.setContent {
            StillwaterTheme(Palettes.default) { ChatContextWheel(breakdown, 1000, 0, null) }
        }
        compose.onNodeWithContentDescription("Context usage").performClick()
        compose.onNodeWithText("Remaining").assertExists()
        compose.onNodeWithText("Percentage").assertExists()
        compose.onNodeWithText("10%").assertExists()
        compose.runOnIdle { breakdown = ContextBreakdown(100, 0, 400) }
        compose.onNodeWithText("50%").assertExists()
    }
}
