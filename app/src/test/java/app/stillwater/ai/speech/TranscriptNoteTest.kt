package app.stillwater.ai.speech

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptNoteTest {
    @Test fun `timestamps read mm-ss, and h-mm-ss from an hour on`() {
        assertEquals("[00:00]", TranscriptNote.timestamp(0))
        assertEquals("[00:07]", TranscriptNote.timestamp(7_999))
        assertEquals("[01:05]", TranscriptNote.timestamp(65_000))
        assertEquals("[59:59]", TranscriptNote.timestamp(3_599_000))
        assertEquals("[1:00:00]", TranscriptNote.timestamp(3_600_000))
        assertEquals("[2:03:04]", TranscriptNote.timestamp(7_384_000))
        assertEquals("[00:00]", TranscriptNote.timestamp(-5))
    }

    @Test fun `the note has a heading and one timed paragraph per segment`() {
        val note = TranscriptNote.markdown(
            "Lecture",
            listOf(
                TranscriptSegment(0, 4_000, " Welcome, everyone."),
                TranscriptSegment(4_000, 5_000, "   "),
                TranscriptSegment(65_200, 70_000, "First, the\nadagio."),
            ),
        )
        assertEquals(
            "# Lecture — transcript\n\n[00:00] Welcome, everyone.\n\n[01:05] First, the adagio.\n",
            note,
        )
        assertEquals("Lecture — transcript", TranscriptNote.title("Lecture"))
    }

    @Test fun `a recording without speech says so`() {
        assertEquals(
            "# Rehearsal — transcript\n\n_No speech was recognised._\n",
            TranscriptNote.markdown("Rehearsal", emptyList()),
        )
    }
}
