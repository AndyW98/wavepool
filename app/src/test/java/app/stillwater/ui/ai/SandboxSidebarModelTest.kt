package app.stillwater.ui.ai

import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.TaskPhase
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.ai.sandbox.Sandboxes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SandboxSidebarModelTest {
    private val default = SandboxEntity(Sandboxes.DEFAULT_ID, "Default", "default", 1, 1)
    private val trip = SandboxEntity("t", "Trip planning", "t", 2, 2)
    private val sandboxes = listOf(default, trip)

    private fun chat(id: String, sandboxId: String?, pinned: Boolean = false) =
        AiChatEntity(id, id, null, 1, 1, pinned = pinned, sandboxId = sandboxId)

    @Test fun `a chat's activity comes from its live task`() {
        assertNull(chatActivity(null))
        assertNull(chatActivity(LiveTask("c", 1, TaskPhase.DONE)))
        assertEquals(ChatActivity.RUNNING, chatActivity(LiveTask("c", 1, TaskPhase.WRITING)))
        assertEquals(ChatActivity.NEEDS_APPROVAL, chatActivity(LiveTask("c", 1, TaskPhase.WAITING_FOR_APPROVAL)))
    }

    @Test fun `sandbox status counts its own chats, legacy null rows under Default`() {
        val chats = listOf(chat("a", null), chat("b", "t"), chat("c", "t"))
        val tasks = mapOf(
            "a" to LiveTask("a", 1, TaskPhase.THINKING),
            "b" to LiveTask("b", 1, TaskPhase.WAITING_FOR_APPROVAL),
            "c" to LiveTask("c", 1, TaskPhase.RUNNING),
        )
        val statuses = sandboxStatuses(chats, tasks)
        assertEquals(SandboxStatus(running = 1), statuses[Sandboxes.DEFAULT_ID])
        assertEquals(SandboxStatus(running = 1, needsApproval = 1), statuses["t"])
    }

    @Test fun `the sidebar shows the last selected sandbox, else Default`() {
        assertEquals(trip, sidebarSandbox("t", sandboxes))
        assertEquals(default, sidebarSandbox("gone", sandboxes))
        assertEquals(default, sidebarSandbox(null, sandboxes))
    }

    @Test fun `a sandbox lists only its own chats, pinned first, removed ones under Default`() {
        val chats = listOf(chat("p", "t", pinned = true), chat("r", "t"), chat("d", null), chat("orphan", "deleted"))
        val inTrip = sandboxChats("t", chats, sandboxes)
        assertEquals(listOf("p"), inTrip.pinned.map { it.id })
        assertEquals(listOf("r"), inTrip.recent.map { it.id })
        assertEquals(emptyList<String>(), inTrip.removed.map { it.id })
        val inDefault = sandboxChats(Sandboxes.DEFAULT_ID, chats, sandboxes)
        assertEquals(listOf("d"), inDefault.recent.map { it.id })
        assertEquals(listOf("orphan"), inDefault.removed.map { it.id })
    }

    @Test fun `tiles show initials and say their state`() {
        assertEquals("TP", sandboxInitials("Trip planning"))
        assertEquals("D", sandboxInitials("Default"))
        assertEquals("?", sandboxInitials("  "))
        assertEquals("Selected, 1 chat running, 2 approvals waiting", sandboxTileState(true, SandboxStatus(1, 2)))
        assertEquals("", sandboxTileState(false, SandboxStatus()))
    }
}
