package app.stillwater.recording

import java.io.File

/**
 * On launch, finds takes the previous run never finished (the app was killed, crashed or lost power mid-take) and
 * rescues them into the library, linked to their score, then says what it did. Nothing is dropped silently: a take
 * with audio is kept until the library has it, and an empty one is reported before it is removed.
 */
class RecordingRecovery(private val store: TakeStore, private val ingest: TakeIngest) {
    /** [active] is the take being recorded right now (if any), which must be left alone. Returns messages for the player. */
    suspend fun recover(active: PendingTake? = null): List<String> {
        val notices = mutableListOf<String>()
        val takes = store.list().filter { it.id != active?.id } + store.orphanAudio()
            .filter { it != active?.audio }
            .map { file ->
                PendingTake(file.nameWithoutExtension, file, File(file.parentFile, file.nameWithoutExtension + ".take"), "", "Recording", null, file.lastModified())
            }
        for (take in takes) {
            val what = if (take.scoreId.isEmpty()) "an unfinished recording" else "the unfinished recording of “${take.scoreTitle}”"
            notices += when (ingest.ingest(take, recovered = true)) {
                is TakeOutcome.Added ->
                    "Recovered $what after the app closed unexpectedly. It is in your library."
                TakeOutcome.Empty ->
                    "Found $what, but no sound had been saved, so there was nothing to recover."
                TakeOutcome.KeptForRetry ->
                    "Found $what. It is safe on this phone but couldn't be added yet; Wave Pool will try again next time it opens."
            }
        }
        return notices
    }
}
