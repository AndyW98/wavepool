package app.stillwater.ai.hosts

/** #80: where a thread's host or harness came from. */
enum class EnvironmentSource {
    /** The chat thread chose it. */
    THREAD,

    /** The chat's sandbox's default. */
    SANDBOX,

    /** Neither chose: the app's default (this phone, the Wave Pool assistant). */
    APP,
}

/**
 * #80: the host and harness one chat thread runs with, after inheritance: the thread's own choice, else its sandbox's
 * default, else the app's ([ExecutionHosts.THIS_DEVICE_ID], [AgentHarness.DEFAULT]). Built by [resolve]; read again
 * before every reply, like the sandbox's settings.
 */
data class ThreadEnvironment(
    val hostId: String,
    /** Null when no host has [hostId] (it was deleted after the chat was read). */
    val host: ExecutionHostEntity?,
    val hostSource: EnvironmentSource,
    val harnessId: String,
    /** Null when this version doesn't know [harnessId]. */
    val harness: AgentHarness?,
    val harnessSource: EnvironmentSource,
) {
    /**
     * Why the thread can't reply here, or null when it can. Only the Wave Pool assistant on this phone runs today;
     * anything else fails closed, never falls back to a host or harness the owner didn't pick.
     */
    val refusal: String?
        get() = when {
            host == null -> MISSING_HOST
            host.hostKind != HostKind.THIS_DEVICE -> "${host.name} can't run chats in this version of Wave Pool. $PICK_ANOTHER"
            harness == null -> UNKNOWN_HARNESS
            harness != AgentHarness.WAVE_POOL -> "${harness.label} isn't available in this version of Wave Pool. $PICK_ANOTHER"
            else -> null
        }

    val runnable: Boolean get() = refusal == null

    /** One line for the chat, e.g. "This phone · Wave Pool assistant". */
    val summary: String
        get() = "${host?.name ?: "Missing host"} · ${harness?.label ?: "Unknown harness"}"

    companion object {
        private const val PICK_ANOTHER = "Pick another in the chat's Runs on menu."
        const val MISSING_HOST = "The host this chat runs on no longer exists. $PICK_ANOTHER"
        const val UNKNOWN_HARNESS = "This chat's harness isn't available in this version of Wave Pool. $PICK_ANOTHER"

        /**
         * Inherits per field: the thread's [threadHostId]/[threadHarness] win, then the sandbox's
         * [sandboxHostId]/[sandboxHarness], then the app's defaults. [hostById] looks a host up; ids that no longer
         * exist give a null [host] (and a [refusal]), never another host.
         */
        fun resolve(
            threadHostId: String?,
            threadHarness: String?,
            sandboxHostId: String?,
            sandboxHarness: String?,
            hostById: (String) -> ExecutionHostEntity?,
        ): ThreadEnvironment {
            val (hostId, hostSource) = pick(threadHostId, sandboxHostId, ExecutionHosts.THIS_DEVICE_ID)
            val (harnessId, harnessSource) = pick(threadHarness, sandboxHarness, AgentHarness.DEFAULT.id)
            return ThreadEnvironment(
                hostId, hostById(hostId), hostSource,
                harnessId, AgentHarness.fromId(harnessId), harnessSource,
            )
        }

        private fun pick(thread: String?, sandbox: String?, app: String): Pair<String, EnvironmentSource> = when {
            thread != null -> thread to EnvironmentSource.THREAD
            sandbox != null -> sandbox to EnvironmentSource.SANDBOX
            else -> app to EnvironmentSource.APP
        }
    }
}
