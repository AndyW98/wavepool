package app.stillwater.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stillwater.ai.models.ModelRegistry
import app.stillwater.ai.models.OpenSourceNotices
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
            listOf(ModelRegistry.isolatePart.name, ModelRegistry.whisperBase.name, ModelRegistry.whisperSmall.name, ModelRegistry.kokoro.name, ModelRegistry.chatModel.name, ModelRegistry.liveSpeech.name, ModelRegistry.compactChatModel.name),
            models.map { it.name },
        )
        assertEquals(listOf("MIT", "MIT", "MIT", "Apache-2.0", "Apache-2.0", "Apache-2.0", "Apache-2.0"), models.map { it.licence })
        assertTrue(models.all { it.url.startsWith("https://") })
        assertTrue(models[2].detail.startsWith("For: Transcribe recordings"))
    }

    @Test fun `the licences open from About`() {
        compose.setContent { StillwaterTheme(Palettes.default) { Column { OpenSourceLicences() } } }
        compose.onNodeWithText("whisper.cpp · MIT").assertDoesNotExist()
        compose.onNodeWithText("Open-source licences ›").performClick()
        compose.onNodeWithText("whisper.cpp · MIT").assertExists()
        compose.onNodeWithText("Whisper small (q5_1) · MIT").assertExists()
    }
}
