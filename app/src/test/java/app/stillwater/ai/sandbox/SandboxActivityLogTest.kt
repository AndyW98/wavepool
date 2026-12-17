package app.stillwater.ai.sandbox

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.stillwater.data.db.StillwaterDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class SandboxActivityLogTest {
    private lateinit var db: StillwaterDatabase
    private lateinit var log: SandboxActivityLog
    private var now = 1_000_000_000_000L
    private var enabled = true
    private val day = 24L * 60 * 60 * 1000

    @Before fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, StillwaterDatabase::class.java).allowMainThreadQueries().build()
        log = SandboxActivityLog(db.sandboxActivity(), { enabled }, { now })
        runBlocking {
            listOf("s1", "s2").forEach { db.sandboxes().insert(SandboxEntity(it, it, it, 0, 0)) }
        }
    }

    @After fun tearDown() = db.close()

    private suspend fun rows(sandboxId: String = "s1") = db.sandboxActivity().all(sandboxId)

    private suspend fun tool(arguments: String, outcome: ActivityOutcome = ActivityOutcome.DONE, result: String = "ok", id: String = "write_sandbox_file") =
        log.record("s1", "chat", SandboxActivity.ToolCall(id, arguments, outcome, result))

    @Test fun `a tool call is stored with its chat, outcome and a short argument summary`() = runBlocking<Unit> {
        tool("""{"path":"notes/a.md","text":"secret plans\nline two","overwrite":true}""", result = "Saved notes/a.md.")
        val row = rows().single()
        assertEquals(ActivityActor.ASSISTANT, row.actor)
        assertEquals(ActivityKind.TOOL, row.kind)
        assertEquals("chat", row.chatId)
        assertEquals("write_sandbox_file", row.action)
        assertEquals("path: notes/a.md, text: (21 chars), overwrite: true", row.summary)
        assertEquals(ActivityOutcome.DONE, row.outcome)
        assertEquals("Saved notes/a.md.", row.result)
        assertEquals(now, row.at)
        assertFalse(row.summary.contains("secret plans"))
    }

    @Test fun `content arguments keep only their length and secret ones are hidden`() {
        val summary = SandboxActivityLog.summarizeArguments(
            """{"code":"import os\nprint(os.environ)","api_key":"sk-live-abcdefghijkl","headers":{"Authorization":"Bearer x"},"body":"{}","token":7}""",
        )
        assertEquals("code: (27 chars), api_key: (hidden), headers: (1 items), body: (2 chars), token: (hidden)", summary)
    }

    @Test fun `URLs lose their query and keys inside values are redacted`() {
        assertEquals(
            "url: example.test/a/b",
            SandboxActivityLog.summarizeArguments("""{"url":"https://user:pw@example.test/a/b?api_key=abc&q=1#frag"}"""),
        )
        val redacted = SandboxActivityLog.summarizeArguments("""{"query":"find sk-abcdefghijklmnop and Bearer abc.def"}""")
        assertFalse(redacted, redacted.contains("sk-abcdefghijklmnop"))
        assertFalse(redacted, redacted.contains("abc.def"))
        assertTrue(redacted, redacted.contains("•••"))
        val long = "x".repeat(40)
        assertEquals("id: •••", SandboxActivityLog.summarizeArguments("""{"id":"$long"}"""))
        // A library file's id (a UUID) stays readable.
        val uuid = "123e4567-e89b-12d3-a456-426614174000"
        assertEquals("file_id: $uuid", SandboxActivityLog.summarizeArguments("""{"file_id":"$uuid"}"""))
    }

    @Test fun `long arguments and results are cut short`() {
        val summary = SandboxActivityLog.summarizeArguments("""{"path":"${"folder/".repeat(30)}a.txt"}""")
        assertEquals("path: ".length + 60, summary.length)
        assertTrue(summary.endsWith("…"))
        val many = SandboxActivityLog.summarizeArguments((1..10).joinToString(",", "{", "}") { "\"k$it\":$it" })
        assertTrue(many, many.endsWith(", …"))
        assertTrue(SandboxActivityLog.summarizeArguments("""{"name":"${"word ".repeat(100)}"}""").length <= 200)
        assertEquals("(unreadable arguments)", SandboxActivityLog.summarizeArguments("not json"))
        assertEquals("", SandboxActivityLog.summarizeArguments("{}"))
    }

    @Test fun `content results keep only their length, other results a short first line`() {
        assertEquals(
            "Returned 13 characters",
            SandboxActivityLog.summarizeResult("read_sandbox_file", ActivityOutcome.DONE, "Dear diary, …"),
        )
        assertEquals(
            "Returned 9 characters",
            SandboxActivityLog.summarizeResult("move_library_file", ActivityOutcome.DONE, "one\ntwo\n3"),
        )
        assertEquals("Moved it.", SandboxActivityLog.summarizeResult("move_library_file", ActivityOutcome.DONE, "Moved it."))
        assertEquals(
            "Not allowed in this chat's sandbox: library access is off",
            SandboxActivityLog.summarizeResult(
                "read_sandbox_file", ActivityOutcome.REFUSED, "Not allowed in this chat's sandbox: library access is off",
            ),
        )
        assertEquals(120, SandboxActivityLog.summarizeResult("x", ActivityOutcome.FAILED, "error ".repeat(100)).length)
    }

    @Test fun `network requests keep method, host and path only`() = runBlocking<Unit> {
        log.record("s1", "chat", SandboxActivity.NetworkRequest("post", "https://api.example.test:8443/v1/items?key=abc", ActivityOutcome.DONE, "HTTP 201"))
        log.record("s1", "chat", SandboxActivity.NetworkRequest("GET", "https://example.test", ActivityOutcome.REFUSED, "Sandbox network access is off."))
        val (refused, done) = rows()
        assertEquals("POST", done.action)
        assertEquals("api.example.test:8443/v1/items", done.summary)
        assertEquals("HTTP 201", done.result)
        assertEquals(ActivityKind.NETWORK, done.kind)
        assertEquals("example.test/", refused.summary)
        assertEquals(ActivityOutcome.REFUSED, refused.outcome)
    }

    @Test fun `python runs keep duration and changed files`() = runBlocking<Unit> {
        log.record("s1", "chat", SandboxActivity.PythonRun(1234, 3, ActivityOutcome.DONE, "Finished"))
        val row = rows().single()
        assertEquals(ActivityKind.PYTHON_RUN, row.kind)
        assertEquals(1234L, row.durationMs)
        assertEquals(3, row.filesChanged)
    }

    @Test fun `owner actions are recorded as you`() = runBlocking<Unit> {
        log.owner("s1", SandboxActivityLog.OWNER_DELETE, "drafts/old.txt", ActivityOutcome.DONE, "Deleted drafts/old.txt.")
        val row = rows().single()
        assertEquals(ActivityActor.OWNER, row.actor)
        assertEquals(ActivityKind.FILE, row.kind)
        assertNull(row.chatId)
        assertEquals("delete", row.action)
        assertEquals("drafts/old.txt", row.summary)
    }

    @Test fun `nothing is recorded while AI is off, or for a sandbox that no longer exists`() = runBlocking<Unit> {
        enabled = false
        tool("{}")
        log.owner("s1", SandboxActivityLog.OWNER_DELETE, "a", ActivityOutcome.DONE, "Deleted a.")
        assertTrue(rows().isEmpty())
        enabled = true
        log.record("gone", "chat", SandboxActivity.ToolCall("x", "{}", ActivityOutcome.DONE, "ok"))
        assertTrue(db.sandboxActivity().all("gone").isEmpty())
    }

    @Test fun `each sandbox keeps its newest entries and none older than 90 days`() = runBlocking<Unit> {
        now -= 100 * day
        tool("""{"path":"ancient"}""")
        now += 100 * day
        repeat(SandboxActivityLog.KEEP_ENTRIES + 5) { now++; tool("""{"n":$it}""") }
        log.record("s2", null, SandboxActivity.ToolCall("x", "{}", ActivityOutcome.DONE, "ok"))
        val kept = rows()
        assertEquals(SandboxActivityLog.KEEP_ENTRIES, kept.size)
        assertEquals("n: ${SandboxActivityLog.KEEP_ENTRIES + 4}", kept.first().summary)
        assertEquals("n: 5", kept.last().summary)
        assertEquals(1, rows("s2").size)

        // At start-up, rows past 90 days go in every sandbox.
        now += 91 * day
        log.pruneOld()
        assertTrue(rows().isEmpty())
        assertTrue(rows("s2").isEmpty())
    }

    @Test fun `clearing, deleting the sandbox and Delete all AI data remove the log`() = runBlocking<Unit> {
        tool("{}")
        log.record("s2", null, SandboxActivity.ToolCall("x", "{}", ActivityOutcome.DONE, "ok"))
        log.clear("s1")
        assertTrue(rows().isEmpty())
        assertEquals(1, rows("s2").size)

        tool("{}")
        db.sandboxes().delete("s1")
        assertTrue(rows().isEmpty())

        db.ai().wipeAll()
        assertTrue(rows("s2").isEmpty())
    }

    @Test fun `a browser download is stored by who started it, with the URL as host and path`() = runBlocking<Unit> {
        log.record("s1", null, SandboxActivity.BrowserDownload("https://files.example/a/b.pdf?token=abc", byOwner = true, ActivityOutcome.DONE, "Saved Downloads/b.pdf (5 B)"))
        log.record("s1", null, SandboxActivity.BrowserDownload("https://files.example/c", byOwner = false, ActivityOutcome.REFUSED, "Network is off"))
        val rows = rows().sortedBy { it.id }
        assertEquals(listOf(ActivityActor.OWNER, ActivityActor.ASSISTANT), rows.map { it.actor })
        assertTrue(rows.all { it.kind == ActivityKind.DOWNLOAD && it.action == SandboxActivityLog.BROWSER_DOWNLOAD })
        assertEquals("files.example/a/b.pdf", rows[0].summary)
        assertEquals("Saved Downloads/b.pdf (5 B)", rows[0].result)
        assertEquals(ActivityOutcome.REFUSED, rows[1].outcome)
        assertEquals("Browser download", app.stillwater.ui.sandbox.actionLabel(rows[0]))
    }
}
