package com.mobileaicoder.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

private val KEYWORDS = Regex("\\b(fun|val|var|class|object|interface|import|package|return|if|else|when|for|while|do|try|catch|finally|throw|new|this|super|null|true|false|const|let|function|def|self|None|True|False|from|as|in|is|not|and|or|async|await|public|private|protected|static|void|int|string|String|enum|struct|impl|fn|use|mod|pub|match|go|func|type|export|default|extends|implements|override|suspend|lambda|with|yield|elif|except|raise|pass|print)\\b")
private val NUMBER = Regex("\\b\\d+(\\.\\d+)?\\b")
private val STRING = Regex("\"(\\\\.|[^\"\\\\\\n])*\"|'(\\\\.|[^'\\\\\\n])*'")
private val SLASH_COMMENT = Regex("//.*|/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
private val HASH_COMMENT = Regex("(?m)#.*$")
private val HTML_TAG = Regex("</?[a-zA-Z][^>]*>")

class HlColors(val keyword: Color, val string: Color, val comment: Color, val number: Color)

fun highlight(text: String, ext: String, c: HlColors): AnnotatedString {
    if (text.length > 150_000) return AnnotatedString(text)
    return buildAnnotatedString {
        append(text)
        fun mark(r: Regex, col: Color) { r.findAll(text).forEach { addStyle(SpanStyle(color = col), it.range.first, it.range.last + 1) } }
        when (ext.lowercase()) {
            "html", "htm", "xml", "svg" -> { mark(HTML_TAG, c.keyword); mark(STRING, c.string) }
            "json" -> { mark(NUMBER, c.number); mark(STRING, c.string); mark(Regex("\\b(true|false|null)\\b"), c.keyword) }
            "md", "txt" -> {}
            else -> {
                mark(KEYWORDS, c.keyword); mark(NUMBER, c.number); mark(STRING, c.string)
                if (ext.lowercase() in setOf("py", "sh", "yml", "yaml", "toml", "rb", "gradle_hash")) mark(HASH_COMMENT, c.comment) else mark(SLASH_COMMENT, c.comment)
                if (ext.lowercase() in setOf("py", "sh", "yml", "yaml", "toml")) mark(HASH_COMMENT, c.comment)
            }
        }
    }
}

class HighlightTransformation(private val ext: String, private val colors: HlColors) : VisualTransformation {
    override fun filter(text: AnnotatedString) = TransformedText(highlight(text.text, ext, colors), OffsetMapping.Identity)
}
