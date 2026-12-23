package app.stillwater.ai.optimize

import app.stillwater.ai.AiSettings
import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiDao
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.models.ModelCandidate
import app.stillwater.ai.models.ModelPool
import app.stillwater.ai.models.ModelSpec
import app.stillwater.ai.models.ModelStore
import app.stillwater.ai.models.OptimizerJob
import app.stillwater.ai.models.SavedUse
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.provider.LOCAL_CONTEXT_TOKENS
import app.stillwater.ai.speech.OnDeviceVoice
import app.stillwater.ai.speech.SpeechBackend
import app.stillwater.ai.speech.withOnDeviceModel
import java.io.IOException
import java.util.UUID

/** What a run decided for a job: [candidate] is null when nothing runs. */
internal data class Choice(val candidate: ModelCandidate?, val threads: Int?)

/**
 * Changes the person's setup in one go: model choices, thread counts, speech settings and the default chat connection.
 * [SwitchJournal] makes it survive a crash. Blocking parts run on the caller's thread, so call it off the main thread.
 */
internal class SetupSwitch(
    private val files: OptimizerFiles,
    private val store: ModelStore,
    private val settings: AiSettings,
    private val dao: AiDao,
    private val pool: (OptimizerJob) -> List<ModelCandidate>,
    /** Lets go of models the app has loaded, before their files or thread counts change. */
    private val freeModels: () -> Unit,
    private val now: () -> Long,
    /** Tests stop the "process" here. */
    private val step: (String) -> Unit,
) {
    fun spec(id: String): ModelSpec? = specs.firstOrNull { it.id == id }

    private val specs get() = OptimizerJob.entries.flatMap { pool(it) + ModelPool.candidates(it) }.map { it.spec }.distinct()

    /** The switch to a run's [choices]; jobs that aren't in it are left alone. */
    suspend fun plan(choices: Map<OptimizerJob, Choice>, last: LastRun): SwitchJournal {
        val before = snapshot(choices.keys)
        val uses = before.uses.toMutableMap()
        val adopt = LinkedHashMap<String, String>()
        val replaced = mutableSetOf<String>()
        choices.forEach { (job, choice) ->
            val useCases = useCases(job)
            // An extra voice is a use case of its own, so the one in use now is found through the speech settings.
            val old = if (job != OptimizerJob.READ_ALOUD) useCases.single()
                else settings.speech.value.takeIf { it.output == SpeechBackend.ON_DEVICE }?.let { OnDeviceVoice.parse(it.onDeviceVoice).model }
            useCases.forEach { uses[it.id] = uses.getValue(it.id).copy(selected = false) }
            val chosen = choice.candidate ?: return@forEach
            uses[chosen.useCase.id] = SavedUse(chosen.spec.id, selected = true, threads = choice.threads)
            adopt[chosen.spec.id] = chosen.useCase.id
            old?.let(store::defaultSpec)?.takeIf { it != chosen.spec && store.installedFile(it) != null }?.let { replaced += it.id }
        }
        val connection = if (choices[OptimizerJob.CHAT]?.candidate == null) null else {
            val local = dao.connections().filter { it.providerType == AiProviderType.ON_DEVICE }
            (local.firstOrNull { it.isDefault } ?: local.firstOrNull())?.id
        }
        val created = if (choices[OptimizerJob.CHAT]?.candidate != null && connection == null) UUID.randomUUID().toString() else null
        val installed = installed()
        val adding = adopt.keys - installed
        return SwitchJournal(
            from = before,
            to = SavedSetup(uses, speech(before, choices), before.chat?.let { SavedChat(connection ?: created ?: it.connectionId) }),
            adopt = adopt, adding = adding, createdConnection = created, replaced = replaced,
            last = last.copy(undo = UndoRecord(before, installed, adding, created)),
        )
    }

    /**
     * A job that nothing runs is turned off rather than left with a server. Android's own voice may go on reading aloud,
     * since the app's voices don't speak every language.
     */
    private fun speech(before: SavedSetup, choices: Map<OptimizerJob, Choice>) = before.speech?.let { old ->
        var new = old
        choices[OptimizerJob.SPEAK_TO_ASSISTANT]?.let {
            new = new.copy(input = if (it.candidate == null) SpeechBackend.OFF else SpeechBackend.ON_DEVICE)
        }
        choices[OptimizerJob.READ_ALOUD]?.let {
            new = if (it.candidate == null) new.copy(output = if (old.output == SpeechBackend.ANDROID) old.output else SpeechBackend.OFF)
                else new.copy(output = SpeechBackend.ON_DEVICE).withOnDeviceModel(it.candidate.useCase)
        }
        new
    }

    /** What [undo] needs that is no longer on the device. */
    fun missing(undo: UndoRecord): List<ModelSpec> = undo.installed.mapNotNull(::spec).filter { store.candidateFile(it) == null }

    /** The switch back to the setup [undo] remembers; its models are all on the device by now. */
    suspend fun planUndo(undo: UndoRecord): SwitchJournal {
        val useCases = undo.setup.uses.keys.mapNotNull(::useCase)
        val adding = undo.installed - installed()
        return SwitchJournal(
            from = SavedSetup(
                useCases.associate { it.id to store.savedUse(it) }, undo.setup.speech?.let { settings.speech.value },
                undo.setup.chat?.let { SavedChat(dao.getDefaultConnection()?.id) },
            ),
            to = undo.setup,
            adopt = adding.mapNotNull { id ->
                useCases.firstOrNull { use -> ModelPool.specsFor(use).any { it.id == id } }?.let { id to it.id }
            }.toMap(),
            adding = adding, createdConnection = undo.createdConnection, remove = undo.added,
        )
    }

    /**
     * Carries [journal] out, or the rest of it after a crash. If the setup can't be changed the old one is put back and
     * an [IOException] says so.
     */
    suspend fun carryOut(journal: SwitchJournal) {
        if (!journal.applied) {
            try {
                step("apply")
                for ((id, use) in journal.adopt) {
                    store.adopt(useCase(use) ?: continue, spec(id) ?: continue)
                    step("adopted $id")
                }
                apply(journal.to, journal.createdConnection)
                files.journal = journal.copy(applied = true)
            } catch (e: Exception) {
                apply(journal.from, journal.createdConnection)
                journal.adding.mapNotNull(::spec).forEach(store::uninstall)
                files.journal = null
                freeModels()
                throw IOException("Couldn't switch over: ${e.message ?: "unknown error"}. Your setup is as it was.", e)
            }
        }
        step("applied")
        files.last = journal.last
        step("remembered")
        freeModels()
        journal.remove.mapNotNull(::spec).forEach(store::uninstall)
        journal.replaced.mapNotNull(::spec).forEach { old ->
            // Only the voice in use counts for reading aloud, but every voice stays its own use case's model.
            if (useCases(OptimizerJob.READ_ALOUD).any { old in ModelPool.specsFor(it) }) store.uninstall(old) else store.deleteIfUnused(old)
        }
        step("cleaned")
        if (journal.last != null) {
            specs.forEach(store::discardCandidate)
            files.run = null
        }
        step("forgotten")
        files.journal = null
    }

    private suspend fun apply(setup: SavedSetup, createdConnection: String?) {
        setup.uses.forEach { (id, saved) ->
            useCase(id)?.let { store.restoreUse(it, saved) }
            step("set $id")
        }
        setup.speech?.let { settings.setSpeech(it, now = true) }
        step("speech")
        setup.chat?.let { restoreChat(it.connectionId, createdConnection) }
        step("chat")
    }

    /** Like saving a connection in Settings: other connections stay, and one of them is always the default. */
    private suspend fun restoreChat(default: String?, created: String?) {
        if (default != null && default == created && dao.getConnection(default) == null) {
            dao.saveConnection(
                AiConnectionEntity(
                    default, "On this device", AiProviderType.ON_DEVICE, "", UseCase.CHAT_ON_DEVICE.id, null,
                    isDefault = false, createdAt = now(), contextWindowTokens = LOCAL_CONTEXT_TOKENS,
                ),
                makeDefault = true,
            )
        } else if (default != null && dao.getConnection(default) != null) {
            dao.setDefault(default)
        }
        if (created != null && created != default && dao.getConnection(created) != null) dao.deleteAndRepairDefault(created)
    }

    private suspend fun snapshot(jobs: Set<OptimizerJob>) = SavedSetup(
        uses = jobs.flatMap(::useCases).distinct().associate { it.id to store.savedUse(it) },
        speech = settings.speech.value.takeIf { OptimizerJob.SPEAK_TO_ASSISTANT in jobs || OptimizerJob.READ_ALOUD in jobs },
        chat = if (OptimizerJob.CHAT in jobs) SavedChat(dao.getDefaultConnection()?.id) else null,
    )

    private fun installed(): Set<String> = specs.filter { store.installedFile(it) != null }.mapTo(mutableSetOf()) { it.id }

    private fun useCases(job: OptimizerJob) = ModelPool.candidates(job).map { it.useCase }.distinct()

    private fun useCase(id: String) = UseCase.entries.firstOrNull { it.id == id }
}
