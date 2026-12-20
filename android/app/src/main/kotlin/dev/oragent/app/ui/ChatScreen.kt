package dev.oragent.app.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import uniffi.or_core.CompatibilityIssue
import uniffi.or_core.ToolApprovalRequest

private enum class ChatOverlay {
    MODEL_PICKER,
    SKILLS,
    MEMORY,
    API_KEY,
    WORKSPACE_AUTH,
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatScreen(viewModel: ChatViewModel, strings: AppStrings) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()
    val uriHandler = LocalUriHandler.current
    val context = LocalContext.current

    var activeOverlay by remember { mutableStateOf<ChatOverlay?>(null) }
    var inputPrompt by rememberSaveable { mutableStateOf("") }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(MAX_ATTACHED_IMAGES)
    ) { uris ->
        if (uris.isNotEmpty()) {
            viewModel.attachImageUris(uris, context)
        }
    }

    LaunchedEffect(state.pendingSharedText) {
        val shared = state.pendingSharedText ?: return@LaunchedEffect
        inputPrompt = mergeIntoPrompt(inputPrompt, shared)
        activeOverlay = null
        if (drawerState.isOpen) {
            drawerState.close()
        }
        viewModel.consumeSharedText()
    }

    LaunchedEffect(state.shareEventSeq) {
        if (state.shareEventSeq > 0L) {
            activeOverlay = null
            if (drawerState.isOpen) {
                drawerState.close()
            }
        }
    }

    val listState = rememberLazyListState()
    val messageCount = state.conversation?.messages?.size ?: 0
    val streamingTextLength = state.streaming?.text?.length ?: 0
    LaunchedEffect(messageCount, streamingTextLength, state.isGenerating) {
        val totalItems = messageCount + if (state.isGenerating) 1 else 0
        if (totalItems > 0) {
            listState.animateScrollToItem(totalItems - 1)
        }
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet {
                ChatDrawerContent(
                    state = state,
                    strings = strings,
                    apiKeyHint = viewModel.getMaskedApiKeyHint(),
                    onNewConversation = viewModel::createNewConversation,
                    onSelectConversation = viewModel::selectConversation,
                    onDeleteConversation = viewModel::deleteConversation,
                    onSelectLanguage = viewModel::setLanguage,
                    onSelectTheme = viewModel::setThemeMode,
                    onOpenWorkspaceAuth = { activeOverlay = ChatOverlay.WORKSPACE_AUTH },
                    onOpenMemory = { activeOverlay = ChatOverlay.MEMORY },
                    onOpenApiKey = { activeOverlay = ChatOverlay.API_KEY },
                    onCloseDrawer = { scope.launch { drawerState.close() } },
                )
            }
        },
    ) {
        Scaffold(
            topBar = {
                TopAppBar(
                    navigationIcon = {
                        IconButton(
                            onClick = { scope.launch { drawerState.open() } },
                            modifier = Modifier.semantics { contentDescription = strings.history },
                        ) {
                            HamburgerIcon()
                        }
                    },
                    title = {
                        val currentModelId = state.conversation?.modelId
                        val currentModel = currentModelId?.let { id -> state.models.find { it.id == id } }
                        val displayModel = currentModelId?.let { id ->
                            shortModelDisplayName(currentModel, id)
                        } ?: strings.noModelSelected
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier
                                .widthIn(max = 240.dp)
                                .clickable { activeOverlay = ChatOverlay.MODEL_PICKER },
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(
                                    text = displayModel,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                Text(
                                    text = "▾",
                                    style = MaterialTheme.typography.titleSmall,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = {
                                inputPrompt = ""
                                activeOverlay = null
                                viewModel.createNewConversation()
                            },
                            modifier = Modifier.semantics { contentDescription = strings.newChat },
                        ) {
                            NewChatIcon()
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
                    webSearch = state.conversation?.webSearch ?: defaultWebSearchConfig(),
                    pendingImages = state.pendingImages,
                    strings = strings,
                    onUpdateWebSearch = viewModel::updateWebSearch,
                    onOpenSkills = { activeOverlay = ChatOverlay.SKILLS },
                    onPickImages = {
                        if (!state.isGenerating && state.pendingImages.size < MAX_ATTACHED_IMAGES) {
                            imagePickerLauncher.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        }
                    },
                    onRemoveImage = viewModel::removePendingImage,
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
                        onAction = { activeOverlay = ChatOverlay.API_KEY },
                    )
                }

                state.conversation?.compatibilityIssues?.forEach { issue ->
                    BannerCard(
                        text = formatCompatibilityIssue(issue, strings),
                        isError = false,
                        actionLabel = strings.chooseModel,
                        onAction = { activeOverlay = ChatOverlay.MODEL_PICKER },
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
                        onOpenModels = { activeOverlay = ChatOverlay.MODEL_PICKER },
                        onOpenSkills = { activeOverlay = ChatOverlay.SKILLS },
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
                                state.streaming?.let { streaming ->
                                    StreamingAssistantItem(
                                        text = streaming.text,
                                        reasoning = streaming.reasoning,
                                        toolCalls = streaming.toolCalls,
                                        citations = streaming.citations,
                                        strings = strings,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    when (activeOverlay) {
        ChatOverlay.MODEL_PICKER -> ModelPickerSheet(
            models = state.models,
            selectedModelId = state.conversation?.modelId,
            filter = state.modelFilter,
            isRefreshing = state.isRefreshingModels,
            strings = strings,
            onFilterChange = viewModel::updateModelFilter,
            onRefreshModels = viewModel::refreshModelsFromOpenRouter,
            onTogglePinned = viewModel::toggleModelPinned,
            onSelectModel = viewModel::selectModel,
            onDismiss = { activeOverlay = null },
        )
        ChatOverlay.SKILLS -> SkillSheet(
            skills = state.skills,
            templates = state.skillTemplates,
            activeSkillIds = state.conversation?.activeSkillIds.orEmpty(),
            inspectedSkill = state.inspectedSkill,
            strings = strings,
            onToggleSkill = viewModel::toggleSkill,
            onInspectSkill = viewModel::inspectSkill,
            onImportSkill = viewModel::importSkillMarkdown,
            onDeleteSkill = viewModel::deleteSkill,
            onDismiss = { activeOverlay = null },
        )
        ChatOverlay.MEMORY -> MemorySheet(
            memories = state.memories,
            strings = strings,
            onSaveMemory = viewModel::saveMemory,
            onDeleteMemory = viewModel::deleteMemory,
            onClearMemories = viewModel::clearMemories,
            onDismiss = { activeOverlay = null },
        )
        ChatOverlay.API_KEY -> ApiKeyDialog(
            strings = strings,
            maskedHint = viewModel.getMaskedApiKeyHint(),
            onSave = { key ->
                if (viewModel.saveApiKey(key)) {
                    activeOverlay = null
                }
            },
            onDismiss = { activeOverlay = null },
        )
        ChatOverlay.WORKSPACE_AUTH -> WorkspaceAuthDialog(
            status = state.googleOAuthStatus,
            isSigningIn = state.isOAuthSigningIn,
            strings = strings,
            onSignInPkce = { clientId, clientSecret ->
                viewModel.startGoogleOAuthPkce(clientId, clientSecret) { authUrl ->
                    if (isSafeOAuthUrl(authUrl)) {
                        runCatching { uriHandler.openUri(authUrl) }
                    }
                }
            },
            onSaveManualToken = viewModel::saveGoogleManualToken,
            onDisconnect = viewModel::disconnectGoogleOAuth,
            onDismiss = {
                if (state.isOAuthSigningIn) {
                    viewModel.cancelGoogleOAuth()
                }
                activeOverlay = null
            },
        )
        null -> Unit
    }

    state.streaming?.pendingApproval?.let { approval ->
        ToolApprovalDialog(
            request = approval,
            strings = strings,
            onDecision = { allow -> viewModel.resolveToolApproval(approval.callId, allow) },
        )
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

@Composable
private fun HamburgerIcon() {
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(24.dp)) {
        val strokeWidth = 2.2.dp.toPx()
        val left = size.width * 0.16f
        val right = size.width * 0.84f
        listOf(0.28f, 0.5f, 0.72f).forEach { fraction ->
            val y = size.height * fraction
            drawLine(
                color = color,
                start = Offset(left, y),
                end = Offset(right, y),
                strokeWidth = strokeWidth,
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
private fun NewChatIcon() {
    val color = LocalContentColor.current
    Canvas(modifier = Modifier.size(22.dp)) {
        val strokeWidth = 1.9.dp.toPx()
        val inset = size.width * 0.14f
        drawRoundRect(
            color = color,
            topLeft = Offset(inset, inset),
            size = Size(size.width - inset * 2f, size.height - inset * 2f),
            cornerRadius = CornerRadius(4.dp.toPx()),
            style = Stroke(strokeWidth),
        )
        val cx = size.width / 2f
        val cy = size.height / 2f
        val arm = size.width * 0.16f
        drawLine(color, Offset(cx - arm, cy), Offset(cx + arm, cy), strokeWidth, StrokeCap.Round)
        drawLine(color, Offset(cx, cy - arm), Offset(cx, cy + arm), strokeWidth, StrokeCap.Round)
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
