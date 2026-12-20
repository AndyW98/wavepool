package app.stillwater.ai.diff

/** What one line of a unified diff is. [META] covers `\ No newline at end of file` and other non-content notes. */
enum class DiffLineKind { CONTEXT, ADDED, DELETED, META }

/** One line inside a [DiffHunk] with its old and new line numbers (null on the side where it doesn't exist). */
data class DiffLine(
    val kind: DiffLineKind,
    val text: String,
    val oldLine: Int? = null,
    val newLine: Int? = null,
)

/** One `@@ -oldStart,oldCount +newStart,newCount @@` hunk. [header] is the original header line for display. */
data class DiffHunk(
    val oldStart: Int,
    val oldCount: Int,
    val newStart: Int,
    val newCount: Int,
    val header: String,
    val lines: List<DiffLine>,
)

/**
 * #104: the parsed diff for one file. [binary] and [tooLarge] are the safe fallback states where no lines are
 * kept; [combined] marks a combined (`diff --cc`/`@@@`) diff for a conflicted file. [meta] holds header lines
 * such as mode changes, rename/copy headers and the index line.
 */
data class DiffFile(
    val path: String = "",
    val oldPath: String? = null,
    val hunks: List<DiffHunk> = emptyList(),
    val meta: List<String> = emptyList(),
    val additions: Int = 0,
    val deletions: Int = 0,
    val binary: Boolean = false,
    val tooLarge: Boolean = false,
    val combined: Boolean = false,
) {
    val hasText: Boolean get() = hunks.isNotEmpty()
}

/** One row of the side-by-side view: old-side line on the left, new-side line on the right (either may be null). */
data class SideBySideRow(val left: DiffLine?, val right: DiffLine?)

/**
 * Pairs deletions and additions within one hunk for the side-by-side view: a change block's k-th deletion sits
 * beside its k-th addition, with null on the shorter side. Context lines appear on both sides (their old and
 * new numbers differ); meta lines get a left-only row so they span the row in the UI.
 */
fun sideBySideRows(hunk: DiffHunk): List<SideBySideRow> {
    val rows = mutableListOf<SideBySideRow>()
    val lines = hunk.lines
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        when (line.kind) {
            DiffLineKind.CONTEXT -> {
                rows += SideBySideRow(line, line)
                i++
            }
            DiffLineKind.META -> {
                rows += SideBySideRow(line, null)
                i++
            }
            DiffLineKind.DELETED, DiffLineKind.ADDED -> {
                val removed = mutableListOf<DiffLine>()
                val added = mutableListOf<DiffLine>()
                while (i < lines.size &&
                    (lines[i].kind == DiffLineKind.DELETED || lines[i].kind == DiffLineKind.ADDED)
                ) {
                    val item = lines[i]
                    if (item.kind == DiffLineKind.DELETED) removed += item else added += item
                    i++
                }
                val count = maxOf(removed.size, added.size)
                for (n in 0 until count) {
                    rows += SideBySideRow(removed.getOrNull(n), added.getOrNull(n))
                }
            }
        }
    }
    return rows
}
