package app.stillwater.ai.models

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class OnDeviceSchedulerTest {

    @Test fun `priorities run voice first, then chat, then background`() {
        assertEquals(listOf(JobPriority.VOICE, JobPriority.CHAT, JobPriority.BACKGROUND), JobPriority.entries.sortedBy { it.ordinal })
    }

    @Test fun `background yields to voice and chat, chat only to voice, voice to nothing`() = runTest {
        val s = OnDeviceScheduler()
        assertFalse(s.mustYield(JobPriority.BACKGROUND).first())
        s.hold(JobPriority.CHAT) {
            assertTrue(s.mustYield(JobPriority.BACKGROUND).first())
            assertFalse(s.mustYield(JobPriority.CHAT).first())
            assertFalse(s.mustYield(JobPriority.VOICE).first())
        }
        s.hold(JobPriority.VOICE) {
            assertTrue(s.mustYield(JobPriority.BACKGROUND).first())
            assertTrue(s.mustYield(JobPriority.CHAT).first())
            assertFalse(s.mustYield(JobPriority.VOICE).first())
        }
        assertFalse(s.mustYield(JobPriority.BACKGROUND).first())
    }

    @Test fun `background work never blocks voice or chat`() = runTest {
        val s = OnDeviceScheduler()
        s.hold(JobPriority.BACKGROUND) {
            assertFalse(s.mustYield(JobPriority.VOICE).first())
            assertFalse(s.mustYield(JobPriority.CHAT).first())
            assertEquals("ran", s.hold(JobPriority.VOICE) { "ran" })
        }
    }

    @Test fun `overlapping leases are counted and the last one out clears it`() = runTest {
        val s = OnDeviceScheduler()
        val firstIn = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val first = launch { s.hold(JobPriority.VOICE) { firstIn.complete(Unit); releaseFirst.await() } }
        firstIn.await()
        s.hold(JobPriority.VOICE) { assertEquals(2, s.active.value[JobPriority.VOICE]) }
        assertEquals(1, s.active.value[JobPriority.VOICE])
        assertTrue(s.mustYield(JobPriority.BACKGROUND).first())
        releaseFirst.complete(Unit)
        first.join()
        assertTrue(s.active.value.isEmpty())
        assertFalse(s.mustYield(JobPriority.BACKGROUND).first())
    }

    @Test fun `a lease is released when the work fails or is cancelled`() = runTest {
        val s = OnDeviceScheduler()
        try {
            s.hold(JobPriority.VOICE) { error("engine failed") }
            fail("expected the failure to propagate")
        } catch (e: IllegalStateException) {
            assertEquals("engine failed", e.message)
        }
        assertTrue(s.active.value.isEmpty())
        val inside = CompletableDeferred<Unit>()
        val job = launch { s.hold(JobPriority.CHAT) { inside.complete(Unit); CompletableDeferred<Unit>().await() } }
        inside.await()
        assertEquals(1, s.active.value[JobPriority.CHAT])
        job.cancel()
        job.join()
        assertTrue(s.active.value.isEmpty())
    }

    @Test fun `background jobs also step aside while recording`() = runTest {
        val s = OnDeviceScheduler()
        val recording = MutableStateFlow(false)
        assertFalse(s.mustYield(JobPriority.BACKGROUND, recording).first())
        recording.value = true
        assertTrue(s.mustYield(JobPriority.BACKGROUND, recording).first())
        recording.value = false
        s.hold(JobPriority.VOICE) { assertTrue(s.mustYield(JobPriority.BACKGROUND, recording).first()) }
    }

    @Test fun `a running background job is cancelled when voice starts and can retry`() = runTest {
        val s = OnDeviceScheduler()
        val started = CompletableDeferred<Unit>()
        val voiceDone = CompletableDeferred<Unit>()
        val result = launch {
            assertNull(runUnlessRecording(s.mustYield(JobPriority.BACKGROUND, MutableStateFlow(false))) {
                started.complete(Unit)
                CompletableDeferred<String>().await()
            })
        }
        started.await()
        launch { s.hold(JobPriority.VOICE) { voiceDone.await() } }
        result.join()
        voiceDone.complete(Unit)
        yield()
        assertEquals("done", runUnlessRecording(s.mustYield(JobPriority.BACKGROUND)) { "done" })
    }

    @Test fun `voice threads raise their priority before running work`() = runBlocking {
        val priorities = mutableListOf<Int>()
        val dispatcher = OnDeviceScheduler.voiceThreads({ synchronized(priorities) { priorities += it } }, threads = 1)
        val name = withContext(dispatcher) { Thread.currentThread().name }
        assertTrue(name.startsWith("voice-"))
        assertEquals(listOf(OnDeviceScheduler.VOICE_THREAD_PRIORITY), synchronized(priorities) { priorities.toList() })
    }

    @Test fun `a refused priority change doesn't stop voice work`() = runBlocking {
        val dispatcher = OnDeviceScheduler.voiceThreads({ throw SecurityException("not allowed") }, threads = 1)
        assertEquals(42, withContext(dispatcher) { 42 })
    }
}
