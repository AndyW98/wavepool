package app.stillwater.ai.models

import android.content.SharedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream

/** Where a use case's model stands. */
sealed interface ModelState {
    data object Missing : ModelState
    data class Downloading(val progress: Float) : ModelState
    data class Preparing(val progress: Float) : ModelState
    data class Ready(val file: File, val isCustom: Boolean) : ModelState
    data class Failed(val message: String) : ModelState
}

/** How a use case is set up apart from its files, so an optimizer run (#173) can be switched over and undone exactly. */
@Serializable
data class SavedUse(
    /** [ModelStore.choice]. */
    val choice: String? = null,
    val selected: Boolean = false,
    /** Its model was deleted here while another use case kept the file. */
    val removed: Boolean = false,
    /** [ModelStore.threads]. */
    val threads: Int? = null,
)

/** Runs [ModelSetup] in the background (WorkManager in the app, a fake in tests). */
interface ModelSetupJobs {
    /** Queues the setup of [useCase]; [replace] restarts a queued one (e.g. with new network rules). */
    fun enqueue(useCase: UseCase, wifiOnly: Boolean, replace: Boolean = false)
    fun cancel(useCase: UseCase)
}

/** Thrown when a use case's engine is asked for before its model is ready (the message says what to set up). */
class ModelNotReadyException(message: String) : IOException(message)

/** "Set up Speak to the assistant in Settings → AI first": what to do when [useCase] has no model. */
fun setUpFirstMessage(useCase: UseCase) = "Set up ${useCase.title} in Settings → AI first"

/**
 * On-device AI model files, one per [UseCase], in [root] (`filesDir/models/`: app-private, never in the
 * library, in peer catalogs or in backups). The default model is downloaded and prepared by [ModelSetupWorker];
 * use cases with the same default model share its installed file. A ready-made model file from this device (in
 * the use case's [ModelFormat]) can stand in for it ([useCustom]).
 *
 * The optimizer (#177) can choose another model of the [ModelPool] for a use case ([choose]); "default" below then means
 * that one. It downloads models under test into a staging folder of their own ([fetchCandidate]), so what's in use
 * doesn't change until [adopt]. None of that touches a custom model, which stays in use on top of the choice.
 */
class ModelStore(
    val root: File,
    private val prefs: SharedPreferences,
    private val jobs: ModelSetupJobs,
    private val chatDefault: ModelSpec = ModelRegistry.chatModel,
    private val openUri: (String) -> InputStream?,
) {
    private val states = UseCase.entries.associateWith { MutableStateFlow(initialState(it)) }
    private val selections = UseCase.entries.associateWith { MutableStateFlow(prefs.getBoolean(selectedKey(it), false)) }

    private val _wifiOnly = MutableStateFlow(prefs.getBoolean(WIFI_ONLY, true))
    /** Downloads wait for an unmetered network (on by default). */
    val wifiOnly: StateFlow<Boolean> = _wifiOnly.asStateFlow()

    init {
        // A set-up still marked pending (e.g. the app was updated or its jobs cleared) is queued again; KEEP leaves a live one alone.
        UseCase.entries.filter { pending(it) }.forEach { jobs.enqueue(it, wifiOnly.value) }
    }

    private val filesChanging = java.util.concurrent.CopyOnWriteArrayList<(UseCase?) -> Unit>()

    /**
     * [callback] runs before a use case's model files are deleted or replaced (null: every model's), so whoever has
     * that model loaded can free it first.
     */
    internal fun onFilesChanging(callback: (UseCase?) -> Unit) { filesChanging += callback }

    private fun changing(useCase: UseCase?) = filesChanging.forEach { it(useCase) }

    fun state(useCase: UseCase): StateFlow<ModelState> = states.getValue(useCase).asStateFlow()

    /** Whether the owner ticked [useCase] in Settings → AI. */
    fun selected(useCase: UseCase): StateFlow<Boolean> = selections.getValue(useCase).asStateFlow()

    fun setSelected(useCase: UseCase, on: Boolean) {
        prefs.edit().putBoolean(selectedKey(useCase), on).apply()
        selections.getValue(useCase).value = on
    }

    fun setWifiOnly(on: Boolean) {
        prefs.edit().putBoolean(WIFI_ONLY, on).apply()
        _wifiOnly.value = on
        UseCase.entries.filter { pending(it) }.forEach { jobs.enqueue(it, on, replace = true) }
    }

    /** Records that the person accepted [spec]'s terms now, and which licence that was. "Delete all AI data" forgets it. */
    fun acceptTerms(spec: ModelSpec, now: Long = System.currentTimeMillis()) {
        prefs.edit().putString(termsKey(spec), "${spec.licence.name} $now").apply()
    }

    /** Whether [spec] may be downloaded: it has no terms to accept, or the person accepted those of its present licence. */
    fun termsAccepted(spec: ModelSpec): Boolean = ModelPool.licenceStatus(spec) != LicenceStatus.NEEDS_ACCEPTANCE ||
        prefs.getString(termsKey(spec), null)?.substringBeforeLast(' ') == spec.licence.name

    private fun termsKey(spec: ModelSpec) = "terms_${spec.id}"

    /** The model chosen for [useCase] ([choose]), else the app's default. */
    fun defaultSpec(useCase: UseCase): ModelSpec =
        choice(useCase)?.let { id -> ModelPool.specsFor(useCase).firstOrNull { it.id == id } }
            ?: if (useCase == UseCase.CHAT_ON_DEVICE) chatDefault else ModelRegistry.defaultFor(useCase)

    /** The [ModelSpec.id] saved for [useCase], or null while it follows the app's default. */
    fun choice(useCase: UseCase): String? = prefs.getString(choiceKey(useCase), null)

    /**
     * Makes the [ModelPool] model [specId] the one [useCase] uses, or goes back to the app's default with null. Moves and
     * deletes no installed file: a model that isn't on the phone leaves the use case [ModelState.Missing]. A set-up of the
     * model it replaces is cancelled; a custom model (or its download) stays. Saved before it returns, so call it off the
     * main thread.
     */
    @Throws(IOException::class)
    fun choose(useCase: UseCase, specId: String?) {
        require(specId == null || ModelPool.specsFor(useCase).any { it.id == specId }) { "$specId isn't a model for ${useCase.id}" }
        val before = defaultSpec(useCase)
        val saved = prefs.edit().putString(choiceKey(useCase), specId).remove(removedKey(useCase)).commit()
        if (!saved) throw IOException("Couldn't save the model choice")
        if (!pending(useCase)) {
            states.getValue(useCase).value = resolve(useCase)
        } else if (prefs.getString(hfSpecKey(useCase), null) == null && (defaultSpec(useCase) != before || defaultFile(useCase).isFile)) {
            cancelSetup(useCase)
        }
    }

    /** Whether [useCase] has a model the person picked themselves, in use or being downloaded. */
    fun usesCustom(useCase: UseCase): Boolean =
        prefs.getString(hfSpecKey(useCase), null) != null || (prefs.getBoolean(customKey(useCase), false) && customFile(useCase).isFile)

    /**
     * Whether any use case of [job] has a custom model, so the optimizer should leave the job alone. For reading aloud
     * that's a custom Kokoro, also while another voice is the one selected in the speech settings.
     */
    fun usesCustom(job: OptimizerJob): Boolean = ModelPool.candidates(job).any { usesCustom(it.useCase) }

    /** [spec]'s installed file, whether or not a use case uses it now, or null. */
    fun installedFile(spec: ModelSpec): File? = File(root, spec.installedFileName).takeIf { it.isFile }

    /** The file to test [spec] with: the installed one, else the one [fetchCandidate] downloaded, or null. */
    fun candidateFile(spec: ModelSpec): File? =
        installedFile(spec) ?: File(stagedDir(spec), spec.installedFileName).takeIf { it.isFile }

    /**
     * Gets [spec] onto the phone for a test without changing what any use case uses, and returns its [candidateFile].
     * Downloads nothing when it's already there; an interrupted download resumes. Fails like [ModelSetup.run]. The caller
     * checks the AI switch and [wifiOnly], and stops it before [deleteAll].
     */
    suspend fun fetchCandidate(spec: ModelSpec, setup: ModelSetup, report: (ModelState) -> Unit = {}): File = withContext(Dispatchers.IO) {
        candidateFile(spec)?.let { return@withContext it }
        val dir = candidateDir(spec)
        // Prepared under another name first, so an interrupted run never leaves something that looks ready.
        val unfinished = File(dir, "unfinished").apply { deleteRecursively() }
        setup.run(spec, File(dir, "download"), File(unfinished, spec.installedFileName), report)
        stagedDir(spec).deleteRecursively()
        if (!unfinished.renameTo(stagedDir(spec))) throw IOException("Can't save the model")
        File(stagedDir(spec), spec.installedFileName)
    }

    /**
     * Puts [spec] into use for [useCase]: moves the fetched model into place (a rename, no second download) unless it's
     * already installed, ticks the use case and [choose]s it. Interrupted part-way, the old model is still in use and
     * calling it again finishes the job. The old model's file stays; see [deleteIfUnused]. Call it off the main thread.
     */
    @Throws(IOException::class)
    fun adopt(useCase: UseCase, spec: ModelSpec): File {
        require(spec in ModelPool.specsFor(useCase)) { "${spec.id} isn't a model for ${useCase.id}" }
        val file = File(root, spec.installedFileName)
        if (!file.isFile) {
            // A model of several files is moved as its whole folder.
            val top = spec.installedFileName.substringBefore('/')
            val target = File(root, top)
            if (candidateFile(spec) == null) throw IOException("${spec.name} hasn't been downloaded")
            if (target.isDirectory) target.deleteRecursively()
            if (!File(stagedDir(spec), top).renameTo(target) || !file.isFile) throw IOException("Can't install ${spec.name}")
        }
        choose(useCase, spec.id)
        setSelected(useCase, true)
        discardCandidate(spec)
        // Other use cases with this model needn't download it any more.
        sharing(spec).filter { pending(it) && prefs.getString(hfSpecKey(it), null) == null }.forEach(::cancelSetup)
        refreshSharing(spec)
        return file
    }

    /** Deletes what [fetchCandidate] downloaded of [spec], finished or not. An installed model stays. */
    fun discardCandidate(spec: ModelSpec) {
        candidateDir(spec).deleteRecursively()
    }

    /**
     * Deletes [spec]'s installed file, e.g. the model an [adopt] replaced. Returns false and keeps it while it's any use
     * case's model (chosen, or the default beneath a custom one); use [delete] to stop using a model.
     */
    fun deleteIfUnused(spec: ModelSpec): Boolean = deleteInstalled(spec, except = null)

    private fun deleteInstalled(spec: ModelSpec, except: UseCase?): Boolean {
        val sharing = sharing(spec)
        if (sharing.any { it != except && !prefs.getBoolean(removedKey(it), false) }) return false
        deleteInstalledFile(spec)
        prefs.edit().apply { sharing.forEach { remove(removedKey(it)) } }.apply()
        return true
    }

    /** Processor threads the optimizer found fastest for [useCase] on this device, or null for the engine's default. */
    fun threads(useCase: UseCase): Int? = prefs.getInt(threadsKey(useCase), 0).takeIf { it > 0 }

    fun savedUse(useCase: UseCase) =
        SavedUse(choice(useCase), selected(useCase).value, prefs.getBoolean(removedKey(useCase), false), threads(useCase))

    /**
     * Sets [useCase] to exactly [saved]. Like [choose] it moves no file, leaves a custom model in use and has saved
     * everything before it returns; call it off the main thread.
     */
    @Throws(IOException::class)
    fun restoreUse(useCase: UseCase, saved: SavedUse) {
        // A model this version of the app no longer has can't be chosen again; the default stands in for it.
        choose(useCase, saved.choice?.takeIf { id -> ModelPool.specsFor(useCase).any { it.id == id } })
        val done = prefs.edit().putBoolean(selectedKey(useCase), saved.selected).putBoolean(removedKey(useCase), saved.removed)
            .apply { if (saved.threads == null) remove(threadsKey(useCase)) else putInt(threadsKey(useCase), saved.threads) }
            .commit()
        if (!done) throw IOException("Couldn't save the model settings")
        selections.getValue(useCase).value = saved.selected
        if (!pending(useCase)) states.getValue(useCase).value = resolve(useCase)
    }

    /** Deletes [spec]'s installed file even where it's a use case's model, which is then [ModelState.Missing]. */
    internal fun uninstall(spec: ModelSpec) {
        deleteInstalledFile(spec)
        refreshSharing(spec)
    }

    private fun deleteInstalledFile(spec: ModelSpec) {
        val file = File(root, spec.installedFileName)
        file.delete()
        // A model made of several files lives in its own folder, with the installed file inside it.
        file.parentFile?.takeIf { it != root }?.deleteRecursively()
    }

    /** Models under test, out of reach of every use case. */
    private fun candidateDir(spec: ModelSpec) = File(root, ".candidates/${spec.id}")
    private fun stagedDir(spec: ModelSpec) = File(candidateDir(spec), "ready")

    fun defaultFile(useCase: UseCase) = File(root, defaultSpec(useCase).installedFileName)
    fun customFile(useCase: UseCase) = File(root, "custom-${useCase.id}.${defaultSpec(useCase).format.extension}")

    /** Downloads in progress, kept between attempts so a download resumes (per use case, so cancelling one leaves others). */
    fun setupDir(useCase: UseCase) = File(root, ".setup-${useCase.id}")

    /** Ticks [useCase] and starts downloading its default model (no-op when a model is ready or set-up is queued). */
    fun setUp(useCase: UseCase) {
        setSelected(useCase, true)
        val state = states.getValue(useCase)
        if (prefs.getBoolean(removedKey(useCase), false)) {
            // Deleted here, but kept for another use case: there may be nothing to download.
            prefs.edit().remove(removedKey(useCase)).apply()
            state.value = resolve(useCase)
        }
        if (state.value is ModelState.Ready || pending(useCase)) return
        prefs.edit().putBoolean(pendingKey(useCase), true).apply()
        state.value = ModelState.Downloading(downloadedFraction(useCase))
        jobs.enqueue(useCase, wifiOnly.value)
    }

    /**
     * Downloads [spec] (one public Hugging Face file, see [HuggingFaceModels.specFor]) as [useCase]'s custom model, in
     * place of the default. Resumes like any set-up. A queued or running set-up of the use case is replaced.
     */
    fun useHuggingFace(useCase: UseCase, spec: ModelSpec) {
        if (pending(useCase)) cancelSetup(useCase)
        changing(useCase)
        setSelected(useCase, true)
        prefs.edit().putBoolean(pendingKey(useCase), true).putString(hfSpecKey(useCase), encodeSpec(spec)).apply()
        states.getValue(useCase).value = ModelState.Downloading(downloadedFraction(useCase))
        jobs.enqueue(useCase, wifiOnly.value)
    }

    /** What the worker downloads for [useCase]: the chosen Hugging Face file, else the default model. */
    fun activeSpec(useCase: UseCase): ModelSpec = prefs.getString(hfSpecKey(useCase), null)?.let(::decodeSpec) ?: defaultSpec(useCase)

    /** Where the worker installs [useCase]'s model. */
    fun activeFile(useCase: UseCase): File =
        if (prefs.getString(hfSpecKey(useCase), null) != null) customFile(useCase) else defaultFile(useCase)

    /** SHA-256 recorded when the custom model was downloaded (null for a file picked from the device), for integrity checks. */
    fun customSha256(useCase: UseCase): String? = prefs.getString(customShaKey(useCase), null)

    /** Whether [useCase]'s downloaded custom model still matches the hash recorded for it (true if none was recorded). */
    suspend fun verifyCustom(useCase: UseCase): Boolean = withContext(Dispatchers.IO) {
        val expected = customSha256(useCase) ?: return@withContext true
        customFile(useCase).takeIf { it.isFile }?.let { ModelSetup.sha256(it).equals(expected, ignoreCase = true) } ?: false
    }

    /** Stops a queued or running set-up and deletes its partial downloads. */
    fun cancelSetup(useCase: UseCase) {
        jobs.cancel(useCase)
        prefs.edit().putBoolean(pendingKey(useCase), false).remove(hfSpecKey(useCase)).apply()
        setupDir(useCase).deleteRecursively()
        states.getValue(useCase).value = resolve(useCase)
    }

    /** AI was turned off: no set-up keeps running. Installed models stay. */
    fun cancelAllSetups() = UseCase.entries.filter { pending(it) }.forEach(::cancelSetup)

    /**
     * Copies the picked file at [uri] in as [useCase]'s model. Returns an error message, or null when done.
     * Only a file in the use case's [ModelFormat] is accepted; it isn't otherwise checked (a wrong model fails
     * when it's used).
     */
    suspend fun useCustom(useCase: UseCase, uri: String): String? = withContext(Dispatchers.IO) {
        root.mkdirs()
        val target = customFile(useCase)
        val tmp = File(root, target.name + ".tmp")
        try {
            val input = openUri(uri) ?: return@withContext "Can't open that file"
            input.use { stream ->
                val format = defaultSpec(useCase).format
                val head = ByteArray(GGUF_MAGIC.size)
                val n = stream.readNBytesCompat(head)
                if (!matches(format, head.copyOf(n))) return@withContext "That isn't a ${format.label} model file"
                tmp.outputStream().use { out ->
                    out.write(head, 0, n)
                    stream.copyTo(out, 1 shl 16)
                }
            }
            changing(useCase)
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) throw IOException("Can't save the model file")
            }
            prefs.edit().putBoolean(customKey(useCase), true).apply()
            setSelected(useCase, true)
            states.getValue(useCase).value = resolve(useCase)
            null
        } catch (e: IOException) {
            "Couldn't copy the model: ${e.message ?: "unknown error"}"
        } finally {
            tmp.delete()
        }
    }

    /** Drops the custom file; the default model is used again if it's on the phone. */
    fun backToDefault(useCase: UseCase) {
        changing(useCase)
        prefs.edit().putBoolean(customKey(useCase), false).remove(customShaKey(useCase)).apply()
        customFile(useCase).delete()
        states.getValue(useCase).value = if (pending(useCase)) ModelState.Downloading(downloadedFraction(useCase)) else resolve(useCase)
    }

    /**
     * Deletes every model file of [useCase], also ones it no longer uses, and stops its set-up. A file that's another use
     * case's model stays on the phone, but no longer counts for this one until it's set up again.
     */
    fun delete(useCase: UseCase) {
        changing(useCase)
        cancelSetup(useCase)
        prefs.edit().putBoolean(customKey(useCase), false).remove(customShaKey(useCase)).apply()
        customFile(useCase).delete()
        val spec = defaultSpec(useCase)
        (ModelPool.specsFor(useCase) + spec).distinct().forEach { deleteInstalled(it, except = useCase) }
        if (defaultFile(useCase).isFile) prefs.edit().putBoolean(removedKey(useCase), true).apply()
        states.getValue(useCase).value = ModelState.Missing
        refreshSharing(spec)
    }

    /** "Delete all AI data": stops every set-up and deletes every model file and choice made here. */
    fun deleteAll() {
        changing(null)
        UseCase.entries.forEach(jobs::cancel)
        prefs.edit().clear().apply()
        root.deleteRecursively()
        _wifiOnly.value = true
        UseCase.entries.forEach {
            selections.getValue(it).value = false
            states.getValue(it).value = ModelState.Missing
        }
    }

    /** The ready model file of [useCase], or null. */
    fun readyFile(useCase: UseCase): File? = (states.getValue(useCase).value as? ModelState.Ready)?.file

    // Called by the set-up worker.

    internal fun report(useCase: UseCase, state: ModelState) {
        if (pending(useCase)) states.getValue(useCase).value = state
    }

    internal fun finishSetup(useCase: UseCase) {
        val hf = prefs.getString(hfSpecKey(useCase), null)
        if (hf != null) {
            val spec = decodeSpec(hf)
            val file = customFile(useCase)
            prefs.edit().putBoolean(pendingKey(useCase), false).remove(hfSpecKey(useCase)).apply()
            val problem = if (spec == null) "Couldn't read the chosen model" else checkDownloaded(file, spec)
            if (problem != null) {
                file.delete()
                states.getValue(useCase).value = ModelState.Failed(problem)
                return
            }
            // The hub's hash was checked during the download; if it gave none, record the file's own for later checks.
            val sha = spec?.downloads?.singleOrNull()?.sha256 ?: ModelSetup.sha256(file)
            prefs.edit().putBoolean(customKey(useCase), true).putString(customShaKey(useCase), sha).apply()
            states.getValue(useCase).value = resolve(useCase)
            return
        }
        prefs.edit().putBoolean(pendingKey(useCase), false).apply()
        states.getValue(useCase).value = resolve(useCase)
        refreshSharing(defaultSpec(useCase))
    }

    /** The use cases whose model is [spec]. */
    private fun sharing(spec: ModelSpec) = UseCase.entries.filter { defaultSpec(it).installedFileName == spec.installedFileName }

    /** Use cases with the same model see its file arrive or go. */
    private fun refreshSharing(spec: ModelSpec) =
        sharing(spec).filter { !pending(it) }.forEach { states.getValue(it).value = resolve(it) }

    internal fun failSetup(useCase: UseCase, message: String) {
        prefs.edit().putBoolean(pendingKey(useCase), false).remove(hfSpecKey(useCase)).apply()
        states.getValue(useCase).value = ModelState.Failed(message)
    }

    internal fun pending(useCase: UseCase) = prefs.getBoolean(pendingKey(useCase), false)

    private fun initialState(useCase: UseCase): ModelState {
        val ready = resolve(useCase)
        return if (ready is ModelState.Missing && pending(useCase)) ModelState.Downloading(downloadedFraction(useCase)) else ready
    }

    private fun resolve(useCase: UseCase): ModelState {
        val custom = customFile(useCase)
        if (prefs.getBoolean(customKey(useCase), false) && custom.isFile) return ModelState.Ready(custom, isCustom = true)
        val default = defaultFile(useCase)
        return if (default.isFile && !prefs.getBoolean(removedKey(useCase), false)) ModelState.Ready(default, isCustom = false) else ModelState.Missing
    }

    private fun checkDownloaded(file: File, spec: ModelSpec): String? {
        val head = ByteArray(GGUF_MAGIC.size)
        val n = runCatching { file.inputStream().use { it.readNBytesCompat(head) } }.getOrDefault(0)
        return if (matches(spec.format, head.copyOf(n))) null else "That file isn't a ${spec.format.label} model"
    }

    private fun downloadedFraction(useCase: UseCase): Float {
        val spec = activeSpec(useCase)
        val total = spec.downloadBytes
        if (total <= 0) return 0f
        return (downloadedBytes(spec, setupDir(useCase)).toFloat() / total).coerceIn(0f, 1f)
    }

    private fun selectedKey(u: UseCase) = "selected_${u.id}"
    private fun pendingKey(u: UseCase) = "pending_${u.id}"
    private fun customKey(u: UseCase) = "custom_${u.id}"
    private fun customShaKey(u: UseCase) = "custom_sha256_${u.id}"
    private fun choiceKey(u: UseCase) = "choice_${u.id}"
    private fun threadsKey(u: UseCase) = "threads_${u.id}"

    /** Set when the owner deleted the use case's model but its file stayed for another use case. */
    private fun removedKey(u: UseCase) = "removed_${u.id}"
    private fun hfSpecKey(u: UseCase) = "hf_spec_${u.id}"

    private fun encodeSpec(spec: ModelSpec): String {
        val d = spec.downloads.single()
        return JSONObject()
            .put("id", spec.id).put("name", spec.name).put("url", d.url).put("file", d.fileName)
            .put("size", d.sizeBytes ?: JSONObject.NULL).put("sha256", d.sha256 ?: JSONObject.NULL)
            .put("format", spec.format.name).put("licence", spec.licence.name).put("licenceUrl", spec.licence.url)
            .put("source", spec.sourceUrl).toString()
    }

    private fun decodeSpec(text: String): ModelSpec? = try {
        val o = JSONObject(text)
        val size = if (o.isNull("size")) null else o.getLong("size")
        ModelSpec(
            id = o.getString("id"), name = o.getString("name"),
            downloads = listOf(ModelDownload(o.getString("url"), o.getString("file"), size, if (o.isNull("sha256")) null else o.getString("sha256"))),
            preparation = ModelPreparation.NONE, installedFileName = o.getString("file"), installedBytes = size ?: 0L,
            format = ModelFormat.valueOf(o.getString("format")),
            licence = ModelLicence(o.getString("licence"), o.getString("licenceUrl")), sourceUrl = o.getString("source"),
        )
    } catch (_: Exception) {
        null
    }

    companion object {
        private const val WIFI_ONLY = "wifi_only"
        private val GGUF_MAGIC = byteArrayOf(0x47, 0x47, 0x55, 0x46) // "GGUF"

        /** whisper.cpp's `GGML_FILE_MAGIC` 0x67676d6c, as the little-endian uint32 it writes: "lmgg". */
        private val WHISPER_GGML_MAGIC = byteArrayOf(0x6c, 0x6d, 0x67, 0x67)

        /** True when [header] starts with the GGUF magic. */
        fun isGguf(header: ByteArray): Boolean = header.startsWith(GGUF_MAGIC)

        /** True when [header] starts with whisper.cpp's ggml model magic. */
        fun isWhisperGgml(header: ByteArray): Boolean = header.startsWith(WHISPER_GGML_MAGIC)

        fun matches(format: ModelFormat, header: ByteArray): Boolean = when (format) {
            ModelFormat.GGUF -> isGguf(header)
            ModelFormat.WHISPER_GGML -> isWhisperGgml(header)
            ModelFormat.SHERPA_ONNX -> false
        }

        private fun ByteArray.startsWith(magic: ByteArray) = size >= magic.size && magic.indices.all { this[it] == magic[it] }

        private fun InputStream.readNBytesCompat(buf: ByteArray): Int {
            var off = 0
            while (off < buf.size) {
                val n = read(buf, off, buf.size - off)
                if (n < 0) break
                off += n
            }
            return off
        }
    }
}
