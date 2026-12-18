package dev.oragent.app.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
fun ChatDrawerContent(
    state: ChatUiState,
    strings: AppStrings,
    apiKeyHint: String?,
    onNewConversation: () -> Unit,
    onSelectConversation: (String) -> Unit,
    onDeleteConversation: (String) -> Unit,
    onSelectLanguage: (AppLanguage) -> Unit,
    onSelectTheme: (ThemeMode) -> Unit,
    onOpenWorkspaceAuth: () -> Unit,
    onOpenApiKey: () -> Unit,
    onCloseDrawer: () -> Unit,
) {
    Column(modifier = Modifier.fillMaxHeight()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "OpenRouter",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
            Button(
                onClick = {
                    onNewConversation()
                    onCloseDrawer()
                },
            ) {
                Text(strings.newChat, maxLines = 1, softWrap = false)
            }
        }
        HorizontalDivider()
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = PaddingValues(vertical = 8.dp),
        ) {
            items(state.conversations, key = { it.id }) { conv ->
                val selected = conv.id == state.conversation?.id
                NavigationDrawerItem(
                    label = {
                        Column {
                            Text(
                                text = displayConversationTitle(conv.title, strings),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = conv.modelId,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    },
                    badge = {
                        TextButton(onClick = { onDeleteConversation(conv.id) }) {
                            Text(strings.delete, style = MaterialTheme.typography.labelSmall)
                        }
                    },
                    selected = selected,
                    onClick = {
                        onSelectConversation(conv.id)
                        onCloseDrawer()
                    },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 2.dp),
                )
            }
        }
        HorizontalDivider()
        DrawerSettingsSection(
            language = state.language,
            themeMode = state.themeMode,
            strings = strings,
            onSelectLanguage = onSelectLanguage,
            onSelectTheme = onSelectTheme,
        )
        HorizontalDivider()
        TextButton(
            onClick = {
                onCloseDrawer()
                onOpenWorkspaceAuth()
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 2.dp),
        ) {
            Text(strings.googleWorkspaceLabel(state.googleOAuthStatus?.isConnected == true))
        }
        TextButton(
            onClick = {
                onCloseDrawer()
                onOpenApiKey()
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
        ) {
            Text(strings.apiKeyLabel(apiKeyHint))
        }
    }
}

@Composable
private fun DrawerSettingsSection(
    language: AppLanguage,
    themeMode: ThemeMode,
    strings: AppStrings,
    onSelectLanguage: (AppLanguage) -> Unit,
    onSelectTheme: (ThemeMode) -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = strings.language,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = language == AppLanguage.SYSTEM,
                onClick = { onSelectLanguage(AppLanguage.SYSTEM) },
                label = { Text(strings.languageSystem, maxLines = 1, softWrap = false) },
            )
            FilterChip(
                selected = language == AppLanguage.JAPANESE,
                onClick = { onSelectLanguage(AppLanguage.JAPANESE) },
                label = { Text(strings.languageJapanese, maxLines = 1, softWrap = false) },
            )
            FilterChip(
                selected = language == AppLanguage.ENGLISH,
                onClick = { onSelectLanguage(AppLanguage.ENGLISH) },
                label = { Text(strings.languageEnglish, maxLines = 1, softWrap = false) },
            )
        }

        Text(
            text = strings.theme,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FilterChip(
                selected = themeMode == ThemeMode.SYSTEM,
                onClick = { onSelectTheme(ThemeMode.SYSTEM) },
                label = { Text(strings.themeSystem, maxLines = 1, softWrap = false) },
            )
            FilterChip(
                selected = themeMode == ThemeMode.LIGHT,
                onClick = { onSelectTheme(ThemeMode.LIGHT) },
                label = { Text(strings.themeLight, maxLines = 1, softWrap = false) },
            )
            FilterChip(
                selected = themeMode == ThemeMode.DARK,
                onClick = { onSelectTheme(ThemeMode.DARK) },
                label = { Text(strings.themeDark, maxLines = 1, softWrap = false) },
            )
        }
    }
}
