package app.stillwater.ai.optimize

import app.stillwater.ai.AiSettings
import app.stillwater.ai.data.AiDao
import app.stillwater.ai.models.LicenceStatus
import app.stillwater.ai.models.ModelCandidate
import app.stillwater.ai.models.ModelLanguages
import app.stillwater.ai.models.ModelPool
import app.stillwater.ai.models.ModelPreparation
import app.stillwater.ai.models.ModelSetup
import app.stillwater.ai.models.ModelSetupException
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.ModelState
import app.stillwater.ai.models.ModelStore
import app.stillwater.ai.models.OnDeviceJobs
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.formatModelSize
import app.stillwater.ai.models.runUnlessRecording
import app.stillwater.ai.speech.SpeechBackend
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Runs [DeviceOptimizer.run] in the background (WorkManager in the app, a fake in tests). */
internal interface OptimizerJobs {
    /** Queues a run now; one that's queued or running already stays. */
    fun run()

    /** Queues a run for when there's a network it may download on, after the one that asks, or with [replace] instead of it. */
    fun runWhenOnline(wifiOnly: Boolean, replace: Boolean = false)
    fun cancel()
}

/** How a [DeviceOptimizer.run] ended. */
internal enum class RunEnd { DONE, STOPPED, WAITING_FOR_NETWORK, FAILED }

/**
 * Finds the best-quality model of each job that stays within [ComfortLimits] on this device, then switches everything
 * over at once ([SetupSwitch]).
 *
 * The run records what every test measured ([RunRecord]) and works all its decisions out from that. So going on after a
 * stop means running the same code again: it finds the finished tests in the record and starts at the first one missing.
 */
internal class DeviceOptimizer(
    private val dir: File,
    private val store: ModelStore,
    private val settings: AiSettings,
    dao: AiDao,
    private val tester: ModelTester,
    private val device: OptimizerDevice,
    private val jobs: OptimizerJobs,
    private val scope: CoroutineScope,
    /** Downloads a model for a test ([ModelStore.fetchCandidate]). */
    private val fetch: suspend (ModelSpec, (ModelState) -> Unit) -> File,
    /** The person is recording, talking to the assistant or waiting for a reply: no test runs meanwhile. */
    private val busy: () -> Flow<Boolean>,
    /** Lets go of the models the app itself has loaded. */
    private val freeModels: () -> Unit,
    private val pool: (OptimizerJob) -> List<ModelCandidate> = ModelPool::candidates,
    private val oneAtATime: Mutex = OnDeviceJobs.oneAtATime,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val now: () -> Long = System::currentTimeMillis,
    private val step: (String) -> Unit = {},
) : Optimizer {
    private val files = OptimizerFiles(dir)
    private val switch = SetupSwitch(files, store, settings, dao, pool, freeModels, now, step)

    private val _state = MutableStateFlow<OptimizerState>(OptimizerState.Idle())
    override val state: StateFlow<OptimizerState> = _state.asStateFlow()

    /** Start, stop, undo and clearing happen one after another, in the order they were asked for. */
    private val control = Mutex()
    private val running = Mutex()
    private var recovered = false
    @Volatile private var active: Job? = null
    @Volatile private var undoing: Job? = null
    /** The run was ended on purpose, not by Android. */
    @Volatile private var stopping = false

    private val aiOn get() = settings.enabled.value
    private val waitingForNetwork get() = (_state.value as? OptimizerState.Running)?.pause == OptimizerPause.WIFI

    init {
        scope.launch {
            // The network a waiting run may use has changed.
            store.wifiOnly.drop(1).collect { if (waitingForNetwork) jobs.runWhenOnline(it, replace = true) }
        }
    }

    // ---- What the screens and the app ask for ----

    /** After the app starts: completes a switch it was stopped in, and carries on with an unfinished run. */
    suspend fun recover() = control.withLock { recoverLocked() }

    override fun start(accepted: Set<String>) {
        if (!aiOn || _state.value is OptimizerState.Running) return
        stopping = false
        _state.value = OptimizerState.Running(OptimizerStage.CHECKING)
        command {
            recoverLocked()
            onDisk {
                OptimizerJob.entries.flatMap(pool).map { it.spec }.distinct().filter { it.id in accepted }.forEach(store::acceptTerms)
                val old = files.run?.takeUnless(::isStale)
                if (old == null) discardAll()
                files.run = old?.copy(
                    wanted = true, accepted = accepted, begun = emptyMap(),
                    results = old.results.filterValues { results -> results.none { it.notSetUp } },
                ) ?: RunRecord(startedAt = now(), accepted = accepted)
            }
            _state.value = OptimizerState.Running(OptimizerStage.CHECKING)
            jobs.run()
        }
    }

    override fun stop() {
        stopNow()
        command { stopLocked() }
    }

    override fun dismiss() {
        val shown = _state.value
        if (shown !is OptimizerState.Finished && shown !is OptimizerState.Failed) return
        command {
            onDisk { files.last?.takeIf { !it.seen }?.let { files.last = it.copy(seen = true) } }
            if (_state.value == shown) _state.value = idle()
        }
    }

    override suspend fun undo(downloadMissing: Boolean): List<ModelSpec> {
        // In the app's scope: leaving the screen doesn't stop a download or a switch.
        val work = scope.async { control.withLock { undoLocked(downloadMissing) } }
        undoing = work
        return try {
            work.await()
        } catch (_: CancellationException) {
            currentCoroutineContext().ensureActive()
            onDisk { files.last?.undo?.let(switch::missing).orEmpty() } // AI was turned off meanwhile
        }
    }

    /** AI was turned off: stops first, then forgets the unfinished run and its downloads. The last finished run can still be undone. */
    fun onAiOff() {
        stopNow()
        command { clearLocked(everything = false) }
    }

    /** "Delete all AI data": as [onAiOff], and forgets the finished run too. Returns when nothing runs any more. */
    suspend fun deleteAll() {
        stopNow()
        control.withLock { clearLocked(everything = true) }
    }

    override suspend fun plan(): OptimizerPlan = onDisk {
        val kept = OptimizerJob.entries.filter(store::usesCustom)
        val usable = ORDER.filter { it !in kept }.associateWith { job -> offered(job).filter { unusable(it) == null } }
        fun missing(c: ModelCandidate) = store.candidateFile(c.spec) == null
        val downloads = usable.values.flatten().filter(::missing).map { it.spec }.distinct()

        // The most that is on the device at once: every job's model, and while a job is tested its smallest model (for the
        // speed check), the best one so far and the one being downloaded.
        var held = 0L
        var most = 0L
        for (candidates in usable.values) {
            val sizes = candidates.filter(::missing).map { it.spec }
            val smallest = if (candidates.size > 1) sizes.minOfOrNull { it.installedBytes } ?: 0L else 0L
            var best = 0L
            for (spec in sizes) {
                most = maxOf(most, held + smallest + best + ModelSetup.requiredFreeBytes(spec, 0L))
                best = maxOf(best, spec.installedBytes)
            }
            held += best
        }
        OptimizerPlan(
            maxDownloadBytes = downloads.sumOf { it.downloadBytes },
            freeSpaceNeededBytes = most,
            freeSpaceBytes = device.freeSpaceBytes(),
            wifiOnly = store.wifiOnly.value,
            needsAcceptance = usable.values.flatten().filter { it.licenceStatus == LicenceStatus.NEEDS_ACCEPTANCE }.map { it.spec }.distinct(),
            keptCustom = kept,
        )
    }

    // ---- Start, stop, undo ----

    private fun command(block: suspend () -> Unit) {
        // Undispatched, so commands queue for [control] in the order they were given.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            control.withLock {
                try {
                    block()
                } catch (e: IOException) {
                    _state.value = OptimizerState.Failed(e.message ?: "Couldn't save the optimizer's progress")
                }
            }
        }
    }

    private suspend fun <T> onDisk(block: suspend () -> T): T = withContext(io) { block() }

    private fun stopNow() {
        stopping = true
        jobs.cancel()
        active?.cancel()
        undoing?.cancel()
    }

    private suspend fun stopLocked() {
        active?.cancelAndJoin()
        val record = onDisk { files.run }
        if (record != null) onDisk { files.run = record.copy(wanted = false) }
        if (_state.value is OptimizerState.Running) _state.value = idle()
    }

    private suspend fun clearLocked(everything: Boolean) {
        active?.cancelAndJoin()
        recoverLocked() // never leaves a switch half done
        onDisk {
            discardAll()
            files.run = null
            if (everything) dir.deleteRecursively()
        }
        if (everything || _state.value !is OptimizerState.Finished) _state.value = idle()
    }

    private suspend fun recoverLocked() {
        if (recovered) return
        val journal = onDisk { files.journal }
        if (journal != null) {
            try {
                withContext(NonCancellable + io) { switch.carryOut(journal) }
            } catch (e: IOException) {
                onDisk { files.run?.let { files.run = it.copy(wanted = false) } }
                _state.value = OptimizerState.Failed(e.message.orEmpty())
                recovered = onDisk { files.journal } == null
                return
            }
        }
        val record = onDisk { files.run }
        val last = onDisk { files.last }
        recovered = true
        when {
            record?.wanted == true && aiOn -> {
                val pause = if (device.canDownload(store.wifiOnly.value)) OptimizerPause.APP_CLOSED else OptimizerPause.WIFI
                if (_state.value !is OptimizerState.Running) _state.value = OptimizerState.Running(OptimizerStage.CHECKING, pause = pause)
                jobs.run()
            }
            else -> {
                if (record != null && (record.wanted || isStale(record))) onDisk { discardAll(); files.run = null }
                _state.value = if (last != null && !last.seen) OptimizerState.Finished(last.summary()) else idle()
            }
        }
    }

    private suspend fun undoLocked(downloadMissing: Boolean): List<ModelSpec> {
        recoverLocked()
        val undo = onDisk { files.last?.undo } ?: return emptyList()
        if (active != null || onDisk { files.run?.wanted } == true) {
            stopping = true
            jobs.cancel()
            stopLocked()
        }
        val missing = onDisk { switch.missing(undo) }
        if (missing.isNotEmpty() && !(downloadMissing && aiOn)) return missing
        try {
            missing.forEach { downloadWhileAllowed(it) {} }
        } catch (_: WaitForNetwork) {
            return onDisk { switch.missing(undo) }
        } catch (_: IOException) {
            return onDisk { switch.missing(undo) }
        }
        currentCoroutineContext().ensureActive()
        try {
            withContext(NonCancellable + io) {
                val journal = switch.planUndo(undo)
                files.journal = journal
                step("journal")
                switch.carryOut(journal)
            }
            _state.value = idle()
        } catch (e: IOException) {
            recovered = onDisk { files.journal } == null
            _state.value = OptimizerState.Failed(e.message.orEmpty())
        }
        return emptyList()
    }

    private suspend fun idle(): OptimizerState.Idle {
        val last = onDisk { files.last } ?: return OptimizerState.Idle()
        return OptimizerState.Idle(last.summary(), betterModels = (offeredIds() - last.known).isNotEmpty())
    }

    private fun isStale(record: RunRecord) = now() - record.startedAt > KEEP_STOPPED_MS

    /** Deletes the downloads of models under test. */
    private fun discardAll() = OptimizerJob.entries.flatMap(pool).forEach { store.discardCandidate(it.spec) }

    // ---- The run ----

    /** One go at the run, called by the background job. It ends early to wait for a network; the job for that is queued then. */
    suspend fun run(): RunEnd {
        control.withLock { recoverLocked() }
        return running.withLock {
            supervisorScope {
                val work = async(start = CoroutineStart.LAZY) { Run().execute() }
                active = work
                try {
                    work.await()
                } catch (e: CancellationException) {
                    // Android stopped the job (it may only run for so long); it starts it again later.
                    if (!stopping) pause(OptimizerPause.APP_CLOSED)
                    currentCoroutineContext().ensureActive()
                    RunEnd.STOPPED
                } catch (_: WaitForNetwork) {
                    pause(OptimizerPause.WIFI)
                    jobs.runWhenOnline(store.wifiOnly.value)
                    RunEnd.WAITING_FOR_NETWORK
                } catch (e: Exception) { // whatever it was, the screen mustn't be left showing a run
                    withContext(NonCancellable + io) { runCatching { files.run?.let { files.run = it.copy(wanted = false) } } }
                    _state.value = OptimizerState.Failed(e.message ?: "Something went wrong. Your setup is as it was.")
                    RunEnd.FAILED
                } finally {
                    active = null
                }
            }
        }
    }

    private fun pause(why: OptimizerPause?) {
        (_state.value as? OptimizerState.Running)?.let { _state.value = it.copy(pause = why, remainingMs = if (why == null) it.remainingMs else null) }
    }

    /** What's worth testing or explaining; left-out models aren't mentioned at all. */
    private fun offered(job: OptimizerJob) = pool(job).filter { it.licenceStatus != LicenceStatus.LEFT_OUT }

    private fun offeredIds() = OptimizerJob.entries.flatMap(::offered).mapTo(mutableSetOf()) { it.spec.id }

    /** Why this device or person can never use [c], or null. */
    private fun unusable(c: ModelCandidate): String? {
        val job = OptimizerJob.entries.first { c in pool(it) }
        return when {
            !device.supports(job) -> "This device's processor can't run it"
            c.languages == ModelLanguages.ENGLISH && device.language() != "en" -> "It only speaks English"
            device.totalMemoryBytes < c.freeMemoryBytes -> "It needs ${formatModelSize(c.freeMemoryBytes)} of memory, more than this device has"
            else -> null
        }
    }

    private class WaitForNetwork : Exception()

    private fun unchanged(why: String?) = IOException("${why.orEmpty().removeSuffix(".")}. Your setup is as it was.")

    /** Downloads [spec] unless it's here, for as long as the network may be used for it. */
    private suspend fun downloadWhileAllowed(spec: ModelSpec, report: (Float) -> Unit): File {
        onDisk { store.candidateFile(spec) }?.let { return it }
        var tries = 0
        while (true) {
            if (!device.canDownload(store.wifiOnly.value)) throw WaitForNetwork()
            try {
                return runUnlessRecording(store.wifiOnly.map { !device.canDownload(it) }) {
                    onDisk {
                        fetch(spec) { state ->
                            when (state) {
                                is ModelState.Downloading -> report(state.progress * if (spec.preparation == ModelPreparation.NONE) 1f else 0.8f)
                                is ModelState.Preparing -> if (spec.preparation != ModelPreparation.NONE) report(0.8f + 0.2f * state.progress)
                                else -> Unit
                            }
                        }
                    }
                } ?: throw WaitForNetwork()
            } catch (e: ModelSetupException) {
                throw e // trying again wouldn't help
            } catch (e: IOException) {
                if (!device.canDownload(store.wifiOnly.value)) throw WaitForNetwork()
                if (++tries >= DOWNLOAD_TRIES) throw IOException("Download failed: ${e.message ?: "network error"}. Your setup is as it was.", e)
                delay(tries * RETRY_MS)
            }
        }
    }

    private class Decision(
        val verdict: JobVerdict,
        val candidate: ModelCandidate? = null,
        val metrics: ModelMetrics? = null,
        val threads: Int? = null,
        val tried: List<TriedModel> = emptyList(),
    )

    private inner class Run {
        private lateinit var record: RunRecord
        private val decided = LinkedHashMap<OptimizerJob, Decision>()

        /** Models of this and later jobs that may still be needed, so [tidy] leaves their downloads. */
        private var ahead: List<ModelCandidate> = emptyList()

        // Progress is counted in bytes to download, with a test as so many bytes more.
        private val weights by lazy { ORDER.associateWith { job -> usable(job).map { it.spec.downloadBytes + TEST_WEIGHT } } }
        private val total by lazy { weights.values.sumOf { it.sum() }.coerceAtLeast(1L) }

        suspend fun execute(): RunEnd {
            record = onDisk { files.run }?.takeIf { it.wanted && aiOn } ?: return RunEnd.STOPPED
            report(OptimizerStage.CHECKING)
            for (job in ORDER) decided[job] = decide(job)
            tryTogether()
            return switchOver()
        }

        private fun accepted(c: ModelCandidate) = c.licenceStatus == LicenceStatus.ALLOWED || c.spec.id in record.accepted

        private fun usable(job: OptimizerJob) = offered(job).filter { unusable(it) == null && accepted(it) }

        private suspend fun decide(job: OptimizerJob): Decision {
            if (store.usesCustom(job)) return Decision(JobVerdict.KEPT_CUSTOM)
            val candidates = usable(job)
            val tried = (offered(job) - candidates.toSet()).mapTo(mutableListOf()) {
                TriedModel(it.spec.name, ModelTestResult.Failed(unusable(it) ?: "Its terms weren't accepted"), passed = false)
            }
            val later = ORDER.drop(ORDER.indexOf(job) + 1).filterNot(store::usesCustom).flatMap(::usable)
            ahead = candidates + later
            val speed = checkSpeed(job, candidates)
            var fastest: Pair<ModelCandidate, ModelMetrics>? = null
            var notSetUp: String? = null
            for ((i, c) in candidates.withIndex()) {
                ahead = candidates.drop(i) + listOfNotNull(fastest?.first) + later
                val result = tooSlow(job, c, speed) ?: test(job, c)
                val metrics = result.measured()
                val passed = metrics != null && ComfortLimits.comfortable(job, metrics)
                tried += TriedModel(c.spec.name, result.result(), passed)
                if (result.notSetUp) notSetUp = result.reason
                if (metrics == null || !ComfortLimits.correct(job, metrics)) continue
                if (passed) return tuned(job, JobVerdict.WORKS, c, metrics, tried)
                if (fastest == null || metrics.time < fastest.second.time) fastest = c to metrics
            }
            if (fastest != null) return tuned(job, JobVerdict.SLOW, fastest.first, fastest.second, tried)
            // A job isn't turned off because of a full disk.
            if (notSetUp != null) throw unchanged(notSetUp)
            return Decision(JobVerdict.OFF, tried = tried)
        }

        private val ModelMetrics.time get() = totalMs ?: Long.MAX_VALUE

        /** The smallest model's quick test, when there's a larger one to judge by it. */
        private suspend fun checkSpeed(job: OptimizerJob, candidates: List<ModelCandidate>): Pair<ModelCandidate, ModelMetrics>? {
            if (candidates.size < 2 || ComfortLimits.estimatedOver(job, SPEED_KNOWN, 1.0) == null) return null
            val smallest = candidates.minBy { it.spec.installedBytes }
            return test(job, smallest, quick = true).measured()?.let { smallest to it }
        }

        /** Only for a model that would miss its limit by far, so a close call is still tested. */
        private fun tooSlow(job: OptimizerJob, c: ModelCandidate, speed: Pair<ModelCandidate, ModelMetrics>?): StoredResult? {
            val (smallest, metrics) = speed ?: return null
            if (c == smallest) return null
            val over = ComfortLimits.estimatedOver(job, metrics, c.spec.installedBytes.toDouble() / smallest.spec.installedBytes)
            return if (over != null && over > CLEARLY_TOO_SLOW) StoredResult(reason = "Too large for this device's speed, so it wasn't tested") else null
        }

        /** [c]'s result, from the record or by downloading and testing it now. */
        private suspend fun test(job: OptimizerJob, c: ModelCandidate, threads: Int? = null, quick: Boolean = false): StoredResult =
            measured("${if (quick) "quick" else "full"}|$job|${c.spec.id}|${threads ?: 0}", 1) {
                tidy(c)
                when (val got = obtain(job, c)) {
                    is Obtained.Not -> listOf(got.why)
                    is Obtained.Ready -> {
                        report(OptimizerStage.TESTING, job, c, if (quick) 0f else DOWNLOAD_SHARE)
                        val request = request(job, c, got.file, threads, quick)
                        underQuiet(1, c) { listOf(tester.test(request)) }
                    }
                }
            }.single()

        private suspend fun request(job: OptimizerJob, c: ModelCandidate, file: File, threads: Int?, quick: Boolean = false) =
            ModelTestRequest(job, c.spec, file, threads, listener = if (job == OptimizerJob.READ_ALOUD) listener() else null, quick = quick)

        /** The speech model this run chose, else one that's installed. */
        private suspend fun listener(): File? {
            val jobs = listOf(OptimizerJob.SPEAK_TO_ASSISTANT, OptimizerJob.TRANSCRIBE_RECORDINGS).filter(device::supports)
            return onDisk {
                jobs.firstNotNullOfOrNull { job -> decided[job]?.candidate?.let { store.candidateFile(it.spec) } }
                    ?: jobs.flatMap(pool).firstNotNullOfOrNull { store.installedFile(it.spec) }
            }
        }

        private suspend fun obtain(job: OptimizerJob?, c: ModelCandidate): Obtained {
            val began = now()
            return try {
                Obtained.Ready(downloadWhileAllowed(c.spec) { report(OptimizerStage.DOWNLOADING, job, c, it * DOWNLOAD_SHARE, began) })
            } catch (e: ModelSetupException) {
                Obtained.Not(StoredResult(reason = e.message ?: "It couldn't be set up", notSetUp = true))
            } finally {
                record = record.copy(workedMs = record.workedMs + now() - began)
            }
        }

        /** [key]'s results from the record, or those of [test], recorded. */
        private suspend fun measured(key: String, models: Int, test: suspend () -> List<StoredResult>): List<StoredResult> {
            record.results[key]?.let { return it }
            val begun = record.begun[key] ?: 0
            val results = if (begun >= MAX_BEGUN) {
                List(models) { StoredResult(reason = "Android closed the app each time it was tested", crashed = true) }
            } else {
                testing = key
                test()
            }
            save(record.copy(results = record.results + (key to results), begun = record.begun - key))
            return results
        }

        private var testing = ""

        /** Runs [test] once the person isn't using a model; starts again if they begin to. */
        private suspend fun underQuiet(models: Int, vararg used: ModelCandidate, test: suspend () -> List<ModelTestResult>): List<StoredResult> {
            while (true) {
                if (busy().first()) pause(OptimizerPause.BUSY)
                busy().first { !it }
                if (!oneAtATime.tryLock()) {
                    pause(OptimizerPause.BUSY)
                    oneAtATime.lock()
                }
                try {
                    pause(null)
                    freeModels()
                    used.firstOrNull { !it.memoryIsEstimate && !enoughMemory(it) }?.let {
                        val why = "It needs ${formatModelSize(it.freeMemoryBytes)} of free memory, and less was free"
                        return List(models) { StoredResult(reason = why) }
                    }
                    countBegun(+1)
                    val began = now()
                    val results = try {
                        runUnlessRecording(busy()) {
                            try {
                                showingCooling { test() }
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                List(models) { ModelTestResult.Failed(e.message ?: e.javaClass.simpleName) }
                            }
                        }
                    } catch (e: CancellationException) {
                        withContext(NonCancellable) { countBegun(-1) } // stopped in good order, so not the test's doing
                        throw e
                    }
                    record = record.copy(workedMs = record.workedMs + now() - began)
                    if (results != null) return results.map(StoredResult::of)
                    countBegun(-1)
                } finally {
                    oneAtATime.unlock()
                }
            }
        }

        /** The tester lets the device cool before a test starts. */
        private suspend fun <T> showingCooling(test: suspend () -> T): T = coroutineScope {
            val watcher = launch { tester.cooling.collect { pause(if (it) OptimizerPause.COOLING else null) } }
            try { test() } finally { watcher.cancel() }
        }

        /** The rule the app applies before it loads such a model; what [freeModels] let go of may take a moment. */
        private suspend fun enoughMemory(c: ModelCandidate): Boolean {
            if (device.freeMemoryBytes() >= c.freeMemoryBytes) return true
            delay(FREEING_MS)
            return device.freeMemoryBytes() >= c.freeMemoryBytes
        }

        private suspend fun countBegun(by: Int) = save(record.copy(begun = record.begun + (testing to (record.begun[testing] ?: 0) + by)))

        private suspend fun save(new: RunRecord) {
            record = new
            withContext(NonCancellable + io) { files.run = new }
            step("saved")
        }

        /** Tries other thread counts with the job's model; a slow one may come within the limits that way. */
        private suspend fun tuned(
            job: OptimizerJob, verdict: JobVerdict, c: ModelCandidate, metrics: ModelMetrics, tried: List<TriedModel>,
        ): Decision {
            // A voice may say the same text at a different length each time, so its work is counted per second of speech.
            suspend fun time(threads: Int?) = test(job, c, threads, quick = true).measured()?.let {
                if (job == OptimizerJob.READ_ALOUD) it.realTimeFactor else it.totalMs?.toDouble()
            }
            val options = device.threadOptions
            val usual = if (options.isEmpty()) null else time(null)
            val threads = if (usual == null) null else {
                options.mapNotNull { n -> time(n)?.let { n to it } }.minByOrNull { it.second }?.takeIf { it.second < usual * WORTH_IT }?.first
            }
            if (threads != null && verdict == JobVerdict.SLOW) {
                val again = test(job, c, threads).measured()
                if (again != null && ComfortLimits.comfortable(job, again)) return Decision(JobVerdict.WORKS, c, again, threads, tried)
            }
            return Decision(verdict, c, metrics, threads, tried)
        }

        /** Listening, thinking and speaking at once, stepping the heaviest model down until they keep up. */
        private suspend fun tryTogether() {
            while (true) {
                val team = TOGETHER.mapNotNull { job -> decided[job]?.takeIf { it.candidate != null }?.let { job to it } }
                if (team.size < 2) return
                val key = "together|" + team.joinToString("|") { (job, d) -> "$job:${d.candidate!!.spec.id}:${d.threads ?: 0}" }
                val results = measured(key, team.size) {
                    val requests = team.map { (job, d) ->
                        when (val got = obtain(job, d.candidate!!)) {
                            is Obtained.Ready -> request(job, d.candidate, got.file, d.threads)
                            is Obtained.Not -> throw unchanged(got.why.reason)
                        }
                    }
                    report(OptimizerStage.TOGETHER)
                    underQuiet(team.size) { tester.testTogether(requests) }
                }
                results.firstOrNull { it.notSetUp }?.let { throw unchanged(it.reason) }
                val fine = team.mapIndexed { i, (job, d) ->
                    val metrics = results.getOrNull(i)?.measured()
                    metrics != null && if (d.verdict == JobVerdict.WORKS) ComfortLimits.comfortable(job, metrics, lenient = true)
                        else ComfortLimits.correct(job, metrics, lenient = true)
                }
                if (fine.all { it }) return
                val lighter = team.sortedByDescending { (_, d) -> d.candidate!!.freeMemoryBytes }
                    .firstNotNullOfOrNull { (job, d) -> stepDown(job, d)?.let { job to it } }
                if (lighter == null) {
                    // Nothing lighter is left: keep these, and say which will be slow in voice mode.
                    team.forEachIndexed { i, (job, d) ->
                        if (!fine[i]) decided[job] = Decision(JobVerdict.SLOW, d.candidate, d.metrics, d.threads, d.tried)
                    }
                    return
                }
                decided[lighter.first] = lighter.second
            }
        }

        /** The next model of [job] that needs less memory than [now] and is within the limits by itself. */
        private suspend fun stepDown(job: OptimizerJob, now: Decision): Decision? {
            if (now.verdict != JobVerdict.WORKS) return null // it's the fastest that works already
            val candidates = usable(job)
            val tried = now.tried.toMutableList()
            for (c in candidates.drop(candidates.indexOf(now.candidate) + 1)) {
                if (c.freeMemoryBytes >= now.candidate!!.freeMemoryBytes) continue
                ahead = emptyList()
                val result = test(job, c)
                val metrics = result.measured()
                val passed = metrics != null && ComfortLimits.comfortable(job, metrics)
                tried += TriedModel(c.spec.name, result.result(), passed)
                if (passed) return tuned(job, JobVerdict.WORKS, c, metrics, tried)
            }
            return null
        }

        private suspend fun switchOver(): RunEnd {
            report(OptimizerStage.SWITCHING)
            decided.values.mapNotNull { it.candidate }.forEach { c ->
                (obtain(null, c) as? Obtained.Not)?.let { throw unchanged(it.why.reason) }
            }
            currentCoroutineContext().ensureActive()
            if (!aiOn) return RunEnd.STOPPED
            return withContext(NonCancellable + io) {
                // The person may have added a model of their own since.
                ORDER.filter(store::usesCustom).forEach { decided[it] = Decision(JobVerdict.KEPT_CUSTOM) }
                decided[OptimizerJob.READ_ALOUD]?.let {
                    if (it.verdict == JobVerdict.OFF && settings.speech.value.output == SpeechBackend.ANDROID) {
                        decided[OptimizerJob.READ_ALOUD] = Decision(JobVerdict.KEPT_ANDROID, tried = it.tried)
                    }
                }
                val last = LastRun(now(), OptimizerJob.entries.map(::outcome), known = offeredIds())
                val choices = decided.filterValues { it.verdict != JobVerdict.KEPT_CUSTOM }.mapValues { Choice(it.value.candidate, it.value.threads) }
                val journal = switch.plan(choices, last)
                step("planned")
                files.journal = journal
                step("journal")
                try {
                    switch.carryOut(journal)
                } catch (e: IOException) {
                    recovered = files.journal == null
                    throw e
                }
                _state.value = OptimizerState.Finished(checkNotNull(journal.last).summary())
                RunEnd.DONE
            }
        }

        private fun outcome(job: OptimizerJob): StoredOutcome {
            val d = decided.getValue(job)
            return StoredOutcome(
                job, d.verdict,
                when (d.verdict) {
                    JobVerdict.KEPT_CUSTOM -> "Your own model"
                    JobVerdict.KEPT_ANDROID -> "Android's own voice"
                    else -> d.candidate?.spec?.name
                },
                d.metrics?.let(StoredResult::of), d.tried.map { StoredTry(it.name, StoredResult.of(it.result), it.passed) },
            )
        }

        /** Deletes the downloads nothing needs any more: not a chosen model, [next] or one [ahead]. */
        private suspend fun tidy(next: ModelCandidate) = onDisk {
            val needed = (ahead + next + decided.values.mapNotNull { it.candidate }).mapTo(mutableSetOf()) { it.spec }
            OptimizerJob.entries.flatMap(pool).map { it.spec }.distinct().filter { it !in needed }.forEach(store::discardCandidate)
        }

        /** [part] is how far the current model [c] is, 0 to 1; [began] when a download under way started. */
        private fun report(
            stage: OptimizerStage, job: OptimizerJob? = null, c: ModelCandidate? = null, part: Float = 0f, began: Long? = null,
        ) {
            val models = job?.let(::usable).orEmpty()
            val model = models.indexOf(c) + 1
            val settled = when (stage) {
                OptimizerStage.TOGETHER, OptimizerStage.SWITCHING -> total
                else -> {
                    val now = weights[job].orEmpty()
                    decided.keys.sumOf { weights.getValue(it).sum() } + now.take((model - 1).coerceAtLeast(0)).sum() +
                        ((now.getOrNull(model - 1) ?: 0L) * part).toLong()
                }
            }
            val share = when (stage) {
                OptimizerStage.TOGETHER -> TOGETHER_AT
                OptimizerStage.SWITCHING -> SWITCHING_AT
                else -> (settled.toFloat() / total).coerceIn(0f, 1f) * TOGETHER_AT
            }
            // Never backwards, e.g. when a speed check is followed by a larger model.
            val progress = maxOf(share, (_state.value as? OptimizerState.Running)?.progress ?: 0f)
            val worked = record.workedMs + (began?.let { now() - it } ?: 0L)
            _state.value = OptimizerState.Running(
                stage, job, model, models.size, progress, decided.keys.toSet(),
                remainingMs = if (worked > 0 && progress >= ENOUGH_TO_ESTIMATE) (worked * (1 - progress) / progress).toLong() else null,
            )
        }
    }

    private sealed interface Obtained {
        class Ready(val file: File) : Obtained
        class Not(val why: StoredResult) : Obtained
    }

    private companion object {
        /** Speech recognition comes first because it checks the voices. */
        private val ORDER = listOf(
            OptimizerJob.SPEAK_TO_ASSISTANT, OptimizerJob.TRANSCRIBE_RECORDINGS, OptimizerJob.READ_ALOUD, OptimizerJob.CHAT,
            OptimizerJob.ISOLATE_PART,
        )
        private val TOGETHER = listOf(OptimizerJob.SPEAK_TO_ASSISTANT, OptimizerJob.CHAT, OptimizerJob.READ_ALOUD)

        /** Any figures at all, to ask [ComfortLimits.estimatedOver] whether a job has an estimate. */
        private val SPEED_KNOWN = ModelMetrics(waitMs = 1, realTimeFactor = 1.0, tokensPerSecond = 1.0)

        /** Speed doesn't fall strictly with size, so only a wide miss counts. */
        private const val CLEARLY_TOO_SLOW = 4.0

        /** A thread count has to save this much to be more than chance. */
        private const val WORTH_IT = 0.95

        /** How often a test may be cut short by the app's own end before its model is given up. */
        private const val MAX_BEGUN = 2
        private const val DOWNLOAD_TRIES = 4
        private const val RETRY_MS = 15_000L
        private const val FREEING_MS = 2_000L

        /** A stopped run can be taken up again for this long; then its downloads are deleted. */
        private const val KEEP_STOPPED_MS = 7 * 24 * 60 * 60_000L

        private const val TEST_WEIGHT = 200_000_000L
        private const val DOWNLOAD_SHARE = 0.7f
        private const val TOGETHER_AT = 0.92f
        private const val SWITCHING_AT = 0.98f
        private const val ENOUGH_TO_ESTIMATE = 0.05f
    }
}
