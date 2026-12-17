package app.stillwater.storage

import java.io.File
import java.net.URI
import java.nio.file.Files

/** The one rule for ids that become path segments (file ids, version ids): safe on disk, no separators or dots. */
object SafeIds {
    private val PATTERN = Regex("[A-Za-z0-9_-]{1,128}")
    fun isSafe(id: String): Boolean = PATTERN.matches(id)
    fun require(id: String): String = id.also { require(isSafe(it)) { "Unsafe id for a storage path" } }
}

/**
 * On-disk layout of this device's library. The database is the source of truth; files follow it.
 *
 *   <root>/library/unsorted/<videoId>.<ext>   videos with no folder
 *   <root>/library/f<folderId>/<videoId>.<ext> videos in a folder (dirs keyed by id so renames are free)
 *   <root>/thumbnails/<videoId>.jpg
 *   <root>/tmp/<videoId>.part                  in-flight downloads/copies
 *
 * Paths stored in the DB are relative to [root], so the root can later move
 * (e.g. to a user-chosen SAF tree) without rewriting rows.
 */
class LibraryStorage(
    val root: File,
    /** Where a zip restore unpacks media for the ingest queue; each file is removed once ingested. */
    private val restoreStaging: File? = null,
) {
    private val libraryDir get() = File(root, "library")
    private val thumbsDir get() = File(root, "thumbnails")
    private val tmpDir get() = File(root, "tmp")

    fun folderDir(folderId: Long?): File =
        File(libraryDir, folderId?.let { "f$it" } ?: "unsorted").apply { mkdirs() }

    fun tempDir(): File = tmpDir.apply { mkdirs() }

    fun tempFile(videoId: String): File = File(tmpDir.apply { mkdirs() }, "${SafeIds.require(videoId)}.part")

    fun deleteTemp(videoId: String) {
        tempFile(videoId).delete()
    }

    /** Removes any managed media file for [videoId] in [folderId]'s directory (partial-ingest cleanup). */
    fun deleteManaged(videoId: String, folderId: Long?) {
        SafeIds.require(videoId)
        folderDir(folderId).listFiles { f -> f.name.substringBeforeLast('.') == videoId }?.forEach { it.delete() }
    }

    private val recordingInputs get() = File(root, "recordings-pending")

    fun newRecordingInput(): File =
        File.createTempFile("recording-", ".m4a", recordingInputs.apply { mkdirs() })

    /** A staged Markdown note made on the phone (e.g. a transcript), removed like a recording once ingested. */
    fun newNoteInput(prefix: String): File =
        File.createTempFile("$prefix-", ".md", recordingInputs.apply { mkdirs() })

    /** A staged photo of sheet music (picked or taken with the camera, #71), removed like a recording once ingested. */
    fun newCaptureInput(): File =
        File.createTempFile("capture-", ".jpg", recordingInputs.apply { mkdirs() })

    private val sharedInputs get() = File(root, "shared-pending")

    /**
     * A staged copy of a file another app shared with us (#52), named [displayName] (made safe) in a folder of its own,
     * so its kind is detected and the import takes its title from the real name, not a temporary one. Shared URIs only
     * grant temporary access, so they're copied here before ingest; removed once ingested.
     */
    fun newSharedInput(displayName: String?): File {
        val dir = Files.createTempDirectory(sharedInputs.apply { mkdirs() }.toPath(), "share-").toFile()
        return File(dir, sharedFileName(displayName))
    }

    /** A staged MusicXML draft converted from sheet music (#71), removed like a recording once ingested. */
    fun newScoreInput(prefix: String): File =
        File.createTempFile("$prefix-", ".musicxml", recordingInputs.apply { mkdirs() })

    /**
     * Only the app's own staging files may be removed after a managed ingest: recordings and notes,
     * and media a zip restore unpacked.
     */
    fun deleteRecordingInput(uri: String) {
        if (!uri.startsWith("file:")) return
        runCatching {
            val file = File(URI(uri)).canonicalFile
            val parent = file.parentFile
            val ownRecording = parent == recordingInputs.canonicalFile && file.extension in STAGED_EXTENSIONS
            val restored = restoreStaging != null && parent == restoreStaging.canonicalFile
            val sharedRoot = sharedInputs.canonicalFile
            val shared = parent == sharedRoot || parent?.parentFile == sharedRoot
            if (ownRecording || restored || shared) file.delete()
            // A shared copy has a folder of its own (see newSharedInput): remove it too once empty.
            if (shared && parent != sharedRoot) parent?.delete()
        }
    }

    /** `subtitles/<videoId>/<lang>.srt` */
    fun subtitleDir(videoId: String): File = File(root, "subtitles/${SafeIds.require(videoId)}")

    fun subtitles(videoId: String): Map<String, File> =
        subtitleDir(videoId).listFiles { f -> f.extension == "srt" }.orEmpty().associateBy { it.nameWithoutExtension }

    fun deleteSubtitles(videoId: String) { subtitleDir(videoId).deleteRecursively() }

    fun thumbnailFile(videoId: String): File = File(thumbsDir.apply { mkdirs() }, "${SafeIds.require(videoId)}.jpg")

    /** Moves a finished temp file into its folder and returns the relative path to store. */
    fun commitTemp(videoId: String, folderId: Long?, extension: String): String {
        SafeIds.require(videoId)
        val dest = File(folderDir(folderId), "$videoId.${sanitizeExt(extension)}")
        val tmp = tempFile(videoId)
        if (!tmp.renameTo(dest)) {
            tmp.copyTo(dest, overwrite = true)
            tmp.delete()
        }
        return relativize(dest)
    }

    fun moveToFolder(relativePath: String, folderId: Long?): String {
        val src = resolve(relativePath)
        val dest = File(folderDir(folderId), src.name)
        if (src.absolutePath == dest.absolutePath) return relativePath
        if (!src.renameTo(dest)) {
            src.copyTo(dest, overwrite = true)
            src.delete()
        }
        return relativize(dest)
    }

    fun resolve(relativePath: String): File {
        val f = File(root, relativePath).canonicalFile
        require(f.path.startsWith(root.canonicalPath + File.separator)) { "Path escapes library root" }
        return f
    }

    fun relativize(file: File): String = file.canonicalFile.relativeTo(root.canonicalFile).invariantSeparatorsPath

    fun delete(relativePath: String) {
        runCatching { resolve(relativePath).delete() }
    }

    private fun sanitizeExt(ext: String) = ext.lowercase().filter { it.isLetterOrDigit() }.take(8).ifBlank { "bin" }
}

private val STAGED_EXTENSIONS = setOf("m4a", "md", "musicxml", "jpg")

/**
 * A safe file name for a shared file called [displayName]: no folders or characters file systems reject, at most 100
 * characters before the extension, which is kept (lower case) when it looks like one: letters and digits, up to 8.
 */
internal fun sharedFileName(displayName: String?): String {
    val name = displayName?.substringAfterLast('/')?.substringAfterLast('\\')
        ?.filterNot { it.code < 0x20 || it in "/\\:*?\"<>|" }?.trim().orEmpty()
    val ext = name.substringAfterLast('.', "").lowercase().takeIf { it.isNotEmpty() && it.length <= 8 && it.all(Char::isLetterOrDigit) }
    val base = (if (ext != null) name.substringBeforeLast('.') else name).trim().take(100).trimEnd('.', ' ')
        .ifBlank { "shared" }
    return if (ext != null) "$base.$ext" else base
}
