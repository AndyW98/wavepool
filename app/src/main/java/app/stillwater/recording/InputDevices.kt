package app.stillwater.recording

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

enum class InputKind(val label: String) {
    BUILT_IN("Phone microphone"), USB("USB"), WIRED("Wired headset");

    companion object {
        /** The [AudioDeviceInfo] types that are worth recording on; Bluetooth is left out (it is narrowband). */
        fun of(type: Int): InputKind? = when (type) {
            AudioDeviceInfo.TYPE_BUILTIN_MIC -> BUILT_IN
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> USB
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> WIRED
            else -> null
        }
    }
}

/**
 * A microphone the phone can record from. [id] changes each time a device is plugged in; [key] names the same
 * physical input across plug-ins so the choice can be remembered. Empty [sampleRates] or [channelCounts] mean the
 * device doesn't say, so anything may be tried.
 */
data class InputDevice(
    val id: Int,
    val key: String,
    val name: String,
    val kind: InputKind,
    val sampleRates: List<Int> = emptyList(),
    val channelCounts: List<Int> = emptyList(),
) {
    fun supports(profile: RecordingProfile) =
        (sampleRates.isEmpty() || profile.sampleRate in sampleRates) &&
            (channelCounts.isEmpty() || profile.channels in channelCounts)

    val label: String get() = if (kind == InputKind.BUILT_IN) name else "$name (${kind.label})"
}

/** What a change in the connected inputs means for a take or a remembered choice. */
sealed interface InputChange {
    /** Nothing that matters changed. */
    data object None : InputChange

    /** The input being recorded on went away; the system carries on with another one. */
    data object Lost : InputChange
}

object InputSelection {
    /** The remembered input if it is connected now; null means "use the system's default". */
    fun resolve(inputKey: String?, devices: List<InputDevice>): InputDevice? =
        inputKey?.let { key -> devices.firstOrNull { it.key == key } }

    /** True when the player picked a specific input and it isn't connected. */
    fun missing(inputKey: String?, devices: List<InputDevice>) = inputKey != null && resolve(inputKey, devices) == null

    /** Whether [recordingOn] (the key in use, or null for the default input) disappeared in the new list. */
    fun change(recordingOn: String?, now: List<InputDevice>): InputChange =
        if (recordingOn != null && now.none { it.key == recordingOn }) InputChange.Lost else InputChange.None
}

/** The inputs a person can choose from, and when they change. */
interface InputDevices {
    fun list(): List<InputDevice>

    /** Emits the new list every time an input is connected or removed (and once at the start). */
    val changes: Flow<List<InputDevice>>
}

/** [AudioManager]-backed inputs. Choosing a specific one takes effect on Android 9 (API 28) and later. */
class AndroidInputDevices(context: Context) : InputDevices {
    private val audio = context.getSystemService(AudioManager::class.java)

    override fun list(): List<InputDevice> = audio.getDevices(AudioManager.GET_DEVICES_INPUTS).mapNotNull(::toInputDevice)

    override val changes: Flow<List<InputDevice>> = callbackFlow {
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>) { trySend(list()) }
            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>) { trySend(list()) }
        }
        trySend(list())
        audio.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        awaitClose { audio.unregisterAudioDeviceCallback(callback) }
    }

    companion object {
        /** True where the OS lets an app prefer one input ([android.media.MediaRecorder.setPreferredDevice], API 28). */
        val canChoose: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

        fun find(audio: AudioManager, id: Int): AudioDeviceInfo? =
            audio.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.id == id }

        fun toInputDevice(info: AudioDeviceInfo): InputDevice? {
            val kind = InputKind.of(info.type) ?: return null
            val name = info.productName?.toString()?.takeIf { it.isNotBlank() && kind != InputKind.BUILT_IN } ?: kind.label
            val address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.address.orEmpty() else ""
            return InputDevice(
                id = info.id, key = "${info.type}:$name:$address", name = name, kind = kind,
                sampleRates = info.sampleRates.toList(), channelCounts = info.channelCounts.toList(),
            )
        }
    }
}
