package app.stillwater.ai.agent.opencode

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

internal data class OpenCodeEvent(val id: String?, val type: String, val data: JsonObject) {
    companion object {
        val KINDS = setOf(
            "session.text.delta", "session.text.ended", "session.tool.input.started",
            "session.tool.called", "session.tool.progress", "session.tool.success", "session.tool.failed",
            "permission.asked", "permission.replied", "session.execution.failed", "session.idle",
        )

        fun parse(sessionId: String, sseType: String?, encoded: String): OpenCodeEvent? {
            if (encoded.length > 512 * 1024) return null
            val decoded = runCatching { Json.parseToJsonElement(encoded) }.getOrNull()
            val event = when (decoded) {
                is JsonObject -> decoded
                is JsonPrimitive -> decoded.contentOrNull?.let {
                    runCatching { Json.parseToJsonElement(it) as? JsonObject }.getOrNull()
                }
                else -> null
            } ?: return null
            val type = event.string("type") ?: sseType ?: return null
            if (type !in KINDS || (sseType != null && sseType != "message" && sseType != type)) return null
            val payload = event["data"] as? JsonObject ?: return null
            if (payload.string("sessionID") != sessionId) return null
            return OpenCodeEvent(event.string("id"), type, payload)
        }

        private fun JsonObject.string(key: String): String? =
            (get(key) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull
    }
}
