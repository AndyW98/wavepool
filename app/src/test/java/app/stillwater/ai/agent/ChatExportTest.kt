package app.stillwater.ai.agent

import app.stillwater.ai.data.AiChatEntity
import app.stillwater.ai.data.AiMessageEntity
import app.stillwater.ai.data.AiRole
import app.stillwater.ai.provider.AiToolCall
import org.junit.Assert.*
import org.junit.Test

class ChatExportTest {
    @Test fun `exports chat instructions page markers and actions with optional global instructions`() {
        val chat = AiChatEntity("chat", "PDF notes", "connection", 1, 1, "Discuss the manual")
        fun row(id: Int, role: AiRole, text: String, details: MessageDetails? = null) =
            AiMessageEntity(id.toString(), chat.id, role, text, details?.encode(), id.toLong())
        val messages = listOf(
            row(1, AiRole.USER, "What is this?", MessageDetails(attachedPage = 4)),
            row(2, AiRole.ASSISTANT, "", MessageDetails(toolCalls = listOf(AiToolCall("c1", "search_library", """{"query":"music"}""")))),
            row(3, AiRole.TOOL, "A music book", MessageDetails(toolCallId = "c1")),
            row(4, AiRole.ASSISTANT, "A score"),
        )
        val export = ChatExport.toMarkdown(chat, messages, "Local server", "local-model", null)
        listOf("# PDF notes", "Local server", "local-model", "Discuss the manual", "[page 4 attached]",
            """Action: search_library({"query":"music"}) → A music book""", "A score").forEach { assertTrue(export, it in export) }
        assertFalse("Api key" in export)
        assertFalse("Global note" in export)
        assertTrue("Global note" in ChatExport.toMarkdown(chat, messages, "Local server", "local-model", "Global note"))
    }
}
