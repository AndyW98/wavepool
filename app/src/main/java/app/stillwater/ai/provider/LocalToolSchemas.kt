package app.stillwater.ai.provider

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject

/**
 * Above this estimate the on-device model gets compact tools: a quarter of its [LOCAL_CONTEXT_TOKENS] context, so a
 * few full schemas (such as library search alone) go as they are while a sandbox's whole tool set is shrunk. It is
 * the switch point, not a cap: compact tools may still take more (every built-in tool compact is about 1,600).
 */
internal const val LOCAL_TOOL_BUDGET_TOKENS = LOCAL_CONTEXT_TOKENS / 4

/** Longest one-line description a compact tool keeps. */
internal const val COMPACT_DESCRIPTION_CHARS = 80

/**
 * Fits the tools a chat's sandbox allows into the on-device model's small context (#21). Each tool keeps its name;
 * when the full schemas would take more than [budgetTokens], every tool is sent in its compact form ([compact]),
 * which is about 30 % smaller.
 * Nothing is dropped: which tools are offered is the sandbox's decision, not the context's.
 *
 * Kotlin has no tokenizer for the model, so sizes are [estimateTokens] of the Chat Completions JSON llama.cpp
 * receives; the model's template adds its own wrapping on top. The real prompt size is reported by the engine
 * ([AiEvent.InputUsage]) and shown in the chat's context meter.
 */
internal object LocalToolSchemas {
    fun fit(tools: List<AiToolSpec>, budgetTokens: Int = LOCAL_TOOL_BUDGET_TOKENS): List<AiToolSpec> =
        if (tools.isEmpty() || estimateTokens(tools) <= budgetTokens) tools else tools.map(::compact)

    /** Estimated tokens of [tools] as the `tools` JSON array. */
    fun estimateTokens(tools: List<AiToolSpec>): Int =
        if (tools.isEmpty()) 0 else estimateTokens(tools.toToolsJson().toString())

    /** One token per four characters, rounded up: the usual rough figure for English and JSON. */
    fun estimateTokens(text: String): Int = (text.length + 3) / 4

    /**
     * The tool's name, the first sentence of its description (at most [COMPACT_DESCRIPTION_CHARS]) and its
     * parameters' names, types, enum values and which are required. Parameter descriptions, limits and nested
     * object shapes are left out; an unreadable schema becomes an empty object schema.
     */
    fun compact(tool: AiToolSpec): AiToolSpec =
        AiToolSpec(tool.name, oneLine(tool.description), compactSchema(tool.parametersJsonSchema).toString())

    internal fun oneLine(description: String): String {
        val flat = description.replace(Regex("\\s+"), " ").trim()
        val end = Regex("[.!?](?=\\s|$)").find(flat)?.range?.last
        val sentence = if (end != null) flat.substring(0, end + 1) else flat
        if (sentence.length <= COMPACT_DESCRIPTION_CHARS) return sentence
        val cut = sentence.lastIndexOf(' ', COMPACT_DESCRIPTION_CHARS - 1).takeIf { it > 0 } ?: (COMPACT_DESCRIPTION_CHARS - 1)
        return sentence.substring(0, cut).trimEnd(',', ';', ':', ' ') + "…"
    }

    private fun compactSchema(json: String): JsonObject {
        val schema = runCatching { chatJson.parseToJsonElement(json).jsonObject }.getOrNull()
        val properties = schema?.get("properties") as? JsonObject
        return buildJsonObject {
            put("type", JsonPrimitive("object"))
            put("properties", JsonObject(properties.orEmpty().mapValues { (_, value) -> compactProperty(value as? JsonObject) }))
            (schema?.get("required") as? JsonArray)?.takeIf { it.isNotEmpty() }?.let { put("required", it) }
        }
    }

    private fun compactProperty(property: JsonObject?): JsonObject = buildJsonObject {
        property ?: return@buildJsonObject
        property["type"]?.let { put("type", it) }
        property["enum"]?.let { put("enum", it) }
        (property["items"] as? JsonObject)?.get("type")?.let { put("items", buildJsonObject { put("type", it) }) }
    }
}
