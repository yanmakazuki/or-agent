package dev.oragent.app.ui

// ---------------------------------------------------------------------------
// Block model
// ---------------------------------------------------------------------------

internal sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class CodeBlock(val language: String?, val code: String) : MarkdownBlock
    data class BulletList(val items: List<ListItem>) : MarkdownBlock
    data class OrderedList(val items: List<OrderedListItem>) : MarkdownBlock
    data class Blockquote(val lines: String) : MarkdownBlock
    data object HorizontalRule : MarkdownBlock
    data class Table(val headers: List<String>, val rows: List<List<String>>) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
}

internal data class ListItem(val text: String, val level: Int = 0)

internal data class OrderedListItem(val number: Int, val text: String, val level: Int = 0)

// ---------------------------------------------------------------------------
// Block parser
// ---------------------------------------------------------------------------

private val HEADING_REGEX = Regex("^(#{1,6})[ \\t]+(.*)$")
private val BULLET_REGEX = Regex("^([ \\t]*)([-*+])\\s+(.*)$")
private val ORDERED_REGEX = Regex("^([ \\t]*)(\\d{1,9})\\.\\s+(.*)$")
private val TABLE_SEPARATOR_CELL = Regex("^:?-+:?$")
private val TRAILING_HEADING_HASHES = Regex("\\s+#+\\s*$")

private data class FenceOpen(val length: Int, val language: String?)

private data class BulletMatch(val level: Int, val text: String)

private data class OrderedMatch(val number: Int, val level: Int, val text: String)

internal fun parseMarkdownBlocks(input: String): List<MarkdownBlock> {
    if (input.isEmpty()) return emptyList()
    val lines = input.replace("\r\n", "\n").replace('\r', '\n').split('\n')
    val blocks = ArrayList<MarkdownBlock>()
    var i = 0

    while (i < lines.size) {
        val raw = lines[i]
        val line = raw.trimEnd()
        if (line.isBlank()) {
            i++
            continue
        }
        val trimmedStart = line.trimStart()

        // Fenced code block (streaming-safe: unclosed fence runs to EOF).
        val fence = matchFenceOpen(trimmedStart)
        if (fence != null) {
            i++
            val codeLines = ArrayList<String>()
            while (i < lines.size && !isFenceClose(lines[i], fence.length)) {
                codeLines.add(lines[i])
                i++
            }
            if (i < lines.size) i++
            blocks.add(MarkdownBlock.CodeBlock(fence.language, codeLines.joinToString("\n")))
            continue
        }

        // ATX heading.
        val heading = HEADING_REGEX.matchEntire(trimmedStart)
        if (heading != null) {
            val text = heading.groupValues[2].trim().replace(TRAILING_HEADING_HASHES, "").trimEnd()
            blocks.add(MarkdownBlock.Heading(heading.groupValues[1].length, text))
            i++
            continue
        }

        // Horizontal rule (checked before bullet lists so "- - -" is a rule).
        if (isHorizontalRule(line)) {
            blocks.add(MarkdownBlock.HorizontalRule)
            i++
            continue
        }

        // Blockquote: merge consecutive ">" lines.
        if (trimmedStart.startsWith(">")) {
            val quoteLines = ArrayList<String>()
            while (i < lines.size) {
                val quoteLine = lines[i].trimStart()
                if (!quoteLine.startsWith(">")) break
                var content = quoteLine.substring(1)
                if (content.startsWith(" ")) content = content.substring(1)
                quoteLines.add(content.trimEnd())
                i++
            }
            blocks.add(MarkdownBlock.Blockquote(quoteLines.joinToString("\n")))
            continue
        }

        // GFM pipe table.
        if (line.contains('|') && i + 1 < lines.size) {
            val headers = parsePipeRow(line)
            if (isTableSeparator(lines[i + 1], headers.size)) {
                i += 2
                val rows = ArrayList<List<String>>()
                while (i < lines.size) {
                    val rowLine = lines[i].trimEnd()
                    if (rowLine.isBlank() || !rowLine.contains('|')) break
                    if (startsNewBlock(lines, i)) break
                    rows.add(normalizeRow(parsePipeRow(rowLine), headers.size))
                    i++
                }
                blocks.add(MarkdownBlock.Table(headers, rows))
                continue
            }
        }

        // Lists.
        if (matchBullet(line) != null) {
            val (list, next) = parseBulletList(lines, i)
            blocks.add(list)
            i = next
            continue
        }
        if (matchOrdered(line) != null) {
            val (list, next) = parseOrderedList(lines, i)
            blocks.add(list)
            i = next
            continue
        }

        // Paragraph: consecutive non-blank lines, joined with explicit line breaks.
        val paragraphLines = ArrayList<String>()
        while (i < lines.size) {
            val paragraphLine = lines[i].trimEnd()
            if (paragraphLine.isBlank()) break
            if (paragraphLines.isNotEmpty() && startsNewBlock(lines, i)) break
            paragraphLines.add(paragraphLine.trim())
            i++
        }
        if (paragraphLines.isNotEmpty()) {
            blocks.add(MarkdownBlock.Paragraph(paragraphLines.joinToString("\n")))
        }
    }

    return blocks
}

private fun matchFenceOpen(trimmedStart: String): FenceOpen? {
    if (!trimmedStart.startsWith("```")) return null
    var run = 0
    while (run < trimmedStart.length && trimmedStart[run] == '`') run++
    if (run < 3) return null
    val info = trimmedStart.substring(run).trim()
    if (info.contains('`')) return null
    return FenceOpen(run, info.ifBlank { null })
}

private fun isFenceClose(rawLine: String, minLength: Int): Boolean {
    val trimmed = rawLine.trim()
    if (trimmed.length < minLength) return false
    return trimmed.all { it == '`' }
}

private fun isHorizontalRule(line: String): Boolean {
    val trimmed = line.trim()
    if (trimmed.length < 3) return false
    val marker = trimmed[0]
    if (marker != '-' && marker != '*' && marker != '_') return false
    var count = 0
    for (ch in trimmed) {
        when {
            ch == marker -> count++
            ch == ' ' || ch == '\t' -> Unit
            else -> return false
        }
    }
    return count >= 3
}

private fun matchBullet(line: String): BulletMatch? {
    val match = BULLET_REGEX.matchEntire(line) ?: return null
    return BulletMatch(indentLevel(match.groupValues[1]), match.groupValues[3].trim())
}

private fun matchOrdered(line: String): OrderedMatch? {
    val match = ORDERED_REGEX.matchEntire(line) ?: return null
    val number = match.groupValues[2].toIntOrNull() ?: return null
    return OrderedMatch(number, indentLevel(match.groupValues[1]), match.groupValues[3].trim())
}

private fun indentLevel(whitespace: String): Int {
    var width = 0
    for (ch in whitespace) {
        width += if (ch == '\t') 4 else 1
    }
    return width / 2
}

private fun parseBulletList(lines: List<String>, start: Int): Pair<MarkdownBlock.BulletList, Int> {
    val items = ArrayList<ListItem>()
    var i = start
    while (i < lines.size) {
        val line = lines[i].trimEnd()
        if (line.isBlank()) {
            var j = i + 1
            while (j < lines.size && lines[j].isBlank()) j++
            if (j < lines.size && matchBullet(lines[j].trimEnd()) != null) {
                i = j
                continue
            }
            break
        }
        val bullet = matchBullet(line)
        if (bullet != null) {
            items.add(ListItem(bullet.text, bullet.level))
            i++
            continue
        }
        if (items.isNotEmpty() && !startsNewBlock(lines, i)) {
            val continuation = line.trim()
            val last = items.removeAt(items.lastIndex)
            items.add(last.copy(text = if (last.text.isEmpty()) continuation else last.text + "\n" + continuation))
            i++
            continue
        }
        break
    }
    return MarkdownBlock.BulletList(items) to i
}

private fun parseOrderedList(lines: List<String>, start: Int): Pair<MarkdownBlock.OrderedList, Int> {
    val items = ArrayList<OrderedListItem>()
    var i = start
    while (i < lines.size) {
        val line = lines[i].trimEnd()
        if (line.isBlank()) {
            var j = i + 1
            while (j < lines.size && lines[j].isBlank()) j++
            if (j < lines.size && matchOrdered(lines[j].trimEnd()) != null) {
                i = j
                continue
            }
            break
        }
        val ordered = matchOrdered(line)
        if (ordered != null) {
            items.add(OrderedListItem(ordered.number, ordered.text, ordered.level))
            i++
            continue
        }
        if (items.isNotEmpty() && !startsNewBlock(lines, i)) {
            val continuation = line.trim()
            val last = items.removeAt(items.lastIndex)
            items.add(last.copy(text = if (last.text.isEmpty()) continuation else last.text + "\n" + continuation))
            i++
            continue
        }
        break
    }
    return MarkdownBlock.OrderedList(items) to i
}

private fun startsNewBlock(lines: List<String>, index: Int): Boolean {
    val raw = lines[index]
    if (raw.isBlank()) return true
    val line = raw.trimEnd()
    val trimmedStart = line.trimStart()
    if (matchFenceOpen(trimmedStart) != null) return true
    if (HEADING_REGEX.matchEntire(trimmedStart) != null) return true
    if (isHorizontalRule(line)) return true
    if (trimmedStart.startsWith(">")) return true
    if (matchBullet(line) != null) return true
    if (matchOrdered(line) != null) return true
    if (line.contains('|') && index + 1 < lines.size) {
        val headers = parsePipeRow(line)
        if (isTableSeparator(lines[index + 1], headers.size)) return true
    }
    return false
}

private fun parsePipeRow(line: String): List<String> {
    var content = line.trim()
    if (content.startsWith("|")) content = content.substring(1)
    if (content.endsWith("|") && !content.endsWith("\\|")) content = content.dropLast(1)
    val cells = ArrayList<String>()
    val current = StringBuilder()
    var k = 0
    while (k < content.length) {
        val ch = content[k]
        if (ch == '\\' && k + 1 < content.length && content[k + 1] == '|') {
            current.append('|')
            k += 2
            continue
        }
        if (ch == '|') {
            cells.add(current.toString().trim())
            current.setLength(0)
        } else {
            current.append(ch)
        }
        k++
    }
    cells.add(current.toString().trim())
    return cells
}

private fun isTableSeparator(line: String, expectedCells: Int? = null): Boolean {
    val trimmed = line.trim()
    if (!trimmed.contains('|')) return false
    val cells = parsePipeRow(trimmed)
    if (cells.isEmpty()) return false
    if (expectedCells != null && cells.size != expectedCells) return false
    return cells.all { TABLE_SEPARATOR_CELL.matches(it) }
}

private fun normalizeRow(cells: List<String>, columnCount: Int): List<String> {
    if (columnCount <= 0) return emptyList()
    return List(columnCount) { index -> cells.getOrElse(index) { "" } }
}

// ---------------------------------------------------------------------------
// Inline model + parser
// ---------------------------------------------------------------------------

internal sealed interface InlineToken {
    data class Text(val text: String) : InlineToken
    data class Code(val text: String) : InlineToken
    data class Bold(val children: List<InlineToken>) : InlineToken
    data class Italic(val children: List<InlineToken>) : InlineToken
    data class BoldItalic(val children: List<InlineToken>) : InlineToken
    data class Strikethrough(val children: List<InlineToken>) : InlineToken
    data class Link(val label: List<InlineToken>, val url: String) : InlineToken
    data class AutoLink(val url: String) : InlineToken
}

private const val ESCAPABLE = "\\`*_{}[]()#+-.!~|>"

internal fun parseInlineMarkdown(input: String): List<InlineToken> = parseInlineInternal(input)

private fun parseInlineInternal(input: String): List<InlineToken> {
    if (input.isEmpty()) return emptyList()
    val tokens = ArrayList<InlineToken>()
    val text = StringBuilder()
    val length = input.length

    fun flushText() {
        if (text.isNotEmpty()) {
            tokens.add(InlineToken.Text(text.toString()))
            text.setLength(0)
        }
    }

    var i = 0
    while (i < length) {
        val ch = input[i]

        // Backslash escape.
        if (ch == '\\' && i + 1 < length && input[i + 1] in ESCAPABLE) {
            text.append(input[i + 1])
            i += 2
            continue
        }

        // Inline code span.
        if (ch == '`') {
            var run = 1
            while (i + run < length && input[i + run] == '`') run++
            val close = findBacktickRun(input, i + run, run)
            if (close >= 0) {
                flushText()
                var code = input.substring(i + run, close)
                if (code.length >= 2 && code.first() == ' ' && code.last() == ' ' && code.any { it != ' ' }) {
                    code = code.substring(1, code.length - 1)
                }
                tokens.add(InlineToken.Code(code))
                i = close + run
            } else {
                text.append(input, i, i + run)
                i += run
            }
            continue
        }

        // Markdown link [label](url).
        if (ch == '[') {
            val link = tryParseLink(input, i)
            if (link != null) {
                flushText()
                tokens.add(link.first)
                i = link.second
                continue
            }
        }

        // Bare autolink.
        if ((ch == 'h' || ch == 'H') &&
            (input.startsWith("https://", i, ignoreCase = true) || input.startsWith("http://", i, ignoreCase = true))
        ) {
            val prev = if (i > 0) input[i - 1] else null
            if (prev == null || prev.code > 0x7F || !prev.isLetterOrDigit()) {
                val schemeLength = if (input.startsWith("https://", i, ignoreCase = true)) 8 else 7
                val urlEnd = scanUrlEnd(input, i)
                if (urlEnd > i + schemeLength) {
                    flushText()
                    tokens.add(InlineToken.AutoLink(input.substring(i, urlEnd)))
                    i = urlEnd
                    continue
                }
            }
        }

        // Emphasis (***, **, * and ___ , __, _).
        if (ch == '*' || ch == '_') {
            val emphasis = tryParseEmphasis(input, i, ch)
            if (emphasis != null) {
                flushText()
                tokens.add(emphasis.first)
                i = emphasis.second
                continue
            }
            text.append(ch)
            i++
            continue
        }

        // Strikethrough ~~text~~.
        if (ch == '~') {
            if (i + 1 < length && input[i + 1] == '~' && i + 2 < length && !input[i + 2].isWhitespace()) {
                val close = findStrikethroughClose(input, i + 2)
                if (close > i + 2) {
                    flushText()
                    val children = parseInlineInternal(input.substring(i + 2, close))
                    if (children.isNotEmpty()) {
                        tokens.add(InlineToken.Strikethrough(children))
                        i = close + 2
                        continue
                    }
                }
            }
            text.append(ch)
            i++
            continue
        }

        text.append(ch)
        i++
    }

    flushText()
    return mergeAdjacentText(tokens)
}

private fun mergeAdjacentText(tokens: List<InlineToken>): List<InlineToken> {
    val merged = ArrayList<InlineToken>(tokens.size)
    for (token in tokens) {
        if (token is InlineToken.Text && token.text.isEmpty()) continue
        val previous = merged.lastOrNull()
        if (token is InlineToken.Text && previous is InlineToken.Text) {
            merged[merged.lastIndex] = InlineToken.Text(previous.text + token.text)
        } else {
            merged.add(token)
        }
    }
    return merged
}

private fun findBacktickRun(input: String, from: Int, runLength: Int): Int {
    var j = from
    val length = input.length
    while (j < length) {
        if (input[j] == '`') {
            var run = 1
            while (j + run < length && input[j + run] == '`') run++
            if (run == runLength) return j
            j += run
        } else {
            j++
        }
    }
    return -1
}

private fun tryParseEmphasis(input: String, start: Int, delimiter: Char): Pair<InlineToken, Int>? {
    val length = input.length
    var run = 0
    while (start + run < length && input[start + run] == delimiter) run++
    if (run == 0) return null
    val nextChar = if (start + run < length) input[start + run] else null
    if (nextChar == null) return null
    val prevChar = if (start > 0) input[start - 1] else null
    if (delimiter == '_' && prevChar != null && (prevChar.isLetterOrDigit() || prevChar == '_')) return null
    if (run == 1 && nextChar.isWhitespace()) return null

    if (run >= 3) {
        val close = findTripleClose(input, start + 3, delimiter)
        if (close > start + 3) {
            val children = parseInlineInternal(input.substring(start + 3, close))
            if (children.isNotEmpty()) return InlineToken.BoldItalic(children) to (close + 3)
        }
        return null
    }

    if (run == 2) {
        val close = findDoubleClose(input, start + 2, delimiter)
        if (close > start + 2) {
            val children = parseInlineInternal(input.substring(start + 2, close))
            if (children.isNotEmpty()) return InlineToken.Bold(children) to (close + 2)
        }
        return null
    }

    val close = findSingleClose(input, start + 1, delimiter)
    if (close > start + 1) {
        val children = parseInlineInternal(input.substring(start + 1, close))
        if (children.isNotEmpty()) return InlineToken.Italic(children) to (close + 1)
    }
    return null
}

private fun findSingleClose(input: String, from: Int, delimiter: Char): Int {
    val length = input.length
    var j = from
    while (j < length) {
        val ch = input[j]
        if (ch == '\\' && j + 1 < length) {
            j += 2
            continue
        }
        if (ch == '`') {
            var run = 1
            while (j + run < length && input[j + run] == '`') run++
            val close = findBacktickRun(input, j + run, run)
            j = if (close >= 0) close + run else j + run
            continue
        }
        if (ch == delimiter) {
            var run = 1
            while (j + run < length && input[j + run] == delimiter) run++
            if (run == 1 && j > from) {
                val prevOk = !input[j - 1].isWhitespace()
                val next = if (j + 1 < length) input[j + 1] else null
                val nextOk = if (delimiter == '_') {
                    next == null || !(next.isLetterOrDigit() || next == '_')
                } else {
                    next == null || next != delimiter
                }
                if (prevOk && nextOk) return j
            }
            j += run
            continue
        }
        j++
    }
    return -1
}

private fun findDoubleClose(input: String, from: Int, delimiter: Char): Int {
    val length = input.length
    var j = from
    var singleStarsInside = 0
    while (j < length) {
        val ch = input[j]
        if (ch == '\\' && j + 1 < length) {
            j += 2
            continue
        }
        if (ch == '`') {
            var run = 1
            while (j + run < length && input[j + run] == '`') run++
            val close = findBacktickRun(input, j + run, run)
            j = if (close >= 0) close + run else j + run
            continue
        }
        if (ch == delimiter) {
            var run = 1
            while (j + run < length && input[j + run] == delimiter) run++
            if (run >= 2) {
                if (delimiter == '*' && run == 3 && singleStarsInside % 2 == 1) {
                    // The first star closes an italic run inside the bold text.
                    return j + 1
                }
                return j
            }
            if (delimiter == '*') singleStarsInside++
            j += run
            continue
        }
        j++
    }
    return -1
}

private fun findTripleClose(input: String, from: Int, delimiter: Char): Int {
    val length = input.length
    var j = from
    while (j < length) {
        val ch = input[j]
        if (ch == '\\' && j + 1 < length) {
            j += 2
            continue
        }
        if (ch == '`') {
            var run = 1
            while (j + run < length && input[j + run] == '`') run++
            val close = findBacktickRun(input, j + run, run)
            j = if (close >= 0) close + run else j + run
            continue
        }
        if (ch == delimiter) {
            var run = 1
            while (j + run < length && input[j + run] == delimiter) run++
            if (run >= 3 && j > from) return j
            j += run
            continue
        }
        j++
    }
    return -1
}

private fun findStrikethroughClose(input: String, from: Int): Int {
    val length = input.length
    var j = from
    while (j < length) {
        val ch = input[j]
        if (ch == '\\' && j + 1 < length) {
            j += 2
            continue
        }
        if (ch == '~' && j + 1 < length && input[j + 1] == '~') {
            if (j > from && !input[j - 1].isWhitespace()) return j
            j += 2
            continue
        }
        j++
    }
    return -1
}

private fun tryParseLink(input: String, start: Int): Pair<InlineToken.Link, Int>? {
    val length = input.length
    var depth = 0
    var j = start
    var closeBracket = -1
    while (j < length) {
        val ch = input[j]
        if (ch == '\\' && j + 1 < length) {
            j += 2
            continue
        }
        if (ch == '`') {
            var run = 1
            while (j + run < length && input[j + run] == '`') run++
            val close = findBacktickRun(input, j + run, run)
            j = if (close >= 0) close + run else j + run
            continue
        }
        if (ch == '[') {
            depth++
        } else if (ch == ']') {
            depth--
            if (depth == 0) {
                closeBracket = j
                break
            }
        }
        j++
    }
    if (closeBracket < 0) return null
    if (closeBracket + 1 >= length || input[closeBracket + 1] != '(') return null

    val destinationStart = closeBracket + 2
    var parenDepth = 1
    var k = destinationStart
    var closeParen = -1
    while (k < length) {
        val ch = input[k]
        if (ch == '\\' && k + 1 < length) {
            k += 2
            continue
        }
        if (ch == '\n') return null
        if (ch == '(') {
            parenDepth++
        } else if (ch == ')') {
            parenDepth--
            if (parenDepth == 0) {
                closeParen = k
                break
            }
        }
        k++
    }
    if (closeParen < 0) return null

    val rawDestination = input.substring(destinationStart, closeParen).trim()
    if (rawDestination.isEmpty()) return null
    val url = if (rawDestination.startsWith("<") && rawDestination.contains(">")) {
        rawDestination.substringAfter("<").substringBefore(">")
    } else {
        rawDestination.substringBefore(' ').substringBefore('\t')
    }
    if (url.isEmpty()) return null

    val label = parseInlineInternal(input.substring(start + 1, closeBracket))
    return InlineToken.Link(label, url) to (closeParen + 1)
}

private fun scanUrlEnd(input: String, start: Int): Int {
    val length = input.length
    var end = start
    while (end < length) {
        val ch = input[end]
        if (ch.code > 0x7F || ch.isWhitespace() || ch == '<' || ch == '>' || ch == '"' || ch == '\'' || ch == '`') {
            break
        }
        end++
    }
    while (end > start) {
        val ch = input[end - 1]
        if (ch == '.' || ch == ',' || ch == ';' || ch == ':' || ch == '!' || ch == '?') {
            end--
            continue
        }
        if (ch == ')' || ch == ']' || ch == '}') {
            val opener = when (ch) {
                ')' -> '('
                ']' -> '['
                else -> '{'
            }
            val slice = input.substring(start, end)
            if (slice.count { it == ch } > slice.count { it == opener }) {
                end--
                continue
            }
        }
        break
    }
    return end
}
