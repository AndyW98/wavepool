package app.stillwater.ui.ai

import android.content.ClipData
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.stillwater.ui.theme.Sw
import com.mikepenz.markdown.compose.components.markdownComponents
import com.mikepenz.markdown.compose.elements.MarkdownCodeBlock
import com.mikepenz.markdown.m3.Markdown
import com.mikepenz.markdown.model.NoOpImageTransformerImpl
import kotlinx.coroutines.launch
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode

@Composable
internal fun ChatMarkdown(content: String) {
    val noRemoteImages = remember { NoOpImageTransformerImpl() }
    val components = remember {
        markdownComponents(
            codeFence = { model ->
                val fence = remember(model.content, model.node) { readChatCodeFence(model.content, model.node) }
                ChatCodePanel(fence.code, fence.language, model.typography.code)
            },
            codeBlock = { model ->
                MarkdownCodeBlock(model.content, model.node, model.typography.code) { code, language, style ->
                    ChatCodePanel(code, language, style)
                }
            },
        )
    }
    SelectionContainer { Markdown(content, components = components, imageTransformer = noRemoteImages) }
}

private data class ChatCodeFence(val code: String, val language: String?)

/** Only the opening EOL and the EOL framing a closing fence are omitted. An open fence keeps its final content. */
private fun readChatCodeFence(source: String, node: ASTNode): ChatCodeFence {
    val children = node.children
    val language = children.firstOrNull { it.type == MarkdownTokenTypes.FENCE_LANG }
        ?.let { source.substring(it.startOffset, it.endOffset).trim().takeWhile { char -> !char.isWhitespace() } }
    val openingEnd = children.indexOfFirst { it.type == MarkdownTokenTypes.EOL }
    if (openingEnd < 0) return ChatCodeFence("", language)
    val body = children.drop(openingEnd + 1)
        .filter { it.type == MarkdownTokenTypes.CODE_FENCE_CONTENT || it.type == MarkdownTokenTypes.EOL }
    val parts = if (children.lastOrNull()?.type == MarkdownTokenTypes.CODE_FENCE_END &&
        body.lastOrNull()?.type == MarkdownTokenTypes.EOL
    ) body.dropLast(1) else body
    val code = buildString { parts.forEach { append(source, it.startOffset, it.endOffset) } }
    return ChatCodeFence(code, language)
}

@Composable
private fun ChatCodePanel(code: String, language: String?, style: TextStyle) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val preview = remember(code) {
        var end = 0
        repeat(PREVIEW_LINES) {
            end = code.indexOf('\n', end) + 1
            if (end == 0) return@remember code
        }
        if (end == code.length) code else code.substring(0, end - 1)
    }
    val expandable = preview != code
    val visible = if (expanded) code else preview
    val tokens = remember(visible, language) { chatCodeTokens(visible, language) }
    val keyword = SpanStyle(color = Sw.Accent, fontWeight = FontWeight.SemiBold)
    val literal = SpanStyle(color = Sw.Warning)
    val comment = SpanStyle(color = Sw.TextDim)
    val marked = remember(visible, tokens, keyword, literal, comment) {
        buildAnnotatedString {
            append(visible)
            for (token in tokens) {
                val tokenStyle = when (token.kind) {
                    ChatCodeTokenKind.KEYWORD -> keyword
                    ChatCodeTokenKind.LITERAL -> literal
                    ChatCodeTokenKind.COMMENT -> comment
                }
                addStyle(tokenStyle, token.range.first, token.range.last + 1)
            }
        }
    }
    Surface(color = Sw.Sidebar, shape = MaterialTheme.shapes.medium, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    language.orEmpty().ifBlank { "Code" }, Modifier.weight(1f),
                    style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                ChatIconTooltip("Copy code") {
                    IconButton(onClick = {
                        scope.launch { clipboard.setClipEntry(ClipEntry(ClipData.newPlainText("Code", code))) }
                    }) {
                        Icon(Icons.Rounded.ContentCopy, "Copy code", Modifier.size(18.dp))
                    }
                }
            }
            Text(
                marked, Modifier.horizontalScroll(rememberScrollState()).padding(bottom = 8.dp),
                style = style.copy(fontFamily = FontFamily.Monospace), color = Sw.Text, softWrap = false,
            )
            if (expandable) {
                TextButton(onClick = { expanded = !expanded }) {
                    Text(if (expanded) "Show less code" else "Show all code")
                }
            }
        }
    }
}

private const val PREVIEW_LINES = 12
