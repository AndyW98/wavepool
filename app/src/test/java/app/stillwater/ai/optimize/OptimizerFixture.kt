package app.stillwater.ai.optimize

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.AiSettings
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.models.ModelPool
import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.ModelSetupJobs
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.ModelStore
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.SpeechSettings
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import java.io.ByteArrayInputStream
import java.io.File

/** The app's process ending on the spot. */
internal class ProcessDeath : Error("the process ended")

/** One device and its storage, which outlive the "process": [launch] starts another. */
internal class OptimizerFixture(private val folder: File) : AutoCloseable {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("optimizer-test", Context.MODE_PRIVATE)
    private val db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).allowMainThreadQueries().build()
    val dao = db.ai()
    val root = File(folder, "models")
    val dir = File(folder, "optimizer")
    val device = FakeDevice()
    val tester = FakeTester()
    val jobs = FakeJobs()
    val busy = MutableStateFlow(false)
    val downloaded = mutableListOf<String>()
    var onFetch: suspend (ModelSpec) -> Unit = {}
    var onStep: (String) -> Unit = {}
    var clock = 1_000L

    /** Ends the process at this step, counted from 1; 0 never does. */
    var dieAt = 0
    var steps = 0
    lateinit var store: ModelStore
    lateinit var settings: AiSettings
    lateinit var optimizer: DeviceOptimizer

    init {
        prefs.edit().clear().commit()
        context.getSharedPreferences("ai", Context.MODE_PRIVATE).edit().clear().commit()
        tester.step = ::step
    }

    fun step() {
        if (++steps == dieAt) throw ProcessDeath()
    }

    fun launch(scope: TestScope): DeviceOptimizer {
        store = ModelStore(root, prefs, NoSetUps) { ByteArrayInputStream("GGUF-mine".toByteArray()) }
        settings = AiSettings(context).apply { if (!enabled.value && !aiOff) setEnabled(true) }
        optimizer = DeviceOptimizer(
            dir, store, settings, dao, tester, device, jobs,
            CoroutineScope(scope.backgroundScope.coroutineContext + SupervisorJob(scope.backgroundScope.coroutineContext[Job])),
            fetch = { spec, _ ->
                onFetch(spec)
                step()
                File(root, ".candidates/${spec.id}/ready/${spec.installedFileName}").apply {
                    parentFile!!.mkdirs()
                    writeText(spec.id)
                }.also { downloaded += spec.id }
            },
            busy = { busy }, freeModels = {}, pool = { job -> ModelPool.candidates(job).filter { it.spec in models } },
            oneAtATime = Mutex(), io = StandardTestDispatcher(scope.testScheduler), now = { clock++ }, step = { onStep(it); step() },
        )
        settings.onDisabled { optimizer.onAiOff() }
        return optimizer
    }

    var aiOff = false

    fun install(vararg specs: ModelSpec) = specs.forEach {
        File(root, it.installedFileName).apply { parentFile!!.mkdirs(); writeText(it.id) }
    }

    /** A person with cloud chat, cloud reading aloud, Kokoro and the smaller Whisper. */
    suspend fun usedBefore() {
        install(ModelRegistry.kokoro, ModelRegistry.whisperBase)
        UseCase.entries.forEach { store.restoreUse(it, store.savedUse(it)) } // sees the files
        settings.setSpeech(SpeechSettings(SpeechBackend.ON_DEVICE, SpeechBackend.ON_DEVICE, onDeviceVoice = "bf_emma", speechRate = 1.25f))
        dao.saveConnection(
            AiConnectionEntity(
                "cloud", "Cloud", AiProviderType.OPENAI_COMPATIBLE, "https://example.com/v1", "m", byteArrayOf(1), isDefault = false, createdAt = 1,
            ),
            makeDefault = true,
        )
    }

    /** Everything a person would notice a change of. */
    suspend fun setup() = Setup(
        UseCase.entries.associate { it.id to (store.savedUse(it) to store.readyFile(it)?.name) },
        settings.speech.value,
        dao.connections().map { Triple(it.name, it.providerType, it.isDefault) },
        installed(),
    )

    data class Setup(
        val uses: Map<String, Any>, val speech: SpeechSettings, val connections: List<Any>, val installed: Set<String>,
    )

    fun installed() = models.filter { store.installedFile(it) != null }.map { it.id }.toSet()
    fun staged() = File(root, ".candidates").list().orEmpty().toSet()

    override fun close() = db.close()

    companion object {
        /** Fixed, so new candidates in the app's pool don't change these tests. */
        val models = with(ModelRegistry) {
            listOf(chatModel, compactChatModel, whisperSmall, whisperBase, kokoro, supertonic, pocketTts, kittenMini, piperKristin, kittenNano, isolatePart)
        }
    }

    private object NoSetUps : ModelSetupJobs {
        override fun enqueue(useCase: UseCase, wifiOnly: Boolean, replace: Boolean) = Unit
        override fun cancel(useCase: UseCase) = Unit
    }
}

internal class FakeDevice : OptimizerDevice {
    override var totalMemoryBytes = 12_000_000_000L
    var freeMemory = 8_000_000_000L
    var freeSpace = 100_000_000_000L
    var language = "en"
    var unsupported = emptySet<OptimizerJob>()
    override var threadOptions = emptyList<Int>()
    var online = true
    var metered = false
    override fun freeMemoryBytes() = freeMemory
    override fun freeSpaceBytes() = freeSpace
    override fun language() = language
    override fun supports(job: OptimizerJob) = job !in unsupported
    override fun canDownload(wifiOnly: Boolean) = online && !(wifiOnly && metered)
}

internal class FakeJobs : OptimizerJobs {
    val asked = mutableListOf<String>()
    override fun run() { asked += "run" }
    override fun runWhenOnline(wifiOnly: Boolean, replace: Boolean) { asked += "online wifiOnly=$wifiOnly replace=$replace" }
    override fun cancel() { asked += "cancel" }
}

/**
 * Models as slow as [slowness] times their time here. At 1 everything is well within the limits; Kokoro is always too
 * slow for comfort.
 */
internal class FakeTester : ModelTester {
    var slowness = 1.0
    var step: () -> Unit = {}
    var broken = emptySet<ModelSpec>()
    var failed: ModelTestResult.Failed? = null
    override val cooling = kotlinx.coroutines.flow.MutableStateFlow(false)
    var onTest: suspend (ModelTestRequest) -> Unit = {}
    var together: (List<ModelTestRequest>) -> List<ModelTestResult>? = { null }
    val tested = mutableListOf<ModelTestRequest>()
    val testedTogether = mutableListOf<List<ModelTestRequest>>()

    fun full(job: OptimizerJob) = tested.filter { it.job == job && !it.quick }.map { it.spec }

    override suspend fun test(request: ModelTestRequest): ModelTestResult {
        check(request.file.isFile)
        onTest(request)
        step()
        tested += request
        return result(request)
    }

    override suspend fun testTogether(requests: List<ModelTestRequest>): List<ModelTestResult> {
        step()
        testedTogether += requests
        return together(requests) ?: requests.map(::result)
    }

    fun result(request: ModelTestRequest): ModelTestResult {
        failed?.let { return it }
        if (request.spec in broken) return ModelTestResult.Failed("It crashed", crashed = true)
        val threads = if (request.threads == 2) 0.5 else if (request.threads != null) 2.0 else 1.0
        val ms = (slowness * threads * when (request.spec) {
            ModelRegistry.chatModel -> 1_000
            ModelRegistry.compactChatModel -> 300
            ModelRegistry.whisperSmall -> 600
            ModelRegistry.whisperBase -> 200
            ModelRegistry.kokoro -> 5_000
            ModelRegistry.supertonic -> 830
            ModelRegistry.pocketTts -> 660
            else -> 900
        }).toLong()
        return ModelTestResult.Measured(ModelMetrics(
            waitMs = ms, worstWaitMs = ms, totalMs = ms * 3, realTimeFactor = ms / 3_000.0, tokensPerSecond = 20_000.0 / ms,
            wordErrorRate = 0.05, spokenInFull = true, tasksCorrect = 11, tasksTotal = 13,
        ))
    }
}
