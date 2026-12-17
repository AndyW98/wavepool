package app.stillwater.ui.settings

import androidx.compose.material3.windowsizeclass.WindowWidthSizeClass
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import app.stillwater.StillwaterApp
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w1280dp-h900dp-land-mdpi")
class SettingsPagesTest {
    @get:Rule val compose = createComposeRule()
    private val container get() = ApplicationProvider.getApplicationContext<StillwaterApp>().container

    @After fun reset() {
        container.aiSettings.setEnabled(false)
        container.settingsPrefs.setLastPage(SettingsPage.General)
    }

    private fun show(width: WindowWidthSizeClass, page: SettingsPage? = null) = compose.setContent {
        StillwaterTheme(Palettes.default) { SettingsScreen(onBack = {}, widthClass = width, page = page) }
    }

    private fun assertPage(vararg present: String, absent: List<String> = emptyList()) {
        present.forEach { compose.onNodeWithText(it).assertExists() }
        absent.forEach { compose.onNodeWithText(it).assertDoesNotExist() }
    }

    @Test fun `compact width shows every page as a tab and opens on General`() {
        container.settingsPrefs.setLastPage(SettingsPage.General)
        show(WindowWidthSizeClass.Compact)
        SettingsPage.entries.forEach { compose.onNodeWithText(it.title).assertExists() }
        assertPage("APPEARANCE", "PRIVACY", absent = listOf("PLAYBACK", "BACKUP & RESTORE"))
    }

    @Test fun `expanded width lists the pages beside the page`() {
        show(WindowWidthSizeClass.Expanded)
        SettingsPage.entries.forEach { compose.onNodeWithText(it.title).assertExists() }
        assertPage("APPEARANCE", absent = listOf("PLAYBACK"))
        compose.onNodeWithText("Library & playback").performClick()
        assertPage("PLAYBACK", "NOTES", "WATCHED FOLDERS", "LIBRARY STORAGE", absent = listOf("APPEARANCE"))
    }

    @Test fun `switching pages shows each page's sections`() {
        show(WindowWidthSizeClass.Compact)
        compose.onNodeWithText("Devices").performClick()
        assertPage("YOUR DEVICES", "ADD A DEVICE", absent = listOf("APPEARANCE"))
        compose.onNodeWithText("Downloads").performClick()
        assertPage("LINK DOWNLOADER", absent = listOf("YOUR DEVICES"))
        compose.onNodeWithText("Backup").performClick()
        assertPage("BACKUP & RESTORE")
        compose.onNodeWithText("About").performClick()
        assertPage("TROUBLESHOOTING", "Open-source licences ›", absent = listOf("BACKUP & RESTORE"))
    }

    @Test fun `About offers manual updates while AI is off`() {
        container.aiSettings.setEnabled(false)
        show(WindowWidthSizeClass.Expanded, page = SettingsPage.About)
        assertPage("Check for updates", "Include prereleases", "GitHub release notes", absent = listOf("Download update"))
    }

    @Test fun `the AI page is only the switch while AI is off, and adds the rest when on`() {
        container.aiSettings.setEnabled(false)
        show(WindowWidthSizeClass.Compact, page = SettingsPage.Ai)
        assertPage("AI assistant", absent = listOf("PLUGINS", "SANDBOXES", "What do you want to use it for?"))
        compose.runOnIdle { container.aiSettings.setEnabled(true) }
        assertPage("AI assistant", "SANDBOXES", "PLUGINS", "What do you want to use it for?")
        // Each sandbox has its own Run code and Network: the old global switches are gone.
        assertPage(absent = listOf("Python sandbox", "Sandbox network access", "Sandbox is off"))
    }

    @Test fun `a deep link opens that page`() {
        container.settingsPrefs.setLastPage(SettingsPage.Backup)
        show(WindowWidthSizeClass.Compact, page = SettingsPage.Ai)
        compose.onAllNodesWithText("AI assistant").assertCountEquals(1)
        compose.onNodeWithText("BACKUP & RESTORE").assertDoesNotExist()
    }

    @Test fun `the last page is remembered`() {
        show(WindowWidthSizeClass.Compact)
        compose.onNodeWithText("Backup").performClick()
        assertEquals(SettingsPage.Backup, container.settingsPrefs.lastPage.value)
    }

    @Test fun `settings reopen on the page last viewed`() {
        container.settingsPrefs.setLastPage(SettingsPage.Devices)
        show(WindowWidthSizeClass.Compact)
        assertPage("YOUR DEVICES", absent = listOf("APPEARANCE"))
    }
}
