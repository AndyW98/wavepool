package app.stillwater.ai.sandbox

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.actions.AiActionSequence
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.browser.BrowserCapability
import app.stillwater.ai.sandbox.SandboxCapability.BROWSER
import app.stillwater.ai.sandbox.SandboxCapability.CODE
import app.stillwater.ai.sandbox.SandboxCapability.LIBRARY_READ
import app.stillwater.ai.sandbox.SandboxCapability.LIBRARY_WRITE
import app.stillwater.ai.sandbox.SandboxCapability.NETWORK
import app.stillwater.ai.sandbox.SandboxCapability.NONE
import app.stillwater.ai.sandbox.SandboxCapability.PHONE_ACT
import app.stillwater.ai.sandbox.SandboxCapability.PHONE_READ
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxPolicyTest {
    private val allowed = SandboxVerdict.Allowed
    private fun denied(reason: String) = SandboxVerdict.Denied(reason)

    private class Tool(override val id: String) : AiAction {
        override val description = id
        override val parametersJsonSchema = """{"type":"object"}"""
        override val readOnly = true
        override suspend fun run(argumentsJson: String) = id
    }

    private class Browser(override val capability: BrowserCapability) : BrowserAction {
        override val id = "browser_${capability.name.lowercase()}"
        override val description = id
        override val parametersJsonSchema = """{"type":"object"}"""
        override val readOnly = capability == BrowserCapability.BROWSE
        override fun hostFor(argumentsJson: String, currentHost: String?) = currentHost
        override suspend fun run(argumentsJson: String) = id
    }

    private class Plugin(vararg val ids: String) : AiActionSequence {
        override val id = "plugin_test"
        override val description = id
        override val parametersJsonSchema = """{"type":"object"}"""
        override val readOnly = false
        override fun steps() = ids.map { it to "{}" }
        override suspend fun run(argumentsJson: String) = error("Plugins delegate")
    }

    private val tools = (SandboxPolicy.BUILT_IN.keys.map(::Tool) + Plugin("search_library")).associateBy { it.id }
    private fun check(settings: SandboxSettings, action: AiAction) = SandboxPolicy.check(settings, action) { tools[it] }

    @Test fun `library read needs read only or read and write`() {
        val reason = "this sandbox has no access to your library"
        assertEquals(denied(reason), SandboxPolicy.check(SandboxSettings(libraryAccess = SandboxLibraryAccess.NONE), LIBRARY_READ))
        assertEquals(allowed, SandboxPolicy.check(SandboxSettings(libraryAccess = SandboxLibraryAccess.READ_ONLY), LIBRARY_READ))
        assertEquals(allowed, SandboxPolicy.check(SandboxSettings(libraryAccess = SandboxLibraryAccess.READ_WRITE), LIBRARY_READ))
    }

    @Test fun `library write needs read and write`() {
        assertEquals(
            denied("this sandbox has no access to your library"),
            SandboxPolicy.check(SandboxSettings(libraryAccess = SandboxLibraryAccess.NONE), LIBRARY_WRITE),
        )
        assertEquals(
            denied("this sandbox can only read your library"),
            SandboxPolicy.check(SandboxSettings(libraryAccess = SandboxLibraryAccess.READ_ONLY), LIBRARY_WRITE),
        )
        assertEquals(allowed, SandboxPolicy.check(SandboxSettings(libraryAccess = SandboxLibraryAccess.READ_WRITE), LIBRARY_WRITE))
    }

    @Test fun `code follows the run code switch`() {
        assertEquals(denied("running code is off in this sandbox"), SandboxPolicy.check(SandboxSettings(codeExecution = SandboxSwitch.OFF), CODE))
        assertEquals(
            SandboxVerdict.NeedsAsk("this sandbox asks before running code"),
            SandboxPolicy.check(SandboxSettings(codeExecution = SandboxSwitch.ASK), CODE),
        )
        assertEquals(allowed, SandboxPolicy.check(SandboxSettings(codeExecution = SandboxSwitch.ON), CODE))
    }

    @Test fun `network follows the network switch`() {
        assertEquals(denied("network access is off in this sandbox"), SandboxPolicy.network(SandboxSettings(network = SandboxSwitch.OFF)))
        assertEquals(
            SandboxVerdict.NeedsAsk("this sandbox asks before using the network"),
            SandboxPolicy.network(SandboxSettings(network = SandboxSwitch.ASK)),
        )
        assertEquals(allowed, SandboxPolicy.check(SandboxSettings(network = SandboxSwitch.ON), NETWORK))
    }

    @Test fun `the browser follows the browser switch and the network`() {
        assertEquals(denied("the browser is off in this sandbox"), SandboxPolicy.check(SandboxSettings(browser = false), BROWSER))
        assertEquals(allowed, SandboxPolicy.check(SandboxSettings(browser = true), BROWSER))
        for (capability in BrowserCapability.entries) {
            assertEquals(setOf(BROWSER, NETWORK), SandboxPolicy.capabilitiesOf(Browser(capability)))
            assertEquals(allowed, check(SandboxSettings(browser = true, network = SandboxSwitch.ON), Browser(capability)))
            assertTrue(check(SandboxSettings.ALL_ON.copy(browser = false), Browser(capability)) is SandboxVerdict.Denied)
            // #26: Network off takes the browser away; Ask each time asks (the agent asks once per new host).
            assertEquals(
                denied("network access is off in this sandbox"),
                check(SandboxSettings(browser = true, network = SandboxSwitch.OFF), Browser(capability)),
            )
            assertEquals(
                denied("the browser is off in this sandbox"),
                check(SandboxSettings(browser = false, network = SandboxSwitch.OFF), Browser(capability)),
            )
            assertEquals(
                SandboxVerdict.NeedsAsk("this sandbox asks before using the network"),
                check(SandboxSettings(browser = true, network = SandboxSwitch.ASK), Browser(capability)),
            )
        }
    }

    @Test fun `the owner's browser opens unless the sandbox's network is off`() {
        assertEquals(
            "Network is off in the Work sandbox, so its browser can't open. Turn on Network for it in Settings → AI → Sandboxes.",
            SandboxPolicy.ownerBrowserRefusal("Work", SandboxSettings.ALL_ON.copy(network = SandboxSwitch.OFF)),
        )
        assertNull(SandboxPolicy.ownerBrowserRefusal("Work", SandboxSettings(network = SandboxSwitch.ASK)))
        assertNull(SandboxPolicy.ownerBrowserRefusal("Work", SandboxSettings(network = SandboxSwitch.ON)))
        assertNull(
            "the Browser switch is about the assistant's tools",
            SandboxPolicy.ownerBrowserRefusal("Work", SandboxSettings(network = SandboxSwitch.ON, browser = false)),
        )
    }

    @Test fun `each setting governs only its own capability`() {
        // With one setting off and the rest on, only that setting's tools are denied. Phone control (#86) is never part
        // of ALL_ON, so "the rest on" grants it explicitly.
        val on = SandboxSettings.ALL_ON.copy(phoneControl = PhoneControlGrant.READ_AND_ACT)
        val phone = setOf(PHONE_READ, PHONE_ACT)
        val cases = mapOf(
            on.copy(libraryAccess = SandboxLibraryAccess.NONE) to setOf(LIBRARY_READ, LIBRARY_WRITE),
            on.copy(libraryAccess = SandboxLibraryAccess.READ_ONLY) to setOf(LIBRARY_WRITE),
            on.copy(codeExecution = SandboxSwitch.OFF) to setOf(CODE),
            on.copy(network = SandboxSwitch.OFF) to setOf(NETWORK),
            on.copy(browser = false) to setOf(BROWSER),
            on.copy(phoneControl = PhoneControlGrant.READ) to setOf(PHONE_ACT),
            on.copy(phoneControl = PhoneControlGrant.OFF) to phone,
            on to emptySet(),
            SandboxSettings.ALL_ON to phone,
            SandboxSettings.ALL_OFF to setOf(LIBRARY_READ, LIBRARY_WRITE, CODE, NETWORK, BROWSER) + phone,
        )
        for ((settings, expected) in cases) {
            val deniedCapabilities = SandboxCapability.entries.filter { SandboxPolicy.check(settings, it) is SandboxVerdict.Denied }.toSet()
            assertEquals(settings.toString(), expected, deniedCapabilities)
        }
    }

    @Test fun `create_plugin touches nothing a sandbox controls`() {
        assertEquals(setOf(NONE), SandboxPolicy.capabilitiesOf(Tool("create_plugin")))
        assertEquals(allowed, check(SandboxSettings.ALL_OFF, Tool("create_plugin")))
    }

    @Test fun `built-in tools map to the documented capabilities`() {
        assertEquals(
            mapOf(
                "search_library" to setOf(LIBRARY_READ), "open_library_file" to setOf(LIBRARY_READ),
                "queue_download" to setOf(LIBRARY_WRITE, NETWORK), "create_library_note" to setOf(LIBRARY_WRITE),
                "rename_library_file" to setOf(LIBRARY_WRITE), "move_library_file" to setOf(LIBRARY_WRITE),
                "tag_library_file" to setOf(LIBRARY_WRITE), "trash_library_file" to setOf(LIBRARY_WRITE),
                "list_sandbox_files" to setOf(CODE), "read_sandbox_file" to setOf(CODE), "write_sandbox_file" to setOf(CODE),
                "delete_sandbox_file" to setOf(CODE), "make_sandbox_folder" to setOf(CODE), "move_sandbox_file" to setOf(CODE),
                "run_python" to setOf(CODE),
                "copy_sandbox_file_to_library" to setOf(LIBRARY_WRITE, CODE),
                "copy_library_file_to_sandbox" to setOf(LIBRARY_READ, CODE),
                "phone_read_screen" to setOf(PHONE_READ),
                "phone_open_app" to setOf(PHONE_ACT), "phone_open_link" to setOf(PHONE_ACT), "phone_tap" to setOf(PHONE_ACT),
                "phone_type" to setOf(PHONE_ACT), "phone_scroll" to setOf(PHONE_ACT), "phone_navigate" to setOf(PHONE_ACT),
                "create_plugin" to setOf(NONE),
                "request_sandbox_folder" to setOf(NONE),
                "request_sandbox_file_read" to setOf(NONE),
            ),
            SandboxPolicy.BUILT_IN,
        )
    }

    @Test fun `a tool needing two capabilities needs both`() {
        val toLibrary = Tool("copy_sandbox_file_to_library")
        val toSandbox = Tool("copy_library_file_to_sandbox")
        // Both allowed.
        assertEquals(allowed, check(SandboxSettings.ALL_ON, toLibrary))
        assertEquals(allowed, check(SandboxSettings.ALL_ON, toSandbox))
        // Either one denied denies the tool, with that capability's reason (library first).
        assertEquals(
            denied("this sandbox can only read your library"),
            check(SandboxSettings.ALL_ON.copy(libraryAccess = SandboxLibraryAccess.READ_ONLY), toLibrary),
        )
        assertEquals(allowed, check(SandboxSettings.ALL_ON.copy(libraryAccess = SandboxLibraryAccess.READ_ONLY), toSandbox))
        assertEquals(
            denied("running code is off in this sandbox"),
            check(SandboxSettings.ALL_ON.copy(codeExecution = SandboxSwitch.OFF), toSandbox),
        )
        assertEquals(
            denied("this sandbox has no access to your library"),
            check(SandboxSettings.ALL_OFF, toLibrary),
        )
        // Ask on one side and allowed on the other asks; a denial beats an ask.
        assertEquals(
            SandboxVerdict.NeedsAsk("this sandbox asks before running code"),
            check(SandboxSettings.ALL_ON.copy(codeExecution = SandboxSwitch.ASK), toLibrary),
        )
        assertEquals(
            denied("this sandbox has no access to your library"),
            check(SandboxSettings.ALL_ON.copy(codeExecution = SandboxSwitch.ASK, libraryAccess = SandboxLibraryAccess.NONE), toSandbox),
        )
        assertEquals(allowed, SandboxPolicy.check(SandboxSettings.ALL_ON, setOf(LIBRARY_READ, CODE, BROWSER)))
    }

    @Test fun `an unknown tool is denied even with everything on`() {
        assertNull(SandboxPolicy.capabilitiesOf(Tool("delete_everything")))
        assertEquals(
            denied("delete_everything isn't a tool this sandbox knows"),
            check(SandboxSettings.ALL_ON, Tool("delete_everything")),
        )
    }

    @Test fun `a plugin is denied when any step is denied`() {
        val settings = SandboxSettings.ALL_ON.copy(codeExecution = SandboxSwitch.OFF)
        assertEquals(
            denied("plugin_test step run_python: running code is off in this sandbox"),
            check(settings, Plugin("search_library", "run_python")),
        )
        assertEquals(allowed, check(settings, Plugin("search_library")))
    }

    @Test fun `a plugin whose steps ask is offered and its steps ask when they run`() {
        val settings = SandboxSettings.ALL_ON.copy(codeExecution = SandboxSwitch.ASK)
        assertEquals(allowed, check(settings, Plugin("search_library", "run_python")))
        assertTrue(check(settings, Tool("run_python")) is SandboxVerdict.NeedsAsk)
    }

    @Test fun `a plugin with a missing, removed or nested step is denied`() {
        assertEquals(
            denied("plugin_test step web_search: web_search is no longer available; use the browser"),
            check(SandboxSettings.ALL_ON, Plugin("web_search")),
        )
        assertEquals(
            denied("plugin_test step mystery: mystery isn't an available tool"),
            check(SandboxSettings.ALL_ON, Plugin("mystery")),
        )
        assertEquals(
            denied("plugin_test step plugin_test: a plugin can't run another plugin"),
            check(SandboxSettings.ALL_ON, Plugin("plugin_test")),
        )
    }

    @Test fun `a refusal carries the reason`() {
        assertEquals(
            "Not allowed in this chat's sandbox: the browser is off in this sandbox",
            SandboxPolicy.refusal(denied("the browser is off in this sandbox")),
        )
    }
}
