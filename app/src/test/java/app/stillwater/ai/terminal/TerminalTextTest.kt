package app.stillwater.ai.terminal

import org.junit.Assert.assertEquals
import org.junit.Test

/** #153: a real terminal's output shown as plain lines. */
class TerminalTextTest {
    @Test fun `escape sequences are dropped, even split across chunks`() {
        val filter = TerminalTextFilter()
        assertEquals("root@vm:~# ", filter.filter("\u001b[?2004h\u001b]0;root@vm: ~\u0007\u001b[01;32mroot@vm\u001b[00m:~# "))
        assertEquals("a", filter.filter("a\u001b["))
        assertEquals("b", filter.filter("31mb"))
        assertEquals("c", filter.filter("\u001b]0;title\u001b\\c"))
        assertEquals("d", filter.filter("\u001b(Bd\u0007"))
        assertEquals("x\r\n\t\b", filter.filter("x\r\n\t\b"))
    }

    @Test fun `in a real terminal a carriage return redraws the line and backspace removes a character`() {
        val buffer = TerminalBuffer(interactive = true)
        buffer.append("prompt# ")
        buffer.append("ls")
        buffer.append("\r\rprompt# ls -la\r\n")
        buffer.append("50%\r100%\r\n")
        buffer.append("abc\b \b")
        assertEquals(listOf("prompt# ls -la", "100%", "ab "), buffer.snapshot.lines)
        // The pipe shell keeps the old behaviour: a lone \r is a new line.
        val pipe = TerminalBuffer()
        pipe.append("50%\r100%\n")
        assertEquals(listOf("50%", "100%"), pipe.snapshot.lines)
    }

    @Test fun `the screen shows the final text of a line that was still open`() {
        val buffer = TerminalBuffer(interactive = true)
        var model = TerminalScreenModel()
        buffer.append("prompt# ")
        model = model.onOutput(buffer.snapshot)
        buffer.append("pwd\r\n/root\r\nprompt# ")
        model = model.onOutput(buffer.snapshot)
        assertEquals(listOf("prompt# pwd", "/root", "prompt# "), model.transcript)
    }

    @Test fun `a real terminal gets no local echo and takes a bare Enter`() {
        val typed = TerminalScreenModel().onInput("pwd")
        val sent = typed.submit(echo = false)!!
        assertEquals("pwd", sent.command)
        assertEquals(emptyList<String>(), sent.model.transcript)
        assertEquals(listOf("pwd"), sent.model.history)
        val enter = TerminalScreenModel().submit(echo = false)!!
        assertEquals("", enter.command)
        assertEquals(emptyList<String>(), enter.model.history)
        assertEquals(null, TerminalScreenModel().submit())
    }
}
