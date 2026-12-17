package app.stillwater.score

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Skipping bars where the played part only rests (#80): detection, the plan's timeline and the count-in. */
class SkipRestsTest {
    private fun score(vararg measures: String, extraAttrs: (Int) -> String = { "" }): MusicXmlScore {
        val body = measures.mapIndexed { i, m ->
            val attrs = if (i == 0) "<attributes><divisions>6</divisions><time><beats>4</beats><beat-type>4</beat-type></time>${extraAttrs(i)}</attributes>"
            else extraAttrs(i).let { if (it.isEmpty()) "" else "<attributes>$it</attributes>" }
            "<measure number=\"${i + 1}\">$attrs$m</measure>"
        }.joinToString("")
        return MusicXmlScore.parse(
            "<?xml version=\"1.0\"?><score-partwise version=\"4.0\"><part-list><score-part id=\"P1\"><part-name>X</part-name></score-part>" +
                "</part-list><part id=\"P1\">$body</part></score-partwise>",
        )
    }

    private fun note(step: Char, dur: Int = 24, extra: String = "") =
        "<note><pitch><step>$step</step><octave>4</octave></pitch><duration>$dur</duration>$extra</note>"

    private val wholeRest = "<note><rest measure=\"yes\"/><duration>24</duration></note>"
    private val quarterRests = (1..4).joinToString("") { "<note><rest/><duration>6</duration></note>" }
    private val tieStart = "<tie type=\"start\"/>"

    private fun plan(s: MusicXmlScore, from: Int = 0, skip: Boolean = true, countIn: Boolean = false) =
        ScorePlayback.plan(s, 120, fromMeasure = from, countIn = countIn, skipRests = skip)

    @Test fun `whole-measure rests, rest runs and empty bars are rest-only, bars with a note are not`() {
        val s = score(note('C'), wholeRest, quarterRests, "", note('D'))
        assertEquals(setOf(1, 2, 3), ScorePlayback.restOnlyMeasures(s))
    }

    @Test fun `multi-measure rests (a multiple-rest run of whole-bar rests) are rest-only`() {
        val s = score(note('C'), "<attributes><measure-style><multiple-rest>3</multiple-rest></measure-style></attributes>$wholeRest", wholeRest, wholeRest, note('E'))
        assertEquals(setOf(1, 2, 3), ScorePlayback.restOnlyMeasures(s))
    }

    @Test fun `a bar still sounding a tied note is not skipped`() {
        // Bar 2 is only a rest on paper, but bar 1 ends in a note tied onward: it keeps sounding, so it is played.
        val s = score(note('C', 24, tieStart), wholeRest, note('D'))
        assertEquals(emptySet<Int>(), ScorePlayback.restOnlyMeasures(s))
        // A tie that ended before the rest bar doesn't hold it.
        val ended = score(note('C', 24, "<tie type=\"stop\"/>"), wholeRest)
        assertEquals(setOf(1), ScorePlayback.restOnlyMeasures(ended))
    }

    @Test fun `with skipping off the plan is unchanged`() {
        val s = score(note('C'), wholeRest, note('D'))
        val off = plan(s, skip = false)
        assertEquals(listOf(0L, 4000L), off.tones.map { it.startMs })
        assertEquals(6000L, off.totalMs)
    }

    @Test fun `skipped bars drop out and one bar of clicks leads the next playing bar`() {
        // 120 bpm: a 4/4 bar is 2000 ms.
        val s = score(note('C'), wholeRest, wholeRest, note('D'))
        val p = plan(s)
        assertEquals(listOf(0L, 4000L), p.tones.map { it.startMs }) // bar 1 (0..2000), a bar of clicks, then bar 4
        // The highlight: bar 1's notes, then (from the click bar) the coming entry in bar 4.
        assertEquals(listOf(0, 3), p.steps.map { it.measure }.distinct())
        assertEquals(2000L, p.steps.first { it.measure == 3 }.startMs)
        // The count-in bar's clicks: 4 beats from 2000 ms, accent on the first.
        assertEquals(listOf(2000L, 2500, 3000, 3500), p.clicks.map { it.startMs })
        assertEquals(listOf(true, false, false, false), p.clicks.map { it.accent })
        assertEquals(6000L, p.totalMs)
    }

    @Test fun `only the count-in bar before a re-entry clicks`() {
        val s = score(note('C'), wholeRest, note('D'))
        assertEquals(4, plan(s).clicks.size)
    }

    @Test fun `rests at the end are not played`() {
        val s = score(note('C'), note('D'), wholeRest, wholeRest)
        val p = plan(s)
        assertEquals(4000L, p.totalMs)
        assertTrue(p.steps.none { it.measure >= 2 })
    }

    @Test fun `leading rests are skipped and the first playing bar gets a count-in`() {
        val s = score(wholeRest, wholeRest, note('E'))
        val p = plan(s)
        assertEquals(2000L, p.countInMs)
        assertEquals(listOf(2000L), p.tones.map { it.startMs })
        assertEquals(listOf(0L, 500, 1000, 1500), p.clicks.map { it.startMs })
        assertEquals(2, p.steps.first().measure)
        assertEquals(4000L, p.totalMs)
    }

    @Test fun `starting inside a rest run begins at the next playing bar`() {
        val s = score(note('C'), wholeRest, wholeRest, note('D'), note('E'))
        val p = plan(s, from = 1)
        assertEquals(2000L, p.countInMs)
        assertEquals(listOf(2000L, 4000L), p.tones.map { it.startMs })
        assertEquals(listOf(3, 4), p.steps.map { it.measure }.distinct())
    }

    @Test fun `starting at a playing bar after skipping on has no extra count-in unless asked`() {
        val s = score(note('C'), wholeRest, note('D'))
        val p = plan(s, from = 2)
        assertEquals(0L, p.countInMs)
        assertEquals(listOf(0L), p.tones.map { it.startMs })
        assertEquals(2000L, plan(s, from = 2, countIn = true).countInMs)
    }

    @Test fun `a score that is nothing but rests plays nothing when skipping`() {
        val s = score(wholeRest, wholeRest)
        val p = plan(s)
        assertEquals(0L, p.totalMs)
        assertTrue(p.tones.isEmpty())
        assertTrue(plan(s, skip = false).totalMs > 0L)
    }

    @Test fun `the highlight points at the coming bar during the count-in click bar`() {
        val s = score(note('C'), wholeRest, note('D'))
        val p = plan(s)
        // At 2000 ms the click bar starts: the next entry (bar 3) is already highlighted.
        assertEquals(2, ScorePlayback.stepAt(p.steps, 2100)!!.measure)
        assertEquals(0, ScorePlayback.stepAt(p.steps, 1999)!!.measure)
    }
}
