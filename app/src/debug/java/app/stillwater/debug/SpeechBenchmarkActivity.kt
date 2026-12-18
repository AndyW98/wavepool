package app.stillwater.debug

import android.annotation.SuppressLint
import android.app.Activity
import android.net.ConnectivityManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import app.stillwater.StillwaterApp
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.provider.AiMessage
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.speech.asr.AsrBackendId
import app.stillwater.ai.speech.asr.AsrBenchmark
import app.stillwater.ai.speech.asr.AsrRunResult
import app.stillwater.ai.speech.asr.loadBenchmarkClips
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Debug builds only: compares the speech recognition backends (#72) on the same clips with [AsrBenchmark].
 *
 * ```
 * adb shell am start -n app.wavepool/app.stillwater.debug.SpeechBenchmarkActivity \
 *     [--es backends android,android-on-device,whisper,sherpa] [--es clips /sdcard/a.wav,/sdcard/b.wav] \
 *     [--ei repeats 3] [--es language en] [--ez realtime false] [--es load chat]
 * ```
 * Without `clips` it uses the 16 kHz test clips that come with the live speech model. Clips must be 16 kHz mono
 * 16-bit WAV; what was said goes in `<clip>.txt` beside each (or a `trans.txt`). `load chat` keeps the on-device
 * chat model writing during every run. It needs AI turned on. The Markdown report is shown, logged (tag
 * `SpeechBenchmark`) and saved to `Android/data/app.wavepool/files/speech-benchmark-<time>.md`.
 */
@SuppressLint("SetTextI18n") // a developer tool in debug builds, not translated
class SpeechBenchmarkActivity : Activity() {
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
        val repeats = intent.getIntExtra("repeats", 1).coerceIn(1, 20)
        val language = intent.getStringExtra("language")?.trim()?.takeIf { it.isNotEmpty() }
        val realTime = intent.getBooleanExtra("realtime", true)
        val load = intent.getStringExtra("load")?.trim()?.lowercase()?.takeIf { it == "chat" }
        val wanted = intent.getStringExtra("backends")?.split(',')?.mapNotNull(AsrBackendId::fromId)?.toSet()
        val backends = container.asrBackends.filter { wanted == null || it.id in wanted }
        val connectivity = getSystemService(ConnectivityManager::class.java)
        val benchmark = AsrBenchmark(
            realTime = realTime,
            cpuMs = { Process.getElapsedCpuTime() },
            networkUp = { connectivity?.activeNetwork != null },
        )

        scope.launch {
            val clipFiles = intent.getStringExtra("clips")?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.map(::File)
                ?: container.modelStore.readyFile(UseCase.LIVE_SPEECH)?.parentFile?.let { dir ->
                    File(dir, "test_wavs").listFiles { f -> f.extension == "wav" }?.sortedBy { it.name }
                }.orEmpty()
            val clips = withContext(Dispatchers.IO) { loadBenchmarkClips(clipFiles) { show("Skipped clip $it") } }
            if (clips.isEmpty()) {
                show("No clips: pass --es clips with 16 kHz mono WAV files, or set up ${UseCase.LIVE_SPEECH.title} for its test clips.")
                return@launch
            }
            val loadJob = if (load == "chat") startChatLoad(container) else null
            val results = mutableListOf<AsrRunResult>()
            try {
                for (backend in backends) {
                    backend.unavailableReason()?.let { reason ->
                        show("${backend.id.label}: skipped ($reason)")
                        continue
                    }
                    for (clip in clips) repeat(repeats) { round ->
                        if (!isActive) return@launch
                        show("${backend.id.label}: ${clip.name} (${round + 1}/$repeats)…")
                        results += benchmark.run(backend, clip, language).also { r ->
                            show("  ${r.error?.let { "failed: $it" } ?: r.transcript}")
                        }
                    }
                }
            } finally {
                loadJob?.cancel()
            }
            val report = AsrBenchmark.report(
                results,
                device = "${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})",
                load = if (load == "chat") "on-device chat model writing" else null,
            )
            val saved = File(getExternalFilesDir(null), "speech-benchmark-${System.currentTimeMillis()}.md")
            withContext(Dispatchers.IO) { saved.writeText(report) }
            report.lines().forEach { Log.i(TAG, it) }
            output.text = "$report\nSaved to ${saved.path}"
        }
    }

    /** Keeps the on-device chat model writing a long answer, over and over, until cancelled. */
    private fun CoroutineScope.startChatLoad(container: app.stillwater.AppContainer): Job? {
        val file = container.modelStore.readyFile(UseCase.CHAT_ON_DEVICE)
        if (file == null) {
            show("Load: skipped (set up ${UseCase.CHAT_ON_DEVICE.title} first)")
            return null
        }
        return launch(Dispatchers.Default) {
            container.localChatModel.use(file) { engine ->
                val stop = coroutineContext[Job]?.invokeOnCompletion { engine.stop() }
                try {
                    while (isActive) {
                        engine.reset()
                        engine.generate(
                            AiRequest(file.name, listOf(AiMessage(AiRole.USER, "Write a long, detailed history of the bicycle."))),
                        ) {}
                    }
                } finally {
                    stop?.dispose()
                }
            }
        }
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
        const val TAG = "SpeechBenchmark"
    }
}
