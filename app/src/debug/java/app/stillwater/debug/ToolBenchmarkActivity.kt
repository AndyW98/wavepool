package app.stillwater.debug

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import android.widget.ScrollView
import android.widget.TextView
import app.stillwater.StillwaterApp
import app.stillwater.ai.actions.AiActionSequence
import app.stillwater.ai.actions.toolSpec
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.provider.ModelBenchmark
import app.stillwater.ai.provider.ToolCallBenchmark
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Debug builds only: measures how well the on-device chat models call tools (#22) with [ToolCallBenchmark].
 *
 * ```
 * adb shell am start -n app.wavepool/app.stillwater.debug.ToolBenchmarkActivity [--ei repeats 3] [--es models /path/a.gguf,/path/b.gguf]
 * ```
 * Without `models` it runs Gemma 4 E2B and Qwen3.5 0.8B from `files/models/` (whichever are there). It needs AI turned
 * on. The screen stays on while it runs; leaving the screen stops it. The Markdown report is shown, logged (tag
 * `ToolBenchmark`) and saved to `Android/data/app.wavepool/files/tool-benchmark-<time>.md`.
 */
@SuppressLint("SetTextI18n") // a developer tool in debug builds, not translated
class ToolBenchmarkActivity : Activity() {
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
        val models = intent.getStringExtra("models")?.split(',')?.map(String::trim)?.filter(String::isNotEmpty)?.map(::File)
            ?: listOf(ModelRegistry.chatModel, ModelRegistry.compactChatModel).map { File(container.modelStore.root, it.installedFileName) }
        val tools = container.aiActions.actions
            .filter { it !is AiActionSequence && (it !is BrowserAction || !it.imageOutput) }
            .map { it.toolSpec() }
        scope.launch {
            val runs = mutableListOf<ModelBenchmark>()
            for (file in models) {
                if (!file.isFile) {
                    show("Skipped ${file.name}: not found.")
                    continue
                }
                show("Loading ${file.name}…")
                val run = try {
                    container.localChatModel.use(file) { engine ->
                        val work = scope.async(Dispatchers.Default) {
                            ToolCallBenchmark(repeats = repeats).run(
                                file.name, engine, tools,
                                progress = { line -> scope.launch { show("${file.name}: $line") } },
                                stopped = { !isActive },
                            )
                        }
                        try {
                            work.await()
                        } catch (e: CancellationException) {
                            // Leaving the screen stops the reply in progress, not only the next task.
                            engine.stop()
                            work.cancel()
                            throw e
                        }
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    show("${file.name} failed: ${e.message}")
                    continue
                }
                runs += run
            }
            container.localChatModel.releaseNow()
            val report = ToolCallBenchmark.report(runs)
            val saved = File(getExternalFilesDir(null), "tool-benchmark-${System.currentTimeMillis()}.md")
            withContext(Dispatchers.IO) { saved.writeText(report) }
            report.lines().forEach { Log.i(TAG, it) }
            output.text = "$report\nSaved to ${saved.path}"
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun show(line: String) {
        Log.i(TAG, line)
        output.append("$line\n")
    }

    private companion object {
        const val TAG = "ToolBenchmark"
    }
}
