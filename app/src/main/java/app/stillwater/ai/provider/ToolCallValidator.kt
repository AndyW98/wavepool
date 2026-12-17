package app.stillwater.ai.provider

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull

/** What [ToolCallValidator.check] found. */
internal sealed interface ToolCallCheck {
    val call: AiToolCall

    /** [call] has its arguments as a plain JSON object (a double-encoded or blank one is unwrapped). */
    data class Valid(override val call: AiToolCall) : ToolCallCheck

    /** Short, model-readable reasons, e.g. `missing required argument "query"`. */
    data class Invalid(override val call: AiToolCall, val problems: List<String>) : ToolCallCheck
}

/**
 * Checks a tool call from the on-device model against the tool's declared JSON Schema before it reaches the agent
 * (#22): an unknown tool, arguments that aren't a JSON object, a missing required argument, a value of the wrong
 * type or outside its `enum`, too few or too many array items, and (only where the schema says
 * `"additionalProperties": false`) an argument the tool doesn't declare. Nested object schemas are checked the same
 * way. An optional argument sent as `null` is accepted (the tools treat it as left out).
 *
 * The keywords the built-in tools use are covered; others (`minimum`, `format`, `pattern`…) are left to the tool,
 * which still checks its own arguments. A schema that can't be read accepts any object.
 */
internal object ToolCallValidator {
    /** At most this many tool names are listed when the model calls one that doesn't exist. */
    private const val LISTED_TOOLS = 30

    fun check(call: AiToolCall, tools: List<AiToolSpec>): ToolCallCheck {
        val tool = tools.firstOrNull { it.name == call.name }
            ?: return ToolCallCheck.Invalid(call, listOf(unknownTool(call.name, tools)))
        val arguments = parseArguments(call.argumentsJson)
            ?: return ToolCallCheck.Invalid(call, listOf("the arguments aren't a JSON object"))
        val normalised = call.copy(argumentsJson = arguments.toString())
        val schema = readSchema(tool.parametersJsonSchema) ?: return ToolCallCheck.Valid(normalised)
        val problems = mutableListOf<String>()
        checkObject(arguments, schema, "", problems)
        return if (problems.isEmpty()) ToolCallCheck.Valid(normalised) else ToolCallCheck.Invalid(normalised, problems)
    }

    /**
     * A one-line reminder of a tool's arguments for the correction message, e.g.
     * `search_library {"query": string (required), "kind": "VIDEO"|"PDF"|"OTHER"}`.
     */
    fun signature(tool: AiToolSpec): String {
        val schema = readSchema(tool.parametersJsonSchema)
        val properties = schema?.get("properties") as? JsonObject
        val required = required(schema)
        val args = properties.orEmpty().entries.joinToString(", ") { (name, value) ->
            val type = describeType(value as? JsonObject)
            "\"$name\": $type" + if (name in required) " (required)" else ""
        }
        return "${tool.name} {$args}"
    }

    /**
     * The arguments as an object: blank means `{}`, and a JSON string holding an object (a common small-model slip)
     * is unwrapped. Null when they aren't an object.
     */
    internal fun parseArguments(json: String): JsonObject? {
        if (json.isBlank()) return JsonObject(emptyMap())
        val element = parse(json) ?: return null
        if (element is JsonObject) return element
        val inner = (element as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
        return if (inner.isBlank()) JsonObject(emptyMap()) else parse(inner) as? JsonObject
    }

    private fun parse(json: String): JsonElement? = try {
        chatJson.parseToJsonElement(json)
    } catch (_: SerializationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun readSchema(json: String): JsonObject? = runCatching { chatJson.parseToJsonElement(json).jsonObject }.getOrNull()

    private fun unknownTool(name: String, tools: List<AiToolSpec>): String {
        val names = tools.take(LISTED_TOOLS).joinToString(", ") { it.name } + if (tools.size > LISTED_TOOLS) ", …" else ""
        return if (tools.isEmpty()) "there is no tool named \"$name\" (no tools are available)"
        else "there is no tool named \"$name\"; the tools are: $names"
    }

    private fun required(schema: JsonObject?): Set<String> =
        (schema?.get("required") as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }?.toSet().orEmpty()

    private fun checkObject(value: JsonObject, schema: JsonObject, path: String, problems: MutableList<String>) {
        val properties = schema["properties"] as? JsonObject
        val required = required(schema)
        for (name in required) {
            if (value[name] == null || value[name] is JsonNull) problems += "missing required argument \"${path + name}\""
        }
        val strict = (schema["additionalProperties"] as? JsonPrimitive)?.booleanOrNull == false
        for ((name, argument) in value) {
            val property = properties?.get(name) as? JsonObject
            if (property == null) {
                if (strict) {
                    val known = properties?.keys.orEmpty()
                    problems += "unknown argument \"${path + name}\"" +
                        if (known.isEmpty()) " (this tool takes no arguments)" else " (expected: ${known.joinToString(", ")})"
                }
                continue
            }
            if (argument is JsonNull) continue // optional: left out; required: reported above
            checkValue(argument, property, path + name, problems)
        }
    }

    private fun checkValue(value: JsonElement, schema: JsonObject, path: String, problems: MutableList<String>) {
        val types = types(schema)
        if (types.isNotEmpty() && types.none { matches(value, it) }) {
            problems += "\"$path\" must be ${types.joinToString(" or ") { article(it) }}, not ${describe(value)}"
            return
        }
        (schema["enum"] as? JsonArray)?.let { allowed ->
            if (allowed.none { sameValue(it, value) }) {
                problems += "\"$path\" must be one of ${allowed.joinToString(", ")}, not $value"
                return
            }
        }
        when (value) {
            is JsonArray -> {
                (schema["minItems"] as? JsonPrimitive)?.intOrNull?.takeIf { value.size < it }?.let {
                    problems += "\"$path\" needs at least $it item${if (it == 1) "" else "s"}"
                }
                (schema["maxItems"] as? JsonPrimitive)?.intOrNull?.takeIf { value.size > it }?.let {
                    problems += "\"$path\" takes at most $it item${if (it == 1) "" else "s"}"
                }
                val items = schema["items"] as? JsonObject ?: return
                value.forEachIndexed { i, item -> checkValue(item, items, "$path[$i]", problems) }
            }
            is JsonObject -> if (schema["properties"] is JsonObject || schema["required"] is JsonArray) {
                checkObject(value, schema, "$path.", problems)
            }
            else -> Unit
        }
    }

    private fun types(schema: JsonObject): List<String> = when (val type = schema["type"]) {
        is JsonPrimitive -> listOfNotNull(type.contentOrNull)
        is JsonArray -> type.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        else -> emptyList()
    }

    private fun matches(value: JsonElement, type: String): Boolean = when (type) {
        "string" -> value is JsonPrimitive && value.isString
        "integer" -> value is JsonPrimitive && !value.isString &&
            (value.longOrNull != null || value.doubleOrNull?.let { it % 1.0 == 0.0 } == true)
        "number" -> value is JsonPrimitive && !value.isString && value.doubleOrNull != null
        "boolean" -> value is JsonPrimitive && !value.isString && value.booleanOrNull != null
        "array" -> value is JsonArray
        "object" -> value is JsonObject
        "null" -> value is JsonNull
        else -> true // a type this checker doesn't know: leave it to the tool
    }

    private fun sameValue(a: JsonElement, b: JsonElement): Boolean =
        if (a is JsonPrimitive && b is JsonPrimitive && !a.isString && !b.isString && a.doubleOrNull != null) {
            a.doubleOrNull == b.doubleOrNull
        } else a == b

    private fun describe(value: JsonElement): String = when (value) {
        is JsonNull -> "null"
        is JsonArray -> "an array"
        is JsonObject -> "an object"
        is JsonPrimitive -> when {
            value.isString -> "a string"
            value.booleanOrNull != null -> "a boolean"
            else -> "a number"
        }
    }

    private fun article(type: String) = when (type) {
        "integer", "array", "object" -> "an $type"
        "null" -> "null"
        else -> "a $type"
    }

    private fun describeType(schema: JsonObject?): String {
        schema ?: return "any"
        (schema["enum"] as? JsonArray)?.let { return it.joinToString("|") }
        val types = types(schema)
        if (types == listOf("array")) {
            val item = (schema["items"] as? JsonObject)?.let { types(it) }?.singleOrNull() ?: "any"
            return "[$item, …]"
        }
        return types.joinToString("|").ifEmpty { "any" }
    }
}
