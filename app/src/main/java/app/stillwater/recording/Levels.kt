package app.stillwater.recording

import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sqrt

/**
 * One level measurement, as a fraction of full scale (0..1). [rms] is null when the source can only report a peak
 * (`MediaRecorder.getMaxAmplitude` during a take); the Sound check measures both from the raw samples.
 */
data class LevelReading(val peak: Float, val rms: Float? = null)

/** Level maths on sample buffers and amplitudes. Pure, so it is tested on the JVM. */
object LevelMath {
    /** Lowest level the meter shows; anything quieter reads as silence. */
    const val FLOOR_DB = -60f

    /** At or above this peak a sample was (almost) at full scale: the take is clipping. About -0.1 dBFS. */
    const val CLIP_PEAK = 0.99f

    /** Peak and RMS of the first [count] samples of [samples] (16-bit PCM; interleaved channels count as one signal). */
    fun reading(samples: ShortArray, count: Int = samples.size): LevelReading {
        val n = count.coerceIn(0, samples.size)
        if (n == 0) return LevelReading(0f, 0f)
        var peak = 0
        var sumSquares = 0.0
        for (i in 0 until n) {
            val v = samples[i].toInt()
            val a = abs(v) // abs(-32768) is 32768 as an Int
            if (a > peak) peak = a
            sumSquares += v.toDouble() * v
        }
        return LevelReading(
            peak = (peak / FULL_SCALE).coerceIn(0f, 1f),
            rms = (sqrt(sumSquares / n) / FULL_SCALE).toFloat().coerceIn(0f, 1f),
        )
    }

    /** From `MediaRecorder.getMaxAmplitude` (0..32767, the largest sample since the last call). */
    fun fromMaxAmplitude(amplitude: Int) = LevelReading((amplitude / FULL_SCALE).coerceIn(0f, 1f))

    fun toDb(level: Float): Float = if (level <= 0f) Float.NEGATIVE_INFINITY else 20f * log10(level)

    /** Where a level sits on the meter, 0 (at or below [FLOOR_DB]) to 1 (full scale), on a decibel scale. */
    fun position(level: Float): Float = ((toDb(level) - FLOOR_DB) / -FLOOR_DB).coerceIn(0f, 1f)

    fun isClipping(peak: Float) = peak >= CLIP_PEAK

    private const val FULL_SCALE = 32768f
}

/** What to tell the person about the level they have been recording at. */
enum class LevelAdvice { NONE, TOO_QUIET, GOOD, CLIPPING }

/**
 * The state behind the meter: the current level, a peak-hold marker that falls back slowly, a smoothed average and a
 * clipping flag that stays set until [acknowledgeClip] (the player has seen it). Feed it readings with [next].
 */
data class MeterState(
    /** Current peak on the meter scale (0..1). */
    val level: Float = 0f,
    /** Smoothed average on the meter scale (0..1): RMS when known, else a smoothed peak. */
    val average: Float = 0f,
    /** Peak-hold marker on the meter scale (0..1). */
    val held: Float = 0f,
    /** Linear peak held for the whole session, for the advice. */
    val sessionPeak: Float = 0f,
    val clipped: Boolean = false,
    val clipCount: Int = 0,
    val readings: Int = 0,
    val holdSetAt: Long = 0,
) {
    fun next(reading: LevelReading, nowMs: Long): MeterState {
        val position = LevelMath.position(reading.peak)
        val averageInput = LevelMath.position(reading.rms ?: reading.peak)
        val holdExpired = nowMs - holdSetAt > HOLD_MS
        val newHold = when {
            position >= held -> position
            holdExpired -> (held - FALL_PER_READING).coerceAtLeast(position)
            else -> held
        }
        val clipping = LevelMath.isClipping(reading.peak)
        return copy(
            level = position,
            average = if (readings == 0) averageInput else average + (averageInput - average) * SMOOTHING,
            held = newHold,
            sessionPeak = maxOf(sessionPeak, reading.peak),
            clipped = clipped || clipping,
            clipCount = clipCount + if (clipping) 1 else 0,
            readings = readings + 1,
            holdSetAt = if (position >= held) nowMs else holdSetAt,
        )
    }

    fun acknowledgeClip() = copy(clipped = false)

    /** The Sound check's verdict: needs a few readings, then judges the loudest peak so far. */
    fun advice(): LevelAdvice = when {
        sessionPeak >= LevelMath.CLIP_PEAK -> LevelAdvice.CLIPPING
        readings < MIN_READINGS_FOR_ADVICE -> LevelAdvice.NONE
        sessionPeak < QUIET_PEAK -> LevelAdvice.TOO_QUIET
        else -> LevelAdvice.GOOD
    }

    companion object {
        const val HOLD_MS = 1_500L
        const val FALL_PER_READING = 0.02f
        const val SMOOTHING = 0.2f
        const val MIN_READINGS_FOR_ADVICE = 10

        /** About -30 dBFS: a take whose loudest moment is below this will be mostly noise floor after normalising. */
        const val QUIET_PEAK = 0.03f
    }
}
