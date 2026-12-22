package app.stillwater.ai.optimize

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.PowerManager
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.provider.modelMemory
import app.stillwater.ai.speech.WhisperEngine
import app.stillwater.isolation.StemEngine
import java.io.File
import java.util.Locale

/** What the optimizer asks about the device it runs on (a port; fakes in tests). */
internal interface OptimizerDevice {
    val totalMemoryBytes: Long
    fun freeMemoryBytes(): Long
    fun freeSpaceBytes(): Long

    /** The person's language, as an ISO code. */
    fun language(): String

    /** Whether the processor can run [job]'s engine. */
    fun supports(job: OptimizerJob): Boolean

    /** Thread counts worth trying besides the engines' usual one. */
    val threadOptions: List<Int>
    fun tooHot(): Boolean
    fun canDownload(wifiOnly: Boolean): Boolean
}

internal class AndroidOptimizerDevice(private val context: Context) : OptimizerDevice {
    private val power = context.getSystemService(PowerManager::class.java)
    private val network = context.getSystemService(ConnectivityManager::class.java)

    override val totalMemoryBytes: Long get() = modelMemory(context).totalMem
    override fun freeMemoryBytes(): Long = modelMemory(context).let { if (it.lowMemory) 0L else it.availMem }
    override fun freeSpaceBytes(): Long = context.filesDir.usableSpace
    override fun language(): String = Locale.getDefault().language

    // Whisper and the part isolation engine are only built for newer Arm processors; chat and the voices have a build for all.
    override fun supports(job: OptimizerJob): Boolean = when (job) {
        OptimizerJob.SPEAK_TO_ASSISTANT, OptimizerJob.TRANSCRIBE_RECORDINGS -> WhisperEngine.supported()
        OptimizerJob.ISOLATE_PART -> StemEngine.supported()
        OptimizerJob.CHAT, OptimizerJob.READ_ALOUD -> true
    }

    override val threadOptions: List<Int> by lazy {
        val speeds = (0 until Runtime.getRuntime().availableProcessors()).map { core ->
            runCatching { File("/sys/devices/system/cpu/cpu$core/cpufreq/cpuinfo_max_freq").readText().trim().toLong() }.getOrNull()
        }
        threadOptions(fastCores(speeds), usual = WhisperEngine.defaultThreads())
    }

    override fun tooHot(): Boolean {
        val power = power ?: return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false
        if (power.currentThermalStatus >= PowerManager.THERMAL_STATUS_MODERATE) return true
        // NaN where the device has no forecast; comparing with it is false.
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && power.getThermalHeadroom(FORECAST_SECONDS) >= NEARLY_THROTTLING
    }

    override fun canDownload(wifiOnly: Boolean): Boolean {
        val network = network ?: return false
        val now = network.getNetworkCapabilities(network.activeNetwork) ?: return false
        return now.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && !(wifiOnly && network.isActiveNetworkMetered)
    }

    private companion object {
        const val FORECAST_SECONDS = 10

        /** 1 is where Android starts to throttle severely. */
        const val NEARLY_THROTTLING = 0.95f
    }
}

/** Up to the number of fast cores. */
internal fun threadOptions(fastCores: Int, usual: Int): List<Int> =
    (listOf(2, 4, 6, 8).filter { it <= fastCores } + fastCores).distinct().filter { it != usual }.sorted()

/** Cores faster than the slowest, from each core's top speed (all of them when they're equal); at most 4 when the device doesn't say. */
internal fun fastCores(maxSpeeds: List<Long?>): Int {
    val known = maxSpeeds.filterNotNull()
    if (known.isEmpty() || known.size < maxSpeeds.size) return minOf(4, maxSpeeds.size)
    val slowest = known.min()
    return known.count { it > slowest }.takeIf { it > 0 } ?: known.size
}
