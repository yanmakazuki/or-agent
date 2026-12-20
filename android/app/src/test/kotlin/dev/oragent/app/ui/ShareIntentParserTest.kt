package dev.oragent.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ShareIntentParserTest {

    @Test
    fun formatSharedContent_bareUrl() {
        assertEquals(
            "https://example.com/page",
            formatSharedContent(null, "https://example.com/page"),
        )
    }

    @Test
    fun formatSharedContent_subjectAndUrl() {
        assertEquals(
            "Page Title\nhttps://example.com/page",
            formatSharedContent("Page Title", "https://example.com/page"),
        )
    }

    @Test
    fun formatSharedContent_subjectAlreadyInTextCaseInsensitive() {
        assertEquals(
            "https://example.com/page — Example Page",
            formatSharedContent("example page", "https://example.com/page — Example Page"),
        )
    }

    @Test
    fun formatSharedContent_subjectOnly() {
        assertEquals("Page Title", formatSharedContent("Page Title", null))
    }

    @Test
    fun formatSharedContent_bothNullOrBlank() {
        assertNull(formatSharedContent(null, null))
        assertNull(formatSharedContent("   ", "\n\t "))
        assertEquals("Page Title", formatSharedContent("  Page Title  ", "   "))
        assertEquals("https://example.com", formatSharedContent("   ", "  https://example.com  "))
    }

    @Test
    fun formatSharedContent_trimsWhitespace() {
        assertEquals(
            "Page Title\nhttps://example.com/page",
            formatSharedContent("  Page Title \n", "\n  https://example.com/page  "),
        )
    }

    @Test
    fun mergeIntoPrompt_emptyPrompt() {
        assertEquals(
            "https://example.com/page\n",
            mergeIntoPrompt("", "https://example.com/page"),
        )
        assertEquals(
            "https://example.com/page\n",
            mergeIntoPrompt("   \n", "  https://example.com/page  "),
        )
    }

    @Test
    fun mergeIntoPrompt_existingPromptWithoutTrailingNewline() {
        assertEquals(
            "Summarize this\nhttps://example.com/page\n",
            mergeIntoPrompt("Summarize this", "https://example.com/page"),
        )
    }

    @Test
    fun mergeIntoPrompt_existingPromptWithTrailingNewline() {
        assertEquals(
            "Summarize this\nhttps://example.com/page\n",
            mergeIntoPrompt("Summarize this\n", "https://example.com/page"),
        )
        assertEquals(
            "Summarize this\nhttps://example.com/page\n",
            mergeIntoPrompt("Summarize this\n\n", "https://example.com/page"),
        )
    }

    @Test
    fun mergeIntoPrompt_blankSharedTextReturnsExistingPromptUnchanged() {
        assertEquals("Summarize this", mergeIntoPrompt("Summarize this", "   "))
        assertEquals("Summarize this\n", mergeIntoPrompt("Summarize this\n", "\n"))
        assertEquals("", mergeIntoPrompt("", "  "))
    }
}
