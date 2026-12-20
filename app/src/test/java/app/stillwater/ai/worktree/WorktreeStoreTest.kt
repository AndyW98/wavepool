package app.stillwater.ai.worktree

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.sandbox.SandboxEntity
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Room checks for `ai_worktrees`: observation, status updates and cascades with chats, sandboxes and wipes. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class WorktreeStoreTest {
    private lateinit var db: StillwaterDatabase

    @Before fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), StillwaterDatabase::class.java)
            .allowMainThreadQueries().build()
    }

    @After fun tearDown() = db.close()

    private fun record(chatId: String, sandboxId: String = "s1") = WorktreeEntity(
        chatId = chatId,
        sandboxId = sandboxId,
        branch = "wavepool/$chatId",
        baseBranch = "main",
        path = ".worktrees/$chatId",
        createdAt = 1,
        updatedAt = 1,
    )

    private suspend fun sandbox(id: String = "s1") =
        db.sandboxes().insert(SandboxEntity(id, "Sandbox $id", id, createdAt = 0, updatedAt = 0))

    private suspend fun chat(id: String, sandboxId: String = "s1") =
        db.ai().createChat(AiChatEntity(id, "Chat $id", null, 1, 1, sandboxId = sandboxId))

    @Test fun `worktrees are observed per sandbox and per chat, and status updates are saved`() = runBlocking {
        sandbox("s1")
        sandbox("s2")
        chat("a", "s1")
        chat("b", "s1")
        chat("c", "s2")
        val a = record("a")
        val b = record("b")
        val c = record("c", "s2")
        db.worktrees().upsert(a)
        db.worktrees().upsert(b)
        db.worktrees().upsert(c)

        assertEquals(listOf(a, b), db.worktrees().observeForSandbox("s1").first())
        assertEquals(listOf(c), db.worktrees().observeForSandbox("s2").first())
        assertEquals(listOf(a, b, c), db.worktrees().observeAll().first())
        assertEquals(a, db.worktrees().observeForChat("a").first())
        assertEquals(listOf(a, b, c), db.worktrees().observeAll().first().sortedBy { it.chatId })
        assertEquals(listOf(a, b), db.worktrees().forSandbox("s1"))

        db.worktrees().updateStatus("a", WorktreeState.MERGED, WorktreeMergeStatus.MERGED, 42)
        val updated = db.worktrees().get("a")
        assertEquals(WorktreeState.MERGED, updated?.state)
        assertEquals(WorktreeMergeStatus.MERGED, updated?.mergeStatus)
        assertEquals(42L, updated?.updatedAt)

        db.worktrees().upsert(record("a", "s1").copy(mergeStatus = WorktreeMergeStatus.CONFLICT))
        assertEquals(WorktreeMergeStatus.CONFLICT, db.worktrees().get("a")?.mergeStatus)
        assertEquals("upsert replaces by chat id", 3, db.worktrees().observeAll().first().size)

        db.worktrees().delete("b")
        assertNull(db.worktrees().get("b"))
    }

    @Test fun `deleting a chat deletes its worktree, and deleting a sandbox cascades through chats`() = runBlocking {
        sandbox("s1")
        sandbox("s2")
        chat("a", "s1")
        chat("b", "s1")
        chat("c", "s2")
        db.worktrees().upsert(record("a"))
        db.worktrees().upsert(record("b"))
        db.worktrees().upsert(record("c", "s2"))

        db.ai().deleteChat("a")
        assertNull("deleting a chat deletes its worktree row", db.worktrees().get("a"))
        assertEquals(2, db.worktrees().observeAll().first().size)

        db.sandboxes().delete("s2")
        assertNull(db.ai().getChat("c"))
        assertNull("deleting a sandbox cascades through its chats to worktrees", db.worktrees().get("c"))
        assertEquals(listOf("b"), db.worktrees().observeAll().first().map { it.chatId })
    }

    @Test fun `Delete all AI data removes every worktree row`() = runBlocking {
        sandbox("s1")
        chat("a")
        db.worktrees().upsert(record("a"))

        db.ai().wipeAll()

        assertEquals(emptyList<WorktreeEntity>(), db.worktrees().observeAll().first())
    }
}
