package app.stillwater.ai.browser

import app.stillwater.ai.data.AiTier
import app.stillwater.ai.sandbox.SandboxSwitch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal class BrowserActions(
    private val session: BrowserSession,
    /** The Browse tier of a host in a sandbox (its site rules), asked before the page leaves for another host. */
    private val browseTier: suspend (sandboxId: String, host: String) -> AiTier,
    /** #26: whether the sandbox has a Browse site exception of Allow for a host (see `AiApprovals.siteAllowsBrowse`). */
    private val siteAllows: suspend (sandboxId: String, host: String) -> Boolean = { _, _ -> false },
    private val onBrowserUsed: suspend (BrowserPage) -> Boolean = session::reveal,
) {
    val actions: List<BrowserAction> = listOf(
        Tool("open", "Open an HTTP or HTTPS page", """{"url":{"type":"string"}}""", "url", opens = true) { page, args ->
            page.open(checkNotNull(args.url()).toString()).result()
        },
        Tool("navigate", "Go back, forward, or reload the browser",
            """{"direction":{"enum":["back","forward","reload"]}}""", "direction") { page, args ->
            page.navigate(args.choice("direction", "back", "forward", "reload")).result()
        },
        Tool("read", "Read the page or find passages containing specific text", """{"find":{"type":"string"}}""") { page, args ->
            BrowserResult(page.readText(args.optionalString("find")))
        },
        Tool("elements", "List visible links, buttons and fields with their element numbers") { page, _ ->
            page.elements().result()
        },
        Tool("click", "Click a numbered element", ELEMENT, "element", interact = true) { page, args ->
            page.click(args.element()).result()
        },
        Tool("type", "Type into a numbered field and optionally submit",
            """{"element":{"type":"integer"},"text":{"type":"string"},"submit":{"type":"boolean"}}""",
            "element", "text", interact = true) { page, args ->
            page.type(args.element(), args.string("text"), args.submit()).result()
        },
        Tool("scroll", "Scroll the current page by one viewport", """{"direction":{"enum":["up","down"]}}""", "direction") { page, args ->
            page.scroll(args.choice("direction", "up", "down") == "up").result()
        },
        Tool("screenshot", "Capture the visible browser viewport", imageOutput = true) { page, _ ->
            val image = page.screenshot()
            if (image == null) BrowserResult("The browser viewport isn't available.")
            else BrowserResult("[screenshot attached]", image)
        },
    )

    private inner class Tool(
        name: String,
        override val description: String,
        properties: String = "{}",
        vararg required: String,
        private val opens: Boolean = false,
        interact: Boolean = false,
        override val imageOutput: Boolean = false,
        private val perform: suspend (BrowserPage, JsonObject) -> BrowserResult,
    ) : BrowserAction {
        override val id = "browser_$name"
        override val capability = if (interact) BrowserCapability.INTERACT else BrowserCapability.BROWSE
        override val readOnly = !interact
        override val parametersJsonSchema =
            """{"type":"object","properties":$properties,"required":${Json.encodeToString(required.toList())}}"""

        override fun hostFor(argumentsJson: String, currentHost: String?): String? {
            val args = argumentsJson.arguments() ?: return null
            return if (opens) args.url()?.host?.let(SiteRules::normalizeHost)
            else currentHost?.let(SiteRules::normalizeHost)
        }

        override fun elementDocument(): String? = session.active.value?.currentDocument()

        override fun elementLabel(argumentsJson: String): String? {
            val id = argumentsJson.arguments()?.primitive("element")?.intOrNull ?: return null
            return session.active.value?.state?.value?.elements?.firstOrNull { it.id == id }?.label
        }

        override suspend fun run(argumentsJson: String): String =
            runBrowser(argumentsJson, hostFor(argumentsJson, session.active.value?.currentHost())).text

        override suspend fun runBrowser(argumentsJson: String, approvedHost: String?): BrowserResult {
            val result = try {
                execute(argumentsJson, approvedHost)
            } catch (e: CancellationException) {
                throw e
            } catch (e: BrowserHostChanged) {
                throw e
            } catch (e: IllegalArgumentException) {
                BrowserResult(e.message ?: "The model sent an invalid action")
            } catch (e: IllegalStateException) {
                BrowserResult(e.message ?: "The browser action couldn't run.")
            }
            return result.copy(text = PageModel.untrusted(result.text))
        }

        private suspend fun execute(argumentsJson: String, approvedHost: String?): BrowserResult {
            val args = argumentsJson.arguments() ?: throw IllegalArgumentException("The model sent an invalid action")
            if (opens && args.url() == null) return BrowserResult("Only http and https pages can be opened")
            // #25: a call runs only for its chat's sandbox, and only ever sees that sandbox's page.
            val call = currentCoroutineContext()[BrowserCall] ?: return BrowserResult(NO_SANDBOX)
            val sandbox = call.sandbox
            // #26: the agent checked the sandbox already; this is the backstop.
            if (call.network() == SandboxSwitch.OFF) return BrowserResult(NETWORK_OFF)
            if (session.ownerInControl.value) return BrowserResult(OWNER_DRIVING)
            val page = session.activeFor(sandbox.id) ?: if (opens) session.start(sandbox) else null
            if (page == null) return BrowserResult(if (opens) UNSUPPORTED else PageModel.NO_PAGE)
            if (!onBrowserUsed(page)) return BrowserResult("The browser must be visible before the assistant can use it.")
            if (session.ownerInControl.value) return BrowserResult(OWNER_DRIVING)
            if (session.active.value !== page) return BrowserResult(STOPPED)
            if (hostFor(argumentsJson, page.currentHost()) != approvedHost) throw BrowserHostChanged()
            if (page.state.value?.challenge == true) return BrowserResult(PageModel.ROBOT_CHECK)

            if (capability == BrowserCapability.INTERACT) {
                PageModel.actionTarget(page.state.value?.elements.orEmpty(), args.element())
            }
            page.navigationGate = { host -> gate(call, host) }
            return perform(page, args)
        }
    }

    /**
     * The tier for the page going to [host] on its own (a link, a redirect, back or forward): the Browse tier and the
     * sandbox's site exceptions, and (#26) the sandbox's Network, read now. Off never lets the page leave; "Ask each
     * time" lets it onto a host only once the owner allowed it in this session or always allowed it in this sandbox.
     */
    internal suspend fun gate(call: BrowserCall, host: String): AiTier {
        val network = call.network()
        if (network == SandboxSwitch.OFF) return AiTier.NEVER
        val tier = browseTier(call.sandbox.id, host)
        if (tier != AiTier.ALLOW || network == SandboxSwitch.ON) return tier
        return if (session.networkApproved(call.sandbox, host) || siteAllows(call.sandbox.id, host)) AiTier.ALLOW else AiTier.ASK
    }

    private fun PageState.result(): BrowserResult = BrowserResult(when {
        notice != null -> notice
        download != null -> DOWNLOAD_SAVED
        challenge -> PageModel.ROBOT_CHECK
        !ready -> PageModel.PAGE_CHANGED
        else -> listOf(title, url, PageModel.formatElements(elements)).filter(String::isNotBlank).joinToString("\n")
    })

    private fun String.arguments() = runCatching { Json.parseToJsonElement(this) as? JsonObject }.getOrNull()
    private fun JsonObject.primitive(name: String) = get(name) as? JsonPrimitive
    private fun JsonObject.url(): HttpUrl? =
        primitive("url")?.takeIf { it.isString }?.content?.toHttpUrlOrNull()

    private fun JsonObject.optionalString(name: String): String? = if (name in this) string(name) else null
    private fun JsonObject.string(name: String): String = requireNotNull(primitive(name)?.takeIf { it.isString }?.content) {
        "Expected text for $name"
    }

    private fun JsonObject.choice(name: String, vararg choices: String) =
        string(name).also { require(it in choices) { "$name must be ${choices.joinToString(" or ")}" } }

    private fun JsonObject.element() = requireNotNull(primitive("element")?.takeUnless { it.isString }?.intOrNull?.takeIf { it > 0 }) {
        "Expected a positive element number"
    }

    private fun JsonObject.submit() = if ("submit" !in this) false else requireNotNull(
        primitive("submit")?.takeUnless { it.isString }?.booleanOrNull,
    ) { "submit must be true or false" }

    companion object {
        const val OWNER_DRIVING = "The owner is using the browser."

        /** #27: what a page that turned out to be a download returns: the file goes to the sandbox, not the library. */
        const val DOWNLOAD_SAVED = "This link is a download. It is being saved in this sandbox's folder under " +
            "${BrowserDownloads.FOLDER}/, not in the library: list_sandbox_files shows it once it is saved, and " +
            "copy_sandbox_file_to_library adds it to the library."
        const val UNSUPPORTED = "Browser use needs a newer Android System WebView"
        const val NO_SANDBOX = "The browser runs only for a chat in a sandbox."
        const val NETWORK_OFF = "Network access is off in this sandbox, so the browser can't be used."
        private const val ELEMENT = """{"element":{"type":"integer"}}"""
    }
}
