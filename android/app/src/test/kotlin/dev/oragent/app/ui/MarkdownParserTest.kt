package dev.oragent.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {

    private fun InlineToken.plainText(): String = when (this) {
        is InlineToken.Text -> text
        is InlineToken.Code -> text
        is InlineToken.Bold -> children.joinToString("") { it.plainText() }
        is InlineToken.Italic -> children.joinToString("") { it.plainText() }
        is InlineToken.BoldItalic -> children.joinToString("") { it.plainText() }
        is InlineToken.Strikethrough -> children.joinToString("") { it.plainText() }
        is InlineToken.Link -> label.joinToString("") { it.plainText() }
        is InlineToken.AutoLink -> url
    }

    private fun List<InlineToken>.plainText(): String = joinToString("") { it.plainText() }

    @Test
    fun headings_levelsOneThroughThree() {
        val blocks = parseMarkdownBlocks("# Title\n## Section\n### Subsection")

        assertEquals(
            listOf(
                MarkdownBlock.Heading(1, "Title"),
                MarkdownBlock.Heading(2, "Section"),
                MarkdownBlock.Heading(3, "Subsection"),
            ),
            blocks,
        )
    }

    @Test
    fun headings_supportSixLevelsAndStripClosingHashes() {
        val blocks = parseMarkdownBlocks("###### Deep ##\n#NoSpace")

        assertEquals(
            listOf(
                MarkdownBlock.Heading(6, "Deep"),
                MarkdownBlock.Paragraph("#NoSpace"),
            ),
            blocks,
        )
    }

    @Test
    fun inline_boldJapaneseAdjacentToPunctuation() {
        val tokens = parseInlineMarkdown("**正常に動作しています!**")

        assertEquals(
            listOf(InlineToken.Bold(listOf(InlineToken.Text("正常に動作しています!")))),
            tokens,
        )
    }

    @Test
    fun inline_boldFollowedByColonInsideOrderedListItem() {
        val blocks = parseMarkdownBlocks("1. **インストール済みスキル**: 1件")

        assertEquals(
            listOf(
                MarkdownBlock.OrderedList(
                    listOf(OrderedListItem(number = 1, text = "**インストール済みスキル**: 1件")),
                ),
            ),
            blocks,
        )
        val itemText = (blocks.single() as MarkdownBlock.OrderedList).items.single().text
        assertEquals(
            listOf(
                InlineToken.Bold(listOf(InlineToken.Text("インストール済みスキル"))),
                InlineToken.Text(": 1件"),
            ),
            parseInlineMarkdown(itemText),
        )
    }

    @Test
    fun inline_boldSurroundedByJapaneseText() {
        val tokens = parseInlineMarkdown("これは**正常**です")

        assertEquals(
            listOf(
                InlineToken.Text("これは"),
                InlineToken.Bold(listOf(InlineToken.Text("正常"))),
                InlineToken.Text("です"),
            ),
            tokens,
        )
    }

    @Test
    fun inline_boldWithSpacesInsideDelimiters() {
        val tokens = parseInlineMarkdown("** 「JSON をダウンロード」 **")

        assertEquals(
            listOf(InlineToken.Bold(listOf(InlineToken.Text(" 「JSON をダウンロード」 ")))),
            tokens,
        )
    }

    @Test
    fun inline_boldUnderscoreAndBoldItalic() {
        assertEquals(
            listOf(InlineToken.Bold(listOf(InlineToken.Text("bold")))),
            parseInlineMarkdown("__bold__"),
        )
        assertEquals(
            listOf(InlineToken.BoldItalic(listOf(InlineToken.Text("both")))),
            parseInlineMarkdown("***both***"),
        )
    }

    @Test
    fun inline_code() {
        assertEquals(
            listOf(
                InlineToken.Text("Use "),
                InlineToken.Code("skill_catalog"),
                InlineToken.Text(" now"),
            ),
            parseInlineMarkdown("Use `skill_catalog` now"),
        )
    }

    @Test
    fun inline_italicDoesNotBreakSnakeCase() {
        assertEquals(
            listOf(
                InlineToken.Italic(listOf(InlineToken.Text("italic"))),
                InlineToken.Text(" and skill_catalog naming"),
            ),
            parseInlineMarkdown("*italic* and skill_catalog naming"),
        )
        assertEquals(
            listOf(InlineToken.Text("skill_catalog")),
            parseInlineMarkdown("skill_catalog"),
        )
        assertEquals(
            listOf(
                InlineToken.Text("some_var_name and "),
                InlineToken.Italic(listOf(InlineToken.Text("emphasis"))),
            ),
            parseInlineMarkdown("some_var_name and _emphasis_"),
        )
    }

    @Test
    fun inline_italicDoesNotTriggerOnSpacedAsterisksOrDoubleAsterisks() {
        assertEquals(
            listOf(InlineToken.Text("2 * 3 * 4")),
            parseInlineMarkdown("2 * 3 * 4"),
        )
        assertEquals(
            listOf(InlineToken.Bold(listOf(InlineToken.Text("bold")))),
            parseInlineMarkdown("**bold**"),
        )
    }

    @Test
    fun inline_nestedBoldAndItalic() {
        assertEquals(
            listOf(
                InlineToken.Bold(
                    listOf(
                        InlineToken.Text("bold and "),
                        InlineToken.Italic(listOf(InlineToken.Text("italic"))),
                        InlineToken.Text(" together"),
                    ),
                ),
            ),
            parseInlineMarkdown("**bold and *italic* together**"),
        )
        assertEquals(
            listOf(
                InlineToken.Bold(
                    listOf(
                        InlineToken.Text("bold "),
                        InlineToken.Italic(listOf(InlineToken.Text("italic"))),
                    ),
                ),
            ),
            parseInlineMarkdown("**bold *italic***"),
        )
    }

    @Test
    fun inline_strikethrough() {
        assertEquals(
            listOf(
                InlineToken.Strikethrough(listOf(InlineToken.Text("old"))),
                InlineToken.Text(" new"),
            ),
            parseInlineMarkdown("~~old~~ new"),
        )
    }

    @Test
    fun inline_markdownLink() {
        assertEquals(
            listOf(
                InlineToken.Text("See "),
                InlineToken.Link(listOf(InlineToken.Text("OpenAI")), "https://openai.com"),
                InlineToken.Text(" now"),
            ),
            parseInlineMarkdown("See [OpenAI](https://openai.com) now"),
        )
    }

    @Test
    fun inline_bareAutolinkTrimsTrailingPunctuation() {
        assertEquals(
            listOf(
                InlineToken.Text("Visit "),
                InlineToken.AutoLink("https://example.com/path"),
                InlineToken.Text(", then continue."),
            ),
            parseInlineMarkdown("Visit https://example.com/path, then continue."),
        )
        assertEquals(
            listOf(
                InlineToken.AutoLink("https://example.com"),
                InlineToken.Text("。"),
            ),
            parseInlineMarkdown("https://example.com。"),
        )
        assertEquals(
            listOf(
                InlineToken.Text("("),
                InlineToken.AutoLink("https://example.com/a_(b)"),
                InlineToken.Text(")"),
            ),
            parseInlineMarkdown("(https://example.com/a_(b))"),
        )
    }

    @Test
    fun codeBlock_closedFenceWithLanguage() {
        val markdown = "```kotlin\nval x = 1\nprintln(x)\n```"

        assertEquals(
            listOf(MarkdownBlock.CodeBlock("kotlin", "val x = 1\nprintln(x)")),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun codeBlock_withoutLanguage() {
        assertEquals(
            listOf(MarkdownBlock.CodeBlock(null, "plain code")),
            parseMarkdownBlocks("```\nplain code\n```"),
        )
    }

    @Test
    fun codeBlock_unclosedFenceStreamsToEndOfInput() {
        val markdown = "```python\nprint(1)\nprint(2)"

        assertEquals(
            listOf(MarkdownBlock.CodeBlock("python", "print(1)\nprint(2)")),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun codeBlock_streamingAfterParagraphPreservesContent() {
        val markdown = "Here is the code:\n```rust\nfn main() {"

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph("Here is the code:"),
                MarkdownBlock.CodeBlock("rust", "fn main() {"),
            ),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun codeBlock_inlineFormattingInsideFenceIsNotParsed() {
        assertEquals(
            listOf(MarkdownBlock.CodeBlock("md", "**not bold** `not code`")),
            parseMarkdownBlocks("```md\n**not bold** `not code`\n```"),
        )
    }

    @Test
    fun bulletList_withNestedItems() {
        val markdown = "- one\n  - nested\n    - deeper\n- two"

        assertEquals(
            listOf(
                MarkdownBlock.BulletList(
                    listOf(
                        ListItem("one", 0),
                        ListItem("nested", 1),
                        ListItem("deeper", 2),
                        ListItem("two", 0),
                    ),
                ),
            ),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun bulletList_acceptsAllMarkers() {
        assertEquals(
            listOf(
                MarkdownBlock.BulletList(
                    listOf(ListItem("a"), ListItem("b"), ListItem("c")),
                ),
            ),
            parseMarkdownBlocks("- a\n* b\n+ c"),
        )
    }

    @Test
    fun orderedList_preservesNumbersAndIndentation() {
        val markdown = "1. first\n2. second\n  1. nested\n3. third"

        assertEquals(
            listOf(
                MarkdownBlock.OrderedList(
                    listOf(
                        OrderedListItem(1, "first", 0),
                        OrderedListItem(2, "second", 0),
                        OrderedListItem(1, "nested", 1),
                        OrderedListItem(3, "third", 0),
                    ),
                ),
            ),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun blockquote_mergesConsecutiveLines() {
        val markdown = "> line one\n> **line two**\nlater"

        assertEquals(
            listOf(
                MarkdownBlock.Blockquote("line one\n**line two**"),
                MarkdownBlock.Paragraph("later"),
            ),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun horizontalRules_allMarkers() {
        assertEquals(
            listOf(
                MarkdownBlock.Paragraph("Before"),
                MarkdownBlock.HorizontalRule,
                MarkdownBlock.Paragraph("Middle"),
                MarkdownBlock.HorizontalRule,
                MarkdownBlock.Paragraph("Next"),
                MarkdownBlock.HorizontalRule,
                MarkdownBlock.Paragraph("After"),
            ),
            parseMarkdownBlocks("Before\n\n---\n\nMiddle\n\n***\n\nNext\n\n___\n\nAfter"),
        )
        assertEquals(
            listOf(MarkdownBlock.HorizontalRule),
            parseMarkdownBlocks("- - -"),
        )
    }

    @Test
    fun table_headersAndRows() {
        val markdown = """
            | Name | Age |
            | --- | --- |
            | Alice | 30 |
            | Bob | 25 |
        """.trimIndent()

        assertEquals(
            listOf(
                MarkdownBlock.Table(
                    headers = listOf("Name", "Age"),
                    rows = listOf(
                        listOf("Alice", "30"),
                        listOf("Bob", "25"),
                    ),
                ),
            ),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun table_alignmentSeparatorAndNoOuterPipes() {
        val markdown = "Key | Value\n:--- | ---:\nalpha | **beta**"

        assertEquals(
            listOf(
                MarkdownBlock.Table(
                    headers = listOf("Key", "Value"),
                    rows = listOf(listOf("alpha", "**beta**")),
                ),
            ),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun table_streamingIncompleteTrailingCellIsPadded() {
        val missingCell = "| Name | Age |\n| --- | --- |\n| Alice |"
        val missingClosingPipe = "| Name | Age |\n| --- | --- |\n| Alice | 3"

        assertEquals(
            listOf(
                MarkdownBlock.Table(
                    headers = listOf("Name", "Age"),
                    rows = listOf(listOf("Alice", "")),
                ),
            ),
            parseMarkdownBlocks(missingCell),
        )
        assertEquals(
            listOf(
                MarkdownBlock.Table(
                    headers = listOf("Name", "Age"),
                    rows = listOf(listOf("Alice", "3")),
                ),
            ),
            parseMarkdownBlocks(missingClosingPipe),
        )
    }

    @Test
    fun table_streamingHeaderOnlyProducesEmptyRows() {
        val markdown = "| Name | Age |\n| --- | --- |"

        assertEquals(
            listOf(
                MarkdownBlock.Table(
                    headers = listOf("Name", "Age"),
                    rows = emptyList(),
                ),
            ),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun table_escapedPipeStaysInsideCell() {
        val markdown = "| Expr | Result |\n| --- | --- |\n| a \\| b | true |"

        assertEquals(
            listOf(
                MarkdownBlock.Table(
                    headers = listOf("Expr", "Result"),
                    rows = listOf(listOf("a | b", "true")),
                ),
            ),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun paragraph_joinsLinesWithExplicitBreaksAndStopsAtBlocks() {
        val markdown = "line one\nline two\n\n- item\n\nAfter"

        assertEquals(
            listOf(
                MarkdownBlock.Paragraph("line one\nline two"),
                MarkdownBlock.BulletList(listOf(ListItem("item"))),
                MarkdownBlock.Paragraph("After"),
            ),
            parseMarkdownBlocks(markdown),
        )
    }

    @Test
    fun unclosedInlineMarkers_fallBackToLiteralText() {
        assertEquals(
            listOf(InlineToken.Text("**streaming")),
            parseInlineMarkdown("**streaming"),
        )
        assertEquals(
            listOf(InlineToken.Text("`code")),
            parseInlineMarkdown("`code"),
        )
        assertEquals(
            listOf(InlineToken.Text("[label](")),
            parseInlineMarkdown("[label]("),
        )
        assertEquals(
            listOf(InlineToken.Text("~~stream")),
            parseInlineMarkdown("~~stream"),
        )
    }

    @Test
    fun unclosedInlineMarkers_keepSurroundingTextWithoutCrash() {
        val unterminatedLink = parseInlineMarkdown("See [label](https://example.com")

        assertEquals("See [label](https://example.com", unterminatedLink.plainText())
        assertTrue(unterminatedLink.none { it is InlineToken.Link })

        val mixed = parseInlineMarkdown("before **bold and `code after")
        assertEquals("before **bold and `code after", mixed.plainText())
        assertTrue(mixed.none { it is InlineToken.Bold || it is InlineToken.Code })
    }

    @Test
    fun streamingSnapshot_rendersPartialMixedDocumentSafely() {
        val partial = """
            # Status

            - **正常に動作しています!**
            - `skill_catalog` loaded

            | Item | Count |
            | --- | --- |
            | Skills | 1

            ```kotlin
            fun main() {
        """.trimIndent()

        val blocks = parseMarkdownBlocks(partial)

        assertEquals(MarkdownBlock.Heading(1, "Status"), blocks[0])
        assertEquals(
            MarkdownBlock.BulletList(
                listOf(
                    ListItem("**正常に動作しています!**"),
                    ListItem("`skill_catalog` loaded"),
                ),
            ),
            blocks[1],
        )
        assertEquals(
            MarkdownBlock.Table(
                headers = listOf("Item", "Count"),
                rows = listOf(listOf("Skills", "1")),
            ),
            blocks[2],
        )
        assertEquals(MarkdownBlock.CodeBlock("kotlin", "fun main() {"), blocks[3])
    }
}
