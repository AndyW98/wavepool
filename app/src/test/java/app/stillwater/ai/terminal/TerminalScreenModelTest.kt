package app.stillwater.ai.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #105: the pure panel model: folded shell output, local echo, history, clear and status labels. */
class TerminalScreenModelTest {
    @Test fun `folds new shell lines and updates the open line without duplicates`() {
        var model = TerminalScreenModel()
        model = model.onOutput(TerminalOutput(listOf("hel"), 0, openLine = true))
        assertEquals(listOf("hel"), model.transcript)
        model = model.onOutput(TerminalOutput(listOf("hello"), 0, openLine = true))
        assertEquals(listOf("hello"), model.transcript)
        model = model.onOutput(TerminalOutput(listOf("hello", "world"), 0, openLine = false))
        assertEquals(listOf("hello", "world"), model.transcript)
        // The same snapshot again changes nothing.
        assertEquals(model, model.onOutput(TerminalOutput(listOf("hello", "world"), 0, openLine = false)))
        assertEquals(2, model.shellTotal)
    }

    @Test fun `submit echoes the command, clears the input and caps history`() {
        var model = TerminalScreenModel(limits = TerminalLimits(maxHistory = 2))
        model = model.onInput("ls")
        val first = model.submit()!!
        assertEquals("ls", first.command)
        model = first.model
        assertEquals("\$ ls", model.transcript.single())
        assertEquals("", model.input)
        model = model.onInput("pwd").submit()!!.model
        model = model.onInput("whoami").submit()!!.model
        assertEquals(listOf("pwd", "whoami"), model.history)
        assertEquals(listOf("\$ ls", "\$ pwd", "\$ whoami"), model.transcript)
        assertNull(model.onInput("   ").submit())
    }

    @Test fun `history up and down restore the draft and stop at the ends`() {
        var model = TerminalScreenModel()
        model = model.onInput("one").submit()!!.model
        model = model.onInput("two").submit()!!.model
        model = model.onInput("draft")
        model = model.historyUp()
        assertEquals("two", model.input)
        model = model.historyUp()
        assertEquals("one", model.input)
        model = model.historyUp() // oldest stays
        assertEquals("one", model.input)
        model = model.historyDown()
        assertEquals("two", model.input)
        model = model.historyDown()
        assertEquals("draft", model.input)
        assertNull(model.historyCursor)
        assertEquals(model, model.historyDown())
    }

    @Test fun `clear hides the transcript but later output still appears and history stays`() {
        var model = TerminalScreenModel()
        model = model.onOutput(TerminalOutput(listOf("one", "two"), 0, openLine = false))
        model = model.onInput("echo hi").submit()!!.model
        model = model.clear()
        assertTrue(model.transcript.isEmpty())
        assertFalse(model.hasContent)
        model = model.onOutput(TerminalOutput(listOf("one", "two", "three"), 0, openLine = false))
        assertEquals(listOf("three"), model.transcript)
        assertEquals(listOf("echo hi"), model.history)
    }

    @Test fun `notes output the backend dropped before it was folded`() {
        var model = TerminalScreenModel()
        model = model.onOutput(TerminalOutput(listOf("a", "b"), 0, openLine = false))
        // Five lines produced in all; the backend dropped three and kept only "d" and "e".
        model = model.onOutput(TerminalOutput(listOf("d", "e"), droppedLines = 3, openLine = false))
        assertEquals(listOf("a", "b", "d", "e"), model.transcript)
        assertEquals(1, model.droppedLines) // one of the three new lines was never seen
    }

    @Test fun `transcript is capped and copy includes echoes`() {
        var model = TerminalScreenModel(limits = TerminalLimits(maxLines = 3))
        model = model.onOutput(TerminalOutput(listOf("1", "2", "3"), 0, openLine = false))
        model = model.onInput("pwd").submit()!!.model
        assertEquals(listOf("2", "3", "\$ pwd"), model.transcript)
        assertEquals(1, model.droppedLines)
        assertEquals("2\n3\n\$ pwd", model.copyText())
        assertTrue(model.hasContent)
    }

    @Test fun `resize and status labels state the no-op and the shell's state`() {
        val resized = TerminalScreenModel().resize(80, 24)
        assertTrue(resized.resizeNote!!.contains("no PTY"))
        assertTrue(TerminalResize(80, 24).note.contains("no PTY"))
        assertEquals(
            "Running on This phone · /tmp",
            terminalStatusLabel(TerminalState.Running(7), "This phone", "/tmp"),
        )
        assertEquals(
            "Shell ended (exit code 2)",
            terminalStatusLabel(TerminalState.Exited(2), "This phone", "/tmp"),
        )
        assertEquals(
            "Couldn't start: no shell",
            terminalStatusLabel(TerminalState.Failed("no shell"), "This phone", "/tmp"),
        )
        assertEquals(
            "Homelab has no terminal",
            terminalStatusLabel(TerminalState.Unsupported("Homelab has no terminal"), "Homelab", "—"),
        )
    }
}
