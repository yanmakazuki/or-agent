package dev.oragent.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import uniffi.or_core.WebSearchConfig
import uniffi.or_core.WebSearchEngine
import uniffi.or_core.WebSearchMode

@Composable
fun ComposerBar(
    prompt: String,
    onPromptChange: (String) -> Unit,
    isGenerating: Boolean,
    activeSkillCount: Int,
    webSearch: WebSearchConfig,
    strings: AppStrings,
    onUpdateWebSearch: (WebSearchConfig) -> Unit,
    onOpenSkills: () -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    var showWebMenu by remember { mutableStateOf(false) }

    Surface(
        tonalElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box {
                    FilterChip(
                        selected = webSearch.mode != WebSearchMode.DISABLED,
                        onClick = { showWebMenu = true },
                        label = { Text(formatWebSearchLabel(webSearch, strings), maxLines = 1, softWrap = false) },
                    )
                    DropdownMenu(
                        expanded = showWebMenu,
                        onDismissRequest = { showWebMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text(strings.webSearchOff) },
                            onClick = {
                                onUpdateWebSearch(
                                    webSearch.copy(
                                        mode = WebSearchMode.DISABLED,
                                        enableXSearch = false,
                                    )
                                )
                                showWebMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(strings.webSearchOpenRouterAuto) },
                            onClick = {
                                onUpdateWebSearch(
                                    WebSearchConfig(
                                        mode = WebSearchMode.OPEN_ROUTER_SERVER,
                                        engine = WebSearchEngine.AUTO,
                                        maxResults = 5u,
                                        enableXSearch = webSearch.enableXSearch,
                                    )
                                )
                                showWebMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(strings.webSearchOpenRouterExa) },
                            onClick = {
                                onUpdateWebSearch(
                                    WebSearchConfig(
                                        mode = WebSearchMode.OPEN_ROUTER_SERVER,
                                        engine = WebSearchEngine.EXA,
                                        maxResults = 5u,
                                        enableXSearch = webSearch.enableXSearch,
                                    )
                                )
                                showWebMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(strings.webSearchOpenRouterNative) },
                            onClick = {
                                onUpdateWebSearch(
                                    WebSearchConfig(
                                        mode = WebSearchMode.OPEN_ROUTER_SERVER,
                                        engine = WebSearchEngine.NATIVE,
                                        maxResults = 5u,
                                        enableXSearch = webSearch.enableXSearch,
                                    )
                                )
                                showWebMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(strings.webSearchOpenRouterPerplexity) },
                            onClick = {
                                onUpdateWebSearch(
                                    WebSearchConfig(
                                        mode = WebSearchMode.OPEN_ROUTER_SERVER,
                                        engine = WebSearchEngine.PERPLEXITY,
                                        maxResults = 5u,
                                        enableXSearch = webSearch.enableXSearch,
                                    )
                                )
                                showWebMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text(strings.webSearchLocalDdg) },
                            onClick = {
                                onUpdateWebSearch(
                                    WebSearchConfig(
                                        mode = WebSearchMode.CLIENT_DUCK_DUCK_GO,
                                        engine = WebSearchEngine.AUTO,
                                        maxResults = 5u,
                                        enableXSearch = false,
                                    )
                                )
                                showWebMenu = false
                            },
                        )
                        HorizontalDivider()
                        DropdownMenuItem(
                            text = {
                                val xSearchActive = webSearch.mode == WebSearchMode.OPEN_ROUTER_SERVER &&
                                    webSearch.enableXSearch
                                Text(strings.webSearchXSearchToggle(xSearchActive))
                            },
                            onClick = {
                                val updated = if (webSearch.mode == WebSearchMode.OPEN_ROUTER_SERVER) {
                                    webSearch.copy(enableXSearch = !webSearch.enableXSearch)
                                } else {
                                    WebSearchConfig(
                                        mode = WebSearchMode.OPEN_ROUTER_SERVER,
                                        engine = WebSearchEngine.AUTO,
                                        maxResults = 5u,
                                        enableXSearch = true,
                                    )
                                }
                                onUpdateWebSearch(updated)
                                showWebMenu = false
                            },
                        )
                    }
                }

                FilterChip(
                    selected = activeSkillCount > 0,
                    onClick = onOpenSkills,
                    label = {
                        Text(
                            text = if (activeSkillCount > 0) {
                                strings.skillsActive(activeSkillCount)
                            } else {
                                strings.selectSkills
                            },
                            maxLines = 1,
                            softWrap = false,
                        )
                    },
                )
            }

            Spacer(modifier = Modifier.height(6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Bottom,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedTextField(
                    value = prompt,
                    onValueChange = onPromptChange,
                    modifier = Modifier.weight(1f),
                    maxLines = 5,
                    placeholder = { Text(strings.messagePlaceholder) },
                )
                if (isGenerating) {
                    Button(
                        onClick = onCancel,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text(strings.stop, maxLines = 1, softWrap = false)
                    }
                } else {
                    Button(
                        onClick = onSend,
                        enabled = prompt.isNotBlank(),
                    ) {
                        Text(strings.send, maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

private fun formatWebSearchLabel(config: WebSearchConfig, strings: AppStrings): String {
    return when (config.mode) {
        WebSearchMode.DISABLED -> strings.webSearchChipOff
        WebSearchMode.OPEN_ROUTER_SERVER -> {
            val eng = when (config.engine) {
                WebSearchEngine.AUTO -> "Auto"
                WebSearchEngine.NATIVE -> "Native"
                WebSearchEngine.EXA -> "Exa"
                WebSearchEngine.PERPLEXITY -> "Perplexity"
                WebSearchEngine.PARALLEL -> "Parallel"
            } + if (config.enableXSearch) "+X" else ""
            strings.webSearchChipOpenRouter(eng)
        }
        WebSearchMode.CLIENT_DUCK_DUCK_GO -> strings.webSearchChipDdg
    }
}
