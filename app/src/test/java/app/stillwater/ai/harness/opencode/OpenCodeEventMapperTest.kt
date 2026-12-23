package app.stillwater.ai.harness.opencode

import app.stillwater.ai.harness.HarnessDecision
import app.stillwater.ai.harness.HarnessEvent
import app.stillwater.ai.harness.HarnessToolKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uses events and a permission request recorded from OpenCode 1.19.6 (`src/test/resources/opencode`). */
class OpenCodeEventMapperTest {
    private val dir = "/home/owner/wavepool/sandbox-1"
    private val sessionId = "ses_d711fd4f6ffePfU62y6jQ2sqNP"

    private val durable: List<JsonObject> = javaClass.getResource("/opencode/events-edit.sse")!!.readText()
        .lineSequence().filter { it.startsWith("data: ") }
        .map { Json.parseToJsonElement(it.removePrefix("data: ")) as JsonObject }.toList()

    private val permission: OpenCodePermission = run {
        val data = (Json.parseToJsonElement(javaClass.getResource("/opencode/permission.json")!!.readText()) as JsonObject)["data"]
        OpenCodeEventMapper.parsePermission((data as kotlinx.serialization.json.JsonArray).single(), sessionId)!!
    }

    private fun seqOf(event: JsonObject) = ((event["durable"] as JsonObject)["seq"] as kotlinx.serialization.json.JsonPrimitive).content.toLong()
    private fun type(event: JsonObject) = (event["type"] as kotlinx.serialization.json.JsonPrimitive).content

    /** Replays the recording in the order it happened: the permission request came right after `tool.called`. */
    private fun replay(
        mapper: OpenCodeEventMapper,
        decision: HarnessDecision = HarnessDecision.ALLOW_ONCE,
        pending: Boolean = true,
    ): List<HarnessEvent> = buildList {
        for (event in durable) {
            addAll(mapper.onDurable(event))
            if (pending && type(event) == "session.next.tool.called") {
                mapper.onPermission(permission)?.let { add(it); mapper.recordDecision(it.approvalId, decision) }
            }
        }
        mapper.onIdle()?.let { add(it) }
    }

    @Test fun `the recorded permission names its tool call`() {
        assertEquals("edit", permission.action)
        assertEquals(listOf("notes/todo.md"), permission.resources)
        assertEquals("call_1", permission.callId)
        assertNull(OpenCodeEventMapper.parsePermission(Json.parseToJsonElement("""{"id":"per_1","sessionID":"ses_other","action":"edit","resources":[]}"""), sessionId))
    }

    @Test fun `a recorded edit maps to text, an approval, the approved call and the end of the turn`() {
        val events = replay(OpenCodeEventMapper(dir))
        val kinds = events.map { it::class.simpleName }
        assertEquals(
            listOf("ApprovalRequested", "TextDelta", "ToolCallStarted", "ToolCallFinished", "TextDelta", "TurnEnded"),
            kinds,
        )
        val approval = events[0] as HarnessEvent.ApprovalRequested
        assertEquals(permission.id, approval.approvalId)
        assertEquals(HarnessToolKind.WRITE_FILE, approval.call.kind)
        assertEquals(listOf("notes/todo.md"), approval.call.paths)
        assertTrue("the card shows the tool's own input", "try OpenCode" in approval.call.argumentsJson)
        val started = events[2] as HarnessEvent.ToolCallStarted
        assertEquals(permission.id, started.approvalId)
        assertEquals("write", started.call.name)
        assertTrue((events[3] as HarnessEvent.ToolCallFinished).ok)
        assertEquals("All done now.", (events[4] as HarnessEvent.TextDelta).text)
        assertEquals(events.map { it.seq }.sorted(), events.map { it.seq })
        assertEquals(events.size, events.map { it.seq }.toSet().size)
    }

    @Test fun `resuming after any handled event repeats nothing and skips nothing`() {
        val all = replay(OpenCodeEventMapper(dir))
        for ((i, handled) in all.withIndex()) {
            // OpenCode lists a permission only until it is answered, and HarnessRun answers it before moving on.
            val answered = all.take(i + 1).any { it is HarnessEvent.ApprovalRequested }
            val resumed = replay(OpenCodeEventMapper(dir, after = handled.seq), pending = !answered)
                .filter { it !is HarnessEvent.ApprovalRequested }
            val expected = all.drop(i + 1).filter { it !is HarnessEvent.ApprovalRequested }
            assertEquals("after ${handled.seq}", expected.map { it::class }, resumed.map { it::class })
            assertTrue(resumed.all { it.seq > handled.seq })
        }
    }

    @Test fun `a tool that ran without asking is reported without an approval`() {
        val mapper = OpenCodeEventMapper(dir)
        val events = durable.flatMap { mapper.onDurable(it) } // the permission request never arrives
        val started = events.filterIsInstance<HarnessEvent.ToolCallStarted>().single()
        assertNull(started.approvalId)
        assertEquals(HarnessToolKind.WRITE_FILE, started.call.kind)
    }

    @Test fun `a denied call only finishes`() {
        val mapper = OpenCodeEventMapper(dir)
        val events = mutableListOf<HarnessEvent>()
        for (event in durable.takeWhile { type(it) != "session.next.text.ended" }) events += mapper.onDurable(event)
        events += mapper.onPermission(permission)!!
        mapper.recordDecision(permission.id, HarnessDecision.DENY)
        events += mapper.onDurable(failed(seq = 9, message = "The user rejected permission to use this specific tool call."))
        assertTrue(events.none { it is HarnessEvent.ToolCallStarted })
        val finished = events.filterIsInstance<HarnessEvent.ToolCallFinished>().single()
        assertTrue(!finished.ok)
    }

    @Test fun `absolute paths inside the folder become relative and others stay absolute`() {
        val mapper = OpenCodeEventMapper(dir)
        mapper.onDurable(called(seq = 1, tool = "read", input = """{"path":"$dir/a.md"}""", callId = "c1"))
        mapper.onDurable(called(seq = 2, tool = "read", input = """{"path":"/etc/hosts"}""", callId = "c2"))
        val inside = mapper.onDurable(success(seq = 3, callId = "c1")).filterIsInstance<HarnessEvent.ToolCallStarted>().single()
        val outside = mapper.onDurable(success(seq = 4, callId = "c2")).filterIsInstance<HarnessEvent.ToolCallStarted>().single()
        assertEquals(listOf("a.md"), inside.call.paths)
        assertEquals(listOf("/etc/hosts"), outside.call.paths)
    }

    @Test fun `changing OpenCode's own config is never a plain edit`() {
        val mapper = OpenCodeEventMapper(dir)
        for ((i, path) in listOf("opencode.json", "opencode.jsonc", ".opencode/agent.md", "sub/opencode.json", "notes.md").withIndex()) {
            val approval = mapper.onPermission(OpenCodePermission("per_$i", "edit", listOf(path), null))!!
            val expected = if (path == "notes.md") HarnessToolKind.WRITE_FILE else HarnessToolKind.OTHER
            assertEquals(path, expected, approval.call.kind)
        }
    }

    @Test fun `writing inside Git's own folder is never a plain edit`() {
        val mapper = OpenCodeEventMapper(dir)
        for ((i, path) in listOf(".git/config", ".git", "$dir/.git/hooks/pre-commit", "sub/.git/config", ".gitignore").withIndex()) {
            val approval = mapper.onPermission(OpenCodePermission("per_$i", "edit", listOf(path), null))!!
            assertEquals(path, if (path == ".gitignore") HarnessToolKind.WRITE_FILE else HarnessToolKind.OTHER, approval.call.kind)
        }
    }

    @Test fun `unknown tools are classified as OTHER`() {
        assertEquals(HarnessToolKind.OTHER, OpenCodeEventMapper.kindOf("mcp_github_create_issue"))
        assertEquals(HarnessToolKind.SHELL, OpenCodeEventMapper.kindOf("bash"))
        assertEquals(HarnessToolKind.NETWORK, OpenCodeEventMapper.kindOf("webfetch"))
        assertEquals(HarnessToolKind.READ_FILE, OpenCodeEventMapper.kindOf("todowrite"))
    }

    @Test fun `no turn end while idle and one per turn`() {
        val mapper = OpenCodeEventMapper(dir)
        assertNull(mapper.onIdle())
        durable.forEach { mapper.onDurable(it) }
        assertTrue(mapper.onIdle() is HarnessEvent.TurnEnded)
        assertNull(mapper.onIdle())
    }

    @Test fun `message ids are stable per request and accepted by OpenCode's pattern`() {
        val id = OpenCodeSession.messageId("request-1")
        assertEquals(id, OpenCodeSession.messageId("request-1"))
        assertTrue(id != OpenCodeSession.messageId("request-2"))
        assertTrue(id.matches(Regex("msg_[A-Za-z0-9]+")))
    }

    private fun event(seq: Long, type: String, data: String) = Json.parseToJsonElement(
        """{"id":"evt_$seq","type":"$type","durable":{"aggregateID":"$sessionId","seq":$seq,"version":1},"data":{"sessionID":"$sessionId",$data}}""",
    ) as JsonObject

    private fun called(seq: Long, tool: String, input: String, callId: String) =
        event(seq, "session.next.tool.called", """"callID":"$callId","tool":"$tool","input":$input""")

    private fun success(seq: Long, callId: String) =
        event(seq, "session.next.tool.success", """"callID":"$callId","content":[{"type":"text","text":"ok"}]""")

    private fun failed(seq: Long, message: String) =
        event(seq, "session.next.tool.failed", """"callID":"call_1","error":{"type":"unknown","message":"$message"}""")
}
