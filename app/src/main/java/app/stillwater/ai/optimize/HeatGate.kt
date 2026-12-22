package app.stillwater.ai.optimize

import android.content.Context
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Holds a test back until the device has cooled, so heat from the one before doesn't count against a model. It goes by
 * Android's heat forecast, else by its thermal status, else it rests for a fixed time after a test.
 */
internal class HeatGate(
    /** Android's forecast: 1 is where it slows the device down a lot. NaN or 0 when the device has none. */
    private val headroom: () -> Float?,
    /** 0 is no throttling; null below Android 10. */
    private val status: () -> Int?,
    private val clock: () -> Long,
) {
    private val _cooling = MutableStateFlow(false)
    val cooling: StateFlow<Boolean> = _cooling.asStateFlow()

    private var asked: Long? = null
    private var used = false

    suspend fun awaitCool() {
        val start = clock()
        try {
            while (true) {
                // Asking more often than every 10 s returns NaN.
                asked?.let { delay(it + ASK_EVERY_MS - clock()) }
                asked = clock()
                val forecast = headroom()?.takeIf { it > 0 } // false for NaN
                val cool = if (forecast != null) forecast <= COOL_HEADROOM else status()?.let { it == 0 }
                if (cool == null) {
                    if (used) {
                        _cooling.value = true
                        delay(REST_MS)
                    }
                    break
                }
                if (cool || clock() - start >= MAX_WAIT_MS) break
                _cooling.value = true
            }
            used = true
        } finally {
            _cooling.value = false
        }
    }

    companion object {
        const val ASK_EVERY_MS = 11_000L

        /** Android's guide puts light throttling at about 0.85. */
        const val COOL_HEADROOM = 0.7f
        const val REST_MS = 30_000L

        /** In a hot room it may never get cool: test anyway. */
        const val MAX_WAIT_MS = 5 * 60_000L

        private const val FORECAST_SECONDS = 10

        fun android(context: Context): HeatGate {
            val power = context.getSystemService(PowerManager::class.java)
            return HeatGate(
                headroom = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) power?.getThermalHeadroom(FORECAST_SECONDS) else null },
                status = { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power?.currentThermalStatus else null },
                clock = SystemClock::elapsedRealtime,
            )
        }
    }
}
