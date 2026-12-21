package app.stillwater.ui.ai

import app.stillwater.ai.agent.AgentEvent
import app.stillwater.ai.agent.ContextBreakdown
import java.text.NumberFormat

/** One aligned label/value row of the context popover (#160). [muted] rows are caveats rather than measurements. */
internal data class ContextRow(val label: String, val value: String, val muted: Boolean = false)

/** The popover's rows: a summary and a breakdown. Only what the app measures is shown; the rest says "Unknown". */
internal data class ContextTable(
    val summary: List<ContextRow>,
    val breakdown: List<ContextRow>,
    val notes: List<String>,
    val warning: String?,
) {
    /** One line for screen readers: used of capacity and the percentage. */
    fun spoken(): String = summary.joinToString(". ") { "${it.label} ${it.value}" }
}

internal const val UNKNOWN = "Unknown"

internal fun contextTable(
    breakdown: ContextBreakdown,
    limit: Int?,
    stagedImages: Int,
    last: AgentEvent.Context?,
    format: NumberFormat = NumberFormat.getIntegerInstance(),
): ContextTable {
    val used = breakdown.total
    fun tokens(n: Long) = "~${format.format(n)}"
    val remaining = limit?.let { (it - used).coerceAtLeast(0) }
    val percent = limit?.takeIf { it > 0 }?.let { (used * 100.0 / it).toInt().coerceIn(0, 100) }
    val summary = listOf(
        ContextRow("Used", tokens(used)),
        ContextRow("Capacity", limit?.let { format.format(it) } ?: UNKNOWN),
        ContextRow("Remaining", remaining?.let { tokens(it) } ?: UNKNOWN),
        ContextRow("Percentage", percent?.let { "$it%" } ?: UNKNOWN),
    )
    val rows = buildList {
        add(ContextRow("Messages", tokens(breakdown.messages)))
        add(ContextRow("Instructions", tokens(breakdown.instructions)))
        add(ContextRow("Draft", tokens(breakdown.draft)))
        // Tool definitions and images are sent but their token cost isn't measured: say so instead of guessing.
        add(ContextRow(if (last != null) "Tools (${last.tools})" else "Tools", UNKNOWN))
        add(ContextRow(if (stagedImages > 0) "Images ($stagedImages)" else "Images", if (stagedImages > 0) UNKNOWN else "None"))
        last?.reportedTokens?.let { add(ContextRow("Server reported", format.format(it))) }
    }
    val notes = buildList {
        if (limit == null) add("Set the context window in connection settings.")
        add("~ marks an estimate of text only.")
    }
    return ContextTable(
        summary, rows, notes,
        warning = if (limit != null && used >= limit) "The text estimate meets or exceeds this model’s window." else null,
    )
}
