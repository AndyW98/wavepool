package app.stillwater.ai.models

import android.content.Context
import android.os.BatteryManager
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock

/** Reads this phone's state for [DeviceBenchmark] and the voice comparison (#163). */
internal class AndroidDeviceProbe(context: Context) : DeviceProbe {
    private val battery = context.getSystemService(BatteryManager::class.java)
    private val power = context.getSystemService(PowerManager::class.java)

    override fun sample() = DeviceSample(
        atMs = SystemClock.elapsedRealtime(),
        cpuMs = Process.getElapsedCpuTime(),
        pssKb = Debug.getPss(),
        batteryMicroAmps = battery?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeIf { it != Long.MIN_VALUE },
        batteryPercent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 },
        thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power?.currentThermalStatus else null,
    )
}

/** "samsung SM-F000, Android 17 (API 37)". */
internal fun deviceName(): String =
    "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
