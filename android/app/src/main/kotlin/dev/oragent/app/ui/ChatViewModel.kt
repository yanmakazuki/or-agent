package dev.oragent.app.ui

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import dev.oragent.app.bridge.AndroidLocationProvider
import dev.oragent.app.bridge.KeystoreSecretStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import uniffi.or_core.ActiveTurn
import uniffi.or_core.ApprovalDecision
import uniffi.or_core.ConversationDetail
import uniffi.or_core.ConversationSummary
import uniffi.or_core.EngineConfig
import uniffi.or_core.GoogleOAuthClientConfig
import uniffi.or_core.GoogleOAuthStatus
import uniffi.or_core.ImageAttachment
import uniffi.or_core.LocationProvider
import uniffi.or_core.MemoryItem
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

data class StreamingTurnState(
    val text: String = "",
    val reasoning: String = "",
    val toolCalls: List<ToolCallRecord> = emptyList(),
    val citations: List<UrlCitation> = emptyList(),
    val pendingApproval: ToolApprovalRequest? = null,
)

data class ChatUiState(
    val language: AppLanguage = AppLanguage.JAPANESE,
    val themeMode: ThemeMode = ThemeMode.LIGHT,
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
    val memories: List<MemoryItem> = emptyList(),
    val inspectedSkill: Skill? = null,
    val conversations: List<ConversationSummary> = emptyList(),
    val conversation: ConversationDetail? = null,
    val streaming: StreamingTurnState? = null,
    val errorMessage: String? = null,
    val pendingSharedText: String? = null,
    val pendingImages: List<ImageAttachment> = emptyList(),
    val shareEventSeq: Long = 0L,
) {
    val isGenerating: Boolean get() = streaming != null
}

class ChatViewModel(
    appContext: Context,
    private val prefs: AppPreferences = AppPreferences(appContext),
    private val secretStore: KeystoreSecretStore = KeystoreSecretStore(appContext),
    private val locationProvider: LocationProvider = AndroidLocationProvider(appContext),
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
        locationProvider = locationProvider,
    )

    private var activeTurn: ActiveTurn? = null
    private val turnGeneration = AtomicLong(0L)

    private val _uiState = MutableStateFlow(
        ChatUiState(
            language = prefs.getLanguage(),
            themeMode = prefs.getThemeMode(),
            hasApiKey = secretStore.hasApiKey(),
        )
    )
    val uiState: StateFlow<ChatUiState> = _uiState.asStateFlow()

    private fun strings(): AppStrings = resolveStrings(_uiState.value.language)

    fun setAppForeground(foreground: Boolean) {
        engine.setAppForeground(foreground)
    }

    private fun cancelActiveTurn() {
        turnGeneration.incrementAndGet()
        activeTurn?.cancel()
        activeTurn = null
    }

    private fun <T> launchCore(
        block: suspend () -> T,
        onSuccess: (T) -> Unit,
        onFailure: ((Throwable) -> Unit)? = null,
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { block() }
                .onSuccess(onSuccess)
                .onFailure { err ->
                    if (onFailure != null) {
                        onFailure(err)
                    } else {
                        _uiState.update { it.copy(errorMessage = err.displayMessage(strings())) }
                    }
                }
        }
    }

    init {
        launchCore(
            block = {
                val filter = _uiState.value.modelFilter
                val models = engine.listModels(filter)
                val skills = engine.listSkills()
                val templates = engine.listSkillTemplates()
                val memories = engine.listMemories()
                val oauthStatus = engine.getGoogleOauthStatus()
                val existingConvs = engine.listConversations()
                val detail = if (existingConvs.isNotEmpty()) {
                    engine.getConversation(existingConvs.first().id)
                } else {
                    val defaultModel = models.firstOrNull()?.id ?: DEFAULT_MODEL_ID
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
                        memories = memories,
                        conversations = finalConvs,
                        conversation = detail,
                    )
                }
                // Backfill release timestamps once when upgrading from an older model cache.
                if (models.isNotEmpty() && models.all { it.createdAtUnixSec == 0L }) {
                    runCatching {
                        engine.refreshModels()
                        engine.listModels(_uiState.value.modelFilter)
                    }.onSuccess { updated ->
                        _uiState.update { it.copy(models = updated) }
                    }
                }
            },
            onSuccess = { },
        )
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

    fun receiveSharedText(sharedText: String) {
        val trimmed = sharedText.trim()
        if (trimmed.isEmpty()) return
        _uiState.update { state ->
            val existing = state.pendingSharedText
            state.copy(
                pendingSharedText = if (existing.isNullOrBlank()) {
                    trimmed
                } else {
                    mergeIntoPrompt(existing, trimmed)
                },
            )
        }
    }

    fun consumeSharedText() {
        _uiState.update { it.copy(pendingSharedText = null) }
    }

    fun attachImageUris(uris: List<Uri>, context: Context, fromShareIntent: Boolean = false) {
        if (uris.isEmpty()) return
        val appContext = context.applicationContext
        launchCore(
            block = {
                val remaining = MAX_ATTACHED_IMAGES - _uiState.value.pendingImages.size
                if (remaining <= 0) {
                    _uiState.update { it.copy(errorMessage = strings().imageLimitReached) }
                    return@launchCore
                }
                val loaded = uris.take(remaining).mapNotNull { uri ->
                    loadImageAttachment(appContext, uri)
                }
                if (loaded.isEmpty()) {
                    _uiState.update { it.copy(errorMessage = strings().imageLoadFailed) }
                    return@launchCore
                }
                val wasTruncated = uris.size > remaining
                _uiState.update { state ->
                    state.copy(
                        pendingImages = (state.pendingImages + loaded).take(MAX_ATTACHED_IMAGES),
                        shareEventSeq = if (fromShareIntent) state.shareEventSeq + 1L else state.shareEventSeq,
                        errorMessage = if (wasTruncated) strings().imageLimitReached else state.errorMessage,
                    )
                }
            },
            onSuccess = { },
        )
    }

    fun removePendingImage(index: Int) {
        _uiState.update { state ->
            if (index !in state.pendingImages.indices) {
                state
            } else {
                state.copy(
                    pendingImages = state.pendingImages.filterIndexed { i, _ -> i != index },
                )
            }
        }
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
        launchCore(
            block = {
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
            },
            onSuccess = { updatedStatus ->
                _uiState.update {
                    it.copy(
                        isOAuthSigningIn = false,
                        googleOAuthStatus = updatedStatus,
                    )
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(
                        isOAuthSigningIn = false,
                        errorMessage = err.displayMessage(strings()),
                    )
                }
            },
        )
    }

    fun cancelGoogleOAuth() {
        _uiState.update { it.copy(isOAuthSigningIn = false) }
        launchCore(
            block = { engine.cancelGoogleOauthFlow() },
            onSuccess = { },
        )
    }

    fun saveGoogleManualToken(accessToken: String) {
        launchCore(
            block = { engine.saveGoogleManualToken(accessToken, null, emptyList()) },
            onSuccess = { status ->
                _uiState.update { it.copy(googleOAuthStatus = status, errorMessage = null) }
            },
        )
    }

    fun disconnectGoogleOAuth() {
        launchCore(
            block = {
                engine.disconnectGoogleOauth()
                engine.getGoogleOauthStatus()
            },
            onSuccess = { status ->
                _uiState.update { it.copy(googleOAuthStatus = status) }
            },
        )
    }

    // --- Models ---

    fun updateModelFilter(newFilter: ModelFilter) {
        _uiState.update { it.copy(modelFilter = newFilter) }
        launchCore(
            block = { engine.listModels(newFilter) },
            onSuccess = { list -> _uiState.update { it.copy(models = list) } },
        )
    }

    fun refreshModelsFromOpenRouter() {
        _uiState.update { it.copy(isRefreshingModels = true, errorMessage = null) }
        launchCore(
            block = {
                engine.refreshModels()
                val filtered = engine.listModels(_uiState.value.modelFilter)
                val convId = _uiState.value.conversation?.id
                val refreshedConv = convId?.let { runCatching { engine.getConversation(it) }.getOrNull() }
                filtered to refreshedConv
            },
            onSuccess = { (filtered, refreshedConv) ->
                _uiState.update {
                    it.copy(
                        models = filtered,
                        conversation = refreshedConv ?: it.conversation,
                        isRefreshingModels = false,
                    )
                }
            },
            onFailure = { err ->
                _uiState.update {
                    it.copy(isRefreshingModels = false, errorMessage = err.displayMessage(strings()))
                }
            },
        )
    }

    fun toggleModelPinned(modelId: String, pinned: Boolean) {
        launchCore(
            block = {
                engine.setModelPinned(modelId, pinned)
                engine.listModels(_uiState.value.modelFilter)
            },
            onSuccess = { updated -> _uiState.update { it.copy(models = updated) } },
        )
    }

    fun selectModel(modelId: String) {
        val convId = _uiState.value.conversation?.id ?: return
        launchCore(
            block = {
                val detail = engine.setConversationModel(convId, modelId)
                val convs = engine.listConversations()
                detail to convs
            },
            onSuccess = { (detail, convs) ->
                _uiState.update { it.copy(conversation = detail, conversations = convs) }
            },
        )
    }

    // --- Conversations ---

    fun createNewConversation() {
        cancelActiveTurn()
        _uiState.update { it.copy(streaming = null) }
        val currentModel = _uiState.value.conversation?.modelId ?: DEFAULT_MODEL_ID
        val currentSkills = _uiState.value.conversation?.activeSkillIds.orEmpty()
        launchCore(
            block = {
                val created = engine.createConversation(currentModel, currentSkills)
                val convs = engine.listConversations()
                created to convs
            },
            onSuccess = { (created, convs) ->
                _uiState.update {
                    it.copy(
                        conversation = created,
                        conversations = convs,
                        streaming = null,
                    )
                }
            },
        )
    }

    fun selectConversation(conversationId: String) {
        if (_uiState.value.conversation?.id == conversationId) return
        cancelActiveTurn()
        _uiState.update { it.copy(streaming = null, pendingImages = emptyList()) }
        launchCore(
            block = { engine.getConversation(conversationId) },
            onSuccess = { detail ->
                _uiState.update {
                    it.copy(
                        conversation = detail,
                        streaming = null,
                    )
                }
            },
        )
    }

    fun deleteConversation(conversationId: String) {
        if (_uiState.value.conversation?.id == conversationId) {
            cancelActiveTurn()
            _uiState.update { it.copy(streaming = null, pendingImages = emptyList()) }
        }
        launchCore(
            block = {
                engine.deleteConversation(conversationId)
                val remaining = engine.listConversations()
                val nextDetail = if (remaining.isNotEmpty()) {
                    engine.getConversation(remaining.first().id)
                } else {
                    engine.createConversation(DEFAULT_MODEL_ID, emptyList())
                }
                val finalConvs = engine.listConversations()
                nextDetail to finalConvs
            },
            onSuccess = { (detail, convs) ->
                _uiState.update {
                    it.copy(
                        conversation = detail,
                        conversations = convs,
                        streaming = null,
                    )
                }
            },
        )
    }

    // --- Skills & Templates & Web Search ---

    fun toggleSkill(skillId: String, enabled: Boolean) {
        val convId = _uiState.value.conversation?.id ?: return
        launchCore(
            block = {
                val detail = engine.setSkillEnabled(convId, skillId, enabled)
                val convs = engine.listConversations()
                detail to convs
            },
            onSuccess = { (detail, convs) ->
                _uiState.update { it.copy(conversation = detail, conversations = convs) }
            },
        )
    }

    fun inspectSkill(skillId: String?) {
        if (skillId == null) {
            _uiState.update { it.copy(inspectedSkill = null) }
            return
        }
        launchCore(
            block = { engine.getSkill(skillId) },
            onSuccess = { skill -> _uiState.update { it.copy(inspectedSkill = skill) } },
        )
    }

    fun importSkillMarkdown(rawMarkdown: String, onImported: () -> Unit = {}) {
        launchCore(
            block = {
                val imported = engine.importSkillMarkdown(rawMarkdown)
                val allSkills = engine.listSkills()
                val convId = _uiState.value.conversation?.id
                val updatedDetail = convId?.let { engine.setSkillEnabled(it, imported.id, true) }
                allSkills to updatedDetail
            },
            onSuccess = { (allSkills, updatedDetail) ->
                _uiState.update {
                    it.copy(
                        skills = allSkills,
                        conversation = updatedDetail ?: it.conversation,
                        errorMessage = null,
                    )
                }
                onImported()
            },
        )
    }

    fun deleteSkill(skillId: String) {
        launchCore(
            block = {
                engine.deleteSkill(skillId)
                val skills = engine.listSkills()
                val convId = _uiState.value.conversation?.id
                val refreshedConv = convId?.let { engine.getConversation(it) }
                skills to refreshedConv
            },
            onSuccess = { (skills, refreshedConv) ->
                _uiState.update {
                    it.copy(
                        skills = skills,
                        conversation = refreshedConv ?: it.conversation,
                        inspectedSkill = null,
                    )
                }
            },
        )
    }

    fun updateWebSearch(config: WebSearchConfig) {
        val convId = _uiState.value.conversation?.id ?: return
        launchCore(
            block = {
                val detail = engine.setConversationWebSearch(convId, config)
                val convs = engine.listConversations()
                detail to convs
            },
            onSuccess = { (detail, convs) ->
                _uiState.update { it.copy(conversation = detail, conversations = convs) }
            },
        )
    }

    // --- Memory ---

    fun saveMemory(id: String?, key: String, content: String, onSaved: () -> Unit = {}) {
        launchCore(
            block = {
                engine.saveMemory(id, key, content)
                engine.listMemories()
            },
            onSuccess = { updated ->
                _uiState.update { it.copy(memories = updated, errorMessage = null) }
                onSaved()
            },
        )
    }

    fun deleteMemory(idOrKey: String) {
        launchCore(
            block = {
                engine.deleteMemory(idOrKey)
                engine.listMemories()
            },
            onSuccess = { updated ->
                _uiState.update { it.copy(memories = updated) }
            },
        )
    }

    fun clearMemories() {
        launchCore(
            block = { engine.clearMemories() },
            onSuccess = {
                _uiState.update { it.copy(memories = emptyList()) }
            },
        )
    }

    // --- Turn Streaming ---

    fun sendMessage(prompt: String) {
        val trimmed = prompt.trim()
        val imagesToSend = _uiState.value.pendingImages
        if (trimmed.isEmpty() && imagesToSend.isEmpty()) return
        val convId = _uiState.value.conversation?.id ?: return

        cancelActiveTurn()
        val turnId = turnGeneration.incrementAndGet()
        _uiState.update {
            it.copy(
                streaming = StreamingTurnState(),
                pendingImages = emptyList(),
                errorMessage = null,
            )
        }

        launchCore(
            block = {
                engine.startTurn(
                    conversationId = convId,
                    userPrompt = trimmed,
                    images = imagesToSend,
                    observer = object : TurnObserver {
                        override fun onEvent(event: TurnEvent) {
                            handleTurnEvent(turnId, convId, event)
                        }
                    },
                )
            },
            onSuccess = { turn ->
                if (turnId != turnGeneration.get()) {
                    runCatching { turn.cancel() }
                    return@launchCore
                }
                activeTurn = turn
                runCatching { engine.getConversation(convId) }.onSuccess { detail ->
                    if (turnId == turnGeneration.get() && _uiState.value.conversation?.id == convId) {
                        _uiState.update { it.copy(conversation = detail) }
                    }
                }
            },
            onFailure = { err ->
                if (turnId == turnGeneration.get()) {
                    _uiState.update {
                        it.copy(
                            streaming = null,
                            pendingImages = imagesToSend,
                            errorMessage = err.displayMessage(strings()),
                        )
                    }
                }
            },
        )
    }

    private fun handleTurnEvent(turnId: Long, convId: String, event: TurnEvent) {
        if (turnId != turnGeneration.get() || _uiState.value.conversation?.id != convId) return
        when (event) {
            is TurnEvent.TextDelta -> _uiState.update { state ->
                val streaming = state.streaming ?: return@update state
                state.copy(streaming = streaming.copy(text = streaming.text + event.delta))
            }
            is TurnEvent.ReasoningDelta -> _uiState.update { state ->
                val streaming = state.streaming ?: return@update state
                state.copy(streaming = streaming.copy(reasoning = streaming.reasoning + event.delta))
            }
            is TurnEvent.CitationsUpdated -> _uiState.update { state ->
                val streaming = state.streaming ?: return@update state
                state.copy(streaming = streaming.copy(citations = event.citations))
            }
            is TurnEvent.SkillsUpdated -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val allSkills = runCatching { engine.listSkills() }.getOrNull()
                    val refreshedDetail = runCatching { engine.getConversation(convId) }.getOrNull()
                    if (turnId != turnGeneration.get() || _uiState.value.conversation?.id != convId) {
                        return@launch
                    }
                    _uiState.update { state ->
                        state.copy(
                            skills = allSkills ?: state.skills,
                            conversation = refreshedDetail
                                ?: state.conversation?.copy(activeSkillIds = event.activeSkillIds),
                        )
                    }
                }
            }
            TurnEvent.MemoriesUpdated -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val refreshedMemories = runCatching { engine.listMemories() }.getOrNull()
                    if (turnId != turnGeneration.get()) {
                        return@launch
                    }
                    if (refreshedMemories != null) {
                        _uiState.update { state -> state.copy(memories = refreshedMemories) }
                    }
                }
            }
            is TurnEvent.ToolCallStarted -> _uiState.update { state ->
                val streaming = state.streaming ?: return@update state
                val running = ToolCallRecord(
                    callId = event.callId,
                    skillId = event.skillId,
                    toolName = event.toolName,
                    argumentsJson = event.argumentsJson,
                    output = null,
                    status = ToolCallStatus.RUNNING,
                )
                state.copy(streaming = streaming.copy(toolCalls = streaming.toolCalls + running))
            }
            is TurnEvent.ToolApprovalNeeded -> _uiState.update { state ->
                val streaming = state.streaming ?: return@update state
                val updatedCalls = streaming.toolCalls.map { tc ->
                    if (tc.callId == event.request.callId) {
                        tc.copy(status = ToolCallStatus.AWAITING_APPROVAL)
                    } else tc
                }
                state.copy(
                    streaming = streaming.copy(
                        toolCalls = updatedCalls,
                        pendingApproval = event.request,
                    )
                )
            }
            is TurnEvent.ToolCallFinished -> _uiState.update { state ->
                val streaming = state.streaming ?: return@update state
                val replaced = streaming.toolCalls.map { tc ->
                    if (tc.callId == event.record.callId) event.record else tc
                }
                val nextList = if (replaced.any { it.callId == event.record.callId }) {
                    replaced
                } else {
                    replaced + event.record
                }
                state.copy(streaming = streaming.copy(toolCalls = nextList))
            }
            is TurnEvent.TurnCompleted -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val refreshedDetail = runCatching { engine.getConversation(convId) }.getOrNull()
                    val refreshedConvs = runCatching { engine.listConversations() }.getOrNull()
                    val refreshedSkills = runCatching { engine.listSkills() }.getOrNull()
                    val refreshedMemories = runCatching { engine.listMemories() }.getOrNull()
                    if (turnId != turnGeneration.get() || _uiState.value.conversation?.id != convId) {
                        return@launch
                    }
                    _uiState.update { state ->
                        state.copy(
                            skills = refreshedSkills ?: state.skills,
                            memories = refreshedMemories ?: state.memories,
                            conversation = refreshedDetail ?: state.conversation,
                            conversations = refreshedConvs ?: state.conversations,
                            streaming = null,
                        )
                    }
                }
            }
            TurnEvent.TurnCancelled -> {
                viewModelScope.launch(Dispatchers.IO) {
                    val refreshedDetail = runCatching { engine.getConversation(convId) }.getOrNull()
                    if (turnId != turnGeneration.get() || _uiState.value.conversation?.id != convId) {
                        return@launch
                    }
                    _uiState.update { state ->
                        state.copy(
                            conversation = refreshedDetail ?: state.conversation,
                            streaming = null,
                        )
                    }
                }
            }
            is TurnEvent.TurnFailed -> _uiState.update {
                it.copy(
                    streaming = null,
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
        _uiState.update { state ->
            state.copy(streaming = state.streaming?.copy(pendingApproval = null))
        }
    }

    fun cancelTurn() {
        cancelActiveTurn()
        _uiState.update { it.copy(streaming = null) }
    }

    override fun onCleared() {
        cancelActiveTurn()
        engine.close()
        super.onCleared()
    }

    companion object {
        private const val DEFAULT_MODEL_ID = "anthropic/claude-sonnet-4.5"

        fun factory(context: Context): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                @Suppress("UNCHECKED_CAST")
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    return ChatViewModel(context.applicationContext) as T
                }
            }
    }
}
