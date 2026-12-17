package app.stillwater.ui.ai

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import app.stillwater.ai.provider.ContextCut
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ContextCutNoticeTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `says what was cut to fit the on-device model`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) { ContextCutNotice(ContextCut(summarisedMessages = 6, shortenedMessages = 1)) }
        }
        compose.onNodeWithTag(CONTEXT_CUT_NOTICE_TAG).assertExists()
        compose.onNodeWithText(
            "To fit the on-device model, 6 earlier messages were summarised and 1 long file or result was shortened.",
        ).assertExists()
    }
}
