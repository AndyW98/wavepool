package app.stillwater.ai

import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AiSettingsTest {
    private val context get() = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test fun `AI is off by default`() {
        assertFalse(AiSettings(context).enabled.value)
    }

    @Test fun `toggling persists across a new instance`() {
        val first = AiSettings(context)
        first.setEnabled(true)
        assertTrue(first.enabled.value)
        assertTrue(AiSettings(context).enabled.value)
        first.setEnabled(false)
        assertFalse(AiSettings(context).enabled.value)
    }

    @Test fun `the ElevenLabs voice and model persist across a new instance`() {
        val settings = AiSettings(context)
        assertEquals(null, settings.speech.value.elevenLabsVoice)
        assertEquals(app.stillwater.ai.speech.DEFAULT_ELEVENLABS_MODEL, settings.speech.value.elevenLabsModel)
        settings.setSpeech(settings.speech.value.copy(
            output = app.stillwater.ai.speech.SpeechBackend.ELEVENLABS, elevenLabsVoice = "voice1", elevenLabsModel = "eleven_v3",
        ))
        val again = AiSettings(context).speech.value
        assertEquals(app.stillwater.ai.speech.SpeechBackend.ELEVENLABS, again.output)
        assertEquals("voice1", again.elevenLabsVoice)
        assertEquals("eleven_v3", again.elevenLabsModel)
        settings.setSpeech(app.stillwater.ai.speech.SpeechSettings())
    }

    @Test fun `the on-device voice and each model's last voice persist across a new instance`() {
        val settings = AiSettings(context)
        val chosen = app.stillwater.ai.speech.SpeechSettings(
            onDeviceVoice = "voice-kitten-nano/Leo", onDeviceVoices = mapOf("read-aloud" to "bf_emma", "voice-piper" to "voice-piper/kristin"),
        )
        settings.setSpeech(chosen)
        assertEquals(chosen, AiSettings(context).speech.value)
        settings.setSpeech(app.stillwater.ai.speech.SpeechSettings())
    }

    @Test fun `custom instructions default empty and persist across a new instance`() {
        val first = AiSettings(context)
        assertEquals("", first.customInstructions.value)
        first.setCustomInstructions("Be terse.")
        assertEquals("Be terse.", first.customInstructions.value)
        assertEquals("Be terse.", AiSettings(context).customInstructions.value)
    }

    @Test fun `the browser home page defaults to Google, accepts web addresses and persists`() {
        val settings = AiSettings(context)
        assertEquals("https://www.google.com/", settings.browserHomePage.value)
        assertTrue(settings.setBrowserHomePage(" en.wikipedia.org "))
        assertEquals("https://en.wikipedia.org/", AiSettings(context).browserHomePage.value)
        assertFalse(settings.setBrowserHomePage("file:///sdcard/page.html"))
        assertFalse(settings.setBrowserHomePage("not an address"))
        assertEquals("https://en.wikipedia.org/", settings.browserHomePage.value)
        assertTrue(settings.setBrowserHomePage(""))
        assertEquals("https://www.google.com/", AiSettings(context).browserHomePage.value)
    }

    @Test fun `the old global sandbox switches are gone and only read to seed the Default sandbox`() {
        val names = AiSettings::class.java.methods.map { it.name }
        for (removed in listOf("getSandboxEnabled", "setSandboxEnabled", "getSandboxNetworkEnabled", "setSandboxNetworkEnabled")) {
            assertFalse("$removed is still public", removed in names)
        }
        val settings = AiSettings(context)
        assertFalse(settings.legacyPythonSandbox)
        assertFalse(settings.legacySandboxNetwork)
        // Values stored by an older version are still read, so the Default sandbox keeps what was allowed.
        context.getSharedPreferences("ai", android.content.Context.MODE_PRIVATE).edit()
            .putBoolean("sandbox", true).putBoolean("sandbox_network", true).commit()
        val upgraded = AiSettings(context)
        assertTrue(upgraded.legacyPythonSandbox)
        assertTrue(upgraded.legacySandboxNetwork)
        upgraded.forgetLegacySandboxSwitches()
        assertFalse(AiSettings(context).legacyPythonSandbox)
        assertFalse(AiSettings(context).legacySandboxNetwork)
    }
}
