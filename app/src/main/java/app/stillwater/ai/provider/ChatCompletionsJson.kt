package app.stillwater.ai.provider

import app.stillwater.ai.data.AiRole
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.Base64

internal val chatJson = Json { ignoreUnknownKeys = true }

internal fun AiRequest.toJson(): String = buildJsonObject {
    put("model", model)
    put("stream", true)
    put("messages", buildJsonArray { messages.forEach { add(it.toJson()) } })
    if (tools.isNotEmpty()) put("tools", tools.toToolsJson())
}.toString()

/** The Chat Completions `tools` array. */
internal fun List<AiToolSpec>.toToolsJson(): JsonArray = buildJsonArray {
    forEach { t ->
        add(buildJsonObject {
            put("type", "function")
            put("function", buildJsonObject {
                put("name", t.name)
                put("description", t.description)
                put("parameters", chatJson.parseToJsonElement(t.parametersJsonSchema))
            })
        })
    }
}

private fun AiMessage.toJson(): JsonObject = buildJsonObject {
    put("role", role.name.lowercase())
    when {
        images.isNotEmpty() -> put("content", buildJsonArray {
            if (text.isNotEmpty()) add(buildJsonObject { put("type", "text"); put("text", text) })
            images.forEach { img ->
                add(buildJsonObject {
                    put("type", "image_url")
                    put("image_url", buildJsonObject {
                        put("url", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(img))
                    })
                })
            }
        })
        role == AiRole.ASSISTANT && text.isEmpty() && toolCalls.isNotEmpty() -> put("content", JsonNull)
        else -> put("content", text)
    }
    if (toolCalls.isNotEmpty()) {
        put("tool_calls", buildJsonArray {
            toolCalls.forEach { c ->
                add(buildJsonObject {
                    put("id", c.id)
                    put("type", "function")
                    put("function", buildJsonObject { put("name", c.name); put("arguments", c.argumentsJson) })
                })
            }
        })
    }
    toolCallId?.let { put("tool_call_id", it) }
}

internal fun parseModelCatalog(body: String): List<AiModel> =
    chatJson.parseToJsonElement(body).jsonObject["data"]?.jsonArray
        ?.mapNotNull { entry ->
            val row = entry as? JsonObject ?: return@mapNotNull null
            val id = (row["id"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank)
                ?: return@mapNotNull null
            val name = (row["name"] as? JsonPrimitive)?.contentOrNull?.takeIf(String::isNotBlank) ?: id
            AiModel(id, name)
        }
        .orEmpty()

/** Accumulates the tool calls streamed across chunks. */
internal class ToolCallAssembler {
    private class Slot(var id: String? = null, var name: String = "", val args: StringBuilder = StringBuilder())

    private val slots = linkedMapOf<Int, Slot>()

    fun add(delta: JsonObject) {
        val id = delta["id"]?.jsonPrimitive?.contentOrNull
        val index = delta["index"]?.jsonPrimitive?.intOrNull
        val key = when {
            id != null && slots.entries.any { it.value.id == id } -> slots.entries.first { it.value.id == id }.key
            index != null -> index
            id != null -> (slots.keys.maxOrNull() ?: -1) + 1 // a new call announced without an index
            else -> 0 // a continuation without index or id belongs to the first tool call
        }
        val slot = slots.getOrPut(key) { Slot() }
        if (id != null) slot.id = id
        val fn = delta["function"] as? JsonObject ?: return
        fn["name"]?.jsonPrimitive?.contentOrNull?.let { fragment ->
            slot.name = if (fragment.startsWith(slot.name)) fragment else slot.name + fragment
        }
        fn["arguments"]?.jsonPrimitive?.contentOrNull?.let { slot.args.append(it) }
    }

    fun build(): List<AiToolCall> = slots.toSortedMap().values.filter { it.name.isNotEmpty() }
        .mapIndexed { i, s -> AiToolCall(s.id ?: "call_$i", s.name, s.args.toString().ifBlank { "{}" }) }
}

internal class Chunk(
    val text: String?, val toolDeltas: List<JsonObject>, val hasError: Boolean = false, val inputTokens: Long? = null,
)

internal fun parseChunk(data: String): Chunk {
    val root = chatJson.parseToJsonElement(data).jsonObject
    val err = root["error"]
    if (err != null && err !is JsonNull) return Chunk(null, emptyList(), hasError = true)
    val inputTokens = ((root["usage"] as? JsonObject)?.get("prompt_tokens") as? JsonPrimitive)
        ?.contentOrNull?.toLongOrNull()?.takeIf { it >= 0 }
    val delta = (root["choices"] as? JsonArray)?.firstOrNull()?.jsonObject?.get("delta") as? JsonObject
        ?: return Chunk(null, emptyList(), inputTokens = inputTokens)
    val text = (delta["content"] as? JsonPrimitive)?.contentOrNull
    val tools = (delta["tool_calls"] as? JsonArray)?.mapNotNull { it as? JsonObject }.orEmpty()
    return Chunk(text, tools, inputTokens = inputTokens)
}
