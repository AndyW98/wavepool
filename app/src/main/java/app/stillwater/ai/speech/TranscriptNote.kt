package app.stillwater.ai.speech

/** The Markdown note a recording's transcript becomes (pure, so it's tested without an engine). */
object TranscriptNote {
    /** "Lecture — transcript". */
    fun title(recordingTitle: String): String = "$recordingTitle — transcript"

    /**
     * A heading, then one paragraph per segment with its start time: `[01:05] And then…`. Segments with no text
     * are left out; with none at all the note says so.
     */
    fun markdown(recordingTitle: String, segments: List<TranscriptSegment>): String = buildString {
        append("# ").append(title(recordingTitle)).append("\n\n")
        val lines = segments.mapNotNull { s -> s.text.trim().replace(Regex("\\s+"), " ").takeIf { it.isNotEmpty() }?.let { s.startMs to it } }
        if (lines.isEmpty()) {
            append("_No speech was recognised._\n")
        } else {
            lines.forEachIndexed { i, (start, text) ->
                if (i > 0) append('\n')
                append(timestamp(start)).append(' ').append(text).append('\n')
            }
        }
    }

    /** `[mm:ss]`, or `[h:mm:ss]` from an hour on. */
    fun timestamp(ms: Long): String {
        val total = (ms.coerceAtLeast(0L)) / 1000
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "[%d:%02d:%02d]".format(java.util.Locale.ROOT, h, m, s)
        else "[%02d:%02d]".format(java.util.Locale.ROOT, m, s)
    }
}
