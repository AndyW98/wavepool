package app.stillwater.ai.terminal

/** Caps for what a user terminal keeps in memory (#105), so a long or noisy command can't grow the UI without bound. */
data class TerminalLimits(
    val maxLines: Int = 2000,
    /** About 200 KiB of output text, alongside the line cap. */
    val maxBytes: Int = 200 * 1024,
    /** One line without a newline (minified JSON, binary output) is cut here. */
    val maxLineChars: Int = 4096,
    /** How many submitted commands the input history keeps. */
    val maxHistory: Int = 100,
)

/** A capped snapshot of one terminal's raw output. [lines] are oldest first. */
data class TerminalOutput(
    val lines: List<String> = emptyList(),
    /** Lines dropped from the top to stay within [TerminalLimits]; > 0 means earlier output was dropped. */
    val droppedLines: Int = 0,
    /** True while the last line has no newline yet. */
    val openLine: Boolean = false,
) {
    /** The visible output as text, for **Copy**. */
    fun text(): String = lines.joinToString("\n")

    /** How many lines the shell produced in all, including those dropped from the top (monotonic while a shell runs). */
    val totalLines: Int get() = droppedLines + lines.size
}

/** What a size request did: there's no PTY yet, so the size is noted only and the shell keeps its default width. */
data class TerminalResize(val cols: Int, val rows: Int, val applied: Boolean = false) {
    val note: String
        get() = if (applied) {
            "Terminal size: ${cols.coerceAtLeast(1)}×${rows.coerceAtLeast(1)}."
        } else {
            "Resize isn't supported yet (no PTY); the shell keeps its default width " +
                "(${cols.coerceAtLeast(1)}×${rows.coerceAtLeast(1)} requested)."
        }
}

/**
 * Mutable output buffer with the caps in [limits]. Pure and not thread-safe: a session guards one with a lock and
 * tests drive it directly.
 *
 * `\r\n` is one line break, and a lone `\r` also starts a new line: without a PTY there is no in-place progress
 * redraw, so progress bars show as lines.
 */
class TerminalBuffer(
    private val limits: TerminalLimits = TerminalLimits(),
    /**
     * A real terminal's output (#153): a lone `\r` returns to the start of the line, so what follows replaces it (a
     * prompt redrawn, a progress bar), and `\b` removes the character before it. Off for the pipe shell.
     */
    private val interactive: Boolean = false,
) {
    private val lines = ArrayDeque<String>()
    private var bytes = 0
    private var open = false
    private var dropped = 0
    /** Interactive only: a `\r` was seen, so the next text replaces the open line. */
    private var returned = false

    val snapshot: TerminalOutput get() = TerminalOutput(lines.toList(), dropped, open)

    fun append(chunk: String) {
        if (chunk.isEmpty()) return
        var i = 0
        while (i < chunk.length) {
            when (chunk[i]) {
                '\r' -> {
                    if (i + 1 < chunk.length && chunk[i + 1] == '\n') {
                        i++
                        endLine()
                    } else if (interactive) {
                        returned = true
                    } else {
                        endLine()
                    }
                    i++
                }
                '\n' -> {
                    endLine()
                    i++
                }
                '\b' -> {
                    if (interactive) backspace() else text("\b")
                    i++
                }
                else -> {
                    val start = i
                    while (i < chunk.length && chunk[i] != '\n' && chunk[i] != '\r' && chunk[i] != '\b') i++
                    text(chunk.substring(start, i))
                }
            }
        }
        trim()
    }

    /** Drops everything shown so far; the caller may keep tracking totals if it wants later output only. */
    fun clear() {
        lines.clear()
        bytes = 0
        open = false
        returned = false
        dropped = 0
    }

    private fun text(part: String) {
        if (part.isEmpty()) return
        if (returned) {
            returned = false
            if (open && lines.isNotEmpty()) {
                val old = lines.removeLast()
                bytes -= old.byteLength()
                open = false
            }
        }
        if (open && lines.isNotEmpty()) {
            val old = lines.removeLast()
            bytes -= old.byteLength()
            val next = cap(old + part)
            lines.addLast(next)
            bytes += next.byteLength()
        } else {
            val next = cap(part)
            lines.addLast(next)
            bytes += next.byteLength()
            open = true
        }
    }

    private fun endLine() {
        if (!open) lines.addLast("") // a blank line
        open = false
        returned = false
        trim()
    }

    private fun backspace() {
        if (!open || lines.isEmpty()) return
        val old = lines.removeLast()
        bytes -= old.byteLength()
        val next = old.dropLast(1)
        lines.addLast(next)
        bytes += next.byteLength()
    }

    private fun cap(line: String): String {
        val max = limits.maxLineChars.coerceAtLeast(2)
        return if (line.length <= max) line else line.take(max - 1) + "…"
    }

    private fun trim() {
        val maxLines = limits.maxLines.coerceAtLeast(1)
        while (lines.size > maxLines) dropFirst()
        while (bytes > limits.maxBytes && lines.size > 1) dropFirst()
    }

    private fun dropFirst() {
        val gone = lines.removeFirst()
        bytes -= gone.byteLength()
        dropped++
    }

    private fun String.byteLength() = encodeToByteArray().size
}
