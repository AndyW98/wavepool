package app.stillwater.ai.sandbox

import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.speech.SpeechBackend

/**
 * #24 "On-device model only": a sandbox setting ([SandboxSettings.onDeviceOnly]) under which a chat's model
 * requests never leave the phone. Pure rules, checked where a chat's connection is chosen (`ChatSession`), again
 * before every model request (`AiAgent`), and before every speech or read-aloud request made for the chat
 * (`AiSpeech`). There is no fallback to the cloud: without an on-device model the request is refused.
 *
 * It covers the models only. What code and the browser may reach stays with the sandbox's Network and
 * Browser settings.
 */
object OnDeviceOnly {
    /** Shown when a chat in such a sandbox has no on-device connection to use. */
    const val NO_LOCAL_MODEL =
        "This chat's sandbox allows only the on-device model, and none is set up. Add an \"On this device\" " +
            "connection in Settings → AI, or move the chat to another sandbox."

    /** Returned to the chat if a request would still reach a cloud model (it shouldn't: the connection is chosen first). */
    const val CLOUD_REFUSED = "This chat's sandbox allows only the on-device model. Nothing was sent."

    /** Shown when a chat in such a sandbox would read aloud through a voice that isn't on this device. */
    const val SPEECH_OUT_REFUSED =
        "This chat's sandbox keeps everything on this device. Set read aloud to \"On this device\" in Settings → AI."

    /** Whether a connection may serve a chat whose sandbox has [onDeviceOnly] set. */
    fun allows(onDeviceOnly: Boolean, connection: AiConnectionEntity): Boolean =
        !onDeviceOnly || connection.providerType == AiProviderType.ON_DEVICE

    /** Whether [provider] may be sent a request for a chat whose sandbox has [onDeviceOnly] set. */
    fun allows(onDeviceOnly: Boolean, provider: AiProvider): Boolean = !onDeviceOnly || provider.onDevice

    /**
     * The connection a chat uses. [chosen] is the chat's own connection, or the default one when it has none.
     * Outside an on-device-only sandbox that is the answer. Inside one: [chosen] if it is on this device, else the
     * default connection if that is, else the oldest on-device connection in [all]; null when there is none
     * (refuse with [NO_LOCAL_MODEL], never fall back to the cloud).
     */
    fun connectionFor(chosen: AiConnectionEntity?, all: List<AiConnectionEntity>, onDeviceOnly: Boolean): AiConnectionEntity? {
        if (!onDeviceOnly) return chosen
        val local = all.filter { it.providerType == AiProviderType.ON_DEVICE }
        return chosen?.takeIf { allows(true, it) }
            ?: local.firstOrNull { it.isDefault }
            ?: local.minByOrNull { it.createdAt }
    }

    /**
     * Why speech through [backend] isn't allowed for a chat in an on-device-only sandbox, or null when it is.
     * Only Whisper and the on-device voices ([SpeechBackend.ON_DEVICE]) run on the phone for sure: an OpenAI-compatible audio
     * server is a cloud request, and Android's speech services may send audio to their provider's servers.
     */
    fun speechRefusal(onDeviceOnly: Boolean, backend: SpeechBackend, listening: Boolean): String? = when {
        !onDeviceOnly || backend == SpeechBackend.OFF || backend == SpeechBackend.ON_DEVICE -> null
        listening -> "This chat's sandbox keeps everything on this device. Set speech input to \"On this device\" in Settings → AI."
        else -> SPEECH_OUT_REFUSED
    }
}
