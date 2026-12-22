package app.stillwater.ai.provider

import android.app.ActivityManager
import android.content.Context
import androidx.annotation.Keep
import app.stillwater.ai.models.formatModelSize
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.io.IOException

internal fun modelMemory(context: Context): ActivityManager.MemoryInfo =
    ActivityManager.MemoryInfo().also { context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(it) }

internal fun localMemoryRequirement(bytes: Long): Long = maxOf(1_500_000_000L, bytes + 768_000_000L)

internal fun ensureLocalModelMemory(info: ActivityManager.MemoryInfo, modelSize: Long) {
    val needed = localMemoryRequirement(modelSize)
    if (info.lowMemory || info.availMem < needed) {
        throw AiProviderException(
            "This phone doesn't have enough free memory for the on-device model: it needs about ${formatModelSize(needed)} " +
                "and ${formatModelSize(info.availMem)} is free. Close other apps and try again, or import a smaller GGUF " +
                "under Customise models in Settings › AI.",
        )
    }
}

/** Runs the memory guard [check]; if it refuses and [free] could give something up, runs it once more. */
internal fun ensureMemoryAfterFreeing(free: () -> Boolean, check: () -> Unit) {
    try {
        check()
    } catch (e: AiProviderException) {
        if (!free()) throw e
        check()
    }
}

@Keep
internal fun interface LlamaEvents {
    fun emit(eventJson: ByteArray)
}

internal class LlamaEngine private constructor(
    private val handle: Long,
    private val model: File,
) : LocalTextEngine {
    override fun load() {
        if (!nativeLoad(handle, model.path)) throw IOException("Loading the on-device model was stopped.")
    }

    override fun generate(request: AiRequest, emit: (AiEvent) -> Unit) {
        val callbacks = LlamaEvents { payload ->
            val json = chatJson.parseToJsonElement(payload.decodeToString()).jsonObject
            json["text"]?.jsonPrimitive?.contentOrNull?.let { emit(AiEvent.Text(it)) }
            json["tokens"]?.jsonPrimitive?.longOrNull?.let { emit(AiEvent.InputUsage(it)) }
            (json["calls"] as? JsonArray)?.let { calls ->
                emit(AiEvent.ToolCalls(calls.map { chatJson.decodeFromJsonElement(AiToolCall.serializer(), it) }))
            }
        }
        nativeChat(handle, request.toJson().encodeToByteArray(), callbacks)
    }

    override fun reset() = nativeReset(handle)
    override fun stop() = nativeStop(handle)
    override fun close() = nativeClose(handle)

    companion object {
        private val loadError by lazy {
            try {
                System.loadLibrary("stillwater_llama")
                null
            } catch (e: UnsatisfiedLinkError) {
                e
            } catch (e: SecurityException) {
                e
            }
        }

        /** An engine for [model]; nothing is read until [load]. */
        fun create(model: File): LlamaEngine {
            loadError?.let { throw IOException("On-device chat isn't supported on this device.", it) }
            val handle = nativeCreate(LOCAL_CONTEXT_TOKENS, minOf(4, Runtime.getRuntime().availableProcessors()))
            if (handle == 0L) throw IOException("Couldn't start the on-device chat engine.")
            return LlamaEngine(handle, model)
        }

        @JvmStatic private external fun nativeCreate(context: Int, threads: Int): Long
        @JvmStatic private external fun nativeLoad(handle: Long, model: String): Boolean
        @JvmStatic private external fun nativeChat(handle: Long, request: ByteArray, callbacks: LlamaEvents)
        @JvmStatic private external fun nativeReset(handle: Long)
        @JvmStatic private external fun nativeStop(handle: Long)
        @JvmStatic private external fun nativeClose(handle: Long)
    }
}
