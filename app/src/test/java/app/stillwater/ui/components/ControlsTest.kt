package app.stillwater.ui.components

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.dp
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
@Config(sdk = [35], qualifiers = "w1280dp-h2000dp-mdpi")
class ControlsTest {
    @get:Rule val compose = createComposeRule()

    private fun hasRole(role: Role) = SemanticsMatcher.expectValue(SemanticsProperties.Role, role)

    @Test fun `segmented control is a group of radio buttons that selects on tap`() {
        val picked = mutableListOf<Int>()
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                var seconds by remember { mutableStateOf(10) }
                SwSegmented(listOf(5, 10, 15), seconds, { seconds = it; picked += it }, label = { "${it}s" }, contentDescription = "Skip")
            }
        }
        compose.onNodeWithText("10s").assertIsSelected().assert(hasRole(Role.RadioButton))
        compose.onNodeWithText("5s").assertIsNotSelected()
        compose.onNodeWithText("15s").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("15s").assertIsSelected()
        compose.onNodeWithText("10s").assertIsNotSelected()
        assertEquals(listOf(15), picked)
        compose.onNodeWithContentDescription("Skip").assertExists()
    }

    @Test fun `segments keep a 48dp touch target`() {
        compose.setContent {
            StillwaterTheme(Palettes.Daylight) { SwSegmented(listOf("A", "B"), "A", {}, label = { it }) }
        }
        compose.onNodeWithText("A").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    }

    @Test fun `a disabled segmented control ignores taps`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) { SwSegmented(listOf("A", "B"), "A", {}, label = { it }, enabled = false) }
        }
        compose.onNodeWithText("B").assertIsNotEnabled()
    }

    @Test fun `select shows label and value, opens a menu and checks the current choice`() {
        val picked = mutableListOf<String>()
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                var quality by remember { mutableStateOf("Best") }
                SwSelect(listOf("Best", "720p", "480p"), quality, { quality = it; picked += it }, optionLabel = { it }, label = "Quality")
            }
        }
        val anchor = compose.onNodeWithText("Quality · Best")
        anchor.assert(hasRole(Role.DropdownList))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Collapsed"))
            .assertHeightIsAtLeast(48.dp)
        anchor.performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Quality · Best").assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Expanded"))
        compose.onNodeWithText("Best").assertIsSelected()
        compose.onNodeWithText("720p").assertIsNotSelected().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        compose.onNodeWithText("Quality · 720p").assertExists()
        compose.onAllNodesWithText("480p").assertCountEquals(0) // menu closed
        assertEquals(listOf("720p"), picked)
    }

    @Test fun `a disabled select does not open`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) { SwSelect(listOf("A", "B"), "A", {}, optionLabel = { it }, enabled = false) }
        }
        compose.onNodeWithText("A").assertIsNotEnabled()
    }

    @Test fun `toggle row is one switch for TalkBack and toggles from anywhere on the row`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                var on by remember { mutableStateOf(false) }
                Column { SwToggleRow("Wi-Fi only", "Wait for Wi-Fi.", on, onChange = { on = it }) }
            }
        }
        val row = compose.onNodeWithText("Wi-Fi only")
        row.assert(hasRole(Role.Switch)).assertIsOff().assertHeightIsAtLeast(48.dp)
        compose.onNodeWithText("Wait for Wi-Fi.").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("Wi-Fi only").assertIsOn()
    }

    @Test fun `menu items mark only choices as selected`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                Column {
                    SwMenuItem("Chosen", onClick = {}, selected = true)
                    SwMenuItem("Other", onClick = {}, selected = false, supporting = "Why")
                    SwMenuItem("Action", onClick = {})
                }
            }
        }
        compose.onNodeWithText("Chosen").assertIsSelected()
        compose.onNodeWithText("Other").assertIsNotSelected()
        compose.onNodeWithText("Why").assertExists()
        val action = compose.onNodeWithText("Action").fetchSemanticsNode()
        assertTrue(SemanticsProperties.Selected !in action.config)
    }
}
