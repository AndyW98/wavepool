package app.stillwater.ui.ai

import android.provider.Settings
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.speech.VoicePhase
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class VoiceWaveformTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `bars follow the level and stay within bounds`() {
        val quiet = waveformBars(WaveMode.LISTENING, 0.05f, 0.3f, reducedMotion = false)
        val loud = waveformBars(WaveMode.LISTENING, 0.9f, 0.3f, reducedMotion = false)
        assertEquals(WAVE_BARS, loud.size)
        assertTrue(loud.sum() > quiet.sum())
        assertTrue((quiet + loud).all { it in 0.08f..1f })
        // The middle bar is the tallest.
        val still = waveformBars(WaveMode.SPEAKING, 0.8f, 0f, reducedMotion = true)
        assertEquals(still.max(), still[WAVE_BARS / 2])
    }

    @Test fun `reduced motion keeps waiting still and removes the ripple`() {
        assertEquals(
            waveformBars(WaveMode.WAITING, 0f, 0.1f, reducedMotion = true),
            waveformBars(WaveMode.WAITING, 0f, 0.7f, reducedMotion = true),
        )
        assertTrue(
            waveformBars(WaveMode.WAITING, 0f, 0.1f, reducedMotion = false) !=
                waveformBars(WaveMode.WAITING, 0f, 0.35f, reducedMotion = false),
        )
        assertEquals(
            waveformBars(WaveMode.LISTENING, 0.5f, 0.1f, reducedMotion = true),
            waveformBars(WaveMode.LISTENING, 0.5f, 0.6f, reducedMotion = true),
        )
    }

    @Test fun `each mode is announced`() {
        val mode = mutableStateOf(WaveMode.LISTENING)
        compose.setContent { StillwaterTheme(Palettes.default) { VoiceWaveform(mode.value, 0.4f) } }
        compose.onNodeWithContentDescription("Listening").assertIsDisplayed()
        mode.value = WaveMode.SPEAKING
        compose.onNodeWithContentDescription("Speaking").assertIsDisplayed()
        mode.value = WaveMode.WAITING
        compose.onNodeWithContentDescription("Thinking").assertIsDisplayed()
    }

    @Test fun `it renders with system animations off`() {
        Settings.Global.putFloat(
            ApplicationProvider.getApplicationContext<android.content.Context>().contentResolver,
            Settings.Global.ANIMATOR_DURATION_SCALE, 0f,
        )
        compose.setContent { StillwaterTheme(Palettes.default) { VoiceWaveform(WaveMode.WAITING, 0f) } }
        compose.onNodeWithContentDescription("Thinking").assertIsDisplayed()
    }

    @Test fun `voice mode shows the waveform for each phase and its controls`() {
        val phase = mutableStateOf(VoicePhase.LISTENING)
        var finished = 0
        var silenced = 0
        var stopped = 0
        var ended = 0
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                VoiceModeBar(phase.value, 0.5f, 0.2f, { finished++ }, { silenced++ }, { stopped++ }, { ended++ })
            }
        }
        compose.onNodeWithContentDescription("Listening").assertIsDisplayed()
        compose.onNodeWithText("Done talking").performClick()
        assertEquals(1, finished)

        phase.value = VoicePhase.THINKING
        compose.onNodeWithContentDescription("Thinking").assertIsDisplayed()
        compose.onNodeWithText("Thinking…").assertExists()
        // Nothing is spoken yet: only the task can be stopped.
        compose.onNodeWithText("Stop speaking").assertDoesNotExist()
        compose.onNodeWithText("Stop task").assertIsDisplayed()

        phase.value = VoicePhase.SPEAKING
        compose.onNodeWithContentDescription("Speaking").assertIsDisplayed()
        compose.onNodeWithText("Stop speaking").performClick()
        assertEquals(1 to 0, silenced to stopped)
        compose.onNodeWithText("Stop task").performClick()
        assertEquals(1 to 0, silenced to stopped)
        compose.onNodeWithText("Keep running").performClick()
        compose.onNodeWithText("Stop task").performClick()
        compose.onNodeWithText("Stop").performClick()
        assertEquals(1 to 1, silenced to stopped)

        phase.value = VoicePhase.WAITING_FOR_APPROVAL
        compose.onNodeWithText("Waiting for your approval…").assertIsDisplayed()
        compose.onNodeWithText("Stop speaking").assertDoesNotExist()
        compose.onNodeWithText("Stop task").assertIsDisplayed()
        compose.onNodeWithText("End voice mode").performClick()
        assertEquals(1, ended)
    }

    @Test fun `voice mode shows the live transcript and what waits to be sent`() {
        var finished = 0
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                VoiceModeBar(
                    VoicePhase.THINKING, 0.5f, 0f, { finished++ }, {}, {}, {},
                    heard = "and only the PDFs", queued = listOf("rename them", "by date"),
                )
            }
        }
        compose.onNodeWithText("“and only the PDFs”").assertIsDisplayed()
        compose.onNodeWithText("Sends when the reply is done: “rename them by date”").assertIsDisplayed()
        compose.onNodeWithText("Stop task").assertIsDisplayed()
        // While you talk over a reply you can still end your words at once.
        compose.onNodeWithText("Done talking").performClick()
        assertEquals(1, finished)
    }

    @Test fun `after stop speaking voice mode says the task keeps running`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                VoiceModeBar(VoicePhase.THINKING, 0f, 0f, {}, {}, {}, {}, speechStopped = true)
            }
        }
        compose.onNodeWithText("Speech stopped. The task keeps running; the reply stays in the chat.").assertIsDisplayed()
        compose.onNodeWithText("Stop task").assertIsDisplayed()
    }
}
