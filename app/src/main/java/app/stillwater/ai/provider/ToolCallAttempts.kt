package app.stillwater.ai.provider

import app.stillwater.ai.data.AiRole

/** Corrections the on-device model gets after an invalid tool call before its call is dropped (#22). */
internal const val LOCAL_TOOL_RETRIES = 2

/**
 * One on-device reply with checked tool calls (#22). Small models often call a tool that wasn't offered, leave out a
 * required argument, send the wrong type or write the call as plain text. Each reply's calls are recovered from text
 * when the template's parser missed them ([TextToolCalls]), then checked with [ToolCallValidator]. An invalid call is
 * never passed on: the model gets a short correction (what was wrong and each tool's expected arguments) and tries
 * again, at most [retries] times. After that the valid calls go on and the invalid ones are dropped with a note.
 *
 * Only the first try streams its text; a retry's text is held and shown once, at the end, and only when nothing was
 * shown yet or the retry answered without a tool. Pure and blocking: [generate] is the engine's reply, so tests (and
 * [ToolCallBenchmark]) drive it with fakes.
 */
internal class ToolCallAttempts(private val retries: Int = LOCAL_TOOL_RETRIES) {
    /** How a reply went, for [ToolCallBenchmark]. */
    data class Outcome(
        /** Replies generated: 1 + retries used. */
        val attempts: Int,
        /** The calls passed on (all valid). */
        val calls: List<AiToolCall>,
        /** Problems found, one list per invalid try. */
        val problems: List<List<String>>,
        /** A passed-on call was read from the model's text rather than the template's call format. */
        val recoveredFromText: Boolean,
        /** Invalid calls were left after the last retry and dropped. */
        val gaveUp: Boolean,
    )

    /**
     * @param request what the engine gets (its tools may be compact, see [LocalToolSchemas]).
     * @param tools the tools as offered, with their full schemas, to check calls against.
     * @param stopped true once the reply was stopped or cancelled: no more retries.
     */
    fun run(
        request: AiRequest,
        tools: List<AiToolSpec>,
        generate: (AiRequest, (AiEvent) -> Unit) -> Unit,
        emit: (AiEvent) -> Unit,
        stopped: () -> Boolean = { false },
    ): Outcome {
        var current = request
        var shownText = false
        val problems = mutableListOf<List<String>>()
        var attempt = 0
        while (true) {
            val streaming = attempt == 0
            val holdback = LeadingCallHoldback()
            val text = StringBuilder()
            val shown = { delta: String ->
                if (delta.isNotEmpty()) {
                    text.append(delta)
                    if (streaming) {
                        shownText = true
                        emit(AiEvent.Text(delta))
                    }
                }
            }
            val parsed = mutableListOf<AiToolCall>()
            generate(current) { event ->
                when (event) {
                    is AiEvent.Text -> shown(if (tools.isEmpty()) event.delta else holdback.offer(event.delta))
                    is AiEvent.ToolCalls -> parsed += event.calls
                    else -> emit(event)
                }
            }
            attempt++
            val held = holdback.finish()
            var recovered = false
            val calls = if (parsed.isEmpty() && tools.isNotEmpty()) {
                TextToolCalls.parse(held)?.also { recovered = true } ?: emptyList<AiToolCall>().also { shown(held) }
            } else {
                shown(held)
                parsed
            }
            val checks = calls.map { ToolCallValidator.check(it, tools) }
            val invalid = checks.filterIsInstance<ToolCallCheck.Invalid>()
            val valid = checks.filterIsInstance<ToolCallCheck.Valid>().map { it.call }
            if (invalid.isNotEmpty()) problems += invalid.flatMap { check -> check.problems.map { "${check.call.name}: $it" } }

            val last = invalid.isEmpty() || attempt > retries || stopped()
            if (!last) {
                current = correction(current, text.toString(), invalid, tools)
                continue
            }
            if (!streaming) {
                val retryText = text.toString()
                if (retryText.isNotBlank() && (!shownText || calls.isEmpty())) {
                    emit(AiEvent.Text(if (shownText) "\n\n$retryText" else retryText))
                    shownText = true
                }
            }
            if (invalid.isNotEmpty()) {
                val names = invalid.joinToString(", ") { it.call.name }
                emit(AiEvent.Text((if (shownText) "\n\n" else "") +
                    "(The on-device model's call to $names wasn't valid, so it didn't run: ${invalid.first().problems.first()}.)"))
            }
            if (valid.isNotEmpty()) emit(AiEvent.ToolCalls(valid))
            return Outcome(attempt, valid, problems, recovered && valid.isNotEmpty(), invalid.isNotEmpty())
        }
    }

    /**
     * [request] plus the model's invalid reply and a correction from the user role. The reply goes in as text (not as
     * `tool_calls`), since a template may refuse malformed arguments, and roles keep alternating as Gemma's needs.
     */
    private fun correction(
        request: AiRequest, text: String, invalid: List<ToolCallCheck.Invalid>, tools: List<AiToolSpec>,
    ): AiRequest {
        val reply = text.trim().ifEmpty { invalid.joinToString("\n") { "${it.call.name} ${it.call.argumentsJson}" } }
        val message = buildString {
            appendLine("That tool call wasn't valid, so nothing ran:")
            invalid.forEach { check -> check.problems.forEach { appendLine("- ${check.call.name}: $it") } }
            val named = invalid.mapNotNull { check -> tools.firstOrNull { it.name == check.call.name } }.distinctBy { it.name }
            if (named.isNotEmpty()) {
                appendLine("Expected arguments:")
                named.forEach { appendLine("- ${ToolCallValidator.signature(it)}") }
            }
            append(
                "Call the tool again with only the listed tool names and parameter names, the arguments as one JSON " +
                    "object with the right types. If no tool fits, answer in text.",
            )
        }
        return AiRequest(
            request.model,
            request.messages + AiMessage(AiRole.ASSISTANT, reply) + AiMessage(AiRole.USER, message),
            request.tools,
        )
    }
}
