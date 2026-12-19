package app.stillwater.ui.ai

internal enum class ChatCodeTokenKind { KEYWORD, LITERAL, COMMENT }
internal data class ChatCodeToken(val range: IntRange, val kind: ChatCodeTokenKind)

/** Lightweight highlighting. Text and unsupported language labels use the same monospaced panel. */
internal fun chatCodeTokens(code: String, label: String?): List<ChatCodeToken> {
    val language = label?.trim()?.takeWhile { !it.isWhitespace() }?.lowercase()
    val syntax = when (language) {
        "kt", "kotlin", "java", "js", "javascript", "jsx", "ts", "typescript", "tsx",
        "c", "cpp", "c++", "cs", "csharp", "go", "rust", "rs", "swift" -> cStyle
        "py", "python", "rb", "ruby", "sh", "bash", "zsh", "shell", "fish", "yaml", "yml", "toml" -> hashStyle
        "sql" -> sqlStyle
        "json" -> jsonStyle
        else -> return emptyList()
    }
    return syntax.tokens.findAll(code).mapNotNull { match ->
        val kind = when {
            match.groups["comment"] != null -> ChatCodeTokenKind.COMMENT
            match.groups["literal"] != null -> ChatCodeTokenKind.LITERAL
            match.value.lowercase() in syntax.keywords -> ChatCodeTokenKind.KEYWORD
            else -> null
        }
        kind?.let { ChatCodeToken(match.range, it) }
    }.toList()
}

private class Syntax(comment: String, keywords: String) {
    val tokens = Regex(
        """(?<comment>${comment})|(?<literal>"(?:[^"\\\r\n]++|\\.)*+"|'(?:[^'\\\r\n]++|\\.)*+'|\b\d+(?:\.\d+)?\b)|\b[A-Za-z_]\w*\b""",
    )
    val keywords = keywords.split(' ').toSet()
}

private val cStyle = Syntax(
    """//[^\r\n]*|/\*[\s\S]*?(?:\*/|\z)""",
    "as async await break case catch class const continue default defer else enum export extends false fn for fun func " +
        "if import in interface let match new null object package private public return static struct super switch this " +
        "throw true try type unsafe use val var void when while yield",
)
private val hashStyle = Syntax(
    """#[^\r\n]*""",
    "and as async await break case class continue def do done elif else end except export false fi finally for from " +
        "function if import in lambda local nil none not null or pass raise return then true try until while with yield",
)
private val sqlStyle = Syntax(
    """--[^\r\n]*|/\*[\s\S]*?(?:\*/|\z)""",
    "alter and as by case create delete distinct drop else end exists false from group having insert into join limit " +
        "not null on or order select set table then true union update values when where",
)
private val jsonStyle = Syntax("(?!)", "false null true")
