package app.stillwater.ui.ai

import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.assertCountEquals
import app.stillwater.ai.harness.ExecutionHostEntity
import app.stillwater.ai.sandbox.NewSandboxConfig
import app.stillwater.ai.sandbox.PhoneControlGrant
import app.stillwater.ai.sandbox.SandboxLibraryAccess
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ui.settings.SECTION_FILES
import app.stillwater.ui.settings.SECTION_NETWORK
import app.stillwater.ui.settings.SECTION_PHONE
import app.stillwater.ui.settings.SECTION_WHERE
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
@Config(sdk = [35], qualifiers = "w411dp-h891dp-mdpi")
class NewSandboxDialogTest {
    @get:Rule val compose = createComposeRule()

    private var created: Pair<String, NewSandboxConfig>? = null

    private fun show(hosts: List<ExecutionHostEntity> = emptyList()) = compose.setContent {
        StillwaterTheme(Palettes.default) {
            NewSandboxDialogContent(emptyList(), hosts, browserSupported = true, onDismiss = {}) { n, c -> created = n to c }
        }
    }

    @Test fun `a quick create needs only a name and gets every default`() {
        show()
        compose.onNodeWithText("Create").assertIsNotEnabled()
        compose.onNodeWithText("Name").performTextInput("  Quick ")
        compose.onNodeWithText("Create").assertIsEnabled().performClick()
        assertEquals("Quick", created!!.first)
        assertEquals(NewSandboxConfig(), created!!.second)
    }

    @Test fun `options are collapsed until opened, then show every section`() {
        show()
        for (section in listOf(SECTION_WHERE, SECTION_FILES, SECTION_NETWORK, SECTION_PHONE)) {
            compose.onNodeWithText(section).assertDoesNotExistCompat()
        }
        compose.onNodeWithText("▸ $OPTIONS").performClick()
        for (section in listOf(SECTION_WHERE, SECTION_FILES, SECTION_NETWORK, SECTION_PHONE)) {
            compose.onAllNodes(hasText(section)).assertCountEquals(if (section == SECTION_PHONE) 2 else 1)
        }
        compose.onNodeWithText("Default model", substring = true).assertExists()
        compose.onNodeWithText("Run code").assertExists()
        compose.onNodeWithText("Browser").assertExists()
        compose.onNodeWithText("On-device model only").assertExists()
    }

    @Test fun `chosen settings are passed to create`() {
        show()
        compose.onNodeWithText("Name").performTextInput("Custom")
        compose.onNodeWithText("▸ $OPTIONS").performClick()
        compose.onNodeWithText("Read only").performScrollTo().performClick()
        compose.onNodeWithText("Read and act").performScrollTo().performClick()
        compose.onAllNodes(hasText("On"))[1].performScrollTo().performClick() // Network's (Run code's comes first)
        compose.onNodeWithText("Create").performClick()
        val config = created!!.second
        assertEquals(SandboxLibraryAccess.READ_ONLY, config.settings.libraryAccess)
        assertEquals(PhoneControlGrant.READ_AND_ACT, config.settings.phoneControl)
        assertEquals(SandboxSwitch.ON, config.settings.network)
        assertNull(config.target)
    }

    @Test fun `Runs on is disabled with a reason when no host is paired`() {
        show()
        compose.onNodeWithText("▸ $OPTIONS").performClick()
        compose.onNodeWithText(NO_HOST_REASON).performScrollTo().assertExists()
        compose.onNodeWithText("Runs on", substring = true).assertIsNotEnabled()
    }

    private fun androidx.compose.ui.test.SemanticsNodeInteraction.assertDoesNotExistCompat() = assertDoesNotExist()
}
