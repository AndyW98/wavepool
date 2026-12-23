package app.stillwater.ui.settings

import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.optimize.JobOutcome
import app.stillwater.ai.optimize.JobVerdict
import app.stillwater.ai.optimize.ModelMetrics
import app.stillwater.ai.optimize.ModelTestResult
import app.stillwater.ai.optimize.OptimizerPause
import app.stillwater.ai.optimize.OptimizerStage
import app.stillwater.ai.optimize.OptimizerState
import app.stillwater.ai.optimize.OptimizerSummary
import app.stillwater.ai.optimize.TriedModel
import app.stillwater.ai.speech.OnDeviceVoices
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.SpeechSettings
import app.stillwater.testing.optimizerPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OptimizerTextTest {
    private fun running(stage: OptimizerStage, job: OptimizerJob? = null, model: Int = 0, models: Int = 0, pause: OptimizerPause? = null, done: Set<OptimizerJob> = emptySet()) =
        OptimizerState.Running(stage, job, model, models, pause = pause, done = done)

    @Test fun `every stage, job and pause has plain words`() {
        for (stage in OptimizerStage.entries) for (job in OptimizerJob.entries + null) for (pause in OptimizerPause.entries + null) {
            val state = running(stage, job, 1, 3, pause)
            assertPlain(headline(state) + " " + activity(state))
        }
        for (job in OptimizerJob.entries) for (verdict in JobVerdict.entries) {
            assertPlain(outcomeLine(JobOutcome(job, verdict, "Kokoro 82M", ModelMetrics(waitMs = 830, realTimeFactor = 1.4, tokensPerSecond = 11.0))))
        }
    }

    private fun assertPlain(text: String) {
        assertTrue(text.isNotBlank())
        for (jargon in listOf("Kokoro", "token", "RAM", "memory", "latency", "MB", "GB", "null")) assertFalse(text, text.contains(jargon))
    }

    @Test fun `the count says a job may need fewer tests`() {
        assertEquals("Testing 2 of up to 5", activity(running(OptimizerStage.TESTING, OptimizerJob.READ_ALOUD, 2, 5)))
        assertEquals("Downloading", activity(running(OptimizerStage.DOWNLOADING, OptimizerJob.ISOLATE_PART, 1, 1)))
    }

    @Test fun `time left is rounded`() {
        assertEquals("Working out how long this takes", remainingLabel(null))
        assertEquals("Less than a minute left", remainingLabel(59_000))
        assertEquals("About 2 minutes left", remainingLabel(61_000))
        assertEquals("About 25 minutes left", remainingLabel(24 * 60_000))
        assertEquals("About an hour left", remainingLabel(58 * 60_000))
        assertEquals("About 2 hours left", remainingLabel(110 * 60_000))
    }

    @Test fun `steps follow the run, and skipped jobs don't stay open at the end`() {
        val testing = steps(running(OptimizerStage.TESTING, OptimizerJob.READ_ALOUD, done = setOf(OptimizerJob.SPEAK_TO_ASSISTANT))).toMap()
        assertEquals(StepState.DONE, testing["Checking your device"])
        assertEquals(StepState.DONE, testing["Listening"])
        assertEquals(StepState.CURRENT, testing["Reading aloud"])
        assertEquals(StepState.WAITING, testing["Chat"])
        val together = steps(running(OptimizerStage.TOGETHER)).toMap()
        assertEquals(StepState.CURRENT, together["Everything together"])
        assertEquals(StepState.DONE, together["Chat"])
    }

    @Test fun `the finished card promises only what the run found`() {
        fun summary(vararg verdicts: JobVerdict) = OptimizerSummary(0, verdicts.mapIndexed { i, v -> JobOutcome(OptimizerJob.entries[i], v, null) }, true)
        assertEquals("Your AI now runs entirely on this device.", finishedText(summary(JobVerdict.WORKS, JobVerdict.KEPT_CUSTOM)).second)
        assertTrue(finishedText(summary(JobVerdict.WORKS, JobVerdict.SLOW)).second.contains("slow"))
        assertTrue(finishedText(summary(JobVerdict.WORKS, JobVerdict.OFF)).second.contains("off"))
        assertEquals("No AI fits this device", finishedText(summary(JobVerdict.OFF, JobVerdict.OFF)).first)
        assertEquals("No AI fits this device", finishedText(summary(JobVerdict.OFF, JobVerdict.KEPT_ANDROID)).first)
        assertFalse(finishedText(summary(JobVerdict.WORKS, JobVerdict.KEPT_ANDROID)).second.contains("entirely"))
    }

    @Test fun `isolating says how long a song takes, and off says why`() {
        assertTrue(outcomeLine(JobOutcome(OptimizerJob.ISOLATE_PART, JobVerdict.WORKS, "m", ModelMetrics(realTimeFactor = 1.4))).endsWith("about 6 minutes."))
        assertTrue(outcomeLine(JobOutcome(OptimizerJob.READ_ALOUD, JobVerdict.OFF, null)).contains("language"))
        val tried = listOf(TriedModel("m", ModelTestResult.Failed("x"), false))
        assertFalse(outcomeLine(JobOutcome(OptimizerJob.CHAT, JobVerdict.OFF, null, tried = tried)).contains("language"))
        assertTrue(outcomeLine(JobOutcome(OptimizerJob.READ_ALOUD, JobVerdict.OFF, null, tried = tried)).contains("language"))
        assertTrue(outcomeLine(JobOutcome(OptimizerJob.READ_ALOUD, JobVerdict.KEPT_ANDROID, "v", tried = tried)).contains("Android's own voice"))
    }

    @Test fun `freeing the room asked for is enough`() {
        assertEquals("1.4 GB", roomShortage(optimizerPlan(free = 6_050_000_000L)))
        assertEquals("20 MB", roomShortage(optimizerPlan(free = 7_389_000_000L)))
    }

    @Test fun `terms name their job and only known ones are summarised`() {
        assertEquals("reading aloud", jobFor(ModelRegistry.supertonic))
        assertTrue(termsSummary(ModelRegistry.supertonic)!!.contains("medical advice"))
        assertNull(termsSummary(ModelRegistry.kokoro))
        assertEquals("chat, listening and reading aloud", jobList(listOf(OptimizerJob.CHAT, OptimizerJob.SPEAK_TO_ASSISTANT, OptimizerJob.READ_ALOUD)))
    }

    @Test fun `next voice stays within the chosen model and wraps round`() {
        val speech = SpeechSettings(output = SpeechBackend.ON_DEVICE, onDeviceVoice = "voice-supertonic/10")
        assertEquals("voice-supertonic/1", nextVoice(speech)!!.onDeviceVoice)
        assertNull("one voice", nextVoice(speech.copy(onDeviceVoice = "voice-pocket/alba")))
        assertNull("not reading on this device", nextVoice(speech.copy(output = SpeechBackend.ANDROID)))
        val kokoro = OnDeviceVoices.of(UseCase.READ_ALOUD).choices().map { it.id }
        assertEquals(kokoro[1], nextVoice(speech.copy(onDeviceVoice = kokoro[0]))!!.onDeviceVoice)
    }
}
