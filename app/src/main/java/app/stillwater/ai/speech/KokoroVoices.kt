package app.stillwater.ai.speech

/** A Kokoro voice id (`am_michael`) made readable: name, language/accent and gender. */
internal data class KokoroVoice(val id: String, val name: String, val language: String?, val gender: String?) {
    /** "Michael · American English, male"; the raw id when it isn't in Kokoro's naming scheme. */
    val label: String
        get() = if (language == null || gender == null) id else "$name · $language, $gender"
}

private val kokoroLanguages = mapOf(
    'a' to "American English", 'b' to "British English", 'e' to "Spanish", 'f' to "French", 'h' to "Hindi",
    'i' to "Italian", 'j' to "Japanese", 'p' to "Brazilian Portuguese", 'z' to "Mandarin",
)

/**
 * Kokoro ids are `<language><gender>_<name>`: `a`=American English, `b`=British English, `e`=Spanish, `f`=French,
 * `h`=Hindi, `i`=Italian, `j`=Japanese, `p`=Brazilian Portuguese, `z`=Mandarin; then `f`/`m` for female/male.
 */
internal fun parseKokoroVoice(id: String): KokoroVoice {
    val match = Regex("^([a-z])([fm])_([A-Za-z0-9]+)$").matchEntire(id)
    val language = match?.let { kokoroLanguages[it.groupValues[1][0]] }
    if (match == null || language == null) return KokoroVoice(id, id, null, null)
    val gender = if (match.groupValues[2] == "f") "female" else "male"
    val name = match.groupValues[3].replaceFirstChar { it.uppercase() }
    return KokoroVoice(id, name, language, gender)
}

/** The well-known voices shipped with the upstream Kokoro-82M model; used until the model itself can be asked. */
internal val KNOWN_KOKORO_VOICES = listOf(
    "af_heart", "af_bella", "af_nicole", "af_sarah", "af_sky",
    "am_adam", "am_michael",
    "bf_emma", "bf_isabella",
    "bm_george", "bm_lewis",
)

/** The voices to offer: the model's own list once it's loaded, else the known list; grouped by language then name. */
internal fun voiceChoices(modelVoices: List<String>?): List<KokoroVoice> =
    (modelVoices?.takeIf { it.isNotEmpty() } ?: KNOWN_KOKORO_VOICES).map(::parseKokoroVoice)
        .sortedWith(compareBy({ it.language ?: "~" }, { it.gender ?: "" }, { it.name }))
