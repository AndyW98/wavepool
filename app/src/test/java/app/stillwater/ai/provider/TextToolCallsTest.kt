package app.stillwater.ai.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TextToolCallsTest {
    private fun call(i: Int, name: String, args: String) = AiToolCall("text_call_$i", name, args)

    @Test fun `bare, tagged, fenced and array calls are read`() {
        assertEquals(listOf(call(0, "search_library", """{"query":"piano"}""")),
            TextToolCalls.parse(""" {"name":"search_library","arguments":{"query":"piano"}} """))
        assertEquals(listOf(call(0, "search_library", """{"query":"piano"}"""), call(1, "open_library_file", """{"file_id":"4"}""")),
            TextToolCalls.parse("<tool_call>\n{\"name\":\"search_library\",\"arguments\":{\"query\":\"piano\"}}\n</tool_call>\n" +
                "<tool_call>{\"name\":\"open_library_file\",\"parameters\":{\"file_id\":\"4\"}}</tool_call>"))
        assertEquals(listOf(call(0, "search_library", """{"query":"x"}""")),
            TextToolCalls.parse("```json\n{\"name\":\"search_library\",\"arguments\":\"{\\\"query\\\":\\\"x\\\"}\"}\n```"))
        assertEquals(listOf(call(0, "a", "{}"), call(1, "b", """{"x":1}""")),
            TextToolCalls.parse("""[{"name":"a","arguments":{}},{"type":"function","function":{"name":"b","arguments":{"x":1}}}]"""))
    }

    @Test fun `prose, plain JSON answers and incomplete calls stay text`() {
        for (text in listOf(
            "", "Here you go.", """Let me search. {"name":"search_library","arguments":{}}""",
            """<tool_call>{"name":"a","arguments":{}}</tool_call> and more""",
            """{"name":"Bob","age":4}""", """{"name":"a","arguments":{}""", """[{"name":"a","arguments":{}}, 3]""",
            """{"name":"","arguments":{}}""", "[]",
        )) assertNull(text, TextToolCalls.parse(text))
    }

    @Test fun `the holdback passes prose at once and holds what could be a call`() {
        val prose = LeadingCallHoldback()
        assertEquals("", prose.offer("  "))
        assertEquals("  Hi", prose.offer("Hi"))
        assertEquals(" there", prose.offer(" there"))
        assertEquals("", prose.finish())

        val call = LeadingCallHoldback()
        assertEquals("", call.offer("<tool"))
        assertEquals("", call.offer("_call>{\"name\""))
        assertEquals("", call.offer(": 1}"))
        assertEquals("<tool_call>{\"name\": 1}", call.finish())

        val angle = LeadingCallHoldback()
        assertEquals("", angle.offer("<"))
        assertEquals("<b>bold", angle.offer("b>bold"))
    }
}
