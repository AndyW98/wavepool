package app.stillwater.recording

import java.io.File
import java.util.Properties
import java.util.UUID

/**
 * A take that is being recorded, or was when the app stopped. The audio is a raw AAC (ADTS) stream, which stays
 * readable up to the last whole frame however the process ends. The marker is a tiny file written *before* the
 * microphone opens, saying which file the take is a recording of, so it can be rescued and linked after a crash.
 */
data class PendingTake(
    val id: String,
    val audio: File,
    val marker: File,
    val fileId: String,
    val fileTitle: String,
    val folderId: Long?,
    val startedAt: Long,
)

/** The in-progress folder: `<id>.aac` plus `<id>.take`. Lives in app storage that survives restarts and isn't backed up. */
class TakeStore(private val dir: File) {
    fun begin(fileId: String, fileTitle: String, folderId: Long?, startedAt: Long): PendingTake {
        dir.mkdirs()
        val id = UUID.randomUUID().toString()
        val take = PendingTake(id, File(dir, "$id.aac"), File(dir, "$id.take"), fileId, fileTitle, folderId, startedAt)
        write(take)
        return take
    }

    /** Takes found on disk. A corrupt marker still lets its audio be recovered without a link to its file. */
    fun list(): List<PendingTake> {
        val markers = dir.listFiles { f -> f.isFile && f.extension == "take" }.orEmpty().sortedBy { it.name }
        return markers.map { read(it) ?: unlabelled(File(dir, "${it.nameWithoutExtension}.aac")) }
    }

    /** `.aac` files with no marker (the marker was lost or unreadable); worth keeping rather than deleting. */
    fun orphanAudio(): List<File> =
        dir.listFiles { f -> f.isFile && f.extension == "aac" && !File(dir, f.nameWithoutExtension + ".take").exists() }.orEmpty().toList()

    internal fun unlabelled(audio: File): PendingTake {
        val id = audio.nameWithoutExtension
        return PendingTake(id, audio, File(dir, "$id.take"), "", "Recording", null, audio.lastModified())
    }

    /** Removes the take's files once its audio is safely in the library (or was empty). */
    fun discard(take: PendingTake) {
        take.audio.delete()
        take.marker.delete()
    }

    private fun write(take: PendingTake) {
        val p = Properties()
        p.setProperty("fileId", take.fileId)
        p.setProperty("fileTitle", take.fileTitle)
        take.folderId?.let { p.setProperty("folderId", it.toString()) }
        p.setProperty("startedAt", take.startedAt.toString())
        // Write beside, then rename, so a crash never leaves a half-written marker.
        val tmp = File(dir, "${take.id}.take.tmp")
        tmp.outputStream().use { p.store(it, null) }
        if (!tmp.renameTo(take.marker)) {
            take.marker.writeBytes(tmp.readBytes())
            tmp.delete()
        }
    }

    private fun read(marker: File): PendingTake? = runCatching {
        val p = Properties().also { props -> marker.inputStream().use { props.load(it) } }
        val id = marker.nameWithoutExtension
        PendingTake(
            id = id, audio = File(dir, "$id.aac"), marker = marker,
            // Markers written before the rename used "scoreId"/"scoreTitle"; still read them so those takes are rescued.
            fileId = p.getProperty("fileId") ?: p.getProperty("scoreId") ?: return null,
            fileTitle = p.getProperty("fileTitle") ?: p.getProperty("scoreTitle") ?: "Recording",
            folderId = p.getProperty("folderId")?.toLongOrNull(),
            startedAt = p.getProperty("startedAt")?.toLongOrNull() ?: marker.lastModified(),
        )
    }.getOrNull()
}
