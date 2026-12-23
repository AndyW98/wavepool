package app.stillwater.ai.speech

import app.stillwater.ai.ArmBuild
import app.stillwater.ai.loadEngine
import java.io.File
import java.io.IOException

/** TTS.cpp's CPU-only Kokoro synthesis through a private ggml JNI library. */
internal class KokoroEngine private constructor(private val handle: Long) : TextToSpeechEngine {
    override fun voices(): List<String> =
        nativeVoices(handle)?.toList() ?: throw IOException("Couldn't read the voices from the speech model.")

    override fun synthesize(text: String, voice: String, speed: Float): FloatArray =
        nativeSynthesize(handle, text.replace('\u0000', ' ').encodeToByteArray(), voice, speed)
            ?: throw IOException("Couldn't generate audio from the speech model.")

    override fun stop() = nativeStop(handle)

    override fun close() = nativeClose(handle)

    companion object {
        private val load by lazy { loadEngine("stillwater_kokoro", setOf(ArmBuild.DOTPROD)) }

        fun open(file: File, threads: Int = WhisperEngine.defaultThreads()): KokoroEngine {
            load?.let { throw IOException("Reading aloud isn't supported on this device.", it) }
            val handle = nativeOpen(file.path, threads)
            if (handle == 0L) throw IOException("Choose a Kokoro GGUF model with built-in phonemization.")
            return KokoroEngine(handle)
        }

        @JvmStatic private external fun nativeOpen(file: String, threads: Int): Long
        @JvmStatic private external fun nativeVoices(handle: Long): Array<String>?
        @JvmStatic private external fun nativeSynthesize(handle: Long, text: ByteArray, voice: String, speed: Float): FloatArray?
        @JvmStatic private external fun nativeStop(handle: Long)
        @JvmStatic private external fun nativeClose(handle: Long)
    }
}
