package app.stillwater.ai.optimize

import android.app.Application
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Build
import android.os.Bundle
import android.os.Debug
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.RemoteException
import android.os.SystemClock
import app.stillwater.ai.models.OnDeviceScheduler
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.provider.LlamaEngine
import app.stillwater.ai.provider.LocalTextEngine
import app.stillwater.ai.provider.ensureLocalModelMemory
import app.stillwater.ai.provider.modelMemory
import app.stillwater.ai.speech.KokoroEngine
import app.stillwater.ai.speech.SherpaVoiceEngine
import app.stillwater.ai.speech.WhisperEngine
import app.stillwater.isolation.StemEngine
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.ListSerializer
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** Same as `android:process` of [ModelTestService] in the manifest. */
private const val PROCESS_SUFFIX = ":modeltest"

/** Whether [processName] is the process models are tested in: it has no [app.stillwater.AppContainer] and does no start-up work. */
internal fun isModelTestProcess(processName: String?): Boolean = processName?.endsWith(PROCESS_SUFFIX) == true

internal fun currentProcessName(): String? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) Application.getProcessName()
    else runCatching { File("/proc/self/cmdline").readText().substringBefore('\u0000') }.getOrNull()

private const val RUN = 1
private const val STARTED = 2
private const val STEP = 3
private const val DONE = 4
private const val TEXT = "text"

private fun message(what: Int, number: Int = 0, text: String? = null): Message =
    Message.obtain(null, what, number, 0).apply { if (text != null) data = Bundle().apply { putString(TEXT, text) } }

/**
 * Runs one [TestCommand] in a process of its own, then waits to be ended. The process ends with the service, so also when
 * the app goes away.
 */
class ModelTestService : Service() {
    private val messenger = Messenger(Handler(Looper.getMainLooper()) { message ->
        if (message.what == RUN) run(message.data.getString(TEXT).orEmpty(), message.replyTo)
        true
    })

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    override fun onDestroy() {
        super.onDestroy()
        exit()
    }

    private fun exit() {
        if (isModelTestProcess(currentProcessName())) Process.killProcess(Process.myPid())
    }

    private fun run(command: String, app: Messenger) {
        // A process that has tested a model isn't clean any more.
        if (used.getAndSet(true)) return exit()
        fun tell(message: Message) = try { app.send(message) } catch (_: RemoteException) { exit() }
        tell(message(STARTED, Process.myPid()))
        var told = 0L
        val runner = ModelTestRunner(
            AndroidTestEngines(this), AssetSpeechClips(assets), ::peakMemoryBytes, SystemClock::elapsedRealtime,
            step = {
                val now = SystemClock.elapsedRealtime()
                if (now - told >= TELL_EVERY_MS) {
                    told = now
                    tell(message(STEP))
                }
            },
            voiceThread = { runCatching { Process.setThreadPriority(OnDeviceScheduler.VOICE_THREAD_PRIORITY) } },
        )
        thread(name = "model-tests") {
            val reports = runner.run(testJson.decodeFromString(TestCommand.serializer(), command)).map(TestReport::of)
            tell(message(DONE, text = testJson.encodeToString(ListSerializer(TestReport.serializer()), reports)))
        }
    }

    private companion object {
        val used = AtomicBoolean()
        const val TELL_EVERY_MS = 1_000L
    }
}

/** The most memory this process has had in RAM, model files it has mapped included; its current use if Linux doesn't say. */
private fun peakMemoryBytes(): Long? =
    runCatching { peakResidentBytes(File("/proc/self/status").readText()) }.getOrNull() ?: Debug.getPss().takeIf { it > 0 }?.times(1_024)

/** `VmHWM` of a `/proc/<pid>/status`. */
internal fun peakResidentBytes(status: String): Long? =
    Regex("""^VmHWM:\s+(\d+) kB$""", RegexOption.MULTILINE).find(status)?.let { it.groupValues[1].toLong() * 1_024 }

private class AndroidTestEngines(private val context: Context) : TestEngines {
    override fun chat(file: File, threads: Int?): LocalTextEngine {
        ensureLocalModelMemory(modelMemory(context), file.length()) // the app wouldn't load it either
        return if (threads == null) LlamaEngine.create(file) else LlamaEngine.create(file, threads)
    }

    override fun speech(file: File, threads: Int?) = WhisperEngine.open(file, threads ?: WhisperEngine.defaultThreads())

    override fun voice(model: UseCase, file: File, threads: Int?) = (threads ?: WhisperEngine.defaultThreads()).let {
        if (model == UseCase.READ_ALOUD) KokoroEngine.open(file, it) else SherpaVoiceEngine.open(model, checkNotNull(file.parentFile), it)
    }

    override fun stems(file: File, threads: Int?, stem: Int) = StemEngine.open(file.path, threads ?: StemEngine.defaultThreads(), stem)
}

/** [ModelTestService] in its own process. */
internal class BoundTestProcess(private val context: Context) : TestProcess {
    override suspend fun start(command: String): TestConnection {
        val bound = Bound(command)
        val ready = try {
            bound.bind() && withTimeoutOrNull(START_MS) { bound.started.await() } == true
        } catch (e: Throwable) {
            withContext(NonCancellable) { bound.end() }
            throw e
        }
        if (!ready) {
            bound.end()
            throw IOException(ProcessModelTester.START_FAILED)
        }
        return bound
    }

    private inner class Bound(private val command: String) : TestConnection, ServiceConnection {
        override val events = Channel<TestEvent>(Channel.UNLIMITED)

        /** True once the process has the command, false if it can't. */
        val started = CompletableDeferred<Boolean>()
        private val connected = AtomicBoolean()
        @Volatile private var pid = 0
        private val gone = CompletableDeferred<Unit>()

        private val replies = Messenger(Handler(Looper.getMainLooper()) { message ->
            when (message.what) {
                STARTED -> { pid = message.arg1; started.complete(true) }
                STEP -> events.trySend(TestEvent.Step)
                DONE -> events.trySend(TestEvent.Done(message.data.getString(TEXT).orEmpty()))
            }
            true
        })

        // Important: it gets the app's own share of the processor, so times are what the app would see.
        fun bind(): Boolean =
            context.bindService(Intent(context, ModelTestService::class.java), this, Context.BIND_AUTO_CREATE or Context.BIND_IMPORTANT)

        override fun onServiceConnected(name: ComponentName, service: IBinder) {
            // Android starts a bound service again after a crash; that one isn't used.
            if (connected.getAndSet(true)) return
            try {
                service.linkToDeath({ died() }, 0)
                Messenger(service).send(message(RUN, text = command).also { it.replyTo = replies })
            } catch (_: RemoteException) {
                died()
            }
        }

        override fun onServiceDisconnected(name: ComponentName) = died()
        override fun onNullBinding(name: ComponentName) = died()

        private fun died() {
            started.complete(false)
            gone.complete(Unit)
            events.close()
        }

        /** Unbinds first, or Android would start the process again. */
        override suspend fun end() {
            runCatching { context.unbindService(this) }
            if (gone.isCompleted || !connected.get()) return
            if (pid != 0) Process.killProcess(pid)
            withTimeoutOrNull(END_MS) { gone.await() }
        }
    }

    private companion object {
        const val START_MS = 30_000L
        const val END_MS = 5_000L
    }
}
