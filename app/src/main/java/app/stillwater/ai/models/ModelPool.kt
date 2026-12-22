package app.stillwater.ai.models

import app.stillwater.ai.provider.localMemoryRequirement

/** A job the optimizer (#177) picks a model for. */
enum class OptimizerJob { CHAT, SPEAK_TO_ASSISTANT, TRANSCRIBE_RECORDINGS, READ_ALOUD, ISOLATE_PART }

/** The languages a model handles in this app. */
enum class ModelLanguages { ENGLISH, MULTILINGUAL }

/** Whether the optimizer may use a model on other people's phones (#170). */
enum class LicenceStatus {
    ALLOWED,

    /** Only after the person has seen and accepted its terms. */
    NEEDS_ACCEPTANCE,

    /** Not offered by the optimizer. It stays in the pool, so a saved choice of it keeps working. */
    LEFT_OUT,
}

/** A model the optimizer can test for a job. */
data class ModelCandidate(
    val spec: ModelSpec,
    /** Where it's installed and chosen ([ModelStore.adopt]); each voice model has a use case of its own. */
    val useCase: UseCase,
    val languages: ModelLanguages,
    /** Free memory it needs to run. */
    val freeMemoryBytes: Long,
    /** True when [freeMemoryBytes] is an estimate; false when the app itself refuses to load the model with less. */
    val memoryIsEstimate: Boolean = true,
) {
    val licenceStatus: LicenceStatus get() = ModelPool.licenceStatus(spec)
}

/**
 * The models the optimizer chooses from (#171): only ones the app can already run. Nothing here depends on the phone;
 * which candidate suits it is measured there.
 *
 * Live speech recognition ([UseCase.LIVE_SPEECH]) isn't a candidate. It's an English-only preview that voice mode listens
 * with, instead of Whisper, whenever it's installed. The microphone button still needs Whisper, so it's an addition to
 * the speech model, not an alternative to it.
 */
object ModelPool {
    /** The one place that says which models may be used (#170); any model not named is allowed. */
    private val licences = mapOf(
        ModelRegistry.supertonic.id to LicenceStatus.NEEDS_ACCEPTANCE, // OpenRAIL-M: every user must follow its use limits
        // These need lexicon-en-us.txt, which has no stated licence.
        ModelRegistry.kittenNano.id to LicenceStatus.LEFT_OUT,
        ModelRegistry.kittenMini.id to LicenceStatus.LEFT_OUT,
        ModelRegistry.piperKristin.id to LicenceStatus.LEFT_OUT,
    )

    fun licenceStatus(spec: ModelSpec): LicenceStatus = licences[spec.id] ?: LicenceStatus.ALLOWED

    /** [job]'s candidates, best quality first, whatever their licence status. */
    fun candidates(job: OptimizerJob): List<ModelCandidate> = pool.getValue(job)

    /** The models that can be chosen for [useCase] ([ModelStore.choose]); empty for one the optimizer doesn't handle. */
    fun specsFor(useCase: UseCase): List<ModelSpec> = pool.values.flatten().filter { it.useCase == useCase }.map { it.spec }

    private val pool: Map<OptimizerJob, List<ModelCandidate>> = mapOf(
        // Ordered by the publishers' own scores (docs/developer/model-licences.md). PROVISIONAL between Gemma 4 E2B and
        // Qwen3.5 2B: two publishers' tables, and none for these quantized files.
        OptimizerJob.CHAT to listOf(
            ModelRegistry.largeChatModel, ModelRegistry.chatModel, ModelRegistry.mediumChatModel, ModelRegistry.compactChatModel,
        ).map {
            // The rule the app applies before it loads a chat model.
            ModelCandidate(
                it, UseCase.CHAT_ON_DEVICE, ModelLanguages.MULTILINGUAL, localMemoryRequirement(it.installedBytes), memoryIsEstimate = false,
            )
        },
        OptimizerJob.SPEAK_TO_ASSISTANT to whisper(UseCase.SPEAK_TO_ASSISTANT),
        // Only here (#175): turbo runs large v3's whole encoder on every clip, which short questions would wait for.
        // Estimate: the file plus what whisper.cpp's README lists for large beyond its file size (3.9 GB for 3.1 GB).
        OptimizerJob.TRANSCRIBE_RECORDINGS to listOf(
            ModelCandidate(ModelRegistry.whisperTurbo, UseCase.TRANSCRIBE_RECORDINGS, ModelLanguages.MULTILINGUAL, 1_400_000_000L),
        ) + whisper(UseCase.TRANSCRIBE_RECORDINGS),
        // PROVISIONAL ORDER: nobody has compared these voices by listening yet, so this is a placeholder and not a
        // finding. Replace it with the result of a blind listening test.
        OptimizerJob.READ_ALOUD to listOf(
            voice(ModelRegistry.kokoro, UseCase.READ_ALOUD, 2_200_000_000L),
            voice(ModelRegistry.supertonic, UseCase.VOICE_SUPERTONIC, 370_000_000L),
            voice(ModelRegistry.pocketTts, UseCase.VOICE_POCKET, 800_000_000L),
            voice(ModelRegistry.kittenMini, UseCase.VOICE_KITTEN_MINI, 520_000_000L),
            voice(ModelRegistry.piperKristin, UseCase.VOICE_PIPER, 220_000_000L),
            voice(ModelRegistry.kittenNano, UseCase.VOICE_KITTEN_NANO, 300_000_000L),
        ),
        // Music and speech in any language. Estimate: the chat rule (file size plus working memory); not measured.
        OptimizerJob.ISOLATE_PART to listOf(
            ModelCandidate(
                ModelRegistry.isolatePart, UseCase.ISOLATE_PART, ModelLanguages.MULTILINGUAL,
                localMemoryRequirement(ModelRegistry.isolatePart.installedBytes),
            ),
        ),
    )

    /**
     * Estimate: the memory whisper.cpp's README lists for the unquantized models (small 852 MB, base 388 MB), rounded up.
     * The `q5_1` files used here are smaller, so this errs on the high side.
     */
    private fun whisper(useCase: UseCase) = listOf(
        ModelCandidate(ModelRegistry.whisperSmall, useCase, ModelLanguages.MULTILINGUAL, 900_000_000L),
        ModelCandidate(ModelRegistry.whisperBase, useCase, ModelLanguages.MULTILINGUAL, 400_000_000L),
    )

    /**
     * Estimate: the memory each voice added in one run of the app's own voice comparison, plus half again. The app reads
     * English only, even with a model that knows more languages.
     */
    private fun voice(spec: ModelSpec, useCase: UseCase, freeMemoryBytes: Long) =
        ModelCandidate(spec, useCase, ModelLanguages.ENGLISH, freeMemoryBytes)
}
