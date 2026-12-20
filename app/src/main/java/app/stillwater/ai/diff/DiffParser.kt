package app.stillwater.ai.diff

/**
 * #104: parses `git diff` output (unified, `--no-index` added files, combined conflict diffs, binary and rename
 * headers) into [DiffFile]s. It is deliberately tolerant: any line it doesn't understand is kept as metadata or
 * ignored, never thrown, and malformed input still yields a [DiffFile].
 *
 * Diffs are capped at [MAX_DIFF_CHARS] and [MAX_DIFF_LINES] per file. The character cap sits below
 * `ProcessGitRunner`'s output cap so an oversized diff arrives over the limit and becomes a [DiffFile.tooLarge]
 * fallback instead of being silently cut off mid-hunk.
 */
object DiffParser {
    const val MAX_DIFF_CHARS = 200 * 1024
    const val MAX_DIFF_LINES = 5000

    /** Parses the first file in [input]; use [parseAll] when `input` may contain several files. */
    fun parse(
        input: String,
        fallbackPath: String = "",
        maxChars: Int = MAX_DIFF_CHARS,
        maxLines: Int = MAX_DIFF_LINES,
    ): DiffFile = parseAll(input, fallbackPath, maxChars, maxLines).firstOrNull() ?: DiffFile(path = fallbackPath)

    fun parseAll(
        input: String,
        fallbackPath: String = "",
        maxChars: Int = MAX_DIFF_CHARS,
        maxLines: Int = MAX_DIFF_LINES,
    ): List<DiffFile> {
        if (input.isEmpty()) return emptyList()
        if (input.length > maxChars) {
            val head = input.lineSequence().take(60).map { it.removeSuffix("\r") }.toList()
            return listOf(
                DiffFile(
                    path = extractPath(head, fallbackPath),
                    binary = head.any(::isBinaryMarker),
                    tooLarge = true,
                ),
            )
        }
        val lines = splitLines(input)
        if (lines.size > maxLines) {
            return listOf(
                DiffFile(
                    path = extractPath(lines, fallbackPath),
                    binary = lines.any(::isBinaryMarker),
                    tooLarge = true,
                ),
            )
        }
        val files = mutableListOf<DiffFile>()
        var builder: FileBuilder? = null
        var hunk: HunkBuilder? = null

        fun finishHunk() {
            val b = builder
            val h = hunk
            if (b != null && h != null) b.hunks += h.build()
            hunk = null
        }

        fun finishFile() {
            finishHunk()
            builder?.build()?.let { file ->
                if (file.path.isNotEmpty() || file.hunks.isNotEmpty() || file.meta.isNotEmpty() || file.binary) {
                    files += file
                }
            }
            builder = null
        }

        fun ensureFile(): FileBuilder {
            val existing = builder
            if (existing != null) return existing
            return FileBuilder(fallbackPath).also { builder = it }
        }

        for (line in lines) {
            when {
                line.startsWith("diff --git ") -> {
                    finishFile()
                    val (path, oldPath) = parseDiffGit(line)
                    builder = FileBuilder(path.ifEmpty { fallbackPath }).also { file ->
                        if (oldPath != null && oldPath != path) file.oldPath = oldPath
                    }
                }
                line.startsWith("diff --cc ") || line.startsWith("diff --combined ") -> {
                    finishFile()
                    val path = if (line.startsWith("diff --cc ")) {
                        line.removePrefix("diff --cc ")
                    } else {
                        line.removePrefix("diff --combined ")
                    }.trim()
                    builder = FileBuilder(path.ifEmpty { fallbackPath }).also { it.combined = true }
                }
                line.startsWith("@@") -> {
                    finishHunk()
                    val b = ensureFile()
                    val parsed = parseHunkHeader(line)
                    if (parsed != null) {
                        hunk = HunkBuilder(parsed)
                    } else {
                        b.meta += line
                    }
                }
                hunk != null -> parseHunkLine(line, hunk!!, builder!!)
                line.startsWith("--- ") -> {
                    val b = ensureFile()
                    val old = normalizeDiffPath(line.removePrefix("--- "))
                    if (old != null) {
                        b.oldPath = old
                        if (b.path.isEmpty()) b.path = old
                    }
                }
                line.startsWith("+++ ") -> {
                    val b = ensureFile()
                    normalizeDiffPath(line.removePrefix("+++ "))?.let { b.path = it }
                }
                line.startsWith("rename from ") -> {
                    val b = ensureFile()
                    unquotePath(line.removePrefix("rename from ")).takeIf { it.isNotEmpty() }?.let { b.oldPath = it }
                    b.meta += line
                }
                line.startsWith("rename to ") -> {
                    val b = ensureFile()
                    unquotePath(line.removePrefix("rename to ")).takeIf { it.isNotEmpty() }?.let { b.path = it }
                    b.meta += line
                }
                line.startsWith("copy from ") -> {
                    val b = ensureFile()
                    unquotePath(line.removePrefix("copy from ")).takeIf { it.isNotEmpty() }?.let { b.oldPath = it }
                    b.meta += line
                }
                line.startsWith("copy to ") -> {
                    val b = ensureFile()
                    unquotePath(line.removePrefix("copy to ")).takeIf { it.isNotEmpty() }?.let { b.path = it }
                    b.meta += line
                }
                isBinaryMarker(line) -> {
                    val b = ensureFile()
                    b.binary = true
                    b.meta += line
                }
                line.startsWith("\\") -> ensureFile().meta += line
                isHeaderMeta(line) -> ensureFile().meta += line
                else -> if (line.isNotBlank()) builder?.meta?.add(line)
            }
        }
        finishFile()
        return files
    }

    private fun parseHunkLine(line: String, hunk: HunkBuilder, builder: FileBuilder) {
        if (line.startsWith("\\")) {
            hunk.addMeta(line)
            return
        }
        if (hunk.combined) {
            val width = hunk.prefixWidth.coerceAtLeast(2)
            if (line.length < width) {
                hunk.addMeta(line)
                return
            }
            val prefix = line.substring(0, width)
            val text = line.substring(width)
            val plus = prefix.any { it == '+' }
            val minus = prefix.any { it == '-' }
            when {
                prefix.all { it == ' ' } -> hunk.addContext(text)
                plus && !minus -> {
                    hunk.addAdded(text)
                    builder.additions++
                }
                minus && !plus -> {
                    hunk.addDeleted(text)
                    builder.deletions++
                }
                else -> hunk.addMeta(line)
            }
            return
        }
        if (line.isEmpty()) {
            hunk.addMeta(line)
            return
        }
        when (line[0]) {
            ' ' -> hunk.addContext(line.substring(1))
            '+' -> {
                hunk.addAdded(line.substring(1))
                builder.additions++
            }
            '-' -> {
                hunk.addDeleted(line.substring(1))
                builder.deletions++
            }
            else -> hunk.addMeta(line)
        }
    }

    private fun parseHunkHeader(line: String): ParsedHunk? {
        val match = normalHunk.matchEntire(line)
        if (match != null) {
            val oldStart = match.groupValues[1].toIntOrNull() ?: return null
            val oldCount = match.groupValues[2].toIntOrNull() ?: 1
            val newStart = match.groupValues[3].toIntOrNull() ?: return null
            val newCount = match.groupValues[4].toIntOrNull() ?: 1
            return ParsedHunk(oldStart, oldCount, newStart, newCount, line, prefixWidth = 1, combined = false)
        }
        val ats = line.takeWhile { it == '@' }
        if (ats.length >= 3) {
            val rest = line.drop(ats.length)
            val closing = rest.indexOf(ats)
            if (closing >= 0) {
                val ranges = rest.substring(0, closing).trim().split(whitespace).filter { it.isNotEmpty() }
                val oldRange = parseRange(ranges.firstOrNull { it.startsWith("-") }) ?: return null
                val newRange = parseRange(ranges.lastOrNull { it.startsWith("+") }) ?: return null
                return ParsedHunk(
                    oldStart = oldRange.first,
                    oldCount = oldRange.second,
                    newStart = newRange.first,
                    newCount = newRange.second,
                    header = line,
                    prefixWidth = ats.length - 1,
                    combined = true,
                )
            }
        }
        return null
    }

    private fun parseRange(token: String?): Pair<Int, Int>? {
        val match = rangeRegex.matchEntire(token ?: return null) ?: return null
        val start = match.groupValues[1].toIntOrNull() ?: return null
        val count = match.groupValues[2].toIntOrNull() ?: 1
        return start to count
    }

    private fun parseDiffGit(line: String): Pair<String, String?> {
        val rest = line.removePrefix("diff --git ").trimEnd('\r')
        if (rest.startsWith("\"")) {
            val tokens = gitTokens.findAll(rest).map { match ->
                if (match.value.startsWith("\"")) {
                    decodeGitQuoted(match.value.substring(1, match.value.length - 1))
                } else {
                    match.value
                }
            }.toList()
            if (tokens.size >= 2) {
                val old = normalizeGitPath(tokens[0])
                val new = normalizeGitPath(tokens[1])
                if (new != null) return new to old
            }
        }
        val sep = rest.indexOf(" b/")
        if (sep > 0 && rest.startsWith("a/")) {
            val old = rest.substring(2, sep)
            val new = rest.substring(sep + 3)
            if (new.isNotEmpty()) return new to old.ifEmpty { null }
        }
        return (normalizeGitPath(rest) ?: rest) to null
    }

    private fun normalizeDiffPath(raw: String): String? {
        val cleaned = raw.trimEnd('\r').trimEnd('\t')
        val path = if (cleaned.length >= 2 && cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
            decodeGitQuoted(cleaned.substring(1, cleaned.length - 1))
        } else {
            cleaned
        }
        if (path.isEmpty() || path == "/dev/null") return null
        val stripped = if (path.startsWith("a/") || path.startsWith("b/")) path.substring(2) else path
        return stripped.takeIf { it.isNotEmpty() }
    }

    private fun normalizeGitPath(raw: String): String? {
        if (raw.isEmpty() || raw == "/dev/null") return null
        val unquoted = raw.removePrefix("\"").removeSuffix("\"")
        val stripped = if (unquoted.startsWith("a/") || unquoted.startsWith("b/")) unquoted.substring(2) else unquoted
        return stripped.takeIf { it.isNotEmpty() }
    }

    private fun unquotePath(raw: String): String {
        val cleaned = raw.trimEnd('\r').trimEnd('\t')
        return if (cleaned.length >= 2 && cleaned.startsWith("\"") && cleaned.endsWith("\"")) {
            decodeGitQuoted(cleaned.substring(1, cleaned.length - 1))
        } else {
            cleaned
        }
    }

    private fun decodeGitQuoted(value: String): String {
        if ('\\' !in value) return value
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c != '\\' || i == value.lastIndex) {
                out.append(c)
                i++
                continue
            }
            i++
            when (val escaped = value[i]) {
                'n' -> out.append('\n')
                't' -> out.append('\t')
                'r' -> out.append('\r')
                'a' -> out.append('\u0007')
                'b' -> out.append('\b')
                'f' -> out.append('\u000C')
                'v' -> out.append('\u000B')
                '\\' -> out.append('\\')
                '"' -> out.append('"')
                in '0'..'7' -> {
                    var code = 0
                    var digits = 0
                    while (i < value.length && digits < 3 && value[i] in '0'..'7') {
                        code = code * 8 + (value[i] - '0')
                        i++
                        digits++
                    }
                    if (digits > 0) {
                        out.append(code.toChar())
                        continue
                    }
                    out.append(escaped)
                }
                else -> out.append(escaped)
            }
            i++
        }
        return out.toString()
    }

    private fun extractPath(lines: List<String>, fallbackPath: String): String {
        val head = lines.take(60)
        for (line in head) {
            when {
                line.startsWith("diff --cc ") -> return line.removePrefix("diff --cc ").trim()
                line.startsWith("diff --combined ") -> return line.removePrefix("diff --combined ").trim()
                line.startsWith("+++ ") -> normalizeDiffPath(line.removePrefix("+++ "))?.let { return it }
                line.startsWith("rename to ") -> unquotePath(line.removePrefix("rename to ")).takeIf { it.isNotEmpty() }?.let { return it }
            }
        }
        for (line in head) {
            if (line.startsWith("diff --git ")) {
                val (path, _) = parseDiffGit(line)
                if (path.isNotEmpty()) return path
            }
        }
        for (line in head) {
            if (line.startsWith("--- ")) normalizeDiffPath(line.removePrefix("--- "))?.let { return it }
        }
        return fallbackPath
    }

    private fun isBinaryMarker(line: String): Boolean =
        line.startsWith("Binary files ") || line.startsWith("Binary file ") || line == "GIT binary patch"

    private fun isHeaderMeta(line: String): Boolean =
        line.startsWith("index ") ||
            line.startsWith("new file mode ") ||
            line.startsWith("deleted file mode ") ||
            line.startsWith("old mode ") ||
            line.startsWith("new mode ") ||
            line.startsWith("similarity index ") ||
            line.startsWith("dissimilarity index ") ||
            line.startsWith("unmerged ")

    private fun splitLines(input: String): List<String> {
        val withoutTrailing = if (input.endsWith("\n")) input.dropLast(1) else input
        if (withoutTrailing.isEmpty()) return emptyList()
        return withoutTrailing.split('\n').map { it.removeSuffix("\r") }
    }

    private class FileBuilder(
        var path: String,
        var oldPath: String? = null,
    ) {
        val hunks = mutableListOf<DiffHunk>()
        val meta = mutableListOf<String>()
        var additions = 0
        var deletions = 0
        var binary = false
        var combined = false

        fun build(): DiffFile = DiffFile(
            path = path,
            oldPath = oldPath?.takeIf { it.isNotEmpty() && it != path },
            hunks = hunks.toList(),
            meta = meta.toList(),
            additions = additions,
            deletions = deletions,
            binary = binary,
            combined = combined,
        )
    }

    private data class ParsedHunk(
        val oldStart: Int,
        val oldCount: Int,
        val newStart: Int,
        val newCount: Int,
        val header: String,
        val prefixWidth: Int,
        val combined: Boolean,
    )

    private class HunkBuilder(private val spec: ParsedHunk) {
        val prefixWidth: Int get() = spec.prefixWidth
        val combined: Boolean get() = spec.combined
        private val lines = mutableListOf<DiffLine>()
        private var oldCursor = spec.oldStart
        private var newCursor = spec.newStart

        fun addContext(text: String) {
            lines += DiffLine(DiffLineKind.CONTEXT, text, oldCursor++, newCursor++)
        }

        fun addAdded(text: String) {
            lines += DiffLine(DiffLineKind.ADDED, text, null, newCursor++)
        }

        fun addDeleted(text: String) {
            lines += DiffLine(DiffLineKind.DELETED, text, oldCursor++, null)
        }

        fun addMeta(text: String) {
            lines += DiffLine(DiffLineKind.META, text)
        }

        fun build(): DiffHunk = DiffHunk(
            oldStart = spec.oldStart,
            oldCount = spec.oldCount,
            newStart = spec.newStart,
            newCount = spec.newCount,
            header = spec.header,
            lines = lines.toList(),
        )
    }

    private val normalHunk = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@(.*)$""")
    private val rangeRegex = Regex("""^[+-](\d+)(?:,(\d+))?$""")
    private val whitespace = Regex("""\s+""")
    private val gitTokens = Regex(""""((?:[^"\\]|\\.)*)"|(\S+)""")
}
