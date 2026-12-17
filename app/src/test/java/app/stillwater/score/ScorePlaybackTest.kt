package app.stillwater.score

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScorePlaybackTest {
    /** A one-part score (divisions 6); [measures] are the inner XML of each `<measure>`, the first gets the attributes. */
    private fun score(vararg measures: String, time: String = "<beats>4</beats><beat-type>4</beat-type>", transpose: String = ""): MusicXmlScore {
        val body = measures.mapIndexed { i, m ->
            val attrs = if (i == 0) "<attributes><divisions>6</divisions><time>$time</time>$transpose</attributes>" else ""
            "<measure number=\"${i + 1}\">$attrs$m</measure>"
        }.joinToString("")
        return MusicXmlScore.parse(
            "<?xml version=\"1.0\"?><score-partwise version=\"4.0\"><part-list><score-part id=\"P1\"><part-name>X</part-name></score-part>" +
                "</part-list><part id=\"P1\">$body</part></score-partwise>",
        )
    }

    private fun note(step: Char, octave: Int, dur: Int, extra: String = "", alter: Int = 0) =
        "<note><pitch><step>$step</step>${if (alter != 0) "<alter>$alter</alter>" else ""}<octave>$octave</octave></pitch><duration>$dur</duration>$extra</note>"

    private fun rest(dur: Int) = "<note><rest/><duration>$dur</duration></note>"

    private val tieStart = "<tie type=\"start\"/>"
    private val tieStop = "<tie type=\"stop\"/>"

    @Test fun `quarter notes last a beat at the chosen tempo`() {
        val s = score(note('C', 4, 6) + note('D', 4, 6) + note('E', 4, 6) + note('F', 4, 6))
        assertEquals(listOf(0L, 500, 1000, 1500), ScorePlayback.events(s, 120).map { it.startMs })
        assertEquals(setOf(500L), ScorePlayback.events(s, 120).map { it.durationMs }.toSet())
        assertEquals(setOf(1000L), ScorePlayback.events(s, 60).map { it.durationMs }.toSet())
        assertEquals(listOf(60, 62, 64, 65), ScorePlayback.events(s, 100).map { it.midi })
    }

    @Test fun `dots lengthen a note and the next one follows`() {
        val s = score(note('C', 4, 9, "<dot/>") + note('D', 4, 3) + rest(12))
        val e = ScorePlayback.events(s, 60)
        assertEquals(listOf(0L to 1500L, 1500L to 500L), e.map { it.startMs to it.durationMs })
    }

    @Test fun `a triplet fits three notes in one beat`() {
        val tm = "<time-modification><actual-notes>3</actual-notes><normal-notes>2</normal-notes></time-modification>"
        val s = score(note('C', 4, 2, tm) + note('D', 4, 2, tm) + note('E', 4, 2, tm) + note('F', 4, 6) + rest(12))
        val e = ScorePlayback.events(s, 60)
        assertEquals(listOf(0L, 333, 667, 1000), e.map { it.startMs })
        assertEquals(333L, e[0].durationMs)
    }

    @Test fun `rests are silent but keep time`() {
        val s = score(rest(6) + note('G', 4, 6) + rest(12))
        val e = ScorePlayback.events(s, 60)
        assertEquals(1, e.size)
        assertEquals(1000L, e[0].startMs)
    }

    @Test fun `tied notes of one pitch become one long tone, even across the barline`() {
        val tied = score(note('C', 4, 24, tieStart), note('C', 4, 24, tieStop))
        val t = ScorePlayback.events(tied, 60)
        assertEquals(1, t.size)
        assertEquals(8000L, t[0].durationMs)
        // Same pitch without a tie is repeated, and a tie to another pitch isn't merged.
        assertEquals(2, ScorePlayback.events(score(note('C', 4, 24), note('C', 4, 24)), 60).size)
        assertEquals(2, ScorePlayback.events(score(note('C', 4, 24, tieStart), note('D', 4, 24)), 60).size)
        // A chain of three.
        val chain = score(note('C', 4, 12, tieStart) + note('C', 4, 12, tieStop + tieStart), note('C', 4, 24, tieStop))
        assertEquals(listOf(8000L), ScorePlayback.events(chain, 60).map { it.durationMs })
    }

    @Test fun `a transposing part sounds at concert pitch unless written pitch is asked for`() {
        val t = "<transpose><diatonic>-1</diatonic><chromatic>-2</chromatic></transpose>"
        val s = score(note('C', 5, 24), transpose = t) // written C5 on a B-flat instrument
        assertEquals(70, ScorePlayback.events(s, 60).single().midi) // B-flat 4
        assertEquals(72, ScorePlayback.events(s, 60, concert = false).single().midi)
        val tenor = score(note('C', 5, 24), transpose = "<transpose><diatonic>-1</diatonic><chromatic>-2</chromatic><octave-change>-1</octave-change></transpose>")
        assertEquals(58, ScorePlayback.events(tenor, 60).single().midi)
    }

    @Test fun `accidentals are in the pitch`() {
        val s = score(note('F', 4, 24, alter = 1))
        assertEquals(66, ScorePlayback.events(s, 60).single().midi)
    }

    @Test fun `playback can start at a later measure`() {
        val s = score(note('C', 4, 24), note('D', 4, 24), note('E', 4, 24))
        val e = ScorePlayback.events(s, 60, fromMeasure = 1)
        assertEquals(listOf(62 to 0L, 64 to 4000L), e.map { it.midi to it.startMs })
    }

    @Test fun `the count-in clicks every beat with an accent on beat one, in the metre`() {
        val s = score(note('C', 4, 18), note('D', 4, 18), time = "<beats>3</beats><beat-type>4</beat-type>")
        val p = ScorePlayback.plan(s, 120, countIn = true)
        assertEquals(listOf(0L, 500, 1000), p.clicks.map { it.startMs })
        assertEquals(listOf(true, false, false), p.clicks.map { it.accent })
        val eighths = score(note('C', 4, 18), time = "<beats>6</beats><beat-type>8</beat-type>")
        assertEquals(6, ScorePlayback.plan(eighths, 120, countIn = true).clicks.size)
    }

    @Test fun `a count-in is one bar of clicks before everything else`() {
        val s = score(note('C', 4, 24), note('D', 4, 24))
        val p = ScorePlayback.plan(s, 120, countIn = true)
        assertEquals(2000L, p.countInMs)
        assertEquals(listOf(0L, 500, 1000, 1500), p.clicks.map { it.startMs })
        assertEquals(2000L, p.tones[0].startMs)
        assertEquals(6000L, p.totalMs)
        assertEquals(2000L, p.steps[0].startMs)
        assertNull(ScorePlayback.stepAt(p.steps, 1999))
        assertEquals(1, ScorePlayback.stepAt(p.steps, 4500)!!.measure)
    }

    @Test fun `the synth is silent for muted notes and sounds tones and clicks`() {
        val s = score(note('A', 4, 24))
        val p = ScorePlayback.plan(s, 120, countIn = false)
        assertTrue(ScoreSynth.render(p, notes = false).all { it.toInt() == 0 })
        val pcm = ScoreSynth.render(p)
        assertTrue(pcm.any { it.toInt() != 0 })
        assertTrue(pcm.size >= 2 * ScoreSynth.SAMPLE_RATE)
        val clicks = ScorePlayback.plan(s, 120, countIn = true)
        assertTrue(ScoreSynth.render(clicks, notes = false).any { it.toInt() != 0 })
    }

    private class FakePlayer : PcmPlayer {
        var stopped = 0
        var paused = false
        var pos = 0L
        var done: () -> Unit = {}
        override fun start(pcm: ShortArray, onDone: () -> Unit) { done = onDone }
        override fun pause() { paused = true }
        override fun resume() { paused = false }
        override fun stop() { stopped++ }
        override fun positionMs() = pos
    }

    @Test fun `the player pauses, resumes, tracks the note and stops when the audio ends`() {
        val audio = FakePlayer()
        val player = ScorePlayer(audio)
        val plan = ScorePlayback.plan(score(note('C', 4, 24), note('D', 4, 24)), 120, countIn = false)
        var finished = false
        player.play(plan, notes = true) { finished = true }
        assertEquals(ScorePlayer.State.PLAYING, player.state)
        audio.pos = 2500
        assertEquals(1, player.current()!!.measure)
        player.pause()
        assertTrue(audio.paused)
        assertEquals(ScorePlayer.State.PAUSED, player.state)
        player.resume()
        assertEquals(ScorePlayer.State.PLAYING, player.state)
        audio.done()
        assertTrue(finished)
        assertEquals(ScorePlayer.State.STOPPED, player.state)
        assertNull(player.current())
        player.stop()
        assertEquals(1, audio.stopped)
    }
}
