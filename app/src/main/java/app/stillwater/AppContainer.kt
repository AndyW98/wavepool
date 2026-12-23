package app.stillwater

import app.stillwater.ai.speech.hasMicrophonePermission
import android.content.Context
import android.content.Intent
import android.net.Uri
import app.stillwater.ai.AiClient
import app.stillwater.ai.AiDataWiper
import app.stillwater.ai.AiSettings
import app.stillwater.ai.actions.OpenLibraryFileAction
import app.stillwater.ai.optimize.toolTestSpecs
import app.stillwater.ai.plugins.AssistantPlugins
import app.stillwater.ai.workspace.AiWorkspace
import app.stillwater.ai.workspace.SandboxHttp
import app.stillwater.ai.workspace.WebViewPythonRunner
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import app.stillwater.ai.agent.AiAgent
import app.stillwater.ai.agent.AiApprovals
import app.stillwater.ai.browser.AndroidWebProfiles
import app.stillwater.ai.browser.BrowserAction
import app.stillwater.ai.browser.BrowserActions
import app.stillwater.ai.browser.BrowserSession
import app.stillwater.ai.browser.WebViewBrowserPage
import app.stillwater.ai.keys.AiKeyStore
import app.stillwater.ai.keys.TinkAiKeyStore
import app.stillwater.core.model.FileKind
import app.stillwater.core.model.Origin
import app.stillwater.data.db.StillwaterDatabase
import app.stillwater.data.local.LocalLibrary
import app.stillwater.data.local.RoomIngestIndex
import app.stillwater.data.local.WorkManagerIngestScheduler
import app.stillwater.ingest.ContentUriAcquirer
import app.stillwater.ingest.HttpLinkAcquirer
import app.stillwater.ingest.IngestPipeline
import app.stillwater.peer.Allowlist
import app.stillwater.peer.InstallIdentity
import app.stillwater.peer.PeerManager
import app.stillwater.peer.PeerNetworking
import app.stillwater.peer.PeerSourceFactory
import app.stillwater.peer.discovery.NsdPeerDiscovery
import app.stillwater.peer.protocol.PeerInfoDto
import app.stillwater.peer.protocol.PeerProtocol
import app.stillwater.peer.server.LibraryServer
import app.stillwater.peer.server.LocalServedLibrary
import app.stillwater.source.LocalLibrarySource
import app.stillwater.source.RemotePeerSource
import app.stillwater.source.SourceRegistry
import app.stillwater.storage.LibraryStorage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.util.concurrent.TimeUnit

/** Manual dependency graph. One instance per process, owned by [StillwaterApp]. */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val aiSettings = AiSettings(appContext)

    val db: StillwaterDatabase = StillwaterDatabase.create(appContext) {
        // #136: if migration 27 → 28 has to create Default to bind old chats, it gets what ensureDefault would give it.
        app.stillwater.ai.sandbox.Sandboxes.seedDefault(
            pythonEnabled = aiSettings.legacyPythonSandbox, pythonNetwork = aiSettings.legacySandboxNetwork,
        )
    }
    val versionDao = db.versions()

    val playback = app.stillwater.playback.PlaybackStore(db.playback())
    val aiKeyStore: AiKeyStore = TinkAiKeyStore(appContext)

    val downloadSettings = app.stillwater.downloads.DownloadSettings(appContext)
    val downloadGate = app.stillwater.downloads.DownloadGate { downloadSettings.value.value.maxConcurrent }

    val themeStore = app.stillwater.ui.theme.ThemeStore(appContext)
    val debugSettings = app.stillwater.debug.DebugSettings(appContext)
    val settingsPrefs = app.stillwater.ui.settings.SettingsPrefs(appContext)
    val noteSettings = app.stillwater.ui.note.NoteSettings(appContext)
    val viewPrefs = app.stillwater.ui.library.ViewPrefs(appContext)
    val playerPrefs = app.stillwater.playback.PlaybackPrefs(appContext)
    val appLock = app.stillwater.lock.AppLock(appContext)

    /** App-specific external storage (no permission needed); falls back to internal. */
    val libraryRoot: File = appContext.getExternalFilesDir(null) ?: appContext.filesDir
    val storage = LibraryStorage(libraryRoot, app.stillwater.backup.ZipBackupSource.stagingDir(appContext))

    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    val aiClient = AiClient(aiSettings, http, aiKeyStore, ::localChatProvider)
    val aiExportAuthority = "${appContext.packageName}.chat-exports"
    val aiExportDirectory = File(appContext.cacheDir, "ai-exports")
    internal val sandboxFileGrants = app.stillwater.ai.sandbox.SandboxFileGrants(
        appContext.getSharedPreferences("sandbox_file_grants", Context.MODE_PRIVATE),
    )
    /** Assistant sandboxes: rows in `ai_sandboxes`, folders under `filesDir/sandboxes/`. */
    val sandboxes: app.stillwater.ai.sandbox.Sandboxes = app.stillwater.ai.sandbox.Sandboxes(
        dao = db.sandboxes(),
        root = File(appContext.filesDir, "sandboxes"),
        legacyWorkspace = appContext.getSharedPreferences("assistant_workspace", Context.MODE_PRIVATE),
        defaultSettings = {
            app.stillwater.ai.sandbox.Sandboxes.seedDefault(
                pythonEnabled = aiSettings.legacyPythonSandbox, pythonNetwork = aiSettings.legacySandboxNetwork,
            )
        },
        // #25: its browser profile goes with it. Profiles are main-thread only; one still in use is swept later.
        onDeleted = { sandbox ->
            sandboxFileGrants.clearSandbox(sandbox.id)
            terminals.closeSandbox(sandbox.id) // #105: its shells end before the folder is gone
            withContext(Dispatchers.Main) { runCatching { browserSession.forget(sandbox.id) } }
        },
    )
    /**
     * #105: the owner's own terminal shells, one per sandbox and chat. Deliberately separate from the assistant's
     * harnesses, tools and approvals: nothing in `AiAgent` or the action registry can reach it. Turning AI off
     * closes them.
     */
    val terminals: app.stillwater.ai.terminal.Terminals by lazy {
        app.stillwater.ai.terminal.Terminals(
            backend = app.stillwater.ai.terminal.LocalShellTerminalBackend(
                folderOf = sandboxes::folderForChat,
                scope = appScope,
            ),
            folderOf = sandboxes::folderForChat,
            nameOf = { id ->
                if (id == app.stillwater.ai.sandbox.Sandboxes.DEFAULT_ID) sandboxes.ensureDefault().name
                else sandboxes.get(id)?.name
            },
            // #153: Termux and paired computers get a PTY from their OpenCode server, in the sandbox's folder there.
            hostBackend = app.stillwater.ai.terminal.HostShellTerminalBackend(
                hostOf = executionHosts::openCodeHost,
                scope = appScope,
                startTermux = { id -> termux.restart(id, onlyIfDown = true) },
            ),
            hostOf = { hostId, sandboxId ->
                executionHosts.openCodeHost(hostId)?.let { host ->
                    app.stillwater.ai.terminal.TerminalHost(
                        kind = host.kind, name = host.displayName, folder = host.workingDirFor(sandboxId),
                        connection = app.stillwater.ai.terminal.HostShellConnection.describe(host),
                    )
                }
            },
        ).also { terminals -> aiSettings.onDisabled { terminals.closeAll() } }
    }
    /** Each sandbox's activity log (#20); records nothing while AI is off. */
    val sandboxActivity = app.stillwater.ai.sandbox.SandboxActivityLog(db.sandboxActivity(), enabled = { aiSettings.enabled.value })
    /** #164: Git where a sandbox's files are when it runs on Termux or a paired computer. */
    private val hostGit = app.stillwater.ai.harness.opencode.HostGit(hostOf = { id ->
        // Nothing is asked of a host while AI is off.
        if (aiSettings.enabled.value) executionHosts.openCodeHost(id) else null
    })

    /** The host folder and Git of [chatId] (its own Runs on, else [sandboxId]'s); null when it runs on this phone. */
    suspend fun hostGitPlace(
        chatId: String?, sandboxId: String?, maxOutputChars: Int = 256 * 1024,
    ): app.stillwater.ai.worktree.GitPlaceLookup? {
        val target = sandboxes.executionTargetForChat(sandboxId) ?: return null
        val chat = chatId?.let { db.ai().getChat(it) }
        val hostId = (chat?.let(target::withThreadOverrides) ?: target).hostId
        if (hostId == app.stillwater.ai.agent.ExecutionTarget.BUILT_IN.hostId) return null
        return hostGit.place(hostId, sandboxId ?: app.stillwater.ai.sandbox.Sandboxes.DEFAULT_ID, maxOutputChars)
    }

    /**
     * #84: Git worktrees for parallel chat tasks. Worktrees live under `<sandbox>/.worktrees/<chatId>`; git runs
     * where the sandbox's files are: on this device (which may not have git; then worktrees are unavailable) or on the
     * sandbox's host (#164). Not a security boundary.
     */
    val worktrees: app.stillwater.ai.worktree.Worktrees = app.stillwater.ai.worktree.Worktrees(
        dao = db.worktrees(),
        git = app.stillwater.ai.worktree.ProcessGitRunner(),
        sandboxFolder = { sandboxId -> sandboxes.folderForChat(sandboxId) },
        hostPlace = { hostId, sandboxId -> hostGit.place(hostId, sandboxId) },
        onHostFolderChanged = { chatId -> db.harness().forgetSession(chatId) },
    )
    /**
     * #104: read-only changed-files and per-file diffs for the sandbox folder or the chat's active worktree, on this
     * phone or on the chat's host (#164).
     * Uses the same Git port as worktrees with a slightly larger output cap so an oversized diff becomes a
     * "too large" fallback rather than being cut off mid-hunk.
     */
    val diffs: app.stillwater.ai.diff.Diffs = app.stillwater.ai.diff.Diffs(
        git = app.stillwater.ai.worktree.ProcessGitRunner(
            maxOutputChars = app.stillwater.ai.diff.DiffParser.MAX_DIFF_CHARS + 32 * 1024,
        ),
        worktrees = worktrees,
        sandboxFolder = sandboxes::folderForChat,
        hostPlace = { chatId, sandboxId ->
            hostGitPlace(chatId, sandboxId, app.stillwater.ai.diff.DiffParser.MAX_DIFF_CHARS + 32 * 1024)
        },
    )
    /** One lock per sandbox folder, taken by the assistant's file tools and the file manager's Sandboxes view. */
    internal val sandboxLocks = app.stillwater.ai.workspace.SandboxLocks()
    internal val aiWorkspace = AiWorkspace(WebViewPythonRunner(appContext, aiSettings), SandboxHttp()::request, sandboxLocks)
    internal val assistantPlugins = AssistantPlugins(appContext)
    val aiDataWiper = AiDataWiper(db.ai(), aiKeyStore, aiClient, beforeWipe = {
        if (!sandboxFileGrants.clear()) throw java.io.IOException("Couldn't remove saved file access. Try deleting AI data again.")
        deviceOptimizer.deleteAll()
    }) { deleteLocalAiData() }

    /** The on-device part of "Delete all AI data" (the wiper deletes the database rows and keys). */
    internal fun deleteLocalAiData() {
        terminals.closeAll() // #105: end the owner's shells before their sandbox folders go
        aiExportDirectory.deleteRecursively()
        sandboxes.deleteAllFiles()
        assistantPlugins.clear()
        aiSettings.forgetLegacySandboxSwitches()
        aiSettings.setLastSandboxId(null)
        elevenLabsKey.clear()
        // #25: every sandbox's browser sign-ins. Default comes back under a new profile name in any case.
        appScope.launch(Dispatchers.Main) { runCatching { browserSession.forgetAll() } }
        partIsolation.cancelAll()
        transcription.cancelAll()
        modelStore.deleteAll()
        instrumentHistory.clear()
    }

    /** Temporary copies of peers' PDFs for the reader (cache, never the library). */
    val peerViewCache = app.stillwater.source.PeerViewCache(File(appContext.cacheDir, "peer-view"), http)

    /** One prober per file kind; the pipeline picks by the acquired file's kind. */
    private val probers: Map<FileKind, app.stillwater.ingest.FileProber> = mapOf(
        FileKind.VIDEO to app.stillwater.ingest.VideoProber(appContext, storage),
        FileKind.PDF to app.stillwater.ingest.PdfProber(appContext, storage, app.stillwater.ingest.AndroidPdfPages()),
        FileKind.MARKDOWN to app.stillwater.ingest.TextProber(),
        FileKind.OTHER to app.stillwater.ingest.OtherProber(appContext, storage),
    )

    /** yt-dlp, for pasted links to video sites (MeTube-style). */
    val ytDlp = app.stillwater.extract.YtDlpLinkExtractor(appContext)

    /** Pages, and files found on them, are asked for as this phone's browser would. */
    private val webUserAgent by lazy { runCatching { android.webkit.WebSettings.getDefaultUserAgent(appContext) }.getOrNull() }
    private val web = app.stillwater.ingest.WebRequests { webUserAgent }

    /** yt-dlp first; pages it finds nothing on are scanned for videos, streams, embeds and images. Overridable so tests can swap in a fake. */
    var linkExtractor: app.stillwater.extract.LinkExtractor = app.stillwater.ingest.PageScanningExtractor(
        ytDlp, http, web = web, loader = app.stillwater.ingest.WebViewPageLoader(appContext),
    )

    val pipeline = IngestPipeline(
        index = RoomIngestIndex(db),
        storage = storage,
        acquirers = mapOf(
            Origin.REMOTE_LINK to app.stillwater.ingest.SmartLinkAcquirer(
                http = HttpLinkAcquirer(http, storage, web = web),
                extractor = linkExtractor,
                client = http,
                storage = storage,
                web = web,
            ),
            Origin.LOCAL_FILE to ContentUriAcquirer(appContext.contentResolver, storage) { uri ->
                // Copy finished: drop the read grant unless another row still references this file.
                if (db.localFiles().countWithLocation(uri) == 0) releaseGrant(uri)
            },
        ),
        probers = probers,
        subtitleLangs = {
            if (downloadSettings.value.value.subtitles) app.stillwater.extract.SubtitleFiles.preferredLanguages() else emptyList()
        },
    )

    val localLibrary = LocalLibrary(
        db = db,
        storage = storage,
        pipeline = pipeline,
        scheduler = WorkManagerIngestScheduler(appContext) { downloadSettings.value.value.wifiOnly },
        probers = probers,
        releaseReference = ::releaseGrant,
        onVideoDeleted = { playback.forget(app.stillwater.playback.PlaybackKeys.local(it)) },
    )

    /** Overridable so tests can swap in fakes. */
    var audioCodec: app.stillwater.audio.AudioCodec = app.stillwater.audio.AndroidAudioCodec(appContext.contentResolver)
    var partSeparator: () -> app.stillwater.isolation.PartSeparator = ::modelPartSeparator

    /** On-device AI models (`filesDir/models/`), one per use case; setting up runs in [app.stillwater.ai.models.ModelSetupWorker]. */
    val modelStore = app.stillwater.ai.models.ModelStore(
        root = File(appContext.filesDir, "models"),
        prefs = appContext.getSharedPreferences("models", Context.MODE_PRIVATE),
        jobs = app.stillwater.ai.models.WorkManagerModelSetupJobs(appContext),
        chatDefault = app.stillwater.ai.models.ModelRegistry.chatForMemory(app.stillwater.ai.provider.modelMemory(appContext).totalMem),
        openUri = { uri -> appContext.contentResolver.openInputStream(Uri.parse(uri)) },
    ).also { store -> aiSettings.onDisabled { store.cancelAllSetups() } }

    /** The thread count the optimizer found best here, else the engines' usual one. */
    private fun threads(useCase: app.stillwater.ai.models.UseCase): Int =
        modelStore.threads(useCase) ?: app.stillwater.ai.speech.WhisperEngine.defaultThreads()

    /** Looks up a public Hugging Face repo's files when the owner asks (Settings → AI → Customise models). */
    val huggingFaceModels = app.stillwater.ai.models.HuggingFaceModels(http)

    val modelSetup = app.stillwater.ai.models.ModelSetup(
        http,
        preparers = mapOf(
            app.stillwater.ai.models.ModelPreparation.BS_ROFORMER_CHECKPOINT to app.stillwater.isolation.CheckpointConverter.preparer,
            app.stillwater.ai.models.ModelPreparation.SHERPA_ARCHIVE to app.stillwater.ai.models.SherpaArchive.preparer,
            app.stillwater.ai.models.ModelPreparation.SHERPA_VOICE to app.stillwater.ai.models.SherpaVoiceArchive.preparer,
        ),
    )

    /**
     * Who is using an on-device model now (#95): voice before the chat model before background jobs. Voice work runs on
     * raised-priority threads; background jobs step aside while voice or the chat model is busy.
     */
    val onDeviceScheduler by lazy {
        app.stillwater.ai.models.OnDeviceScheduler(
            app.stillwater.ai.models.OnDeviceScheduler.voiceThreads(android.os.Process::setThreadPriority),
        )
    }

    /** The on-device chat model, kept loaded between replies; freed when the chat closes or AI turns off. */
    internal val localChatModel = app.stillwater.ai.provider.LocalChatModel(
        create = { file -> app.stillwater.ai.provider.LlamaEngine.create(file, threads(app.stillwater.ai.models.UseCase.CHAT_ON_DEVICE)) },
        checkMemory = { file ->
            // A voice kept loaded after reading (#169) is given up before the chat model is refused.
            app.stillwater.ai.provider.ensureMemoryAfterFreeing(free = { localReadAloud.releaseNow() }) {
                app.stillwater.ai.provider.ensureLocalModelMemory(app.stillwater.ai.provider.modelMemory(appContext), file.length())
            }
        },
        scope = appScope,
        scheduler = onDeviceScheduler,
    ).also { model -> aiSettings.onDisabled { model.releaseNow() } }

    /** Summaries the on-device model wrote of long chats' older messages (#23); in memory only, cleared when AI turns off. */
    internal val localChatSummaries = app.stillwater.ai.provider.LocalSummaryCache()
        .also { cache -> aiSettings.onDisabled { cache.clear() } }

    private fun localChatProvider(): app.stillwater.ai.provider.AiProvider {
        val useCase = app.stillwater.ai.models.UseCase.CHAT_ON_DEVICE
        return app.stillwater.ai.provider.LocalModelProvider(
            modelName = { modelStore.defaultSpec(useCase).name },
            modelFile = {
                modelStore.readyFile(useCase)
                    ?: throw app.stillwater.ai.models.ModelNotReadyException(app.stillwater.ai.models.setUpFirstMessage(useCase))
            },
            model = localChatModel,
            summaries = localChatSummaries,
        )
    }

    /** The real separator once "Isolate a part" is set up; otherwise a [app.stillwater.ai.models.ModelNotReadyException]. */
    fun modelPartSeparator(): app.stillwater.isolation.PartSeparator {
        val file = modelStore.readyFile(app.stillwater.ai.models.UseCase.ISOLATE_PART)
            ?: throw app.stillwater.ai.models.ModelNotReadyException(app.stillwater.isolation.SET_UP_ISOLATE_PART)
        return app.stillwater.isolation.GgufStemSeparator(file, threads(app.stillwater.ai.models.UseCase.ISOLATE_PART))
    }

    /**
     * whisper.cpp with a use case's ready model (a [app.stillwater.ai.models.ModelNotReadyException] when it has
     * none). Overridable so tests can swap in a fake engine.
     */
    var speechEngines = app.stillwater.ai.speech.SpeechEngines { useCase ->
        val file = modelStore.readyFile(useCase)
            ?: throw app.stillwater.ai.models.ModelNotReadyException(app.stillwater.ai.models.setUpFirstMessage(useCase))
        app.stillwater.ai.speech.WhisperEngine.open(file, threads(useCase))
    }

    /**
     * Every speech recognition backend behind one interface (#72): Android's services, whisper.cpp and sherpa-onnx
     * streaming. The speech benchmark (debug builds) compares them; voice mode will pick one by its id.
     */
    val asrBackends: List<app.stillwater.ai.speech.asr.SpeechRecognitionBackend> by lazy {
        val liveSpeech = app.stillwater.ai.models.UseCase.LIVE_SPEECH
        listOf(
            app.stillwater.ai.speech.asr.AndroidSpeechBackend(appContext, onDevice = false),
            app.stillwater.ai.speech.asr.AndroidSpeechBackend(appContext, onDevice = true),
            app.stillwater.ai.speech.asr.WhisperBackend(
                { speechEngines.open(it) },
                ready = { modelStore.readyFile(app.stillwater.ai.models.UseCase.SPEAK_TO_ASSISTANT) != null },
            ),
            app.stillwater.ai.speech.asr.SherpaStreamingBackend(
                decoders = {
                    if (!aiSettings.enabled.value) throw app.stillwater.ai.provider.AiProviderException("AI is off.")
                    val file = modelStore.readyFile(liveSpeech)
                        ?: throw app.stillwater.ai.models.ModelNotReadyException(app.stillwater.ai.models.setUpFirstMessage(liveSpeech))
                    app.stillwater.ai.speech.asr.SherpaOnnxDecoder.open(checkNotNull(file.parentFile))
                },
                ready = { modelStore.readyFile(liveSpeech) != null },
                setUpHint = app.stillwater.ai.models.setUpFirstMessage(liveSpeech),
                scheduler = onDeviceScheduler,
            ),
        )
    }

    /** Microphone and playback levels shared by chat speech and on-device playback (the voice waveform). */
    val speechLevels = app.stillwater.ai.speech.SpeechLevels()

    private fun voiceFile(useCase: app.stillwater.ai.models.UseCase): java.io.File {
        if (!aiSettings.enabled.value) throw app.stillwater.ai.provider.AiProviderException("AI is off.")
        return modelStore.readyFile(useCase)
            ?: throw app.stillwater.ai.models.ModelNotReadyException(app.stillwater.ai.models.setUpFirstMessage(useCase))
    }

    /** Reads aloud on this device; the voice stays loaded for a minute after a read (#169). */
    internal val localReadAloud = app.stillwater.ai.speech.OnDeviceReadAloud(play = { audio ->
        app.stillwater.ai.speech.playSpeechPcm(audio, speechLevels::output)
    }, open = { useCase ->
        val file = voiceFile(useCase)
        if (useCase == app.stillwater.ai.models.UseCase.READ_ALOUD) app.stillwater.ai.speech.KokoroEngine.open(file, threads(useCase))
        else app.stillwater.ai.speech.SherpaVoiceEngine.open(useCase, checkNotNull(file.parentFile), threads(useCase))
    }, scheduler = onDeviceScheduler, files = { useCase ->
        val file = voiceFile(useCase)
        "${file.absolutePath}:${file.length()}:${file.lastModified()}"
    }, scope = appScope).also { read ->
        aiSettings.onDisabled {
            read.stopCurrent()
            read.releaseNow()
        }
        modelStore.onFilesChanging { useCase -> read.releaseNow(useCase) }
    }
    /** The owner's ElevenLabs key for cloud voices (#103); wiped with the other AI keys. */
    internal val elevenLabsKey = app.stillwater.ai.speech.ElevenLabsKey(appContext, aiKeyStore)
    internal val elevenLabs = app.stillwater.ai.speech.ElevenLabsTtsProvider(
        http, elevenLabsKey, enabled = { aiSettings.enabled.value },
        play = { audio ->
            val onLevel: ((Float) -> Unit)? = if (appContext.hasMicrophonePermission()) speechLevels::output else null
            app.stillwater.ai.speech.playSpeech(audio, onLevel)
        },
    )
    val aiSpeech = app.stillwater.ai.speech.AiSpeech(
        appContext, http, aiKeyStore, app.stillwater.ai.speech.OnDeviceSpeech(onDeviceScheduler) { speechEngines.open(it) },
        readOnDevice = localReadAloud, levels = speechLevels, extraTts = listOf(elevenLabs),
    )
    /** The voice call under way (#93): it outlives the chat screen; turning AI off hangs it up. */
    val voiceCalls = app.stillwater.ai.speech.VoiceCalls(CoroutineScope(appScope.coroutineContext + Dispatchers.Main))
        .also { calls -> aiSettings.onDisabled { appScope.launch(Dispatchers.Main) { calls.end() } } }
    /** Live assistant tasks across chats (#93), for the shell's strip. */
    val assistantStatus = app.stillwater.ai.agent.AssistantStatus()
    // Chat screens share these sessions and access them on Main.
    internal val chatSessions = mutableMapOf<String, app.stillwater.ai.agent.ChatSession>()
    internal val chatSessionScope = CoroutineScope(appScope.coroutineContext + Dispatchers.Main.immediate)

    val instrumentHistory = app.stillwater.isolation.InstrumentHistory(appContext)

    val partIsolation = app.stillwater.isolation.PartIsolationScheduler(appContext)
        .also { scheduler -> aiSettings.onDisabled { scheduler.cancelAll() } }

    /** "Transcribe recording" jobs; turning AI off cancels them. */
    val transcription = app.stillwater.ai.speech.TranscriptionScheduler(appContext)
        .also { scheduler -> aiSettings.onDisabled { scheduler.cancelAll() } }

    /** Listens to the microphone without saving, so levels can be checked before a take. */
    val soundCheck = app.stillwater.recording.SoundCheck(app.stillwater.recording.AudioRecordLevelInputs(appContext), appScope)

    /** Takes being recorded live here (not in the backed-up library) so the next launch can rescue them after a crash. */
    private val takeStore = app.stillwater.recording.TakeStore(java.io.File(appContext.noBackupFilesDir, "recordings-in-progress"))

    /** Free space and battery, read before a take to warn when a long one might not fit. */
    val deviceStatus: app.stillwater.recording.DeviceStatusSource =
        app.stillwater.recording.AndroidDeviceStatus(appContext, appContext.noBackupFilesDir)

    val recordingPrefs = app.stillwater.recording.RecordingPrefs(appContext)
    val inputDevices: app.stillwater.recording.InputDevices = app.stillwater.recording.AndroidInputDevices(appContext)

    val takeRecorder = app.stillwater.recording.TakeRecorder(
        app.stillwater.recording.MediaRecorderRecorder(appContext), localLibrary, storage, appScope,
        takeStore, app.stillwater.recording.AndroidAudioFinalizer(),
        soundCheck = soundCheck,
        choice = { recordingPrefs.value.value },
        devices = inputDevices,
        unprocessedSupported = { app.stillwater.recording.unprocessedSupported(appContext) },
    )

    /** True while the microphone records; part isolation steps aside meanwhile. Overridable for tests. */
    var recordingInProgress: () -> kotlinx.coroutines.flow.Flow<Boolean> = { takeRecorder.state.map { it != null } }

    /**
     * True while background model jobs (transcription, part isolation) must step aside: the microphone records, or
     * voice or the on-device chat model is using a model ([onDeviceScheduler], #95).
     */
    fun backgroundJobsMustWait(): kotlinx.coroutines.flow.Flow<Boolean> =
        onDeviceScheduler.mustYield(app.stillwater.ai.models.JobPriority.BACKGROUND, recordingInProgress())

    /** #172: tests models for the optimizer in a process of their own. */
    val modelTester: app.stillwater.ai.optimize.ModelTester = app.stillwater.ai.optimize.ProcessModelTester(
        app.stillwater.ai.optimize.BoundTestProcess(appContext), app.stillwater.ai.optimize.HeatGate.android(appContext),
        enabled = aiSettings.enabled, busy = backgroundJobsMustWait(),
        freeModels = {
            withContext(Dispatchers.IO) { localReadAloud.releaseNow() }
            localChatModel.releaseAndWait()
        },
        tools = { aiActions.actions.toolTestSpecs() },
    )

    /** Finds and sets up the best models for this device (#173). [deviceOptimizer] is for its background job. */
    val optimizer: app.stillwater.ai.optimize.Optimizer get() = deviceOptimizer
    internal val deviceOptimizer = app.stillwater.ai.optimize.DeviceOptimizer(
        dir = File(appContext.noBackupFilesDir, "optimizer"),
        store = modelStore, settings = aiSettings, dao = db.ai(), tester = modelTester,
        device = app.stillwater.ai.optimize.AndroidOptimizerDevice(appContext),
        jobs = app.stillwater.ai.optimize.WorkManagerOptimizerJobs(appContext),
        scope = appScope,
        fetch = { spec, report -> modelStore.fetchCandidate(spec, modelSetup, report) },
        busy = ::backgroundJobsMustWait,
        freeModels = { localChatModel.releaseNow(); localReadAloud.releaseNow() },
    ).also { optimizer -> aiSettings.onDisabled { optimizer.onAiOff() } }

    /** Name this install advertises to peers and shows for "This device". */
    val deviceName: String =
        android.provider.Settings.Global.getString(appContext.contentResolver, android.provider.Settings.Global.DEVICE_NAME)
            ?.takeIf { it.isNotBlank() } ?: android.os.Build.MODEL

    /** Authority of the FileProvider that hands library files to other apps (see res/xml/file_paths.xml). */
    val fileProviderAuthority = "${appContext.packageName}.files"

    val inkStore = app.stillwater.versions.AndroidInkStore()

    val peerVersions = app.stillwater.versions.PeerVersions(versionDao, storage, { sources }, inkStore)

    /** Versions of this device's files (PDF ink layers over the untouched original). */
    val localVersions = app.stillwater.versions.LocalVersions(
        versionDao, storage, inkStore, hashes = ::contentHash, deviceName = { deviceName }, clock = System::currentTimeMillis, peers = peerVersions,
    )

    /** SHA-256 of a library file's bytes, so the same PDF on another device shares its version tree. */
    private suspend fun contentHash(fileId: String): String? {
        val file = localLibrary.get(fileId) ?: return null
        val (path, uri) = localLibrary.mediaFileOrUri(file)
        val stream = path?.inputStream() ?: uri?.let { appContext.contentResolver.openInputStream(Uri.parse(it)) } ?: return null
        return stream.use { app.stillwater.versions.ContentHash.sha256(it) }
    }

    val sources: SourceRegistry = SourceRegistry(
        LocalLibrarySource(
            localLibrary, playback,
            sharedUri = { file -> androidx.core.content.FileProvider.getUriForFile(appContext, fileProviderAuthority, file).toString() },
            versionCounts = localVersions.counts(),
        ),
    ) { deviceName }

    val aiOpenFiles = OpenLibraryFileAction { id, title ->
        val localSource = checkNotNull(sources.source(app.stillwater.source.SourceId.ThisDevice))
        if (id != null) listOfNotNull(localSource.file(id).first()?.card)
        else localSource.files(app.stillwater.data.local.FolderFilter.All, title.orEmpty()).first()
            .filter { it.title.equals(title, ignoreCase = true) }
    }
    /** The assistant's browser; one WebView profile per sandbox (#25). Main thread only. */
    val browserSession = BrowserSession(
        AndroidWebProfiles(),
        pageFactory = { profile -> WebViewBrowserPage(appContext, profile) },
        onDownload = { sandbox, request -> browserDownloads.start(sandbox, request) },
    ).also { session -> aiSettings.onDisabled { appScope.launch(Dispatchers.Main) { session.end() } } }
    private val aiApprovals = AiApprovals(db.ai())
    private val browserActions = BrowserActions(browserSession, aiApprovals::browseTier, aiApprovals::siteAllowsBrowse)

    /** #27: files the browser downloads land in its sandbox's Downloads folder, never the library. */
    internal val browserDownloads: app.stillwater.ai.browser.BrowserDownloads by lazy {
        val networkOf: suspend (String) -> app.stillwater.ai.sandbox.SandboxSwitch =
            { id -> sandboxes.get(id)?.network ?: app.stillwater.ai.sandbox.SandboxSwitch.OFF }
        app.stillwater.ai.browser.BrowserDownloads(
            folderOf = { id -> sandboxes.get(id)?.let(sandboxes::folderOf) },
            network = networkOf,
            gate = { sandbox, host -> browserActions.gate(app.stillwater.ai.browser.BrowserCall(sandbox) { networkOf(sandbox.id) }, host) },
            locks = sandboxLocks,
            fetcher = app.stillwater.ai.browser.OkHttpDownloadFetcher(),
            record = { id, activity -> sandboxActivity.record(id, null, activity) },
            tempDir = File(appContext.cacheDir, "browser-downloads"),
            scope = appScope,
        )
    }

    /** #25: deletes browser profiles of sandboxes that no longer exist (or whose deletion failed). Main thread. */
    suspend fun sweepBrowserProfiles() {
        val live = withContext(Dispatchers.IO) {
            db.sandboxes().all().mapTo(HashSet()) { app.stillwater.ai.browser.BrowserSandbox.profileName(it.id, it.createdAt) }
        }
        withContext(Dispatchers.Main) { browserSession.sweepLeftovers(live) }
    }
    /** Copies between a sandbox and this device's library (#19): the file manager and the assistant's copy tools. */
    internal val sandboxCopy = app.stillwater.ai.workspace.SandboxLibraryCopy(
        localLibrary, storage, sandboxLocks,
        openUri = { uri -> appContext.contentResolver.openInputStream(Uri.parse(uri)) },
    )
    /**
     * #86: phone control: the accessibility service's state, the observation indicator and the kill switch. Turning AI
     * off is the kill switch too: every grant goes Off and the service turns itself off.
     */
    val phoneControl = app.stillwater.ai.phone.PhoneControl(
        sandboxes, aiSettings.enabled, app.stillwater.ai.phone.PhoneControlConnection.connected,
        disableService = app.stillwater.ai.phone.PhoneControlConnection::disable,
    ).also { control -> aiSettings.onDisabled { appScope.launch(Dispatchers.IO) { control.stop() } } }
    private val phoneReadScreen = app.stillwater.ai.phone.PhoneReadScreenAction(
        // #87: each read is remembered (fingerprints only) so an act can tell whether the screen changed since.
        app.stillwater.ai.phone.RememberingPhoneScreen(
            app.stillwater.ai.phone.AccessibilityPhoneScreen(phoneControl::allowed), phoneControl.memory,
        ),
        aiEnabled = { aiSettings.enabled.value },
        observing = { read -> phoneControl.observing(read) },
        ownPackage = appContext.packageName,
    )
    /** #87: the act tools (open, tap, type, scroll, navigate); each asks the owner, sensitive ones every time (#88). */
    private val phoneActTools = app.stillwater.ai.phone.phoneActTools(
        app.stillwater.ai.phone.PhoneActContext(
            app.stillwater.ai.phone.AccessibilityPhoneHands(phoneControl::allowed), phoneControl,
            aiEnabled = { aiSettings.enabled.value }, ownPackage = appContext.packageName,
        ),
    )
    val aiActions = app.stillwater.ai.agent.assistantActionRegistry(
        localLibrary, aiOpenFiles, assistantPlugins, browserActions, aiWorkspace, sandboxCopy, listOf(phoneReadScreen) + phoneActTools,
    )
    /**
     * #74: execution hosts and harness adapters. Holds the built-in Android host and the native Wave Pool harness
     * (the default); Termux (#77), paired remote hosts (#78) and external adapters (#75, #76) register here.
     */
    val harnesses by lazy {
        app.stillwater.ai.harness.HarnessRegistry(
            aiEnabled = { aiClient.enabled },
            androidHost = app.stillwater.ai.harness.AndroidExecutionHost(appVersion),
        )
    }
    /** #78/#77: hosts set up on this device, registered in [harnesses] while they exist. */
    val executionHosts by lazy {
        app.stillwater.ai.harness.ExecutionHosts(
            db.harness(), db.ai(), sandboxes, aiKeyStore, harnesses, http,
            startTermux = { id -> termux.restart(id, onlyIfDown = true) },
        )
    }
    /** #77: Settings → AI → Hosts → Set up Termux, and starting a Termux host's server again. */
    val termux: app.stillwater.ai.harness.termux.TermuxSetup by lazy {
        app.stillwater.ai.harness.termux.TermuxSetup(
            app.stillwater.ai.harness.termux.AndroidTermuxBridge(appContext), executionHosts, http,
        )
    }
    /** #154: Add host → Termux on this phone, the automatic steps after the one-time bootstrap. */
    val termuxOnboarding: app.stillwater.ai.harness.termux.TermuxOnboarding by lazy {
        app.stillwater.ai.harness.termux.TermuxOnboarding(termux, appScope)
    }
    val aiAgent = AiAgent(
        aiActions, aiApprovals,
        currentHost = { sandboxId -> browserSession.activeFor(sandboxId)?.currentHost() },
        isOffered = { it !is BrowserAction || (aiClient.enabled && browserSession.supported()) },
        networkApproved = browserSession::networkApproved,
        approveNetwork = browserSession::approveNetwork,
        fileGrantAllowed = sandboxFileGrants::allows,
        persistFileGrant = sandboxFileGrants::grant,
    )

    /**
     * #26: ends the browser session as soon as its sandbox's Network is switched off. Runs for
     * the app's lifetime, from `StillwaterApp`'s start-up work.
     */
    suspend fun followBrowserNetwork() {
        kotlinx.coroutines.flow.combine(sandboxes.observe(), browserSession.sandbox) { _, active -> active?.id }
            .collect { id ->
                if (id != null) {
                    // The Room list can lag behind a newly created sandbox. Check the current row.
                    val network = sandboxes.get(id)?.network
                    if (network == null || network == app.stillwater.ai.sandbox.SandboxSwitch.OFF) {
                        withContext(Dispatchers.Main) { browserSession.enforceNetwork { it == id } }
                    }
                }
            }
    }

    val subscriptions = app.stillwater.subscriptions.SubscriptionManager(db.subscriptions(), linkExtractor, localLibrary)
    val watchFolders = app.stillwater.watch.WatchFolders(
        db.watchedFolders(), app.stillwater.watch.DocumentTreeLister(appContext), localLibrary,
        baselines = app.stillwater.watch.PrefsPdfBaselines(appContext),
    )

    // ---- peers ----

    val identity = InstallIdentity(appContext)
    private val allowlist = Allowlist()
    private val discovery = NsdPeerDiscovery(appContext, identity.installId, allowlist::contains)

    val peerManager = PeerManager(
        dao = db.peers(),
        allowlist = allowlist,
        discovery = discovery,
        http = http,
        registry = sources,
        sourceFactory = peerSourceFactory(),
        scope = appScope,
        onAllowlistChanged = discovery::refilter,
        onPeerRemoved = { db.remote().forget(it); playback.forgetPeer(it) },
    )

    private val server = LibraryServer(LocalServedLibrary(localLibrary, appContext.contentResolver, identity.installId, versionDao, storage, localVersions::hashFor)) {
        PeerInfoDto(PeerProtocol.VERSION, identity.installId, deviceName)
    }

    val sharingPrefs = app.stillwater.peer.SharingPrefs(appContext)
    val peerNetworking = PeerNetworking(server, discovery, { deviceName }, appScope) {
        app.stillwater.peer.SharingService.running.value
    }

    private fun peerSourceFactory() = PeerSourceFactory { installId, state ->
        RemotePeerSource(installId, state, db.remote(), http, appScope, playback = playback)
    }

    // ---- backup ----

    val backupInfo = app.stillwater.backup.BackupInfo(appContext)

    val appVersion: String =
        runCatching { appContext.packageManager.getPackageInfo(appContext.packageName, 0).versionName }.getOrNull() ?: "?"

    val backupExporter = app.stillwater.backup.BackupExporter(db, storage, appVersion, deviceName) { m ->
        m.copy(subscriptions = db.subscriptions().all().map { app.stillwater.backup.BackupSubscription(it.url, it.title, it.folderId, it.quality) })
    }
    val backupRestorer = app.stillwater.backup.BackupRestorer(db, localLibrary, storage) { m, folderMap ->
        // Restored subscriptions start fresh from "now": already-present videos aren't re-added.
        m.subscriptions.forEach { s ->
            if (db.subscriptions().byUrl(s.url) == null) {
                runCatching {
                    val info = linkExtractor.inspect(s.url) as? app.stillwater.extract.LinkInfo.Playlist
                    if (info != null) subscriptions.subscribe(info.copy(webpageUrl = s.url), s.folderId?.let(folderMap::get), s.quality, addExisting = false)
                }
            }
        }
    }

    /** Plans a restore from [target] against what's already in the library. */
    suspend fun planRestore(target: app.stillwater.backup.BackupTarget, redownload: Boolean): app.stillwater.backup.RestorePlan {
        val manifest = app.stillwater.backup.BackupRestorer.readManifest(target)
        val existing = db.localFiles().allIds().toSet()
        return app.stillwater.backup.RestorePlanner.plan(
            manifest, existing, fileExists = target::exists,
            canRead = { uri ->
                runCatching { appContext.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.close() != null }.getOrDefault(false)
            },
            redownload = redownload,
        )
    }

    private fun releaseGrant(uri: String) {
        runCatching {
            appContext.contentResolver.releasePersistableUriPermission(Uri.parse(uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
