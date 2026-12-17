package app.stillwater.ui

import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ai.agent.AiAgent
import app.stillwater.ai.agent.Decision
import app.stillwater.ai.agent.PendingApproval
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.browser.BrowserCapability
import app.stillwater.ai.browser.BrowserPage
import app.stillwater.ai.browser.BrowserSession
import app.stillwater.ai.browser.PageState
import app.stillwater.ai.browser.SiteRules
import app.stillwater.ai.browser.WebProfiles
import app.stillwater.ai.data.AiTier
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.sandbox.Sandboxes
import app.stillwater.ui.ai.ApprovalCard
import app.stillwater.ui.browser.browserAddress
import app.stillwater.ui.shell.StillwaterRoot
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h800dp-land-mdpi")
class BrowserUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `with AI on the tabs are always there and Browser opens the home page`() {
        val container = ApplicationProvider.getApplicationContext<StillwaterApp>().container
        val fixture = BrowserFixture()
        val vm = AppViewModel(container)
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, WindowWidthSizeClass.Expanded, fixture.session) } }
        compose.onNodeWithText("Browser").assertDoesNotExist()
        compose.runOnIdle {
            container.aiSettings.setEnabled(true)
            container.aiSettings.setBrowserHomePage("en.wikipedia.org")
        }
        compose.onNodeWithText("Files").assertIsSelected()
        compose.onNodeWithText("Browser").performSemanticsAction(SemanticsActions.OnClick)
        // Opening looks up (and on first use creates) the sandbox in Room, off the main thread: wait for it.
        awaitSelected("Browser")
        compose.runOnIdle {
            assertEquals(listOf("https://en.wikipedia.org/"), fixture.page.ownerOpened)
            assertTrue(fixture.session.ownerInControl.value)
            assertEquals(1, fixture.profiles.size)
        }
        compose.onNodeWithContentDescription("Browser options").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("End browser session").performSemanticsAction(SemanticsActions.OnClick)
        awaitSelected("Files")
        compose.runOnIdle {
            assertTrue(fixture.page.destroyed)
            assertTrue("ending the session deletes its profile", fixture.profiles.isEmpty())
            assertEquals(1, fixture.deleted.size)
        }
        compose.runOnIdle { container.aiSettings.setBrowserHomePage("") }
    }

    @Test fun `tabs follow AI and the lock and the next action reveals the browser again`() {
        val container = ApplicationProvider.getApplicationContext<StillwaterApp>().container
        val fixture = BrowserFixture()
        val vm = AppViewModel(container)
        val locked = mutableStateOf(false)
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                StillwaterRoot(vm, WindowWidthSizeClass.Expanded, fixture.session, locked = locked.value)
            }
        }
        compose.onNodeWithText("Browser").assertDoesNotExist()
        compose.runOnIdle { container.aiSettings.setEnabled(true) }
        compose.onNodeWithText("Files").assertIsSelected()
        compose.onNodeWithContentDescription("AI assistant").performClick()
        compose.onNodeWithContentDescription("Assistant options").performClick()
        compose.onNodeWithText("Open browser").performClick()
        compose.onNodeWithText("Browser").assertIsSelected()
        compose.runOnIdle { locked.value = true }
        compose.onNodeWithText("Browser").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue("locking hides the browser but keeps the session", fixture.profiles.isNotEmpty())
            assertTrue(fixture.deleted.isEmpty())
            locked.value = false
        }
        compose.onNodeWithText("Browser").assertIsSelected()
        compose.onNodeWithText("Hand back").performClick()
        compose.onNodeWithText("Files").performClick()
        compose.onNodeWithText("Files").assertIsSelected()
        compose.runOnIdle {
            CoroutineScope(Dispatchers.Main.immediate).launch { fixture.session.reveal(fixture.page) }
        }
        compose.onNodeWithText("Browser").assertIsSelected()
        compose.onNodeWithContentDescription("Full-screen chat").performClick()
        compose.onNodeWithContentDescription("Return to companion chat").assertExists()
        compose.onNodeWithText("Take over").assertDoesNotExist()
        compose.runOnIdle {
            CoroutineScope(Dispatchers.Main.immediate).launch { fixture.session.reveal(fixture.page) }
        }
        compose.onNodeWithContentDescription("Return to companion chat").assertDoesNotExist()
        compose.onNodeWithText("Browser").assertIsSelected()
        compose.onNodeWithText("Take over").assertExists()
        compose.onNodeWithContentDescription("Collapse assistant sidebar").performClick()
        compose.onNodeWithText("Browser").assertIsSelected()
        compose.runOnIdle { assertFalse("closing the chat keeps the browser", fixture.page.destroyed) }
        compose.runOnIdle { container.aiSettings.setEnabled(false) }
        compose.onNodeWithText("Browser").assertDoesNotExist()
        compose.runOnIdle {
            assertTrue("the session's profile is deleted when it ends", fixture.profiles.isEmpty())
            assertEquals(1, fixture.created.size)
            assertTrue("the session ran in its sandbox's profile (#25)", fixture.created.single().startsWith("sandbox-default-"))
            assertEquals(fixture.created, fixture.deleted)
            assertTrue(fixture.page.destroyed)
            assertFalse(fixture.session.ownerInControl.value)
        }
    }

    @Config(qualifiers = "w400dp-h800dp-port-mdpi")
    @Test fun `the compact browser opens with the chat collapsed`() {
        val container = ApplicationProvider.getApplicationContext<StillwaterApp>().container
        val fixture = BrowserFixture()
        val vm = AppViewModel(container)
        container.aiSettings.setEnabled(true)
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, WindowWidthSizeClass.Compact, fixture.session) } }
        compose.onNodeWithContentDescription("AI assistant").performClick()
        compose.onNodeWithContentDescription("Assistant options").performClick()
        compose.onNodeWithText("Open browser").performClick()
        compose.onNodeWithText("Browser").assertIsSelected()
        compose.onNodeWithText("Open chat").assertExists()
        compose.onNodeWithContentDescription("Close assistant").assertDoesNotExist()
    }

    private fun awaitSelected(text: String) {
        compose.waitUntil(15_000) {
            compose.onAllNodesWithText(text).fetchSemanticsNodes()
                .any { it.config.getOrNull(SemanticsProperties.Selected) == true }
        }
        compose.onNodeWithText(text).assertIsSelected()
    }

    @Test fun `the owner address bar accepts addresses and encodes search text`() {
        assertEquals("https://example.com/files", browserAddress("example.com/files"))
        assertEquals("http://localhost:8080/", browserAddress("http://localhost:8080"))
        assertEquals("https://duckduckgo.com/?q=trails%20%26%20maps", browserAddress("trails & maps"))
        assertEquals(null, browserAddress("file:///private"))
    }

    @Test fun `with the sandbox's network off the browser doesn't open and says why`() {
        val container = ApplicationProvider.getApplicationContext<StillwaterApp>().container
        runBlocking {
            container.sandboxes.ensureDefault()
            container.sandboxes.setNetwork(Sandboxes.DEFAULT_ID, SandboxSwitch.OFF)
        }
        val fixture = BrowserFixture()
        val vm = AppViewModel(container)
        compose.setContent { StillwaterTheme(Palettes.default) { StillwaterRoot(vm, WindowWidthSizeClass.Expanded, fixture.session) } }
        compose.runOnIdle { container.aiSettings.setEnabled(true) }
        val why = "Network is off in the Default sandbox, so its browser can't open. Turn on Network for it in Settings → AI → Sandboxes."
        compose.onNodeWithText("Browser").performSemanticsAction(SemanticsActions.OnClick)
        compose.waitUntil(15_000) { compose.onAllNodesWithText(why).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Files").assertIsSelected()
        compose.runOnIdle { assertTrue("no session started", fixture.created.isEmpty()) }

        compose.onNodeWithContentDescription("AI assistant").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithContentDescription("Assistant options").performSemanticsAction(SemanticsActions.OnClick)
        // The menu item reads the sandbox list from Room: wait for it to say why and turn off.
        compose.waitUntil(15_000) {
            compose.onAllNodes(hasText("Open browser") and hasText(why) and isNotEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("Open browser").assertIsNotEnabled()
        compose.runOnIdle { assertTrue(fixture.created.isEmpty()) }
    }

    @Test fun `a network ask card says why and can always allow the site`() {
        val action = object : BrowserAction {
            override val id = "browser_open"
            override val description = "Open an HTTP or HTTPS page"
            override val parametersJsonSchema = """{"type":"object"}"""
            override val capability = BrowserCapability.BROWSE
            override val readOnly = true
            override fun hostFor(argumentsJson: String, currentHost: String?) = currentHost
            override suspend fun run(argumentsJson: String) = ""
        }
        var decision: Decision? = null
        val approval = PendingApproval(
            action, """{"url":"https://news.example/"}""", "news.example", sandboxReason = AiAgent.BROWSER_NETWORK_ASK, canAlwaysAllow = true,
        )
        compose.setContent { StillwaterTheme(Palettes.default) { ApprovalCard(approval) { decision = it } } }
        compose.onNodeWithText("This sandbox asks before the browser goes to a new site").assertExists()
        compose.onNodeWithText("Always allow on this site").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(Decision.ALWAYS_ALLOW, decision)
    }

    @Test fun `approval displays the approved host and the exact text`() {
        val action = object : BrowserAction {
            override val id = "browser_type"
            override val description = "Type into a numbered field"
            override val parametersJsonSchema = """{"type":"object"}"""
            override val capability = BrowserCapability.INTERACT
            override val readOnly = false
            override fun hostFor(argumentsJson: String, currentHost: String?) = currentHost
            override suspend fun run(argumentsJson: String) = ""
        }
        var decision: Decision? = null
        val approval = PendingApproval(action, """{"element":12,"text":"search  exactly"}""", "shop.example", "Search")
        compose.setContent { StillwaterTheme(Palettes.default) { ApprovalCard(approval) { decision = it } } }
        compose.onNodeWithText("shop.example", substring = true).assertExists()
        compose.onNodeWithText("search  exactly", substring = true).assertExists()
        compose.onNodeWithText("Always allow on this site").performClick()
        assertEquals(Decision.ALWAYS_ALLOW, decision)
    }
}

internal class BrowserFixture {
    val profiles = mutableListOf<String>()
    val created = mutableListOf<String>()
    val deleted = mutableListOf<String>()
    val page = FakePage()
    val session = BrowserSession(object : WebProfiles {
        override fun supported() = true
        override fun create(name: String) { profiles += name; created += name }
        override fun delete(name: String) { profiles -= name; deleted += name }
        override fun names() = profiles.toList()
    }) { page }

    class FakePage : BrowserPage {
        override val state = MutableStateFlow<PageState?>(null)
        override var navigationGate: suspend (String) -> AiTier = { AiTier.NEVER }
        override var ownerInControl: () -> Boolean = { false }
        override var onStopped: () -> Unit = {}
        var destroyed = false
        val ownerOpened = mutableListOf<String>()
        override fun ownerOpen(url: String) { if (ownerInControl()) ownerOpened += url }
        override fun currentHost() = state.value?.url?.let(SiteRules::normalizeHost)
        override suspend fun open(url: String) = PageState(url, "Stillwater field guide", emptyList(), false).also { state.value = it }
        override suspend fun elements() = checkNotNull(state.value)
        override suspend fun navigate(direction: String) = elements()
        override suspend fun readText(find: String?) = ""
        override suspend fun click(id: Int) = elements()
        override suspend fun type(id: Int, text: String, submit: Boolean) = elements()
        override suspend fun scroll(up: Boolean) = elements()
        override suspend fun screenshot(): ByteArray? = null
        override fun destroy() { destroyed = true }
    }
}
