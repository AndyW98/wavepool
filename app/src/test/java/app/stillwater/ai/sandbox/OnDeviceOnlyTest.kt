package app.stillwater.ai.sandbox

import app.stillwater.ai.data.AiConnectionEntity
import app.stillwater.ai.data.AiProviderType
import app.stillwater.ai.provider.AiProvider
import app.stillwater.ai.provider.AiRequest
import app.stillwater.ai.speech.SpeechBackend
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OnDeviceOnlyTest {
    private fun connection(id: String, type: AiProviderType, default: Boolean = false, created: Long = 1) =
        AiConnectionEntity(id, id, type, "https://example.invalid/v1", "m", null, isDefault = default, createdAt = created)

    private val cloud = connection("cloud", AiProviderType.OPENAI_COMPATIBLE, default = true)
    private val phone = connection("phone", AiProviderType.ON_DEVICE, created = 5)
    private val older = connection("older", AiProviderType.ON_DEVICE, created = 2)

    private fun provider(local: Boolean) = object : AiProvider {
        override val onDevice = local
        override suspend fun listModels() = emptyList<String>()
        override fun chat(request: AiRequest) = emptyFlow<Nothing>()
    }

    @Test fun `new and existing sandboxes start with it off`() {
        assertFalse(SandboxSettings.ALL_OFF.onDeviceOnly)
        assertFalse(SandboxSettings.ALL_ON.onDeviceOnly)
        assertFalse(Sandboxes.seedDefault(pythonEnabled = true, pythonNetwork = true).onDeviceOnly)
        assertFalse(SandboxEntity("s", "S", "s", 0, 0).onDeviceOnly)
    }

    @Test fun `without the setting the chat's own connection is used, cloud or not`() {
        assertEquals(cloud, OnDeviceOnly.connectionFor(cloud, listOf(cloud, phone), onDeviceOnly = false))
        assertNull(OnDeviceOnly.connectionFor(null, listOf(cloud, phone), onDeviceOnly = false))
        assertTrue(OnDeviceOnly.allows(false, cloud))
        assertTrue(OnDeviceOnly.allows(false, provider(local = false)))
    }

    @Test fun `with the setting only an on-device connection is chosen, never the cloud`() {
        assertEquals(phone, OnDeviceOnly.connectionFor(phone, listOf(cloud, older, phone), onDeviceOnly = true))
        assertEquals("oldest on-device", older, OnDeviceOnly.connectionFor(cloud, listOf(cloud, phone, older), onDeviceOnly = true))
        val localDefault = phone.copy(isDefault = true)
        assertEquals(localDefault, OnDeviceOnly.connectionFor(cloud, listOf(cloud, older, localDefault), onDeviceOnly = true))
        assertNull("no fallback to the cloud", OnDeviceOnly.connectionFor(cloud, listOf(cloud), onDeviceOnly = true))
        assertNull(OnDeviceOnly.connectionFor(null, emptyList(), onDeviceOnly = true))
        assertFalse(OnDeviceOnly.allows(true, cloud))
        assertTrue(OnDeviceOnly.allows(true, phone))
    }

    @Test fun `providers are on-device only when they say so`() {
        assertFalse(OnDeviceOnly.allows(true, provider(local = false)))
        assertTrue(OnDeviceOnly.allows(true, provider(local = true)))
        val unmarked = object : AiProvider {
            override suspend fun listModels() = emptyList<String>()
            override fun chat(request: AiRequest) = emptyFlow<Nothing>()
        }
        assertFalse("a provider that doesn't say fails closed", OnDeviceOnly.allows(true, unmarked))
    }

    @Test fun `only speech on this device is allowed`() {
        for (listening in listOf(true, false)) {
            for (backend in SpeechBackend.entries) assertNull(OnDeviceOnly.speechRefusal(false, backend, listening))
            assertNull(OnDeviceOnly.speechRefusal(true, SpeechBackend.OFF, listening))
            assertNull(OnDeviceOnly.speechRefusal(true, SpeechBackend.ON_DEVICE, listening))
            assertNotNull(OnDeviceOnly.speechRefusal(true, SpeechBackend.SERVER, listening))
            assertNotNull(OnDeviceOnly.speechRefusal(true, SpeechBackend.ANDROID, listening))
        }
    }
}
