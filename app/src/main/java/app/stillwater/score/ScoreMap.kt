package app.stillwater.score

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/**
 * How precisely a measure can be followed on the original page (#75). [NOTE]: each note's position is known.
 * [MEASURE]: the measure's span on its line is known, its notes aren't. [LINE]: only the line it is on. [NONE]: not
 * on any line that was found.
 */
@Serializable
enum class Tracking { NOTE, MEASURE, LINE, NONE }

/**
 * Where the music of a converted score is on its original pages (#75): page → line (the staff geometry
 * [StaffFinder] found) → measures (x span) → notes (x, onset). Made while converting, with no extra AI requests,
 * and kept inside the MusicXML it belongs to ([embed]/[extract]). Coordinates are pixels of the page image the
 * conversion read ([MapPage.w] × [MapPage.h]); viewers scale them to whatever size they draw the page.
 */
@Serializable
data class ScoreMap(
    @SerialName("v") val version: Int = VERSION,
    val pages: List<MapPage>,
    /** One per MusicXML measure, in order. */
    val measures: List<MapMeasure>,
) {
    companion object {
        const val VERSION = 1
        private const val FIELD = "stillwater-score-map"
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

        fun decode(text: String): ScoreMap? = runCatching { json.decodeFromString(serializer(), text) }.getOrNull()
        fun encode(map: ScoreMap): String = json.encodeToString(serializer(), map)

        /**
         * [xml] with [map] stored in its `<identification>` as a `<miscellaneous-field>` (valid MusicXML that other
         * apps ignore). Kept there, the map travels with the file into backups and versions and is deleted with it.
         */
        fun embed(xml: String, map: ScoreMap): String {
            val field = "<miscellaneous><miscellaneous-field name=\"$FIELD\">${escape(encode(map))}</miscellaneous-field></miscellaneous>"
            val cleaned = xml.replace(Regex("""<miscellaneous-field name="$FIELD">.*?</miscellaneous-field>""", RegexOption.DOT_MATCHES_ALL), "")
                .replace("<miscellaneous></miscellaneous>", "")
            val close = cleaned.indexOf("</identification>")
            return if (close >= 0) cleaned.substring(0, close) + field + cleaned.substring(close)
            else {
                val partList = cleaned.indexOf("<part-list")
                if (partList < 0) cleaned else cleaned.substring(0, partList) + "<identification>$field</identification>\n  " + cleaned.substring(partList)
            }
        }

        /** The map stored in [xml] by [embed]; null when there is none or it can't be read. */
        fun extract(xml: String): ScoreMap? {
            val m = Regex("""<miscellaneous-field name="$FIELD">(.*?)</miscellaneous-field>""", RegexOption.DOT_MATCHES_ALL).find(xml) ?: return null
            return decode(unescape(m.groupValues[1]))
        }

        private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        private fun unescape(s: String) = s.replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">").replace("&apos;", "'").replace("&amp;", "&")

        /** Each measure's notes and rests as onsets (in 48ths of a quarter), so an edit that changes them is noticed. */
        fun shapes(score: MusicXmlScore): List<String> {
            val notes = score.notes().groupBy { it.measure }
            return List(score.measureTimes().size) { m ->
                notes[m].orEmpty().joinToString(",") { "${(it.onset * 192).roundToInt()}${if (it.isRest) "r" else "n"}" }
            }
        }
    }
}

/** One page of the source: its size and the lines (staves) found on it, top to bottom. */
@Serializable
data class MapPage(val page: Int, val w: Int, val h: Int, val lines: List<MapLine>)

/** A staff's geometry, as [Staff]: from x0 to x1, centre y = c0 + c1·x + c2·x², lines [gap] apart. */
@Serializable
data class MapLine(val x0: Int, val x1: Int, val c0: Double, val c1: Double, val c2: Double, val gap: Double) {
    fun centreAt(x: Double) = c0 + c1 * x + c2 * x * x

    companion object {
        fun of(s: Staff) = MapLine(s.x0, s.x1, s.c0, s.c1, s.c2, s.gap)
    }
}

/**
 * One MusicXML measure on the page: on line [line] of page [page] (-1: on no line found), from x [start] to [end]
 * (page pixels; null at [Tracking.LINE] or below), with [notes] placed when [level] is [Tracking.NOTE]. [shape] is
 * what the measure held when mapped ([ScoreMap.shapes]).
 */
@Serializable
data class MapMeasure(
    val page: Int,
    val line: Int,
    val level: Tracking,
    val start: Double? = null,
    val end: Double? = null,
    val notes: List<MapNote> = emptyList(),
    val shape: String = "",
)

/**
 * A note or rest at [onset] (whole notes into its measure) at page x [x]. [head] is its notehead's height in half
 * line gaps above the bottom staff line when one was found ([exact]); rests and unmatched notes are placed between
 * found notes by onset.
 */
@Serializable
data class MapNote(val onset: Double, val x: Double, val head: Int? = null, val exact: Boolean = false)
