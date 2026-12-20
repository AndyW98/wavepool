package app.stillwater.ui.ai

import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.onNodeWithContentDescription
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
    private val picked = mutableListOf<Pair<String, Boolean>>()
    private val created = mutableListOf<Boolean>()
    private var settings = 0
    private var continued = 0

    private fun show(chat: AiChatEntity, enabled: Boolean = true, hasDraft: Boolean = false) = compose.setContent {
        StillwaterTheme(Palettes.default) {
            ChatSandboxBar(
                chat, listOf(default, work), enabled, hasDraft,
                onNewChatIn = { id, carry -> picked += id to carry }, onNewSandbox = { created += it },
                onContinue = { continued++ }, onOpenSettings = { settings++ },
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
                    true, false, onNewChatIn = { _, _ -> }, onNewSandbox = {}, onContinue = {}, onOpenSettings = {},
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

    @Test fun `the sandbox is shown, not switched, and a new chat can start in another`() {
        show(AiChatEntity("c", "C", null, 1, 1, sandboxId = Sandboxes.DEFAULT_ID), hasDraft = true)
        compose.onNodeWithText("Sandbox: Default").performClick()
        compose.onNodeWithText("Work").assertDoesNotExist()
        compose.onNodeWithContentDescription("Sandbox options").performClick()
        compose.onNodeWithText(NEW_CHAT_IN_ANOTHER_SANDBOX).performClick()
        // The chat's own sandbox isn't offered; the others are, with their settings.
        compose.onNodeWithText("Network ask each time · Library no access · Code off · Browser off").assertExists()
        compose.onNodeWithText(CARRY_DRAFT).assertIsOn()
        compose.onNodeWithText("Work").performClick()
        assertEquals(listOf("w" to true), picked)

        compose.onNodeWithContentDescription("Sandbox options").performClick()
        compose.onNodeWithText(NEW_CHAT_IN_ANOTHER_SANDBOX).performClick()
        compose.onNodeWithText(CARRY_DRAFT).performClick()
        compose.onNodeWithText("New sandbox…").performClick()
        assertEquals(listOf(false), created)

        compose.onNodeWithContentDescription("Sandbox options").performClick()
        compose.onNodeWithText("Sandbox settings").performClick()
        assertEquals(1, settings)
    }

    @Test fun `without a draft there is nothing to bring`() {
        show(AiChatEntity("c", "C", null, 1, 1, sandboxId = "w"))
        compose.onNodeWithContentDescription("Sandbox options").performClick()
        compose.onNodeWithText(NEW_CHAT_IN_ANOTHER_SANDBOX).performClick()
        compose.onNodeWithText(CARRY_DRAFT).assertDoesNotExist()
        compose.onNodeWithText("Default").performClick()
        assertEquals(listOf(Sandboxes.DEFAULT_ID to false), picked)
    }

    @Test fun `the options are locked while the chat is replying`() {
        show(AiChatEntity("c", "C", null, 1, 1, sandboxId = "w"), enabled = false)
        compose.onNodeWithText("Sandbox: Work").assertExists()
        compose.onNodeWithContentDescription("Sandbox options").assertIsNotEnabled()
        assertTrue(picked.isEmpty())
    }

    @Test fun `a chat whose sandbox was removed says so and continues in a new chat`() {
        show(AiChatEntity("c", "C", null, 1, 1, sandboxId = "gone"))
        compose.onNodeWithText(SANDBOX_REMOVED).assertExists()
        compose.onNodeWithText(SANDBOX_REMOVED_NOTE).assertExists()
        compose.onNodeWithText("Sandbox: Default").assertDoesNotExist()
        compose.onNodeWithContentDescription("Sandbox options").assertDoesNotExist()
        compose.onNodeWithText(CONTINUE_IN_NEW_CHAT).performClick()
        assertEquals(1, continued)
    }
}
