package app.stillwater.ai.diff

/**
 * #104: parses `git status --porcelain=v2 --branch -z`, and the older `--porcelain -z` fallback, into [GitStatus].
 *
 * With `-z` records and paths are NUL-separated, so paths with spaces (and other characters) need no unquoting.
 * For rename/copy entries in porcelain v2, the path is the destination and the following NUL token is the source
 * path; porcelain v1 writes the same order (`XY new\0old\0`). A path changed in both index and working tree is
 * emitted once per side with that side's status. Malformed or unknown records are ignored, never thrown.
 */
object GitStatusParser {
    fun parsePorcelainV2(output: String): GitStatus {
        val tokens = tokens(output)
        var branch: String? = null
        var detached = false
        var oid: String? = null
        var upstream: String? = null
        var ahead: Int? = null
        var behind: Int? = null
        val files = mutableListOf<ChangedFile>()
        var i = 0
        while (i < tokens.size) {
            val raw = tokens[i++]
            if (raw.isEmpty()) continue
            when {
                raw.startsWith("# ") -> {
                    val header = raw.removePrefix("# ")
                    when {
                        header.startsWith("branch.oid ") -> {
                            val value = header.removePrefix("branch.oid ").trim()
                            oid = value.takeUnless { it.isEmpty() || it == "(initial)" }
                        }
                        header.startsWith("branch.head ") -> {
                            val value = header.removePrefix("branch.head ").trim()
                            if (value == "(detached)") {
                                detached = true
                                branch = null
                            } else if (value.isNotEmpty()) {
                                detached = false
                                branch = value
                            }
                        }
                        header.startsWith("branch.upstream ") -> {
                            upstream = header.removePrefix("branch.upstream ").trim().takeIf { it.isNotEmpty() }
                        }
                        header.startsWith("branch.ab ") -> {
                            parseAheadBehind(header.removePrefix("branch.ab "))?.let { (plus, minus) ->
                                ahead = plus
                                behind = minus
                            }
                        }
                    }
                }
                raw.startsWith("1 ") -> parseOrdinary(raw)?.let(files::addAll)
                raw.startsWith("2 ") -> {
                    val oldPath = tokens.getOrNull(i)
                    if (oldPath != null) i++
                    parseRename(raw, oldPath)?.let(files::addAll)
                }
                raw.startsWith("u ") -> parseUnmerged(raw)?.let(files::add)
                raw.startsWith("? ") -> {
                    val path = raw.substring(2)
                    if (path.isNotEmpty()) {
                        files += ChangedFile(path, status = ChangeStatus.ADDED, unstaged = true, untracked = true)
                    }
                }
                raw.startsWith("! ") -> Unit // ignored paths aren't changes
                else -> Unit // unknown record: ignore rather than fail the whole status
            }
        }
        return GitStatus(branch, detached, oid, upstream, ahead, behind, files)
    }

    /**
     * Parses `git status --porcelain -z`. Branch information isn't in porcelain v1, so the caller passes the branch
     * (and whether HEAD is detached) resolved separately.
     */
    fun parsePorcelainV1(output: String, branch: String? = null, detached: Boolean = false): GitStatus {
        val tokens = tokens(output)
        val files = mutableListOf<ChangedFile>()
        var i = 0
        while (i < tokens.size) {
            val raw = tokens[i++]
            if (raw.length < 3 || raw[2] != ' ') continue
            val x = raw[0]
            val y = raw[1]
            var path = raw.substring(3)
            if (path.isEmpty()) continue
            if (x == '?' && y == '?') {
                files += ChangedFile(path, status = ChangeStatus.ADDED, unstaged = true, untracked = true)
                continue
            }
            if (x == '!' && y == '!') continue
            val rename = x == 'R' || x == 'C' || y == 'R' || y == 'C'
            var oldPath: String? = null
            if (rename) {
                val next = tokens.getOrNull(i)
                if (next != null) {
                    i++
                    oldPath = next.takeIf { it.isNotEmpty() }
                } else if ('\t' in path) {
                    val parts = path.split('\t', limit = 2)
                    path = parts[0]
                    oldPath = parts.getOrNull(1)?.takeIf { it.isNotEmpty() }
                }
            }
            if (isConflict(x, y)) {
                files += ChangedFile(path, oldPath, status = ChangeStatus.CONFLICT, staged = true, unstaged = true)
                continue
            }
            statusFor(x)?.let { status ->
                files += ChangedFile(path, oldPathFor(status, oldPath), status, staged = true)
            }
            statusFor(y)?.let { status ->
                files += ChangedFile(path, oldPathFor(status, oldPath), status, unstaged = true)
            }
        }
        return GitStatus(branch = branch, detached = detached, files = files)
    }

    private fun parseOrdinary(raw: String): List<ChangedFile>? {
        // 1 <XY> <sub> <mH> <mI> <mW> <hH> <hI> <path> (8 fields before the path).
        val parts = raw.split(' ', limit = 9)
        if (parts.size < 9) return null
        val xy = parts[1]
        val path = parts[8]
        if (xy.length < 2 || path.isEmpty()) return null
        val changed = mutableListOf<ChangedFile>()
        statusFor(xy[0])?.let { changed += ChangedFile(path, status = it, staged = true) }
        statusFor(xy[1])?.let { changed += ChangedFile(path, status = it, unstaged = true) }
        return changed.takeIf { it.isNotEmpty() }
    }

    private fun parseRename(raw: String, oldPathToken: String?): List<ChangedFile>? {
        // 2 <XY> <sub> <mH> <mI> <mW> <hH> <hI> <Xscore> <path> (9 fields before the path).
        val parts = raw.split(' ', limit = 10)
        if (parts.size < 10) return null
        val xy = parts[1]
        var path = parts[9]
        var oldPath = oldPathToken
        if ('\t' in path && oldPath == null) {
            val split = path.split('\t', limit = 2)
            path = split[0]
            oldPath = split.getOrNull(1)
        }
        if (xy.length < 2 || path.isEmpty()) return null
        val source = oldPath?.takeIf { it.isNotEmpty() }
        val changed = mutableListOf<ChangedFile>()
        statusFor(xy[0])?.let { status ->
            changed += ChangedFile(path, oldPathFor(status, source), status, staged = true)
        }
        statusFor(xy[1])?.let { status ->
            changed += ChangedFile(path, oldPathFor(status, source), status, unstaged = true)
        }
        return changed.takeIf { it.isNotEmpty() }
    }

    private fun parseUnmerged(raw: String): ChangedFile? {
        // u <XY> <sub> <m1> <m2> <m3> <mW> <h1> <h2> <h3> <path> (10 fields before the path).
        val parts = raw.split(' ', limit = 11)
        if (parts.size < 11) return null
        val path = parts[10]
        if (path.isEmpty()) return null
        return ChangedFile(path, status = ChangeStatus.CONFLICT, staged = true, unstaged = true)
    }

    private fun parseAheadBehind(value: String): Pair<Int, Int>? {
        val match = aheadBehind.matchEntire(value.trim()) ?: return null
        val ahead = match.groupValues[1].toIntOrNull() ?: return null
        val behind = match.groupValues[2].toIntOrNull() ?: return null
        return ahead to behind
    }

    private fun statusFor(code: Char): ChangeStatus? = when (code) {
        'A' -> ChangeStatus.ADDED
        'M' -> ChangeStatus.MODIFIED
        'D' -> ChangeStatus.DELETED
        'R' -> ChangeStatus.RENAMED
        'C' -> ChangeStatus.COPIED
        'T' -> ChangeStatus.TYPE_CHANGED
        'U' -> ChangeStatus.CONFLICT
        else -> null
    }

    private fun isConflict(x: Char, y: Char): Boolean =
        x == 'U' || y == 'U' || (x == 'A' && y == 'A') || (x == 'D' && y == 'D')

    /** The source path only belongs to a rename/copy entry; a later modification of the same file is just M. */
    private fun oldPathFor(status: ChangeStatus, oldPath: String?): String? =
        oldPath?.takeIf { status == ChangeStatus.RENAMED || status == ChangeStatus.COPIED }

    private fun tokens(output: String): List<String> =
        if ('\u0000' in output) output.split('\u0000')
        else output.split('\n').map { it.removeSuffix("\r") }

    private val aheadBehind = Regex("""\+(\d+)\s+-(\d+)""")
}
