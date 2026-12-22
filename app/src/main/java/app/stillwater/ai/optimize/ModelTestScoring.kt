package app.stillwater.ai.optimize

import app.stillwater.ai.speech.asr.scoringWords
import kotlin.math.abs
import kotlin.math.sqrt

// Scoring for ModelTestRunner: plain functions of what a test measured.

/** Loudness is judged in frames of this length. */
private const val FRAME_MS = 20

/** A quiet stretch this long is silence; a shorter one belongs to the words around it. */
private const val SILENCE_MS = 200

/** Which [FRAME_MS] frames of [samples] can be heard: within 34 dB of the loudest one, and not just noise. */
private fun audibleFrames(samples: FloatArray, sampleRate: Int): List<Boolean> {
    val frame = (sampleRate * FRAME_MS / 1_000).coerceAtLeast(1)
    val loudness = (samples.indices step frame).map { from ->
        val to = minOf(from + frame, samples.size)
        var sum = 0.0
        for (i in from until to) sum += samples[i].toDouble() * samples[i]
        sqrt(sum / (to - from))
    }
    val threshold = maxOf((loudness.maxOrNull() ?: 0.0) * 0.02, 0.001)
    return loudness.map { it >= threshold }
}

/** Milliseconds of quiet before the first sound in [samples], or null when nothing can be heard. */
internal fun leadingSilenceMs(samples: FloatArray, sampleRate: Int): Long? =
    audibleFrames(samples, sampleRate).indexOf(true).takeIf { it >= 0 }?.let { it.toLong() * FRAME_MS }

/** How long [samples] last without silence, at the ends or in between. */
internal fun audibleMs(samples: FloatArray, sampleRate: Int): Long {
    var kept = 0
    var quiet = 0
    var heard = false
    for (audible in audibleFrames(samples, sampleRate)) {
        if (!audible) {
            quiet++
            continue
        }
        if (heard && quiet * FRAME_MS < SILENCE_MS) kept += quiet
        kept++
        quiet = 0
        heard = true
    }
    return kept.toLong() * FRAME_MS
}

private fun <T> editTable(a: List<T>, b: List<T>, same: (T, T) -> Boolean): Array<IntArray> {
    val table = Array(a.size + 1) { i -> IntArray(b.size + 1) { j -> if (i == 0) j else if (j == 0) i else 0 } }
    for (i in 1..a.size) for (j in 1..b.size) {
        table[i][j] = minOf(table[i - 1][j] + 1, table[i][j - 1] + 1, table[i - 1][j - 1] + if (same(a[i - 1], b[j - 1])) 0 else 1)
    }
    return table
}

/** The same word, or one a listener could have written for it ("grey" for "gray"). */
private fun soundsAlike(a: String, b: String): Boolean {
    if (a == b) return true
    val longest = maxOf(a.length, b.length)
    if (longest < 3) return false
    return editTable(a.toList(), b.toList()) { x, y -> x == y }[a.length][b.length] <= maxOf(1, longest / 3)
}

/**
 * Whether speech of [sentence] that a speech recognizer heard as [heard] went on to its last words. A misheard word
 * counts as spoken, because something was said there; words at the end with nothing in their place don't. At least half of
 * the last few words must be recognisable, so that noise or other words don't pass.
 */
internal fun reachedLastWords(sentence: String, heard: String): Boolean {
    val said = scoringWords(sentence)
    val words = scoringWords(heard)
    if (said.isEmpty()) return true
    if (words.isEmpty()) return false
    val table = editTable(said, words, ::soundsAlike)
    val last = minOf(LAST_WORDS, said.size)
    var i = said.size
    var j = words.size
    var recognised = 0
    var spoken = false
    // Back from the end along the best alignment, pairing words up wherever that costs no more than leaving one out.
    while (i > said.size - last) {
        val alike = j > 0 && soundsAlike(said[i - 1], words[j - 1])
        when {
            j > 0 && table[i][j] == table[i - 1][j - 1] + (if (alike) 0 else 1) -> {
                if (alike) recognised++
                spoken = true
                i--
                j--
            }
            j > 0 && table[i][j] == table[i][j - 1] + 1 -> j--
            !spoken -> return false
            else -> i--
        }
    }
    return recognised * 2 >= last
}

private const val LAST_WORDS = 4

/** Whether [reply] contains one of the [accepted] answers as whole words. */
internal fun answersWith(reply: String, accepted: List<String>): Boolean {
    val words = " ${scoringWords(reply).joinToString(" ")} "
    return accepted.any { " ${scoringWords(it).joinToString(" ")} " in words }
}

/** When each piece of one chat reply arrived, and how long the first took. The engine sends one piece per token. */
internal data class ReplyTiming(val firstMs: Long, val lastMs: Long, val pieces: Int)

/** Writing speed over all [replies], without the wait for each first word; null when there is too little text. */
internal fun tokensPerSecond(replies: List<ReplyTiming>): Double? {
    val tokens = replies.sumOf { (it.pieces - 1).coerceAtLeast(0) }
    val ms = replies.sumOf { it.lastMs - it.firstMs }
    return if (tokens == 0 || ms <= 0) null else tokens * 1_000.0 / ms
}

/** How long isolating a part of a [songMs] song takes on this device, from the test of that model. */
fun songEstimateMs(isolatePart: ModelMetrics, songMs: Long): Long? = isolatePart.realTimeFactor?.let { (it * songMs).toLong() }

/**
 * Whether tests must pause while the app is closed: the same test with the screen [on] and [off] took times more than 10%
 * apart, or they can't be compared.
 */
fun screenOffChangesResults(on: ModelMetrics, off: ModelMetrics): Boolean {
    val a = on.totalMs?.takeIf { it > 0 } ?: return true
    val b = off.totalMs ?: return true
    return abs(b - a) * 10 > a
}
