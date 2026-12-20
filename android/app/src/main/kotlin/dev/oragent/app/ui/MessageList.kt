package dev.oragent.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AssistChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uniffi.or_core.ImageAttachment
import uniffi.or_core.MessageRecord
import uniffi.or_core.MessageRole
import uniffi.or_core.ToolCallRecord
import uniffi.or_core.ToolCallStatus
import uniffi.or_core.UrlCitation

@Composable
fun MessageItem(message: MessageRecord, strings: AppStrings) {
    val isUser = message.role == MessageRole.USER
    if (isUser) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Surface(
                color = MaterialTheme.colorScheme.primaryContainer,
                shape = RoundedCornerShape(18.dp),
                modifier = Modifier.widthIn(max = 320.dp),
            ) {
                Column(
                    modifier = Modifier
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                        .animateContentSize(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    UserImagesRow(message.images)
                    if (message.content.isNotBlank()) {
                        SelectionContainer {
                            Text(
                                text = message.content,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                        }
                    }
                }
            }
        }
        return
    }

    val clipboard = LocalClipboardManager.current
    var reasoningExpanded by remember(message.id) { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val reasoning = message.reasoning.orEmpty()
        if (reasoningExpanded && reasoning.isNotBlank()) {
            ReasoningContent(reasoning = reasoning)
        }
        if (message.toolCalls.isNotEmpty()) {
            ToolCallsBlock(toolCalls = message.toolCalls, strings = strings)
        }
        if (message.content.isNotBlank()) {
            MarkdownText(markdown = message.content)
        }
        if (message.citations.isNotEmpty()) {
            CitationsBlock(citations = message.citations, strings = strings)
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            if (message.content.isNotBlank()) {
                MessageActionButton(
                    label = "⧉ ${strings.copyAction}",
                    onClick = { clipboard.setText(AnnotatedString(message.content)) },
                )
            }
            if (reasoning.isNotBlank()) {
                MessageActionButton(
                    label = if (reasoningExpanded) {
                        "▾ ${strings.reasoningHideAction}"
                    } else {
                        "▸ ${strings.reasoningShowAction}"
                    },
                    onClick = { reasoningExpanded = !reasoningExpanded },
                )
            }
            Spacer(modifier = Modifier.weight(1f))
            message.usage?.let { u ->
                Text(
                    text = strings.usageSummary(
                        totalTokens = (u.promptTokens + u.completionTokens).toInt(),
                        webSearches = u.webSearchRequests.toInt(),
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    fontFamily = FontFamily.Monospace,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun MessageActionButton(label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }
}

@Composable
private fun UserImagesRow(images: List<ImageAttachment>) {
    if (images.isEmpty()) return
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        images.forEach { attachment ->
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

@Composable
fun StreamingAssistantItem(
    text: String,
    reasoning: String,
    toolCalls: List<ToolCallRecord>,
    citations: List<UrlCitation>,
    strings: AppStrings,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .animateContentSize(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (reasoning.isNotBlank()) {
            ReasoningContent(reasoning = reasoning)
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
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (citations.isNotEmpty()) {
            CitationsBlock(citations = citations, strings = strings)
        }
    }
}

@Composable
private fun ReasoningContent(reasoning: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Text(
            text = reasoning,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        )
    }
}

@Composable
private fun ToolCallsBlock(
    toolCalls: List<ToolCallRecord>,
    strings: AppStrings,
    initiallyExpanded: Boolean = false,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    val isRunning = toolCalls.any { tc ->
        tc.status == ToolCallStatus.RUNNING || tc.status == ToolCallStatus.AWAITING_APPROVAL
    }
    val header = when {
        isRunning -> strings.toolsRunning(toolCalls.size)
        expanded -> strings.toolsExpanded(toolCalls.size)
        else -> strings.toolsCollapsed(toolCalls.size)
    }
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = header,
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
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
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { showDetail = !showDetail },
    ) {
        Column(modifier = Modifier.padding(10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "⚙ ${record.toolName}",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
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
            color = MaterialTheme.colorScheme.onSurfaceVariant,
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
