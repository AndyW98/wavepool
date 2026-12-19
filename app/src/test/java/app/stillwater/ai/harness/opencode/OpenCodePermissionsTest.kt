package app.stillwater.ai.harness.opencode

import app.stillwater.ai.harness.HostConstraint
import app.stillwater.ai.harness.opencode.OpenCodePermissions.Action
import app.stillwater.ai.harness.opencode.OpenCodePermissions.Rule
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenCodePermissionsTest {
    /** The `build` agent's rules recorded from OpenCode 1.19.6 with a config close to [OpenCodePermissions.RECOMMENDED_JSON]. */
    private val recorded = OpenCodePermissions.parseAgentRules(Json.parseToJsonElement(OpenCodeFixtures.text("agents.json")))!!

    @Test fun `the recorded rules are OpenCode's defaults followed by the config in file order`() {
        assertEquals(Rule("*", "*", Action.ALLOW), recorded.first())
        val configKeys = listOf("*", "read", "glob", "grep", "list", "todowrite", "bash", "task", "external_directory", "webfetch", "websearch")
        assertEquals(configKeys, recorded.takeLast(configKeys.size).map { it.action })
        assertEquals(OpenCodeFixtures.defaults, recorded.dropLast(configKeys.size))
    }

    @Test fun `the recorded rules enforce everything but on-device models`() {
        assertEquals(emptyList<String>(), OpenCodePermissions.boundaryProblems(recorded))
        assertEquals(
            setOf(HostConstraint.TOOL_APPROVAL_ROUTING, HostConstraint.FILE_BOUNDARY, HostConstraint.NETWORK_DENIAL, HostConstraint.NETWORK_APPROVAL),
            OpenCodePermissions.enforced(recorded),
        )
    }

    @Test fun `the recommended config enforces the same`() {
        val rules = OpenCodeFixtures.rules(OpenCodePermissions.RECOMMENDED_JSON)
        assertEquals(OpenCodePermissions.enforced(recorded), OpenCodePermissions.enforced(rules))
        assertEquals(Action.ALLOW, OpenCodePermissions.effective(rules, "read"))
        assertEquals(Action.ASK, OpenCodePermissions.effective(rules, "edit"))
    }

    @Test fun `the last matching rule wins, as in OpenCode`() {
        // Checked on OpenCode 1.19.6: with "*" last, read asked for permission; with "*" first, it didn't.
        assertEquals(Action.ASK, OpenCodePermissions.effective(OpenCodeFixtures.rules("""{"permission":{"read":"allow","*":"ask"}}"""), "read"))
        assertEquals(Action.ALLOW, OpenCodePermissions.effective(OpenCodeFixtures.rules("""{"permission":{"*":"ask","read":"allow"}}"""), "read"))
    }

    @Test fun `a catch-all after the specific rules loosens them`() {
        val loose = OpenCodeFixtures.rules("""{"permission":{"bash":"deny","external_directory":"deny","task":"deny","*":"ask"}}""")
        assertEquals(Action.ASK, OpenCodePermissions.effective(loose, "bash"))
        assertTrue(OpenCodePermissions.enforced(loose).isEmpty())
    }

    @Test fun `allowing bash removes every guarantee`() {
        val shell = OpenCodeFixtures.rules(OpenCodePermissions.RECOMMENDED_JSON.replace("\"bash\": \"deny\"", "\"bash\": \"ask\""))
        assertTrue(OpenCodePermissions.enforced(shell).isEmpty())
        assertTrue(OpenCodePermissions.boundaryProblems(shell).any { "bash" in it })
    }

    @Test fun `a later rule for some commands loosens the tool`() {
        val patterned = OpenCodePermissions.RECOMMENDED_JSON.replace("\"bash\": \"deny\"", "\"bash\": {\"*\": \"deny\", \"git status\": \"allow\"}")
        val rules = OpenCodeFixtures.rules(patterned)
        assertEquals(Action.ALLOW, OpenCodePermissions.effective(rules, "bash"))
        assertTrue(OpenCodePermissions.enforced(rules).isEmpty())
        // An earlier exception is overridden by a later rule for every resource.
        val overridden = rules + Rule("bash", "*", Action.DENY)
        assertEquals(Action.DENY, OpenCodePermissions.effective(overridden, "bash"))
    }

    @Test fun `OpenCode's defaults alone enforce nothing`() {
        assertTrue(OpenCodePermissions.enforced(OpenCodeFixtures.defaults).isEmpty())
        assertTrue(OpenCodePermissions.enforced(null).isEmpty())
        assertTrue(OpenCodePermissions.boundaryProblems(null).isNotEmpty())
    }

    @Test fun `fetches that ask keep approval but not denial`() {
        val asking = OpenCodeFixtures.rules(OpenCodePermissions.RECOMMENDED_JSON.replace("\"webfetch\": \"deny\"", "\"webfetch\": \"ask\""))
        val enforced = OpenCodePermissions.enforced(asking)
        assertTrue(HostConstraint.NETWORK_APPROVAL in enforced)
        assertTrue(HostConstraint.NETWORK_DENIAL !in enforced)
    }

    @Test fun `allowing edits without asking is refused`() {
        val edits = OpenCodeFixtures.rules(OpenCodePermissions.RECOMMENDED_JSON.replace("\"edit\": \"ask\"", "\"edit\": \"allow\""))
        assertTrue(OpenCodePermissions.enforced(edits).isEmpty())
    }

    @Test fun `an unknown agent or answer has no rules`() {
        assertNull(OpenCodePermissions.parseAgentRules(Json.parseToJsonElement(OpenCodeFixtures.text("agents.json")), agent = "plan"))
        assertNull(OpenCodePermissions.parseAgentRules(JsonPrimitive("nope")))
    }
}

/** Builds `GET /api/agent` rules the way OpenCode 1.19.6 does: its defaults, then each config key in file order. */
object OpenCodeFixtures {
    fun text(name: String) = OpenCodeFixtures::class.java.getResource("/opencode/$name")!!.readText()

    val defaults: List<Rule> = OpenCodePermissions.parseAgentRules(Json.parseToJsonElement(text("agents.json")))!!.let { it.take(it.size - 11) }

    fun rules(config: String): List<Rule> {
        val permission = (Json.parseToJsonElement(config) as JsonObject)["permission"] as JsonObject
        return defaults + permission.flatMap { (tool, value) ->
            when (value) {
                is JsonPrimitive -> listOf(Rule(tool, "*", effect(value.content)))
                is JsonObject -> value.map { (resource, v) -> Rule(tool, resource, effect((v as JsonPrimitive).content)) }
                else -> emptyList()
            }
        }
    }

    fun agentsAnswer(rules: List<Rule>): String = """{"data":[{"id":"build","permissions":[${
        rules.joinToString(",") { """{"action":"${it.action}","resource":"${it.resource}","effect":"${it.effect.name.lowercase()}"}""" }
    }]}]}"""

    private fun effect(value: String) = Action.valueOf(value.uppercase())
}
