package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.OpenSourceNotices
import app.stillwater.ai.models.UseCase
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
class LicencesTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `notices list the bundled engines and the offered models with their licences`() {
        assertEquals(listOf("ggml", "BSRoformer.cpp", "whisper.cpp", "llama.cpp", "sherpa-onnx", "ONNX Runtime", "TTS.cpp"), OpenSourceNotices.engines.map { it.name })
        val models = OpenSourceNotices.models()
        assertEquals(
            listOf(ModelRegistry.isolatePart.name, ModelRegistry.whisperBase.name, ModelRegistry.whisperSmall.name, ModelRegistry.kokoro.name, ModelRegistry.chatModel.name, ModelRegistry.liveSpeech.name) +
                UseCase.entries.filter { it.extraVoice }.map { ModelRegistry.defaultFor(it).name } +
                listOf(ModelRegistry.compactChatModel, ModelRegistry.largeChatModel, ModelRegistry.mediumChatModel, ModelRegistry.whisperTurbo).map { it.name } +
                listOf("English pronunciation list", "English text rules", "Alba McKenna's voice"),
            models.map { it.name },
        )
        assertEquals(
            listOf("MIT", "MIT", "MIT", "Apache-2.0", "Apache-2.0", "Apache-2.0") +
                listOf("Apache-2.0", "Apache-2.0", "OpenRAIL-M", "CC BY 4.0", "Public domain data") +
                listOf("Apache-2.0", "Apache-2.0", "Apache-2.0", "MIT") + listOf("Licence not stated", "Apache-2.0", "CC BY 4.0"),
            models.map { it.licence },
        )
        assertTrue(models.all { it.url.startsWith("https://") })
        assertTrue(models[2].detail.startsWith("For: Speak to the assistant, Transcribe recordings"))
        assertTrue(models.single { it.name == ModelRegistry.whisperTurbo.name }.detail.startsWith("For: Transcribe recordings ·"))
    }

    @Test fun `the licences open from About`() {
        compose.setContent { StillwaterTheme(Palettes.default) { Column { OpenSourceLicences() } } }
        compose.onNodeWithText("whisper.cpp · MIT").assertDoesNotExist()
        compose.onNodeWithText("Open-source licences ›").performClick()
        compose.onNodeWithText("whisper.cpp · MIT").assertExists()
        compose.onNodeWithText("Whisper small (q5_1) · MIT").assertExists()
    }
}
