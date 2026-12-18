package app.stillwater.ai.speech

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaDataSource
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.media.audiofx.Visualizer
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.annotation.RequiresPermission
import androidx.core.content.ContextCompat
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicBoolean
import java.nio.ByteOrder
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.abs

private const val SAMPLE_RATE = 16_000
private const val SAMPLES_PER_CHUNK = 320

@RequiresPermission(Manifest.permission.RECORD_AUDIO)
internal suspend fun recordSpeech(
    finish: AtomicBoolean = AtomicBoolean(false),
    onLevel: (Float) -> Unit = {},
): ByteArray? = withContext(Dispatchers.IO) {
    val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (minimum <= 0) throw AiProviderException("The microphone doesn't support recording speech.")
    val recorder = AudioRecord(
        MediaRecorder.AudioSource.VOICE_RECOGNITION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, SAMPLES_PER_CHUNK * 4),
    )
    try {
        if (recorder.state != AudioRecord.STATE_INITIALIZED) throw AiProviderException("Couldn't start the microphone.")
        recorder.startRecording()
        val samples = ShortArray(SAMPLE_RATE * 25)
        var used = 0
        var heardSpeech = false
        var quietSamples = 0
        while (used < samples.size) {
            ensureActive()
            val read = recorder.read(samples, used, minOf(SAMPLES_PER_CHUNK, samples.size - used), AudioRecord.READ_BLOCKING)
            if (read <= 0) throw AiProviderException("Couldn't read from the microphone.")
            val level = (used until used + read).sumOf { abs(samples[it].toInt()) } / read
            onLevel(audioLevel(samples, used, used + read))
            if (level >= 200) {
                heardSpeech = true
                quietSamples = 0
            } else quietSamples += read
            used += read
            if (quietSamples >= SAMPLE_RATE * (if (heardSpeech) 1 else 8) || finish.get()) break
        }
        if (heardSpeech) encodeSpeechWav(samples, used) else null
    } finally {
        onLevel(0f)
        try {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        } finally {
            recorder.release()
        }
    }
}

/**
 * The microphone as a stream of 16 kHz mono chunks in [-1, 1] (100 ms each) until cancelled, for live recognition in
 * voice mode. It records with `VOICE_COMMUNICATION`, which turns on the phone's echo cancellation so the assistant's
 * own voice is mostly removed, and adds Android's echo canceller and noise suppressor where the phone has them.
 */
@RequiresPermission(Manifest.permission.RECORD_AUDIO)
internal fun microphoneAudio(onLevel: (Float) -> Unit = {}): Flow<FloatArray> = flow {
    val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    if (minimum <= 0) throw AiProviderException("The microphone doesn't support recording speech.")
    val recorder = AudioRecord(
        MediaRecorder.AudioSource.VOICE_COMMUNICATION, SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, LIVE_CHUNK_SAMPLES * 2 * 4),
    )
    val effects = mutableListOf<AudioEffect>()
    try {
        if (recorder.state != AudioRecord.STATE_INITIALIZED) throw AiProviderException("Couldn't start the microphone.")
        if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(recorder.audioSessionId)?.let { effects += it }
        if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(recorder.audioSessionId)?.let { effects += it }
        effects.forEach { runCatching { it.enabled = true } }
        recorder.startRecording()
        val samples = ShortArray(LIVE_CHUNK_SAMPLES)
        while (true) {
            var used = 0
            while (used < samples.size) {
                val read = recorder.read(samples, used, samples.size - used, AudioRecord.READ_BLOCKING)
                if (read <= 0) throw AiProviderException("Couldn't read from the microphone.")
                used += read
            }
            onLevel(audioLevel(samples))
            emit(FloatArray(samples.size) { samples[it] / 32_768f })
        }
    } finally {
        onLevel(0f)
        effects.forEach { it.release() }
        try {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
        } finally {
            recorder.release()
        }
    }
}.flowOn(Dispatchers.IO)

private const val LIVE_CHUNK_SAMPLES = SAMPLE_RATE / 10

internal fun encodeSpeechWav(samples: ShortArray, length: Int): ByteArray {
    val dataSize = length * 2
    return ByteBuffer.allocate(44 + dataSize).order(ByteOrder.LITTLE_ENDIAN)
        .put("RIFF".toByteArray()).putInt(36 + dataSize).put("WAVEfmt ".toByteArray())
        .putInt(16).putShort(1).putShort(1).putInt(SAMPLE_RATE).putInt(SAMPLE_RATE * 2)
        .putShort(2).putShort(16).put("data".toByteArray()).putInt(dataSize)
        .apply { for (index in 0 until length) putShort(samples[index]) }.array()
}

@RequiresPermission(Manifest.permission.RECORD_AUDIO)
internal suspend fun recognizeAndroidSpeech(
    context: Context,
    onStarted: (finish: () -> Unit) -> Unit = {},
    onLevel: (Float) -> Unit = {},
): String = withContext(Dispatchers.Main.immediate) {
    if (!SpeechRecognizer.isRecognitionAvailable(context)) throw AiProviderException("Android speech recognition is unavailable.")
    val recognizer = SpeechRecognizer.createSpeechRecognizer(context)
    val result = CompletableDeferred<String>()
    try {
        recognizer.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = onLevel(recognizerLevel(rmsdB))
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onPartialResults(partialResults: Bundle?) = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
            override fun onResults(results: Bundle?) {
                result.complete(results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty())
            }
            override fun onError(error: Int) {
                if (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT) {
                    result.complete("")
                } else {
                    result.completeExceptionally(AiProviderException("Android speech recognition couldn't finish."))
                }
            }
        })
        recognizer.startListening(Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        })
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        onStarted { main.post { if (!result.isCompleted) recognizer.stopListening() } }
        result.await()
    } finally {
        onLevel(0f)
        recognizer.destroy()
    }
}

internal fun Context.hasMicrophonePermission(): Boolean =
    ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

/** Plays a server's audio reply; with [onLevel] (needs microphone permission) it reports the playback level. */
internal suspend fun playSpeech(audio: ByteArray, onLevel: ((Float) -> Unit)? = null) = withContext(Dispatchers.Main.immediate) {
    val player = MediaPlayer()
    var visualizer: Visualizer? = null
    try {
        suspendCancellableCoroutine { result ->
            player.setOnPreparedListener {
                if (result.isActive) {
                    if (onLevel != null) visualizer = levelVisualizer(it.audioSessionId, onLevel)
                    it.start()
                }
            }
            player.setOnCompletionListener { if (result.isActive) result.resume(Unit) }
            player.setOnErrorListener { _, _, _ ->
                if (result.isActive) result.resumeWithException(AiProviderException("Couldn't play the audio reply."))
                true
            }
            player.setDataSource(object : MediaDataSource() {
                override fun getSize(): Long = audio.size.toLong()
                override fun readAt(position: Long, buffer: ByteArray, offset: Int, size: Int): Int {
                    if (size == 0) return 0
                    if (position >= audio.size || position < 0) return -1
                    val start = position.toInt()
                    val count = minOf(audio.size - start, size)
                    audio.copyInto(buffer, offset, start, start + count)
                    return count
                }
                override fun close() = Unit
            })
            player.prepareAsync()
        }
    } finally {
        visualizer?.release()
        onLevel?.invoke(0f)
        player.release()
    }
}

/** A waveform tap on one playback session, or null where the device refuses one (the waveform then idles). */
private fun levelVisualizer(session: Int, onLevel: (Float) -> Unit): Visualizer? = try {
    Visualizer(session).apply {
        captureSize = Visualizer.getCaptureSizeRange()[0].coerceAtLeast(128)
        setDataCaptureListener(object : Visualizer.OnDataCaptureListener {
            override fun onWaveFormDataCapture(visualizer: Visualizer?, waveform: ByteArray?, samplingRate: Int) {
                if (waveform != null) onLevel(audioLevelOfUnsigned8(waveform))
            }
            override fun onFftDataCapture(visualizer: Visualizer?, fft: ByteArray?, samplingRate: Int) = Unit
        }, Visualizer.getMaxCaptureRate() / 2, true, false)
        enabled = true
    }
} catch (_: RuntimeException) {
    null
}
