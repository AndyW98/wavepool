package app.stillwater.ai.plugins

import android.content.Context
import app.stillwater.ai.actions.AiAction
import app.stillwater.ai.actions.AiActionSequence
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.UUID

@Serializable
internal data class PluginStep(val action: String, val arguments: JsonObject)

@Serializable
internal data class AssistantPlugin(
    val id: String,
    val name: String,
    val description: String,
    val steps: List<PluginStep>,
    val python: String? = null,
    val enabled: Boolean = false,
) {
    val permissions: List<String> get() = (steps.map { it.action } + listOfNotNull("run_python".takeIf { python != null })).distinct()
}

internal class AssistantPlugins(context: Context) {
    private val prefs = context.getSharedPreferences("assistant_plugins", Context.MODE_PRIVATE)
    private val _plugins = MutableStateFlow(prefs.getString("plugins", null)?.let {
        runCatching { Json.decodeFromString<List<AssistantPlugin>>(it) }.getOrNull()
    }.orEmpty())
    val plugins = _plugins.asStateFlow()

    @Synchronized
    private fun update(change: (List<AssistantPlugin>) -> List<AssistantPlugin>): Boolean {
        val updated = change(_plugins.value)
        if (!prefs.edit().putString("plugins", Json.encodeToString(updated)).commit()) return false
        _plugins.value = updated
        return true
    }

    fun clear() = update { emptyList() }
    suspend fun enable(id: String, enabled: Boolean) = withContext(Dispatchers.IO) {
        update { plugins -> plugins.map { if (it.id == id) it.copy(enabled = enabled) else it } }
    }
    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        update { plugins -> plugins.filterNot { it.id == id } }
    }

    @Serializable
    private data class Proposal(
        val name: String, val description: String, val steps: List<PluginStep> = emptyList(), val python: String? = null,
    )

    val proposalAction = object : AiAction {
        override val id = "create_plugin"
        override val description = "Create a disabled plugin for the user to review in Settings. Use static built-in action steps, offline Python, or both."
        override val readOnly = false
        override val parametersJsonSchema = """
            {"type":"object","properties":{"name":{"type":"string"},"description":{"type":"string"},"steps":{"type":"array","items":{"type":"object","properties":{"action":{"type":"string","enum":["search_library","open_library_file","list_sandbox_files","read_sandbox_file","write_sandbox_file","delete_sandbox_file","make_sandbox_folder","move_sandbox_file","run_python"]},"arguments":{"type":"object"}},"required":["action","arguments"]}},"python":{"type":"string"}},"required":["name","description"],"additionalProperties":false}
        """.trimIndent()

        override suspend fun run(argumentsJson: String): String = withContext(Dispatchers.IO) {
            require(argumentsJson.length <= 24_000)
            val draft = Json.decodeFromString<Proposal>(argumentsJson)
            require(draft.name.isNotBlank() && draft.name.length <= 60)
            require(draft.description.isNotBlank() && draft.description.length <= 400)
            require(draft.steps.size <= 12 && draft.steps.all { it.action in permitted })
            require(draft.python == null || draft.python.isNotBlank() && draft.python.encodeToByteArray().size <= 16_384)
            require(draft.steps.isNotEmpty() || draft.python != null)
            val plugin = AssistantPlugin(
                "plugin_" + UUID.randomUUID().toString().replace("-", ""),
                draft.name.trim(), draft.description.trim(), draft.steps, draft.python,
            )
            val saved = update { stored ->
                require(stored.size < 20)
                stored + plugin
            }
            if (saved) "Created ${plugin.name} for review in Settings → AI → Plugins." else "Couldn't save the plugin."
        }
    }

    /** Every enabled plugin. Whether a chat is offered one is up to its sandbox: each step goes through `SandboxPolicy`. */
    fun enabledActions(): List<AiAction> = plugins.value.filter { it.enabled }.map(::PluginAction)

    private class PluginAction(private val plugin: AssistantPlugin) : AiActionSequence {
        override val id = plugin.id
        override val description = "${plugin.name}: ${plugin.description}"
        override val parametersJsonSchema = """{"type":"object","additionalProperties":false}"""
        override val readOnly = false
        override suspend fun run(argumentsJson: String): String = error("Plugin steps require the agent approval policy.")

        override fun steps(): List<Pair<String, String>> = buildList {
            plugin.steps.forEach { add(it.action to it.arguments.toString()) }
            plugin.python?.let { source -> add("run_python" to buildJsonObject { put("code", source) }.toString()) }
        }
    }

    private companion object {
        val sandboxActions = setOf(
            "list_sandbox_files", "read_sandbox_file", "write_sandbox_file", "delete_sandbox_file", "make_sandbox_folder",
            "move_sandbox_file", "run_python",
        )
        val permitted = sandboxActions + setOf("search_library", "open_library_file")
    }
}
