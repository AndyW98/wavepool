package app.stillwater.recording

import app.stillwater.audio.AacRemuxer
import app.stillwater.core.model.FileKind
import app.stillwater.data.local.FileLinkTo
import app.stillwater.data.local.LocalLibrary
import app.stillwater.ingest.IngestRequest
import app.stillwater.storage.LibraryStorage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

/** Wraps a raw AAC stream in an M4A so the library and player treat it like any other recording. */
fun interface AudioFinalizer {
    /** Returns true when [out] now holds a playable M4A of [adts]. Never throws. */
    suspend fun toM4a(adts: File, out: File): Boolean
}

class AndroidAudioFinalizer : AudioFinalizer {
    override suspend fun toM4a(adts: File, out: File): Boolean = withContext(Dispatchers.IO) {
        runCatching { AacRemuxer.remux(adts, out) }.isSuccess && out.length() > 0
    }
}

sealed interface TakeOutcome {
    /** The take is in the library as [fileId]. */
    data class Added(val fileId: String) : TakeOutcome

    /** There was no audio in it (or none that could be read), so it was removed. */
    data object Empty : TakeOutcome

    /** The audio is kept on the phone but couldn't be added yet; it is tried again at the next launch. */
    data object KeptForRetry : TakeOutcome
}

/**
 * Turns a [PendingTake] into a library recording linked `recording_of` the file it was recorded with. The one path for a normal stop and
 * for recovery after a crash, so both behave the same. The take's files are only removed after the library has
 * accepted the recording, so audio is never dropped on a failure.
 */
class TakeIngest(
    private val library: LocalLibrary,
    private val storage: LibraryStorage,
    private val finalizer: AudioFinalizer,
    private val store: TakeStore,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val trimAudio: (File) -> AdtsScan = Adts::trimToWholeFrames,
) {
    suspend fun ingest(take: PendingTake, recovered: Boolean): TakeOutcome {
        // A crash after the row commits but before the take is removed must find the same library ID.
        val id = UUID.nameUUIDFromBytes("stillwater-recording:${take.id}".encodeToByteArray()).toString()
        if (library.get(id) != null) {
            store.discard(take)
            return TakeOutcome.Added(id)
        }
        val scan = try {
            withContext(Dispatchers.IO) { trimAudio(take.audio) }
        } catch (_: IOException) {
            return TakeOutcome.KeptForRetry
        }
        if (scan.frames == 0) {
            store.discard(take)
            return TakeOutcome.Empty
        }
        val staged = try {
            storage.newRecordingInput()
        } catch (_: IOException) {
            return TakeOutcome.KeptForRetry
        }
        if (!finalizer.toM4a(take.audio, staged)) {
            staged.delete()
            return TakeOutcome.KeptForRetry
        }
        // The file may have been deleted since a crash: then the recording still goes in, unlinked, in the library root.
        val file = take.fileId.takeIf { it.isNotEmpty() }?.let { library.get(it) }
        val timestamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").withZone(zone).format(Instant.ofEpochMilli(take.startedAt))
        val title = "${take.fileTitle} — recording $timestamp" + if (recovered) " (recovered)" else ""
        try {
            val added = library.ingestTake(
                id,
                IngestRequest.File(
                    staged.toURI().toString(), keepInPlace = false, folderId = file?.folderId,
                    title = title, expectedKind = FileKind.VIDEO, // audio counts as video
                ),
                file?.let { FileLinkTo(it.id, "recording_of") },
            )
            if (!added) staged.delete()
        } catch (e: CancellationException) {
            withContext(NonCancellable) { if (library.get(id) == null) staged.delete() }
            throw e
        } catch (_: Exception) {
            // The scheduler may have failed after committing the row. Keep its input for startup recovery.
            if (library.get(id) == null) staged.delete()
            return TakeOutcome.KeptForRetry
        }
        store.discard(take)
        return TakeOutcome.Added(id)
    }
}
