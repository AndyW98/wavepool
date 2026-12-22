package app.stillwater.ai.speech

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import app.stillwater.ai.provider.AiProviderException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** One sentence of mono speech, as an on-device engine made it. */
internal class SpeechAudio(val samples: FloatArray, val sampleRate: Int)

/** Plays one sentence and releases its audio immediately when the read is stopped. */
internal suspend fun playSpeechPcm(audio: SpeechAudio, onLevel: (Float) -> Unit = {}) = withContext(Dispatchers.IO) {
    val samples = audio.samples
    // About 50 ms: the window the playback level is measured over.
    val levelWindow = audio.sampleRate / 20
    val track = try {
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build(),
            )
            .setAudioFormat(
                AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(audio.sampleRate).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(samples.size * Float.SIZE_BYTES)
            .build()
    } catch (e: UnsupportedOperationException) {
        throw AiProviderException("Couldn't play speech on this device.")
    }
    try {
        if (track.write(samples, 0, samples.size, AudioTrack.WRITE_BLOCKING) != samples.size) {
            throw AiProviderException("Couldn't play speech on this device.")
        }
        track.play()
        val finishedBy = android.os.SystemClock.elapsedRealtime() + samples.size * 1_000L / audio.sampleRate + 2_000
        while (true) {
            val head = track.playbackHeadPosition
            if (head >= samples.size) break
            if (android.os.SystemClock.elapsedRealtime() >= finishedBy) {
                throw AiProviderException("Speech playback didn't finish.")
            }
            onLevel(audioLevel(samples, head, head + levelWindow))
            delay(30)
        }
    } finally {
        onLevel(0f)
        track.release()
    }
}
