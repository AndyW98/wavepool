package app.stillwater.ai.workspace

import app.stillwater.core.model.FileKind
import app.stillwater.core.model.IngestStatus
import app.stillwater.core.model.MediaLocation
import app.stillwater.data.local.LocalFile
import app.stillwater.data.local.LocalLibrary
import app.stillwater.storage.LibraryStorage
import app.stillwater.storage.sharedFileName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream

/** How a copy between a sandbox and the library went: [message] is shown to the owner or returned to the model. */
internal sealed interface SandboxCopyResult {
    val message: String

    /** Copied. [id] is the new library file's id (to the library) or the new sandbox path (to a sandbox). */
    data class Copied(val id: String, override val message: String) : SandboxCopyResult

    /** Nothing was copied, and why. */
    data class Refused(override val message: String) : SandboxCopyResult
}

/**
 * Copies one file between an assistant sandbox and this device's library (#19), for the file manager and the
 * assistant's two copy tools. Both directions take the sandbox's lock in [SandboxLocks] (the one the assistant's
 * file tools and the Sandboxes view hold) while they touch the sandbox folder.
 *
 * - **To the library**: the sandbox file is copied to a staging file ([LibraryStorage.newSharedInput], named like
 *   the original so its kind is detected) under the lock, then added through [LocalLibrary.addStagedCopy], which
 *   submits an `IngestRequest.File` to the one ingest pipeline. The sandbox file is left as it was.
 * - **To a sandbox**: the file is looked up with [LocalLibrary.get], so a file in the Trash or a peer's file (never
 *   in `local_files`) can't be named. Only a ready file is copied: a managed one from its library file, a linked
 *   one through [openUri] (its content URI). The sandbox's 256 MiB quota applies, and an existing file is never
 *   replaced: a taken name becomes "name (2).ext" ([SandboxFiles.copyIn]).
 */
internal class SandboxLibraryCopy(
    private val library: LocalLibrary,
    private val storage: LibraryStorage,
    private val locks: SandboxLocks,
    /** Opens a linked (REFERENCE) file's content URI; null when it can't be read. */
    private val openUri: (String) -> InputStream? = { null },
    /** The most a sandbox folder may hold; [SandboxLimits.QUOTA_BYTES] except in tests. */
    private val quota: Long = SandboxLimits.QUOTA_BYTES,
) {
    /**
     * Copies the file at [rawPath] in the sandbox folder [sandbox] into the library, in the folder [folder] returns
     * (null = Unsorted; it is asked only once the file has been read, so a missing file creates no folder).
     */
    suspend fun toLibrary(sandbox: File, rawPath: String, folder: suspend () -> Long? = { null }): SandboxCopyResult {
        val staged = try {
            locks.withLock(sandbox) {
                withContext(Dispatchers.IO) {
                    val source = SandboxFiles(sandbox, quota).file(rawPath)
                    val target = storage.newSharedInput(source.name)
                    try {
                        source.copyTo(target, overwrite = true)
                    } catch (e: IOException) {
                        discard(target)
                        throw e
                    }
                    target
                }
            }
        } catch (e: SandboxPathException) {
            return SandboxCopyResult.Refused(e.message.orEmpty())
        } catch (_: IOException) {
            return SandboxCopyResult.Refused("Couldn't read that file in the sandbox.")
        }
        val name = staged.name
        return try {
            val id = library.addStagedCopy(staged, name, folder())
            SandboxCopyResult.Copied(id, "Copied $name to your library.")
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) { discard(staged) }
            throw e
        } catch (e: IllegalArgumentException) {
            withContext(Dispatchers.IO) { discard(staged) }
            SandboxCopyResult.Refused(e.message ?: "Couldn't add $name to your library.")
        }
    }

    /** Copies library file [fileId] into folder [rawFolder] ("" for the top) of the sandbox folder [sandbox]. */
    suspend fun toSandbox(fileId: String, sandbox: File, rawFolder: String = ""): SandboxCopyResult {
        val file = fileId.trim().takeIf(String::isNotEmpty)?.let { library.get(it) }
            ?: return SandboxCopyResult.Refused(NO_FILE)
        if (file.status != IngestStatus.READY) {
            return SandboxCopyResult.Refused("\"${file.title}\" isn't ready yet. Try again once it has been added.")
        }
        val (path, uri) = library.mediaFileOrUri(file)
        val open: () -> InputStream = when {
            path != null -> ({ path.inputStream() })
            uri != null -> ({ openUri(uri) ?: throw IOException("Can't open $uri") })
            else -> return SandboxCopyResult.Refused("\"${file.title}\" has no file on this device to copy.")
        }
        val size = path?.let { if (it.isFile) it.length() else null } ?: file.sizeBytes
        val name = fileName(file, path)
        return try {
            val copied = locks.withLock(sandbox) {
                withContext(Dispatchers.IO) { SandboxFiles(sandbox, quota).copyIn(rawFolder, name, size, open) }
            }
            SandboxCopyResult.Copied(copied, "Copied \"${file.title}\" to the sandbox as $copied.")
        } catch (e: SandboxPathException) {
            SandboxCopyResult.Refused(e.message.orEmpty())
        } catch (_: IOException) {
            SandboxCopyResult.Refused("Couldn't read \"${file.title}\". If it's a linked file, it may have been moved or deleted.")
        } catch (_: SecurityException) {
            SandboxCopyResult.Refused("Wave Pool can no longer read the linked file \"${file.title}\".")
        }
    }

    private fun discard(staged: File) {
        storage.deleteRecordingInput(staged.toURI().toString())
    }

    companion object {
        const val NO_FILE = "No file with that ID in this device's library. Use search_library to find one."

        /**
         * The name a library file gets in a sandbox: its title made safe for a file name, with the extension of the
         * library's own copy (or the kind's) unless the title already ends with it. Never starts with "." and fits the
         * sandbox's name limit with room for " (999)".
         */
        internal fun fileName(file: LocalFile, managed: File?): String {
            val ext = managed?.extension?.lowercase()?.takeIf { it.isNotEmpty() }
                ?: (file.location as? MediaLocation.Reference)?.uri?.substringAfterLast('/')?.substringAfterLast('.', "")
                    ?.lowercase()?.takeIf { it.isNotEmpty() && it.length <= 8 && it.all(Char::isLetterOrDigit) }
                ?: when (file.kind) {
                    FileKind.PDF -> "pdf"
                    FileKind.MARKDOWN -> "md"
                    FileKind.VIDEO, FileKind.OTHER -> null
                }
            // A title may have slashes ("AC/DC"); in a file name they'd be folders.
            val title = file.title.trim().replace('/', '-').replace('\\', '-').trim('.', ' ').ifEmpty { "file" }
            val withExt = if (ext == null || title.endsWith(".$ext", ignoreCase = true)) title else "$title.$ext"
            val safe = sharedFileName(withExt).trimStart('.', ' ').ifBlank { "file" + (ext?.let { ".$it" } ?: "") }
            return fitName(if (safe.startsWith(".")) "file$safe" else safe)
        }

        /** Shortens [name]'s base until "base (999).ext" fits [SandboxLimits.MAX_NAME_BYTES]. */
        internal fun fitName(name: String): String {
            val dot = name.lastIndexOf('.').takeIf { it > 0 }
            var base = dot?.let { name.substring(0, it) } ?: name
            val ext = dot?.let { name.substring(it) }.orEmpty()
            val room = SandboxLimits.MAX_NAME_BYTES - " (999)".length - ext.encodeToByteArray().size
            while (base.isNotEmpty() && base.encodeToByteArray().size > room) base = base.dropLast(1)
            return base.trimEnd().ifEmpty { "file" } + ext
        }
    }
}
