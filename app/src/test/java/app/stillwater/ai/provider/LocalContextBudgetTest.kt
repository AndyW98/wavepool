package app.stillwater.ai.provider

import app.stillwater.ai.data.AiRole
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalContextBudgetTest {
    /** One token per character makes sizes easy to reason about. */
    private val counter = TokenCounter { it.length }
    private val budget = LocalContextBudget(counter, messageOverhead = 0)

    private fun user(text: String) = AiMessage(AiRole.USER, text)
    private fun assistant(text: String) = AiMessage(AiRole.ASSISTANT, text)
    private fun system(text: String) = AiMessage(AiRole.SYSTEM, text)

    private class FakeSummariser(private val reply: (List<AiMessage>) -> String? = { "summary of ${it.size}" }) : TurnSummariser {
        val cache = mutableMapOf<List<String>, String>()
        val asked = mutableListOf<List<AiMessage>>()
        override fun cached(earlier: List<AiMessage>) = cache[earlier.map { it.text }]
        override suspend fun summarise(earlier: List<AiMessage>): String? {
            asked += earlier
            return reply(earlier)?.also { cache[earlier.map { m -> m.text }] = it }
        }
    }

    private fun conversation(turns: Int, size: Int = 100) = buildList {
        repeat(turns) { i ->
            add(user("u$i".padEnd(size, '.')))
            add(assistant("a$i".padEnd(size, '.')))
        }
    }

    private fun tokens(messages: List<AiMessage>) = messages.sumOf { budget.tokens(it) }

    @Test fun `a chat that fits goes through untouched`() = runBlocking<Unit> {
        val messages = listOf(system("Be brief.")) + conversation(3)
        val fitted = budget.fit(messages, 1_000, FakeSummariser())
        assertEquals(messages, fitted.messages)
        assertFalse(fitted.cut.any)
    }

    @Test fun `older turns are summarised into the system message and the latest turns stay`() = runBlocking<Unit> {
        val messages = listOf(system("Be brief.")) + conversation(10)
        val summariser = FakeSummariser()
        val fitted = budget.fit(messages, 1_000, summariser)

        assertTrue(tokens(fitted.messages) <= 1_000)
        val head = fitted.messages.first()
        assertEquals(AiRole.SYSTEM, head.role)
        assertTrue(head.text.startsWith("Be brief.\n\n${LocalContextBudget.SUMMARY_HEADER}\n"))
        val summarised = summariser.asked.single()
        assertTrue(head.text.endsWith("summary of ${summarised.size}"))
        // What was summarised is exactly what was left out, and the kept part starts with a user message.
        assertEquals(messages.drop(1), summarised + fitted.messages.drop(1))
        assertEquals(AiRole.USER, fitted.messages[1].role)
        assertEquals(messages.last(), fitted.messages.last())
        assertEquals(ContextCut(summarisedMessages = summarised.size), fitted.cut)
    }

    @Test fun `the next reply reuses the summary instead of writing a new one`() = runBlocking<Unit> {
        val summariser = FakeSummariser()
        val first = conversation(10)
        budget.fit(first, 1_000, summariser)
        val second = first + user("one more question") + assistant("an answer")
        val fitted = budget.fit(second + user("and another"), 1_000, summariser)
        assertEquals(1, summariser.asked.size)
        assertEquals(summariser.asked.single().size, fitted.cut.summarisedMessages)
    }

    @Test fun `without a summary older turns are dropped with a note`() = runBlocking<Unit> {
        val messages = conversation(10)
        val fitted = budget.fit(messages, 1_000, FakeSummariser { null })
        assertTrue(tokens(fitted.messages) <= 1_000)
        val dropped = fitted.cut.droppedMessages
        assertTrue(dropped > 0)
        assertEquals(system(LocalContextBudget.droppedNote(dropped)).text, fitted.messages.first().text)
        assertEquals(messages.takeLast(messages.size - dropped), fitted.messages.drop(1))
    }

    @Test fun `a failing summariser falls back to dropping`() = runBlocking<Unit> {
        val fitted = budget.fit(conversation(10), 1_000, FakeSummariser { throw IllegalStateException("engine") })
        assertTrue(fitted.cut.droppedMessages > 0)
        assertEquals(0, fitted.cut.summarisedMessages)
    }

    @Test fun `with no summariser only as much as needed is dropped`() = runBlocking<Unit> {
        val messages = conversation(10)
        val fitted = budget.fit(messages, 1_000, null)
        // 850 tokens (85 % of the budget, the rest held for the note) fit four whole turns of 200.
        assertEquals(12, fitted.cut.droppedMessages)
        assertEquals(9, fitted.messages.size)
    }

    @Test fun `a long tool result is shortened with a marker and keeps its start and end`() = runBlocking<Unit> {
        val file = "START" + "x".repeat(5_000) + "END"
        val call = AiToolCall("1", "read_file", "{}")
        val messages = listOf(
            user("read it"), AiMessage(AiRole.ASSISTANT, "", toolCalls = listOf(call)),
            AiMessage(AiRole.TOOL, file, toolCallId = "1"),
        )
        val fitted = budget.fit(messages, 1_000, FakeSummariser())
        val result = fitted.messages.last()
        assertEquals("1", result.toolCallId)
        assertTrue(result.text.startsWith("START"))
        assertTrue(result.text.endsWith("END"))
        assertTrue(LocalContextBudget.isShortened(result.text))
        assertTrue(counter.count(result.text) <= 1_000 * LocalContextBudget.MESSAGE_SHARE_PERCENT / 100)
        assertEquals(ContextCut(shortenedMessages = 1), fitted.cut)
    }

    @Test fun `the latest turn is squeezed until it fits`() = runBlocking<Unit> {
        val call = AiToolCall("1", "t", "{}")
        val results = List(4) { AiMessage(AiRole.TOOL, "r$it".padEnd(280, '.'), toolCallId = "1") }
        val messages = listOf(user("go"), AiMessage(AiRole.ASSISTANT, "", toolCalls = listOf(call))) + results
        val fitted = budget.fit(messages, 600, FakeSummariser())
        assertTrue(tokens(fitted.messages) <= 600)
        assertEquals(4, fitted.cut.shortenedMessages)
        assertEquals(messages.size, fitted.messages.size)
    }

    @Test fun `a huge system message is shortened too`() = runBlocking<Unit> {
        val fitted = budget.fit(listOf(system("s".repeat(2_000)), user("hi")), 1_000, null)
        assertTrue(counter.count(fitted.messages.first().text) <= 400)
        assertEquals(1, fitted.cut.shortenedMessages)
    }

    @Test fun `shortening never splits a surrogate pair`() {
        val text = "🙂".repeat(500)
        val short = budget.shortenText(text, 200)
        assertTrue(LocalContextBudget.isShortened(short))
        short.forEachIndexed { i, c ->
            if (Character.isHighSurrogate(c)) assertTrue(Character.isLowSurrogate(short[i + 1]))
            if (Character.isLowSurrogate(c)) assertTrue(Character.isHighSurrogate(short[i - 1]))
        }
    }

    @Test fun `the conservative counter over-counts rather than under-counts`() {
        assertEquals(2, ConservativeTokenCounter.count("abcdefg"))
        assertEquals(3, ConservativeTokenCounter.count("äöü"))
        assertEquals(1, ConservativeTokenCounter.count("🙂"))
        assertTrue(ConservativeTokenCounter.count("The quick brown fox jumps over the lazy dog.") >= 11)
    }

    @Test fun `the notice names what was cut`() {
        assertEquals("", ContextCut().describe())
        assertEquals("To fit the on-device model, 1 earlier message was summarised.", ContextCut(summarisedMessages = 1).describe())
        assertEquals(
            "To fit the on-device model, 6 earlier messages were left out and 2 long files or results were shortened.",
            ContextCut(droppedMessages = 6, shortenedMessages = 2).describe(),
        )
        assertEquals(
            "To fit the on-device model, 4 earlier messages were summarised, 1 earlier message was left out and " +
                "1 long file or result was shortened.",
            ContextCut(4, 1, 1).describe(),
        )
    }

    @Test fun `the summary cache finds the longest summarised prefix`() {
        val cache = LocalSummaryCache()
        val messages = conversation(4)
        assertNull(cache.longestPrefix(messages))
        cache.put(messages.take(2), "two")
        cache.put(messages.take(5), "five")
        assertEquals(5 to "five", cache.longestPrefix(messages))
        assertEquals(2 to "two", cache.longestPrefix(messages.take(4)))
        assertEquals("five", cache.get(messages.take(5)))
        cache.clear()
        assertNull(cache.get(messages.take(5)))
    }
}
