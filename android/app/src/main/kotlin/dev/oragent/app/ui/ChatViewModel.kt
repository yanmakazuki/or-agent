package dev.oragent.app.ui

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.oragent.app.bridge.AndroidHostToolExecutor
import dev.oragent.app.bridge.KeystoreSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.or_core.ActiveTurn
import uniffi.or_core.ApprovalDecision
import uniffi.or_core.ConversationDetail
import uniffi.or_core.ConversationSummary
import uniffi.or_core.EngineConfig
import uniffi.or_core.GoogleOAuthClientConfig
import uniffi.or_core.GoogleOAuthStatus
import uniffi.or_core.ModelFilter
import uniffi.or_core.ModelSpec
import uniffi.or_core.OrEngine
import uniffi.or_core.Skill
import uniffi.or_core.SkillSummary
import uniffi.or_core.SkillTemplateInfo
import uniffi.or_core.ToolApprovalRequest
import uniffi.or_core.ToolCallRecord
import uniffi.or_core.ToolCallStatus
import uniffi.or_core.ToolFallbackPolicy
import uniffi.or_core.TurnEvent
import uniffi.or_core.TurnObserver
import uniffi.or_core.UrlCitation
import uniffi.or_core.WebSearchConfig

data class ChatUiState(
    val language: AppLanguage = AppLanguage.SYSTEM,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val hasApiKey: Boolean = false,
    val googleOAuthStatus: GoogleOAuthStatus? = null,
    val isOAuthSigningIn: Boolean = false,
    val models: List<ModelSpec> = emptyList(),
    val modelFilter: ModelFilter = ModelFilter(
        query = null,
        requireTools = false,
        requireReasoning = false,
        requireVision = false,
        pinnedOnly = false,
    ),
    val isRefreshingModels: Boolean = false,
    val skills: List<SkillSummary> = emptyList(),
    val skillTemplates: List<SkillTemplateInfo> = emptyList(),
    val inspectedSkill: Skill? = null,
    val conversations: List<ConversationSummary> = emptyList(),
    val conversation: ConversationDetail? = null,
    val streamingText: String = "",
    val streamingReasoning: String = "",
    val streamingToolCalls: List<ToolCallRecord> = emptyList(),
    val streamingCitations: List<UrlCitation> = emptyList(),
    val pendingApproval: ToolApprovalRequest? = null,
    val isGenerating: Boolean = false,
    val errorMessage: String? = null,
)

class ChatViewModel(
    appContext: Context,
    private val prefs: AppPreferences = AppPreferences(appContext),
    private val secretStore: KeystoreSecretStore = KeystoreSecretStore(appContext),
    hostTools: AndroidHostToolExecutor = AndroidHostToolExecutor(appContext),
) : ViewModel() {

    private val engine: OrEngine = OrEngine(
        config = EngineConfig(
            dbPath = appContext.getDatabasePath("or_agent.db").apply { parentFile?.mkdirs() }.absolutePath,
            baseUrl = null,
            appReferer = "https://github.com/yanmakazuki/or-agent",
            appTitle = "OpenRouter",
            defaultMaxToolRounds = 8u,
            toolFallbackPolicy = ToolFallbackPolicy.PROMPT_ONLY_WITH_WARNING,
        ),
        secretStore = secretStore,
        hostTools = hostTools,
    )

    private var activeTurn: ActiveTurn? = null

    private val _uiState = MutableStateFlow(
        ChatUiState(
            language = prefs.getLanguage(),
            themeMode = prefs.getThemeMode(),
            hasApiKey = secretStore.hasApiKey(),
        )
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private fun strings(): AppStrings = resolveStrings(_uiState.value.language)

    init {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val filter = _uiState.value.modelFilter
                val models = engine.listModels(filter)
                val skills = engine.listSkills()
                val templates = engine.listSkillTemplates()
                val oauthStatus = engine.getGoogleOauthStatus()
                val existingConvs = engine.listConversations()
                val detail = if (existingConvs.isNotEmpty()) {
                    engine.getConversation(existingConvs.first().id)
                } else {
                    val defaultModel = models.firstOrNull()?.id ?: "anthropic/claude-sonnet-4.5"
                    engine.createConversation(defaultModel, emptyList())
                }
                val finalConvs = engine.listConversations()
                _uiState.update {
                    it.copy(
                        hasApiKey = secretStore.hasApiKey(),
                        googleOAuthStatus = oauthStatus,
                        models = models,
                        skills = skills,
                        skillTemplates = templates,
                        conversations = finalConvs,
                        conversation = detail,
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    fun setLanguage(language: AppLanguage) {
        prefs.setLanguage(language)
        _uiState.update { it.copy(language = language, errorMessage = null) }
    }

    fun setThemeMode(mode: ThemeMode) {
        prefs.setThemeMode(mode)
        _uiState.update { it.copy(themeMode = mode) }
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun saveApiKey(apiKey: String): Boolean {
        val trimmed = apiKey.trim()
        if (trimmed.isNotEmpty() && trimmed.any { it.code !in 0x21..0x7E }) {
            _uiState.update { it.copy(errorMessage = strings().apiKeyInvalidCharsMessage) }
            return false
        }
        secretStore.saveOpenrouterApiKey(trimmed)
        _uiState.update { it.copy(hasApiKey = secretStore.hasApiKey(), errorMessage = null) }
        return true
    }

    fun getMaskedApiKeyHint(): String? {
        val raw = secretStore.getOpenrouterApiKey() ?: return null
        if (raw.length <= 10) return "OK"
        return "${raw.take(8)}…${raw.takeLast(4)}"
    }

    // --- Google Workspace OAuth ---

    fun startGoogleOAuthPkce(
        clientId: String,
        clientSecret: String?,
        onOpenBrowserUrl: (String) -> Unit,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                if (clientId.isNotBlank()) {
                    engine.saveGoogleOauthClient(
                        GoogleOAuthClientConfig(
                            clientId = clientId,
                            clientSecret = clientSecret,
                        )
                    )
                }
                val start = engine.startGoogleOauthFlow(emptyList())
                _uiState.update {
                    it.copy(
                        isOAuthSigningIn = true,
                        googleOAuthStatus = engine.getGoogleOauthStatus(),
                        errorMessage = null,
                    )
                }
                withContext(Dispatchers.Main) {
                    onOpenBrowserUrl(start.authorizationUrl)
                }
                engine.awaitGoogleOauthCompletion()
            }.onSuccess { updatedStatus ->
                _uiState.update {
                    it.copy(
                        isOAuthSigningIn = false,
                        googleOAuthStatus = updatedStatus,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isOAuthSigningIn = false,
                        errorMessage = err.displayMessage(strings()),
                    )
                }
            }
        }
    }

    fun saveGoogleManualToken(accessToken: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                engine.saveGoogleManualToken(accessToken, null, emptyList())
            }.onSuccess { status ->
                _uiState.update { it.copy(googleOAuthStatus = status, errorMessage = null) }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    fun disconnectGoogleOAuth() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                engine.disconnectGoogleOauth()
                engine.getGoogleOauthStatus()
            }.onSuccess { status ->
                _uiState.update { it.copy(googleOAuthStatus = status) }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    // --- Models ---

    fun updateModelFilter(newFilter: ModelFilter) {
        _uiState.update { it.copy(modelFilter = newFilter) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { engine.listModels(newFilter) }
                .onSuccess { list -> _uiState.update { it.copy(models = list) } }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) } }
        }
    }

    fun refreshModelsFromOpenRouter() {
        _uiState.update { it.copy(isRefreshingModels = true, errorMessage = null) }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                engine.refreshModels()
                engine.listModels(_uiState.value.modelFilter)
            }.onSuccess { filtered ->
                val convId = _uiState.value.conversation?.id
                val refreshedConv = convId?.let { runCatching { engine.getConversation(it) }.getOrNull() }
                _uiState.update {
                    it.copy(
                        models = filtered,
                        conversation = refreshedConv ?: it.conversation,
                        isRefreshingModels = false,
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(isRefreshingModels = false, errorMessage = err.displayMessage(strings()))
                }
            }
        }
    }

    fun toggleModelPinned(modelId: String, pinned: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                engine.setModelPinned(modelId, pinned)
                engine.listModels(_uiState.value.modelFilter)
            }.onSuccess { updated ->
                _uiState.update { it.copy(models = updated) }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    fun selectModel(modelId: String) {
        val convId = _uiState.value.conversation?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val detail = engine.setConversationModel(convId, modelId)
                val convs = engine.listConversations()
                detail to convs
            }.onSuccess { (detail, convs) ->
                _uiState.update { it.copy(conversation = detail, conversations = convs) }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    // --- Conversations ---

    fun createNewConversation() {
        activeTurn?.cancel()
        val currentModel = _uiState.value.conversation?.modelId ?: "anthropic/claude-sonnet-4.5"
        val currentSkills = _uiState.value.conversation?.activeSkillIds.orEmpty()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val created = engine.createConversation(currentModel, currentSkills)
                val convs = engine.listConversations()
                created to convs
            }.onSuccess { (created, convs) ->
                _uiState.update {
                    it.copy(
                        conversation = created,
                        conversations = convs,
                        streamingText = "",
                        streamingReasoning = "",
                        streamingToolCalls = emptyList(),
                        streamingCitations = emptyList(),
                        isGenerating = false,
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    fun selectConversation(conversationId: String) {
        if (_uiState.value.conversation?.id == conversationId) return
        activeTurn?.cancel()
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { engine.getConversation(conversationId) }
                .onSuccess { detail ->
                    _uiState.update {
                        it.copy(
                            conversation = detail,
                            streamingText = "",
                            streamingReasoning = "",
                            streamingToolCalls = emptyList(),
                            streamingCitations = emptyList(),
                            isGenerating = false,
                        )
                    }
                }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) } }
        }
    }

    fun deleteConversation(conversationId: String) {
        if (_uiState.value.conversation?.id == conversationId) {
            activeTurn?.cancel()
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                engine.deleteConversation(conversationId)
                val remaining = engine.listConversations()
                val nextDetail = if (remaining.isNotEmpty()) {
                    engine.getConversation(remaining.first().id)
                } else {
                    engine.createConversation("anthropic/claude-sonnet-4.5", emptyList())
                }
                val finalConvs = engine.listConversations()
                nextDetail to finalConvs
            }.onSuccess { (detail, convs) ->
                _uiState.update {
                    it.copy(
                        conversation = detail,
                        conversations = convs,
                        isGenerating = false,
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    // --- Skills & Templates & Web Search ---

    fun toggleSkill(skillId: String, enabled: Boolean) {
        val convId = _uiState.value.conversation?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val detail = engine.setSkillEnabled(convId, skillId, enabled)
                val convs = engine.listConversations()
                detail to convs
            }.onSuccess { (detail, convs) ->
                _uiState.update { it.copy(conversation = detail, conversations = convs) }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    fun inspectSkill(skillId: String?) {
        if (skillId == null) {
            _uiState.update { it.copy(inspectedSkill = null) }
            return
        }
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { engine.getSkill(skillId) }
                .onSuccess { skill -> _uiState.update { it.copy(inspectedSkill = skill) } }
                .onFailure { err -> _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) } }
        }
    }

    fun importSkillMarkdown(rawMarkdown: String, onImported: () -> Unit = {}) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val imported = engine.importSkillMarkdown(rawMarkdown)
                val allSkills = engine.listSkills()
                val convId = _uiState.value.conversation?.id
                val updatedDetail = convId?.let { engine.setSkillEnabled(it, imported.id, true) }
                allSkills to updatedDetail
            }.onSuccess { (allSkills, updatedDetail) ->
                _uiState.update {
                    it.copy(
                        skills = allSkills,
                        conversation = updatedDetail ?: it.conversation,
                        errorMessage = null,
                    )
                }
                onImported()
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    fun deleteSkill(skillId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                engine.deleteSkill(skillId)
                val skills = engine.listSkills()
                val convId = _uiState.value.conversation?.id
                val refreshedConv = convId?.let { engine.getConversation(it) }
                skills to refreshedConv
            }.onSuccess { (skills, refreshedConv) ->
                _uiState.update {
                    it.copy(
                        skills = skills,
                        conversation = refreshedConv ?: it.conversation,
                        inspectedSkill = null,
                    )
                }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    fun updateWebSearch(config: WebSearchConfig) {
        val convId = _uiState.value.conversation?.id ?: return
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val detail = engine.setConversationWebSearch(convId, config)
                val convs = engine.listConversations()
                detail to convs
            }.onSuccess { (detail, convs) ->
                _uiState.update { it.copy(conversation = detail, conversations = convs) }
            }.onFailure { err ->
                _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    // --- Turn Streaming ---

    fun sendMessage(prompt: String) {
        val trimmed = prompt.trim()
        if (trimmed.isEmpty()) return
        val convId = _uiState.value.conversation?.id ?: return

        activeTurn?.cancel()
        _uiState.update {
            it.copy(
                streamingText = "",
                streamingReasoning = "",
                streamingToolCalls = emptyList(),
                streamingCitations = emptyList(),
                pendingApproval = null,
                isGenerating = true,
                errorMessage = null,
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                engine.startTurn(
                    conversationId = convId,
                    userPrompt = trimmed,
                    observer = object : TurnObserver {
                        override fun onEvent(event: TurnEvent) {
                            handleTurnEvent(convId, event)
                        }
                    },
                )
            }.onSuccess { turn ->
                activeTurn = turn
                runCatching { engine.getConversation(convId) }.onSuccess { detail ->
                    _uiState.update { it.copy(conversation = detail) }
                }
            }.onFailure { err ->
                _uiState.update { it.copy(isGenerating = false, errorMessage = err.displayMessage(strings())) }
            }
        }
    }

    private fun handleTurnEvent(convId: String, event: TurnEvent) {
        when (event) {
            is TurnEvent.TextDelta -> _uiState.update {
                it.copy(streamingText = it.streamingText + event.delta)
            }
            is TurnEvent.ReasoningDelta -> _uiState.update {
                it.copy(streamingReasoning = it.streamingReasoning + event.delta)
            }
            is TurnEvent.CitationsUpdated -> _uiState.update {
                it.copy(streamingCitations = event.citations)
            }
            is TurnEvent.SkillsUpdated -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val allSkills = runCatching { engine.listSkills() }.getOrNull()
                    val refreshedDetail = runCatching { engine.getConversation(convId) }.getOrNull()
                    _uiState.update { state ->
                        state.copy(
                            skills = allSkills ?: state.skills,
                            conversation = refreshedDetail
                                ?: state.conversation?.copy(activeSkillIds = event.activeSkillIds),
                        )
                    }
                }
            }
            is TurnEvent.ToolCallStarted -> _uiState.update { state ->
                val running = ToolCallRecord(
                    callId = event.callId,
                    skillId = event.skillId,
                    toolName = event.toolName,
                    argumentsJson = event.argumentsJson,
                    output = null,
                    status = ToolCallStatus.RUNNING,
                )
                state.copy(streamingToolCalls = state.streamingToolCalls + running)
            }
            is TurnEvent.ToolApprovalNeeded -> _uiState.update { state ->
                val updatedCalls = state.streamingToolCalls.map { tc ->
                    if (tc.callId == event.request.callId) {
                        tc.copy(status = ToolCallStatus.AWAITING_APPROVAL)
                    } else tc
                }
                state.copy(
                    streamingToolCalls = updatedCalls,
                    pendingApproval = event.request,
                )
            }
            is TurnEvent.ToolCallFinished -> _uiState.update { state ->
                val replaced = state.streamingToolCalls.map { tc ->
                    if (tc.callId == event.record.callId) event.record else tc
                }
                val nextList = if (replaced.any { it.callId == event.record.callId }) {
                    replaced
                } else {
                    replaced + event.record
                }
                state.copy(streamingToolCalls = nextList)
            }
            is TurnEvent.TurnCompleted -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val refreshedDetail = runCatching { engine.getConversation(convId) }.getOrNull()
                    val refreshedConvs = runCatching { engine.listConversations() }.getOrNull()
                    val refreshedSkills = runCatching { engine.listSkills() }.getOrNull()
                    _uiState.update { state ->
                        state.copy(
                            skills = refreshedSkills ?: state.skills,
                            conversation = refreshedDetail ?: state.conversation,
                            conversations = refreshedConvs ?: state.conversations,
                            streamingText = "",
                            streamingReasoning = "",
                            streamingToolCalls = emptyList(),
                            streamingCitations = emptyList(),
                            pendingApproval = null,
                            isGenerating = false,
                        )
                    }
                }
            }
            TurnEvent.TurnCancelled -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val refreshedDetail = runCatching { engine.getConversation(convId) }.getOrNull()
                    _uiState.update { state ->
                        state.copy(
                            conversation = refreshedDetail ?: state.conversation,
                            streamingText = "",
                            streamingReasoning = "",
                            streamingToolCalls = emptyList(),
                            streamingCitations = emptyList(),
                            pendingApproval = null,
                            isGenerating = false,
                        )
                    }
                }
            }
            is TurnEvent.TurnFailed -> _uiState.update {
                it.copy(
                    pendingApproval = null,
                    isGenerating = false,
                    errorMessage = event.error.displayMessage(strings()),
                )
            }
        }
    }

    fun resolveToolApproval(callId: String, allow: Boolean) {
        activeTurn?.resolveApproval(
            callId = callId,
            decision = if (allow) ApprovalDecision.ALLOW_ONCE else ApprovalDecision.DENY,
        )
        _uiState.update { it.copy(pendingApproval = null) }
    }

    fun cancelTurn() {
        activeTurn?.cancel()
    }

    override fun onCleared() {
        activeTurn?.cancel()
        engine.close()
        super.onCleared()
    }

    companion object {
        fun factory(context: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ChatViewModel(context.applicationContext) as T
                }
            }
    }
}
