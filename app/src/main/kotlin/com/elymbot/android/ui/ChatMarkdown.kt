package com.elymbot.android.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.sp
import org.commonmark.node.*
import org.commonmark.parser.Parser

private val chatParser = Parser.builder().build()
// A punctuation mark touching ** and a Han character on the other side make
// CommonMark reverse the delimiter's role. Separate that boundary before parsing.
private val openingStrong = Regex("""(?<=[\p{L}\p{N}])\*\*(?=[\p{P}&&[^*]])""")
private val closingStrong = Regex("""(?<=[\p{P}&&[^*]])\*\*(?=[\p{L}\p{N}])""")
private const val STRONG_BOUNDARY = "\uE000"

internal fun renderChatMarkdown(source: String, ink: Color, accent: Color): AnnotatedString {
    val adjust = "**" in source && STRONG_BOUNDARY !in source
    val input = if (adjust) {
        source.replace(openingStrong, "**$STRONG_BOUNDARY").replace(closingStrong, "$STRONG_BOUNDARY**")
    } else {
        source
    }
    fun String.displayText() = if (adjust) replace(STRONG_BOUNDARY, "") else this
    val root = chatParser.parse(input)
    val bold = SpanStyle(fontWeight = FontWeight.Bold)
    val code = SpanStyle(fontFamily = FontFamily.Monospace, background = ink.copy(alpha = 0.09f))
    var tooDeep = false
    val result = buildAnnotatedString {
        fun render(node: Node, depth: Int) {
            // Limit recursion for deeply nested external messages.
            if (depth > 64) {
                tooDeep = true
                return
            }
            fun children() {
                var child = node.firstChild
                var number = (node as? OrderedList)?.markerStartNumber ?: 1
                while (child != null) {
                    if (child is Block && child.previous != null) {
                        append(if (node is ListBlock || node is ListItem) "\n" else "\n\n")
                    }
                    if (child is ListItem) append(if (node is OrderedList) "${number++}. " else "• ")
                    render(child, depth + 1)
                    child = child.next
                }
            }
            when (node) {
                is Text -> append(node.literal.displayText())
                is StrongEmphasis -> withStyle(bold) { children() }
                is Emphasis -> withStyle(SpanStyle(fontStyle = FontStyle.Italic)) { children() }
                is Heading -> withStyle(bold.copy(fontSize = (23 - node.level).sp)) { children() }
                is BlockQuote -> withStyle(SpanStyle(color = ink.copy(alpha = 0.78f))) {
                    append("┃ ")
                    children()
                }
                is Code -> withStyle(code) { append(node.literal.displayText()) }
                is FencedCodeBlock -> withStyle(code) { append(node.literal.displayText().removeSuffix("\n")) }
                is IndentedCodeBlock -> withStyle(code) { append(node.literal.displayText().removeSuffix("\n")) }
                is Link -> withStyle(SpanStyle(color = accent, textDecoration = TextDecoration.Underline)) {
                    children()
                    if (node.firstChild !is Text || (node.firstChild as Text).literal != node.destination) {
                        append(" (${node.destination.displayText()})")
                    }
                }
                is Image -> if (node.firstChild != null) children() else append(node.destination.displayText())
                is HtmlInline -> append(node.literal.displayText())
                is HtmlBlock -> append(node.literal.displayText().removeSuffix("\n"))
                is ThematicBreak -> append("────")
                is SoftLineBreak, is HardLineBreak -> append("\n")
                else -> children()
            }
        }
        render(root, 0)
    }
    return if (tooDeep || result.isEmpty()) AnnotatedString(source) else result
}
