package app.stillwater.ai.browser

import app.stillwater.ai.data.AiTier
import app.stillwater.ai.sandbox.SandboxSwitch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserActionsTest {
    private val page = FakePage()
    private val session = BrowserSession(object : WebProfiles {
        override fun supported() = true
        override fun create(name: String) = Unit
        override fun delete(name: String) = Unit
        override fun names() = emptyList<String>()
    }) { page }
    private var revealed = 0
    private var canReveal = true
    private val box = BrowserSandbox("default", "Default", BrowserSandbox.profileName("default", 0))
    private val gateSandboxes = mutableListOf<String>()
    /** The sandbox's Network, read by the call's gate whenever it runs (#26). */
    private var network = SandboxSwitch.ON
    /** Hosts with a Browse site exception of Allow in the sandbox (#26). */
    private val allowedSites = mutableSetOf<String>()
    private val browserActions = BrowserActions(session, { sandboxId, host ->
        gateSandboxes += sandboxId
        when (host) {
            "blocked.example" -> AiTier.NEVER
            "ask.example" -> AiTier.ASK
            else -> AiTier.ALLOW
        }
    }, { _, host -> host in allowedSites }, onBrowserUsed = {
        revealed++
        canReveal
    })
    private val actions = browserActions.actions.associateBy { it.id }

    private fun tool(id: String) = actions.getValue("browser_$id")

    private fun browserCall(sandbox: BrowserSandbox = box) = BrowserCall(sandbox) { network }

    /** A call as the agent makes it: for the chat's sandbox. */
    private suspend fun BrowserAction.call(args: String, sandbox: BrowserSandbox = box) =
        withContext(browserCall(sandbox)) { run(args) }

    @Test fun `with Network off nothing opens and the page's gate never lets it leave`() = runTest {
        network = SandboxSwitch.OFF
        assertTrue(tool("open").call("""{"url":"https://example.com/"}""").endsWith(BrowserActions.NETWORK_OFF))
        assertNull("no session starts", session.active.value)
        session.start(box)
        assertTrue(tool("read").call("{}").endsWith(BrowserActions.NETWORK_OFF))
        assertEquals(AiTier.NEVER, browserActions.gate(browserCall(), "example.com"))
        assertEquals(AiTier.NEVER, browserActions.gate(browserCall(), "other.example"))
    }

    @Test fun `with Network ask the page goes only to hosts allowed in this session or always allowed here`() = runTest {
        network = SandboxSwitch.ASK
        session.start(box)
        page.redirect = "other.example"
        assertTrue(tool("click").call("""{"element":1}""").contains("The page wants to go to other.example — waiting for approval"))
        assertEquals("example.com", page.currentHost())

        session.approveNetwork(box, "other.example")
        assertTrue(tool("click").call("""{"element":1}""").contains("other.example"))
        assertEquals("other.example", page.currentHost())

        assertEquals(AiTier.ASK, browserActions.gate(browserCall(), "third.example"))
        allowedSites += "third.example"
        assertEquals(AiTier.ALLOW, browserActions.gate(browserCall(), "third.example"))
        // The site's own rules still apply on top: an approved host stays blocked by Never.
        session.approveNetwork(box, "blocked.example")
        assertEquals(AiTier.NEVER, browserActions.gate(browserCall(), "blocked.example"))
        // Another sandbox's session approvals never count.
        val work = BrowserSandbox("work", "Work", BrowserSandbox.profileName("work", 1))
        assertEquals(AiTier.ASK, browserActions.gate(browserCall(work), "other.example"))
    }

    @Test fun `the gate reads Network again each time the page wants to leave`() = runTest {
        network = SandboxSwitch.ON
        assertEquals(AiTier.ALLOW, browserActions.gate(browserCall(), "other.example"))
        network = SandboxSwitch.ASK
        assertEquals(AiTier.ASK, browserActions.gate(browserCall(), "other.example"))
        network = SandboxSwitch.OFF
        assertEquals(AiTier.NEVER, browserActions.gate(browserCall(), "other.example"))
    }

    @Test fun `a call without a sandbox is refused and starts nothing`() = runTest {
        assertTrue(tool("open").run("""{"url":"https://example.com/"}""").endsWith(BrowserActions.NO_SANDBOX))
        assertNull(session.active.value)
    }

    @Test fun `the navigation gate asks the site rules of the page's sandbox`() = runTest {
        session.start(box)
        page.redirect = "other.example"
        tool("click").call("""{"element":1}""")
        assertEquals(listOf("default"), gateSandboxes)
    }

    @Test fun `a sandbox never sees another sandbox's page and opening switches the page`() = runTest {
        val pages = mutableListOf<FakePage>()
        val profiles = mutableListOf<String>()
        val session = BrowserSession(object : WebProfiles {
            override fun supported() = true
            override fun create(name: String) { profiles += name }
            override fun delete(name: String) = Unit
            override fun names() = profiles.toList()
        }) { FakePage().also(pages::add) }
        val tools = BrowserActions(session, { _, _ -> AiTier.ALLOW }, onBrowserUsed = { true }).actions.associateBy { it.id }
        val work = BrowserSandbox("work", "Work", BrowserSandbox.profileName("work", 1))
        assertTrue(tools.getValue("browser_open").call("""{"url":"https://example.com/"}""", work).contains("example.com"))
        assertEquals(listOf(work.profile), profiles)

        // Default has no page of its own: reading never reaches Work's page.
        assertTrue(tools.getValue("browser_read").call("{}", box).endsWith(PageModel.NO_PAGE))
        assertEquals(work, session.sandbox.value)

        // Opening a page for Default ends Work's page and starts one in Default's profile.
        tools.getValue("browser_open").call("""{"url":"https://example.com/"}""", box)
        assertEquals(listOf(work.profile, box.profile), profiles)
        assertEquals(2, pages.size)
        assertTrue(pages.first().destroyed)
        assertEquals(box, session.sandbox.value)
    }

    @Test fun `all eight browser tools return untrusted results and reveal the browser`() = runTest {
        session.start(box)
        val args = mapOf(
            "open" to """{"url":"https://example.com/"}""",
            "navigate" to """{"direction":"back"}""",
            "read" to """{"find":"manual"}""",
            "elements" to "{}",
            "click" to """{"element":1}""",
            "type" to """{"element":1,"text":"rain  today","submit":true}""",
            "scroll" to """{"direction":"down"}""",
            "screenshot" to "{}",
        )
        assertEquals(args.keys.map { "browser_$it" }.toSet(), actions.keys)
        args.forEach { (id, json) ->
            val result = withContext(browserCall()) { tool(id).runBrowser(json, "example.com") }
            assertEquals(PageModel.UNTRUSTED_HEADER, result.text.lineSequence().first())
            if (id == "screenshot") {
                assertArrayEquals(byteArrayOf(1, 2, 3), result.image)
                assertTrue(result.text.endsWith("[screenshot attached]"))
            }
        }
        assertEquals(8, revealed)
        assertEquals("rain  today", page.typed)
    }

    @Test fun `hosts normalize and invalid or malformed open arguments have no host`() {
        assertEquals("example.com", tool("open").hostFor("""{"url":"https://EXAMPLE.com./doc"}""", "other.example"))
        assertEquals("example.com", tool("click").hostFor("""{"element":1}""", "EXAMPLE.com."))
        assertNull(tool("open").hostFor("""{"url":"file:///secret"}""", "example.com"))
        assertNull(tool("open").hostFor("""{"url":[]}""", "example.com"))
        assertNull(tool("read").hostFor("""[]""", "example.com"))
    }

    @Test fun `a gated link reports blocked or awaiting the destination approval`() = runTest {
        session.start(box)
        page.redirect = "blocked.example"
        val args = """{"element":1}"""
        assertTrue(tool("click").call(args).endsWith("Not allowed on blocked.example"))
        assertEquals("example.com", page.currentHost())
        page.redirect = "ask.example"
        assertTrue(tool("click").call(args).contains("The page wants to go to ask.example — waiting for approval"))
        assertEquals("example.com", page.currentHost())
    }

    @Test fun `owner control robot checks restricted fields and stale numbers refuse interaction`() = runTest {
        session.start(box)
        val click = tool("click")
        val args = """{"element":1}"""
        session.ownerInControl.value = true
        assertTrue(click.call(args).endsWith("The owner is using the browser."))
        session.ownerInControl.value = false
        page.state.value = page.state.value.copy(challenge = true)
        assertTrue(click.call(args).endsWith(PageModel.ROBOT_CHECK))
        page.state.value = page.state.value.copy(challenge = false, elements = listOf(PageElement(1, "field", "Sign in", "password")))
        assertTrue(tool("type").call("""{"element":1,"text":"secret"}""").endsWith(PageModel.NEEDS_OWNER))
        assertTrue(click.call("""{"element":2}""").endsWith(StaleElementException().message!!))
        assertNull(page.typed)
        assertEquals(0, page.clicks)
    }

    @Test fun `downloads are reported as saved to the sandbox and hidden pages cannot be driven`() = runTest {
        session.start(box)
        page.state.value = page.state.value.copy(download = "https://example.com/music.zip")
        val result = tool("click").call("""{"element":1}""")
        assertTrue(result, result.contains("saved in this sandbox's folder under Downloads/, not in the library"))
        assertFalse(result, result.contains("queue_download"))
        canReveal = false
        assertTrue(tool("open").call("""{"url":"https://other.example/"}""").contains("visible"))
        assertEquals("example.com", page.currentHost())
        assertTrue(tool("open").call("""{"url":"file:///secret"}""").contains("Only http and https"))
    }

    private class FakePage : BrowserPage {
        override val state = MutableStateFlow(PageState("https://example.com/", "Page", listOf(PageElement(1, "field", "Search")), false))
        override var navigationGate: suspend (String) -> AiTier = { AiTier.NEVER }
        override var onStopped: () -> Unit = {}
        override var ownerInControl: () -> Boolean = { false }
        var clicks = 0
        var typed: String? = null
        var redirect: String? = null
        override fun currentHost() = SiteRules.normalizeHost(state.value.url)
        override suspend fun open(url: String) = state.value.copy(url = url).also { state.value = it }
        override suspend fun navigate(direction: String) = state.value
        override suspend fun elements() = state.value
        override suspend fun readText(find: String?) = "Page text including $find"
        override suspend fun click(id: Int): PageState {
            clicks++
            val host = redirect ?: return state.value
            val url = "https://$host/"
            val notice = PageModel.navigationNotice(url, host, navigationGate(host))
            return if (notice == null) open(url) else state.value.copy(notice = notice)
        }
        override suspend fun type(id: Int, text: String, submit: Boolean): PageState {
            typed = text
            return state.value
        }
        override suspend fun scroll(up: Boolean) = state.value
        override suspend fun screenshot() = byteArrayOf(1, 2, 3)
        var destroyed = false
        override fun destroy() { destroyed = true }
    }
}
