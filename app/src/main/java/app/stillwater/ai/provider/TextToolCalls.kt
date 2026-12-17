package app.stillwater.ai.provider

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Reads tool calls that a small model wrote as plain text instead of in its template's call format, so llama.cpp's
 * parser didn't recognise them (#22). Only a reply that is nothing but calls counts: one JSON object or an array of
 * them, optionally inside `<tool_call>…</tool_call>` tags or a ```` ``` ```` fence. Each object needs a string
 * `name` and `arguments` (or `parameters`), or the Chat Completions shape `{"function": {"name", "arguments"}}`.
 * A reply with any prose around the calls is left as text.
 */
internal object TextToolCalls {
    private val tagged = Regex("<tool_call>\\s*(.*?)\\s*</tool_call>", RegexOption.DOT_MATCHES_ALL)
    private val fenced = Regex("^```[a-zA-Z]*\\s*(.*?)\\s*```$", RegexOption.DOT_MATCHES_ALL)

    fun parse(text: String): List<AiToolCall>? {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return null
        val bodies = when {
            tagged.containsMatchIn(trimmed) -> {
                if (tagged.replace(trimmed, "").isNotBlank()) return null
                tagged.findAll(trimmed).map { it.groupValues[1] }.toList()
            }
            else -> listOf(fenced.matchEntire(trimmed)?.groupValues?.get(1) ?: trimmed)
        }
        val calls = mutableListOf<AiToolCall>()
        for (body in bodies) {
            val element = parseJson(body) ?: return null
            val objects = when (element) {
                is JsonObject -> listOf(element)
                is JsonArray -> element.map { it as? JsonObject ?: return null }
                else -> return null
            }
            for (obj in objects) calls += toCall(obj, calls.size) ?: return null
        }
        return calls.takeIf { it.isNotEmpty() }
    }

    private fun toCall(obj: JsonObject, index: Int): AiToolCall? {
        val function = obj["function"] as? JsonObject
        val source = function ?: obj
        val name = (source["name"] as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() } ?: return null
        val arguments = source["arguments"] ?: source["parameters"] ?: return null
        val json = (arguments as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: arguments.toString()
        return AiToolCall("text_call_$index", name, json)
    }

    private fun parseJson(json: String): JsonElement? = try {
        chatJson.parseToJsonElement(json)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * Holds back the start of a streamed reply while it could still be a tool call written as text (it begins with
 * `{`, `[`, `<tool_call>` or a code fence), so a call [TextToolCalls] recovers is never shown as raw JSON. Prose
 * is passed on as soon as it can't be a call; a held reply that turns out not to be one is shown at the end.
 */
internal class LeadingCallHoldback {
    private val held = StringBuilder()
    private var passing = false

    /** The text to show now: empty while holding. */
    fun offer(delta: String): String {
        if (passing) return delta
        held.append(delta)
        val start = held.trimStart()
        if (start.isEmpty() || CALL_STARTS.any { start.startsWith(it) || it.startsWith(start) }) return ""
        passing = true
        return held.toString().also { held.setLength(0) }
    }

    /** Whatever is still held back (the whole reply, if it never turned into prose). */
    fun finish(): String = held.toString().also { held.setLength(0) }

    private companion object {
        val CALL_STARTS = listOf("{", "[", "<tool_call>", "```")
    }
}
