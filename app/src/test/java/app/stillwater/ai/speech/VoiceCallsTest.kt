package app.stillwater.ai.speech

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class VoiceCallsTest {
    private fun conversation() = VoiceConversation(
        ears = UtteranceEars(listen = { awaitCancellation() }, finish = {}),
        ask = { emptyFlow() }, speak = { _, _ -> }, stopReply = {},
        aiEnabled = flowOf(true), approvalPending = flowOf(false),
    )

    @Test fun `a call is kept until its job ends, and end hangs it up`() = runBlocking {
        val calls = VoiceCalls(CoroutineScope(Job()), clock = { 42 })
        val talk = conversation()
        val job = launch { awaitCancellation() }
        val call = calls.begin("chat", talk, job)
        assertSame(call, calls.active.value)
        assertEquals("chat", call.chatId)
        assertEquals(42, call.startedAt)
        calls.end()
        job.join()
        assertTrue(job.isCancelled)
        // The call's own finally clears it.
        calls.finished(talk)
        assertNull(calls.active.value)
    }

    @Test fun `background ends the call with a distinct reason so the reply can continue`() = runBlocking {
        val calls = VoiceCalls(CoroutineScope(Job()))
        val reason = CompletableDeferred<Throwable?>()
        val job = launch(start = CoroutineStart.UNDISPATCHED) { awaitCancellation() }
        job.invokeOnCompletion { reason.complete(it) }
        calls.begin("chat", conversation(), job)
        calls.background()
        assertTrue(reason.await() is VoiceBackgrounded)
    }

    @Test fun `a foreground service allows the call to continue after the app backgrounds`() = runBlocking {
        val calls = VoiceCalls(CoroutineScope(Job()))
        val job = launch { awaitCancellation() }
        val call = calls.begin("chat", conversation(), job)
        call.foregroundService.value = true
        calls.background()
        assertTrue(job.isActive)
        calls.end()
        job.join()
        assertTrue(job.isCancelled)
    }

    @Test fun `a new call ends the one before and an old finish doesn't clear it`() = runBlocking {
        val calls = VoiceCalls(CoroutineScope(Job()))
        val first = conversation()
        val firstJob = launch { awaitCancellation() }
        calls.begin("a", first, firstJob)
        val second = conversation()
        val secondJob = launch { awaitCancellation() }
        calls.begin("b", second, secondJob)
        firstJob.join()
        assertTrue(firstJob.isCancelled)
        calls.finished(first)
        assertEquals("b", calls.active.value?.chatId)
        assertFalse(secondJob.isCancelled)
        secondJob.cancel()
    }
}
