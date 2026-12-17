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
fun ChatScreen(viewModel: ChatViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    var showModelSheet by remember { mutableStateOf(false) }
    var showSkillSheet by remember { mutableStateOf(false) }
    var showApiKeyDialog by remember { mutableStateOf(false) }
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
                        text = "OR Agent",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )
                    Button(
                        onClick = {
                            viewModel.createNewConversation()
                            scope.launch { drawerState.close() }
                        },
                    ) {
                        Text("＋ 新規")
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
                                        text = conv.title,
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
                                    Text("削除", style = MaterialTheme.typography.labelSmall)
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
                TextButton(
                    onClick = {
                        scope.launch { drawerState.close() }
                        showApiKeyDialog = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                ) {
                    val hint = viewModel.getMaskedApiKeyHint()
                    Text(if (hint != null) "APIキー設定 ($hint)" else "OpenRouter APIキーを設定")
                }
            }
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        TextButton(onClick = { scope.launch { drawerState.open() } }) {
                            Text("≡ 履歴")
                        }
                    },
                    title = {
                        val currentModelId = state.conversation?.modelId ?: "モデル未選択"
                        val displayModel = state.models.find { it.id == currentModelId }?.name ?: currentModelId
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
                            Text(if (state.hasApiKey) "Key✓" else "Key未設定")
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
                        text = "OpenRouterのAPIキーが未設定です。タップしてAndroid Keystoreに保存してください。",
                        isError = false,
                        actionLabel = "設定する",
                        onAction = { showApiKeyDialog = true },
                    )
                }

                state.conversation?.compatibilityIssues?.forEach { issue ->
                    BannerCard(
                        text = formatCompatibilityIssue(issue),
                        isError = false,
                        actionLabel = "モデル変更",
                        onAction = { showModelSheet = true },
                    )
                }

                if (state.errorMessage != null) {
                    BannerCard(
                        text = state.errorMessage.orEmpty(),
                        isError = true,
                        actionLabel = "閉じる",
                        onAction = viewModel::clearError,
                    )
                }

                val messages = state.conversation?.messages.orEmpty()
                if (messages.isEmpty() && !state.isGenerating) {
                    EmptyChatPlaceholder(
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
                            MessageItem(msg)
                        }
                        if (state.isGenerating) {
                            item(key = "streaming_turn") {
                                StreamingAssistantItem(
                                    text = state.streamingText,
                                    reasoning = state.streamingReasoning,
                                    toolCalls = state.streamingToolCalls,
                                    citations = state.streamingCitations,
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
            activeSkillIds = state.conversation?.activeSkillIds.orEmpty(),
            inspectedSkill = state.inspectedSkill,
            onToggleSkill = viewModel::toggleSkill,
            onInspectSkill = viewModel::inspectSkill,
            onImportSkill = viewModel::importSkillMarkdown,
            onDeleteSkill = viewModel::deleteSkill,
            onDismiss = { showSkillSheet = false },
        )
    }

    if (showApiKeyDialog) {
        ApiKeyDialog(
            maskedHint = viewModel.getMaskedApiKeyHint(),
            onSave = { key ->
                viewModel.saveApiKey(key)
                showApiKeyDialog = false
            },
            onDismiss = { showApiKeyDialog = false },
        )
    }

    state.pendingApproval?.let { approval ->
        ToolApprovalDialog(
            request = approval,
            onDecision = { allow -> viewModel.resolveToolApproval(approval.callId, allow) },
        )
    }
}

@Composable
private fun ComposerBar(
    prompt: String,
    onPromptChange: (String) -> Unit,
    isGenerating: Boolean,
    activeSkillCount: Int,
    webSearch: WebSearchConfig,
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
                        label = { Text(formatWebSearchLabel(webSearch)) },
                    )
                    DropdownMenu(
                        expanded = showWebMenu,
                        onDismissRequest = { showWebMenu = false },
                    ) {
                        DropdownMenuItem(
                            text = { Text("Web検索: OFF") },
                            onClick = {
                                onUpdateWebSearch(webSearch.copy(mode = WebSearchMode.DISABLED))
                                showWebMenu = false
                            },
                        )
                        DropdownMenuItem(
                            text = { Text("OpenRouter検索 (Auto / 推奨)") },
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
                            text = { Text("OpenRouter検索 (Exa)") },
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
                            text = { Text("OpenRouter検索 (Native Provider)") },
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
                            text = { Text("OpenRouter検索 (Perplexity)") },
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
                            text = { Text("ローカル検索 (DuckDuckGo / 追加料金なし)") },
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
                            if (activeSkillCount > 0) "スキル ($activeSkillCount) 有効"
                            else "スキルを選択"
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
                    placeholder = { Text("メッセージを入力…") },
                )
                if (isGenerating) {
                    Button(
                        onClick = onCancel,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Text("停止")
                    }
                } else {
                    Button(
                        onClick = onSend,
                        enabled = prompt.isNotBlank(),
                    ) {
                        Text("送信")
                    }
                }
            }
        }
    }
}

@Composable
private fun MessageItem(message: MessageRecord) {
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
                    ReasoningBlock(reasoning = message.reasoning.orEmpty())
                }
                if (message.toolCalls.isNotEmpty()) {
                    message.toolCalls.forEach { tc ->
                        ToolCallCard(tc)
                    }
                }
                if (message.content.isNotBlank()) {
                    Text(
                        text = message.content,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (message.citations.isNotEmpty()) {
                    CitationsBlock(citations = message.citations)
                }
                message.usage?.let { u ->
                    val wsInfo = if (u.webSearchRequests > 0u) " · Web検索 ${u.webSearchRequests}回" else ""
                    Text(
                        text = "${u.promptTokens + u.completionTokens} tok$wsInfo",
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
                ReasoningBlock(reasoning = reasoning, initiallyExpanded = true)
            }
            toolCalls.forEach { tc ->
                ToolCallCard(tc)
            }
            Text(
                text = text.ifBlank { "応答を生成中…" },
                style = MaterialTheme.typography.bodyMedium,
            )
            if (citations.isNotEmpty()) {
                CitationsBlock(citations = citations)
            }
        }
    }
}

@Composable
private fun ReasoningBlock(
    reasoning: String,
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
                text = if (expanded) "▼ 思考過程 (Reasoning)" else "▶ 思考過程を表示",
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
private fun ToolCallCard(record: ToolCallRecord) {
    var showDetail by remember { mutableStateOf(false) }
    val statusText = when (record.status) {
        ToolCallStatus.RUNNING -> "実行中…"
        ToolCallStatus.AWAITING_APPROVAL -> "承認待ち"
        ToolCallStatus.SUCCEEDED -> "完了"
        ToolCallStatus.DENIED_BY_USER -> "拒否"
        ToolCallStatus.FAILED -> "エラー"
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
                    text = "Args: ${record.argumentsJson}",
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
                record.output?.let { out ->
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = "Result: ${out.take(400)}",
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
private fun CitationsBlock(citations: List<UrlCitation>) {
    val uriHandler = LocalUriHandler.current
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(
            text = "参照元:",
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
                Text(actionLabel)
            }
        }
    }
}

@Composable
private fun EmptyChatPlaceholder(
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
            text = "OpenRouter + スキル対応チャット",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = "上部のモデルバーからモデルを切り替え、下部のチップからWeb検索やSKILL.mdを有効化できます。",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = onOpenModels) {
                Text("モデルを選ぶ")
            }
            OutlinedButton(onClick = onOpenSkills) {
                Text("スキルを設定")
            }
        }
    }
}

@Composable
private fun ApiKeyDialog(
    maskedHint: String?,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var apiKey by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("OpenRouter APIキー") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (maskedHint != null) {
                        "現在: $maskedHint (Android Keystoreで暗号化保存)"
                    } else {
                        "sk-or-v1-... 形式のキーを入力してください。SQLiteには保存されず、Android Keystoreで暗号化されます。"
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
            OutlinedButton(onClick = onDismiss) { Text("キャンセル") }
        },
        confirmButton = {
            Button(onClick = { onSave(apiKey) }) { Text("保存") }
        },
    )
}

@Composable
private fun ToolApprovalDialog(
    request: ToolApprovalRequest,
    onDecision: (Boolean) -> Unit,
) {
    AlertDialog(
        onDismissRequest = { onDecision(false) },
        title = { Text("ツール実行の確認") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "スキル「${request.skillId}」が以下のツール実行を要求しています:",
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = request.toolName,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = request.argumentsJson,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        },
        dismissButton = {
            OutlinedButton(onClick = { onDecision(false) }) { Text("拒否") }
        },
        confirmButton = {
            Button(onClick = { onDecision(true) }) { Text("許可して実行") }
        },
    )
}

private fun formatWebSearchLabel(config: WebSearchConfig): String {
    return when (config.mode) {
        WebSearchMode.DISABLED -> "Web検索: OFF"
        WebSearchMode.OPEN_ROUTER_SERVER -> {
            val eng = when (config.engine) {
                WebSearchEngine.AUTO -> "Auto"
                WebSearchEngine.NATIVE -> "Native"
                WebSearchEngine.EXA -> "Exa"
                WebSearchEngine.PERPLEXITY -> "Perplexity"
                WebSearchEngine.PARALLEL -> "Parallel"
            }
            "Web検索: OR ($eng)"
        }
        WebSearchMode.CLIENT_DUCK_DUCK_GO -> "Web検索: DDG"
    }
}

private fun formatCompatibilityIssue(issue: CompatibilityIssue): String {
    return when (issue) {
        is CompatibilityIssue.ModelLacksToolSupport ->
            "「${issue.modelId}」はクライアントTool Calling非対応のため、スキル「${issue.skillName}」はプロンプト指示のみ適用されます。"
        is CompatibilityIssue.ClientWebSearchRequiresToolSupport ->
            "「${issue.modelId}」ではローカルDDG検索を実行できません。OpenRouter検索モードへの切替を推奨します。"
        is CompatibilityIssue.ContextWindowBelowSkillRecommendation ->
            "「${issue.modelId}」のコンテキスト長 (${issue.modelContextLength}) がスキル推奨値 (${issue.recommendedMinContext}) を下回っています。"
    }
}
