package app.stillwater.debug

import android.annotation.SuppressLint
import android.app.Activity
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import app.stillwater.AppContainer
import app.stillwater.StillwaterApp
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.models.BenchmarkScenario
import app.stillwater.ai.models.BenchmarkWorkload
import app.stillwater.ai.models.DeviceBenchmark
import app.stillwater.ai.models.DeviceProbe
import app.stillwater.ai.models.DeviceSample
import app.stillwater.ai.models.JobPriority
import app.stillwater.ai.models.OnDeviceScheduler
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.provider.AiMessage
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.speech.KokoroEngine
import app.stillwater.ai.speech.SpeechToText
import app.stillwater.ai.speech.WhisperEngine
import app.stillwater.ai.speech.asr.BenchmarkClip
import app.stillwater.ai.speech.asr.SherpaOnnxDecoder
import app.stillwater.ai.speech.asr.StreamingDecoder
import app.stillwater.ai.speech.asr.loadBenchmarkClips
import app.stillwater.ai.speech.transcribeCancellable
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Debug builds only: runs speech recognition, read aloud, the on-device chat model and a background transcription
 * together and reports memory, CPU, battery, thermal status and how long each unit of work took, with and without
 * the voice-first scheduler (#95). See [DeviceBenchmark].
 *
 * ```
 * adb shell am start -n app.wavepool/app.stillwater.debug.DeviceBenchmarkActivity \
 *     [--ei seconds 60] [--ei cooldown 30] [--es workloads asr,tts,chat,background] [--es clip /sdcard/a.wav]
 * ```
 * Without `clip` it uses the first test clip that comes with the live speech model. It needs AI turned on and the
 * models set up. The Markdown report is shown, logged (tag `DeviceBenchmark`) and saved to
 * `Android/data/app.wavepool/files/device-benchmark-<time>.md`.
 */
@SuppressLint("SetTextI18n") // a developer tool in debug builds, not translated
class DeviceBenchmarkActivity : Activity() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        output = TextView(this).apply { setTextIsSelectable(true); setPadding(32, 32, 32, 32) }
        setContentView(ScrollView(this).apply { addView(output) })
        val container = (application as StillwaterApp).container
        if (!container.aiSettings.enabled.value) {
            show("Turn on AI in Settings first.")
            return
        }
        val seconds = intent.getIntExtra("seconds", 60).coerceIn(5, 600)
        val coolDown = intent.getIntExtra("cooldown", 30).coerceIn(0, 600)
        val wanted = intent.getStringExtra("workloads")?.split(',')?.map { it.trim().lowercase() }?.toSet()
            ?: setOf("asr", "tts", "chat", "background")

        scope.launch {
            val clipFile = intent.getStringExtra("clip")?.let(::File)
                ?: container.modelStore.readyFile(UseCase.LIVE_SPEECH)?.parentFile?.let { dir ->
                    File(dir, "test_wavs").listFiles { f -> f.extension == "wav" }?.minByOrNull { it.name }
                }
            val clip = clipFile?.let { f -> withContext(Dispatchers.IO) { loadBenchmarkClips(listOf(f)) { show("Skipped clip $it") } }.firstOrNull() }
            val made = workloads(container, wanted, clip)
            val voice = made.filter { it.priority == JobPriority.VOICE }
            val chat = made.filter { it.priority == JobPriority.CHAT }
            val background = made.filter { it.priority == JobPriority.BACKGROUND }
            if (made.isEmpty()) {
                show("Nothing to run: set up the models (and pass --es clip with a 16 kHz mono WAV if live speech isn't set up).")
                return@launch
            }
            val scenarios = buildList {
                if (voice.isNotEmpty()) add(BenchmarkScenario("Voice alone", voice, prioritised = true))
                if (chat.isNotEmpty()) {
                    add(BenchmarkScenario("Voice + chat", voice + chat, prioritised = false))
                    if (voice.isNotEmpty()) add(BenchmarkScenario("Voice + chat", voice + chat, prioritised = true))
                }
                if (background.isNotEmpty()) {
                    add(BenchmarkScenario("Voice + chat + background", voice + chat + background, prioritised = false))
                    if (voice.isNotEmpty() || chat.isNotEmpty()) {
                        add(BenchmarkScenario("Voice + chat + background", voice + chat + background, prioritised = true))
                    }
                }
            }
            val benchmark = DeviceBenchmark(
                AndroidDeviceProbe(), durationMs = seconds * 1_000L, coolDownMs = coolDown * 1_000L,
                newScheduler = { OnDeviceScheduler(container.onDeviceScheduler.voiceDispatcher) },
            )
            val results = withContext(Dispatchers.Default) { benchmark.runAll(scenarios, ::show) }
            val report = DeviceBenchmark.report(
                results,
                device = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                durationMs = seconds * 1_000L,
            )
            val saved = File(getExternalFilesDir(null), "device-benchmark-${System.currentTimeMillis()}.md")
            withContext(Dispatchers.IO) { saved.writeText(report) }
            report.lines().forEach { Log.i(TAG, it) }
            output.text = "$report\nSaved to ${saved.path}"
        }
    }

    private fun workloads(c: AppContainer, wanted: Set<String>, clip: BenchmarkClip?): List<BenchmarkWorkload> = buildList {
        if ("asr" in wanted) {
            val live = c.modelStore.readyFile(UseCase.LIVE_SPEECH)
            val whisper = c.modelStore.readyFile(UseCase.SPEAK_TO_ASSISTANT)
            when {
                clip == null -> show("Speech recognition: skipped (no clip)")
                live != null -> add(SherpaWorkload(checkNotNull(live.parentFile), clip))
                whisper != null -> add(WhisperWorkload("Speech to text (Whisper)", JobPriority.VOICE, whisper, clip))
                else -> show("Speech recognition: skipped (set up ${UseCase.LIVE_SPEECH.title} first)")
            }
        }
        if ("tts" in wanted) {
            c.modelStore.readyFile(UseCase.READ_ALOUD)?.let { add(KokoroWorkload(it)) }
                ?: show("Read aloud: skipped (set up ${UseCase.READ_ALOUD.title} first)")
        }
        if ("chat" in wanted) {
            c.modelStore.readyFile(UseCase.CHAT_ON_DEVICE)?.let { add(ChatWorkload(c, it)) }
                ?: show("Chat: skipped (set up ${UseCase.CHAT_ON_DEVICE.title} first)")
        }
        if ("background" in wanted) {
            val model = c.modelStore.readyFile(UseCase.TRANSCRIBE_RECORDINGS) ?: c.modelStore.readyFile(UseCase.SPEAK_TO_ASSISTANT)
            when {
                clip == null -> show("Background transcription: skipped (no clip)")
                model == null -> show("Background transcription: skipped (set up ${UseCase.TRANSCRIBE_RECORDINGS.title} first)")
                else -> add(WhisperWorkload("Transcribe a recording (Whisper)", JobPriority.BACKGROUND, model, clip))
            }
        }
    }

    /** Feeds the clip in 100 ms chunks, as the microphone would, and decodes after each. */
    private class SherpaWorkload(private val dir: File, private val clip: BenchmarkClip) : BenchmarkWorkload {
        override val name = "Live speech (sherpa-onnx)"
        override val priority = JobPriority.VOICE
        private var decoder: StreamingDecoder? = null
        override suspend fun open() { decoder = withContext(Dispatchers.IO) { SherpaOnnxDecoder.open(dir) } }
        override suspend fun runOnce() {
            val d = checkNotNull(decoder)
            var at = 0
            while (at < clip.pcm.size) {
                currentCoroutineContext().ensureActive()
                val end = minOf(at + CHUNK, clip.pcm.size)
                d.accept(clip.pcm.copyOfRange(at, end))
                d.decode()
                at = end
            }
            d.inputFinished()
            d.decode()
            d.reset()
        }
        override suspend fun close() { decoder?.close() }
    }

    private class WhisperWorkload(
        override val name: String,
        override val priority: JobPriority,
        private val model: File,
        private val clip: BenchmarkClip,
    ) : BenchmarkWorkload {
        private var engine: SpeechToText? = null
        override suspend fun open() { engine = withContext(Dispatchers.IO) { WhisperEngine.open(model) } }
        override suspend fun runOnce() { transcribeCancellable(checkNotNull(engine), clip.pcm, dispatcher = Dispatchers.Unconfined) }
        override suspend fun close() { engine?.close() }
    }

    private class KokoroWorkload(private val model: File) : BenchmarkWorkload {
        override val name = "Read aloud (Kokoro)"
        override val priority = JobPriority.VOICE
        private var engine: KokoroEngine? = null
        private var voice = ""
        override suspend fun open() {
            engine = withContext(Dispatchers.IO) { KokoroEngine.open(model) }
            voice = checkNotNull(engine).voices().let { v -> v.firstOrNull { it == "af_heart" } ?: v.min() }
        }
        override suspend fun runOnce() { checkNotNull(engine).synthesize(SENTENCE, voice, 1f) }
        override suspend fun close() { engine?.close() }
    }

    /** One short reply from the on-device chat model (kept loaded between runs, as in a conversation). */
    private class ChatWorkload(private val c: AppContainer, private val model: File) : BenchmarkWorkload {
        override val name = "Chat reply (on-device)"
        override val priority = JobPriority.CHAT
        override suspend fun runOnce() {
            c.localChatModel.use(model) { engine ->
                engine.generate(AiRequest(model.name, listOf(AiMessage(AiRole.USER, "Explain in three sentences how a bicycle gear works.")))) {}
            }
        }
        override suspend fun close() { c.localChatModel.releaseNow() }
    }

    private inner class AndroidDeviceProbe : DeviceProbe {
        private val battery = getSystemService(BatteryManager::class.java)
        private val power = getSystemService(PowerManager::class.java)
        override fun sample() = DeviceSample(
            atMs = SystemClock.elapsedRealtime(),
            cpuMs = Process.getElapsedCpuTime(),
            pssKb = Debug.getPss(),
            batteryMicroAmps = battery?.getLongProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW)?.takeIf { it != Long.MIN_VALUE },
            batteryPercent = battery?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)?.takeIf { it in 0..100 },
            thermalStatus = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) power?.currentThermalStatus else null,
        )
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(line: String) {
        Log.i(TAG, line)
        runOnUiThread { output.append("$line\n") }
    }

    private companion object {
        const val TAG = "DeviceBenchmark"
        const val CHUNK = 1_600
        const val SENTENCE = "The quick brown fox jumps over the lazy dog, then settles down for a long afternoon nap."
    }
}
