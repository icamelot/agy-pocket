package com.agymobile.app.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle

/**
 * Lightweight, zero-jank native Kotlin syntax highlighter for code blocks (Tokyo Night / One Dark palette).
 */
object CodeHighlighter {
    private val colorDefault = Color(0xFFE6EDF3)
    private val colorKeyword = Color(0xFFC792EA)
    private val colorString = Color(0xFF98C379)
    private val colorComment = Color(0xFF6B788E)
    private val colorNumber = Color(0xFFF78C6C)
    private val colorType = Color(0xFF61AFEF)
    private val colorAnnotation = Color(0xFFE5C07B)

    private val commonKeywords = setOf(
        "def", "class", "return", "if", "elif", "else", "for", "while", "in", "not", "and", "or",
        "import", "from", "as", "try", "except", "finally", "with", "yield", "async", "await",
        "pass", "break", "continue", "lambda", "raise", "True", "False", "None",
        "fun", "val", "var", "object", "interface", "sealed", "data", "suspend", "override",
        "private", "public", "internal", "protected", "when", "is", "null", "true", "false",
        "package", "companion", "init", "this", "super", "throw", "catch",
        "const", "let", "function", "export", "default", "new", "typeof", "void", "enum", "struct",
        "impl", "pub", "fn", "match", "mut", "use", "mod", "crate", "ref", "static",
        "func", "go", "defer", "chan", "select", "range", "type", "map",
        "SELECT", "FROM", "WHERE", "INSERT", "INTO", "VALUES", "UPDATE", "SET", "DELETE",
        "CREATE", "TABLE", "INDEX", "ORDER", "BY", "GROUP", "LIMIT", "JOIN", "ON", "AND", "OR", "AS",
        "echo", "export", "fi", "then", "do", "done", "case", "esac", "local", "exit",
    )

    private val tokenRegex = Regex(
        pattern = """(#[^\n]*|//[^\n]*|/\*[\s\S]*?\*/|""" +
            """"(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`|""" +
            """@[A-Za-z_][A-Za-z0-9_]*|""" +
            """\b\d+(?:\.\d+)?\b|""" +
            """\b[A-Za-z_][A-Za-z0-9_]*\b)""",
    )

    fun highlight(code: String, language: String): AnnotatedString {
        if (code.isEmpty()) return AnnotatedString("")
        val lang = language.lowercase().trim()
        val isHashCommentLang = lang in setOf("py", "python", "sh", "bash", "zsh", "shell", "yaml", "yml", "toml", "dockerfile", "rb", "ruby", "r")
        val isJson = lang == "json"

        return buildAnnotatedString {
            var cursor = 0
            for (m in tokenRegex.findAll(code)) {
                if (m.range.first > cursor) {
                    withStyle(SpanStyle(color = colorDefault)) {
                        append(code.substring(cursor, m.range.first))
                    }
                }
                val tok = m.value
                val style = when {
                    tok.startsWith("//") || tok.startsWith("/*") ->
                        SpanStyle(color = colorComment, fontStyle = FontStyle.Italic)

                    tok.startsWith("#") && (isHashCommentLang || lang.isBlank()) ->
                        SpanStyle(color = colorComment, fontStyle = FontStyle.Italic)

                    tok.startsWith("\"") || tok.startsWith("'") || tok.startsWith("`") -> {
                        var isJsonKey = false
                        if (isJson) {
                            var j = m.range.last + 1
                            while (j < code.length && code[j].isWhitespace()) j++
                            isJsonKey = j < code.length && code[j] == ':'
                        }
                        if (isJsonKey) {
                            SpanStyle(color = colorType)
                        } else {
                            SpanStyle(color = colorString)
                        }
                    }

                    tok.startsWith("@") -> SpanStyle(color = colorAnnotation)
                    tok[0].isDigit() -> SpanStyle(color = colorNumber)
                    tok in commonKeywords -> SpanStyle(color = colorKeyword, fontWeight = FontWeight.Medium)
                    tok[0].isUpperCase() && tok.length > 1 && tok.any { it.isLowerCase() } ->
                        SpanStyle(color = colorType)

                    else -> SpanStyle(color = colorDefault)
                }
                withStyle(style) { append(tok) }
                cursor = m.range.last + 1
            }
            if (cursor < code.length) {
                withStyle(SpanStyle(color = colorDefault)) {
                    append(code.substring(cursor))
                }
            }
        }
    }
}
