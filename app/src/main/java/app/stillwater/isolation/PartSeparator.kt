package app.stillwater.isolation

import java.io.File

/** Why part isolation can't start without its model. */
const val SET_UP_ISOLATE_PART = "Set up Isolate a part first"

/** What to pull out of a recording. */
sealed interface PartQuery {
    data class Instrument(val name: String) : PartQuery
}

/** Source separation model. Works on mono float PCM at [sampleRate], one window at a time. */
interface PartSeparator {
    val sampleRate: Int
    val chunkSeconds: Int
    val overlapSeconds: Int

    /** True when the separator does no real separation (the output is only a stand-in). */
    val isPlaceholder: Boolean

    /** Identifies the model's weights (e.g. its file's size and date), so work done with another model isn't reused. */
    val modelKey: String get() = ""

    suspend fun prepare(query: PartQuery)

    /** Returns the isolated part for [chunk]; the result must have the same length as [chunk]. */
    suspend fun separate(chunk: FloatArray): FloatArray

    /** Frees the model; called once when the job ends, whatever the outcome. */
    fun close() = Unit
}

/** Stand-in separator that returns every chunk unchanged. */
class PassThroughSeparator : PartSeparator {
    override val sampleRate = 32_000
    override val chunkSeconds = 10
    override val overlapSeconds = 1
    override val isPlaceholder = true
    override suspend fun prepare(query: PartQuery) = Unit
    override suspend fun separate(chunk: FloatArray): FloatArray = chunk
}
