package app.stillwater.ingest

/**
 * Reads the tags [LinkResolver] cares about out of a page, in order. One pass by hand rather than by regular
 * expression: pages are untrusted and can be megabytes long, and broken markup mustn't make that slow.
 */
internal object HtmlTags {
    /** An opening or closing (`/a`) tag's lower-case name and attributes. */
    data class Tag(val name: String, val attrs: Map<String, String>)
    data class Script(val type: String, val text: String)

    private val wanted = setOf("meta", "video", "source", "iframe", "embed", "object", "base", "img", "picture", "a", "script")
    private const val MAX_VALUE = 50_000

    fun withoutComments(html: String): String {
        var open = html.indexOf("<!--")
        if (open < 0) return html
        val out = StringBuilder(html.length)
        var at = 0
        while (open >= 0) {
            val close = html.indexOf("-->", open + 4)
            if (close < 0) break
            out.append(html, at, open)
            at = close + 3
            open = html.indexOf("<!--", at)
        }
        return out.append(html, at, html.length).toString()
    }

    /** The tags outside scripts, and the scripts. */
    fun read(html: String): Pair<List<Tag>, List<Script>> {
        val tags = mutableListOf<Tag>()
        val scripts = mutableListOf<Script>()
        var at = html.indexOf('<')
        while (at >= 0) {
            var i = at + 1
            if (i < html.length && html[i] == '/') i++
            while (i < html.length && html[i].isLetterOrDigit() && i - at < 12) i++
            val name = html.substring(at + 1, i).lowercase()
            val ends = i >= html.length || html[i].isWhitespace() || html[i] == '>' || html[i] == '/'
            if (!ends || name.removePrefix("/") !in wanted) {
                at = html.indexOf('<', at + 1)
                continue
            }
            val attrs = LinkedHashMap<String, String>()
            i = attributes(html, i, attrs)
            if (name == "script") {
                val close = html.indexOf("</script", i, ignoreCase = true).let { if (it < 0) html.length else it }
                scripts += Script(attrs["type"].orEmpty().lowercase(), html.substring(minOf(i, close), close))
                i = close
            } else if (name != "/script") {
                tags += Tag(name, attrs)
            }
            at = html.indexOf('<', i)
        }
        return tags to scripts
    }

    /** Reads attributes from [start] into [into], as browsers do: the first of a repeated name counts. Returns where the tag ends. */
    private fun attributes(html: String, start: Int, into: MutableMap<String, String>): Int {
        var i = start
        while (i < html.length) {
            while (i < html.length && (html[i].isWhitespace() || html[i] == '/')) i++
            if (i >= html.length) return i
            if (html[i] == '>') return i + 1
            val nameAt = i
            i++
            while (i < html.length && html[i] != '=' && html[i] != '>' && html[i] != '/' && !html[i].isWhitespace()) i++
            val name = html.substring(nameAt, i).lowercase()
            var next = i
            while (next < html.length && html[next].isWhitespace()) next++
            var value = ""
            if (next < html.length && html[next] == '=') {
                i = next + 1
                while (i < html.length && html[i].isWhitespace()) i++
                val quote = html.getOrNull(i)?.takeIf { it == '"' || it == '\'' }
                val close = quote?.let { closing(html, i + 1, it) } ?: -1
                if (close >= 0) {
                    value = html.substring(i + 1, close)
                    i = close + 1
                } else {
                    val valueAt = i
                    while (i < html.length && html[i] != '>' && !html[i].isWhitespace()) i++
                    value = html.substring(valueAt, i).trim('"', '\'')
                }
            }
            into.putIfAbsent(name, value)
        }
        return i
    }

    /** The closing quote, unless it is so far away that it must belong to something else. */
    private fun closing(html: String, from: Int, quote: Char): Int {
        for (i in from until minOf(html.length, from + MAX_VALUE)) if (html[i] == quote) return i
        return -1
    }
}
