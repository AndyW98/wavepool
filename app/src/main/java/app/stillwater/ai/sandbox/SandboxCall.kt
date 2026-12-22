package app.stillwater.ai.sandbox

import app.stillwater.ai.actions.AiAction
import java.io.File
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The chat sandbox a tool call runs in, for tools that need more than the policy's verdict on the call
 * itself: the workspace tools and Python. `AiAgent` puts it in the coroutine context of every tool it runs,
 * so a tool reads it with `currentCoroutineContext()[SandboxCall]`; a tool run outside the agent has none.
 *
 * Both [folder] and [settings] are read again whenever they are called: a chat can switch sandbox, and the
 * owner can change a sandbox's settings, between rounds or while Python runs. Nothing here is cached.
 */
class SandboxCall(
    /** The folder of the chat's sandbox now (null if the chat has been deleted). */
    val folder: suspend () -> File?,
    /** The settings of the chat's sandbox now. */
    val settings: suspend () -> SandboxSettings,
    /**
     * Adds an entry to the sandbox's activity log (#20): Python reports its runs and network requests here. Does
     * nothing outside a chat.
     */
    val record: suspend (SandboxActivity) -> Unit = {},
    /** #165: the chat the call belongs to; null outside a chat. */
    val chatId: String? = null,
    /**
     * Asks the owner on the chat's approval card whether code may make one network request, for a sandbox
     * whose Network is "Ask each time". [request] describes it as a JSON object for the card; [reason] is why
     * the card asks. True means allowed for this request only.
     */
    private val ask: suspend (reason: String, request: String) -> Boolean,
) : AbstractCoroutineContextElement(SandboxCall) {
    companion object Key : CoroutineContext.Key<SandboxCall> {
        /** Not a tool: what the approval card shows as the action when Python asks to use the network. */
        val NETWORK_REQUEST: AiAction = object : AiAction {
            override val id = "python_network_request"
            override val description = "Python wants to make a network request"
            override val parametersJsonSchema = """{"type":"object"}"""
            override val readOnly = true
            override suspend fun run(argumentsJson: String): String = error("Shown on an approval card only")
        }

        /** What code is told when the owner denies a network request. */
        const val NETWORK_DENIED = "The owner denied this network request."
    }

    /** Whether code may use the network at all now: the sandbox's Network isn't Off. Each request is still checked. */
    suspend fun networkOffered(): Boolean = SandboxPolicy.network(settings()) !is SandboxVerdict.Denied

    /**
     * The one check before code makes a network request: null when it may go ahead, otherwise why not.
     * Off refuses; Ask each time asks the owner (and checks again afterwards, in case the sandbox changed
     * while the card was open); On allows.
     */
    suspend fun networkRefusal(request: String): String? = when (val verdict = SandboxPolicy.network(settings())) {
        SandboxVerdict.Allowed -> null
        is SandboxVerdict.Denied -> SandboxPolicy.refusal(verdict)
        is SandboxVerdict.NeedsAsk ->
            if (!ask(verdict.reason, request)) NETWORK_DENIED
            else (SandboxPolicy.network(settings()) as? SandboxVerdict.Denied)?.let(SandboxPolicy::refusal)
    }
}
