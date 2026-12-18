package app.stillwater.ai.agent

import app.stillwater.ai.actions.AiAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantStatusTest {
    private val action = object : AiAction {
        override val id = "delete_file"
        override val description = "Delete a file"
        override val parametersJsonSchema = "{}"
        override val readOnly = false
        override suspend fun run(argumentsJson: String) = ""
    }

    @Test fun `only active tasks are kept`() {
        val status = AssistantStatus()
        val task = LiveTask("a", 1)
        status.publish(task)
        assertEquals(task, status.tasks.value["a"])
        status.publish(task.on(AgentEvent.Done))
        assertTrue(status.tasks.value.isEmpty())
        status.publish(task)
        status.clear("a")
        assertTrue(status.tasks.value.isEmpty())
    }

    @Test fun `a task waiting for approval comes first, then the latest`() {
        val older = LiveTask("a", 1)
        val newer = LiveTask("b", 2)
        assertEquals(newer, mapOf("a" to older, "b" to newer).mostUrgent())
        val waiting = older.on(AgentEvent.NeedsApproval(PendingApproval(action, "{}")))
        assertEquals(waiting, mapOf("a" to waiting, "b" to newer).mostUrgent())
        assertNull(emptyMap<String, LiveTask>().mostUrgent())
    }

    @Test fun `an open request lasts until that chat opens`() {
        val status = AssistantStatus()
        status.requestOpen("a")
        status.opened("b")
        assertEquals("a", status.openRequest.value)
        status.opened("a")
        assertNull(status.openRequest.value)
    }
}
