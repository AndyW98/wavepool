package app.stillwater.ai

import android.content.Context
import app.stillwater.ai.speech.DEFAULT_KOKORO_VOICE
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.SpeechSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.concurrent.CopyOnWriteArrayList

/** The AI master switch (off by default) and the owner's custom instructions, persisted per device. */
class AiSettings(context: Context) {
    private val prefs = context.getSharedPreferences("ai", Context.MODE_PRIVATE)

    private val _enabled = MutableStateFlow(prefs.getBoolean("enabled", false))
    val enabled: StateFlow<Boolean> = _enabled.asStateFlow()

    private val _customInstructions = MutableStateFlow(prefs.getString("custom_instructions", "").orEmpty())
    val customInstructions: StateFlow<String> = _customInstructions.asStateFlow()

    private fun readBackend(key: String) =
        SpeechBackend.entries.firstOrNull { it.name == prefs.getString(key, null) } ?: SpeechBackend.OFF

    private val _speech = MutableStateFlow(SpeechSettings(
        readBackend("speech_input"), readBackend("speech_output"),
        prefs.getString("speech_input_connection", null), prefs.getString("speech_output_connection", null),
        prefs.getString("transcription_model", null) ?: "whisper-1",
        prefs.getString("speech_model", null) ?: "tts-1",
        prefs.getString("speech_voice", null) ?: "alloy",
        prefs.getString("on_device_voice", null) ?: DEFAULT_KOKORO_VOICE,
    ))
    val speech: StateFlow<SpeechSettings> = _speech.asStateFlow()

    fun setSpeech(value: SpeechSettings) {
        prefs.edit().putString("speech_input", value.input.name).putString("speech_output", value.output.name)
            .putString("speech_input_connection", value.inputConnectionId)
            .putString("speech_output_connection", value.outputConnectionId).putString("transcription_model", value.transcriptionModel)
            .putString("speech_model", value.speechModel).putString("speech_voice", value.voice)
            .putString("on_device_voice", value.onDeviceVoice).apply()
        _speech.value = value
    }

    private val _sandboxEnabled = MutableStateFlow(prefs.getBoolean("sandbox", false))
    val sandboxEnabled: StateFlow<Boolean> = _sandboxEnabled.asStateFlow()

    fun setSandboxEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("sandbox", enabled).apply()
        _sandboxEnabled.value = enabled
    }

    private val _sandboxNetworkEnabled = MutableStateFlow(prefs.getBoolean("sandbox_network", false))
    val sandboxNetworkEnabled: StateFlow<Boolean> = _sandboxNetworkEnabled.asStateFlow()
    internal val sandboxActive get() = enabled.value && sandboxEnabled.value
    internal val sandboxNetworkAllowed get() = sandboxActive && sandboxNetworkEnabled.value

    fun setSandboxNetworkEnabled(enabled: Boolean) {
        prefs.edit().putBoolean("sandbox_network", enabled).apply()
        _sandboxNetworkEnabled.value = enabled
    }

    internal suspend fun awaitSandboxRevocation(online: Boolean) {
        combine(enabled, sandboxEnabled, sandboxNetworkEnabled) { ai, sandbox, network ->
            ai && sandbox && (!online || network)
        }.first { !it }
    }

    private val disabledCallbacks = CopyOnWriteArrayList<() -> Unit>()

    internal fun onDisabled(callback: () -> Unit) { disabledCallbacks += callback }

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean("enabled", on).apply()
        _enabled.value = on
        if (!on) disabledCallbacks.forEach { it() }
    }

    private val _browserHomePage = MutableStateFlow(prefs.getString("browser_home", null) ?: DEFAULT_HOME_PAGE)
    /** Where the browser starts when the owner opens it. */
    val browserHomePage: StateFlow<String> = _browserHomePage.asStateFlow()

    /** Saves an http(s) address (blank restores the default); false and unchanged for anything else. */
    fun setBrowserHomePage(input: String): Boolean {
        val url = homePageUrl(input) ?: return false
        prefs.edit().putString("browser_home", url).apply()
        _browserHomePage.value = url
        return true
    }

    /** The sandbox new chats start in: the one last picked in the assistant. Null means Default. */
    val lastSandboxId: String? get() = prefs.getString("last_sandbox", null)

    fun setLastSandboxId(id: String?) {
        prefs.edit().apply { if (id == null) remove("last_sandbox") else putString("last_sandbox", id) }.apply()
    }

    fun setCustomInstructions(text: String) {
        prefs.edit().putString("custom_instructions", text).apply()
        _customInstructions.value = text
    }

    companion object {
        const val DEFAULT_HOME_PAGE = "https://www.google.com/"

        internal fun homePageUrl(input: String): String? {
            val text = input.trim().ifEmpty { return DEFAULT_HOME_PAGE }
            return (if ("://" in text) text else "https://$text").toHttpUrlOrNull()?.toString()
        }
    }
}
