package dev.oragent.app.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import uniffi.or_core.ModelCapabilities
import uniffi.or_core.ModelSpec
import uniffi.or_core.TokenPricing

class UiFormattersTest {

    private fun model(name: String): ModelSpec = ModelSpec(
        id = "vendor/model",
        name = name,
        description = "",
        contextLength = 128_000u,
        pricing = TokenPricing(
            promptPerMillionUsd = 0.0,
            completionPerMillionUsd = 0.0,
        ),
        capabilities = ModelCapabilities(
            supportsTools = false,
            supportsReasoning = false,
            supportsVision = false,
            supportsStructuredOutputs = false,
        ),
        createdAtUnixSec = 0L,
        isPinned = false,
    )

    @Test
    fun shortModelDisplayName_stripsProviderPrefixAndNumericSuffix() {
        assertEquals(
            "DeepSeek V4.1 Flash",
            shortModelDisplayName(model("DeepSeek: DeepSeek V4.1 Flash 1214"), "deepseek/model"),
        )
    }

    @Test
    fun shortModelDisplayName_stripsParentheticalSuffix() {
        assertEquals(
            "GPT-5",
            shortModelDisplayName(model("OpenAI: GPT-5 (preview)"), "openai/gpt-5"),
        )
    }

    @Test
    fun shortModelDisplayName_keepsNameWithoutProviderPrefix() {
        assertEquals(
            "Claude Sonnet 4.5",
            shortModelDisplayName(model("Claude Sonnet 4.5"), "anthropic/claude-sonnet-4.5"),
        )
    }

    @Test
    fun shortModelDisplayName_fallsBackToIdWhenModelIsNull() {
        assertEquals(
            "vendor/model-x",
            shortModelDisplayName(null, "vendor/model-x"),
        )
    }

    @Test
    fun formatTokenCount_formatsWithThousandsSeparators() {
        assertEquals("0", formatTokenCount(0))
        assertEquals("999", formatTokenCount(999))
        assertEquals("13,274", formatTokenCount(13274))
        assertEquals("1,000,000", formatTokenCount(1000000))
    }
}
