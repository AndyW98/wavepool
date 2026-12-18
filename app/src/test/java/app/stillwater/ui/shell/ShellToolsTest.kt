package app.stillwater.ui.shell

import app.stillwater.ai.browser.BrowserActions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The header Tools menu's contents (#90). */
class ShellToolsTest {
    @Test fun `with AI off only the file library is listed`() {
        val tools = shellTools(aiEnabled = false, current = ShellTool.FILES, browserSupported = true)
        assertEquals(listOf(ShellTool.FILES), tools.map { it.tool })
        assertTrue(tools.single().current)
    }

    @Test fun `with AI on Files and Browser are listed and nothing else`() {
        val tools = shellTools(aiEnabled = true, current = null, browserSupported = true, browserSandbox = "Default")
        assertEquals(listOf(ShellTool.FILES, ShellTool.BROWSER), tools.map { it.tool })
        assertTrue(tools.all { it.enabled && !it.current })
        assertEquals("In the Default sandbox", tools[1].supporting)
    }

    @Test fun `the screen showing is marked current`() {
        val tools = shellTools(aiEnabled = true, current = ShellTool.FILES, browserSupported = true)
        assertTrue(tools.first { it.tool == ShellTool.FILES }.current)
        assertFalse(tools.first { it.tool == ShellTool.BROWSER }.current)
    }

    @Test fun `with the sandbox's network off the browser is listed off with the reason`() {
        val why = "Network is off in the Work sandbox, so its browser can't open."
        val browser = shellTools(aiEnabled = true, current = null, browserSupported = true, browserRefusal = why, browserSandbox = "Work")
            .single { it.tool == ShellTool.BROWSER }
        assertFalse(browser.enabled)
        assertEquals(why, browser.supporting)
    }

    @Test fun `without a capable WebView the browser is listed off and says so`() {
        val browser = shellTools(aiEnabled = true, current = null, browserSupported = false).single { it.tool == ShellTool.BROWSER }
        assertFalse(browser.enabled)
        assertEquals(BrowserActions.UNSUPPORTED, browser.supporting)
    }

    @Test fun `an open session can always be shown again`() {
        val browser = shellTools(
            aiEnabled = true, current = null, browserSupported = true, browserRefusal = "off", browserOpen = true, browserSandbox = "Work",
        ).single { it.tool == ShellTool.BROWSER }
        assertTrue(browser.enabled)
        assertEquals("Open in the Work sandbox", browser.supporting)
    }
}
