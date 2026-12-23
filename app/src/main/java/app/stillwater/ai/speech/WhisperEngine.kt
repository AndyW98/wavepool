package app.stillwater.ai.speech

import java.io.File
import java.io.IOException

/** A stretch of recognised speech; times are milliseconds from the start of the transcribed audio. */
data class TranscriptSegment(val startMs: Long, val endMs: Long, val text: String)

/** Thrown by [SpeechToText.transcribe] after [SpeechToText.cancel]. */
class TranscriptionCancelledException : IOException("Transcription cancelled")

/** Speech to text on this device (a port: [WhisperEngine] in the app, fakes in tests). */
interface SpeechToText : AutoCloseable {
    /**
     * Blocking. [pcm16kMono] is 16 kHz mono audio in [-1, 1]. [language] is an ISO code such as "en", or null
     * to detect it. [prompt] primes the decoder (e.g. with the text before a resumed chunk); consecutive calls
     * on one engine already carry the previous text as context. Throws [TranscriptionCancelledException] once
     * [cancel] was called, or an [IOException] when recognition fails.
     */
    @Throws(IOException::class)
    fun transcribe(pcm16kMono: FloatArray, language: String? = null, prompt: String? = null): List<TranscriptSegment>

    /** Stops a running [transcribe] early; safe from any thread, and sticky (later calls fail too). */
    fun cancel()
}

/**
 * whisper.cpp v1.9.6 (CPU backend, its own ggml) through JNI (`libstillwater_whisper.so`, built from
 * `app/src/main/cpp/whisper`). Loads a whisper.cpp ggml model file (`ggml-*.bin`).
 *
 * Never run in the build container (no device there, and the JVM tests can't load an Android library):
 * library and model loading, recognition quality, speed, memory use, cancellation and the CPU feature check all
 * still need checking on a real device. On a device whose CPU lacks the instructions the engine is built for
 * (arm64 needs the dot-product extension, armeabi-v7a needs NEON), or where the library can't load, [open]
 * fails with an [IOException] saying speech to text isn't supported on this device.
 */
class WhisperEngine private constructor(@Volatile private var handle: Long) : SpeechToText {

    /** Held for every native call but [cancel]. */
    private val lock = Any()

    /** Guards [handle] against being freed while [cancel] uses it. */
    private val cancelLock = Any()

    override fun transcribe(pcm16kMono: FloatArray, language: String?, prompt: String?): List<TranscriptSegment> =
        synchronized(lock) {
            val h = handle.also { check(it != 0L) { "speech engine is closed" } }
            val count = nativeTranscribe(h, pcm16kMono, language?.takeIf { it.isNotBlank() }, prompt?.takeIf { it.isNotBlank() })
            if (count < 0) throw TranscriptionCancelledException()
            (0 until count).map { i ->
                TranscriptSegment(
                    nativeSegmentStartMs(h, i),
                    nativeSegmentEndMs(h, i),
                    String(nativeSegmentText(h, i) ?: ByteArray(0), Charsets.UTF_8),
                )
            }
        }

    override fun cancel() {
        // Not under [lock]: it must reach a transcribe() that holds it.
        synchronized(cancelLock) {
            val h = handle
            if (h != 0L) nativeCancel(h)
        }
    }

    /** Stops a running [transcribe], waits for it, and frees the model. */
    override fun close() {
        cancel()
        synchronized(lock) {
            val h = synchronized(cancelLock) { handle.also { handle = 0L } }
            if (h != 0L) nativeClose(h)
        }
    }

    companion object {
        private const val LIBRARY = "stillwater_whisper"
        const val UNSUPPORTED = "Speech to text isn't supported on this device"

        private val loadError: Throwable? by lazy {
            try {
                System.loadLibrary(LIBRARY)
                null
            } catch (e: UnsatisfiedLinkError) {
                e
            } catch (e: SecurityException) {
                e
            }
        }

        /** Default compute threads: at most 4, so the phone stays responsive. */
        fun defaultThreads(): Int = minOf(4, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1)

        /** Whether this processor can run the engine; loads the native library the first time. */
        fun supported(): Boolean = loadError == null && nativeCpuSupported()

        /** Loads the native library (once) and the model in [model]; blocking. */
        @Throws(IOException::class)
        fun open(model: File, threads: Int = defaultThreads()): WhisperEngine {
            loadError?.let { throw IOException(UNSUPPORTED, it) }
            if (!nativeCpuSupported()) throw IOException("$UNSUPPORTED: its processor lacks the instructions the engine needs")
            val h = nativeOpen(model.path, threads.coerceAtLeast(1))
            if (h == 0L) throw IOException("Could not load the speech model")
            return WhisperEngine(h)
        }

        @JvmStatic private external fun nativeCpuSupported(): Boolean
        @JvmStatic private external fun nativeOpen(modelPath: String, threads: Int): Long
        @JvmStatic private external fun nativeTranscribe(handle: Long, samples: FloatArray, language: String?, prompt: String?): Int
        @JvmStatic private external fun nativeSegmentStartMs(handle: Long, index: Int): Long
        @JvmStatic private external fun nativeSegmentEndMs(handle: Long, index: Int): Long
        @JvmStatic private external fun nativeSegmentText(handle: Long, index: Int): ByteArray?
        @JvmStatic private external fun nativeCancel(handle: Long)
        @JvmStatic private external fun nativeClose(handle: Long)
    }
}
