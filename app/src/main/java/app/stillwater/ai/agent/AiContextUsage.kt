package app.stillwater.ai.agent

import app.stillwater.ai.data.AiMessageEntity

/** A rough text-only estimate. Tokenizers, tool schemas and vision costs vary by model. */
internal fun estimateContextTokens(
    messages: List<AiMessageEntity>,
    draft: String,
    customInstructions: String,
    chatInstructions: String?,
): Long {
    fun estimate(text: String) = (text.length.toLong() + 3) / 4 + 4
    val transcript = messages.filterNot { it.toolCallJson in ChatSession.STOPPED_MARKERS }.sumOf {
        estimate(it.content) + (it.toolCallJson?.takeIf { details -> details.startsWith('{') }?.let(::estimate) ?: 0)
    }
    return transcript + listOfNotNull(draft, customInstructions, chatInstructions)
        .filter(String::isNotBlank).sumOf(::estimate)
}
