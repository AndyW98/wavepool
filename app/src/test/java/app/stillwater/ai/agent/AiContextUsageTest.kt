package app.stillwater.ai.agent

import app.stillwater.ai.data.AiMessageEntity
import app.stillwater.ai.data.AiRole
import org.junit.Assert.assertEquals
import org.junit.Test

class AiContextUsageTest {
    @Test fun `estimate includes the draft and instructions and skips stopped replies`() {
        val messages = listOf(
            AiMessageEntity("user", "chat", AiRole.USER, "12345678", null, 1),
            AiMessageEntity("stopped", "chat", AiRole.ASSISTANT, "Partial reply", "stopped", 2),
        )
        assertEquals(21L, estimateContextTokens(messages, "abcd", "abcd", "abcd"))
    }

    @Test fun `the breakdown splits messages, instructions and draft`() {
        val messages = listOf(AiMessageEntity("user", "chat", AiRole.USER, "12345678", null, 1))
        val b = estimateContextBreakdown(messages, "abcd", "abcd", "")
        assertEquals(6L, b.messages)
        assertEquals(5L, b.instructions)
        assertEquals(5L, b.draft)
        assertEquals(16L, b.total)
        assertEquals(0L, estimateContextBreakdown(emptyList(), "", "", null).total)
    }
}
