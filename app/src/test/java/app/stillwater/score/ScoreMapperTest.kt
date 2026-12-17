package app.stillwater.score

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sin

/** Synthetic pages of music with known bar lines and notes, drawn the way [StaffFinderTest] draws staves. */
class ScoreMapperTest {
    private val gap = 12.0

    /** One drawn note: x on the page, height in half gaps above the bottom line, filled or hollow, with a stem. */
    private data class Drawn(val x: Int, val step: Int, val hollow: Boolean = false, val stem: Boolean = true)

    /** A line of music to draw: its centre row, bar line xs and notes. */
    private data class Line(val centre: Int, val bars: List<Int>, val notes: List<Drawn>, val timeSignature: Boolean = false)

    private class Page(val image: GrayImage, val centreAt: (line: Int, x: Double) -> Double)

    private fun page(lines: List<Line>, w: Int = 1200, h: Int = 520, slope: Double = 0.0, curl: Double = 0.0): Page {
        val px = IntArray(w * h) { 255 }
        fun c(line: Line, x: Double) = line.centre + slope * (x - w / 2) + curl * sin(PI * x / w)
        fun dot(x: Int, y: Int) { if (x in 0 until w && y in 0 until h) px[y * w + x] = 0 }
        for (line in lines) {
            for (x in 60 until 1140) for (k in -2..2) dot(x, (c(line, x.toDouble()) + k * gap).roundToInt())
            // A clef: a tall thin stroke with a loop, poking out above and below the staff.
            for (x in 72 until 78) for (y in (c(line, 75.0) - 3.5 * gap).toInt()..(c(line, 75.0) + 3 * gap).toInt()) dot(x, y)
            ellipse(::dot, 80, c(line, 80.0) + gap, gap * 0.8, gap * 0.8, hollow = true)
            if (line.timeSignature) for (k in listOf(-1, 1)) {
                for (x in 110 until 121) for (y in (c(line, 115.0) + k * gap - gap * 0.8).toInt()..(c(line, 115.0) + k * gap + gap * 0.8).toInt()) dot(x, y)
            }
            for (b in line.bars) for (x in b until b + 2) {
                for (y in (c(line, x.toDouble()) - 2 * gap).roundToInt()..(c(line, x.toDouble()) + 2 * gap).roundToInt()) dot(x, y)
            }
            for (n in line.notes) {
                val cy = c(line, n.x.toDouble()) + 2 * gap - n.step * gap / 2
                ellipse(::dot, n.x, cy, gap * 0.6, gap * 0.45, n.hollow)
                if (n.stem) {
                    val sx = (n.x + gap * 0.55).roundToInt()
                    for (x in sx - 1..sx) for (y in (cy - 3.5 * gap).roundToInt()..cy.roundToInt()) dot(x, y)
                }
            }
        }
        return Page(GrayImage(w, h, px)) { i, x -> c(lines[i], x) }
    }

    private fun ellipse(dot: (Int, Int) -> Unit, cx: Int, cy: Double, rx: Double, ry: Double, hollow: Boolean) {
        for (y in (cy - ry).toInt() - 1..(cy + ry).toInt() + 1) for (x in (cx - rx).toInt() - 1..(cx + rx).toInt() + 1) {
            val d = ((x - cx) / rx).let { it * it } + ((y - cy) / ry).let { it * it }
            val inner = ((x - cx) / (rx * 0.55)).let { it * it } + ((y - cy) / (ry * 0.55)).let { it * it }
            if (d <= 1 && (!hollow || inner > 1)) dot(x, y)
        }
    }

    // Line 1: |G A B c|d e f g|   Line 2: c2 B A|G4|]   (treble: E4 is step 0)
    private val line1 = Line(150, listOf(600, 1130), listOf(
        Drawn(200, 2), Drawn(300, 3), Drawn(400, 4), Drawn(500, 5),
        Drawn(680, 6), Drawn(780, 7), Drawn(880, 8), Drawn(980, 9),
    ), timeSignature = true)
    private val line2 = Line(360, listOf(600, 1130), listOf(
        Drawn(200, 5, hollow = true), Drawn(350, 4), Drawn(470, 3),
        Drawn(800, 2, hollow = true, stem = false),
    ))
    private val abc = listOf("L:1/4\nM:4/4\nK:C\n|G A B c|d e f g|", "c2 B A|G4|]")
    private val drawnXs = listOf(listOf(200, 300, 400, 500), listOf(680, 780, 880, 980), listOf(200, 350, 470), listOf(800))

    private fun convert(p: Page, replies: List<String> = abc): ScoreDraft = runBlocking {
        val queue = ArrayDeque(replies)
        ScoreConverter({ _, _ -> queue.removeFirst() }) { _, _ -> byteArrayOf(1) }.convert(1, "Test", { p.image })
    }

    @Test fun `finds bar lines and noteheads in a straightened line, not the clef, stems or time signature`() {
        val p = page(listOf(line1, line2))
        val clean = PageCleanup.normalize(p.image)
        val staves = StaffFinder.find(clean)
        assertEquals(2, staves.size)
        val found = (0..1).map { i ->
            ScoreMapper.detect(StaffFinder.straighten(clean, staves, i), staves[i].gap, StaffFinder.window(staves, i).first) to staves[i].x0
        }
        val (first, x0) = found[0]
        assertEquals(listOf(600, 1130), first.bars.map { (it.left + x0).roundToInt() / 10 * 10 })
        val heads = first.heads.map { it.x + x0 }.filter { it > 150 }
        assertEquals(8, heads.size)
        heads.zip(drawnXs[0] + drawnXs[1]).forEach { (found, drawn) -> assertEquals(drawn.toDouble(), found, gap / 2) }
        assertEquals("hollow heads count too", 4, found[1].first.heads.count { it.x + found[1].second > 150 })
    }

    @Test fun `a converted page maps every note to where it is printed`() {
        val p = page(listOf(line1, line2))
        val draft = convert(p)
        val map = assertNotNull(draft.map).let { draft.map!! }
        assertEquals(4, map.measures.size)
        assertEquals(listOf(Tracking.NOTE, Tracking.NOTE, Tracking.NOTE, Tracking.NOTE), map.measures.map { it.level })
        assertEquals(listOf(0, 0, 1, 1), map.measures.map { it.line })
        map.measures.forEachIndexed { m, measure ->
            val exact = measure.notes.filter { it.exact }
            assertEquals(drawnXs[m].size, exact.size)
            exact.zip(drawnXs[m]).forEach { (n, x) -> assertEquals("measure $m", x.toDouble(), n.x, gap / 2) }
        }
        // The map is stored in the MusicXML itself, which still parses.
        assertEquals(map, ScoreMap.extract(draft.musicXml))
        assertEquals(4, MusicXmlScore.parse(draft.musicXml).measureTimes().size)
    }

    @Test fun `a tilted and curved photo maps back onto the page through the staff curve`() {
        val p = page(listOf(line1, line2), slope = Math.tan(1.5 * PI / 180), curl = 10.0)
        val draft = convert(p)
        val map = draft.map!!
        assertTrue(map.measures.map { it.level }.toString(), map.measures.all { it.level == Tracking.NOTE })
        // The third note of bar 2 is placed where it is drawn.
        assertEquals(880.0, map.measures[1].notes.first { abs(it.onset - 0.5) < 1e-9 }.x, gap / 2)
    }

    @Test fun `a measure whose notes don't match the heads falls back to the measure`() {
        // The model read an extra note in bar 2.
        val draft = convert(page(listOf(line1, line2)), listOf("L:1/4\nM:4/4\nK:C\n|G A B c|d e f g/ g/|", "c2 B A|G4|]"))
        val levels = draft.map!!.measures.map { it.level }
        assertEquals(listOf(Tracking.NOTE, Tracking.MEASURE, Tracking.NOTE, Tracking.NOTE), levels)
        val m = draft.map!!.measures[1]
        assertEquals(600.0, m.start!!, gap)
        assertEquals(1130.0, m.end!!, gap)
    }

    @Test fun `wrong pitches demote the measure even when the counts match`() {
        // Same rhythm, but bar 2's last note read a fifth too low. (The line's common offset absorbs a different clef,
        // so only notes that disagree with the rest of their line are caught.)
        val draft = convert(page(listOf(line1, line2)), listOf("L:1/4\nM:4/4\nK:C\n|G A B c|d e f c|", "c2 B A|G4|]"))
        assertEquals(Tracking.NOTE, draft.map!!.measures[0].level)
        assertEquals(Tracking.MEASURE, draft.map!!.measures[1].level)
    }

    @Test fun `a line whose bar lines don't match its measures is tracked by line only`() {
        // Three measures read from a line that shows two.
        val draft = convert(page(listOf(line1, line2)), listOf("L:1/4\nM:4/4\nK:C\n|G A B c|d e f g|", "c2 B A|G2 z2|G4|]"))
        assertEquals(listOf(Tracking.NOTE, Tracking.NOTE, Tracking.LINE, Tracking.LINE, Tracking.LINE), draft.map!!.measures.map { it.level })
    }

    @Test fun `line ranges say which measures each fragment became`() {
        val r = AbcToMusicXml.convert(listOf("T:x", "L:1/4\nK:C\n|C D E F|G A B c|", "d e f g|]"))
        assertEquals(listOf(0 until 0, 0 until 2, 2 until 3), r.lines)
        // A measure that runs on into the next fragment belongs to the first.
        val run = AbcToMusicXml.convert(listOf("L:1/4\nK:C\n|C D E F|G A", "B c|d e f g|]"))
        assertEquals(listOf(0 until 2, 2 until 3), run.lines)
    }

    @Test fun `the map survives a round trip through the MusicXML, and replaces an older one`() {
        val xml = AbcToMusicXml.convert("L:1/4\nK:C\n|C D E F|").musicXml
        val a = ScoreMap(pages = listOf(MapPage(0, 10, 20, emptyList())), measures = listOf(MapMeasure(0, -1, Tracking.NONE, shape = "a&b<\"")))
        val b = a.copy(measures = listOf(MapMeasure(0, 0, Tracking.LINE)))
        val once = ScoreMap.embed(xml, a)
        assertEquals(a, ScoreMap.extract(once))
        val twice = ScoreMap.embed(once, b)
        assertEquals(b, ScoreMap.extract(twice))
        assertEquals(1, Regex("stillwater-score-map").findAll(twice).count())
        assertEquals(1, MusicXmlScore.parse(twice).measureTimes().size)
        assertTrue(abs(MusicXmlScore.parse(twice).notes().size - 4) == 0)
    }
}
