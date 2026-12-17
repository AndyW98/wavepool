package app.stillwater.ai.provider

import app.stillwater.ai.data.AiRole
import kotlinx.coroutines.CancellationException
import java.security.MessageDigest

/**
 * Longest reply the on-device engine writes (`kReplyTokens` in `llama_engine_jni.cpp`); the prompt leaves room for it.
 */
internal const val LOCAL_REPLY_TOKENS = 768

/** Headroom for the chat template's own wrapping and the estimate's error. */
internal const val LOCAL_TEMPLATE_MARGIN_TOKENS = 128

/** Counts tokens of a text for the context budget. */
internal fun interface TokenCounter {
    fun count(text: String): Int
}

/**
 * Kotlin has no tokenizer for the on-device model, so the budget uses a deliberately high estimate: one token per
 * 3.5 ASCII characters (English prose is nearer 4, JSON and code nearer 3.5) and one per other character (accented
 * letters, CJK and emoji often take one or more tokens each). Over-counting only means cutting a little early; the
 * engine still refuses a prompt that really is too long.
 */
internal object ConservativeTokenCounter : TokenCounter {
    override fun count(text: String): Int {
        var ascii = 0
        var other = 0
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.code < 128) ascii++ else other++
            i += if (Character.isHighSurrogate(c) && i + 1 < text.length && Character.isLowSurrogate(text[i + 1])) 2 else 1
        }
        return (ascii * 2 + 6) / 7 + other
    }
}

/** What [LocalContextBudget] cut from a request; shown to the owner as a notice in the chat. */
data class ContextCut(
    /** Earlier messages replaced by a summary the model wrote. */
    val summarisedMessages: Int = 0,
    /** Earlier messages left out without a summary (no summary could be written). */
    val droppedMessages: Int = 0,
    /** Messages (long file contents, tool results, pasted text) shortened with a marker. */
    val shortenedMessages: Int = 0,
) {
    val any: Boolean get() = summarisedMessages > 0 || droppedMessages > 0 || shortenedMessages > 0

    /** One sentence for the chat, e.g. "To fit the on-device model, 6 earlier messages were summarised." */
    fun describe(): String {
        fun messages(n: Int, adjective: String = "") = "$n ${adjective}message${if (n == 1) "" else "s"}"
        val parts = listOfNotNull(
            summarisedMessages.takeIf { it > 0 }?.let { "${messages(it, "earlier ")} ${if (it == 1) "was" else "were"} summarised" },
            droppedMessages.takeIf { it > 0 }?.let { "${messages(it, "earlier ")} ${if (it == 1) "was" else "were"} left out" },
            shortenedMessages.takeIf { it > 0 }?.let {
                "$it long ${if (it == 1) "file or result was" else "files or results were"} shortened"
            },
        )
        val joined = when (parts.size) {
            0 -> return ""
            1 -> parts[0]
            else -> parts.dropLast(1).joinToString(", ") + " and " + parts.last()
        }
        return "To fit the on-device model, $joined."
    }
}

/** A request's messages after [LocalContextBudget.fit], and what was cut. */
internal class FittedContext(val messages: List<AiMessage>, val cut: ContextCut)

/** Writes summaries of earlier messages, usually with the on-device model itself ([LocalModelProvider]). */
internal interface TurnSummariser {
    /** A summary already written for exactly [earlier], without asking the model. */
    fun cached(earlier: List<AiMessage>): String?

    /** A short summary of [earlier]; null when none could be written (the budget then drops them with a note). */
    suspend fun summarise(earlier: List<AiMessage>): String?
}

/**
 * Fits a chat into the on-device model's small context (#23). Pure apart from the [TurnSummariser] port.
 *
 * - The system message stays (shortened only if it alone would take more than [SYSTEM_SHARE] of the budget).
 * - Any other message longer than [MESSAGE_SHARE] of the budget (a long file, tool result or pasted text) is
 *   shortened: its start and end stay, with a marker saying how much was cut in between.
 * - The latest turn (the newest user message and the tool rounds after it) always stays; if it is still too long its
 *   messages are shortened further.
 * - Earlier turns are kept newest first while they fit. Older ones are summarised by the model and the summary goes
 *   into the system message; if no summary can be written they are left out with a note saying so.
 *   A turn starts at a user message, so an assistant's tool calls never lose their results.
 * - When it has to summarise, it drops enough to leave about a third of the room free ([REFILL_SHARE]), so the
 *   next few replies reuse the same (cached) summary instead of writing a new one each time.
 */
internal class LocalContextBudget(
    private val counter: TokenCounter = ConservativeTokenCounter,
    /** Template tokens per message (role markers, separators). */
    private val messageOverhead: Int = 8,
) {
    suspend fun fit(messages: List<AiMessage>, budgetTokens: Int, summariser: TurnSummariser?): FittedContext {
        val budget = budgetTokens.coerceAtLeast(MIN_BUDGET)
        var shortened = 0
        val originalSystem = messages.firstOrNull()?.takeIf { it.role == AiRole.SYSTEM }
        val system = originalSystem?.let { message ->
            shortenMessage(message, budget * SYSTEM_SHARE_PERCENT / 100)?.also { shortened++ } ?: message
        }
        val rest = (if (originalSystem != null) messages.drop(1) else messages).map { message ->
            shortenMessage(message, budget * MESSAGE_SHARE_PERCENT / 100)?.also { shortened++ } ?: message
        }
        val turns = turnsOf(rest)
        val systemTokens = system?.let(::tokens) ?: 0
        if (systemTokens + rest.sumOf(::tokens) <= budget || turns.size <= 1) {
            val latest = turns.lastOrNull().orEmpty()
            val room = budget - systemTokens
            val (fitted, extra) = squeeze(latest, room)
            shortened += extra
            val kept = turns.dropLast(1).flatten() + fitted
            return FittedContext(listOfNotNull(system) + kept, ContextCut(shortenedMessages = shortened))
        }

        // Too long: keep the latest turn, summarise or drop the oldest.
        val summaryRoom = budget * SUMMARY_SHARE_PERCENT / 100
        val room = budget - systemTokens - summaryRoom
        val (latest, extra) = squeeze(turns.last(), room)
        shortened += extra
        val kept = turns.dropLast(1) + listOf(latest)
        val sizes = kept.map { turn -> turn.sumOf(::tokens) }
        fun restFrom(k: Int) = sizes.subList(k, sizes.size).sum()

        // A summary written for an earlier reply, if one still leaves room for the rest.
        if (summariser != null) {
            for (k in 1 until kept.size) {
                val summary = summariser.cached(kept.subList(0, k).flatten())?.let { shortenText(it, summaryRoom) } ?: continue
                if (systemTokens + counter.count(summary) + messageOverhead + restFrom(k) <= budget) {
                    return assemble(system, summary, kept, k, ContextCut(summarisedMessages = kept.subList(0, k).sumOf { it.size }, shortenedMessages = shortened))
                }
            }
        }
        val fitsAt = (1 until kept.size).firstOrNull { restFrom(it) <= room } ?: (kept.size - 1)
        val cutAt = if (summariser == null) fitsAt else {
            (fitsAt until kept.size).firstOrNull { restFrom(it) <= room * REFILL_SHARE_PERCENT / 100 } ?: (kept.size - 1)
        }
        val earlier = kept.subList(0, cutAt).flatten()
        val summary = summariser?.let {
            try {
                it.summarise(earlier)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        }?.trim()?.takeIf(String::isNotEmpty)?.let { shortenText(it, summaryRoom) }
        val cut = if (summary != null) {
            ContextCut(summarisedMessages = earlier.size, shortenedMessages = shortened)
        } else {
            ContextCut(droppedMessages = earlier.size, shortenedMessages = shortened)
        }
        return assemble(system, summary, kept, cutAt, cut)
    }

    private fun assemble(system: AiMessage?, summary: String?, turns: List<List<AiMessage>>, from: Int, cut: ContextCut): FittedContext {
        val dropped = turns.subList(0, from).sumOf { it.size }
        val note = if (summary != null) "$SUMMARY_HEADER\n$summary" else droppedNote(dropped)
        val merged = if (system == null) AiMessage(AiRole.SYSTEM, note) else AiMessage(AiRole.SYSTEM, "${system.text}\n\n$note")
        return FittedContext(listOf(merged) + turns.subList(from, turns.size).flatten(), cut)
    }

    /** Shortens [turn]'s longest messages until it takes at most [room] tokens; returns it and how many were cut. */
    private fun squeeze(turn: List<AiMessage>, room: Int): Pair<List<AiMessage>, Int> {
        if (turn.sumOf(::tokens) <= room) return turn to 0
        var current = turn
        val cutIndices = HashSet<Int>()
        var cap = current.maxOf { counter.count(it.text) }
        while (current.sumOf(::tokens) > room && cap > MIN_MESSAGE_TOKENS) {
            cap = maxOf(MIN_MESSAGE_TOKENS, cap / 2)
            current = current.mapIndexed { index, message ->
                shortenMessage(message, cap)?.also { cutIndices += index } ?: message
            }
        }
        // Messages already shortened by the per-message cap were counted then.
        return current to cutIndices.count { !isShortened(turn[it].text) }
    }

    fun tokens(message: AiMessage): Int =
        counter.count(message.text) + messageOverhead +
            message.toolCalls.sumOf { counter.count(it.name) + counter.count(it.argumentsJson) + messageOverhead }

    /** [message] with its text cut to [maxTokens], or null when it already fits. */
    private fun shortenMessage(message: AiMessage, maxTokens: Int): AiMessage? {
        if (counter.count(message.text) <= maxTokens) return null
        return AiMessage(message.role, shortenText(message.text, maxTokens), message.images, message.toolCalls, message.toolCallId)
    }

    /**
     * [text] cut to at most [maxTokens]: about three quarters from its start and a quarter from its end (logs and
     * program output end with what matters), with a marker naming how many characters were left out.
     */
    fun shortenText(text: String, maxTokens: Int): String {
        if (counter.count(text) <= maxTokens) return text
        val stripped = text
        fun build(keep: Int): String {
            val head = safeEnd(stripped, keep * 3 / 4)
            val tailStart = safeStart(stripped, stripped.length - (keep - head))
            return stripped.substring(0, head) + marker(stripped.length - head - (stripped.length - tailStart)) +
                stripped.substring(tailStart)
        }
        var low = 0
        var high = stripped.length
        while (low < high) {
            val mid = (low + high + 1) / 2
            if (counter.count(build(mid)) <= maxTokens) low = mid else high = mid - 1
        }
        return build(low)
    }

    private fun safeEnd(text: String, index: Int): Int {
        val i = index.coerceIn(0, text.length)
        return if (i in 1 until text.length && Character.isHighSurrogate(text[i - 1])) i - 1 else i
    }

    private fun safeStart(text: String, index: Int): Int {
        val i = index.coerceIn(0, text.length)
        return if (i in 1 until text.length && Character.isLowSurrogate(text[i])) i + 1 else i
    }

    private fun turnsOf(messages: List<AiMessage>): List<List<AiMessage>> {
        val turns = mutableListOf<MutableList<AiMessage>>()
        for (message in messages) {
            if (message.role == AiRole.USER || turns.isEmpty()) turns += mutableListOf(message) else turns.last() += message
        }
        return turns
    }

    companion object {
        private const val MIN_BUDGET = 256
        private const val MIN_MESSAGE_TOKENS = 48
        const val SYSTEM_SHARE_PERCENT = 40
        const val MESSAGE_SHARE_PERCENT = 30
        const val SUMMARY_SHARE_PERCENT = 15
        const val REFILL_SHARE_PERCENT = 65

        const val SUMMARY_HEADER =
            "Summary of the earlier conversation (older messages were left out to fit this model's context):"
        private val MARKER = Regex("\n\\[… [0-9,]+ characters cut to fit the on-device model's context …]\n")

        fun droppedNote(count: Int) =
            "$count earlier message${if (count == 1) " was" else "s were"} left out to fit this model's context; " +
                "ask the owner if you need them."

        fun marker(characters: Int) = "\n[… ${"%,d".format(java.util.Locale.ROOT, characters)} characters cut to fit the on-device model's context …]\n"

        fun isShortened(text: String) = MARKER.containsMatchIn(text)
    }
}

/**
 * Summaries the on-device model wrote, kept in memory so a long chat isn't summarised again for every reply. A new
 * summary starts from the longest earlier prefix already summarised, so it only reads what was added since.
 * Cleared when AI is turned off.
 */
internal class LocalSummaryCache(private val capacity: Int = 32) {
    private val entries = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > capacity
    }

    @Synchronized fun get(messages: List<AiMessage>): String? = entries[key(messages)]

    @Synchronized fun put(messages: List<AiMessage>, summary: String) {
        entries[key(messages)] = summary
    }

    /** The longest prefix of [messages] (shorter than all of them) with a summary: its length and the summary. */
    @Synchronized fun longestPrefix(messages: List<AiMessage>): Pair<Int, String>? {
        val digest = MessageDigest.getInstance("SHA-256")
        var best: Pair<Int, String>? = null
        messages.forEachIndexed { index, message ->
            if (index == messages.size - 1) return@forEachIndexed
            digest.feed(message)
            val key = (digest.clone() as MessageDigest).digest().toHex()
            entries[key]?.let { best = index + 1 to it }
        }
        return best
    }

    @Synchronized fun clear() = entries.clear()

    private fun key(messages: List<AiMessage>): String {
        val digest = MessageDigest.getInstance("SHA-256")
        messages.forEach { digest.feed(it) }
        return digest.digest().toHex()
    }

    private fun MessageDigest.feed(message: AiMessage) {
        fun part(value: String) {
            val bytes = value.encodeToByteArray()
            update(bytes.size.toString().encodeToByteArray())
            update(':'.code.toByte())
            update(bytes)
        }
        part(message.role.name)
        part(message.text)
        part(message.toolCallId.orEmpty())
        message.toolCalls.forEach { part(it.id); part(it.name); part(it.argumentsJson) }
        part("|")
    }

    private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }
}
