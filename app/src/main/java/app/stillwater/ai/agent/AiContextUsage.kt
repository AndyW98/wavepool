package app.stillwater.ai.agent

import app.stillwater.ai.data.AiMessageEntity

/** What the text estimate counts, split by where the text comes from (#160). All values are rough text-token estimates. */
internal data class ContextBreakdown(val messages: Long, val instructions: Long, val draft: Long) {
    val total: Long get() = messages + instructions + draft
}

private fun estimateText(text: String) = (text.length.toLong() + 3) / 4 + 4

/** A rough text-only estimate, split into the parts that are measured. Tokenizers, tool schemas and vision costs vary by model. */
internal fun estimateContextBreakdown(
    messages: List<AiMessageEntity>,
    draft: String,
    customInstructions: String,
    chatInstructions: String?,
): ContextBreakdown {
    val transcript = messages.filterNot { it.toolCallJson in ChatSession.STOPPED_MARKERS }.sumOf {
        estimateText(it.content) + (it.toolCallJson?.takeIf { details -> details.startsWith('{') }?.let(::estimateText) ?: 0)
    }
    return ContextBreakdown(
        messages = transcript,
        instructions = listOfNotNull(customInstructions, chatInstructions).filter(String::isNotBlank).sumOf(::estimateText),
        draft = if (draft.isNotBlank()) estimateText(draft) else 0,
    )
}

/** A rough text-only estimate. Tokenizers, tool schemas and vision costs vary by model. */
internal fun estimateContextTokens(
    messages: List<AiMessageEntity>,
    draft: String,
    customInstructions: String,
    chatInstructions: String?,
): Long = estimateContextBreakdown(messages, draft, customInstructions, chatInstructions).total
