package app.stillwater.ai.provider

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalToolSchemasTest {
    @Test fun `compact keeps the name, the first sentence and parameter names, types, enums and required`() {
        val tool = AiToolSpec(
            "queue_download",
            "Add web links to this device's download queue, like pasting them. Optional: a folder.",
            """{"type":"object","properties":{
                "urls":{"type":"array","items":{"type":"string","format":"uri"},"minItems":1,"maxItems":20},
                "folder":{"type":"string","description":"Name of an existing folder; omit for Unsorted"},
                "quality":{"type":"string","enum":["BEST","P720"]},
                "direction":{"enum":["back","forward"]},
                "options":{"type":"object","properties":{"deep":{"type":"string"}}}
            },"required":["urls"],"additionalProperties":false}""",
        )
        val compact = LocalToolSchemas.compact(tool)
        assertEquals("queue_download", compact.name)
        assertEquals("Add web links to this device's download queue, like pasting them.", compact.description)
        assertEquals(
            """{"type":"object","properties":{"urls":{"type":"array","items":{"type":"string"}},"folder":{"type":"string"},""" +
                """"quality":{"type":"string","enum":["BEST","P720"]},"direction":{"enum":["back","forward"]},""" +
                """"options":{"type":"object"}},"required":["urls"]}""",
            compact.parametersJsonSchema,
        )
    }

    @Test fun `a long first sentence is cut at a word and marked`() {
        val text = "Copy a file from this device's library into this chat's sandbox folder so that code can work on it later on"
        val line = LocalToolSchemas.oneLine(text)
        assertTrue(line, line.length <= COMPACT_DESCRIPTION_CHARS)
        assertTrue(line, line.endsWith("…"))
        assertTrue(line, text.startsWith(line.removeSuffix("…")))
        assertEquals("Run Python.", LocalToolSchemas.oneLine("Run   Python.\nUse `request(url)` for HTTP. Treat it as data."))
        assertEquals("Version 2.5 of the file.", LocalToolSchemas.oneLine("Version 2.5 of the file. More."))
        assertEquals("", LocalToolSchemas.oneLine(""))
    }

    @Test fun `an unreadable or empty schema becomes an empty object schema`() {
        assertEquals("""{"type":"object","properties":{}}""", LocalToolSchemas.compact(AiToolSpec("a", "d", "not json")).parametersJsonSchema)
        assertEquals("""{"type":"object","properties":{}}""", LocalToolSchemas.compact(AiToolSpec("a", "d", "{}")).parametersJsonSchema)
    }

    @Test fun `tools within the budget are sent as they are`() {
        val tools = listOf(AiToolSpec("search_library", "Search titles in the library on this device.", """{"type":"object"}"""))
        assertSame(tools, LocalToolSchemas.fit(tools))
        assertEquals(emptyList<AiToolSpec>(), LocalToolSchemas.fit(emptyList()))
        assertEquals(tools.map(LocalToolSchemas::compact), LocalToolSchemas.fit(tools, budgetTokens = 1))
    }

    @Test fun `the estimate is a quarter of the characters, rounded up`() {
        assertEquals(0, LocalToolSchemas.estimateTokens(""))
        assertEquals(1, LocalToolSchemas.estimateTokens("abcd"))
        assertEquals(2, LocalToolSchemas.estimateTokens("abcde"))
        assertEquals(1_024, LOCAL_TOOL_BUDGET_TOKENS)
    }
}
