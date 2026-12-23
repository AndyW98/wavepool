package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stillwater.ai.models.ModelState
import app.stillwater.ai.models.UseCase
import app.stillwater.ai.speech.OnDeviceVoice
import app.stillwater.ai.speech.OnDeviceVoices
import app.stillwater.ai.speech.VOICE_SAMPLE
import app.stillwater.ai.speech.VoiceMeasurement
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h1600dp-port-mdpi")
class OnDeviceVoicePickerTest {
    @get:Rule val compose = createComposeRule()

    private val ready = ModelState.Ready(File("m"), false)
    private val kokoro = OnDeviceVoice(UseCase.READ_ALOUD, "am_michael")
    private val kitten = OnDeviceVoice(UseCase.VOICE_KITTEN_NANO, "Luna")

    private fun show(
        state: ModelState,
        chosen: OnDeviceVoice = kokoro,
        loadVoices: suspend () -> List<String> = { listOf("am_michael", "af_bella") },
        speak: suspend (String, String, () -> Unit) -> Unit = { _, _, _ -> },
        onSetUp: () -> Unit = {},
        onDelete: () -> Unit = {},
        termsAccepted: () -> Boolean = { true },
    ) = compose.setContent {
        StillwaterTheme(Palettes.default) {
            Column { OnDeviceVoicePicker(chosen, true, state, loadVoices, speak, onSetUp, {}, onDelete, {}, termsAccepted) }
        }
    }

    @Test fun `before set up the button offers Set up instead of Test and shows the chosen voice by name`() {
        var setUp = 0
        show(ModelState.Missing, onSetUp = { setUp++ })
        compose.onNodeWithText("Voice · Michael · American English, male").assertExists()
        compose.onNodeWithText("Test").assertDoesNotExist()
        compose.onNodeWithText("Set up Kokoro").performClick()
        assertEquals(1, setUp)
    }

    @Test fun `a voice with terms of its own is set up only once they are accepted`() {
        var setUp = 0
        show(ModelState.Missing, OnDeviceVoices.all.first { it.useCase == UseCase.VOICE_SUPERTONIC }.let { OnDeviceVoice(it.useCase, it.defaultVoice) },
            onSetUp = { setUp++ }, termsAccepted = { false })
        compose.onNodeWithText("Set up Supertonic 3").performClick()
        compose.onNodeWithText("You agree not to use the Model", substring = true).assertExists()
        compose.onNodeWithText("Not now").performClick()
        assertEquals(0, setUp)
        compose.onNodeWithText("Set up Supertonic 3").performClick()
        compose.onNodeWithText("Accept and set up").performClick()
        assertEquals(1, setUp)
    }

    @Test fun `a failed set up says why and can be tried again`() {
        show(ModelState.Failed("Not enough space"), kitten)
        compose.onNodeWithText("Not enough space").assertExists()
        compose.onNodeWithText("Set up KittenTTS Nano").assertExists()
    }

    @Test fun `the drop-down rows show readable names for the known list and the model's own list`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) { Column { VoiceMenuItems(OnDeviceVoices.of(UseCase.READ_ALOUD), null) {} } }
        }
        compose.onNodeWithText("Michael · American English, male").assertExists()
        compose.onNodeWithText("Emma · British English, female").assertExists()
        compose.onNodeWithText("af_heart").assertDoesNotExist()
    }

    @Test fun `picking a row reports the voice's key`() {
        val picked = mutableListOf<String>()
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                Column {
                    VoiceMenuItems(OnDeviceVoices.of(UseCase.READ_ALOUD), listOf("am_michael", "af_bella")) { picked += it }
                    VoiceMenuItems(OnDeviceVoices.of(UseCase.VOICE_KITTEN_NANO), null) { picked += it }
                }
            }
        }
        compose.onNodeWithText("Emma · British English, female").assertDoesNotExist()
        compose.onNodeWithText("Bella · American English, female").performClick()
        compose.onNodeWithText("Luna · female").performClick()
        assertEquals(listOf("af_bella", "voice-kitten-nano/Luna"), picked)
    }

    @Test fun `the model rows say what is on the phone and what still has to be downloaded`() {
        val picked = mutableListOf<UseCase>()
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                Column {
                    VoiceModelMenuItems(UseCase.READ_ALOUD, mapOf(UseCase.READ_ALOUD to ready, UseCase.VOICE_PIPER to ModelState.Downloading(0.2f))) { picked += it }
                }
            }
        }
        compose.onNodeWithText("On this phone").assertExists()
        compose.onNodeWithText("Setting up").assertExists()
        compose.onNodeWithText("120 MB download").assertExists()
        compose.onNodeWithText("Supertonic 3").performClick()
        assertEquals(listOf(UseCase.VOICE_SUPERTONIC), picked)
    }

    @Test fun `a model with a fixed list of voices isn't loaded to show them`() {
        var loads = 0
        show(ready, kitten, loadVoices = { loads++; emptyList() })
        compose.onNodeWithText("Voice · Luna · female").assertExists()
        assertEquals(0, loads)
    }

    @Test fun `Test speaks the sample with the selected voice, shows loading then speaking, and cancel stops it`() {
        val spoken = mutableListOf<Pair<String, String>>()
        val gate = CompletableDeferred<Unit>()
        var cancelled = false
        show(ready, kitten, speak = { text, voice, onPlaying ->
            spoken += text to voice
            try {
                gate.await() // the model is loading
                onPlaying()
                CompletableDeferred<Unit>().await() // speaking until cancelled
            } catch (e: kotlinx.coroutines.CancellationException) {
                cancelled = true
                throw e
            }
        })
        compose.onNodeWithText("Test").performClick()
        compose.onNodeWithText("Loading…").assertExists()
        assertEquals(listOf(VOICE_SAMPLE to "voice-kitten-nano/Luna"), spoken)
        compose.runOnIdle { gate.complete(Unit) }
        compose.onNodeWithText("Speaking…").assertExists()
        compose.onNodeWithText("Speaking…").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Test").assertExists()
        assertEquals(true, cancelled)
    }

    @Test fun `deleting a model asks first`() {
        var deleted = 0
        show(ready, kitten, onDelete = { deleted++ })
        compose.onNodeWithText("Delete KittenTTS Nano").performClick()
        assertEquals(0, deleted)
        compose.onNodeWithText("Delete").performClick()
        assertEquals(1, deleted)
    }

    @Test fun `the comparison plays one voice at a time and keeps each result`() {
        val gate = CompletableDeferred<Unit>()
        val played = mutableListOf<OnDeviceVoice>()
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                Column {
                    VoiceComparison(
                        listOf(kokoro, kitten), true,
                        play = { voice, onPlaying -> played += voice; onPlaying(); gate.await() },
                        measure = { voice ->
                            if (voice == kitten) throw IOException("The voice model is damaged.")
                            VoiceMeasurement(voice, 1_000, 500, 400, 1_200, 4_000, emptyList())
                        },
                    )
                }
            }
        }
        compose.onNodeWithText("Play Kokoro").assertDoesNotExist()
        compose.onNodeWithText("Compare voices ›").performClick()
        compose.onNodeWithText("Play Kokoro").performClick()
        compose.onNodeWithText("Speaking…").assertExists()
        compose.onNodeWithText("Play KittenTTS Nano").assertIsNotEnabled()
        compose.runOnIdle { gate.complete(Unit) }
        assertEquals(listOf(kokoro), played)

        compose.onNodeWithText("Copy results").assertDoesNotExist()
        compose.onNodeWithText("Measure all").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("First sound 1.5 s (0.4 s once loaded) · 0.30× real time").assertExists()
        compose.onNodeWithText("The voice model is damaged.").assertExists()
        compose.onNodeWithText("Copy results").assertExists()
    }
}
