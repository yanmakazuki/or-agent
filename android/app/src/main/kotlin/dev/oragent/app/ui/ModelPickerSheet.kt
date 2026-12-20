package dev.oragent.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale
import uniffi.or_core.ModelFilter
import uniffi.or_core.ModelSpec

private val TRAILING_NUMERIC_SUFFIX = Regex("\\s+\\d{4}$")

internal fun shortModelDisplayName(model: ModelSpec?, fallbackId: String): String {
    val raw = model?.name?.trim().orEmpty().ifEmpty { fallbackId }
    val withoutProvider = raw.substringAfter(": ", raw).trim().ifEmpty { raw }
    return withoutProvider
        .replace(TRAILING_NUMERIC_SUFFIX, "")
        .substringBefore(" (")
        .trim()
        .ifEmpty { withoutProvider }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ModelPickerSheet(
    models: List<ModelSpec>,
    selectedModelId: String?,
    filter: ModelFilter,
    isRefreshing: Boolean,
    strings: AppStrings,
    onFilterChange: (ModelFilter) -> Unit,
    onRefreshModels: () -> Unit,
    onTogglePinned: (String, Boolean) -> Unit,
    onSelectModel: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var queryText by remember(filter.query) { mutableStateOf(filter.query.orEmpty()) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.86f)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = strings.selectModelTitle(models.size),
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = onRefreshModels,
                    enabled = !isRefreshing,
                ) {
                    if (isRefreshing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(16.dp),
                            strokeWidth = 2.dp,
                        )
                        Spacer(modifier = Modifier.size(8.dp))
                        Text(strings.loading, maxLines = 1, softWrap = false)
                    } else {
                        Text(strings.refresh, maxLines = 1, softWrap = false)
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            OutlinedTextField(
                value = queryText,
                onValueChange = { next ->
                    queryText = next
                    onFilterChange(filter.copy(query = next.ifBlank { null }))
                },
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                placeholder = { Text(strings.modelSearchPlaceholder) },
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = filter.pinnedOnly,
                    onClick = { onFilterChange(filter.copy(pinnedOnly = !filter.pinnedOnly)) },
                    label = { Text(strings.filterPinned, maxLines = 1, softWrap = false) },
                )
                FilterChip(
                    selected = filter.requireTools,
                    onClick = { onFilterChange(filter.copy(requireTools = !filter.requireTools)) },
                    label = { Text(strings.filterTools, maxLines = 1, softWrap = false) },
                )
                FilterChip(
                    selected = filter.requireReasoning,
                    onClick = { onFilterChange(filter.copy(requireReasoning = !filter.requireReasoning)) },
                    label = { Text(strings.filterReasoning, maxLines = 1, softWrap = false) },
                )
                FilterChip(
                    selected = filter.requireVision,
                    onClick = { onFilterChange(filter.copy(requireVision = !filter.requireVision)) },
                    label = { Text(strings.filterVision, maxLines = 1, softWrap = false) },
                )
            }

            HorizontalDivider()

            LazyColumn(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                items(models, key = { it.id }) { model ->
                    val isSelected = model.id == selectedModelId
                    Surface(
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.secondaryContainer
                        } else {
                            MaterialTheme.colorScheme.surface
                        },
                        shape = MaterialTheme.shapes.medium,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onSelectModel(model.id)
                                onDismiss()
                            },
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = model.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = model.id,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                val releasePrefix = formatReleaseDate(model.createdAtUnixSec)?.let { "$it · " }.orEmpty()
                                Text(
                                    text = "$releasePrefix${model.contextLength / 1000u}K ctx · ${formatPrice(model, strings)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val hasAnyCapability = model.capabilities.supportsTools ||
                                    model.capabilities.supportsReasoning ||
                                    model.capabilities.supportsVision
                                if (hasAnyCapability) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        if (model.capabilities.supportsTools) {
                                            CapabilityTag("Tools")
                                        }
                                        if (model.capabilities.supportsReasoning) {
                                            CapabilityTag("Think")
                                        }
                                        if (model.capabilities.supportsVision) {
                                            CapabilityTag("Vision")
                                        }
                                    }
                                }
                            }
                            IconButton(
                                onClick = { onTogglePinned(model.id, !model.isPinned) },
                            ) {
                                Text(
                                    text = if (model.isPinned) "★" else "☆",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = if (model.isPinned) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.outline
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CapabilityTag(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.extraSmall,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            softWrap = false,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp),
        )
    }
}

private fun formatPrice(model: ModelSpec, strings: AppStrings): String {
    val p = model.pricing.promptPerMillionUsd
    val c = model.pricing.completionPerMillionUsd
    if (p == 0.0 && c == 0.0) return strings.autoOrFree
    return String.format(Locale.US, "$%.2f/$%.2f /1M", p, c)
}

private fun formatReleaseDate(createdAtUnixSec: Long): String? {
    if (createdAtUnixSec <= 0L) return null
    return Instant.ofEpochSecond(createdAtUnixSec)
        .atZone(ZoneOffset.UTC)
        .toLocalDate()
        .toString()
}
