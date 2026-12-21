package app.stillwater.ai.terminal

/** The command a [TerminalScreenModel] submit produced, with the next model state. */
data class TerminalSubmission(val command: String, val model: TerminalScreenModel)

/**
 * The terminal panel's pure view model (#105): the transcript on screen, the input line and its history.
 *
 * Output arrives from the backend as capped [TerminalOutput] snapshots (raw shell output). The model folds only new
 * lines into its transcript and adds a local echo (`$ command`) on submit, because a pipe shell doesn't echo its own
 * input. [shellTotal] tracks how many raw lines were folded, so repeated snapshots don't duplicate anything.
 */
data class TerminalScreenModel(
    /** Displayed lines, oldest first: shell output plus locally echoed command lines. */
    val transcript: List<String> = emptyList(),
    /** Lines cut from the top of [transcript] to stay within [limits]. */
    val droppedLines: Int = 0,
    val input: String = "",
    /** Submitted commands, oldest first, capped at [TerminalLimits.maxHistory]. */
    val history: List<String> = emptyList(),
    /** Position in [history] while browsing with Up/Down; null when editing fresh input. */
    val historyCursor: Int? = null,
    /** What was in [input] before browsing history, restored by Down past the newest entry. */
    val historyDraft: String = "",
    /** The last size request's no-op note, if any. */
    val resizeNote: String? = null,
    val limits: TerminalLimits = TerminalLimits(),
    /** Raw shell lines folded in so far (including those dropped from the top), so only new output is appended. */
    val shellTotal: Int = 0,
    /** Index in [transcript] of the raw shell line that is still open, if it is still shown. */
    val shellOpenIndex: Int? = null,
) {
    val hasContent: Boolean get() = transcript.isNotEmpty()

    /** The whole transcript as text, for **Copy**. */
    fun copyText(): String = transcript.joinToString("\n")

    fun onInput(text: String): TerminalScreenModel = copy(input = text, historyCursor = null)

    /** Up: newest submitted command first, then older ones; the fresh draft is kept for [historyDown]. */
    fun historyUp(): TerminalScreenModel {
        if (history.isEmpty()) return this
        val cursor = historyCursor
        if (cursor == null) {
            return copy(historyDraft = input, historyCursor = history.lastIndex, input = history.last())
        }
        if (cursor <= 0) return this
        return copy(historyCursor = cursor - 1, input = history[cursor - 1])
    }

    /** Down: back towards newer commands, then the draft that was being typed before browsing. */
    fun historyDown(): TerminalScreenModel {
        val cursor = historyCursor ?: return this
        if (cursor >= history.lastIndex) return copy(historyCursor = null, input = historyDraft, historyDraft = "")
        return copy(historyCursor = cursor + 1, input = history[cursor + 1])
    }

    /** Echoes [input] as `$ command` lines and clears the input; null for blank input. */
    fun submit(echo: Boolean = true): TerminalSubmission? {
        val command = input
        // A real terminal (no local echo) takes a bare Enter too: it answers prompts and redraws the shell's prompt.
        if (command.isBlank() && echo) return null
        val base = if (echo) {
            withTranscript(transcript + ("\$ " + command.lineSequence().joinToString("\n\$ ")), droppedLines, shellOpenIndex)
        } else {
            this
        }
        val next = base.copy(
            input = "",
            history = (if (command.isBlank()) history else history + command).takeLast(limits.maxHistory.coerceAtLeast(1)),
            historyCursor = null,
            historyDraft = "",
        )
        return TerminalSubmission(command, next)
    }

    /**
     * Folds a new backend snapshot into the transcript: appends lines produced since the last snapshot, updates the
     * still-open last line, and notes output the backend dropped before we saw it.
     */
    fun onOutput(output: TerminalOutput): TerminalScreenModel {
        val total = output.totalLines
        if (total < shellTotal) {
            // The shell's buffer restarted (a new buffer): keep what's shown and start counting from the new snapshot.
            return copy(shellTotal = total, shellOpenIndex = null)
        }
        val fresh = total - shellTotal
        if (fresh == 0) {
            val index = shellOpenIndex
            if (!output.openLine || index == null || index !in transcript.indices || output.lines.isEmpty()) return this
            val line = output.lines.last()
            if (transcript[index] == line) return this
            return copy(transcript = transcript.toMutableList().also { it[index] = line })
        }
        val added = output.lines.takeLast(minOf(fresh, output.lines.size))
        val missed = (fresh - added.size).coerceAtLeast(0)
        // The line that was still open may have grown (or been redrawn) before it ended: show its final text.
        val before = output.lines.getOrNull(output.lines.size - added.size - 1)
        val openIndex = shellOpenIndex
        val shown = if (before != null && openIndex != null && openIndex in transcript.indices && transcript[openIndex] != before) {
            transcript.toMutableList().also { it[openIndex] = before }
        } else {
            transcript
        }
        val next = withTranscript(shown + added, droppedLines + missed, shellOpenIndex)
        return next.copy(
            shellTotal = total,
            shellOpenIndex = if (output.openLine && next.transcript.isNotEmpty()) next.transcript.lastIndex else null,
        )
    }

    /** Hides what's on screen; the shell keeps running and later output still appears. History is kept. */
    fun clear(): TerminalScreenModel = copy(
        transcript = emptyList(),
        droppedLines = 0,
        shellOpenIndex = null,
    )

    /** Records a size request's no-op note ([TerminalResize.note]); the shell has no PTY yet. */
    fun resize(cols: Int, rows: Int): TerminalScreenModel =
        copy(resizeNote = TerminalResize(cols.coerceAtLeast(1), rows.coerceAtLeast(1)).note)

    private fun withTranscript(
        next: List<String>,
        dropped: Int,
        openIndex: Int?,
    ): TerminalScreenModel {
        val max = limits.maxLines.coerceAtLeast(1)
        val excess = (next.size - max).coerceAtLeast(0)
        val kept = if (excess > 0) next.drop(excess) else next
        val shiftedOpen = openIndex?.let { it - excess }?.takeIf { it in kept.indices }
        return copy(
            transcript = kept,
            droppedLines = dropped + excess,
            shellOpenIndex = shiftedOpen,
        )
    }
}

/** One-line status for the panel header: what the shell is doing and where. */
fun terminalStatusLabel(state: TerminalState, host: String, cwd: String): String = when (state) {
    TerminalState.Closed -> "Session closed"
    TerminalState.Starting -> "Starting on $host…"
    is TerminalState.Running -> "Running on $host · $cwd"
    is TerminalState.Reconnecting -> "Connection lost: reconnecting to $host (${state.attempt} of ${state.of})…"
    is TerminalState.Exited -> "Shell ended (exit code ${state.code})"
    is TerminalState.Failed -> "Couldn't start: ${state.reason}"
    is TerminalState.Unsupported -> state.reason
}
