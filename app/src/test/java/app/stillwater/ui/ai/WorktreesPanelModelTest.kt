package app.stillwater.ui.ai

import app.stillwater.ai.agent.LiveTask
import app.stillwater.ai.agent.TaskPhase
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.worktree.WorktreeEntity
import app.stillwater.ai.worktree.WorktreeMergeStatus
import app.stillwater.ai.worktree.WorktreeState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure JVM tests for the worktrees panel's display model and actions. */
class WorktreesPanelModelTest {
    private fun item(
        chatId: String = "chat",
        state: WorktreeState = WorktreeState.ACTIVE,
        mergeStatus: WorktreeMergeStatus = WorktreeMergeStatus.CLEAN,
        activity: ChatActivity? = null,
    ) = WorktreeItem(
        chatId = chatId,
        chatTitle = "Chat $chatId",
        branch = "wavepool/$chatId",
        baseBranch = "main",
        path = ".worktrees/$chatId",
        state = state,
        mergeStatus = mergeStatus,
        activity = activity,
        current = chatId == "chat",
    )

    @Test fun `status line and badge show state and merge status`() {
        assertEquals("Active · Clean · base main", item().statusLine)
        assertEquals("Active · Conflict · base main", item(mergeStatus = WorktreeMergeStatus.CONFLICT).statusLine)
        assertEquals("Active · Unavailable · base main", item(mergeStatus = WorktreeMergeStatus.UNAVAILABLE).statusLine)
        assertEquals("Active · Not checked · base main", item(mergeStatus = WorktreeMergeStatus.UNKNOWN).statusLine)
        assertEquals("Merged into main", item(state = WorktreeState.MERGED, mergeStatus = WorktreeMergeStatus.MERGED).statusLine)
        assertEquals("Removed", item(state = WorktreeState.REMOVED).statusLine)

        assertEquals("Clean", item().badge)
        assertEquals("Conflict", item(mergeStatus = WorktreeMergeStatus.CONFLICT).badge)
        assertEquals("Unavailable", item(mergeStatus = WorktreeMergeStatus.UNAVAILABLE).badge)
        assertEquals("Merged", item(state = WorktreeState.MERGED, mergeStatus = WorktreeMergeStatus.MERGED).badge)
        assertEquals("Removed", item(state = WorktreeState.REMOVED).badge)
    }

    @Test fun `merge is offered only for an active branch that is not blocked`() {
        assertTrue(item().canMerge)
        assertTrue("older git's unknown probe may still be merged", item(mergeStatus = WorktreeMergeStatus.UNKNOWN).canMerge)
        assertNull(item().mergeBlockedReason)

        val conflict = item(mergeStatus = WorktreeMergeStatus.CONFLICT)
        assertFalse(conflict.canMerge)
        assertEquals("Resolve conflicts before merging.", conflict.mergeBlockedReason)

        val unavailable = item(mergeStatus = WorktreeMergeStatus.UNAVAILABLE)
        assertFalse(unavailable.canMerge)
        assertEquals("This worktree isn't available to merge.", unavailable.mergeBlockedReason)

        val merged = item(state = WorktreeState.MERGED, mergeStatus = WorktreeMergeStatus.MERGED)
        assertFalse(merged.canMerge)
        assertEquals("Already merged into main.", merged.mergeBlockedReason)

        val removed = item(state = WorktreeState.REMOVED)
        assertFalse(removed.canMerge)
        assertFalse(removed.canRefresh)
        assertFalse(removed.canRemove)
        assertEquals("This worktree was removed.", removed.mergeBlockedReason)
    }

    @Test fun `refresh and remove are offered for active or merged worktrees`() {
        assertTrue(item().canRefresh)
        assertTrue(item().canRemove)
        assertTrue(item(state = WorktreeState.MERGED).canRemove)
        assertFalse(item(state = WorktreeState.MERGED).canRefresh)
    }

    @Test fun `the UI state picks the current chat and lists other sandbox tasks with their activity`() {
        val records = listOf(
            WorktreeEntity("chat", "s1", "wavepool/chat", "main", ".worktrees/chat", 1, 1,
                state = WorktreeState.ACTIVE, mergeStatus = WorktreeMergeStatus.CLEAN),
            WorktreeEntity("other", "s1", "wavepool/other", "main", ".worktrees/other", 2, 2,
                state = WorktreeState.ACTIVE, mergeStatus = WorktreeMergeStatus.CONFLICT),
            WorktreeEntity("merged", "s1", "wavepool/merged", "main", ".worktrees/merged", 3, 3,
                state = WorktreeState.MERGED, mergeStatus = WorktreeMergeStatus.MERGED),
            WorktreeEntity("gone", "s1", "wavepool/gone", "main", ".worktrees/gone", 4, 4,
                state = WorktreeState.REMOVED, mergeStatus = WorktreeMergeStatus.CLEAN),
        )
        val chats = listOf(
            AiChatEntity("chat", "Notes task", null, 1, 1, sandboxId = "s1"),
            AiChatEntity("other", "Other task", null, 2, 2, sandboxId = "s1"),
        )
        val tasks = mapOf(
            "other" to LiveTask("other", 1, phase = TaskPhase.WAITING_FOR_APPROVAL),
            "merged" to LiveTask("merged", 1, phase = TaskPhase.RUNNING),
        )

        val state = worktreesUiState("chat", chats, records, tasks, message = "Merged wavepool/chat into main.", busy = false, supported = true)

        val current = state.current ?: error("no current worktree")
        assertEquals("chat", current.chatId)
        assertEquals("Notes task", current.chatTitle)
        assertEquals("Active · Clean · base main", current.statusLine)
        assertEquals(4, state.items.size)
        assertEquals(listOf("other", "merged"), state.others.map { it.chatId })
        assertEquals("Other task", state.others[0].chatTitle)
        assertEquals(ChatActivity.NEEDS_APPROVAL, state.others[0].activity)
        assertEquals(ChatActivity.RUNNING, state.others[1].activity)
        assertEquals("Conflict", state.others[0].badge)
        assertEquals("Merged", state.others[1].badge)
        assertEquals("Merged wavepool/chat into main.", state.message)
        assertFalse(state.busy)
        assertTrue(state.supported)
    }

    @Test fun `a chat without a worktree has no current item and unsupported state is carried through`() {
        val state = worktreesUiState("chat", emptyList(), emptyList(), supported = false)
        assertNull(state.current)
        assertTrue(state.others.isEmpty())
        assertFalse(state.supported)
    }
}
