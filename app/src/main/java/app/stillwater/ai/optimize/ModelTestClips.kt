package app.stillwater.ai.optimize

import android.content.res.AssetManager
import app.stillwater.ai.speech.asr.BenchmarkClip
import app.stillwater.ai.speech.asr.parseTranscripts
import app.stillwater.ai.speech.asr.readWav16kMono
import java.io.IOException
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Recorded speech with what was said, for testing speech recognition. */
internal fun interface SpeechClips {
    @Throws(IOException::class)
    fun load(): List<BenchmarkClip>
}

/**
 * The recordings in `assets/model-test-clips` (one public-domain reading, see its `SOURCE.txt`): in order they are over two
 * minutes of continuous reading.
 */
internal class AssetSpeechClips(private val assets: AssetManager) : SpeechClips {
    override fun load(): List<BenchmarkClip> {
        val transcripts = parseTranscripts(assets.open("$FOLDER/trans.txt").use { it.readBytes().decodeToString() })
        return transcripts.map { (name, words) ->
            BenchmarkClip(name, readWav16kMono(assets.open("$FOLDER/$name").use { it.readBytes() }), words)
        }
    }

    private companion object {
        const val FOLDER = "model-test-clips"
    }
}

/**
 * [seconds] of generated notes for timing part isolation. It isn't music and says nothing about quality; the model does the
 * same work whatever it hears.
 */
internal fun generatedNotes(seconds: Int, sampleRate: Int): FloatArray {
    val note = sampleRate / 2
    val pitches = doubleArrayOf(261.6, 329.6, 392.0, 523.3)
    return FloatArray(seconds * sampleRate) { i ->
        val pitch = pitches[i / note % pitches.size]
        val t = i % note / sampleRate.toDouble()
        (0.3 * exp(-4 * t) * (sin(2 * PI * pitch * t) + 0.4 * sin(4 * PI * pitch * t))).toFloat()
    }
}
