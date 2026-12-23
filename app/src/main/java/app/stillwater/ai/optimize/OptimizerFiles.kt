package app.stillwater.ai.optimize

import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.SavedUse
import app.stillwater.ai.speech.SpeechSettings
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileOutputStream
import java.io.IOException

/** A [ModelTestResult] on disk. [reason] is null for a measured one. */
@Serializable
internal data class StoredResult(
    val waitMs: Long? = null,
    val worstWaitMs: Long? = null,
    val totalMs: Long? = null,
    val realTimeFactor: Double? = null,
    val tokensPerSecond: Double? = null,
    val wordErrorRate: Double? = null,
    val spokenInFull: Boolean? = null,
    val tasksCorrect: Int? = null,
    val tasksTotal: Int? = null,
    val peakMemoryBytes: Long? = null,
    val answersCorrect: Int? = null,
    val answersTotal: Int? = null,
    val reason: String? = null,
    val crashed: Boolean = false,
    /** It couldn't be downloaded or prepared (e.g. no free space), or Android didn't start the test, which says nothing about how it runs. */
    val notSetUp: Boolean = false,
) {
    fun metrics() = ModelMetrics(
        waitMs, worstWaitMs, totalMs, realTimeFactor, tokensPerSecond, wordErrorRate, spokenInFull, tasksCorrect, tasksTotal, peakMemoryBytes,
        answersCorrect, answersTotal,
    )

    fun measured(): ModelMetrics? = if (reason == null) metrics() else null

    fun result(): ModelTestResult = if (reason == null) ModelTestResult.Measured(metrics()) else ModelTestResult.Failed(reason, crashed)

    companion object {
        fun of(m: ModelMetrics) = StoredResult(
            m.waitMs, m.worstWaitMs, m.totalMs, m.realTimeFactor, m.tokensPerSecond, m.wordErrorRate, m.spokenInFull,
            m.tasksCorrect, m.tasksTotal, m.peakMemoryBytes, m.answersCorrect, m.answersTotal,
        )

        fun of(r: ModelTestResult) = when (r) {
            is ModelTestResult.Measured -> of(r.metrics)
            is ModelTestResult.Failed -> StoredResult(
                reason = r.reason, crashed = r.crashed,
                notSetUp = r.reason == ProcessModelTester.START_FAILED || r.reason == ProcessModelTester.AI_OFF,
            )
        }
    }
}

/**
 * A run under way or stopped part-way. It holds only measurements: every decision is worked out from them again, so a
 * run that continues can't disagree with itself.
 */
@Serializable
internal data class RunRecord(
    val startedAt: Long,
    /** False once the person stopped it or it failed; it then waits for the next start. */
    val wanted: Boolean = true,
    val accepted: Set<String> = emptySet(),
    /** By test; one result per model in it. */
    val results: Map<String, List<StoredResult>> = emptyMap(),
    /** How often each unfinished test was begun, so one that takes the app down with it isn't repeated for ever. */
    val begun: Map<String, Int> = emptyMap(),
    /** Time spent downloading and testing. */
    val workedMs: Long = 0,
)

/** Everything a switch changes, apart from model files. Null parts aren't touched. */
@Serializable
internal data class SavedSetup(
    /** By use case id. */
    val uses: Map<String, SavedUse>,
    val speech: SpeechSettings? = null,
    val chat: SavedChat? = null,
)

/** The default chat connection's id; null when there was none. */
@Serializable
internal data class SavedChat(val connectionId: String?)

@Serializable
internal data class UndoRecord(
    val setup: SavedSetup,
    /** Ids of the models that were installed then. */
    val installed: Set<String>,
    /** Ids of the models the run installed. */
    val added: Set<String>,
    /** The on-device chat connection the run made. */
    val createdConnection: String? = null,
)

@Serializable
internal data class StoredTry(val name: String, val result: StoredResult, val passed: Boolean)

@Serializable
internal data class StoredOutcome(
    val job: OptimizerJob,
    val verdict: JobVerdict,
    val model: String? = null,
    val metrics: StoredResult? = null,
    val tried: List<StoredTry> = emptyList(),
)

/** The latest finished run. */
@Serializable
internal data class LastRun(
    val finishedAt: Long,
    val outcomes: List<StoredOutcome>,
    /** Every model the app offered then, to notice new ones. */
    val known: Set<String>,
    val undo: UndoRecord? = null,
    /** The person has closed its result. */
    val seen: Boolean = false,
) {
    fun summary() = OptimizerSummary(
        finishedAt,
        outcomes.map { o ->
            JobOutcome(o.job, o.verdict, o.model, o.metrics?.metrics(), o.tried.map { TriedModel(it.name, it.result.result(), it.passed) })
        },
        canUndo = undo != null,
    )
}

/**
 * Written before a switch changes anything and deleted when it's complete. Until [applied], a restart goes through every
 * step again (each can be repeated) or puts [from] back; after it, only the cleaning up is left.
 */
@Serializable
internal data class SwitchJournal(
    val from: SavedSetup,
    val to: SavedSetup,
    /** Models to move into place: model id to the id of a use case it's for. */
    val adopt: Map<String, String>,
    /** Models that aren't installed yet, removed again if the switch is taken back. */
    val adding: Set<String>,
    /** Connection the switch makes ([to]), or an undo deletes ([from]). */
    val createdConnection: String? = null,
    /** Models a run replaced, deleted afterwards if nothing uses them. */
    val replaced: Set<String> = emptySet(),
    /** Models an undo takes away. */
    val remove: Set<String> = emptySet(),
    /** The run to remember; null for an undo. */
    val last: LastRun? = null,
    val applied: Boolean = false,
)

/** The optimizer's own files, in [dir]. Each is replaced whole, so a crash leaves the old one or the new one. Blocking. */
internal class OptimizerFiles(private val dir: File) {
    var run: RunRecord?
        get() = read("run.json", RunRecord.serializer())
        set(value) = write("run.json", RunRecord.serializer(), value)

    var last: LastRun?
        get() = read("last.json", LastRun.serializer())
        set(value) = write("last.json", LastRun.serializer(), value)

    var journal: SwitchJournal?
        get() = read("switch.json", SwitchJournal.serializer())
        set(value) = write("switch.json", SwitchJournal.serializer(), value)

    private fun <T> read(name: String, type: KSerializer<T>): T? = try {
        File(dir, name).takeIf { it.isFile }?.let { json.decodeFromString(type, it.readText()) }
    } catch (_: SerializationException) {
        null // written by a version of the app that this one can't read
    }

    private fun <T : Any> write(name: String, type: KSerializer<T>, value: T?) {
        val file = File(dir, name)
        if (value == null) {
            if (file.exists() && !file.delete()) throw IOException("Can't delete $name")
            return
        }
        dir.mkdirs()
        val tmp = File(dir, "$name.tmp")
        FileOutputStream(tmp).use {
            it.write(json.encodeToString(type, value).encodeToByteArray())
            it.fd.sync()
        }
        if (!tmp.renameTo(file)) throw IOException("Can't save $name")
    }

    private companion object {
        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
