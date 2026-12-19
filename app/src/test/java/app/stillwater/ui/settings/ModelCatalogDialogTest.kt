package app.stillwater.ui.settings

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import app.stillwater.ai.provider.AiModel
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ModelCatalogDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `searching a large list by name and ID keeps the saved selection until a row is picked`() {
        val current = AiModel("provider/current", "Current model")
        val target = AiModel("provider/vision-500", "Vision Large")
        val models = listOf(current) + (1..499).map { AiModel("provider/model-$it") } + target
        var picked: AiModel? = null
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                ModelCatalogDialog(models, current.id, loading = false, error = null, onDismiss = {}) { picked = it }
            }
        }

        compose.onNodeWithText("Search models").performTextReplacement("nothing-matches")
        compose.onNodeWithText("No matching models").assertExists()
        assertNull(picked)

        compose.onNodeWithText("Search models").performTextReplacement("Large vision-500")
        compose.onNodeWithText("Vision Large").performClick()
        assertEquals(target, picked)
    }
}
