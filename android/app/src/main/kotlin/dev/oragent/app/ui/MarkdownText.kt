package dev.oragent.app.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

// ---------------------------------------------------------------------------
// Inline AnnotatedString builder
// ---------------------------------------------------------------------------

internal fun buildInlineAnnotatedString(
    tokens: List<InlineToken>,
    linkColor: Color,
    codeBackground: Color,
): AnnotatedString {
    val builder = AnnotatedString.Builder()
    appendInlineTokens(builder, tokens, SpanStyle(), linkColor, codeBackground)
    return builder.toAnnotatedString()
}

private fun appendInlineTokens(
    builder: AnnotatedString.Builder,
    tokens: List<InlineToken>,
    baseStyle: SpanStyle,
    linkColor: Color,
    codeBackground: Color,
    allowLinks: Boolean = true,
) {
    for (token in tokens) {
        when (token) {
            is InlineToken.Text -> builder.withStyle(baseStyle) { append(token.text) }
            is InlineToken.Code -> {
                val style = baseStyle.merge(
                    SpanStyle(
                        fontFamily = FontFamily.Monospace,
                        background = codeBackground,
                    ),
                )
                builder.withStyle(style) { append(token.text) }
            }
            is InlineToken.Bold -> {
                val style = baseStyle.merge(SpanStyle(fontWeight = FontWeight.Bold))
                appendInlineTokens(builder, token.children, style, linkColor, codeBackground, allowLinks)
            }
            is InlineToken.Italic -> {
                val style = baseStyle.merge(SpanStyle(fontStyle = FontStyle.Italic))
                appendInlineTokens(builder, token.children, style, linkColor, codeBackground, allowLinks)
            }
            is InlineToken.BoldItalic -> {
                val style = baseStyle.merge(
                    SpanStyle(fontWeight = FontWeight.Bold, fontStyle = FontStyle.Italic),
                )
                appendInlineTokens(builder, token.children, style, linkColor, codeBackground, allowLinks)
            }
            is InlineToken.Strikethrough -> {
                val style = baseStyle.merge(SpanStyle(textDecoration = TextDecoration.LineThrough))
                appendInlineTokens(builder, token.children, style, linkColor, codeBackground, allowLinks)
            }
            is InlineToken.Link -> {
                if (allowLinks && isSafeExternalUrl(token.url)) {
                    val linkSpan = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
                    val pressedSpan = SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline,
                        background = linkColor.copy(alpha = 0.12f),
                    )
                    val annotation = LinkAnnotation.Url(
                        url = token.url,
                        styles = TextLinkStyles(style = linkSpan, pressedStyle = pressedSpan),
                    )
                    builder.pushLink(annotation)
                    appendInlineTokens(
                        builder,
                        token.label,
                        baseStyle.merge(linkSpan),
                        linkColor,
                        codeBackground,
                        allowLinks,
                    )
                    builder.pop()
                } else {
                    appendInlineTokens(builder, token.label, baseStyle, linkColor, codeBackground, allowLinks = false)
                }
            }
            is InlineToken.AutoLink -> {
                if (allowLinks && isSafeExternalUrl(token.url)) {
                    val linkSpan = SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline)
                    val pressedSpan = SpanStyle(
                        color = linkColor,
                        textDecoration = TextDecoration.Underline,
                        background = linkColor.copy(alpha = 0.12f),
                    )
                    val annotation = LinkAnnotation.Url(
                        url = token.url,
                        styles = TextLinkStyles(style = linkSpan, pressedStyle = pressedSpan),
                    )
                    builder.pushLink(annotation)
                    builder.withStyle(baseStyle.merge(linkSpan)) { append(token.url) }
                    builder.pop()
                } else {
                    builder.withStyle(baseStyle) { append(token.url) }
                }
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Compose renderer
// ---------------------------------------------------------------------------

@Composable
fun MarkdownText(markdown: String, modifier: Modifier = Modifier) {
    val blocks = remember(markdown) { parseMarkdownBlocks(markdown) }
    SelectionContainer {
        Column(
            modifier = modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            blocks.forEachIndexed { index, block ->
                when (block) {
                    is MarkdownBlock.Heading -> RenderHeading(block, isFirst = index == 0)
                    is MarkdownBlock.CodeBlock -> RenderCodeBlock(block)
                    is MarkdownBlock.BulletList -> RenderBulletList(block)
                    is MarkdownBlock.OrderedList -> RenderOrderedList(block)
                    is MarkdownBlock.Blockquote -> RenderBlockquote(block)
                    MarkdownBlock.HorizontalRule -> RenderHorizontalRule()
                    is MarkdownBlock.Table -> RenderTable(block)
                    is MarkdownBlock.Paragraph -> RenderParagraph(block)
                }
            }
        }
    }
}

@Composable
private fun rememberInlineAnnotated(text: String): AnnotatedString {
    val tokens = remember(text) { parseInlineMarkdown(text) }
    val linkColor = MaterialTheme.colorScheme.primary
    val codeBackground = MaterialTheme.colorScheme.surfaceContainerHigh
    return remember(tokens, linkColor, codeBackground) {
        buildInlineAnnotatedString(tokens, linkColor, codeBackground)
    }
}

@Composable
private fun RenderHeading(block: MarkdownBlock.Heading, isFirst: Boolean) {
    val style = when (block.level) {
        1 -> MaterialTheme.typography.headlineSmall
        2 -> MaterialTheme.typography.titleLarge
        3 -> MaterialTheme.typography.titleMedium
        else -> MaterialTheme.typography.titleSmall
    }
    val topPadding = when {
        isFirst -> 0.dp
        block.level <= 2 -> 14.dp
        else -> 8.dp
    }
    Text(
        text = rememberInlineAnnotated(block.text),
        style = style,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(top = topPadding, bottom = 0.dp),
    )
}

@Composable
private fun RenderParagraph(block: MarkdownBlock.Paragraph) {
    Text(
        text = rememberInlineAnnotated(block.text),
        style = MaterialTheme.typography.bodyMedium,
    )
}

@Composable
private fun RenderCodeBlock(block: MarkdownBlock.CodeBlock) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        color = colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            if (!block.language.isNullOrBlank()) {
                Text(
                    text = block.language,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                )
            }
            Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                Text(
                    text = block.code,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = colorScheme.onSurface,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun RenderBlockquote(block: MarkdownBlock.Blockquote) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(MaterialTheme.shapes.medium)
            .background(colorScheme.surfaceContainerLow),
    ) {
        Box(
            modifier = Modifier
                .width(3.dp)
                .fillMaxHeight()
                .background(colorScheme.primary),
        )
        Text(
            text = rememberInlineAnnotated(block.lines),
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurface,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp, vertical = 8.dp),
        )
    }
}

@Composable
private fun RenderHorizontalRule() {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outlineVariant,
        modifier = Modifier.padding(vertical = 2.dp),
    )
}

@Composable
private fun RenderBulletList(block: MarkdownBlock.BulletList) {
    val colorScheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        block.items.forEach { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = (item.level.coerceAtLeast(0) * 18).dp),
            ) {
                Text(
                    text = "•",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.primary,
                    modifier = Modifier
                        .widthIn(min = 18.dp)
                        .padding(end = 6.dp),
                )
                Text(
                    text = rememberInlineAnnotated(item.text),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun RenderOrderedList(block: MarkdownBlock.OrderedList) {
    val colorScheme = MaterialTheme.colorScheme
    val markerWidth = remember(block) {
        val maxDigits = block.items.maxOfOrNull { "${it.number}.".length } ?: 1
        (maxDigits * 8 + 6).dp
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        block.items.forEach { item ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = (item.level.coerceAtLeast(0) * 18).dp),
            ) {
                Text(
                    text = "${item.number}.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = colorScheme.onSurfaceVariant,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .widthIn(min = markerWidth)
                        .padding(end = 6.dp),
                )
                Text(
                    text = rememberInlineAnnotated(item.text),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun RenderTable(block: MarkdownBlock.Table) {
    val colorScheme = MaterialTheme.colorScheme
    val columnCount = block.headers.size.coerceAtLeast(1)
    val desiredWidths = remember(block) {
        List(columnCount) { column ->
            val headerWidth = displayWidth(block.headers.getOrElse(column) { "" })
            val maxContentWidth = block.rows.fold(headerWidth) { widest, row ->
                maxOf(widest, displayWidth(row.getOrElse(column) { "" }))
            }
            (maxContentWidth.coerceIn(4, 28) * 7 + 20).dp
        }
    }
    val contentWidth = desiredWidths.fold(0.dp) { total, width -> total + width } + (columnCount - 1).dp
    Surface(
        color = colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
            val columnWidths: List<Dp>
            val rowWidth: Dp
            if (columnCount == 2 && maxWidth >= 180.dp) {
                val firstWidth = desiredWidths[0].coerceIn(72.dp, maxWidth * 0.40f)
                val secondWidth = (maxWidth - firstWidth - 1.dp).coerceAtLeast(100.dp)
                columnWidths = listOf(firstWidth, secondWidth)
                rowWidth = maxWidth
            } else {
                columnWidths = desiredWidths
                rowWidth = maxOf(contentWidth, maxWidth)
            }
            Box(modifier = Modifier.horizontalScroll(rememberScrollState())) {
                Column {
                    RenderTableRow(block.headers, columnWidths, rowWidth, isHeader = true)
                    block.rows.forEach { row ->
                        HorizontalDivider(color = colorScheme.outlineVariant)
                        RenderTableRow(row, columnWidths, rowWidth, isHeader = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun RenderTableRow(
    cells: List<String>,
    columnWidths: List<Dp>,
    rowWidth: Dp,
    isHeader: Boolean,
) {
    val colorScheme = MaterialTheme.colorScheme
    val background = if (isHeader) colorScheme.surfaceContainerHigh else Color.Transparent
    Row(
        modifier = Modifier
            .width(rowWidth)
            .height(IntrinsicSize.Min)
            .background(background),
    ) {
        columnWidths.forEachIndexed { index, columnWidth ->
            if (index > 0) {
                VerticalDivider(
                    color = colorScheme.outlineVariant,
                    modifier = Modifier.fillMaxHeight(),
                )
            }
            Box(
                modifier = Modifier
                    .width(columnWidth)
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                Text(
                    text = rememberInlineAnnotated(cells.getOrElse(index) { "" }),
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (isHeader) FontWeight.SemiBold else null,
                    color = colorScheme.onSurface,
                )
            }
        }
    }
}

private fun displayWidth(text: String): Int {
    var width = 0
    for (ch in text) {
        width += if (ch.code >= 0x2E80) 2 else 1
    }
    return width
}
