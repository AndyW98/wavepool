package app.stillwater.ui.ai

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.SandboxLibraryAccess
import app.stillwater.ai.sandbox.SandboxSwitch
import app.stillwater.ai.sandbox.Sandboxes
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
class ChatSandboxBarTest {
    @get:Rule val compose = createComposeRule()

    private val default = SandboxEntity(
        Sandboxes.DEFAULT_ID, "Default", "default", 1, 1,
        libraryAccess = SandboxLibraryAccess.READ_WRITE, browser = true,
    )
    private val work = SandboxEntity("w", "Work", "w", 2, 2, network = SandboxSwitch.ASK)
    private val picked = mutableListOf<String>()
    private var created = 0
    private var settings = 0

    private fun show(chat: AiChatEntity, enabled: Boolean = true) = compose.setContent {
        StillwaterTheme(Palettes.default) {
            ChatSandboxBar(
                chat, listOf(default, work), enabled,
                onPick = { picked += it }, onNew = { created++ }, onOpenSettings = { settings++ },
            )
        }
    }

    @Test fun `shows the chat's sandbox and its settings at a glance`() {
        show(AiChatEntity("c", "C", null, 1, 1))
        compose.onNodeWithText("Sandbox: Default").assertExists()
        compose.onNodeWithText("Network off · Library read and write · Code off · Browser off (no network)").assertExists()
    }

    @Test fun `a chat in an on-device-only sandbox says so`() {
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                ChatSandboxBar(
                    AiChatEntity("c", "C", null, 1, 1, sandboxId = "p"), listOf(default, work, work.copy(id = "p", name = "Private", onDeviceOnly = true)),
                    true, onPick = {}, onNew = {}, onOpenSettings = {},
                )
            }
        }
        compose.onNodeWithText("Sandbox: Private").assertExists()
        compose.onNodeWithText(ON_DEVICE_CHAT_NOTE).assertExists()
        compose.onNodeWithText("Network ask each time · Library no access · Code off · Browser off · On-device model only").assertExists()
    }

    @Test fun `other chats show no on-device note`() {
        show(AiChatEntity("c", "C", null, 1, 1))
        compose.onNodeWithText(ON_DEVICE_CHAT_NOTE).assertDoesNotExist()
    }

    @Test fun `picks another sandbox, a new one, or the settings`() {
        show(AiChatEntity("c", "C", null, 1, 1))
        compose.onNodeWithText("Sandbox: Default").performClick()
        compose.onNodeWithText("Network ask each time · Library no access · Code off · Browser off").assertExists()
        compose.onNodeWithText("Work").performClick()
        assertEquals(listOf("w"), picked)

        compose.onNodeWithText("Sandbox: Default").performClick()
        compose.onNodeWithText("New sandbox…").performClick()
        compose.onNodeWithText("Sandbox: Default").performClick()
        compose.onNodeWithText("Sandbox settings").performClick()
        assertEquals(1, created)
        assertEquals(1, settings)
    }

    @Test fun `the switcher is locked while the chat is replying`() {
        show(AiChatEntity("c", "C", null, 1, 1, sandboxId = "w"), enabled = false)
        compose.onNodeWithText("Sandbox: Work").assertIsNotEnabled()
        assertTrue(picked.isEmpty())
    }
}
