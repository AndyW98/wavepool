package app.stillwater.ai.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** #105: the capped output buffer a terminal keeps in memory. */
class TerminalBufferTest {
    @Test fun `partial chunks join into lines and crlf is one break`() {
        val buffer = TerminalBuffer()
        buffer.append("hel")
        assertEquals(TerminalOutput(listOf("hel"), 0, openLine = true), buffer.snapshot)
        buffer.append("lo\r\nwor")
        assertEquals(listOf("hello", "wor"), buffer.snapshot.lines)
        assertEquals(2, buffer.snapshot.totalLines)
        assertTrue(buffer.snapshot.openLine)
        buffer.append("ld\n")
        assertEquals(listOf("hello", "world"), buffer.snapshot.lines)
        assertFalse(buffer.snapshot.openLine)
        assertEquals("hello\nworld", buffer.snapshot.text())
    }

    @Test fun `blank lines and lone carriage returns start lines`() {
        val buffer = TerminalBuffer()
        buffer.append("a\n\nb\rc\n")
        assertEquals(listOf("a", "", "b", "c"), buffer.snapshot.lines)
    }

    @Test fun `drops old lines past the line cap and counts them`() {
        val buffer = TerminalBuffer(TerminalLimits(maxLines = 3, maxBytes = 1_000))
        buffer.append("1\n2\n3\n4\n5\n")
        val snap = buffer.snapshot
        assertEquals(listOf("3", "4", "5"), snap.lines)
        assertEquals(2, snap.droppedLines)
        assertEquals(5, snap.totalLines)
    }

    @Test fun `drops old lines past the byte cap but keeps the newest`() {
        // 100 bytes per line: three lines (300 bytes) exceed 250, so the oldest goes and two stay.
        val line = "x".repeat(100)
        val buffer = TerminalBuffer(TerminalLimits(maxLines = 100, maxBytes = 250))
        buffer.append("$line\n$line\n$line\n")
        val snap = buffer.snapshot
        assertEquals(2, snap.lines.size)
        assertEquals(1, snap.droppedLines)
        assertTrue(snap.lines.all { it == line })
    }

    @Test fun `truncates a long line and clear resets the buffer`() {
        val buffer = TerminalBuffer(TerminalLimits(maxLineChars = 10))
        buffer.append("abcdefghijklmno")
        assertEquals("abcdefghi…", buffer.snapshot.lines.single())
        buffer.clear()
        assertEquals(TerminalOutput(), buffer.snapshot)
    }
}
