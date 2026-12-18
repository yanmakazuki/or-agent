package dev.oragent.app.ui

import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import uniffi.or_core.CompatibilityIssue
import uniffi.or_core.MessageRecord
import uniffi.or_core.MessageRole
import uniffi.or_core.ToolApprovalRequest
import uniffi.or_core.ToolCallRecord
import uniffi.or_core.ToolCallStatus
import uniffi.or_core.UrlCitation
import uniffi.or_core.WebSearchConfig
import uniffi.or_core.WebSearchEngine
import uniffi.or_core.WebSearchMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(viewModel: ChatViewModel, strings: AppStrings) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current

    var showModelSheet by remember { mutableStateOf(false) }
    var showSkillSheet by remember { mutableStateOf(false) }
    var showApiKeyDialog by remember { mutableStateOf(false) }
    var showWorkspaceDialog by remember { mutableStateOf(false) }
    var inputPrompt by rememberSaveable { mutableStateOf("") }

    val listState = rememberLazyListState()
    val messageCount = state.conversation?.messages?.size ?: 0
    LaunchedEffect(messageCount, state.streamingText.length, state.isGenerating) {
        val totalItems = messageCount + if (state.isGenerating) 1 else 0
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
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
                            viewModel.createNewConversation()
                            scope.launch { drawerState.close() }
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
                                TextButton(onClick = { viewModel.deleteConversation(conv.id) }) {
                                    Text(strings.delete, style = MaterialTheme.typography.labelSmall)
                                }
                            },
                            selected = selected,
                            onClick = {
                                viewModel.selectConversation(conv.id)
                                scope.launch { drawerState.close() }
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
                    onSelectLanguage = viewModel::setLanguage,
                    onSelectTheme = viewModel::setThemeMode,
                )
                HorizontalDivider()
                TextButton(
                    onClick = {
                        scope.launch { drawerState.close() }
                        showWorkspaceDialog = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 2.dp),
                ) {
                    Text(strings.googleWorkspaceLabel(state.googleOAuthStatus?.isConnected == true))
                }
                TextButton(
                    onClick = {
                        scope.launch { drawerState.close() }
                        showApiKeyDialog = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                ) {
                    Text(strings.apiKeyLabel(viewModel.getMaskedApiKeyHint()))
                }
            }
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        TextButton(onClick = { scope.launch { drawerState.open() } }) {
                            Text(strings.history, maxLines = 1, softWrap = false)
                        }
                    },
                    title = {
                        val currentModelId = state.conversation?.modelId
                        val displayModel = currentModelId?.let { id ->
                            state.models.find { it.id == id }?.name ?: id
                        } ?: strings.noModelSelected
                        Surface(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.clickable { showModelSheet = true },
                        ) {
                            Text(
                                text = "$displayModel ▾",
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                    },
                    actions = {
                        TextButton(onClick = { showApiKeyDialog = true }) {
                            Text(strings.keyConfigured.takeIf { state.hasApiKey } ?: strings.keyNotSet)
                        }
                    },
                )
            },
            bottomBar = {
                ComposerBar(
                    prompt = inputPrompt,
                    onPromptChange = { inputPrompt = it },
                    isGenerating = state.isGenerating,
                    activeSkillCount = state.conversation?.activeSkillIds?.size ?: 0,
                    webSearch = state.conversation?.webSearch ?: WebSearchConfig(
                        mode = WebSearchMode.DISABLED,
                        engine = WebSearchEngine.AUTO,
                        maxResults = 5u,
                    ),
                    strings = strings,
                    onUpdateWebSearch = viewModel::updateWebSearch,
                    onOpenSkills = { showSkillSheet = true },
                    onSend = {
                        val toSend = inputPrompt
                        inputPrompt = ""
                        viewModel.sendMessage(toSend)
                    },
                    onCancel = viewModel::cancelTurn,
                )
            },
        ) { innerPadding ->
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
            ) {
                if (!state.hasApiKey) {
                    BannerCard(
                        text = strings.missingApiKeyBanner,
                        isError = false,
                        actionLabel = strings.setupAction,
                        onAction = { showApiKeyDialog = true },
                    )
                }

                state.conversation?.compatibilityIssues?.forEach { issue ->
                    BannerCard(
                        text = formatCompatibilityIssue(issue, strings),
                        isError = false,
                        actionLabel = strings.chooseModel,
                        onAction = { showModelSheet = true },
                    )
                }

                if (state.errorMessage != null) {
                    BannerCard(
                        text = state.errorMessage.orEmpty(),
                        isError = true,
                        actionLabel = strings.dismissAction,
                        onAction = viewModel::clearError,
                    )
                }

                val messages = state.conversation?.messages.orEmpty()
                if (messages.isEmpty() && !state.isGenerating) {
                    EmptyChatPlaceholder(
                        strings = strings,
                        onOpenModels = { showModelSheet = true },
                        onOpenSkills = { showSkillSheet = true },
                    )
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(messages, key = { it.id }) { msg ->
                            MessageItem(msg, strings)
                        }
                        if (state.isGenerating) {
                            item(key = "streaming_turn") {
                                StreamingAssistantItem(
                                    text = state.streamingText,
                                    reasoning = state.streamingReasoning,
                                    toolCalls = state.streamingToolCalls,
                                    citations = state.streamingCitations,
                                    strings = strings,
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showModelSheet) {
        ModelPickerSheet(
            models = state.models,
            selectedModelId = state.conversation?.modelId,
            filter = state.modelFilter,
            isRefreshing = state.isRefreshingModels,
            strings = strings,
            onFilterChange = viewModel::updateModelFilter,
            onRefreshModels = viewModel::refreshModelsFromOpenRouter,
            onTogglePinned = viewModel::toggleModelPinned,
            onSelectModel = viewModel::selectModel,
            onDismiss = { showModelSheet = false },
        )
    }

    if (showSkillSheet) {
        SkillSheet(
            skills = state.skills,
            templates = state.skillTemplates,
            activeSkillIds = state.conversation?.activeSkillIds.orEmpty(),
            inspectedSkill = state.inspectedSkill,
            strings = strings,
            onToggleSkill = viewModel::toggleSkill,
            onInspectSkill = viewModel::inspectSkill,
            onImportSkill = viewModel::importSkillMarkdown,
            onDeleteSkill = viewModel::deleteSkill,
            onDismiss = { showSkillSheet = false },
        )
    }

    if (showApiKeyDialog) {
        ApiKeyDialog(
            strings = strings,
            maskedHint = viewModel.getMaskedApiKeyHint(),
            onSave = { key ->
                if (viewModel.saveApiKey(key)) {
                    showApiKeyDialog = false
                }
            },
            onDismiss = { showApiKeyDialog = false },
        )
    }

    if (showWorkspaceDialog) {
        WorkspaceAuthDialog(
            status = state.googleOAuthStatus,
            isSigningIn = state.isOAuthSigningIn,
            strings = strings,
            onSignInPkce = { clientId, clientSecret ->
                viewModel.startGoogleOAuthPkce(clientId, clientSecret) { authUrl ->
                    runCatching { uriHandler.openUri(authUrl) }
                }
            },
            onSaveManualToken = viewModel::saveGoogleManualToken,
            onDisconnect = viewModel::disconnectGoogleOAuth,
            onDismiss = { showWorkspaceDialog = false },
        )
    }

    state.pendingApproval?.let { approval ->
        ToolApprovalDialog(
            request = approval,
            strings = strings,
            onDecision = { allow -> viewModel.resolveToolApproval(approval.callId, allow) },
        )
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

@Composable
private fun ComposerBar(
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
                                onUpdateWebSearch(webSearch.copy(mode = WebSearchMode.DISABLED))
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
                                    )
                                )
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

@Composable
private fun MessageItem(message: MessageRecord, strings: AppStrings) {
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
            modifier = Modifier.widthIn(max = 340.dp),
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
                    message.toolCalls.forEach { tc ->
                        ToolCallCard(tc, strings)
                    }
                }
                if (message.content.isNotBlank()) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyMedium,
                    )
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
private fun StreamingAssistantItem(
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
            toolCalls.forEach { tc ->
                ToolCallCard(tc, strings)
            }
            Text(
                text = text.ifBlank { strings.generatingResponse },
                style = MaterialTheme.typography.bodyMedium,
            )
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
                    onClick = { runCatching { uriHandler.openUri(cit.url) } },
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

@Composable
private fun BannerCard(
    text: String,
    isError: Boolean,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (isError) {
                MaterialTheme.colorScheme.errorContainer
            } else {
                MaterialTheme.colorScheme.tertiaryContainer
            },
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(8.dp))
            TextButton(onClick = onAction) {
                Text(actionLabel, maxLines = 1, softWrap = false)
            }
        }
    }
}

@Composable
private fun EmptyChatPlaceholder(
    strings: AppStrings,
    onOpenModels: () -> Unit,
    onOpenSkills: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = strings.placeholderTitle,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = strings.placeholderBody,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onOpenModels) {
                Text(strings.chooseModel)
            }
            OutlinedButton(onClick = onOpenSkills) {
                Text(strings.manageSkills)
            }
        }
    }
}

@Composable
private fun ApiKeyDialog(
    strings: AppStrings,
    maskedHint: String?,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var apiKey by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.apiKeyDialogTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (maskedHint != null) {
                        strings.apiKeyCurrentHint(maskedHint)
                    } else {
                        strings.apiKeyInstruction
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    placeholder = { Text("sk-or-v1-...") },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        },
        dismissButton = {
            OutlinedButton(onClick = onDismiss) { Text(strings.cancel) }
        },
        confirmButton = {
            Button(onClick = { onSave(apiKey) }) { Text(strings.save) }
        },
    )
}

@Composable
private fun ToolApprovalDialog(
    request: ToolApprovalRequest,
    strings: AppStrings,
    onDecision: (Boolean) -> Unit,
) {
    AlertDialog(
        onDismissRequest = { onDecision(false) },
        title = { Text(strings.toolApprovalTitle) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = strings.toolApprovalMessage(request.skillId),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = request.toolName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                if (!request.summary.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(
                            text = request.summary.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            modifier = Modifier.padding(8.dp),
                        )
                    }
                } else {
                    Text(
                        text = request.argumentsJson,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
        },
        dismissButton = {
            OutlinedButton(onClick = { onDecision(false) }) { Text(strings.deny) }
        },
        confirmButton = {
            Button(onClick = { onDecision(true) }) { Text(strings.allowAndRun) }
        },
    )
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
            }
            strings.webSearchChipOpenRouter(eng)
        }
        WebSearchMode.CLIENT_DUCK_DUCK_GO -> strings.webSearchChipDdg
    }
}

private fun formatCompatibilityIssue(issue: CompatibilityIssue, strings: AppStrings): String {
    return when (issue) {
        is CompatibilityIssue.ModelLacksToolSupport ->
            strings.compatibilityModelLacksTools(issue.modelId, issue.skillName)
        is CompatibilityIssue.ClientWebSearchRequiresToolSupport ->
            strings.compatibilityClientWebSearchRequiresTools(issue.modelId)
        is CompatibilityIssue.ContextWindowBelowSkillRecommendation ->
            strings.compatibilityContextBelowSkill(
                modelId = issue.modelId,
                currentCtx = issue.modelContextLength.toInt(),
                recommendedCtx = issue.recommendedMinContext.toInt(),
            )
    }
}
