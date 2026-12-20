package dev.oragent.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uniffi.or_core.MessageRecord
import uniffi.or_core.MessageRole
import uniffi.or_core.ToolCallRecord
import uniffi.or_core.ToolCallStatus
import uniffi.or_core.UrlCitation

@Composable
fun MessageItem(message: MessageRecord, strings: AppStrings) {
    val isUser = message.role == MessageRole.USER
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = if (isUser) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
            shape = MaterialTheme.shapes.large,
            modifier = if (isUser) Modifier.widthIn(max = 320.dp) else Modifier.fillMaxWidth(0.95f),
        ) {
            Column(
                modifier = Modifier
                    .padding(12.dp)
                    .animateContentSize(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (!message.reasoning.isNullOrBlank()) {
                    ReasoningBlock(reasoning = message.reasoning.orEmpty(), strings = strings)
                }
                if (message.toolCalls.isNotEmpty()) {
                    ToolCallsBlock(toolCalls = message.toolCalls, strings = strings)
                }
                if (message.images.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        message.images.forEach { attachment ->
                            val bitmap = rememberDecodedThumbnail(attachment, maxEdgePx = 384)
                            if (bitmap != null) {
                                Image(
                                    bitmap = bitmap,
                                    contentDescription = null,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(128.dp)
                                        .clip(MaterialTheme.shapes.medium),
                                )
                            }
                        }
                    }
                }
                if (message.content.isNotBlank()) {
                    if (isUser) {
                        SelectionContainer {
                            Text(
                                text = message.content,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    } else {
                        MarkdownText(markdown = message.content)
                    }
                }
                if (message.citations.isNotEmpty()) {
                    CitationsBlock(citations = message.citations, strings = strings)
                }
                message.usage?.let { u ->
                    Text(
                        text = strings.usageSummary(
                            totalTokens = (u.promptTokens + u.completionTokens).toInt(),
                            webSearches = u.webSearchRequests.toInt(),
                        ),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
fun StreamingAssistantItem(
    text: String,
    reasoning: String,
    toolCalls: List<ToolCallRecord>,
    citations: List<UrlCitation>,
    strings: AppStrings,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.large,
        modifier = Modifier.fillMaxWidth(0.94f),
    ) {
        Column(
            modifier = Modifier
                .padding(12.dp)
                .animateContentSize(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (reasoning.isNotBlank()) {
                ReasoningBlock(reasoning = reasoning, strings = strings, initiallyExpanded = true)
            }
            if (toolCalls.isNotEmpty()) {
                ToolCallsBlock(toolCalls = toolCalls, strings = strings)
            }
            if (text.isNotBlank()) {
                MarkdownText(markdown = text)
            } else {
                Text(
                    text = strings.generatingResponse,
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
            if (citations.isNotEmpty()) {
                CitationsBlock(citations = citations, strings = strings)
            }
        }
    }
}

@Composable
private fun ReasoningBlock(
    reasoning: String,
    strings: AppStrings,
    initiallyExpanded: Boolean = false,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(
                text = if (expanded) strings.reasoningExpanded else strings.reasoningCollapsed,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
            )
            if (expanded) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = reasoning,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ToolCallsBlock(
    toolCalls: List<ToolCallRecord>,
    strings: AppStrings,
    initiallyExpanded: Boolean = false,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Surface(
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.7f),
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
    ) {
        Column(
            modifier = Modifier.padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = if (expanded) {
                    strings.toolsExpanded(toolCalls.size)
                } else {
                    strings.toolsCollapsed(toolCalls.size)
                },
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (expanded) {
                toolCalls.forEach { tc ->
                    ToolCallCard(tc, strings)
                }
            }
        }
    }
}

@Composable
private fun ToolCallCard(record: ToolCallRecord, strings: AppStrings) {
    var showDetail by remember { mutableStateOf(false) }
    val statusText = when (record.status) {
        ToolCallStatus.RUNNING -> strings.toolStatusRunning
        ToolCallStatus.AWAITING_APPROVAL -> strings.toolStatusAwaitingApproval
        ToolCallStatus.SUCCEEDED -> strings.toolStatusSucceeded
        ToolCallStatus.DENIED_BY_USER -> strings.toolStatusDenied
        ToolCallStatus.FAILED -> strings.toolStatusFailed
    }
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showDetail = !showDetail },
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "⚙ ${record.toolName}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            if (showDetail) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "${strings.argsLabel} ${record.argumentsJson}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
                record.output?.let { out ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "${strings.resultLabel} ${out.take(400)}",
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CitationsBlock(citations: List<UrlCitation>, strings: AppStrings) {
    val uriHandler = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = strings.sourcesLabel,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            citations.forEach { cit ->
                AssistChip(
                    onClick = {
                        if (isSafeExternalUrl(cit.url)) {
                            runCatching { uriHandler.openUri(cit.url) }
                        }
                    },
                    label = {
                        Text(
                            text = cit.title.take(28),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                )
            }
        }
    }
}
