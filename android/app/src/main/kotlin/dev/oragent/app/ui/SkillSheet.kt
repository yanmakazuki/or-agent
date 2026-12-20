package dev.oragent.app.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import uniffi.or_core.Skill
import uniffi.or_core.SkillSource
import uniffi.or_core.SkillSummary
import uniffi.or_core.SkillTemplateInfo

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SkillSheet(
    skills: List<SkillSummary>,
    templates: List<SkillTemplateInfo>,
    activeSkillIds: List<String>,
    inspectedSkill: Skill?,
    strings: AppStrings,
    onToggleSkill: (String, Boolean) -> Unit,
    onInspectSkill: (String?) -> Unit,
    onImportSkill: (String, () -> Unit) -> Unit,
    onDeleteSkill: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var showImportDialog by remember { mutableStateOf(false) }

    val installedIds = remember(skills) { skills.map { it.id }.toSet() }
    val uninstalledTemplates = remember(templates, installedIds) {
        templates.filter { it.id !in installedIds }
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.88f)
                .padding(horizontal = 16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = strings.skillsTitle,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Button(onClick = { showImportDialog = true }) {
                    Text(strings.addSkillMd, maxLines = 1, softWrap = false)
                }
            }

            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = strings.skillsSubtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider()

            LazyColumn(
                contentPadding = PaddingValues(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                items(skills, key = { it.id }) { skill ->
                    val isEnabled = activeSkillIds.contains(skill.id)
                    val displayName = skill.localizedName(strings)
                    val displayDescription = skill.localizedDescription(strings)
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        Text(
                                            text = displayName,
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.weight(1f, fill = false),
                                        )
                                        Surface(
                                            color = MaterialTheme.colorScheme.secondaryContainer,
                                            shape = MaterialTheme.shapes.extraSmall,
                                        ) {
                                            Text(
                                                text = if (skill.source == SkillSource.BUNDLED) {
                                                    strings.bundledBadge
                                                } else {
                                                    strings.customBadge
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                maxLines = 1,
                                                softWrap = false,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                    if (displayDescription.isNotBlank()) {
                                        Text(
                                            text = displayDescription,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                                Switch(
                                    checked = isEnabled,
                                    onCheckedChange = { checked -> onToggleSkill(skill.id, checked) },
                                )
                            }

                            if (skill.toolNames.isNotEmpty()) {
                                Spacer(modifier = Modifier.height(8.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    skill.toolNames.forEach { toolName ->
                                        AssistChip(
                                            onClick = { onInspectSkill(skill.id) },
                                            label = {
                                                Text(
                                                    text = "tool: $toolName",
                                                    style = MaterialTheme.typography.labelSmall,
                                                )
                                            },
                                        )
                                    }
                                }
                            }

                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.End,
                            ) {
                                TextButton(onClick = { onInspectSkill(skill.id) }) {
                                    Text(strings.viewDetails)
                                }
                                if (skill.source != SkillSource.BUNDLED) {
                                    TextButton(onClick = { onDeleteSkill(skill.id) }) {
                                        Text(strings.delete, color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            }
                        }
                    }
                }

                if (uninstalledTemplates.isNotEmpty()) {
                    item(key = "templates_header") {
                        Column(modifier = Modifier.padding(top = 8.dp)) {
                            HorizontalDivider()
                            Spacer(modifier = Modifier.height(10.dp))
                            Text(
                                text = strings.templatesSectionTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                            )
                        }
                    }

                    items(uninstalledTemplates, key = { "tpl_${it.id}" }) { tpl ->
                        val displayName = tpl.localizedName(strings)
                        val displayDescription = tpl.localizedDescription(strings)
                        OutlinedCard(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(14.dp)) {
                                Text(
                                    text = displayName,
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = displayDescription,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = "Auth: ${tpl.authRequirement}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                                Spacer(modifier = Modifier.height(8.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End,
                                ) {
                                    OutlinedButton(
                                        onClick = { onImportSkill(tpl.rawMarkdown) {} },
                                    ) {
                                        Text(strings.installTemplateButton)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showImportDialog) {
        SkillImportDialog(
            strings = strings,
            onConfirm = { markdown ->
                onImportSkill(markdown) { showImportDialog = false }
            },
            onDismiss = { showImportDialog = false },
        )
    }

    if (inspectedSkill != null) {
        val inspectedName = inspectedSkill.localizedName(strings)
        val inspectedDescription = inspectedSkill.localizedDescription(strings)
        AlertDialog(
            onDismissRequest = { onInspectSkill(null) },
            title = { Text("$inspectedName (${inspectedSkill.id})") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (inspectedDescription.isNotBlank()) {
                        Text(
                            text = inspectedDescription,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Text(
                        text = strings.skillInstructionsLabel,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = inspectedSkill.instructionsMarkdown.ifBlank { strings.noInstructions },
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                    if (inspectedSkill.tools.isNotEmpty()) {
                        HorizontalDivider()
                        Text(
                            text = strings.boundToolsLabel(inspectedSkill.tools.size),
                            style = MaterialTheme.typography.labelLarge,
                        )
                        inspectedSkill.tools.forEach { t ->
                            Text(
                                text = "• ${t.name}: ${t.description} [${t.approval}]",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { onInspectSkill(null) }) {
                    Text(strings.close)
                }
            },
        )
    }
}

@Composable
private fun SkillImportDialog(
    strings: AppStrings,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var markdown by remember(strings) { mutableStateOf(strings.defaultSkillTemplate) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.importSkillTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = strings.importSkillHint,
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = markdown,
                    onValueChange = { markdown = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(280.dp),
                    textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                )
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) {
                Text(strings.cancel)
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(markdown) }) {
                Text(strings.importConfirm)
            }
        },
    )
}
