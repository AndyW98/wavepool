package app.stillwater.ai.harness.opencode

import app.stillwater.ai.harness.HostConstraint
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Reads the permission rules OpenCode's `build` agent actually uses (`GET /api/agent`, checked against OpenCode
 * 1.19.6) and says which [HostConstraint]s they enforce. Wave Pool never trusts a host's say-so: it reads the rules for
 * the sandbox folder before every session and refuses to start when they are weaker than the sandbox needs.
 *
 * What was checked on a real server:
 * - `/api/agent` lists an agent's rules in the order OpenCode evaluates them: OpenCode's defaults, then the owner's
 *   config. For a tool call, the **last** rule matching both the tool and its resource (a path, a command) wins.
 *   `GET /config` can't be used for this: it returns the config's keys reordered.
 * - A tool whose rule is `deny` is removed from the model's tool list ("Unknown tool").
 * - `external_directory: deny` stops file tools outside the session's folder, but the `bash` tool runs with the host
 *   user's full filesystem, process and network rights (OpenCode says its path scan is "advisory only"), so a host
 *   that allows `bash` can't keep files inside the sandbox or block the network.
 */
object OpenCodePermissions {
    enum class Action { DENY, ASK, ALLOW } // from strict to permissive

    /** One rule: [action] is a tool name or `*` pattern, [resource] a path or command pattern. */
    data class Rule(val action: String, val resource: String, val effect: Action)

    /** The agent Wave Pool's sessions use: OpenCode's default agent, which runs tools. */
    const val AGENT = "build"

    /** Tools OpenCode may run without asking: they read the session's folder or OpenCode's own task list. */
    val READ_ONLY_TOOLS = setOf("read", "glob", "grep", "list", "lsp", "todowrite", "todoread")

    /**
     * The `permission` block Wave Pool asks the owner to put in the host's OpenCode config (network off). OpenCode
     * applies the keys in order and the last match wins, so `"*"` comes first.
     */
    val RECOMMENDED_JSON = """
        {
          "permission": {
            "*": "ask",
            "read": "allow", "glob": "allow", "grep": "allow", "list": "allow", "lsp": "allow", "todowrite": "allow",
            "edit": "ask",
            "bash": "deny",
            "task": "deny",
            "question": "deny",
            "external_directory": "deny",
            "webfetch": "deny",
            "websearch": "deny"
          }
        }
    """.trimIndent()

    /** The rules of [agent] in a `GET /api/agent` answer; null when the agent isn't there. */
    fun parseAgentRules(answer: JsonElement, agent: String = AGENT): List<Rule>? {
        val agents = (answer as? JsonObject)?.get("data") as? JsonArray ?: return null
        val entry = agents.firstOrNull { (it as? JsonObject)?.string("id") == agent } as? JsonObject ?: return null
        val rules = entry["permissions"] as? JsonArray ?: return null
        return rules.mapNotNull { element ->
            val row = element as? JsonObject ?: return@mapNotNull null
            val effect = when (row.string("effect")) {
                "allow" -> Action.ALLOW
                "ask" -> Action.ASK
                "deny" -> Action.DENY
                else -> Action.ALLOW // an effect we don't know can't be trusted to restrict anything
            }
            Rule(row.string("action") ?: return@mapNotNull null, row.string("resource") ?: "*", effect)
        }
    }

    /**
     * The most permissive outcome [rules] allow for [tool] on any resource. The last rule for every resource of the
     * tool decides the baseline; a later rule for some resources can only change those, so it counts too. With no
     * matching rule OpenCode allows.
     */
    fun effective(rules: List<Rule>?, tool: String): Action {
        if (rules == null) return Action.ALLOW
        val matching = rules.withIndex().filter { matches(it.value.action, tool) }
        val baseline = matching.lastOrNull { it.value.resource == "*" } ?: return Action.ALLOW
        return matching.filter { it.index >= baseline.index }.maxOf { it.value.effect }
    }

    /** What [rules] enforce; empty unless every tool that changes anything has to ask Wave Pool first. */
    fun enforced(rules: List<Rule>?): Set<HostConstraint> {
        if (boundaryProblems(rules).isNotEmpty()) return emptySet()
        return buildSet {
            add(HostConstraint.TOOL_APPROVAL_ROUTING)
            add(HostConstraint.FILE_BOUNDARY)
            val fetch = effective(rules, "webfetch")
            val search = effective(rules, "websearch")
            if (fetch == Action.DENY && search == Action.DENY) add(HostConstraint.NETWORK_DENIAL)
            if (fetch != Action.ALLOW && search != Action.ALLOW) add(HostConstraint.NETWORK_APPROVAL)
        }
    }

    /** Why [rules] can't route approvals or keep files in the sandbox; empty when they can. Shown to the owner. */
    fun boundaryProblems(rules: List<Rule>?): List<String> = buildList {
        if (rules == null) {
            add("OpenCode didn't report the $AGENT agent's permissions")
            return@buildList
        }
        if (effective(rules, "bash") != Action.DENY) add("bash must be \"deny\" (its commands run with the host user's full rights)")
        if (effective(rules, "external_directory") != Action.DENY) add("external_directory must be \"deny\"")
        if (effective(rules, "task") != Action.DENY) add("task must be \"deny\" (subagent approvals aren't routed to Wave Pool yet)")
        for (tool in listOf("edit", "webfetch", "websearch", "skill", "doom_loop")) {
            if (effective(rules, tool) == Action.ALLOW) add("$tool must be \"ask\" or \"deny\"")
        }
        // Tools OpenCode or a plugin adds later only match the catch-all.
        if (effective(rules, UNKNOWN_TOOL) == Action.ALLOW) add("\"*\" must be \"ask\" or \"deny\" and come first")
    }

    private const val UNKNOWN_TOOL = "\u0000wavepool-unknown-tool"

    private fun matches(pattern: String, tool: String): Boolean {
        if (!pattern.contains('*')) return pattern == tool
        val regex = pattern.split('*').joinToString(".*") { Regex.escape(it) }
        return Regex(regex, RegexOption.DOT_MATCHES_ALL).matches(tool)
    }

    private fun JsonObject.string(key: String): String? = (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content
}
