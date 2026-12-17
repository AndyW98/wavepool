package app.stillwater.ai.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolCallValidatorTest {
    private val search = AiToolSpec(
        "search_library", "Search titles.",
        """{"type":"object","properties":{"query":{"type":"string"},"kind":{"type":"string","enum":["VIDEO","PDF","OTHER"]}},"required":["query"]}""",
    )
    private val download = AiToolSpec(
        "queue_download", "Queue links.",
        """{"type":"object","properties":{"urls":{"type":"array","items":{"type":"string"},"minItems":1,"maxItems":2},
            "folder":{"type":"string"}},"required":["urls"],"additionalProperties":false}""",
    )
    private val read = AiToolSpec(
        "read_sandbox_file", "Read a file.",
        """{"type":"object","properties":{"path":{"type":"string"},"offset":{"type":"integer"},"ratio":{"type":"number"},
            "recursive":{"type":"boolean"},"options":{"type":"object","properties":{"mode":{"type":"string"}},"required":["mode"]}},"required":["path"]}""",
    )
    private val tools = listOf(search, download, read)

    private fun problems(name: String, args: String): List<String> =
        when (val check = ToolCallValidator.check(AiToolCall("1", name, args), tools)) {
            is ToolCallCheck.Valid -> emptyList()
            is ToolCallCheck.Invalid -> check.problems
        }

    @Test fun `a call that matches the schema is valid`() {
        assertEquals(emptyList<String>(), problems("search_library", """{"query":"piano","kind":"PDF"}"""))
        assertEquals(emptyList<String>(), problems("queue_download", """{"urls":["https://a.test/x"]}"""))
        assertEquals(emptyList<String>(), problems("read_sandbox_file",
            """{"path":"a.txt","offset":4,"ratio":0.5,"recursive":true,"options":{"mode":"r"}}"""))
        // 2.0 is a whole number, so it is an integer; an optional argument may be null.
        assertEquals(emptyList<String>(), problems("read_sandbox_file", """{"path":"a.txt","offset":2.0,"ratio":null}"""))
    }

    @Test fun `an unknown tool lists the tools there are`() {
        assertEquals(
            listOf("there is no tool named \"web_search\"; the tools are: search_library, queue_download, read_sandbox_file"),
            problems("web_search", "{}"),
        )
        val none = ToolCallValidator.check(AiToolCall("1", "x", "{}"), emptyList()) as ToolCallCheck.Invalid
        assertEquals(listOf("there is no tool named \"x\" (no tools are available)"), none.problems)
    }

    @Test fun `malformed or non-object arguments are reported`() {
        for (args in listOf("""{"query":"piano"""", "[1,2]", "\"just text\"", "42", "{query: piano}")) {
            assertEquals(args, listOf("the arguments aren't a JSON object"), problems("search_library", args))
        }
    }

    @Test fun `blank and double-encoded arguments are unwrapped`() {
        val blank = ToolCallValidator.check(AiToolCall("1", "queue_download", " "), tools) as ToolCallCheck.Invalid
        assertEquals("{}", blank.call.argumentsJson)
        assertEquals(listOf("missing required argument \"urls\""), blank.problems)
        val encoded = ToolCallValidator.check(AiToolCall("1", "search_library", "\"{\\\"query\\\":\\\"piano\\\"}\""), tools)
        assertEquals(ToolCallCheck.Valid(AiToolCall("1", "search_library", """{"query":"piano"}""")), encoded)
    }

    @Test fun `missing required, wrong types and enum values are reported`() {
        assertEquals(listOf("missing required argument \"query\""), problems("search_library", """{"kind":"PDF"}"""))
        assertEquals(listOf("missing required argument \"query\""), problems("search_library", """{"query":null}"""))
        assertEquals(listOf("\"query\" must be a string, not a number"), problems("search_library", """{"query":5}"""))
        assertEquals(listOf("\"kind\" must be one of \"VIDEO\", \"PDF\", \"OTHER\", not \"pdf\""),
            problems("search_library", """{"query":"x","kind":"pdf"}"""))
        assertEquals(listOf("\"offset\" must be an integer, not a string"), problems("read_sandbox_file", """{"path":"a","offset":"4"}"""))
        assertEquals(listOf("\"offset\" must be an integer, not a number"), problems("read_sandbox_file", """{"path":"a","offset":1.5}"""))
        assertEquals(listOf("\"ratio\" must be a number, not a boolean"), problems("read_sandbox_file", """{"path":"a","ratio":true}"""))
        assertEquals(listOf("\"recursive\" must be a boolean, not a string"), problems("read_sandbox_file", """{"path":"a","recursive":"yes"}"""))
        assertEquals(listOf("\"urls\" must be an array, not a string"), problems("queue_download", """{"urls":"https://a.test"}"""))
    }

    @Test fun `array items and sizes and nested objects are checked`() {
        assertEquals(listOf("\"urls\" needs at least 1 item"), problems("queue_download", """{"urls":[]}"""))
        assertEquals(listOf("\"urls\" takes at most 2 items"), problems("queue_download", """{"urls":["a","b","c"]}"""))
        assertEquals(listOf("\"urls[1]\" must be a string, not a number"), problems("queue_download", """{"urls":["a",3]}"""))
        assertEquals(listOf("missing required argument \"options.mode\""), problems("read_sandbox_file", """{"path":"a","options":{}}"""))
    }

    @Test fun `unknown arguments count only where the schema forbids them`() {
        assertEquals(listOf("unknown argument \"url\" (expected: urls, folder)"), problems("queue_download", """{"urls":["a"],"url":"a"}"""))
        assertEquals(emptyList<String>(), problems("search_library", """{"query":"x","limit":5}"""))
        val none = AiToolSpec("t", "", """{"type":"object","additionalProperties":false}""")
        val check = ToolCallValidator.check(AiToolCall("1", "t", """{"a":1}"""), listOf(none)) as ToolCallCheck.Invalid
        assertEquals(listOf("unknown argument \"a\" (this tool takes no arguments)"), check.problems)
    }

    @Test fun `an unreadable schema accepts any object`() {
        val odd = AiToolSpec("odd", "", "not json")
        assertTrue(ToolCallValidator.check(AiToolCall("1", "odd", """{"a":1}"""), listOf(odd)) is ToolCallCheck.Valid)
    }

    @Test fun `the signature names each argument, its type and whether it is required`() {
        assertEquals("""search_library {"query": string (required), "kind": "VIDEO"|"PDF"|"OTHER"}""", ToolCallValidator.signature(search))
        assertEquals("""queue_download {"urls": [string, …] (required), "folder": string}""", ToolCallValidator.signature(download))
    }
}
