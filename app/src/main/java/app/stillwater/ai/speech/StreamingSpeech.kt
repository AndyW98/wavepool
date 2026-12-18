package app.stillwater.ai.speech

import app.stillwater.ai.data.AiMessageEntity
import app.stillwater.ai.data.AiRole
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Splits a reply into speakable chunks while it streams in. [update] takes the whole reply so far (it only ever
 * grows) and returns the chunks that are now complete; [finish] returns the rest once the reply is done.
 *
 * Chunks end at sentence ends (not inside numbers like `3.5`, abbreviations like `e.g.` or `Dr.`, or list markers
 * like `1.`), at line ends, or, for a sentence longer than [maxChunkChars], at a clause or a space. The first chunk
 * may end at a clause (`, ; :`) so speech starts quickly. Markdown syntax, fenced code blocks, HTML tags and
 * links' URLs are not spoken; a link's text is.
 */
internal class SpeechChunker(
    private val firstChunkChars: Int = 60,
    private val maxChunkChars: Int = 220,
) {
    private var consumed = 0
    private var lineStart = true
    private var fence: String? = null
    private val pending = StringBuilder()
    private val breaks = sortedSetOf<Int>()
    private var spoken = false

    fun update(text: String): List<String> {
        if (text.length < consumed) consumed = text.length
        while (true) {
            val newline = text.indexOf('\n', consumed)
            if (newline < 0) break
            takeLine(text.substring(consumed, newline).trimEnd('\r'), complete = true)
            consumed = newline + 1
            lineStart = true
        }
        if (fence == null) {
            val partial = text.substring(consumed)
            val cut = safeCut(partial, lineStart, clauses = !spoken)
            if (cut > 0) {
                takeLine(partial.substring(0, cut), complete = false)
                consumed += cut
                lineStart = false
            }
        }
        return chunks(final = false)
    }

    /** Everything not yet returned, with the reply ending at [text] (or at what [update] last saw). */
    fun finish(text: String? = null): List<String> {
        val out = text?.let(::update).orEmpty().toMutableList()
        if (fence == null && text != null && consumed < text.length) {
            takeLine(text.substring(consumed), complete = true)
            consumed = text.length
        }
        return out + chunks(final = true)
    }

    private fun takeLine(raw: String, complete: Boolean) {
        val trimmed = raw.trim()
        if (lineStart) {
            val marker = FENCE.find(trimmed)?.value
            val open = fence
            if (open != null) {
                if (marker != null && marker.first() == open.first() && marker.length >= open.length && trimmed.length == marker.length) fence = null
                return
            }
            if (marker != null) {
                fence = marker
                markBreak()
                return
            }
        }
        val words = speakableMarkdown(raw, lineStart)
        if (words.isNotBlank()) {
            if (pending.isNotEmpty() && !pending.last().isWhitespace()) pending.append(' ')
            pending.append(words.trim())
            if (complete && pending.last() !in TERMINAL) pending.append('.')
        }
        // A partial line is only ever taken up to a sentence (or first clause) end, so both end a chunk.
        markBreak()
    }

    private fun markBreak() {
        if (pending.isNotEmpty()) breaks += pending.length
    }

    private fun chunks(final: Boolean): List<String> = buildList {
        while (pending.isNotEmpty()) {
            val text = pending.toString()
            val ends = (sentenceEnds(text, final) + breaks.filter { it <= text.length }).toSortedSet()
            val cut = if (!spoken) {
                val clauses = clauseEnds(text).filter { it >= MIN_CLAUSE }
                (ends + clauses).minOrNull()
                    ?: if (text.length > maxChunkChars) spaceBefore(text, firstChunkChars) else null
            } else {
                ends.lastOrNull { it <= maxChunkChars }
                    ?: if (ends.isNotEmpty() || text.length > maxChunkChars) {
                        clauseEnds(text).lastOrNull { it in MIN_CLAUSE..maxChunkChars } ?: spaceBefore(text, maxChunkChars)
                    } else null
            } ?: if (final) text.length else break
            takeChunk(cut)?.let(::add)
        }
    }

    /** Removes the first [length] characters of [pending] and returns them as a chunk if there is anything to say. */
    private fun takeChunk(length: Int): String? {
        val chunk = pending.substring(0, length)
        pending.delete(0, length)
        val shifted = breaks.filter { it > length }.map { it - length }
        breaks.clear()
        breaks += shifted
        while (pending.isNotEmpty() && pending.first().isWhitespace()) {
            pending.deleteCharAt(0)
            val again = breaks.map { it - 1 }.filter { it > 0 }
            breaks.clear()
            breaks += again
        }
        val words = chunk.replace(SPACES, " ").trim()
        if (words.none(Char::isLetterOrDigit)) return null
        spoken = true
        return words
    }

    private fun spaceBefore(text: String, limit: Int): Int {
        val space = text.lastIndexOf(' ', limit)
        return if (space > 0) space else limit.coerceAtMost(text.length).let {
            if (it < text.length && text[it].isLowSurrogate()) it - 1 else it
        }
    }

    companion object {
        private const val MIN_CLAUSE = MIN_FIRST_CLAUSE
        private const val TERMINAL = ".!?…:;"
        private val FENCE = Regex("^(`{3,}|~{3,})")
        private val SPACES = Regex("\\s+")
    }
}

/** Every chunk of a whole [text], as [SpeechChunker] would speak it. */
internal fun speakableChunks(text: String): List<String> = SpeechChunker().finish(text)

/** The streamed reply so far (each emission is the whole text) as speakable chunks, as soon as each is complete. */
internal fun Flow<String>.speakableChunks(): Flow<String> = flow {
    val chunker = SpeechChunker()
    var last = ""
    collect { text ->
        last = text
        chunker.update(text).forEach { emit(it) }
    }
    chunker.finish(last).forEach { emit(it) }
}

/**
 * Speaks [chunks] with one synthesis ahead: chunk N plays while chunk N+1 is synthesised, and nothing further is
 * synthesised until chunk N finishes, so there are no gaps and at most two clips exist at once. Cancelling the
 * caller stops playback and pending synthesis together. [onPlaying] is called before the first clip plays.
 */
internal suspend fun <C> speakPipelined(
    chunks: Flow<String>,
    synthesize: suspend (String) -> C,
    play: suspend (C) -> Unit,
    onPlaying: () -> Unit = {},
) {
    var started = false
    chunks.map { synthesize(it) }.buffer(Channel.RENDEZVOUS).collect { clip ->
        if (!started) {
            started = true
            onPlaying()
        }
        play(clip)
    }
}

/** The assistant's text after the message [afterId] (all of it when null): every non-empty assistant message, joined. */
internal fun replyTextAfter(messages: List<AiMessageEntity>, afterId: String?): String {
    val start = when {
        afterId == null -> 0
        messages.any { it.id == afterId } -> messages.indexOfFirst { it.id == afterId } + 1
        else -> messages.indexOfLast { it.role == AiRole.USER } + 1
    }
    return messages.drop(start).filter { it.role == AiRole.ASSISTANT && it.content.isNotBlank() }
        .joinToString("\n\n") { it.content.trimEnd() }
}

/**
 * The reply after [afterId] as it grows, as whole-text emissions; it ends (with the final text) once [finished]
 * returns. [finished] may throw to fail the reply.
 */
internal fun liveReplyText(
    messages: Flow<List<AiMessageEntity>>,
    afterId: String?,
    progress: Flow<String> = flowOf(""),
    finished: suspend () -> Unit,
): Flow<String> = channelFlow {
    val notices = linkedSetOf<String>()
    var startedReply = false
    val watcher = launch {
        combine(messages, progress) { rows, status -> replyTextAfter(rows, afterId) to status }
            .collect { (reply, status) ->
                if (reply.isNotBlank()) startedReply = true
                if (!startedReply && status.isNotBlank()) notices.add(status)
                send(notices.joinToString("") { "$it\n" } + reply)
            }
    }
    try {
        finished()
    } finally {
        watcher.cancelAndJoin()
    }
    send(notices.joinToString("") { "$it\n" } + replyTextAfter(messages.first(), afterId))
}

private val IMAGE = Regex("""!\[[^\]]*]\([^)]*\)""")
private val LINK = Regex("""\[([^\]]*)]\([^)]*\)""")
private val REFERENCE_LINK = Regex("""\[([^\]]+)]\[[^\]]*]""")
private val AUTOLINK = Regex("""<(?:https?|mailto|ftp):[^>\s]*>""", RegexOption.IGNORE_CASE)
private val URL = Regex("""(?:https?://|www\.)[^\s<>()\[\]]*[^\s<>()\[\].,;:!?'"]""", RegexOption.IGNORE_CASE)
private val HTML_TAG = Regex("""</?[A-Za-z][^>]*>""")
private val EDGE_UNDERSCORES = Regex("""(?<![\p{L}\p{N}])_+|_+(?![\p{L}\p{N}])""")
private val LINE_PREFIX = Regex("""^\s*(?:>\s?)*\s*(?:#{1,6}\s+|[-*+]\s+(?:\[[ xX]]\s+)?|\d{1,3}[.)]\s+)?""")
private val RULE = Regex("""^\s*([-*_])(?:\s*\1){2,}\s*$""")
private val TABLE_SEPARATOR = Regex("""^\s*\|?\s*:?-{2,}:?\s*(?:\|\s*:?-{2,}:?\s*)*\|?\s*$""")
private val LINK_DEFINITION = Regex("""^\s*\[[^\]]+]:\s*\S+.*$""")

/** One line (or the start of one, when [lineStart]) of Markdown as words to say. */
internal fun speakableMarkdown(line: String, lineStart: Boolean = true): String {
    var text = line
    if (lineStart) {
        if (RULE.matches(text) || TABLE_SEPARATOR.matches(text) || LINK_DEFINITION.matches(text)) return ""
        text = text.replaceFirst(LINE_PREFIX, "")
        if (line.trimStart().startsWith('|')) {
            text = text.split('|').map(String::trim).filter(String::isNotEmpty).joinToString(", ")
        }
    }
    text = IMAGE.replace(text, "")
    text = LINK.replace(text) { it.groupValues[1] }
    text = REFERENCE_LINK.replace(text) { it.groupValues[1] }
    text = AUTOLINK.replace(text, "")
    text = URL.replace(text, "")
    text = HTML_TAG.replace(text, "")
    text = text.replace("`", "").replace("**", "").replace("~~", "").replace("*", "")
    text = EDGE_UNDERSCORES.replace(text, "")
    return text.replace(Regex("\\s+"), " ").replace(Regex("\\s+([,.!?;:])"), "$1")
}

private const val MIN_FIRST_CLAUSE = 12
private const val CLOSERS = "\"')]}”’»"
private const val SENTENCE_PUNCTUATION = ".!?…"
private val ABBREVIATIONS = setOf(
    "mr", "mrs", "ms", "dr", "prof", "sr", "jr", "st", "vs", "etc", "eg", "ie", "cf", "approx", "no", "nr", "fig",
    "vol", "p", "pp", "ca", "est", "dept", "inc", "ltd", "co", "corp", "mt", "ft", "jan", "feb", "mar", "apr", "jun",
    "jul", "aug", "sep", "sept", "oct", "nov", "dec", "e.g", "i.e", "a.m", "p.m", "u.s", "u.k",
)

/**
 * Offsets just after each sentence end in [text] that is followed by white space ([final]: or the end of the text):
 * `.`, `!`, `?` or `…`, plus any closing quotes or brackets.
 */
internal fun sentenceEnds(text: String, final: Boolean = false): List<Int> = buildList {
    var index = 0
    while (index < text.length) {
        val char = text[index]
        if (char in SENTENCE_PUNCTUATION) {
            var end = index + 1
            while (end < text.length && text[end] in SENTENCE_PUNCTUATION) end++
            val last = end - 1
            while (end < text.length && text[end] in CLOSERS) end++
            val followed = if (end < text.length) text[end].isWhitespace() else final
            if (followed && (text[last] != '.' || last > index || !isAbbreviation(text, index))) add(end)
            index = end
        } else index++
    }
}

private fun isAbbreviation(text: String, dot: Int): Boolean {
    var start = dot
    while (start > 0 && (text[start - 1].isLetter() || text[start - 1] == '.')) start--
    val word = text.substring(start, dot)
    if (word.isEmpty()) return false
    if (word.length == 1 && word[0].isUpperCase()) return true
    return word.lowercase() in ABBREVIATIONS || ('.' in word && word.length <= 5)
}

/** Offsets just after clause marks (`,`, `;`, `:` or a dash) followed by a space, not inside numbers like `1,000`. */
private fun clauseEnds(text: String): List<Int> = buildList {
    for (index in 0 until text.length - 1) {
        val char = text[index]
        if ((char == ',' || char == ';' || char == ':' || char == '—' || char == '–') && text[index + 1].isWhitespace()) add(index + 1)
    }
}

/**
 * The longest prefix of a streaming line that can be read now: it ends at a sentence end, and its Markdown is
 * complete (no open backticks, link text or link target). 0 when nothing can be read yet.
 */
private fun safeCut(partial: String, lineStart: Boolean, clauses: Boolean): Int {
    if (lineStart) {
        val head = partial.trimStart()
        if (head.isEmpty() || head.first() == '`' || head.first() == '~' || head.first() == '|') return 0
    }
    val skip = if (lineStart) LINE_PREFIX.find(partial)?.range?.let { it.last + 1 } ?: 0 else 0
    val rest = partial.substring(skip)
    val ends = (sentenceEnds(rest) + if (clauses) clauseEnds(rest).filter { it >= MIN_FIRST_CLAUSE } else emptyList())
        .sorted().map { it + skip }
    return ends.lastOrNull { balanced(partial.substring(0, it)) } ?: 0
}

private fun balanced(text: String): Boolean {
    if (text.count { it == '`' } % 2 != 0) return false
    if (text.lastIndexOf('[') > text.lastIndexOf(']')) return false
    val target = text.lastIndexOf("](")
    if (target >= 0 && text.indexOf(')', target) < 0) return false
    val tag = text.lastIndexOf('<')
    return tag < 0 || text.indexOf('>', tag) >= 0
}
