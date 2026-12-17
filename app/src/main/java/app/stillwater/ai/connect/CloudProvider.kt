package app.stillwater.ai.connect

/**
 * Cloud AI providers offered as ready-made connections (#69). Each uses the provider's OpenAI-compatible
 * endpoint, so no new transport is needed. The key pages are where a person creates a key; they move from
 * time to time, so they live here in one place (check them on a device when a provider changes its site).
 */
enum class CloudProvider(
    val label: String,
    /** One line shown on the provider's card. */
    val summary: String,
    val baseUrl: String,
    val keyPage: String,
    /** Plain-language steps shown before the key page opens. */
    val steps: List<String>,
    /** True when requests fail until the person adds prepaid credit to their account. */
    val needsCredit: Boolean,
    /** Model preferences, strongest first: the first pattern that matches a listed model wins. */
    private val preferences: List<Regex>,
) {
    OPENROUTER(
        label = "OpenRouter",
        summary = "One account for ChatGPT, Claude, Gemini and more. Sign in with one tap. Pay as you go.",
        baseUrl = "https://openrouter.ai/api/v1",
        keyPage = "https://openrouter.ai/settings/keys",
        steps = listOf(
            "Sign in to OpenRouter, or create a free account.",
            "Add credit under Credits if you haven't yet: most models are paid.",
            "Approve Wave Pool, then come back to this app.",
        ),
        needsCredit = true,
        preferences = listOf(
            Regex("""^openai/gpt-\d+(\.\d+)?-astra$"""),
            Regex("""^anthropic/claude-opus-\d+([.-]\d+)?$"""),
            Regex("""^google/gemini-\d+(\.\d+)?-argon$"""),
            Regex("""^openai/gpt-\d+(\.\d+)?$"""),
        ),
    ),
    GEMINI(
        label = "Gemini (Google)",
        summary = "Free to start with a Google account. Paid models need billing.",
        baseUrl = "https://generativelanguage.googleapis.com/v1beta/openai",
        keyPage = "https://aistudio.google.com/apikey",
        steps = listOf(
            "Sign in with your Google account.",
            "Tap Create API key.",
            "Tap Copy next to the new key.",
            "Come back here and tap Paste key.",
        ),
        needsCredit = false,
        preferences = listOf(
            Regex("""^(models/)?gemini-\d+(\.\d+)?-argon$"""),
            Regex("""^(models/)?gemini-\d+(\.\d+)?-pro$"""),
            Regex("""^(models/)?gemini-\d+(\.\d+)?-[a-z]+$"""),
        ),
    ),
    OPENAI(
        label = "ChatGPT (OpenAI)",
        summary = "Uses an OpenAI API key. Needs prepaid credit, separate from a ChatGPT subscription.",
        baseUrl = "https://api.openai.com/v1",
        keyPage = "https://platform.openai.com/api-keys",
        steps = listOf(
            "Sign in to the OpenAI platform (your ChatGPT login works).",
            "Add credit under Billing: the API is paid separately from ChatGPT Plus.",
            "Tap Create new secret key, then Copy.",
            "Come back here and tap Paste key.",
        ),
        needsCredit = true,
        preferences = listOf(
            Regex("""^gpt-\d+(\.\d+)?-astra$"""),
            Regex("""^gpt-\d+(\.\d+)?$"""),
        ),
    ),
    CLAUDE(
        label = "Claude (Anthropic)",
        summary = "Uses a Claude API key. Needs prepaid credit, separate from a Claude subscription.",
        baseUrl = "https://api.anthropic.com/v1",
        keyPage = "https://platform.claude.com/settings/keys",
        steps = listOf(
            "Sign in to the Claude Console.",
            "Add credit under Billing: the API is paid separately from Claude Pro.",
            "Tap Create key. If it asks where you'll use the key, choose Somewhere else.",
            "Set Scope to one workspace (Default is fine), not the whole organization.",
            "Tap Create, then Copy. The key is shown only once.",
            "Come back here and tap Paste key.",
        ),
        needsCredit = true,
        preferences = listOf(
            Regex("""^claude-opus-\d+([.-]\d+)?$"""),
            Regex("""^claude-sonnet-\d+([.-]\d+)?$"""),
            Regex("""^claude-"""),
        ),
    ),
    ;

    /**
     * The model to use by default, chosen from what the provider lists right now (no stored model ids go stale):
     * the first preference with a match, newest version first. Null when nothing matches, so the person picks.
     */
    fun pickModel(models: List<String>): String? {
        // Whole words only: "mini" must not exclude "gemini".
        val usable = models.filter { id -> id.isNotBlank() && words(id).none { it in EXCLUDED } }
        for (pattern in preferences) {
            usable.filter { pattern.containsMatchIn(it) }.maxWithOrNull(versionOrder)?.let { return it }
        }
        return null
    }

    companion object {
        /** Model names that aren't general chat models with image input. */
        private val EXCLUDED = listOf(
            "mini", "nano", "lite", "flash", "audio", "realtime", "tts", "transcribe", "image", "embed",
            "search", "moderation", "instruct", "preview", "free",
        )

        private fun words(id: String) = id.lowercase().split('-', '/', ':', '.', '_')

        /**
         * Compares the version numbers in two model ids (6.2 > 6 > 5.5). Dates (6+ digits) aren't versions; on equal
         * versions the shorter id wins, so an undated alias beats its dated snapshot.
         */
        private val versionOrder = Comparator<String> { a, b ->
            val na = versions(a)
            val nb = versions(b)
            for (i in 0 until minOf(na.size, nb.size)) {
                if (na[i] != nb[i]) return@Comparator na[i].compareTo(nb[i])
            }
            if (na.size != nb.size) na.size.compareTo(nb.size) else b.length.compareTo(a.length)
        }

        private fun versions(id: String): List<Long> =
            Regex("""\d+""").findAll(id).map { it.value }.filter { it.length < 6 }.map { it.toLong() }.toList()

        /** The provider a pasted key belongs to, from its documented prefix; null when it isn't recognised. */
        fun forKey(key: String): CloudProvider? {
            val k = key.trim()
            return when {
                k.startsWith("sk-ant-") -> CLAUDE
                k.startsWith("sk-or-") -> OPENROUTER
                k.startsWith("AIza") -> GEMINI
                k.startsWith("sk-") -> OPENAI
                else -> null
            }
        }

        /** The provider whose endpoint a saved connection uses, if any. */
        fun forBaseUrl(url: String): CloudProvider? = entries.firstOrNull { url.trimEnd('/') == it.baseUrl }
    }
}
