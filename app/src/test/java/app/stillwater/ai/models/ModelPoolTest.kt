package app.stillwater.ai.models

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModelPoolTest {
    private val all = OptimizerJob.entries.flatMap(ModelPool::candidates)

    @Test fun `every job has candidates and every use case's default is one of them`() {
        OptimizerJob.entries.forEach { assertTrue(it.name, ModelPool.candidates(it).isNotEmpty()) }
        (UseCase.entries - UseCase.LIVE_SPEECH).forEach {
            assertTrue(it.id, ModelRegistry.defaultFor(it) in ModelPool.specsFor(it))
        }
        assertEquals(emptyList<ModelSpec>(), ModelPool.specsFor(UseCase.LIVE_SPEECH))
        assertTrue(ModelRegistry.all.containsAll(all.map { it.spec }))
    }

    @Test fun `the best models come first, and only recordings can use Whisper turbo`() {
        assertEquals(
            listOf(ModelRegistry.largeChatModel, ModelRegistry.chatModel, ModelRegistry.mediumChatModel, ModelRegistry.compactChatModel),
            ModelPool.specsFor(UseCase.CHAT_ON_DEVICE),
        )
        val both = listOf(ModelRegistry.whisperSmall, ModelRegistry.whisperBase)
        assertEquals(both, ModelPool.specsFor(UseCase.SPEAK_TO_ASSISTANT))
        assertEquals(listOf(ModelRegistry.whisperTurbo) + both, ModelPool.specsFor(UseCase.TRANSCRIBE_RECORDINGS))
    }

    @Test fun `the added candidates are allowed and never a default`() {
        val added = listOf(ModelRegistry.largeChatModel, ModelRegistry.mediumChatModel, ModelRegistry.whisperTurbo)
        val defaults = UseCase.entries.map(ModelRegistry::defaultFor) +
            listOf(2_000_000_000L, 6_000_000_000L, 7_400_000_000L, 12_000_000_000L, 24_000_000_000L).map(ModelRegistry::chatForMemory)
        added.forEach {
            assertEquals(it.id, LicenceStatus.ALLOWED, ModelPool.licenceStatus(it))
            assertTrue(it.id, it !in defaults)
        }
    }

    @Test fun `voices install under their own use cases and only read English`() {
        val voices = ModelPool.candidates(OptimizerJob.READ_ALOUD)
        assertEquals(UseCase.entries.filter { it.extraVoice || it == UseCase.READ_ALOUD }.toSet(), voices.map { it.useCase }.toSet())
        voices.forEach {
            assertEquals(ModelRegistry.defaultFor(it.useCase), it.spec)
            assertEquals(ModelLanguages.ENGLISH, it.languages)
        }
    }

    @Test fun `licence statuses until the licences are cleared`() {
        fun with(status: LicenceStatus) = all.filter { it.licenceStatus == status }.map { it.spec }.toSet()
        assertEquals(setOf(ModelRegistry.supertonic), with(LicenceStatus.NEEDS_ACCEPTANCE))
        assertEquals(setOf(ModelRegistry.kittenNano, ModelRegistry.kittenMini, ModelRegistry.piperKristin), with(LicenceStatus.LEFT_OUT))
    }

    @Test fun `chat needs the free memory the app checks before loading, and the rest are estimates`() {
        assertEquals(listOf(5_922_941_280L, 4_117_516_256L, 2_048_835_840L, 1_500_000_000L), ModelPool.candidates(OptimizerJob.CHAT).map { it.freeMemoryBytes })
        all.forEach {
            assertEquals(it.spec.id, it.useCase != UseCase.CHAT_ON_DEVICE, it.memoryIsEstimate)
            assertTrue(it.spec.id, it.freeMemoryBytes > 0)
        }
    }
}
