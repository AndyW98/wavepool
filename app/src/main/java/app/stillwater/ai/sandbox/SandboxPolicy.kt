package app.stillwater.ai.sandbox

import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.actions.AiActionSequence
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.workspace.SandboxFileReadAction

/**
 * What a tool needs from its chat's sandbox. Every tool maps to at least one (the copy tools of #19 to two); unknown
 * tools map to none and are denied.
 */
enum class SandboxCapability {
    /** Search or open files in the owner's library: library access Read only or Read and write. */
    LIBRARY_READ,

    /**
     * Change the owner's library (queue a download; create a note, rename, move, tag or trash a local file, #18):
     * library access Read and write.
     */
    LIBRARY_WRITE,

    /**
     * Run code, and the sandbox folder's files code runs on (list, read, write, delete, make folder, move, `run_python`,
     * and the sandbox side of the copy tools): Run code
     * not Off. The workspace is the code sandbox's folder, so its file tools follow the same setting.
     */
    CODE,

    /** The assistant's browser (`browser_*`): Browser on. Every browser tool also needs [NETWORK] (#26). */
    BROWSER,

    /**
     * A request from Python's HTTP bridge, a web link submitted to the download queue or a browser tool.
     * Network must be enabled. "Ask each time" asks per code request or queue submission, and per new
     * browser host in a browser session (see `AiAgent` and [app.stillwater.ai.agent.AiApprovals.browseTier]).
     */
    NETWORK,

    /**
     * #86: read the phone's screen through Wave Pool's accessibility service (`phone_read_screen`): Phone control
     * Read screen or Read and act. The tool also checks the AI master switch and the sandbox again when it runs.
     */
    PHONE_READ,

    /**
     * #87/#88: act on the phone (`phone_open_app`, `phone_open_link`, `phone_tap`, `phone_type`, `phone_scroll`,
     * `phone_navigate`): Phone control Read and act only, so under Read or Off they are refused and not offered. Each
     * act also asks the owner (see `PhoneActAction`); sensitive ones always do.
     */
    PHONE_ACT,

    /**
     * Requires no standing sandbox capability. Environment requests still require a scoped approval.
     * Plugin creation saves a disabled plugin for the owner to review, and each enabled step is checked here.
     */
    NONE,
}

/** The sandbox's answer for one tool call. */
sealed interface SandboxVerdict {
    /** The sandbox allows it; the action's own approval (allow / ask / never) still applies. */
    data object Allowed : SandboxVerdict

    /** The sandbox says "Ask each time": the owner is asked for this call even if its approval is Allow. */
    data class NeedsAsk(val reason: String) : SandboxVerdict

    /** The sandbox doesn't allow it: the tool isn't offered and a call is refused with [reason]. */
    data class Denied(val reason: String) : SandboxVerdict
}

/**
 * The one sandbox check every assistant tool call goes through, before the approval step (see `AiAgent`).
 * Pure: it reads only the [SandboxSettings] it is given and the action. A tool it can't classify is denied
 * (fail closed), so a new tool needs an entry in [BUILT_IN] (or to be a [BrowserAction]) to be offered at all.
 */
object SandboxPolicy {
    /**
     * Built-in (non-browser) tools by id, with every capability each needs (most need one). A tool needing more
     * than one is allowed only when all are: denied if any is denied, asked if any asks. Browser tools are
     * classified by type: every [BrowserAction] needs [SandboxCapability.BROWSER] and [SandboxCapability.NETWORK] (#26).
     */
    val BUILT_IN: Map<String, Set<SandboxCapability>> = mapOf(
        "search_library" to setOf(SandboxCapability.LIBRARY_READ),
        "open_library_file" to setOf(SandboxCapability.LIBRARY_READ),
        "queue_download" to setOf(SandboxCapability.LIBRARY_WRITE, SandboxCapability.NETWORK),
        "create_library_note" to setOf(SandboxCapability.LIBRARY_WRITE),
        "rename_library_file" to setOf(SandboxCapability.LIBRARY_WRITE),
        "move_library_file" to setOf(SandboxCapability.LIBRARY_WRITE),
        "tag_library_file" to setOf(SandboxCapability.LIBRARY_WRITE),
        "trash_library_file" to setOf(SandboxCapability.LIBRARY_WRITE),
        "list_sandbox_files" to setOf(SandboxCapability.CODE),
        "read_sandbox_file" to setOf(SandboxCapability.CODE),
        "write_sandbox_file" to setOf(SandboxCapability.CODE),
        "delete_sandbox_file" to setOf(SandboxCapability.CODE),
        "make_sandbox_folder" to setOf(SandboxCapability.CODE),
        "move_sandbox_file" to setOf(SandboxCapability.CODE),
        "run_python" to setOf(SandboxCapability.CODE),
        // #19: writes the library and reads the sandbox's files (which follow Run code).
        "copy_sandbox_file_to_library" to setOf(SandboxCapability.LIBRARY_WRITE, SandboxCapability.CODE),
        // #19: reads the library and writes the sandbox's files.
        "copy_library_file_to_sandbox" to setOf(SandboxCapability.LIBRARY_READ, SandboxCapability.CODE),
        // #86: reads the active window's text and controls (never password fields) when the sandbox grants it.
        "phone_read_screen" to setOf(SandboxCapability.PHONE_READ),
        // #87: act on the phone, only under Read and act.
        "phone_open_app" to setOf(SandboxCapability.PHONE_ACT),
        "phone_open_link" to setOf(SandboxCapability.PHONE_ACT),
        "phone_tap" to setOf(SandboxCapability.PHONE_ACT),
        "phone_type" to setOf(SandboxCapability.PHONE_ACT),
        "phone_scroll" to setOf(SandboxCapability.PHONE_ACT),
        "phone_navigate" to setOf(SandboxCapability.PHONE_ACT),
        "create_plugin" to setOf(SandboxCapability.NONE),
        "request_sandbox_folder" to setOf(SandboxCapability.NONE),
        SandboxFileReadAction.ID to setOf(SandboxCapability.NONE),
    )

    /** Tools that used to exist; a plugin step naming one is refused with this text. */
    val REMOVED: Map<String, String> = mapOf("web_search" to "web_search is no longer available; use the browser")

    /** Every refusal the agent returns to the model starts with this. */
    const val REFUSAL_PREFIX = "Not allowed in this chat's sandbox: "

    fun refusal(denied: SandboxVerdict.Denied) = REFUSAL_PREFIX + denied.reason

    /** The capabilities [action] needs, or null when it isn't classified (and so is denied). Plugins have none of their own. */
    fun capabilitiesOf(action: AiAction): Set<SandboxCapability>? = when (action) {
        is AiActionSequence -> null
        is BrowserAction -> BROWSER_NEEDS
        else -> BUILT_IN[action.id]
    }

    /**
     * The verdict for a tool needing all of [capabilities]: the first denial (in [SandboxCapability] order), else the
     * first "Ask each time", else allowed.
     */
    fun check(settings: SandboxSettings, capabilities: Set<SandboxCapability>): SandboxVerdict {
        val verdicts = capabilities.sortedBy { it.ordinal }.map { check(settings, it) }
        return verdicts.firstOrNull { it is SandboxVerdict.Denied }
            ?: verdicts.firstOrNull { it is SandboxVerdict.NeedsAsk }
            ?: SandboxVerdict.Allowed
    }

    fun check(settings: SandboxSettings, capability: SandboxCapability): SandboxVerdict = when (capability) {
        SandboxCapability.LIBRARY_READ ->
            if (settings.libraryAccess == SandboxLibraryAccess.NONE) SandboxVerdict.Denied("this sandbox has no access to your library")
            else SandboxVerdict.Allowed
        SandboxCapability.LIBRARY_WRITE -> when (settings.libraryAccess) {
            SandboxLibraryAccess.READ_WRITE -> SandboxVerdict.Allowed
            SandboxLibraryAccess.READ_ONLY -> SandboxVerdict.Denied("this sandbox can only read your library")
            SandboxLibraryAccess.NONE -> SandboxVerdict.Denied("this sandbox has no access to your library")
        }
        SandboxCapability.CODE -> switch(settings.codeExecution, "running code is off in this sandbox", "this sandbox asks before running code")
        SandboxCapability.BROWSER ->
            if (settings.browser) SandboxVerdict.Allowed else SandboxVerdict.Denied("the browser is off in this sandbox")
        SandboxCapability.NETWORK -> switch(settings.network, "network access is off in this sandbox", "this sandbox asks before using the network")
        SandboxCapability.PHONE_READ ->
            if (settings.phoneControl == PhoneControlGrant.OFF) SandboxVerdict.Denied(PHONE_OFF) else SandboxVerdict.Allowed
        SandboxCapability.PHONE_ACT -> when (settings.phoneControl) {
            PhoneControlGrant.READ_AND_ACT -> SandboxVerdict.Allowed
            PhoneControlGrant.READ -> SandboxVerdict.Denied("this sandbox can only read the phone's screen")
            PhoneControlGrant.OFF -> SandboxVerdict.Denied(PHONE_OFF)
        }
        SandboxCapability.NONE -> SandboxVerdict.Allowed
    }

    private const val PHONE_OFF = "phone control is off in this sandbox"

    /** What every browser tool needs (#26): the browser switch on and the network not Off. */
    val BROWSER_NEEDS: Set<SandboxCapability> = setOf(SandboxCapability.BROWSER, SandboxCapability.NETWORK)

    /**
     * #26: why the owner can't open the browser for a sandbox with [settings], or null when they can. The owner's own
     * browsing follows only Network (Off blocks it; Ask and On don't ask the owner); the Browser switch is about the
     * assistant's tools.
     */
    fun ownerBrowserRefusal(sandboxName: String, settings: SandboxSettings): String? =
        if (settings.network != SandboxSwitch.OFF) null
        else "Network is off in the $sandboxName sandbox, so its browser can't open. Turn on Network for it in Settings → AI → Sandboxes."

    /** Whether code in a sandbox with [settings] may make a network request (for Python's HTTP bridge, #14). */
    fun network(settings: SandboxSettings): SandboxVerdict = check(settings, SandboxCapability.NETWORK)

    /**
     * The verdict for a call to [action]. A plugin ([AiActionSequence]) is denied when any of its steps is
     * (looked up with [resolve]; a missing or nested-plugin step is denied too), otherwise allowed: each
     * step is checked again when it runs, which is where a step's "Ask each time" prompts.
     */
    fun check(settings: SandboxSettings, action: AiAction, resolve: (String) -> AiAction?): SandboxVerdict {
        if (action is AiActionSequence) {
            for ((stepId, _) in action.steps()) {
                val step = resolve(stepId)
                val verdict = when {
                    step == null -> SandboxVerdict.Denied(REMOVED[stepId] ?: "$stepId isn't an available tool")
                    step is AiActionSequence -> SandboxVerdict.Denied("a plugin can't run another plugin")
                    else -> check(settings, step, resolve)
                }
                if (verdict is SandboxVerdict.Denied) return SandboxVerdict.Denied("${action.id} step $stepId: ${verdict.reason}")
            }
            return SandboxVerdict.Allowed
        }
        val capabilities = capabilitiesOf(action)?.takeIf { it.isNotEmpty() }
            ?: return SandboxVerdict.Denied("${action.id} isn't a tool this sandbox knows")
        return check(settings, capabilities)
    }

    private fun switch(value: SandboxSwitch, off: String, ask: String): SandboxVerdict = when (value) {
        SandboxSwitch.OFF -> SandboxVerdict.Denied(off)
        SandboxSwitch.ASK -> SandboxVerdict.NeedsAsk(ask)
        SandboxSwitch.ON -> SandboxVerdict.Allowed
    }
}
