package app.stillwater.ai.optimize

import app.stillwater.ai.models.OptimizerJob
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ComfortLimitsTest {
    private fun ok(job: OptimizerJob, m: ModelMetrics) = ComfortLimits.comfortable(job, m)

    @Test fun `each job's limits, at and just past them`() {
        val voice = ModelMetrics(waitMs = 1_500, realTimeFactor = 0.5, spokenInFull = true)
        assertTrue(ok(OptimizerJob.READ_ALOUD, voice))
        assertFalse(ok(OptimizerJob.READ_ALOUD, voice.copy(waitMs = 1_501)))
        assertFalse(ok(OptimizerJob.READ_ALOUD, voice.copy(realTimeFactor = 0.51)))
        assertFalse(ok(OptimizerJob.READ_ALOUD, voice.copy(spokenInFull = false)))
        assertTrue(ok(OptimizerJob.READ_ALOUD, voice.copy(spokenInFull = null)))
        assertTrue(ok(OptimizerJob.READ_ALOUD, voice.copy(worstWaitMs = 3_000)))
        assertFalse(ok(OptimizerJob.READ_ALOUD, voice.copy(worstWaitMs = 3_001)))

        val speech = ModelMetrics(waitMs = 1_500, wordErrorRate = 0.1)
        assertTrue(ok(OptimizerJob.SPEAK_TO_ASSISTANT, speech))
        assertFalse(ok(OptimizerJob.SPEAK_TO_ASSISTANT, speech.copy(wordErrorRate = 0.11)))
        val recording = ModelMetrics(realTimeFactor = 0.99, wordErrorRate = 0.1)
        assertTrue(ok(OptimizerJob.TRANSCRIBE_RECORDINGS, recording))
        assertFalse(ok(OptimizerJob.TRANSCRIBE_RECORDINGS, recording.copy(realTimeFactor = 1.0)))

        val chat = ModelMetrics(waitMs = 3_000, tokensPerSecond = 8.0, tasksCorrect = 10, tasksTotal = 13)
        assertTrue(ok(OptimizerJob.CHAT, chat))
        assertFalse(ok(OptimizerJob.CHAT, chat.copy(tasksCorrect = 9)))
        assertTrue(ok(OptimizerJob.CHAT, chat.copy(answersCorrect = 4, answersTotal = 5)))
        assertFalse(ok(OptimizerJob.CHAT, chat.copy(answersCorrect = 3, answersTotal = 5)))
        assertFalse(ok(OptimizerJob.CHAT, chat.copy(tokensPerSecond = 7.9)))
        assertTrue(ComfortLimits.correct(OptimizerJob.CHAT, chat.copy(tokensPerSecond = 1.0)))
        assertTrue(ok(OptimizerJob.ISOLATE_PART, ModelMetrics()))
    }

    @Test fun `a missing figure passes only in the test together`() {
        for (job in OptimizerJob.entries - OptimizerJob.ISOLATE_PART) {
            assertFalse(job.name, ok(job, ModelMetrics()))
            assertTrue(job.name, ComfortLimits.comfortable(job, ModelMetrics(), lenient = true))
        }
    }

    @Test fun `fast cores and thread counts come from the processor's own speeds`() {
        assertEquals(4, fastCores(listOf(1L, 1, 1, 1, 2, 2, 2, 3)))
        assertEquals(8, fastCores(List(8) { 2L }))
        assertEquals(4, fastCores(listOf(1L, 2, null, 2, 2, 2, 2, 2)))
        assertEquals(2, fastCores(listOf(null, null)))
        assertEquals(listOf(2), threadOptions(fastCores = 4, usual = 4))
        assertEquals(listOf(2, 4, 6, 7), threadOptions(fastCores = 7, usual = 8))
        assertEquals(emptyList<Int>(), threadOptions(fastCores = 2, usual = 2))
    }
}
