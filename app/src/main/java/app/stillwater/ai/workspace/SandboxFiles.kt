package app.stillwater.ai.workspace

import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.URLConnection
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.file.Files

/**
 * The limits of a sandbox folder. Chosen so that the agent's tools and a Python run stay quick on a phone:
 * the folder itself may hold large files of any type (up to [QUOTA_BYTES] in all), but the agent reads text
 * a slice at a time and Python receives a bounded copy of the folder (see [SandboxFiles.pythonSnapshot]).
 */
internal object SandboxLimits {
    /** Everything in one sandbox folder. A write or a Python result that would go over it is refused. */
    const val QUOTA_BYTES = 256L * 1024 * 1024

    /** Text one `write_sandbox_file` call may write. */
    const val MAX_WRITE_BYTES = 1024 * 1024

    /** Bytes `read_sandbox_file` returns by default, and at most, per call. */
    const val DEFAULT_READ_BYTES = 16 * 1024
    const val MAX_READ_BYTES = 64 * 1024

    /** Entries `list_sandbox_files` shows per call. */
    const val MAX_LIST_ENTRIES = 500

    /** A Python script saved in the sandbox and run by path. */
    const val MAX_SCRIPT_BYTES = 256 * 1024

    /** Copied into Python for one run: per file, in all, and how many files. Larger files are left out. */
    const val PYTHON_MAX_FILE_BYTES = 8 * 1024 * 1024
    const val PYTHON_MAX_TOTAL_BYTES = 16L * 1024 * 1024
    const val PYTHON_MAX_FILES = 1000

    /** Path rules: characters in a whole path, bytes in one name, and folder depth. */
    const val MAX_PATH_CHARS = 512
    const val MAX_NAME_BYTES = 128
    const val MAX_DEPTH = 16
}

/** A sandbox file request that can't be done (a path that isn't allowed, a missing script); the message is returned to the model. */
internal class SandboxPathException(message: String) : IllegalArgumentException(message)

/**
 * Path rules for sandbox files, shared by the tools and Python's write-back. A path is relative to the
 * sandbox folder and uses `/`. It is normalised (empty and `.` segments dropped) and refused when it is
 * absolute, has a `..` segment, a backslash or control character, a segment starting with `.` (hidden and
 * internal files, such as the temporary files writes go through), or is too long or deep.
 */
internal object SandboxPath {
    /** The normalised path ("" for the folder itself), or throws [SandboxPathException]. */
    fun normalize(raw: String, allowRoot: Boolean = false): String {
        if (raw.startsWith("/")) throw SandboxPathException("Use a path relative to the sandbox folder, not an absolute path.")
        if (raw.length > SandboxLimits.MAX_PATH_CHARS) throw SandboxPathException("That path is too long.")
        if (raw.any { it == '\\' || it.isISOControl() }) throw SandboxPathException("Paths can't contain backslashes or control characters.")
        val segments = raw.split('/').filter { it.isNotEmpty() && it != "." }
        for (segment in segments) {
            if (segment == "..") throw SandboxPathException("Paths can't leave the sandbox folder (no '..').")
            if (segment.startsWith(".")) throw SandboxPathException("Names starting with '.' are reserved in the sandbox.")
            if (segment.encodeToByteArray().size > SandboxLimits.MAX_NAME_BYTES) throw SandboxPathException("A name in that path is too long.")
        }
        if (segments.size > SandboxLimits.MAX_DEPTH) throw SandboxPathException("That path has too many folders.")
        if (segments.isEmpty() && !allowRoot) throw SandboxPathException("Give a file or folder path inside the sandbox.")
        return segments.joinToString("/")
    }

    /** Whether [path] is already a valid, normalised, non-root path. */
    fun isValid(path: String): Boolean =
        runCatching { normalize(path) == path }.getOrDefault(false)
}

/** A file in a sandbox folder, for listing. */
internal data class SandboxEntry(val path: String, val folder: Boolean, val size: Long) {
    /** The last segment of [path]. */
    val name: String get() = path.substringAfterLast('/')
}

/** What Python gets for one run: files (by path) under the limits, every folder, and what was left out. */
internal class PythonSnapshot(
    val files: Map<String, ByteArray>,
    val folders: List<String>,
    val skipped: List<String>,
)

/**
 * The files of one sandbox folder ([root]) on disk, for the assistant's tools and the file manager. Not
 * thread-safe on its own: every change happens under the sandbox's lock in [SandboxLocks] (`AiWorkspace` holds it
 * around every tool call, the Sandboxes view around each delete). Every path goes through [SandboxPath] and then
 * [resolve], which also refuses symbolic links anywhere on the way, so nothing here leaves [root].
 */
internal class SandboxFiles(
    private val root: File,
    /** The most this folder may hold; [SandboxLimits.QUOTA_BYTES] except in tests. */
    private val quota: Long = SandboxLimits.QUOTA_BYTES,
) {
    private val rootCanonical: File by lazy { root.canonicalFile }

    /** The file for normalised [path] inside [root], refusing symbolic links and anything outside [root]. */
    fun resolve(path: String): File {
        var current = root
        if (path.isNotEmpty()) {
            for (segment in path.split('/')) {
                current = File(current, segment)
                if (Files.isSymbolicLink(current.toPath())) throw SandboxPathException("Links aren't followed in the sandbox.")
            }
        }
        val canonical = current.canonicalFile
        if (canonical != rootCanonical && !canonical.path.startsWith(rootCanonical.path + File.separator)) {
            throw SandboxPathException("Paths can't leave the sandbox folder.")
        }
        return current
    }

    /** Every visible file and folder under [path] (recursive, sorted, links and hidden names skipped). */
    fun walk(path: String = ""): List<SandboxEntry> {
        val start = resolve(path)
        val entries = mutableListOf<SandboxEntry>()
        fun visit(dir: File, prefix: String) {
            for (child in dir.listFiles().orEmpty().sortedBy { it.name }) {
                if (child.name.startsWith(".") || Files.isSymbolicLink(child.toPath())) continue
                val childPath = if (prefix.isEmpty()) child.name else "$prefix/${child.name}"
                if (!SandboxPath.isValid(childPath)) continue
                if (child.isDirectory) {
                    entries += SandboxEntry(childPath, true, 0)
                    visit(child, childPath)
                } else if (child.isFile) {
                    entries += SandboxEntry(childPath, false, child.length())
                }
            }
        }
        if (start.isDirectory) visit(start, path)
        return entries
    }

    /**
     * The visible files and folders directly in folder [path] (not recursive): folders first, then files, each by
     * name. Links, hidden names and names the path rules refuse are left out, as in [walk]. Null when [path]
     * isn't a folder (any more).
     */
    fun children(path: String = ""): List<SandboxEntry>? {
        val dir = resolve(path)
        if (!dir.isDirectory) return null
        return dir.listFiles().orEmpty().mapNotNull { child ->
            val childPath = if (path.isEmpty()) child.name else "$path/${child.name}"
            when {
                child.name.startsWith(".") || Files.isSymbolicLink(child.toPath()) -> null
                !SandboxPath.isValid(childPath) -> null
                child.isDirectory -> SandboxEntry(childPath, true, 0)
                child.isFile -> SandboxEntry(childPath, false, child.length())
                else -> null
            }
        }.sortedWith(compareBy<SandboxEntry> { !it.folder }.thenBy { it.name.lowercase() }.thenBy { it.name })
    }

    /** Bytes used by every file in the folder, hidden ones included. */
    fun usage(): Long = root.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
        .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }.sumOf { it.length() }

    fun list(rawPath: String?): String {
        val path = SandboxPath.normalize(rawPath.orEmpty(), allowRoot = true)
        val start = resolve(path)
        if (path.isNotEmpty() && !start.exists()) return "Folder not found."
        if (start.isFile) return "$path (${formatSize(start.length())})"
        val entries = walk(path)
        if (entries.isEmpty()) return if (path.isEmpty()) "The sandbox folder is empty." else "$path/ is empty."
        return buildString {
            for (entry in entries.take(SandboxLimits.MAX_LIST_ENTRIES)) {
                appendLine(if (entry.folder) "${entry.path}/" else "${entry.path} (${formatSize(entry.size)})")
            }
            if (entries.size > SandboxLimits.MAX_LIST_ENTRIES) {
                appendLine("… ${entries.size - SandboxLimits.MAX_LIST_ENTRIES} more; list a subfolder to see them.")
            }
            append("${formatSize(usage())} of ${formatSize(quota)} used.")
        }
    }

    /**
     * Up to [length] bytes of the text file at [rawPath] from byte [offset], cut on UTF-8 character
     * boundaries. A slice that isn't the whole file ends with a note saying where to read on. A file that
     * isn't UTF-8 text (it has a NUL byte or invalid UTF-8) is described instead of read.
     */
    fun read(rawPath: String, offset: Long = 0, length: Int = SandboxLimits.DEFAULT_READ_BYTES): String {
        val path = SandboxPath.normalize(rawPath)
        val file = resolve(path)
        if (file.isDirectory) return "$path is a folder; use list_sandbox_files."
        if (!file.isFile) return "File not found."
        require(offset >= 0) { "offset must be 0 or more" }
        val size = file.length()
        if (offset > size) return "$path has only $size bytes."
        val wanted = length.coerceIn(1, SandboxLimits.MAX_READ_BYTES)
        // Read a few bytes either side so the slice can be moved onto character boundaries.
        val from = (offset - 3).coerceAtLeast(0)
        val raw = RandomAccessFile(file, "r").use { access ->
            access.seek(from)
            val buffer = ByteArray(minOf(size - from, (offset - from) + wanted + 6L).toInt())
            access.readFully(buffer)
            buffer
        }
        if (raw.any { it == 0.toByte() }) return binary(path, size)
        var start = (offset - from).toInt()
        while (start < raw.size && start > 0 && raw[start].isContinuation()) start++
        var end = minOf(raw.size, start + wanted)
        if (from + end < size) while (end > start && end < raw.size && raw[end].isContinuation()) end--
        val text = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(raw, start, end - start)).toString()
        } catch (_: CharacterCodingException) {
            return binary(path, size)
        }
        val first = from + start
        val last = from + end
        return if (first == 0L && last == size) text
        else "$text\n\n[Bytes $first–$last of $size. Read on with offset $last.]"
    }

    /** Creates or replaces the text file at [rawPath], creating its folders. */
    fun write(rawPath: String, text: String): String {
        val path = SandboxPath.normalize(rawPath)
        val bytes = text.encodeToByteArray()
        if (bytes.size > SandboxLimits.MAX_WRITE_BYTES) {
            return "That text is over ${formatSize(SandboxLimits.MAX_WRITE_BYTES.toLong())}; write it in Python instead."
        }
        val file = resolve(path)
        if (file.isDirectory) return "$path is a folder."
        if (!fitsQuota(bytes.size.toLong() - (if (file.isFile) file.length() else 0))) return quotaMessage()
        ensureParents(path) ?: return "A file is in the way of $path's folder."
        replace(file, bytes)
        return "Saved $path."
    }

    /** Deletes a file, or a folder (one with anything in it only when [recursive]). */
    fun delete(rawPath: String, recursive: Boolean): String {
        val path = SandboxPath.normalize(rawPath)
        val file = resolve(path)
        return when {
            file.isFile -> if (file.delete()) "Deleted $path." else "Couldn't delete $path."
            file.isDirectory -> {
                if (!recursive && file.list().orEmpty().isNotEmpty()) {
                    "$path/ isn't empty. Pass recursive: true to delete it and everything in it."
                } else if (file.deleteRecursively()) "Deleted $path/." else "Couldn't delete all of $path/."
            }
            else -> "File not found."
        }
    }

    /** One approved change. Missing parents and existing targets cause no write. */
    fun createOneFolder(rawPath: String): String {
        val path = SandboxPath.normalize(rawPath)
        val target = resolve(path)
        if (!target.parentFile.isDirectory || target.exists()) return "Couldn't create one folder at $path."
        Files.createDirectory(target.toPath())
        return "Created sandbox folder $path."
    }

    fun makeFolder(rawPath: String): String {
        val path = SandboxPath.normalize(rawPath)
        val file = resolve(path)
        if (file.isDirectory) return "$path/ already exists."
        if (file.exists()) return "$path is a file."
        ensureParents("$path/x") ?: return "A file is in the way of $path."
        return "Created $path/."
    }

    /** Moves or renames a file or folder inside the sandbox; never replaces anything. */
    fun move(rawFrom: String, rawTo: String): String {
        val from = SandboxPath.normalize(rawFrom)
        val to = SandboxPath.normalize(rawTo)
        val source = resolve(from)
        val target = resolve(to)
        if (!source.exists()) return "File not found."
        if (target.exists()) return "$to already exists."
        if (to == from || to.startsWith("$from/")) return "A folder can't be moved into itself."
        ensureParents(to) ?: return "A file is in the way of $to's folder."
        return if (source.renameTo(target)) "Moved $from to $to." else "Couldn't move $from."
    }

    /** The file at [rawPath], for copying it out (#19); throws with the message for the model when it isn't a file. */
    fun file(rawPath: String): File {
        val path = SandboxPath.normalize(rawPath)
        val file = resolve(path)
        if (file.isDirectory) throw SandboxPathException("$path is a folder. Copy its files one at a time.")
        if (!file.isFile) throw SandboxPathException("File not found.")
        return file
    }

    /**
     * Copies what [open] reads into folder [rawFolder] ("" for the top, created if missing) as [name], or, when that
     * name is taken, the first free "name (2).ext", "name (3).ext"… (#19): an existing file is never replaced. The
     * bytes go through a hidden temporary file that is renamed into place only once all of them fit the quota
     * ([size], when known, is checked before anything is read). Returns the new file's path; throws
     * [SandboxPathException] with the message for the model or the owner when it can't.
     */
    fun copyIn(rawFolder: String, name: String, size: Long?, open: () -> InputStream): String {
        val folder = SandboxPath.normalize(rawFolder, allowRoot = true)
        val dir = resolve(folder)
        if (dir.exists() && !dir.isDirectory) throw SandboxPathException("$folder is a file, not a folder.")
        if (size != null && !fitsQuota(size)) throw SandboxPathException(quotaMessage())
        val path = freeName(folder, name)
        ensureParents(path) ?: throw SandboxPathException("A file is in the way of $folder/.")
        val target = resolve(path)
        val temp = File(target.parentFile, ".copy-${System.nanoTime()}.tmp")
        try {
            val room = quota - usage()
            var copied = 0L
            open().use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        copied += read
                        if (copied > room) throw SandboxPathException(quotaMessage())
                        output.write(buffer, 0, read)
                    }
                }
            }
            if (target.exists() || !temp.renameTo(target)) throw IOException("Couldn't save $path")
        } finally {
            temp.delete()
        }
        return path
    }

    /** [name] in [folder], or the first "base (n).ext" not taken, as a valid path; throws when there is none. */
    private fun freeName(folder: String, name: String): String {
        val dot = name.lastIndexOf('.').takeIf { it > 0 }
        val base = dot?.let { name.substring(0, it) } ?: name
        val ext = dot?.let { name.substring(it) }.orEmpty()
        for (n in 1..MAX_COPIES) {
            val candidate = if (n == 1) name else "$base ($n)$ext"
            val path = if (folder.isEmpty()) candidate else "$folder/$candidate"
            if (!SandboxPath.isValid(path)) throw SandboxPathException("\"$candidate\" isn't a name the sandbox allows.")
            if (!resolve(path).exists()) return path
        }
        throw SandboxPathException("There are already $MAX_COPIES files called $name there.")
    }

    /** The text of the Python script at [rawPath]; a missing or too long one throws with the message for the model. */
    fun script(rawPath: String): String {
        val file = resolve(SandboxPath.normalize(rawPath))
        if (!file.isFile) throw SandboxPathException("Script not found.")
        if (file.length() > SandboxLimits.MAX_SCRIPT_BYTES) throw SandboxPathException("That script is too long to run.")
        return file.readText()
    }

    /**
     * A copy of the folder for one Python run: every folder, and files in path order while they fit the
     * per-file, total and count limits. The others are listed in [PythonSnapshot.skipped].
     */
    fun pythonSnapshot(): PythonSnapshot {
        val files = LinkedHashMap<String, ByteArray>()
        val folders = mutableListOf<String>()
        val skipped = mutableListOf<String>()
        var total = 0L
        for (entry in walk()) {
            if (entry.folder) { folders += entry.path; continue }
            if (entry.size > SandboxLimits.PYTHON_MAX_FILE_BYTES || total + entry.size > SandboxLimits.PYTHON_MAX_TOTAL_BYTES ||
                files.size >= SandboxLimits.PYTHON_MAX_FILES
            ) {
                skipped += entry.path
                continue
            }
            val bytes = resolve(entry.path).readBytes()
            files[entry.path] = bytes
            total += bytes.size
        }
        return PythonSnapshot(files, folders, skipped)
    }

    /**
     * Saves what a Python run changed, after checking all of it: [changed] files are written (any path),
     * [deleted] files are deleted only if Python was given them ([given]), new [folders] are created, and
     * folders Python was given but no longer has are removed if they are empty. Null on success, otherwise
     * why nothing was saved.
     */
    fun applyPython(
        given: PythonSnapshot,
        changed: Map<String, ByteArray>,
        deleted: List<String>,
        folders: List<String>,
    ): String? {
        val paths = changed.keys + deleted + folders
        if (paths.any { !SandboxPath.isValid(it) }) return "Python returned a path that isn't allowed in the sandbox."
        if (changed.size > SandboxLimits.PYTHON_MAX_FILES) return "Python changed more than ${SandboxLimits.PYTHON_MAX_FILES} files."
        if (changed.values.any { it.size > SandboxLimits.PYTHON_MAX_FILE_BYTES } ||
            changed.values.sumOf { it.size.toLong() } > SandboxLimits.PYTHON_MAX_TOTAL_BYTES
        ) return "Python's output is over the limits (${formatSize(SandboxLimits.PYTHON_MAX_FILE_BYTES.toLong())} per file, " +
            "${formatSize(SandboxLimits.PYTHON_MAX_TOTAL_BYTES)} in all)."
        val removals = deleted.filter { it in given.files && it !in changed }
        val targets = try {
            paths.associateWith(::resolve)
        } catch (e: SandboxPathException) {
            return e.message
        }
        if (changed.keys.any { targets.getValue(it).isDirectory }) return "Python wrote a file where the sandbox has a folder."
        var delta = 0L
        for ((path, bytes) in changed) delta += bytes.size - targets.getValue(path).let { if (it.isFile) it.length() else 0 }
        for (path in removals) delta -= targets.getValue(path).let { if (it.isFile) it.length() else 0 }
        if (!fitsQuota(delta)) return quotaMessage()

        for (path in removals) targets.getValue(path).delete()
        for (folder in folders.sorted()) ensureParents("$folder/x") ?: return "A file is in the way of $folder/."
        for ((path, bytes) in changed) {
            ensureParents(path) ?: return "A file is in the way of $path's folder."
            replace(targets.getValue(path), bytes)
        }
        val kept = folders.toSet()
        for (folder in given.folders.sortedByDescending { it.length }) {
            if (folder in kept) continue
            val dir = resolve(folder)
            if (dir.isDirectory && dir.list().orEmpty().isEmpty()) dir.delete()
        }
        return null
    }

    private fun fitsQuota(delta: Long) = delta <= 0 || usage() + delta <= quota

    private fun quotaMessage() = "The sandbox is full (${formatSize(quota)}). Delete something first."

    /** Creates the folders above [path]; null when a file is in the way. */
    private fun ensureParents(path: String): Unit? {
        var current = root
        val segments = path.split('/').dropLast(1)
        root.mkdirs()
        for (segment in segments) {
            current = File(current, segment)
            if (Files.isSymbolicLink(current.toPath())) throw SandboxPathException("Links aren't followed in the sandbox.")
            if (current.isFile) return null
            if (!current.isDirectory && !current.mkdir()) return null
        }
        return Unit
    }

    /** Writes [bytes] to [file] through a hidden temporary file next to it, then renames it into place. */
    private fun replace(file: File, bytes: ByteArray) {
        if (file.isFile && file.length() == bytes.size.toLong() && file.readBytes().contentEquals(bytes)) return
        val temp = File(file.parentFile, ".${file.name}.tmp")
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(file)) throw IOException("Couldn't save ${file.name}")
        } finally {
            temp.delete()
        }
    }

    private fun binary(path: String, size: Long): String {
        val type = URLConnection.guessContentTypeFromName(path.substringAfterLast('/')) ?: "unknown type"
        return "$path isn't UTF-8 text ($type, ${formatSize(size)}), so it can't be read here. Use run_python to work with it."
    }

    private fun Byte.isContinuation() = (toInt() and 0xC0) == 0x80

    companion object {
        /** Copies of one name [copyIn] tries ("name (2).ext" up to this) before giving up. */
        private const val MAX_COPIES = 999

        fun formatSize(bytes: Long): String = when {
            bytes < 1024 -> "$bytes B"
            bytes < 1024 * 1024 -> "%.1f KiB".format(java.util.Locale.ROOT, bytes / 1024.0)
            else -> "%.1f MiB".format(java.util.Locale.ROOT, bytes / (1024.0 * 1024))
        }
    }
}
