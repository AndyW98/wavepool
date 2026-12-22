package app.stillwater.ai.speech

import java.io.File
import java.text.Normalizer

/**
 * KittenTTS and Piper look every word up in a pronunciation list, and sherpa-onnx silently skips a word that isn't in
 * it. A reply must not lose words, so [readable] rewrites unknown words first: split into known words ("Wavepool" →
 * "Wave pool"), else spelled out ("Kubernetes" → "K U B …").
 */
internal class SpokenWords(private val known: Set<String>) {
    fun readable(text: String): String = WORD.replace(text) { match -> word(match.value) }

    private fun word(word: String): String {
        if (isKnown(word)) return word
        val plain = Normalizer.normalize(word, Normalizer.Form.NFD).replace(MARKS, "").replace('’', '\'')
        if (isKnown(plain)) return plain
        val owner = if (plain.endsWith("'s", ignoreCase = true)) "'s" else ""
        val base = plain.dropLast(owner.length)
        // Not written in the Latin alphabet: leave it to the engine.
        if (base.any { it !in 'a'..'z' && it !in 'A'..'Z' && it != '\'' }) return word
        if (owner.isNotEmpty() && isKnown(base)) return plain.replace("'s", "s", ignoreCase = true).takeIf(::isKnown) ?: base
        val parts = base.split(CAMEL).flatMap { part -> if (isKnown(part)) listOf(part) else split(part) ?: spelled(part) }
        return parts.joinToString(" ")
    }

    private fun isKnown(word: String) = word.lowercase() in known

    private fun spelled(word: String) = word.filter { it != '\'' }.map { it.uppercase() }

    /**
     * [word] as two or three known words of at least three letters, the fewest and most even ones, or a common short
     * prefix and a known word; null when there is no such split. The list holds many odd two-letter words, so other
     * short parts would turn names into nonsense ("Ku bernet es").
     */
    private fun split(word: String): List<String>? {
        var best: List<Int>? = null
        fun search(from: Int, cuts: List<Int>) {
            for (end in from + 3..word.length) {
                if (!isKnown(word.substring(from, end))) continue
                val next = cuts + end
                if (end == word.length) {
                    if (best == null || better(next, best!!)) best = next
                } else if (next.size < MAX_PARTS) search(end, next)
            }
        }
        search(0, emptyList())
        best?.let { cuts -> return (listOf(0) + cuts).zipWithNext { a, b -> word.substring(a, b) } }
        val prefix = word.take(2)
        val rest = word.drop(2)
        return listOf(prefix, rest).takeIf { prefix.lowercase() in PREFIXES && isKnown(prefix) && rest.length >= 3 && isKnown(rest) }
    }

    private fun better(a: List<Int>, b: List<Int>): Boolean =
        if (a.size != b.size) a.size < b.size else shortest(a) > shortest(b)

    private fun shortest(cuts: List<Int>) = (listOf(0) + cuts).zipWithNext { a, b -> b - a }.min()

    companion object {
        private const val MAX_PARTS = 3
        private val PREFIXES = setOf("re", "un", "de", "co", "up", "in")
        private val WORD = Regex("\\p{L}[\\p{L}\\p{M}'’]*(?<!['’])")
        private val MARKS = Regex("\\p{M}+")
        private val CAMEL = Regex("(?<=[a-z])(?=[A-Z])")

        /** The words of a sherpa-onnx lexicon (`word || phones`, `#` comments); phrases are left out. */
        fun load(lexicon: File): SpokenWords = SpokenWords(
            lexicon.useLines { lines ->
                lines.filter { !it.startsWith("#") }.map { it.substringBefore("||").trim().lowercase() }
                    .filterTo(HashSet()) { it.isNotEmpty() && ' ' !in it }
            },
        )
    }
}
