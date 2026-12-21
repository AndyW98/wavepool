package app.stillwater.ai.terminal

/**
 * Turns a real terminal's output (#153: a PTY on an OpenCode host) into the plain text [TerminalBuffer] shows: escape
 * sequences (colours, cursor moves, window titles, bracketed-paste switches) are dropped, and so are control
 * characters other than newline, carriage return, tab and backspace, which the buffer handles itself.
 *
 * Stateful: a sequence split across two chunks is still dropped whole. Not thread-safe; one per session.
 */
class TerminalTextFilter {
    private enum class Mode { TEXT, ESC, CSI, OSC, OSC_ESC, ESC_INTERMEDIATE }

    private var mode = Mode.TEXT

    fun filter(chunk: String): String {
        val out = StringBuilder(chunk.length)
        for (c in chunk) {
            when (mode) {
                Mode.TEXT -> when {
                    c == ESC -> mode = Mode.ESC
                    c == CSI_8BIT -> mode = Mode.CSI
                    c == '\n' || c == '\r' || c == '\t' || c == '\b' -> out.append(c)
                    c < ' ' || c == DEL -> Unit // BEL, SO/SI and the like
                    else -> out.append(c)
                }
                Mode.ESC -> mode = when (c) {
                    '[' -> Mode.CSI
                    ']', 'P', '_', '^', 'X' -> Mode.OSC // OSC, and DCS/APC/PM/SOS strings: all end at BEL or ST
                    in ' '..'/' -> Mode.ESC_INTERMEDIATE // e.g. ESC ( B: one more byte follows
                    else -> Mode.TEXT // a two-byte sequence such as ESC = or ESC 7
                }
                Mode.ESC_INTERMEDIATE -> if (c !in ' '..'/') mode = Mode.TEXT
                Mode.CSI -> if (c in '@'..'~') mode = Mode.TEXT // parameters and intermediates until the final byte
                Mode.OSC -> when (c) {
                    BEL -> mode = Mode.TEXT
                    ESC -> mode = Mode.OSC_ESC
                    else -> Unit
                }
                Mode.OSC_ESC -> mode = if (c == '\\') Mode.TEXT else Mode.OSC
            }
        }
        return out.toString()
    }

    private companion object {
        const val ESC = '\u001b'
        const val BEL = '\u0007'
        const val DEL = '\u007f'
        const val CSI_8BIT = '\u009b'
    }
}
