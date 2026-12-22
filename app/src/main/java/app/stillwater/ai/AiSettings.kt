package app.stillwater.ai

import android.content.Context
import app.stillwater.ai.speech.DEFAULT_ELEVENLABS_MODEL
import app.stillwater.ai.speech.DEFAULT_KOKORO_VOICE
import app.stillwater.ai.speech.clampSpeechRate
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.SpeechSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.IOException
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
        prefs.getString("android_voice", null),
        clampSpeechRate(prefs.getFloat("speech_rate", 1f)),
        prefs.getString("elevenlabs_voice", null),
        prefs.getString("elevenlabs_model", null) ?: DEFAULT_ELEVENLABS_MODEL,
        prefs.getStringSet("on_device_voices", null).orEmpty().associate { it.substringBefore('=') to it.substringAfter('=') },
    ))
    val speech: StateFlow<SpeechSettings> = _speech.asStateFlow()

    /** With [now] the settings are on disk when it returns; call that off the main thread. */
    fun setSpeech(value: SpeechSettings, now: Boolean = false) {
        val edit = prefs.edit().putString("speech_input", value.input.name).putString("speech_output", value.output.name)
            .putString("speech_input_connection", value.inputConnectionId)
            .putString("speech_output_connection", value.outputConnectionId).putString("transcription_model", value.transcriptionModel)
            .putString("speech_model", value.speechModel).putString("speech_voice", value.voice)
            .putString("on_device_voice", value.onDeviceVoice)
            .putStringSet("on_device_voices", value.onDeviceVoices.map { (model, voice) -> "$model=$voice" }.toSet())
            .putString("android_voice", value.androidVoice).putFloat("speech_rate", value.speechRate)
            .putString("elevenlabs_voice", value.elevenLabsVoice).putString("elevenlabs_model", value.elevenLabsModel)
        if (!now) edit.apply() else if (!edit.commit()) throw IOException("Couldn't save the speech settings")
        _speech.value = value
    }

    /**
     * The global "Python sandbox" and "Sandbox network access" switches from before sandboxes existed.
     * They have no UI any more: each sandbox has its own Run code and Network settings. The stored values
     * are read only to seed the Default sandbox when it is first created (see `Sandboxes.seedDefault`), so an
     * upgrade keeps what the assistant could do, and "Delete all AI data" forgets them.
     */
    internal val legacyPythonSandbox: Boolean get() = prefs.getBoolean(LEGACY_SANDBOX, false)
    internal val legacySandboxNetwork: Boolean get() = prefs.getBoolean(LEGACY_SANDBOX_NETWORK, false)

    internal fun forgetLegacySandboxSwitches() {
        prefs.edit().remove(LEGACY_SANDBOX).remove(LEGACY_SANDBOX_NETWORK).apply()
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

    /** The chat last open in the assistant, reopened when the app starts again (#89). Null: none yet. */
    val lastChatId: String? get() = prefs.getString("last_chat", null)

    fun setLastChatId(id: String?) {
        prefs.edit().apply { if (id == null) remove("last_chat") else putString("last_chat", id) }.apply()
    }

    fun setCustomInstructions(text: String) {
        prefs.edit().putString("custom_instructions", text).apply()
        _customInstructions.value = text
    }

    companion object {
        const val DEFAULT_HOME_PAGE = "https://www.google.com/"
        private const val LEGACY_SANDBOX = "sandbox"
        private const val LEGACY_SANDBOX_NETWORK = "sandbox_network"

        internal fun homePageUrl(input: String): String? {
            val text = input.trim().ifEmpty { return DEFAULT_HOME_PAGE }
            return (if ("://" in text) text else "https://$text").toHttpUrlOrNull()?.toString()
        }
    }
}
