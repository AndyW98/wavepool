package app.stillwater.ai.provider

import app.stillwater.ai.data.AiRole
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable
import java.io.IOException

class AiMessage(
    val role: AiRole,
    val text: String,
    /** JPEG bytes. */
    val images: List<ByteArray> = emptyList(),
    val toolCalls: List<AiToolCall> = emptyList(),
    val toolCallId: String? = null,
)

@Serializable
data class AiToolCall(val id: String, val name: String, val argumentsJson: String)

data class AiModel(val id: String, val name: String = id)

data class AiToolSpec(val name: String, val description: String, val parametersJsonSchema: String)

class AiRequest(val model: String, val messages: List<AiMessage>, val tools: List<AiToolSpec> = emptyList())

sealed interface AiEvent {
    data class Text(val delta: String) : AiEvent
    data class InputUsage(val tokens: Long) : AiEvent
    data class ToolCalls(val calls: List<AiToolCall>) : AiEvent
    /** The provider cut the request to fit the model's context (on-device chat, #23); sent before the reply. */
    data class Fitted(val cut: ContextCut) : AiEvent
    data object Done : AiEvent
    /** [retryable]: a temporary problem (the provider is busy, rate-limited or unreachable) worth trying again. */
    data class Failed(val message: String, val retryable: Boolean = false) : AiEvent
}

/** A failure with a message that is safe to show the user. */
class AiProviderException(message: String) : IOException(message)

interface AiProvider {
    /**
     * True only for a provider whose requests never leave the phone (the on-device model). An on-device-only
     * sandbox (#24) refuses every other provider, so the default is false: a new provider fails closed.
     */
    val onDevice: Boolean get() = false

    fun allowsTool(name: String): Boolean = true

    /** Model ids the server offers; throws [AiProviderException]. */
    suspend fun listModels(): List<String>

    /** Display names are optional in OpenAI-compatible catalogs. */
    suspend fun modelCatalog(): List<AiModel> = listModels().map { AiModel(it) }

    /** Streams the reply. Always ends with [AiEvent.Done] or [AiEvent.Failed]. */
    fun chat(request: AiRequest): Flow<AiEvent>
}
