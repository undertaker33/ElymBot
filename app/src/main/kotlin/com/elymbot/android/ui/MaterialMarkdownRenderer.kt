package com.elymbot.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.commonmark.ext.gfm.strikethrough.Strikethrough
import org.commonmark.ext.gfm.strikethrough.StrikethroughExtension
import org.commonmark.ext.gfm.tables.TableBlock
import org.commonmark.ext.gfm.tables.TableBody
import org.commonmark.ext.gfm.tables.TableCell
import org.commonmark.ext.gfm.tables.TableHead
import org.commonmark.ext.gfm.tables.TableRow
import org.commonmark.ext.gfm.tables.TablesExtension
import org.commonmark.node.BlockQuote
import org.commonmark.node.BulletList
import org.commonmark.node.Code
import org.commonmark.node.Emphasis
import org.commonmark.node.FencedCodeBlock
import org.commonmark.node.HardLineBreak
import org.commonmark.node.Heading
import org.commonmark.node.HtmlBlock
import org.commonmark.node.HtmlInline
import org.commonmark.node.Image
import org.commonmark.node.IndentedCodeBlock
import org.commonmark.node.Link
import org.commonmark.node.LinkReferenceDefinition
import org.commonmark.node.ListItem
import org.commonmark.node.Node
import org.commonmark.node.OrderedList
import org.commonmark.node.Paragraph
import org.commonmark.node.SoftLineBreak
import org.commonmark.node.StrongEmphasis
import org.commonmark.node.ThematicBreak
import org.commonmark.node.Text as CommonMarkText
import org.commonmark.parser.Parser
import java.util.IdentityHashMap

// Bound parsing and the amount of UI produced from untrusted preview content.
private const val MAX_SOURCE_CHARS = 64 * 1024
private const val MAX_TEXT_CHARS = 4096
private const val MAX_NODES = 1600
private const val MAX_BLOCKS = 160
private const val MAX_TABLE_COLUMNS = 16
private const val MAX_TABLE_ROWS = 64
private const val MAX_TABLE_CELLS = 256
private const val MAX_CELLS_PER_TABLE = 128

private val markdownParser = Parser.builder()
    .maxOpenBlockParsers(16)
    .maxInlineNesting(12)
    .extensions(
        listOf(
            TablesExtension.builder().maxCells(MAX_CELLS_PER_TABLE).build(),
            StrikethroughExtension.create(),
        )
    )
    .build()
private val markdownParseMutex = Mutex()

internal sealed interface MaterialMarkdownInline {
    data class Plain(val text: String) : MaterialMarkdownInline
    data class Bold(val children: List<MaterialMarkdownInline>) : MaterialMarkdownInline
    data class Italic(val children: List<MaterialMarkdownInline>) : MaterialMarkdownInline
    data class Strikethrough(val children: List<MaterialMarkdownInline>) : MaterialMarkdownInline
    data class Code(val code: String) : MaterialMarkdownInline
    data class Link(val label: List<MaterialMarkdownInline>, val target: String) : MaterialMarkdownInline
    data class Image(val alt: String) : MaterialMarkdownInline
}

internal sealed interface MaterialMarkdownBlock {
    data class Heading(val level: Int, val inlines: List<MaterialMarkdownInline>) : MaterialMarkdownBlock
    data class Paragraph(val inlines: List<MaterialMarkdownInline>) : MaterialMarkdownBlock
    data class BulletListItem(
        val depth: Int,
        val inlines: List<MaterialMarkdownInline>,
        val checked: Boolean? = null,
        val children: List<MaterialMarkdownBlock> = emptyList(),
    ) : MaterialMarkdownBlock
    data class OrderedListItem(
        val depth: Int,
        val number: String,
        val inlines: List<MaterialMarkdownInline>,
        val children: List<MaterialMarkdownBlock> = emptyList(),
    ) : MaterialMarkdownBlock
    data class BlockQuote(val blocks: List<MaterialMarkdownBlock>) : MaterialMarkdownBlock
    data class CodeBlock(val language: String?, val code: String) : MaterialMarkdownBlock
    data class Table(
        val headers: List<List<MaterialMarkdownInline>>,
        val rows: List<List<List<MaterialMarkdownInline>>>,
    ) : MaterialMarkdownBlock
    data class Raw(val source: String, val chunks: List<String> = markdownRawChunks(source)) : MaterialMarkdownBlock
    data object HorizontalRule : MaterialMarkdownBlock
}

internal data class MaterialMarkdownPalette(
    val ink: Color,
    val muted: Color,
    val accent: Color,
    val codeBackground: Color,
)

@Composable
internal fun materialMarkdownPalette(): MaterialMarkdownPalette {
    val colors = ElymColors
    return MaterialMarkdownPalette(colors.ink, colors.muted, colors.accent, colors.surfaceHigh)
}

internal class MaterialMarkdownDocument(
    val blocks: List<MaterialMarkdownBlock>,
    val palette: MaterialMarkdownPalette,
    private val text: Map<List<MaterialMarkdownInline>, AnnotatedString>,
) {
    fun textFor(inlines: List<MaterialMarkdownInline>): AnnotatedString = text.getValue(inlines)
}

internal suspend fun prepareMaterialMarkdown(
    source: String,
    palette: MaterialMarkdownPalette,
): MaterialMarkdownDocument = withContext(Dispatchers.Default) {
    markdownParseMutex.withLock { prepareMarkdownDocument(parseMarkdownBlocks(source), palette) }
}

private fun prepareMarkdownDocument(
    blocks: List<MaterialMarkdownBlock>,
    palette: MaterialMarkdownPalette,
): MaterialMarkdownDocument {
    val text = IdentityHashMap<List<MaterialMarkdownInline>, AnnotatedString>()
    fun add(inlines: List<MaterialMarkdownInline>) {
        text[inlines] = buildMarkdownAnnotatedString(
            inlines, palette.ink, palette.muted, palette.accent, palette.codeBackground,
        )
    }
    fun visit(items: List<MaterialMarkdownBlock>) {
        for (block in items) {
            when (block) {
                is MaterialMarkdownBlock.Heading -> add(block.inlines)
                is MaterialMarkdownBlock.Paragraph -> add(block.inlines)
                is MaterialMarkdownBlock.BulletListItem -> {
                    add(block.inlines)
                    visit(block.children)
                }
                is MaterialMarkdownBlock.OrderedListItem -> {
                    add(block.inlines)
                    visit(block.children)
                }
                is MaterialMarkdownBlock.BlockQuote -> visit(block.blocks)
                is MaterialMarkdownBlock.Table -> {
                    block.headers.forEach(::add)
                    block.rows.forEach { it.forEach(::add) }
                }
                is MaterialMarkdownBlock.CodeBlock, is MaterialMarkdownBlock.Raw,
                MaterialMarkdownBlock.HorizontalRule -> Unit
            }
        }
    }
    visit(blocks)
    return MaterialMarkdownDocument(blocks, palette, text)
}

/**
 * Parse only bounded input. If any bound is exceeded, show the complete source as literal text.
 * The caller keeps the original text for editing; links and images are never opened or fetched.
 */
internal fun parseMarkdownBlocks(source: String): List<MaterialMarkdownBlock> {
    if (source.isEmpty()) return emptyList()
    if (source.length > MAX_SOURCE_CHARS) return listOf(MaterialMarkdownBlock.Raw(source))
    return try {
        val blocks = MarkdownProjection().blocks(markdownParser.parse(source).firstChild, 0)
        if (blocks.isEmpty() && source.isNotBlank()) listOf(MaterialMarkdownBlock.Raw(source)) else blocks
    } catch (_: IllegalArgumentException) {
        // The table extension also signals its cell limit with IllegalArgumentException.
        listOf(MaterialMarkdownBlock.Raw(source))
    }
}

private class MarkdownProjection {
    private var nodes = 0
    private var blockCount = 0
    private var cells = 0

    private fun node() {
        require(++nodes <= MAX_NODES)
    }

    private fun block() {
        require(++blockCount <= MAX_BLOCKS)
    }

    fun blocks(first: Node?, listDepth: Int): List<MaterialMarkdownBlock> {
        val result = ArrayList<MaterialMarkdownBlock>()
        var current = first
        while (current != null) {
            node()
            block()
            when (val item = current) {
                is Heading -> result.add(MaterialMarkdownBlock.Heading(item.level, textInlines(item)))
                is Paragraph -> result.add(MaterialMarkdownBlock.Paragraph(textInlines(item)))
                is BlockQuote -> result.add(MaterialMarkdownBlock.BlockQuote(blocks(item.firstChild, listDepth)))
                is BulletList -> listItems(item, listDepth, null, result)
                is OrderedList -> listItems(item, listDepth, item.startNumber, result)
                is FencedCodeBlock -> {
                    require(item.literal.length <= MAX_TEXT_CHARS)
                    result.add(
                        MaterialMarkdownBlock.CodeBlock(
                            item.info?.trim()?.substringBefore(' ')?.takeIf { it.isNotEmpty() },
                            item.literal.removeSuffix("\n"),
                        )
                    )
                }
                is IndentedCodeBlock -> {
                    require(item.literal.length <= MAX_TEXT_CHARS)
                    result.add(MaterialMarkdownBlock.CodeBlock(null, item.literal.removeSuffix("\n")))
                }
                is HtmlBlock -> {
                    require(item.literal.length <= MAX_TEXT_CHARS)
                    result.add(MaterialMarkdownBlock.Paragraph(listOf(MaterialMarkdownInline.Plain(item.literal.removeSuffix("\n")))))
                }
                is ThematicBreak -> result.add(MaterialMarkdownBlock.HorizontalRule)
                // Definitions are resolved into links by the parser and have no visible content.
                is LinkReferenceDefinition -> Unit
                is TableBlock -> result.add(table(item))
                else -> throw IllegalArgumentException("Unsupported Markdown block")
            }
            current = current.next
        }
        return result
    }

    private fun listItems(
        list: Node,
        depth: Int,
        start: Int?,
        result: MutableList<MaterialMarkdownBlock>,
    ) {
        var item = list.firstChild
        var index = 0
        while (item != null) {
            require(item is ListItem)
            node()
            block()
            val first = item.firstChild
            val body = if (first is Paragraph) {
                node()
                textInlines(first)
            } else {
                emptyList()
            }
            val rest = blocks(if (first is Paragraph) first.next else first, depth + 1)
            if (start == null) {
                val (checked, content) = taskItem(body)
                result.add(MaterialMarkdownBlock.BulletListItem(depth, content, checked, rest))
            } else {
                result.add(MaterialMarkdownBlock.OrderedListItem(depth, (start + index).toString(), body, rest))
            }
            index++
            item = item.next
        }
    }

    private fun taskItem(body: List<MaterialMarkdownInline>): Pair<Boolean?, List<MaterialMarkdownInline>> {
        val first = body.firstOrNull() as? MaterialMarkdownInline.Plain ?: return null to body
        val checked = when {
            first.text.startsWith("[x] ", ignoreCase = true) -> true
            first.text.startsWith("[ ] ") -> false
            else -> return null to body
        }
        val remainder = first.text.substring(4)
        val content = if (remainder.isEmpty()) body.drop(1) else listOf(MaterialMarkdownInline.Plain(remainder)) + body.drop(1)
        return checked to content
    }

    private fun table(table: TableBlock): MaterialMarkdownBlock.Table {
        var headers: List<List<MaterialMarkdownInline>>? = null
        val rows = ArrayList<List<List<MaterialMarkdownInline>>>()
        var section = table.firstChild
        while (section != null) {
            node()
            require(section is TableHead || section is TableBody)
            var row = section.firstChild
            while (row != null) {
                node()
                require(row is TableRow)
                val values = ArrayList<List<MaterialMarkdownInline>>()
                var cell = row.firstChild
                while (cell != null) {
                    node()
                    require(cell is TableCell && values.size < MAX_TABLE_COLUMNS && ++cells <= MAX_TABLE_CELLS)
                    values.add(textInlines(cell))
                    cell = cell.next
                }
                if (section is TableHead) {
                    require(headers == null)
                    headers = values
                } else {
                    require(rows.size < MAX_TABLE_ROWS)
                    rows.add(values)
                }
                row = row.next
            }
            section = section.next
        }
        return MaterialMarkdownBlock.Table(requireNotNull(headers), rows)
    }

    private fun textInlines(parent: Node): List<MaterialMarkdownInline> =
        inlines(parent).also { require(flattenMarkdownInlines(it).length <= MAX_TEXT_CHARS) }

    private fun inlines(parent: Node): List<MaterialMarkdownInline> {
        val result = ArrayList<MaterialMarkdownInline>()
        val plain = StringBuilder()
        fun flush() {
            if (plain.isNotEmpty()) {
                result.add(MaterialMarkdownInline.Plain(plain.toString()))
                plain.setLength(0)
            }
        }
        var child = parent.firstChild
        while (child != null) {
            node()
            when (val item = child) {
                is CommonMarkText -> plain.append(item.literal)
                is HtmlInline -> plain.append(item.literal)
                is SoftLineBreak, is HardLineBreak -> plain.append('\n')
                else -> {
                    flush()
                    result.add(
                        when (item) {
                            is StrongEmphasis -> MaterialMarkdownInline.Bold(inlines(item))
                            is Emphasis -> MaterialMarkdownInline.Italic(inlines(item))
                            is Strikethrough -> MaterialMarkdownInline.Strikethrough(inlines(item))
                            is Code -> MaterialMarkdownInline.Code(item.literal)
                            is Link -> MaterialMarkdownInline.Link(inlines(item), item.destination)
                            is Image -> {
                                val alt = flattenMarkdownInlines(inlines(item))
                                MaterialMarkdownInline.Image(alt.ifBlank { item.destination })
                            }
                            else -> throw IllegalArgumentException("Unsupported Markdown inline")
                        }
                    )
                }
            }
            child = child.next
        }
        flush()
        return result
    }
}

internal fun flattenMarkdownInlines(inlines: List<MaterialMarkdownInline>): String = buildString {
    fun appendAll(nodes: List<MaterialMarkdownInline>) {
        for (node in nodes) {
            when (node) {
                is MaterialMarkdownInline.Plain -> append(node.text)
                is MaterialMarkdownInline.Bold -> appendAll(node.children)
                is MaterialMarkdownInline.Italic -> appendAll(node.children)
                is MaterialMarkdownInline.Strikethrough -> appendAll(node.children)
                is MaterialMarkdownInline.Code -> append(node.code)
                is MaterialMarkdownInline.Link -> appendAll(node.label)
                is MaterialMarkdownInline.Image -> append(node.alt)
            }
        }
    }
    appendAll(inlines)
}

@Composable
internal fun MaterialMarkdownContent(
    document: MaterialMarkdownDocument,
    modifier: Modifier = Modifier,
) {
    val palette = materialMarkdownPalette()
    var styled by remember(document) { mutableStateOf(document) }
    if (styled.palette != palette) {
        LaunchedEffect(document, palette) {
            styled = withContext(Dispatchers.Default) { prepareMarkdownDocument(document.blocks, palette) }
        }
    }
    val codeBackground = ElymColors.surfaceHigh
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        styled.blocks.forEach { block ->
            MaterialMarkdownBlockView(block = block, document = styled, codeBackground = codeBackground)
        }
    }
}

@Composable
private fun MaterialMarkdownBlockView(
    block: MaterialMarkdownBlock,
    document: MaterialMarkdownDocument,
    codeBackground: Color,
) {
    val inkColor = Ink
    val mutedColor = Muted
    val accentColor = Accent
    val lineColor = Line
    when (block) {
        is MaterialMarkdownBlock.Heading -> {
            val fontSize = when (block.level) {
                1 -> 21.sp
                2 -> 18.sp
                3 -> 16.5.sp
                4 -> 15.5.sp
                else -> 14.5.sp
            }
            val lineHeight = when (block.level) {
                1 -> 29.sp
                2 -> 26.sp
                3 -> 24.sp
                else -> 22.sp
            }
            val annotated = document.textFor(block.inlines)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = if (block.level <= 2) 4.dp else 2.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = annotated,
                    color = inkColor,
                    fontSize = fontSize,
                    lineHeight = lineHeight,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.semantics { heading() },
                )
                if (block.level == 1) {
                    HorizontalDivider(color = lineColor.copy(alpha = 0.7f))
                }
            }
        }
        is MaterialMarkdownBlock.Paragraph -> {
            val annotated = document.textFor(block.inlines)
            Text(
                text = annotated,
                color = inkColor,
                fontSize = 15.sp,
                lineHeight = 24.sp,
                modifier = Modifier.fillMaxWidth(),
            )
        }
        is MaterialMarkdownBlock.BulletListItem -> {
            val annotated = document.textFor(block.inlines)
            val marker = when (block.checked) {
                true -> "☑"
                false -> "☐"
                null -> "•"
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = (block.depth * 14).dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = marker,
                    color = if (block.checked == true) accentColor else mutedColor,
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = annotated,
                    color = inkColor,
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    modifier = Modifier.weight(1f),
                )
            }
            MarkdownListChildren(block.children, block.depth, document, codeBackground)
        }
        is MaterialMarkdownBlock.OrderedListItem -> {
            val annotated = document.textFor(block.inlines)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = (block.depth * 14).dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Text(
                    text = "${block.number}.",
                    color = mutedColor,
                    fontSize = 14.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = annotated,
                    color = inkColor,
                    fontSize = 15.sp,
                    lineHeight = 24.sp,
                    modifier = Modifier.weight(1f),
                )
            }
            MarkdownListChildren(block.children, block.depth, document, codeBackground)
        }
        is MaterialMarkdownBlock.BlockQuote -> {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(codeBackground.copy(alpha = 0.65f))
                    .drawBehind {
                        drawRect(accentColor.copy(alpha = 0.65f), size = Size(3.dp.toPx(), size.height))
                    }
                    .padding(start = 13.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                block.blocks.forEach { inner ->
                    MaterialMarkdownBlockView(block = inner, document = document, codeBackground = codeBackground)
                }
            }
        }
        is MaterialMarkdownBlock.CodeBlock -> {
            val shape = RoundedCornerShape(12.dp)
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = shape,
                color = codeBackground,
                border = BorderStroke(1.dp, lineColor.copy(alpha = 0.75f)),
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (!block.language.isNullOrBlank()) {
                        Text(
                            text = block.language,
                            color = mutedColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                    Box(modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())) {
                        Text(
                            text = block.code,
                            color = inkColor,
                            fontSize = 13.sp,
                            lineHeight = 20.sp,
                            fontFamily = FontFamily.Monospace,
                        )
                    }
                }
            }
        }
        is MaterialMarkdownBlock.Table -> {
            val shape = RoundedCornerShape(12.dp)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(shape)
                    .border(1.dp, lineColor.copy(alpha = 0.8f), shape)
                    .horizontalScroll(rememberScrollState()),
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .background(codeBackground)
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        block.headers.forEach { cell ->
                            val annotated = document.textFor(cell)
                            Text(
                                text = annotated,
                                color = inkColor,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.width(140.dp),
                            )
                        }
                    }
                    block.rows.forEach { row ->
                        HorizontalDivider(color = lineColor.copy(alpha = 0.65f))
                        Row(
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            row.forEach { cell ->
                                val annotated = document.textFor(cell)
                                Text(
                                    text = annotated,
                                    color = inkColor,
                                    fontSize = 13.sp,
                                    lineHeight = 19.sp,
                                    modifier = Modifier.width(140.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        is MaterialMarkdownBlock.Raw -> {
            // Limit initial layout for large or complex input; all source remains available.
            var visibleChunks by remember(block.source) { mutableIntStateOf(minOf(8, block.chunks.size)) }
            Column {
                repeat(visibleChunks) { index ->
                    Text(
                        text = block.chunks[index],
                        color = inkColor,
                        fontSize = 13.sp,
                        lineHeight = 21.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
                if (visibleChunks < block.chunks.size) {
                    TextButton(onClick = { visibleChunks = minOf(visibleChunks + 8, block.chunks.size) }) {
                        Text(stringResource(R.string.ms_load_more))
                    }
                }
            }
        }
        MaterialMarkdownBlock.HorizontalRule -> {
            HorizontalDivider(
                modifier = Modifier.padding(vertical = 4.dp),
                color = lineColor,
            )
        }
    }
}

@Composable
private fun MarkdownListChildren(
    children: List<MaterialMarkdownBlock>,
    depth: Int,
    document: MaterialMarkdownDocument,
    codeBackground: Color,
) {
    if (children.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        children.forEach { child ->
            if (child is MaterialMarkdownBlock.BulletListItem || child is MaterialMarkdownBlock.OrderedListItem) {
                MaterialMarkdownBlockView(child, document, codeBackground)
            } else {
                Box(Modifier.padding(start = ((depth + 1) * 14).dp)) {
                    MaterialMarkdownBlockView(child, document, codeBackground)
                }
            }
        }
    }
}

internal fun markdownRawChunks(source: String): List<String> {
    if (source.isEmpty()) return emptyList()
    val chunks = ArrayList<String>()
    var start = 0
    while (start < source.length) {
        var end = start + minOf(2048, source.length - start)
        if (end < source.length) {
            if (source[end - 1].isHighSurrogate() && source[end].isLowSurrogate()) end--
            var newline = end - 1
            val lowerBound = start + 1536
            while (newline >= lowerBound && source[newline] != '\n') newline--
            if (newline >= lowerBound) end = newline + 1
        }
        chunks.add(source.substring(start, end))
        start = end
    }
    return chunks
}

private fun buildMarkdownAnnotatedString(
    inlines: List<MaterialMarkdownInline>,
    inkColor: Color,
    mutedColor: Color,
    accentColor: Color,
    codeBackground: Color,
): AnnotatedString = buildAnnotatedString {
    fun appendInlines(nodes: List<MaterialMarkdownInline>) {
        for (node in nodes) {
            when (node) {
                is MaterialMarkdownInline.Plain -> append(node.text)
                is MaterialMarkdownInline.Bold -> {
                    pushStyle(SpanStyle(fontWeight = FontWeight.Bold))
                    appendInlines(node.children)
                    pop()
                }
                is MaterialMarkdownInline.Italic -> {
                    pushStyle(SpanStyle(fontStyle = FontStyle.Italic))
                    appendInlines(node.children)
                    pop()
                }
                is MaterialMarkdownInline.Strikethrough -> {
                    pushStyle(SpanStyle(textDecoration = TextDecoration.LineThrough, color = mutedColor))
                    appendInlines(node.children)
                    pop()
                }
                is MaterialMarkdownInline.Code -> {
                    pushStyle(
                        SpanStyle(
                            fontFamily = FontFamily.Monospace,
                            fontSize = 13.sp,
                            color = inkColor,
                            background = codeBackground,
                        ),
                    )
                    append(node.code)
                    pop()
                }
                is MaterialMarkdownInline.Link -> {
                    pushStyle(SpanStyle(color = accentColor, textDecoration = TextDecoration.Underline))
                    appendInlines(node.label)
                    pop()
                }
                is MaterialMarkdownInline.Image -> {
                    if (node.alt.isNotBlank()) {
                        pushStyle(SpanStyle(color = mutedColor, fontStyle = FontStyle.Italic))
                        append(node.alt)
                        pop()
                    }
                }
            }
        }
    }
    appendInlines(inlines)
}
