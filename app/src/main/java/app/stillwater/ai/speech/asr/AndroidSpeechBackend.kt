package app.stillwater.ai.speech.asr

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.os.Build
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Android's `SpeechRecognizer` behind [SpeechRecognitionBackend]. With [onDevice] it uses the on-device recognizer
 * (Android 12+), otherwise the default recognition service, which may send the audio to its server.
 *
 * Audio is fed through `EXTRA_AUDIO_SOURCE` (Android 13+), so it hears the same clip as the other backends. Whether a
 * service honours a fed audio source, gives partial results, keeps working offline, and how long it keeps listening
 * after a pause depends on the recognition service installed on the phone: nothing here assumes it.
 */
class AndroidSpeechBackend(
    private val context: Context,
    private val onDevice: Boolean,
) : SpeechRecognitionBackend {
    override val id = if (onDevice) AsrBackendId.ANDROID_ON_DEVICE else AsrBackendId.ANDROID
    override val capabilities = AsrCapabilities(partialResults = true, offline = onDevice)

    override suspend fun unavailableReason(): String? = withContext(Dispatchers.Main.immediate) {
        androidUnavailableReason(
            sdk = Build.VERSION.SDK_INT,
            onDevice = onDevice,
            available = {
                if (!onDevice) SpeechRecognizer.isRecognitionAvailable(context)
                else Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
            },
        )
    }

    override fun recognize(audio: Flow<FloatArray>, language: String?): Flow<AsrEvent> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            val reason = androidUnavailableReason(Build.VERSION.SDK_INT, onDevice) { true }
            return kotlinx.coroutines.flow.flow { throw AsrException(checkNotNull(reason)) }
        }
        return recognizeFed(audio, language)
    }

    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    private fun recognizeFed(audio: Flow<FloatArray>, language: String?): Flow<AsrEvent> = callbackFlow {
        val recognizer = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context)
        else SpeechRecognizer.createSpeechRecognizer(context)
        val (read, write) = ParcelFileDescriptor.createPipe()
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onPartialResults(partialResults: Bundle?) {
                bestResult(partialResults)?.let { trySend(AsrEvent.Partial(it)) }
            }
            override fun onResults(results: Bundle?) {
                bestResult(results)?.let { trySend(AsrEvent.Final(it)) }
                close()
            }
            override fun onError(error: Int) {
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) close()
                else close(AsrException("Android speech recognition failed: ${androidErrorName(error)}"))
            }
        })
        recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            if (onDevice) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            language?.let { putExtra(RecognizerIntent.EXTRA_LANGUAGE, it) }
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, ASR_SAMPLE_RATE)
        })
        // The service has its own copy of the read end now.
        read.close()
        val feeder = launch(Dispatchers.IO) {
            try {
                ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                    audio.collect { out.write(pcm16(it)) }
                }
            } catch (_: IOException) {
                // The service stopped reading (it finished or failed); its callback says which.
            }
            withContext(Dispatchers.Main) { recognizer.stopListening() }
        }
        awaitClose {
            feeder.cancel()
            recognizer.destroy()
        }
    }.flowOn(Dispatchers.Main.immediate)

    private fun bestResult(bundle: Bundle?): String? =
        bundle?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.trim()?.takeIf { it.isNotEmpty() }
}

/** Why Android recognition can't run on API [sdk], or null. [available] asks the platform (only called when it may). */
internal fun androidUnavailableReason(sdk: Int, onDevice: Boolean, available: () -> Boolean): String? = when {
    onDevice && sdk < Build.VERSION_CODES.S -> "Android's on-device recognizer needs Android 12 or later"
    sdk < Build.VERSION_CODES.TIRAMISU -> "Feeding recorded audio to Android recognition needs Android 13 or later"
    !available() -> if (onDevice) "This phone has no on-device speech recognizer" else "This phone has no speech recognition service"
    else -> null
}

/** 16-bit little-endian PCM, as `EXTRA_AUDIO_SOURCE_ENCODING` says. */
internal fun pcm16(samples: FloatArray): ByteArray {
    val buffer = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
    for (s in samples) buffer.putShort((s.coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort())
    return buffer.array()
}

/** A readable name for a `SpeechRecognizer` error code (they matter for the benchmark: network vs. language vs. busy). */
internal fun androidErrorName(code: Int): String = when (code) {
    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "network timeout"
    SpeechRecognizer.ERROR_NETWORK -> "network error"
    SpeechRecognizer.ERROR_AUDIO -> "audio error"
    SpeechRecognizer.ERROR_SERVER -> "server error"
    SpeechRecognizer.ERROR_CLIENT -> "client error"
    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> "no speech"
    SpeechRecognizer.ERROR_NO_MATCH -> "no match"
    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "recognizer busy"
    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "missing permission"
    SpeechRecognizer.ERROR_TOO_MANY_REQUESTS -> "too many requests"
    SpeechRecognizer.ERROR_SERVER_DISCONNECTED -> "service disconnected"
    SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED -> "language not supported"
    SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE -> "language not downloaded"
    SpeechRecognizer.ERROR_CANNOT_CHECK_SUPPORT -> "can't check support"
    else -> "error $code"
}
