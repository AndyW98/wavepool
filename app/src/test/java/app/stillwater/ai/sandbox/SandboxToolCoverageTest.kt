package app.stillwater.ai.sandbox

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.actions.AiActionSequence
import app.stillwater.ai.actions.OpenLibraryFileAction
import app.stillwater.ai.agent.assistantActionRegistry
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.browser.BrowserActions
import app.stillwater.ai.browser.BrowserSession
import app.stillwater.ai.browser.WebProfiles
import app.stillwater.ai.data.AiTier
import app.stillwater.ai.plugins.AssistantPlugins
import app.stillwater.ai.workspace.AiWorkspace
import app.stillwater.ai.workspace.PythonResult
import app.stillwater.ai.workspace.SandboxLibraryCopy
import app.stillwater.ai.workspace.SandboxLocks
import app.stillwater.testing.TestLibrary
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Every real assistant tool must be classified by [SandboxPolicy]; an unclassified one would never be offered. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SandboxToolCoverageTest {
    @get:Rule val temp = TemporaryFolder()
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @Test fun `every tool in the real registry has a sandbox capability`() = runBlocking {
        val fixture = TestLibrary(temp.newFolder())
        try {
            val plugins = AssistantPlugins(context)
            val allSteps = proposalStepIds(plugins)
            val steps = allSteps.joinToString(",") { """{"action":"$it","arguments":{}}""" }
            plugins.proposalAction.run("""{"name":"Everything","description":"Every step","python":"print(1)","steps":[$steps]}""")
            assertTrue(plugins.enable(plugins.plugins.value.single().id, true))
            val session = BrowserSession(object : WebProfiles {
                override fun supported() = true
                override fun create(name: String) = Unit
                override fun delete(name: String) = Unit
                override fun names() = emptyList<String>()
            }) { error("No page needed") }
            val registry = assistantActionRegistry(
                fixture.library,
                OpenLibraryFileAction { _, _ -> emptyList() },
                plugins,
                BrowserActions(session, { _, _ -> AiTier.ALLOW }),
                AiWorkspace({ _, _ -> PythonResult() }, { error("No network") }),
                SandboxLibraryCopy(fixture.library, fixture.storage, SandboxLocks()),
            )

            val actions = registry.actions
            assertTrue(actions.any { it is AiActionSequence })
            assertTrue(actions.any { it is BrowserAction })
            for (action in actions) {
                if (action is AiActionSequence) continue
                assertTrue("${action.id} has no sandbox capability", SandboxPolicy.capabilitiesOf(action).orEmpty().isNotEmpty())
            }
            // With everything on, every real tool and the plugin is allowed; environment proposals still require approval with everything off.
            for (action in actions) {
                assertEquals(action.id, SandboxVerdict.Allowed, SandboxPolicy.check(SandboxSettings.ALL_ON, action) { registry[it] })
            }
            assertEquals(
                listOf("create_plugin", "request_sandbox_folder", "request_sandbox_file_read"),
                actions.filter { SandboxPolicy.check(SandboxSettings.ALL_OFF, it) { id -> registry[id] } !is SandboxVerdict.Denied }
                    .map { it.id },
            )
            // No global switch decides any more: the workspace tools and the plugin are always registered, and
            // the chat's sandbox decides. Run code Off hides them (the plugin has a run_python step) and nothing else.
            assertTrue(SandboxPolicy.BUILT_IN.filterValues { SandboxCapability.CODE in it }.keys.all { registry[it] != null })
            val noCode = SandboxSettings.ALL_ON.copy(codeExecution = SandboxSwitch.OFF)
            val deniedWithoutCode = actions.filter { SandboxPolicy.check(noCode, it) { id -> registry[id] } is SandboxVerdict.Denied }
                .map { it.id }.toSet()
            assertEquals(
                SandboxPolicy.BUILT_IN.filterValues { SandboxCapability.CODE in it }.keys + plugins.plugins.value.single().id,
                deniedWithoutCode,
            )
            // Plugins may only use classified built-in tools.
            assertTrue(allSteps.isNotEmpty())
            assertTrue(SandboxPolicy.BUILT_IN.keys.containsAll(allSteps))
        } finally {
            fixture.close()
        }
    }

    /** The step ids create_plugin accepts, from its JSON schema. */
    private fun proposalStepIds(plugins: AssistantPlugins): List<String> =
        Json.parseToJsonElement(plugins.proposalAction.parametersJsonSchema).jsonObject
            .getValue("properties").jsonObject.getValue("steps").jsonObject
            .getValue("items").jsonObject.getValue("properties").jsonObject
            .getValue("action").jsonObject.getValue("enum").jsonArray
            .map { it.jsonPrimitive.content }
}
