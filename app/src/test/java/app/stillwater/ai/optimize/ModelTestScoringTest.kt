package app.stillwater.ai.optimize

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class ModelTestScoringTest {
    private val rate = 16_000
    private fun tone(ms: Int, level: Float = 0.5f) = FloatArray(rate * ms / 1_000) { (sin(it * 0.2) * level).toFloat() }
    private fun quiet(ms: Int) = FloatArray(rate * ms / 1_000) { if (it % 2 == 0) 0.0002f else -0.0002f }

    @Test fun `first sound comes after leading silence`() {
        assertEquals(500L, leadingSilenceMs(quiet(500) + tone(1_000), rate))
        assertEquals(0L, leadingSilenceMs(tone(1_000), rate))
        assertNull(leadingSilenceMs(quiet(500), rate))
        assertNull(leadingSilenceMs(FloatArray(0), rate))
    }

    @Test fun `silence at the ends and long pauses don't count as speech`() {
        assertEquals(2_000L, audibleMs(quiet(1_000) + tone(1_000) + quiet(600) + tone(1_000) + quiet(1_000), rate))
        // A short gap between words does.
        assertEquals(2_100L, audibleMs(tone(1_000) + quiet(100) + tone(1_000), rate))
        assertEquals(0L, audibleMs(quiet(1_000), rate))
    }

    @Test fun `a sentence heard to its end passes, also with misheard words`() {
        val said = "Your bus leaves at 7:45, so there's time for coffee."
        assertTrue(reachedLastWords(said, "Your bus leaves at 7.45, so there's time for coffee."))
        assertTrue(reachedLastWords(said, "Your boss leaves at seven forty five so there is time for toffee"))
        assertTrue(reachedLastWords(said, "your bus leaves at 745 so there's time for tea"))
        assertTrue(reachedLastWords("A light wind in the afternoon.", "a light wind in the after noon"))
        assertTrue(reachedLastWords(said, "Your bus leaves at 7:45, so there's time for coffee. Thank you."))
    }

    @Test fun `a sentence cut off before its end fails`() {
        val said = "Shall I read you the news first?"
        assertFalse(reachedLastWords(said, "Shall I read you the news"))
        assertFalse(reachedLastWords(said, "Shall I read you"))
        assertFalse(reachedLastWords(said, "Shall"))
        assertFalse(reachedLastWords(said, ""))
        assertFalse(reachedLastWords(said, "completely other sounds were made over here"))
    }

    @Test fun `an answer has to be there as whole words`() {
        assertTrue(answersWith("The answer is 12.", listOf("12", "twelve")))
        assertTrue(answersWith("Twelve!", listOf("12", "twelve")))
        assertFalse(answersWith("120", listOf("12")))
        assertFalse(answersWith("", listOf("12")))
    }

    @Test fun `writing speed leaves out the wait for the first word`() {
        assertEquals(10.0, tokensPerSecond(listOf(ReplyTiming(5_000, 6_000, 11), ReplyTiming(100, 1_100, 11)))!!, 0.001)
        assertNull(tokensPerSecond(listOf(ReplyTiming(100, 100, 1))))
        assertNull(tokensPerSecond(emptyList()))
    }

    @Test fun `a song's time follows from the clip's`() {
        assertEquals(360_000L, songEstimateMs(ModelMetrics(realTimeFactor = 1.5), 240_000))
        assertNull(songEstimateMs(ModelMetrics(), 240_000))
    }

    @Test fun `tests pause while the app is closed when the screen changes times by more than a tenth`() {
        fun took(ms: Long?) = ModelMetrics(totalMs = ms)
        assertFalse(screenOffChangesResults(took(1_000), took(1_100)))
        assertTrue(screenOffChangesResults(took(1_000), took(1_101)))
        assertTrue(screenOffChangesResults(took(1_000), took(880)))
        assertTrue(screenOffChangesResults(took(1_000), took(null)))
    }

    @Test fun `peak memory is read from the process status`() {
        assertEquals(2_048L * 1_024, peakResidentBytes("Name:\tx\nVmPeak:\t  9999 kB\nVmHWM:\t    2048 kB\nVmRSS:\t 10 kB\n"))
        assertNull(peakResidentBytes("Name:\tx\n"))
    }
}
