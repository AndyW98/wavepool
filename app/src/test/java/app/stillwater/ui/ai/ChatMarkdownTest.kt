package app.stillwater.ui.ai

import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import app.stillwater.ui.theme.Palettes
import app.stillwater.ui.theme.StillwaterTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class ChatMarkdownTest {
    @get:Rule val compose = createComposeRule()

    private fun awaitText(text: String, substring: Boolean = false) {
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true)
                .fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test fun `renders both fence styles and leaves escaped fences as text`() {
        val content = mutableStateOf("$BACKTICKS kotlin\nval first = 1\n$BACKTICKS")
        compose.setContent {
            StillwaterTheme(Palettes.default) { ChatMarkdown(content.value) }
        }
        awaitText("kotlin")
        compose.onNodeWithContentDescription("Copy code").assertExists()
        compose.runOnIdle { content.value = "~~~python\nprint(42)\n~~~" }
        awaitText("python")
        compose.onNodeWithContentDescription("Copy code").assertExists()
        compose.runOnIdle { content.value = "\\${BACKTICKS}kotlin\nval escaped = 1\n\\$BACKTICKS" }
        awaitText("val escaped = 1", substring = true)
        compose.onNodeWithContentDescription("Copy code").assertDoesNotExist()
    }

    @Test fun `an unclosed streaming fence shows its contents before and after closure`() {
        val content = mutableStateOf("${BACKTICKS}json\n{}")
        compose.setContent {
            StillwaterTheme(Palettes.default) { ChatMarkdown(content.value) }
        }
        awaitText("json")
        awaitText("{}", substring = true)
        compose.runOnIdle { content.value += "\n$BACKTICKS\n\nDone" }
        awaitText("Done")
        awaitText("{}", substring = true)
    }

    @Test fun `scrolls long lines and copies the full block while collapsed`() {
        val code = (1..20).joinToString("\n") { index ->
            if (index == 1) "a".repeat(600) else "line $index"
        }
        compose.setContent {
            StillwaterTheme(Palettes.default) {
                Box(Modifier.width(240.dp)) { ChatMarkdown("$BACKTICKS\n$code\n$BACKTICKS") }
            }
        }
        awaitText("Code")
        compose.onNodeWithText("line 20", substring = true).assertDoesNotExist()
        val scroll = compose.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.HorizontalScrollAxisRange))
        assertTrue(scroll.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].maxValue() > 0f)
        scroll.performTouchInput { swipeLeft() }
        compose.waitUntil {
            scroll.fetchSemanticsNode().config[SemanticsProperties.HorizontalScrollAxisRange].value() > 0f
        }
        compose.onNodeWithContentDescription("Copy code").performClick()
        compose.runOnIdle {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            assertEquals(code, clipboard.primaryClip!!.getItemAt(0).text.toString())
        }
        compose.onNodeWithText("Show all code").performClick()
        compose.onNodeWithText("line 20", substring = true).assertExists()
        compose.onNodeWithText("Show less code").performSemanticsAction(SemanticsActions.OnClick)
        compose.onNodeWithText("line 20", substring = true).assertDoesNotExist()
    }

    @Test fun `highlights keywords literals and comments while preserving unsupported code`() {
        val code = "val count = 12 // example"
        val tokens = chatCodeTokens(code, "kotlin")
        assertEquals(listOf("val", "12", "// example"), tokens.map { code.substring(it.range) })
        assertEquals(ChatCodeTokenKind.entries, tokens.map { it.kind })
        assertEquals(emptyList<ChatCodeToken>(), chatCodeTokens(code, "unknown"))
    }

    private companion object {
        const val BACKTICKS = "```"
    }
}
