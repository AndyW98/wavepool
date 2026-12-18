package app.stillwater.ai.speech

import app.stillwater.ai.data.AiMessageEntity
import app.stillwater.ai.data.AiRole
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StreamingSpeechTest {
    /** Feeds [text] to a chunker a few characters at a time, as a model streams it. */
    private fun streamed(text: String, step: Int = 3, chunker: SpeechChunker = SpeechChunker()): List<String> {
        val out = mutableListOf<String>()
        var end = 0
        while (end < text.length) {
            end = (end + step).coerceAtMost(text.length)
            out += chunker.update(text.substring(0, end))
        }
        return out + chunker.finish(text)
    }

    @Test fun `sentences are returned as soon as they are complete`() {
        val chunker = SpeechChunker()
        assertEquals(emptyList<String>(), chunker.update("Hello there"))
        assertEquals(emptyList<String>(), chunker.update("Hello there."))
        assertEquals(listOf("Hello there."), chunker.update("Hello there. How"))
        assertEquals(emptyList<String>(), chunker.update("Hello there. How are you?"))
        assertEquals(listOf("How are you?"), chunker.finish("Hello there. How are you?"))
    }

    @Test fun `numbers, abbreviations and initials don't end a sentence`() {
        val text = "Version 3.5 costs 1,000 euros, e.g. at Dr. Smith's shop on St. James Street with J. Doe. Then stop."
        val chunks = streamed(text)
        assertTrue(chunks.toString(), chunks.none { it.endsWith("3.") || it.endsWith("e.g.") || it.endsWith("Dr.") || it.endsWith("J.") })
        assertEquals(text, chunks.joinToString(" "))
        assertTrue(chunks.last().endsWith("Then stop."))
    }

    @Test fun `the first chunk ends at an early clause so speech starts quickly`() {
        val chunks = streamed("Sure, here is the plan for today, step by step. It has three parts and takes an hour.")
        assertEquals("Sure, here is the plan for today,", chunks.first())
    }

    @Test fun `later sentences that are already in are grouped up to the size limit`() {
        val chunker = SpeechChunker(maxChunkChars = 40)
        val text = "First one here. Second. Third one. Fourth sentence is here. Fifth."
        val chunks = chunker.update(text) + chunker.finish(text)
        assertEquals(listOf("First one here.", "Second. Third one.", "Fourth sentence is here.", "Fifth."), chunks)
    }

    @Test fun `a long sentence is split at a clause or a space`() {
        val words = (1..80).joinToString(" ") { "word$it" }
        val chunks = streamed("Start. $words.", step = 7, chunker = SpeechChunker(maxChunkChars = 100))
        assertTrue(chunks.toString(), chunks.all { it.length <= 100 })
        assertEquals("Start. $words.", chunks.joinToString(" "))
    }

    @Test fun `markdown syntax, code blocks and urls are not spoken`() {
        val text = """
            # Getting started
            Read **the guide** at [the docs](https://example.com/docs) or https://example.com/x.
            ```kotlin
            val x = 1. Not spoken.
            ```
            - First `item`
            1. Second item
            | Name | Size |
            |------|------|
            | a.txt | 3 KB |
            > Quoted line
        """.trimIndent()
        val chunks = streamed(text)
        val all = chunks.joinToString(" ")
        assertTrue(all, "Getting started." in all)
        assertTrue(all, "Read the guide at the docs or." in all)
        assertTrue(all, "First item." in all)
        assertTrue(all, "Second item." in all)
        assertTrue(all, "a.txt, 3 KB." in all)
        assertTrue(all, "Quoted line." in all)
        listOf("http", "**", "`", "val x", "Not spoken", "#", "|", "---", ">", "1.").forEach {
            assertTrue("'$it' in $all", it !in all)
        }
    }

    @Test fun `an unfinished link or code span waits for the rest`() {
        val chunker = SpeechChunker()
        assertEquals(emptyList<String>(), chunker.update("See [the docs. Here"))
        assertEquals(listOf("See the docs.", "Here now."), chunker.update("See [the docs. Here](https://x.y) now. Next"))
        assertEquals(listOf("Next."), chunker.finish("See [the docs. Here](https://x.y) now. Next"))
    }

    @Test fun `streaming in different step sizes gives the same words`() {
        val text = "Okay. Here's what I found:\n\n1. The first file, which is large.\n2. The second one.\n\nWant more?"
        val expected = speakableChunks(text).joinToString(" ")
        for (step in listOf(1, 2, 5, 13, text.length)) assertEquals("step $step", expected, streamed(text, step).joinToString(" "))
    }

    @Test fun `the chunk flow speaks the last text when the reply ends mid sentence`() = runTest {
        val chunks = flowOf("Hello", "Hello there. And", "Hello there. And more").speakableChunks().toList()
        assertEquals(listOf("Hello there.", "And more."), chunks)
    }

    @Test fun `chunk N plays while chunk N+1 is synthesized and no further`() = runTest {
        val events = mutableListOf<String>()
        val playing = mutableMapOf<String, CompletableDeferred<Unit>>()
        val job = launch {
            speakPipelined(
                flowOf("A", "B", "C"),
                synthesize = { events += "synth $it"; it },
                play = { clip -> events += "play $clip"; playing.getOrPut(clip) { CompletableDeferred() }.await() },
            )
        }
        runCurrent()
        assertEquals(setOf("synth A", "play A", "synth B"), events.toSet())
        playing.getOrPut("A") { CompletableDeferred() }.complete(Unit)
        runCurrent()
        assertEquals(setOf("synth A", "play A", "synth B", "play B", "synth C"), events.toSet())
        assertTrue(events.indexOf("play A") < events.indexOf("play B"))
        playing.getOrPut("B") { CompletableDeferred() }.complete(Unit)
        playing.getOrPut("C") { CompletableDeferred() }.complete(Unit)
        job.join()
        assertEquals(listOf("play A", "play B", "play C"), events.filter { it.startsWith("play") })
    }

    @Test fun `stopping cancels playback and the synthesis in progress at once`() = runTest {
        val events = mutableListOf<String>()
        val synthesizing = CompletableDeferred<Unit>()
        val job = launch {
            speakPipelined(
                flowOf("A", "B", "C"),
                synthesize = { clip ->
                    events += "synth $clip"
                    if (clip == "B") {
                        synthesizing.complete(Unit)
                        try { awaitCancellation() } finally { events += "synth B cancelled" }
                    }
                    clip
                },
                play = { clip -> events += "play $clip"; try { awaitCancellation() } finally { events += "stop $clip" } },
            )
        }
        synthesizing.await()
        job.cancelAndJoin()
        advanceUntilIdle()
        assertTrue(events.toString(), "synth B cancelled" in events && "stop A" in events)
        assertTrue(events.toString(), "synth C" !in events && "play B" !in events)
    }

    @Test fun `the first audio is announced once`() = runTest {
        var announced = 0
        speakPipelined(flowOf("A", "B"), synthesize = { it }, play = {}, onPlaying = { announced++ })
        assertEquals(1, announced)
    }

    @Test fun `the reply text joins the assistant messages after the prompt`() {
        fun message(id: String, role: AiRole, content: String) = AiMessageEntity(id, "chat", role, content, null, 0)
        val messages = listOf(
            message("old", AiRole.ASSISTANT, "Earlier reply."),
            message("user", AiRole.USER, "Question"),
            message("a1", AiRole.ASSISTANT, "Let me look."),
            message("tool", AiRole.TOOL, "{\"result\":1}"),
            message("a2", AiRole.ASSISTANT, ""),
            message("a3", AiRole.ASSISTANT, "Found it."),
        )
        assertEquals("Let me look.\n\nFound it.", replyTextAfter(messages, "old"))
        assertEquals("Let me look.\n\nFound it.", replyTextAfter(messages, "missing"))
    }

    @Test fun `the live reply follows the messages until the turn ends`() = runTest {
        fun reply(text: String) = listOf(
            AiMessageEntity("user", "chat", AiRole.USER, "Hi", null, 0),
            AiMessageEntity("a", "chat", AiRole.ASSISTANT, text, null, 0),
        )
        val messages = MutableStateFlow(reply(""))
        val progress = MutableStateFlow("")
        val done = CompletableDeferred<Unit>()
        val seen = mutableListOf<String>()
        val job = launch { liveReplyText(messages, "user", progress) { done.await() }.collect { seen += it } }
        runCurrent()
        progress.value = "Working."
        runCurrent()
        progress.value = "Searching."
        runCurrent()
        messages.value = reply("Hello.")
        runCurrent()
        messages.value = reply("Hello. Bye.")
        runCurrent()
        done.complete(Unit)
        job.join()
        assertEquals(
            listOf("", "Working.\n", "Working.\nSearching.\n", "Working.\nSearching.\nHello.", "Working.\nSearching.\nHello. Bye."),
            seen.distinct(),
        )
    }
}
